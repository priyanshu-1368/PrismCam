"""
Shared Memory v2 IPC bridge for the "PrismCam Video" DirectShow driver (RGB32/BGRA).
EXACT binary parity with pc_client/virtual_cam_driver/src/prismcam_defs.h:
  - Mapping name : Local\\PrismCamVideoBuffer_v2
  - SDDL         : D:(A;;GA;;;WD)(A;;GA;;;AC)S:(ML;;NW;;;LW)
  - Header struct: <IIIIIIIIQ  (40 bytes) + 24 bytes reserved = 64 bytes total
  - Pixel offset : 64 bytes (bottom-up BGRA32, max 1920x1080x4 bytes)
  - timestamp_ms : Unix epoch milliseconds (matches C++ GetUnixEpochMs())
"""

from __future__ import annotations

import ctypes
import struct
import sys
import threading
import time
from typing import Optional

import cv2
import numpy as np

IS_WINDOWS = sys.platform == "win32"

SHM_NAME = r"Local\PrismCamVideoBuffer_v2"
SHM_SDDL = "D:(A;;GA;;;WD)(A;;GA;;;AC)S:(ML;;NW;;;LW)"
SHM_MAGIC = 0x5052534D  # "PRSM"
SHM_VERSION = 2
MAX_WIDTH = 1920
MAX_HEIGHT = 1080
MAX_FRAME_BYTES = MAX_WIDTH * MAX_HEIGHT * 4
HEADER_FORMAT = "<IIIIIIIIQ"
HEADER_SIZE = struct.calcsize(HEADER_FORMAT)  # 40 bytes
PIXEL_OFFSET = 64  # Fixed 64-byte pixel payload offset (24 bytes reserved padding)
SHM_TOTAL_SIZE = PIXEL_OFFSET + MAX_FRAME_BYTES

# Matte dark background #111413 in BGR byte order
STANDBY_BGR = (0x13, 0x14, 0x11)


def fit_frame_to_canvas(frame_bgr: np.ndarray, target_w: int, target_h: int) -> np.ndarray:
    """Preserves aspect ratio inside (target_w, target_h) with dark matte bars."""
    src_h, src_w = frame_bgr.shape[:2]
    if src_w == target_w and src_h == target_h:
        return frame_bgr

    scale = min(target_w / max(src_w, 1), target_h / max(src_h, 1))
    new_w = max(int(round(src_w * scale)), 1)
    new_h = max(int(round(src_h * scale)), 1)
    resized = cv2.resize(frame_bgr, (new_w, new_h), interpolation=cv2.INTER_LINEAR)

    if new_w == target_w and new_h == target_h:
        return resized

    canvas = np.full((target_h, target_w, 3), STANDBY_BGR, dtype=np.uint8)
    off_x = (target_w - new_w) // 2
    off_y = (target_h - new_h) // 2
    canvas[off_y : off_y + new_h, off_x : off_x + new_w] = resized
    return canvas


