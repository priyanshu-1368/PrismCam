"""
PrismCam PC Client (DroidCam-style Virtual Webcam Receiver)
Streams MJPEG from Android PrismCam over Wi-Fi or bundled USB ADB directly into
the custom "PrismCam Video" DirectShow driver via Low-Integrity shared memory IPC.
"""

from __future__ import annotations

import ctypes
import json
import os
import shutil
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from tkinter import messagebox
from typing import Optional

import customtkinter as ctk
import cv2
import numpy as np
from PIL import Image

try:
    import winreg
except ImportError:  # pragma: no cover - non-Windows dev environments
    winreg = None  # type: ignore[assignment]

# ---------------------------------------------------------------------------
# Design System (PrismCam Dark Bento + Electric Lime)
# ---------------------------------------------------------------------------
BG_OBSIDIAN = "#0B0D0C"
SURFACE_BENTO = "#161918"
SURFACE_ELEVATED = "#1F2422"
BORDER_SUBTLE = "#262B29"
LIME_ACCENT = "#A3E635"
LIME_HOVER = "#8FD124"
LIVE_RED = "#EF4444"
LIVE_RED_HOVER = "#DC2626"
AMBER_WARN = "#F59E0B"
TEXT_PRIMARY = "#F8FAFC"
TEXT_SECONDARY = "#94A3B8"

# ---------------------------------------------------------------------------
# Shared Memory IPC Contract (Must match pc_client/virtual_cam_driver/src/prismcam_defs.h)
# ---------------------------------------------------------------------------
DRIVER_CLSID = r"{7B4D9C2E-3E8A-4F61-9A2D-5C8E1B4F7A90}"
VIDEO_INPUT_CATEGORY_CLSID = r"{860BB310-5D01-11d0-BD3B-00A0C911CE86}"
SHM_NAME = r"Local\PrismCamVideoBuffer"
SHM_SDDL = "D:(A;;GA;;;WD)(A;;GA;;;AC)S:(ML;;NW;;;LW)"
SHM_MAGIC = 0x50524953  # "PRIS"
SHM_VERSION = 1
MAX_WIDTH = 1920
MAX_HEIGHT = 1080
MAX_FRAME_BYTES = MAX_WIDTH * MAX_HEIGHT * 3
HEADER_FORMAT = "<IIIIIIQQ"
HEADER_SIZE = struct.calcsize(HEADER_FORMAT)  # 40 bytes
SHM_TOTAL_SIZE = HEADER_SIZE + MAX_FRAME_BYTES

IS_WINDOWS = sys.platform == "win32"
CREATE_NO_WINDOW = 0x08000000 if IS_WINDOWS else 0


# ---------------------------------------------------------------------------
# Configuration Persistence (%APPDATA%/PrismCam/config.json)
# ---------------------------------------------------------------------------
def get_config_path() -> Path:
    base = os.environ.get("APPDATA") or str(Path.home())
    cfg_dir = Path(base) / "PrismCam"
    cfg_dir.mkdir(parents=True, exist_ok=True)
    return cfg_dir / "config.json"


def load_config() -> dict:
    defaults = {
        "ip": "192.168.1.10",
        "port": "4747",
        "mode": "Wi-Fi",
        "flip_h": False,
        "flip_v": False,
        "rotation_steps": 0,
        "show_preview": True,
    }
    try:
        path = get_config_path()
        if path.is_file():
            data = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                defaults.update(data)
    except Exception:
        pass
    return defaults


def save_config(cfg: dict) -> None:
    try:
        get_config_path().write_text(json.dumps(cfg, indent=2), encoding="utf-8")
    except Exception:
        pass


# ---------------------------------------------------------------------------
# Driver Registry Detection & Installer Lookup
# ---------------------------------------------------------------------------
def is_driver_registered() -> bool:
    if not IS_WINDOWS or winreg is None:
        return False

    paths_to_check = [
        (winreg.HKEY_CLASSES_ROOT, rf"CLSID\{DRIVER_CLSID}"),
        (
            winreg.HKEY_LOCAL_MACHINE,
            rf"SOFTWARE\Classes\CLSID\{VIDEO_INPUT_CATEGORY_CLSID}\Instance\{DRIVER_CLSID}",
        ),
    ]
    views = [winreg.KEY_READ]
    if hasattr(winreg, "KEY_WOW64_64KEY"):
        views.append(winreg.KEY_READ | winreg.KEY_WOW64_64KEY)

    clsid_ok = False
    cat_ok = False
    for idx, (root, subkey) in enumerate(paths_to_check):
        for view in views:
            try:
                with winreg.OpenKey(root, subkey, 0, view):
                    if idx == 0:
                        clsid_ok = True
                    else:
                        cat_ok = True
                    break
            except OSError:
                continue
    return clsid_ok and cat_ok


