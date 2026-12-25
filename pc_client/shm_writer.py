"""
Zero-OpenCV, zero-allocation Shared Memory v2 IPC bridge for "PrismCam Video" DirectShow driver.
EXACT binary parity with pc_client/virtual_cam_driver/src/prismcam_defs.h:
  - Mapping name : Local\\PrismCamVideoBuffer_v2
  - SDDL         : D:(A;;GA;;;WD)(A;;GA;;;AC)S:(ML;;NW;;;LW)
  - Header struct: <IIIIIIIIQ (40 bytes) + 24 bytes reserved = 64 bytes total
  - Pixel offset : 64 bytes (bottom-up BGRA32, max 3840x2160x4 bytes)
  - Byte order   : B, G, R, A (matches DirectShow MEDIASUBTYPE_RGB32 / BI_RGB little-endian!)
  - Pure Red check: RGB (255, 0, 0) -> BGRA [0, 0, 255, 255]
"""

from __future__ import annotations

import ctypes
import struct
import sys
import threading
import time
from typing import Optional

import numpy as np

IS_WINDOWS = sys.platform == "win32"

SHM_NAME = r"Local\PrismCamVideoBuffer_v2"
SHM_SDDL = "D:(A;;GA;;;WD)(A;;GA;;;AC)S:(ML;;NW;;;LW)"
SHM_MAGIC = 0x5052534D  # "PRSM"
SHM_VERSION = 2
MAX_WIDTH = 3840
MAX_HEIGHT = 2160
MAX_FRAME_BYTES = MAX_WIDTH * MAX_HEIGHT * 4
HEADER_FORMAT = "<IIIIIIIIQ"
HEADER_SIZE = struct.calcsize(HEADER_FORMAT)  # 40 bytes
PIXEL_OFFSET = 64
SHM_TOTAL_SIZE = PIXEL_OFFSET + MAX_FRAME_BYTES

# Standby matte dark #111413 in BGRA byte order
STANDBY_BGRA = np.array([0x13, 0x14, 0x11, 0xFF], dtype=np.uint8)


def rgb_to_bgra(rgb: np.ndarray) -> np.ndarray:
    """Converts RGB24 (H, W, 3) to BGRA32 (H, W, 4) keeping exact channel fidelity."""
    h, w = rgb.shape[:2]
    out = np.empty((h, w, 4), dtype=np.uint8)
    out[:, :, 0] = rgb[:, :, 2]  # B
    out[:, :, 1] = rgb[:, :, 1]  # G
    out[:, :, 2] = rgb[:, :, 0]  # R
    out[:, :, 3] = 0xFF          # A
    return out


def verify_color_channel_parity() -> bool:
    """Unit verification: Pure Red RGB (255, 0, 0) -> BGRA [0, 0, 255, 255]."""
    pure_red_rgb = np.array([[[255, 0, 0]]], dtype=np.uint8)
    bgra = rgb_to_bgra(pure_red_rgb)
    return bool(np.array_equal(bgra[0, 0], np.array([0, 0, 255, 255], dtype=np.uint8)))


