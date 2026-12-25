"""
Direct Windows Shared Memory IPC bridge for the "PrismCam Video" DirectShow driver.
Struct layout, SDDL, magic, and pixel order match:
  pc_client/virtual_cam_driver/src/prismcam_defs.h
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

SHM_NAME = r"Local\PrismCamVideoBuffer"
SHM_SDDL = "D:(A;;GA;;;WD)(A;;GA;;;AC)S:(ML;;NW;;;LW)"
SHM_MAGIC = 0x50524953  # "PRIS"
SHM_VERSION = 1
MAX_WIDTH = 1920
MAX_HEIGHT = 1080
MAX_FRAME_BYTES = MAX_WIDTH * MAX_HEIGHT * 3
HEADER_FORMAT = "<IIIIIIQQ"
HEADER_SIZE = struct.calcsize(HEADER_FORMAT)  # 40 bytes exact
SHM_TOTAL_SIZE = HEADER_SIZE + MAX_FRAME_BYTES

# Matte standby color #0B0D0C in BGR byte order
STANDBY_BGR = (0x0C, 0x0D, 0x0B)


def fit_frame_to_canvas(frame_bgr: np.ndarray, target_w: int, target_h: int) -> np.ndarray:
    """Preserves aspect ratio inside (target_w, target_h) with #0B0D0C matte bars."""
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


class SharedMemoryWriter:
    """Publishes bottom-up BGR24 frames (DirectShow MEDIASUBTYPE_RGB24) into shared memory."""

    def __init__(self) -> None:
        self._handle: Optional[int] = None
        self._view_ptr: Optional[int] = None
        self._frame_counter: int = 0
        self._lock = threading.Lock()
        self.available: bool = False
        self.error_message: str = ""

        if IS_WINDOWS:
            self._init_mapping()
        else:
            self.error_message = "Shared memory IPC requires Windows"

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
            self.available = True
            self.set_standby()
        except Exception as exc:
            self.error_message = str(exc)
            self.available = False

    def write_frame_bgr(self, frame_bgr: np.ndarray, target_w: int = 1280, target_h: int = 720) -> bool:
        if not self.available or self._view_ptr is None:
            return False

        tw = max(min(int(target_w), MAX_WIDTH), 160) & ~1
        th = max(min(int(target_h), MAX_HEIGHT), 120) & ~1
        fitted = fit_frame_to_canvas(frame_bgr, tw, th)

        # DirectShow MEDIASUBTYPE_RGB24 (positive biHeight) expects bottom-up BGR24 rows
        bottom_up = np.ascontiguousarray(cv2.flip(fitted, 0), dtype=np.uint8)
        payload_bytes = bottom_up.nbytes
        if payload_bytes > MAX_FRAME_BYTES:
            return False

        with self._lock:
            self._frame_counter += 1
            header = struct.pack(
                HEADER_FORMAT,
                SHM_MAGIC,
                SHM_VERSION,
                tw,
                th,
                1,
                0,
                self._frame_counter,
                time.monotonic_ns() // 1000,
            )
            ctypes.memmove(self._view_ptr + HEADER_SIZE, bottom_up.ctypes.data, payload_bytes)
            ctypes.memmove(self._view_ptr, header, HEADER_SIZE)
        return True

    def set_standby(self) -> None:
        if not self.available or self._view_ptr is None:
            return
        with self._lock:
            header = struct.pack(
                HEADER_FORMAT,
                SHM_MAGIC,
                SHM_VERSION,
                0,
                0,
                0,
                0,
                self._frame_counter,
                time.monotonic_ns() // 1000,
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