def find_installer_script(name: str = "Install_Driver.bat") -> Optional[Path]:
    candidates = []
    if getattr(sys, "frozen", False):
        exe_dir = Path(sys.executable).resolve().parent
        candidates.append(exe_dir / name)
        candidates.append(exe_dir / "scripts" / name)
    script_dir = Path(__file__).resolve().parent
    candidates.append(script_dir / name)
    candidates.append(script_dir / "scripts" / name)
    for path in candidates:
        if path.is_file():
            return path
    return None


# ---------------------------------------------------------------------------
# Bundled ADB Helper (USB Wired Mode)
# ---------------------------------------------------------------------------
def resolve_adb_path() -> Optional[str]:
    candidates = []
    if getattr(sys, "frozen", False):
        meipass = getattr(sys, "_MEIPASS", None)
        if meipass:
            candidates.append(Path(meipass) / "adb_bin" / "adb.exe")
        candidates.append(Path(sys.executable).resolve().parent / "adb_bin" / "adb.exe")
    script_dir = Path(__file__).resolve().parent
    candidates.append(script_dir / "adb_bin" / "adb.exe")

    for candidate in candidates:
        if candidate.is_file():
            return str(candidate)

    which_adb = shutil.which("adb")
    return which_adb


def run_adb_command(adb_path: str, args: list[str], timeout: float = 8.0) -> tuple[int, str, str]:
    try:
        proc = subprocess.run(
            [adb_path, *args],
            capture_output=True,
            text=True,
            timeout=timeout,
            creationflags=CREATE_NO_WINDOW,
        )
        return proc.returncode, proc.stdout.strip(), proc.stderr.strip()
    except subprocess.TimeoutExpired:
        return -1, "", "ADB command timed out."
    except Exception as exc:
        return -1, "", str(exc)


def setup_usb_forwarding(port: int) -> tuple[bool, str]:
    adb_path = resolve_adb_path()
    if not adb_path:
        return False, "Bundled adb.exe not found. Place platform-tools in pc_client/adb_bin/."

    rc, stdout, stderr = run_adb_command(adb_path, ["devices"])
    if rc != 0:
        return False, f"ADB error: {stderr or stdout or 'unable to query devices'}"

    lines = [line.strip() for line in stdout.splitlines()[1:] if line.strip()]
    if not lines:
        return False, "No Android device detected. Enable USB Debugging and reconnect cable."

    authorized = []
    unauthorized = []
    for line in lines:
        parts = line.split()
        if len(parts) >= 2:
            if parts[1] == "device":
                authorized.append(parts[0])
            elif parts[1] == "unauthorized":
                unauthorized.append(parts[0])

    if not authorized:
        if unauthorized:
            return False, "USB Debugging unauthorized. Tap 'Allow' on your phone screen."
        return False, "Device offline or unavailable. Replug USB cable and retry."

    rc_fwd, out_fwd, err_fwd = run_adb_command(
        adb_path,
        ["forward", f"tcp:{port}", f"tcp:{port}"],
    )
    if rc_fwd != 0:
        return False, f"adb forward failed: {err_fwd or out_fwd}"

    return True, f"USB connected ({authorized[0]})"