def generate_test_pattern_bgra(width: int, height: int, tick: int) -> np.ndarray:
    """Pure NumPy SMPTE-style color bars in BGRA order (NO OpenCV/Pillow needed)."""
    canvas = np.empty((height, width, 4), dtype=np.uint8)
    bars_bgra = [
        (0xC0, 0xC0, 0xC0, 0xFF),  # Grey
        (0x00, 0xD0, 0xD0, 0xFF),  # Yellow
        (0xD4, 0xBC, 0x00, 0xFF),  # Cyan
        (0x35, 0xE6, 0xA3, 0xFF),  # Lime
        (0x7E, 0x4A, 0xD8, 0xFF),  # Magenta
        (0x00, 0x00, 0xFF, 0xFF),  # Pure Red (verify B=0, G=0, R=255!)
        (0xFF, 0x00, 0x00, 0xFF),  # Pure Blue (verify B=255, G=0, R=0!)
    ]
    bar_w = width / len(bars_bgra)
    top_h = int(height * 0.74)
    for i, bgra in enumerate(bars_bgra):
        canvas[:top_h, int(round(i * bar_w)) : int(round((i + 1) * bar_w))] = bgra

    canvas[top_h:, :] = STANDBY_BGRA
    # Moving lime scan bar proving live DirectShow output
    band_y = top_h + int((height - top_h) * 0.42)
    bar_span = max(width // 5, 120)
    move_x = int((tick * 18) % max(width + bar_span, 1)) - bar_span
    bx0 = max(move_x, 0)
    bx1 = min(move_x + bar_span, width)
    if bx1 > bx0:
        canvas[band_y : band_y + 12, bx0:bx1] = (0x35, 0xE6, 0xA3, 0xFF)

    # Lime border
    canvas[:4, :] = (0x35, 0xE6, 0xA3, 0xFF)
    canvas[-4:, :] = (0x35, 0xE6, 0xA3, 0xFF)
    canvas[:, :4] = (0x35, 0xE6, 0xA3, 0xFF)
    canvas[:, -4:] = (0x35, 0xE6, 0xA3, 0xFF)
    return canvas


class SharedMemoryWriter:
    def __init__(self) -> None:
        self._handle: Optional[int] = None
        self._view_ptr: Optional[int] = None
        self._frame_counter: int = 0
        self._last_heartbeat: int = 0
        self._last_heartbeat_change_t: float = 0.0
        self._lock = threading.Lock()

        # Single reusable BGRA output buffer (zero per-frame heap allocation)
        self._out_buf: Optional[np.ndarray] = None
        self._buf_shape: tuple[int, int] = (0, 0)
        self._row_idx_cache: dict[tuple[int, int], np.ndarray] = {}
        self._col_idx_cache: dict[tuple[int, int], np.ndarray] = {}

        self.available: bool = False
        self.error_message: str = ""

        if IS_WINDOWS:
            self._init_mapping()
        else:
            self.error_message = "Shared memory IPC requires Windows"

    @property
    def frames_written(self) -> int:
        return self._frame_counter

    def _ensure_buffer(self, tw: int, th: int) -> np.ndarray:
        if self._buf_shape != (tw, th) or self._out_buf is None:
            self._out_buf = np.empty((th, tw, 4), dtype=np.uint8)
            self._buf_shape = (tw, th)
        return self._out_buf

    def _nn_scale_into(self, src_bgra: np.ndarray, dst_bgra: np.ndarray, flip_h: bool, flip_v: bool) -> None:
        src_h, src_w = src_bgra.shape[:2]
        dst_h, dst_w = dst_bgra.shape[:2]

        # Letterbox/pillarbox preserving aspect ratio
        scale = min(dst_w / max(src_w, 1), dst_h / max(src_h, 1))
        nw = max(int(round(src_w * scale)), 1)
        nh = max(int(round(src_h * scale)), 1)

        if nw != dst_w or nh != dst_h:
            dst_bgra[:, :] = STANDBY_BGRA
        ox = (dst_w - nw) // 2
        oy = (dst_h - nh) // 2

        rk = (src_h, nh)
        ck = (src_w, nw)
        ry = self._row_idx_cache.get(rk)
        if ry is None:
            ry = (np.arange(nh, dtype=np.int32) * src_h) // nh
            self._row_idx_cache[rk] = ry
        cx = self._col_idx_cache.get(ck)
        if cx is None:
            cx = (np.arange(nw, dtype=np.int32) * src_w) // nw
            self._col_idx_cache[ck] = cx

        # DirectShow DIB is bottom-up: invert vertical index unless flip_v cancels it
        rows = ry if flip_v else ry[::-1]
        cols = cx[::-1] if flip_h else cx

        dst_bgra[oy : oy + nh, ox : ox + nw] = src_bgra[rows][:, cols]

    def _init_mapping(self) -> None:
        try:
            from ctypes import wintypes

            class SECURITY_ATTRIBUTES(ctypes.Structure):
                _fields_ = [
                    ("nLength", wintypes.DWORD),
                    ("lpSecurityDescriptor", ctypes.c_void_p),
                    ("bInheritHandle", wintypes.BOOL),
                ]

            kernel32 = ctypes.windll.kernel32
            advapi32 = ctypes.windll.advapi32

            advapi32.ConvertStringSecurityDescriptorToSecurityDescriptorW.argtypes = [
                wintypes.LPCWSTR,
                wintypes.DWORD,
                ctypes.POINTER(ctypes.c_void_p),
                ctypes.POINTER(wintypes.ULONG),
            ]
            advapi32.ConvertStringSecurityDescriptorToSecurityDescriptorW.restype = wintypes.BOOL

            kernel32.CreateFileMappingW.argtypes = [
                wintypes.HANDLE,
                ctypes.POINTER(SECURITY_ATTRIBUTES),
                wintypes.DWORD,
                wintypes.DWORD,
                wintypes.DWORD,
                wintypes.LPCWSTR,
            ]
            kernel32.CreateFileMappingW.restype = wintypes.HANDLE

            kernel32.MapViewOfFile.argtypes = [
                wintypes.HANDLE,
                wintypes.DWORD,
                wintypes.DWORD,
                wintypes.DWORD,
                ctypes.c_size_t,
            ]
            kernel32.MapViewOfFile.restype = ctypes.c_void_p

            kernel32.LocalFree.argtypes = [ctypes.c_void_p]
            kernel32.LocalFree.restype = ctypes.c_void_p

            sec_desc = ctypes.c_void_p()
            ok = advapi32.ConvertStringSecurityDescriptorToSecurityDescriptorW(
                SHM_SDDL, 1, ctypes.byref(sec_desc), None
            )
            sa_ptr = None
            if ok:
                sa = SECURITY_ATTRIBUTES()
                sa.nLength = ctypes.sizeof(SECURITY_ATTRIBUTES)
                sa.lpSecurityDescriptor = sec_desc.value
                sa.bInheritHandle = False
                sa_ptr = ctypes.byref(sa)

            INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value
            try:
                handle = kernel32.CreateFileMappingW(
                    INVALID_HANDLE_VALUE, sa_ptr, 0x04, 0, SHM_TOTAL_SIZE, SHM_NAME
                )
            finally:
                if sec_desc.value:
                    kernel32.LocalFree(sec_desc)

            if not handle:
                self.error_message = f"CreateFileMappingW failed ({ctypes.GetLastError()})"
                return

            view = kernel32.MapViewOfFile(handle, 0x000F001F, 0, 0, SHM_TOTAL_SIZE)
            if not view:
                kernel32.CloseHandle(handle)
                self.error_message = f"MapViewOfFile failed ({ctypes.GetLastError()})"
                return

            self._handle = int(handle)
            self._view_ptr = int(view)
            ctypes.memset(self._view_ptr, 0, PIXEL_OFFSET)
            self.available = True
            self.set_standby()
        except Exception as exc:
            self.error_message = str(exc)
            self.available = False

    def read_reader_heartbeat(self) -> tuple[int, bool]:
        if not self.available or self._view_ptr is None:
            return 0, False
        raw = ctypes.string_at(self._view_ptr + 28, 4)
        hb = struct.unpack("<I", raw)[0]
        now = time.monotonic()
        if hb != self._last_heartbeat:
            self._last_heartbeat = hb
            self._last_heartbeat_change_t = now
        active = (self._last_heartbeat_change_t > 0.0) and ((now - self._last_heartbeat_change_t) < 1.5)
        return hb, active

    def write_frame_bgra(
        self,
        frame_bgra: np.ndarray,
        target_w: int = 1280,
        target_h: int = 720,
        flip_h: bool = False,
        flip_v: bool = False,
    ) -> bool:
        if not self.available or self._view_ptr is None:
            return False

        tw = max(min(int(target_w), MAX_WIDTH), 160) & ~1
        th = max(min(int(target_h), MAX_HEIGHT), 120) & ~1
        src_h, src_w = frame_bgra.shape[:2]

        out_buf = self._ensure_buffer(tw, th)
        if src_w == tw and src_h == th and not flip_h and not flip_v:
            # Fast zero-math bottom-up copy into single reusable buffer
            np.copyto(out_buf, frame_bgra[::-1])
        else:
            self._nn_scale_into(frame_bgra, out_buf, flip_h=flip_h, flip_v=flip_v)

        payload_bytes = out_buf.nbytes
        if payload_bytes > MAX_FRAME_BYTES:
            return False

        stride = tw * 4
        ts_ms = int(time.time() * 1000)

        with self._lock:
            self._frame_counter = (self._frame_counter + 1) & 0xFFFFFFFF
            hb = struct.unpack("<I", ctypes.string_at(self._view_ptr + 28, 4))[0]
            header = struct.pack(
                HEADER_FORMAT,
                SHM_MAGIC,
                SHM_VERSION,
                tw,
                th,
                stride,
                1,
                self._frame_counter,
                hb,
                ts_ms,
            )
            ctypes.memmove(self._view_ptr + PIXEL_OFFSET, out_buf.ctypes.data, payload_bytes)
            ctypes.memmove(self._view_ptr, header, HEADER_SIZE)
        return True

    def set_standby(self) -> None:
        if not self.available or self._view_ptr is None:
            return
        with self._lock:
            hb = struct.unpack("<I", ctypes.string_at(self._view_ptr + 28, 4))[0]
            header = struct.pack(
                HEADER_FORMAT,
                SHM_MAGIC,
                SHM_VERSION,
                0,
                0,
                0,
                0,
                self._frame_counter,
                hb,
                int(time.time() * 1000),
            )
            ctypes.memmove(self._view_ptr, header, HEADER_SIZE)

    def close(self) -> None:
        if not IS_WINDOWS:
            return
        self.set_standby()
        kernel32 = ctypes.windll.kernel32
        kernel32.UnmapViewOfFile.argtypes = [ctypes.c_void_p]
        kernel32.CloseHandle.argtypes = [ctypes.c_void_p]
        with self._lock:
            if self._view_ptr is not None:
                kernel32.UnmapViewOfFile(ctypes.c_void_p(self._view_ptr))
                self._view_ptr = None
            if self._handle is not None:
                kernel32.CloseHandle(ctypes.c_void_p(self._handle))
                self._handle = None
            self.available = False