def generate_test_pattern_bgr(width: int, height: int, tick: int) -> np.ndarray:
    """Generates crisp animated SMPTE-style color bars with moving Electric Lime ticker bar."""
    canvas = np.empty((height, width, 3), dtype=np.uint8)
    # Classic SMPTE-inspired colors in BGR
    bars_bgr = [
        (0xC0, 0xC0, 0xC0),  # Silver
        (0x00, 0xD0, 0xD0),  # Yellow
        (0xD4, 0xBC, 0x00),  # Cyan (#00BCD4)
        (0x35, 0xE6, 0xA3),  # Electric Lime (#A3E635)
        (0x7E, 0x4A, 0xD8),  # Magenta (#D84A7E)
        (0x44, 0x44, 0xEF),  # Red (#EF4444)
        (0xD8, 0x5E, 0x1D),  # Blue
    ]
    bar_w = width / len(bars_bgr)
    top_h = int(height * 0.72)
    for i, bgr in enumerate(bars_bgr):
        x0 = int(round(i * bar_w))
        x1 = int(round((i + 1) * bar_w))
        canvas[:top_h, x0:x1] = bgr

    # Lower matte band with moving lime bar
    canvas[top_h:, :] = STANDBY_BGR
    band_y = top_h + int((height - top_h) * 0.35)
    bar_span = max(width // 5, 120)
    move_x = int((tick * 18) % max(width + bar_span, 1)) - bar_span
    bx0 = max(move_x, 0)
    bx1 = min(move_x + bar_span, width)
    if bx1 > bx0:
        canvas[band_y : band_y + 12, bx0:bx1] = (0x35, 0xE6, 0xA3)

    # Crisp border + label
    cv2.rectangle(canvas, (4, 4), (width - 5, height - 5), (0x35, 0xE6, 0xA3), 4)
    label = f"PRISMCAM TEST PATTERN  |  {width}x{height}  |  FRAME #{tick}"
    cv2.putText(
        canvas,
        label,
        (max(width // 2 - 280, 24), height - 34),
        cv2.FONT_HERSHEY_SIMPLEX,
        0.75,
        (0xFC, 0xFA, 0xF8),
        2,
        cv2.LINE_AA,
    )
    return canvas


class SharedMemoryWriter:
    """Publishes bottom-up BGRA32 frames into Local\\PrismCamVideoBuffer_v2."""

    def __init__(self) -> None:
        self._handle: Optional[int] = None
        self._view_ptr: Optional[int] = None
        self._frame_counter: int = 0
        self._last_heartbeat: int = 0
        self._last_heartbeat_change_t: float = 0.0
        self._lock = threading.Lock()
        self.available: bool = False
        self.error_message: str = ""

        if IS_WINDOWS:
            self._init_mapping()
        else:
            self.error_message = "Shared memory IPC requires Windows"

    @property
    def frames_written(self) -> int:
        return self._frame_counter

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
                SHM_SDDL,
                1,  # SDDL_REVISION_1
                ctypes.byref(sec_desc),
                None,
            )
            sa_ptr = None
            if ok:
                sa = SECURITY_ATTRIBUTES()
                sa.nLength = ctypes.sizeof(SECURITY_ATTRIBUTES)
                sa.lpSecurityDescriptor = sec_desc.value
                sa.bInheritHandle = False
                sa_ptr = ctypes.byref(sa)

            INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value
            PAGE_READWRITE = 0x04
            FILE_MAP_ALL_ACCESS = 0x000F001F

            try:
                handle = kernel32.CreateFileMappingW(
                    INVALID_HANDLE_VALUE,
                    sa_ptr,
                    PAGE_READWRITE,
                    0,
                    SHM_TOTAL_SIZE,
                    SHM_NAME,
                )
            finally:
                if sec_desc.value:
                    kernel32.LocalFree(sec_desc)

            if not handle:
                self.error_message = f"CreateFileMappingW failed ({ctypes.GetLastError()})"
                return

            view = kernel32.MapViewOfFile(handle, FILE_MAP_ALL_ACCESS, 0, 0, SHM_TOTAL_SIZE)
            if not view:
                kernel32.CloseHandle(handle)
                self.error_message = f"MapViewOfFile failed ({ctypes.GetLastError()})"
                return

            self._handle = int(handle)
            self._view_ptr = int(view)
            # Zero full 64-byte header once
            ctypes.memset(self._view_ptr, 0, PIXEL_OFFSET)
            self.available = True
            self.set_standby()
        except Exception as exc:
            self.error_message = str(exc)
            self.available = False

    def read_reader_heartbeat(self) -> tuple[int, bool]:
        """Returns (heartbeat_count, is_reader_active_recently)."""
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

    def write_frame_bgr(self, frame_bgr: np.ndarray, target_w: int = 1280, target_h: int = 720) -> bool:
        if not self.available or self._view_ptr is None:
            return False

        tw = max(min(int(target_w), MAX_WIDTH), 160) & ~1
        th = max(min(int(target_h), MAX_HEIGHT), 120) & ~1
        fitted = fit_frame_to_canvas(frame_bgr, tw, th)

        # Convert BGR24 -> BGRA32 (RGB32) and flip vertically for bottom-up DIB
        bgra = cv2.cvtColor(fitted, cv2.COLOR_BGR2BGRA)
        bottom_up = np.ascontiguousarray(cv2.flip(bgra, 0), dtype=np.uint8)
        payload_bytes = bottom_up.nbytes
        if payload_bytes > MAX_FRAME_BYTES:
            return False

        stride = tw * 4
        ts_ms = int(time.time() * 1000)

        with self._lock:
            self._frame_counter = (self._frame_counter + 1) & 0xFFFFFFFF
            # Preserve reader_heartbeat written atomically by C++ DirectShow driver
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
            ctypes.memmove(self._view_ptr + PIXEL_OFFSET, bottom_up.ctypes.data, payload_bytes)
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