# ---------------------------------------------------------------------------
# Windows Shared Memory Writer (Low-Integrity / AppContainer Safe)
# ---------------------------------------------------------------------------
class SharedMemoryWriter:
    """Publishes bottom-up RGB24 (BGR byte order) frames into Local\\PrismCamVideoBuffer."""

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
            sddl_rev = 1  # SDDL_REVISION_1
            ok = advapi32.ConvertStringSecurityDescriptorToSecurityDescriptorW(
                SHM_SDDL,
                sddl_rev,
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

    def write_frame_bgr(self, frame_bgr: np.ndarray) -> bool:
        if not self.available or self._view_ptr is None:
            return False

        h, w = frame_bgr.shape[:2]
        if w > MAX_WIDTH or h > MAX_HEIGHT:
            scale = min(MAX_WIDTH / w, MAX_HEIGHT / h)
            new_w = max(int(w * scale) & ~1, 2)
            new_h = max(int(h * scale) & ~1, 2)
            frame_bgr = cv2.resize(frame_bgr, (new_w, new_h), interpolation=cv2.INTER_LINEAR)
            h, w = frame_bgr.shape[:2]

        # DirectShow MEDIASUBTYPE_RGB24 expects bottom-up BGR24 rows
        bottom_up = np.ascontiguousarray(cv2.flip(frame_bgr, 0), dtype=np.uint8)
        payload_bytes = bottom_up.nbytes
        if payload_bytes > MAX_FRAME_BYTES:
            return False

        with self._lock:
            self._frame_counter += 1
            header_bytes = struct.pack(
                HEADER_FORMAT,
                SHM_MAGIC,
                SHM_VERSION,
                w,
                h,
                1,
                0,
                self._frame_counter,
                time.monotonic_ns() // 1000,
            )
            ctypes.memmove(self._view_ptr + HEADER_SIZE, bottom_up.ctypes.data, payload_bytes)
            ctypes.memmove(self._view_ptr, header_bytes, HEADER_SIZE)
        return True

    def set_standby(self) -> None:
        if not self.available or self._view_ptr is None:
            return
        with self._lock:
            header_bytes = struct.pack(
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
            ctypes.memmove(self._view_ptr, header_bytes, HEADER_SIZE)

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


# ---------------------------------------------------------------------------
# Stream Worker Thread (Zero-buffer MJPEG Decoder + Auto-Reconnect)
# ---------------------------------------------------------------------------
def normalize_stream_url(raw_ip: str, raw_port: str) -> str:
    target = raw_ip.strip()
    if not target:
        return ""
    if target.startswith(("http://", "https://")):
        if target.rstrip("/").endswith(("/video", "/stream", "/mjpeg")):
            return target
        return target.rstrip("/") + "/video"
    port = raw_port.strip() or "4747"
    if ":" in target:
        return f"http://{target.rstrip('/')}/video"
    return f"http://{target}:{port}/video"


class MjpegStreamWorker:
    def __init__(self, shm_writer: SharedMemoryWriter) -> None:
        self._shm = shm_writer
        self._stop_event = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._lock = threading.Lock()

        self.latest_preview_rgb: Optional[np.ndarray] = None
        self.fps: float = 0.0
        self.bitrate_mbps: float = 0.0
        self.resolution: str = "--"
        self.status_text: str = "STANDBY"
        self.is_connected: bool = False

        # Live transform flags
        self.flip_h: bool = False
        self.flip_v: bool = False
        self.rotation_steps: int = 0
        self.show_preview: bool = True

    def start(self, stream_url: str, usb_port: Optional[int] = None) -> None:
        self.stop()
        self._stop_event.clear()
        self._thread = threading.Thread(
            target=self._run,
            args=(stream_url, usb_port),
            daemon=True,
        )
        self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._thread is not None and self._thread.is_alive():
            self._thread.join(timeout=2.0)
        self._thread = None
        self._shm.set_standby()
        with self._lock:
            self.is_connected = False
            self.fps = 0.0
            self.bitrate_mbps = 0.0
            self.resolution = "--"
            self.latest_preview_rgb = None
            self.status_text = "STANDBY"

    def rotate_90(self) -> int:
        self.rotation_steps = (self.rotation_steps + 1) % 4
        return self.rotation_steps * 90

    def get_snapshot(self) -> dict:
        with self._lock:
            frame = self.latest_preview_rgb.copy() if self.latest_preview_rgb is not None else None
            return {
                "frame": frame,
                "fps": self.fps,
                "bitrate_mbps": self.bitrate_mbps,
                "resolution": self.resolution,
                "status": self.status_text,
                "connected": self.is_connected,
            }

    def _apply_transforms(self, frame_bgr: np.ndarray) -> np.ndarray:
        if self.rotation_steps == 1:
            frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_90_CLOCKWISE)
        elif self.rotation_steps == 2:
            frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_180)
        elif self.rotation_steps == 3:
            frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_90_COUNTERCLOCKWISE)

        if self.flip_h and self.flip_v:
            frame_bgr = cv2.flip(frame_bgr, -1)
        elif self.flip_h:
            frame_bgr = cv2.flip(frame_bgr, 1)
        elif self.flip_v:
            frame_bgr = cv2.flip(frame_bgr, 0)
        return frame_bgr

    def _run(self, stream_url: str, usb_port: Optional[int]) -> None:
        while not self._stop_event.is_set():
            if usb_port is not None:
                with self._lock:
                    self.status_text = "CHECKING USB..."
                ok, msg = setup_usb_forwarding(usb_port)
                if not ok:
                    self._shm.set_standby()
                    with self._lock:
                        self.is_connected = False
                        self.fps = 0.0
                        self.bitrate_mbps = 0.0
                        self.status_text = msg
                    if self._stop_event.wait(2.0):
                        break
                    continue

            with self._lock:
                self.status_text = "CONNECTING..."
                self.is_connected = False

            try:
                req = urllib.request.Request(
                    stream_url,
                    headers={"User-Agent": "PrismCam-Client/2.0", "Cache-Control": "no-cache"},
                )
                with urllib.request.urlopen(req, timeout=6.0) as response:
                    with self._lock:
                        self.is_connected = True
                        self.status_text = "LIVE"

                    buffer = bytearray()
                    win_start = time.monotonic()
                    win_frames = 0
                    win_bytes = 0

                    while not self._stop_event.is_set():
                        chunk = response.read(16384)
                        if not chunk:
                            break
                        buffer.extend(chunk)
                        win_bytes += len(chunk)

                        # Keep only the freshest JPEG frame for ultra-low latency
                        end = buffer.rfind(b"\xff\xd9")
                        if end == -1:
                            if len(buffer) > 2_000_000:
                                buffer.clear()
                            continue

                        start = buffer.rfind(b"\xff\xd8", 0, end)
                        if start == -1:
                            del buffer[: end + 2]
                            continue

                        jpeg_bytes = bytes(buffer[start : end + 2])
                        del buffer[: end + 2]

                        np_buf = np.frombuffer(jpeg_bytes, dtype=np.uint8)
                        frame_bgr = cv2.imdecode(np_buf, cv2.IMREAD_COLOR)
                        if frame_bgr is None:
                            continue

                        frame_bgr = self._apply_transforms(frame_bgr)
                        h, w = frame_bgr.shape[:2]

                        # Publish directly to DirectShow "PrismCam Video" driver via shared memory
                        self._shm.write_frame_bgr(frame_bgr)

                        win_frames += 1
                        now = time.monotonic()
                        elapsed = now - win_start
                        if elapsed >= 0.5:
                            calc_fps = win_frames / elapsed
                            calc_mbps = (win_bytes * 8.0) / (elapsed * 1_000_000.0)
                            win_start = now
                            win_frames = 0
                            win_bytes = 0
                            with self._lock:
                                self.fps = calc_fps
                                self.bitrate_mbps = calc_mbps

                        with self._lock:
                            self.resolution = f"{w}x{h}"
                            if self.show_preview:
                                self.latest_preview_rgb = cv2.cvtColor(frame_bgr, cv2.COLOR_BGR2RGB)
                            else:
                                self.latest_preview_rgb = None

            except (urllib.error.URLError, TimeoutError, OSError):
                self._shm.set_standby()
                with self._lock:
                    self.is_connected = False
                    self.fps = 0.0
                    self.bitrate_mbps = 0.0
                    self.status_text = "RECONNECTING..."
                if self._stop_event.wait(1.5):
                    break
            except Exception as exc:
                self._shm.set_standby()
                with self._lock:
                    self.is_connected = False
                    self.status_text = f"ERROR: {exc}"
                if self._stop_event.wait(2.0):
                    break

        self._shm.set_standby()


# ---------------------------------------------------------------------------
# DroidCam-Style Compact Dark GUI
# ---------------------------------------------------------------------------
class PrismCamClientApp(ctk.CTk):
    def __init__(self) -> None:
        super().__init__()
        ctk.set_appearance_mode("dark")
        ctk.set_default_color_theme("dark-blue")

        self.title("PrismCam Client")
        self.geometry("460x660")
        self.minsize(420, 560)
        self.configure(fg_color=BG_OBSIDIAN)

        self.cfg = load_config()
        self.shm_writer = SharedMemoryWriter()
        self.worker = MjpegStreamWorker(self.shm_writer)
        self.worker.flip_h = bool(self.cfg.get("flip_h", False))
        self.worker.flip_v = bool(self.cfg.get("flip_v", False))
        self.worker.rotation_steps = int(self.cfg.get("rotation_steps", 0)) % 4
        self.worker.show_preview = bool(self.cfg.get("show_preview", True))

        self._streaming = False
        self._preview_ctk_image: Optional[ctk.CTkImage] = None

        self._build_ui()
        self._refresh_driver_badge()
        self.protocol("WM_DELETE_WINDOW", self._on_close)
        self._ui_loop()

    def _build_ui(self) -> None:
        self.grid_columnconfigure(0, weight=1)
        self.grid_rowconfigure(1, weight=1)

        # Header + Driver Status Badge
        header = ctk.CTkFrame(
            self,
            fg_color=SURFACE_BENTO,
            border_color=BORDER_SUBTLE,
            border_width=1,
            corner_radius=18,
        )
        header.grid(row=0, column=0, sticky="ew", padx=14, pady=(14, 8))
        header.grid_columnconfigure(0, weight=1)

        top_row = ctk.CTkFrame(header, fg_color="transparent")
        top_row.grid(row=0, column=0, sticky="ew", padx=14, pady=(10, 4))

        self.status_dot = ctk.CTkLabel(
            top_row,
            text="●",
            font=ctk.CTkFont(size=13, weight="bold"),
            text_color=TEXT_SECONDARY,
        )
        self.status_dot.pack(side="left", padx=(0, 6))

        ctk.CTkLabel(
            top_row,
            text="PrismCam Video",
            font=ctk.CTkFont(size=17, weight="bold"),
            text_color=TEXT_PRIMARY,
        ).pack(side="left")

        self.status_pill = ctk.CTkLabel(
            top_row,
            text="STANDBY • 0 FPS",
            font=ctk.CTkFont(size=11, weight="bold"),
            text_color=TEXT_SECONDARY,
            fg_color=SURFACE_ELEVATED,
            corner_radius=10,
            padx=10,
            pady=4,
        )
        self.status_pill.pack(side="right")

        driver_row = ctk.CTkFrame(header, fg_color="transparent")
        driver_row.grid(row=1, column=0, sticky="ew", padx=14, pady=(0, 10))

        self.driver_badge = ctk.CTkLabel(
            driver_row,
            text="Checking driver...",
            font=ctk.CTkFont(size=11, weight="bold"),
            text_color=TEXT_SECONDARY,
        )
        self.driver_badge.pack(side="left")

        self.install_btn = ctk.CTkButton(
            driver_row,
            text="Install Driver",
            width=96,
            height=24,
            corner_radius=8,
            fg_color=SURFACE_ELEVATED,
            hover_color="#2A312E",
            border_width=1,
            border_color=BORDER_SUBTLE,
            text_color=LIME_ACCENT,
            font=ctk.CTkFont(size=11, weight="bold"),
            command=self._launch_driver_installer,
        )
        self.install_btn.pack(side="right")

        # Preview Stage Card
        preview_card = ctk.CTkFrame(
            self,
            fg_color=SURFACE_BENTO,
            border_color=BORDER_SUBTLE,
            border_width=1,
            corner_radius=20,
        )
        preview_card.grid(row=1, column=0, sticky="nsew", padx=14, pady=4)
        preview_card.grid_columnconfigure(0, weight=1)
        preview_card.grid_rowconfigure(0, weight=1)

        self.preview_label = ctk.CTkLabel(
            preview_card,
            text="Select Wi-Fi or USB (Wired) below\nand press Start to feed \"PrismCam Video\"",
            font=ctk.CTkFont(size=12),
            text_color=TEXT_SECONDARY,
            fg_color="#070808",
            corner_radius=14,
        )
        self.preview_label.grid(row=0, column=0, sticky="nsew", padx=10, pady=10)

        # Connection Mode Card (Wi-Fi / USB Tabs)
        conn_card = ctk.CTkFrame(
            self,
            fg_color=SURFACE_BENTO,
            border_color=BORDER_SUBTLE,
            border_width=1,
            corner_radius=20,
        )
        conn_card.grid(row=2, column=0, sticky="ew", padx=14, pady=6)
        conn_card.grid_columnconfigure(0, weight=1)

        self.mode_tabs = ctk.CTkTabview(
            conn_card,
            height=118,
            fg_color=SURFACE_BENTO,
            segmented_button_fg_color=BG_OBSIDIAN,
            segmented_button_selected_color=LIME_ACCENT,
            segmented_button_selected_hover_color=LIME_HOVER,
            segmented_button_unselected_color=SURFACE_ELEVATED,
            segmented_button_unselected_hover_color="#2A312E",
            text_color=BG_OBSIDIAN,
            text_color_disabled=TEXT_SECONDARY,
            corner_radius=14,
        )
        self.mode_tabs.grid(row=0, column=0, sticky="ew", padx=12, pady=(4, 10))
        wifi_tab = self.mode_tabs.add("Wi-Fi")
        usb_tab = self.mode_tabs.add("USB (Wired)")

        # Wi-Fi Tab Inputs
        wifi_tab.grid_columnconfigure(0, weight=3)
        wifi_tab.grid_columnconfigure(1, weight=1)

        ctk.CTkLabel(
            wifi_tab,
            text="Phone IP Address",
            font=ctk.CTkFont(size=11),
            text_color=TEXT_SECONDARY,
        ).grid(row=0, column=0, sticky="w", padx=(2, 6), pady=(4, 2))
        ctk.CTkLabel(
            wifi_tab,
            text="Port",
            font=ctk.CTkFont(size=11),
            text_color=TEXT_SECONDARY,
        ).grid(row=0, column=1, sticky="w", padx=(6, 2), pady=(4, 2))

        self.ip_entry = ctk.CTkEntry(
            wifi_tab,
            placeholder_text="192.168.1.42",
            height=36,
            corner_radius=10,
            fg_color=BG_OBSIDIAN,
            border_color=BORDER_SUBTLE,
            text_color=TEXT_PRIMARY,
        )
        self.ip_entry.insert(0, str(self.cfg.get("ip", "192.168.1.10")))
        self.ip_entry.grid(row=1, column=0, sticky="ew", padx=(2, 6), pady=(0, 2))
        self.ip_entry.bind("<Return>", lambda _e: self._toggle_stream())

        self.port_entry = ctk.CTkEntry(
            wifi_tab,
            placeholder_text="4747",
            height=36,
            corner_radius=10,
            fg_color=BG_OBSIDIAN,
            border_color=BORDER_SUBTLE,
            text_color=TEXT_PRIMARY,
        )
        self.port_entry.insert(0, str(self.cfg.get("port", "4747")))
        self.port_entry.grid(row=1, column=1, sticky="ew", padx=(6, 2), pady=(0, 2))

        # USB Tab Info
        adb_found = resolve_adb_path() is not None
        usb_status_msg = (
            "Bundled ADB ready • Connects via http://127.0.0.1:4747/video\nEnable USB Debugging on your phone before pressing Start."
            if adb_found
            else "adb.exe not found in adb_bin/. Place Google Platform Tools there for USB mode."
        )
        ctk.CTkLabel(
            usb_tab,
            text=usb_status_msg,
            font=ctk.CTkFont(size=11),
            text_color=LIME_ACCENT if adb_found else AMBER_WARN,
            justify="center",
        ).pack(expand=True, pady=12)

        saved_mode = self.cfg.get("mode", "Wi-Fi")
        if saved_mode in ("Wi-Fi", "USB (Wired)"):
            self.mode_tabs.set(saved_mode)

        # Controls Card (Start/Stop + Transforms)
        controls_card = ctk.CTkFrame(
            self,
            fg_color=SURFACE_BENTO,
            border_color=BORDER_SUBTLE,
            border_width=1,
            corner_radius=20,
        )
        controls_card.grid(row=3, column=0, sticky="ew", padx=14, pady=(2, 14))
        controls_card.grid_columnconfigure(0, weight=1)

        self.start_btn = ctk.CTkButton(
            controls_card,
            text="Start",
            height=46,
            corner_radius=14,
            fg_color=LIME_ACCENT,
            hover_color=LIME_HOVER,
            text_color=BG_OBSIDIAN,
            font=ctk.CTkFont(size=15, weight="bold"),
            command=self._toggle_stream,
        )
        self.start_btn.grid(row=0, column=0, sticky="ew", padx=14, pady=(14, 10))

        toggles_row = ctk.CTkFrame(controls_card, fg_color="transparent")
        toggles_row.grid(row=1, column=0, sticky="ew", padx=14, pady=(0, 8))

        self.flip_h_var = ctk.BooleanVar(value=self.worker.flip_h)
        self.flip_v_var = ctk.BooleanVar(value=self.worker.flip_v)
        self.preview_var = ctk.BooleanVar(value=self.worker.show_preview)

        ctk.CTkSwitch(
            toggles_row,
            text="Flip H",
            variable=self.flip_h_var,
            progress_color=LIME_ACCENT,
            button_color=TEXT_PRIMARY,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=11),
            command=self._sync_settings,
        ).pack(side="left", padx=(0, 10))

        ctk.CTkSwitch(
            toggles_row,
            text="Flip V",
            variable=self.flip_v_var,
            progress_color=LIME_ACCENT,
            button_color=TEXT_PRIMARY,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=11),
            command=self._sync_settings,
        ).pack(side="left", padx=(0, 10))

        ctk.CTkSwitch(
            toggles_row,
            text="Preview",
            variable=self.preview_var,
            progress_color=LIME_ACCENT,
            button_color=TEXT_PRIMARY,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=11),
            command=self._sync_settings,
        ).pack(side="right")

        bottom_row = ctk.CTkFrame(controls_card, fg_color="transparent")
        bottom_row.grid(row=2, column=0, sticky="ew", padx=14, pady=(0, 12))

        self.rotate_btn = ctk.CTkButton(
            bottom_row,
            text=f"Rotate {self.worker.rotation_steps * 90}°",
            width=108,
            height=30,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#2A312E",
            border_width=1,
            border_color=BORDER_SUBTLE,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=11, weight="bold"),
            command=self._rotate_video,
        )
        self.rotate_btn.pack(side="left")

        self.msg_label = ctk.CTkLabel(
            bottom_row,
            text="Shared Memory Ready" if self.shm_writer.available else self.shm_writer.error_message,
            font=ctk.CTkFont(size=11),
            text_color=TEXT_SECONDARY,
            anchor="e",
        )
        self.msg_label.pack(side="right", fill="x", expand=True, padx=(10, 0))

    def _refresh_driver_badge(self) -> None:
        if is_driver_registered():
            self.driver_badge.configure(
                text="● Driver Registered: PrismCam Video",
                text_color=LIME_ACCENT,
            )
            self.install_btn.configure(text="Reinstall")
        else:
            self.driver_badge.configure(
                text="● Driver Not Registered",
                text_color=AMBER_WARN,
            )
            self.install_btn.configure(text="Install Driver")

    def _launch_driver_installer(self) -> None:
        installer = find_installer_script("Install_Driver.bat")
        if installer is None:
            messagebox.showinfo(
                "Install PrismCam Video Driver",
                "Run Install_Driver.bat as Administrator from the PrismCam-PC-Client folder "
                "alongside PrismCamDriver_x64.dll and PrismCamDriver_x86.dll.\n\n"
                "Then restart OBS, Zoom, Discord, or your browser.",
            )
            return

        try:
            if IS_WINDOWS:
                os.startfile(str(installer))  # type: ignore[attr-defined]
            self.after(3000, self._refresh_driver_badge)
        except Exception as exc:
            messagebox.showerror("Installer Error", f"Could not launch Install_Driver.bat:\n{exc}")

    def _persist_current_config(self) -> None:
        self.cfg.update(
            {
                "ip": self.ip_entry.get().strip(),
                "port": self.port_entry.get().strip() or "4747",
                "mode": self.mode_tabs.get(),
                "flip_h": self.flip_h_var.get(),
                "flip_v": self.flip_v_var.get(),
                "rotation_steps": self.worker.rotation_steps,
                "show_preview": self.preview_var.get(),
            }
        )
        save_config(self.cfg)

    def _sync_settings(self) -> None:
        self.worker.flip_h = self.flip_h_var.get()
        self.worker.flip_v = self.flip_v_var.get()
        self.worker.show_preview = self.preview_var.get()
        if not self.worker.show_preview:
            self.preview_label.configure(
                image=None,
                text="Preview hidden (PrismCam Video stream stays active)",
            )
        self._persist_current_config()

    def _rotate_video(self) -> None:
        angle = self.worker.rotate_90()
        self.rotate_btn.configure(text=f"Rotate {angle}°")
        self._persist_current_config()

    def _toggle_stream(self) -> None:
        if self._streaming:
            self.worker.stop()
            self._streaming = False
            self.start_btn.configure(
                text="Start",
                fg_color=LIME_ACCENT,
                hover_color=LIME_HOVER,
                text_color=BG_OBSIDIAN,
            )
            self.preview_label.configure(
                image=None,
                text="Stopped. PrismCam Video is outputting matte standby.",
            )
            return

        mode = self.mode_tabs.get()
        raw_port = self.port_entry.get().strip() or "4747"
        try:
            port_num = int(raw_port)
            if not (1 <= port_num <= 65535):
                raise ValueError
        except ValueError:
            self.msg_label.configure(text="Invalid port number", text_color=LIVE_RED)
            return

        if mode == "USB (Wired)":
            stream_url = f"http://127.0.0.1:{port_num}/video"
            usb_port: Optional[int] = port_num
        else:
            stream_url = normalize_stream_url(self.ip_entry.get(), str(port_num))
            if not stream_url:
                self.msg_label.configure(text="Enter your phone IP address", text_color=LIVE_RED)
                return
            usb_port = None

        self._sync_settings()
        self.worker.start(stream_url, usb_port=usb_port)
        self._streaming = True
        self.start_btn.configure(
            text="Stop",
            fg_color=LIVE_RED,
            hover_color=LIVE_RED_HOVER,
            text_color=TEXT_PRIMARY,
        )

    def _ui_loop(self) -> None:
        snap = self.worker.get_snapshot()

        if self._streaming:
            dot_color = LIME_ACCENT if snap["connected"] else LIVE_RED
            self.status_dot.configure(text_color=dot_color)
            if snap["connected"]:
                self.status_pill.configure(
                    text=f"LIVE • {snap['resolution']} • {snap['fps']:.0f} FPS",
                    text_color=LIME_ACCENT,
                )
                self.msg_label.configure(
                    text=f"Streaming • {snap['bitrate_mbps']:.1f} Mbps",
                    text_color=LIME_ACCENT,
                )
            else:
                self.status_pill.configure(text="OFFLINE", text_color=LIVE_RED)
                self.msg_label.configure(text=snap["status"], text_color=AMBER_WARN)
        else:
            self.status_dot.configure(text_color=TEXT_SECONDARY)
            self.status_pill.configure(text="STANDBY • 0 FPS", text_color=TEXT_SECONDARY)

        frame_rgb = snap["frame"]
        if self._streaming and self.worker.show_preview and frame_rgb is not None:
            box_w = max(self.preview_label.winfo_width() - 8, 280)
            box_h = max(self.preview_label.winfo_height() - 8, 160)
            h, w = frame_rgb.shape[:2]
            scale = min(box_w / max(w, 1), box_h / max(h, 1))
            disp_w = max(int(w * scale), 1)
            disp_h = max(int(h * scale), 1)

            pil_img = Image.fromarray(frame_rgb)
            self._preview_ctk_image = ctk.CTkImage(
                light_image=pil_img,
                dark_image=pil_img,
                size=(disp_w, disp_h),
            )
            self.preview_label.configure(image=self._preview_ctk_image, text="")

        self.after(33, self._ui_loop)

    def _on_close(self) -> None:
        self._persist_current_config()
        self.worker.stop()
        self.shm_writer.close()
        self.destroy()


def main() -> None:
    app = PrismCamClientApp()
    app.mainloop()


if __name__ == "__main__":
    main()
