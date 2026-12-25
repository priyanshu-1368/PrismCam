"""
Windows/portable system utilities for PrismCam PC Client:
  - Icon & asset resolution (portable EXE, _MEIPASS, source tree)
  - DirectShow "PrismCam Video" driver registry check & installer launcher
  - Bundled ADB USB detection and tcp:4747 forwarding
  - Local network interface discovery
  - Screen-capture hiding (WDA_EXCLUDEFROMCAPTURE)
  - Process priority control
"""

from __future__ import annotations

import ctypes
import os
import shutil
import socket
import subprocess
import sys
from pathlib import Path
from typing import Optional

from config_manager import get_app_base_dir

IS_WINDOWS = sys.platform == "win32"
CREATE_NO_WINDOW = 0x08000000 if IS_WINDOWS else 0

DRIVER_CLSID = r"{7B4D9C2E-3E8A-4F61-9A2D-5C8E1B4F7A90}"
VIDEO_INPUT_CATEGORY_CLSID = r"{860BB310-5D01-11d0-BD3B-00A0C911CE86}"
APP_USER_MODEL_ID = "com.prismcam.client"

# Windows API constants
WDA_NONE = 0x00000000
WDA_EXCLUDEFROMCAPTURE = 0x00000011

try:
    import winreg
except ImportError:  # pragma: no cover
    winreg = None  # type: ignore[assignment]


def set_windows_app_id() -> None:
    """Must be called BEFORE creating QApplication so Windows Taskbar shows PrismCam icon."""
    if not IS_WINDOWS:
        return
    try:
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(APP_USER_MODEL_ID)
    except Exception:
        pass


def resolve_asset_path(filename: str) -> Optional[Path]:
    """Resolves asset path beside EXE, inside PyInstaller _MEIPASS, or in source tree."""
    candidates: list[Path] = [
        get_app_base_dir() / "assets" / filename,
    ]
    if getattr(sys, "frozen", False):
        meipass = getattr(sys, "_MEIPASS", None)
        if meipass:
            candidates.append(Path(meipass) / "assets" / filename)
        candidates.append(Path(sys.executable).resolve().parent / "_internal" / "assets" / filename)
    candidates.append(Path(__file__).resolve().parent / "assets" / filename)

    for path in candidates:
        if path.is_file():
            return path
    return None


def get_driver_status() -> tuple[bool, str]:
    """Checks both COM CLSID and DirectShow VideoInputDeviceCategory registrations."""
    if not IS_WINDOWS or winreg is None:
        return False, "Windows DirectShow registry check unavailable on this OS."

    views = [winreg.KEY_READ]
    if hasattr(winreg, "KEY_WOW64_64KEY"):
        views.append(winreg.KEY_READ | winreg.KEY_WOW64_64KEY)

    clsid_ok = False
    cat_ok = False
    dll_path = ""

    for view in views:
        if not clsid_ok:
            try:
                with winreg.OpenKey(winreg.HKEY_CLASSES_ROOT, rf"CLSID\{DRIVER_CLSID}\InprocServer32", 0, view) as key:
                    val, _ = winreg.QueryValueEx(key, None)
                    dll_path = str(val)
                    clsid_ok = True
            except OSError:
                pass
        if not cat_ok:
            try:
                sub = rf"SOFTWARE\Classes\CLSID\{VIDEO_INPUT_CATEGORY_CLSID}\Instance\{DRIVER_CLSID}"
                with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, sub, 0, view):
                    cat_ok = True
            except OSError:
                pass

    if clsid_ok and cat_ok:
        exists_note = "" if (dll_path and os.path.isfile(dll_path)) else " (check DLL path)"
        return True, f"Registered{exists_note}: {dll_path or 'PrismCam Video'}"
    if clsid_ok or cat_ok:
        return False, "Partially registered. Run Install_Driver.bat as Administrator."
    return False, "Driver not registered. Run Install_Driver.bat as Administrator."


def get_driver_arch_status() -> dict[str, bool]:
    """Reports separate x64 and x86 COM CLSID registrations."""
    result = {"x64": False, "x86": False}
    if not IS_WINDOWS or winreg is None:
        return result
    if hasattr(winreg, "KEY_WOW64_64KEY"):
        try:
            with winreg.OpenKey(
                winreg.HKEY_CLASSES_ROOT,
                rf"CLSID\{DRIVER_CLSID}\InprocServer32",
                0,
                winreg.KEY_READ | winreg.KEY_WOW64_64KEY,
            ):
                result["x64"] = True
        except OSError:
            pass
    if hasattr(winreg, "KEY_WOW64_32KEY"):
        try:
            with winreg.OpenKey(
                winreg.HKEY_CLASSES_ROOT,
                rf"CLSID\{DRIVER_CLSID}\InprocServer32",
                0,
                winreg.KEY_READ | winreg.KEY_WOW64_32KEY,
            ):
                result["x86"] = True
        except OSError:
            pass
    return result


def find_driver_installer(name: str = "Install_Driver.bat") -> Optional[Path]:
    candidates = [
        get_app_base_dir() / name,
        get_app_base_dir() / "scripts" / name,
        Path(__file__).resolve().parent / name,
        Path(__file__).resolve().parent / "scripts" / name,
    ]
    for path in candidates:
        if path.is_file():
            return path
    return None


def launch_driver_installer(name: str = "Install_Driver.bat") -> tuple[bool, str]:
    path = find_driver_installer(name)
    if path is None:
        return False, f"{name} was not found beside PrismCam-Client.exe."
    try:
        if IS_WINDOWS:
            os.startfile(str(path))  # type: ignore[attr-defined]
            return True, f"Launched {path}"
        return False, f"Please run {path} on Windows as Administrator."
    except Exception as exc:
        return False, f"Failed to launch {name}: {exc}"


def resolve_adb_path() -> Optional[str]:
    candidates: list[Path] = [
        get_app_base_dir() / "adb_bin" / "adb.exe",
    ]
    if getattr(sys, "frozen", False):
        meipass = getattr(sys, "_MEIPASS", None)
        if meipass:
            candidates.append(Path(meipass) / "adb_bin" / "adb.exe")
        candidates.append(Path(sys.executable).resolve().parent / "_internal" / "adb_bin" / "adb.exe")
    candidates.append(Path(__file__).resolve().parent / "adb_bin" / "adb.exe")

    for path in candidates:
        if path.is_file():
            return str(path)
    return shutil.which("adb")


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
        return False, "Bundled adb.exe missing. Ensure adb_bin/ is beside PrismCam-Client.exe."

    rc, stdout, stderr = run_adb_command(adb_path, ["devices"])
    if rc != 0:
        return False, f"ADB error: {stderr or stdout or 'unable to query devices'}"

    lines = [line.strip() for line in stdout.splitlines()[1:] if line.strip()]
    if not lines:
        return False, "No USB phone found. Enable USB Debugging and connect cable."

    authorized: list[str] = []
    unauthorized: list[str] = []
    for line in lines:
        parts = line.split()
        if len(parts) >= 2:
            if parts[1] == "device":
                authorized.append(parts[0])
            elif parts[1] == "unauthorized":
                unauthorized.append(parts[0])

    if not authorized:
        if unauthorized:
            return False, "USB Debugging unauthorized — tap 'Allow' on your phone."
        return False, "USB phone offline — replug cable and retry."

    rc_fwd, out_fwd, err_fwd = run_adb_command(
        adb_path,
        ["forward", f"tcp:{port}", f"tcp:{port}"],
    )
    if rc_fwd != 0:
        return False, f"adb forward failed: {err_fwd or out_fwd}"

    return True, f"USB forwarded tcp:{port} ({authorized[0]})"


def list_local_ipv4_interfaces() -> list[str]:
    ips = ["Default"]
    seen: set[str] = set()
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if ip and ip not in seen and not ip.startswith("169.254."):
                seen.add(ip)
                ips.append(ip)
    except Exception:
        pass
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            primary = s.getsockname()[0]
            if primary and primary not in seen:
                ips.append(primary)
    except Exception:
        pass
    return ips


def apply_window_capture_exclusion(hwnd: int, exclude: bool) -> bool:
    """Calls SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE) on Windows 10 2004+/11."""
    if not IS_WINDOWS or not hwnd:
        return False
    try:
        user32 = ctypes.windll.user32
        user32.SetWindowDisplayAffinity.argtypes = [ctypes.c_void_p, ctypes.c_uint]
        user32.SetWindowDisplayAffinity.restype = ctypes.c_int
        affinity = WDA_EXCLUDEFROMCAPTURE if exclude else WDA_NONE
        return bool(user32.SetWindowDisplayAffinity(ctypes.c_void_p(hwnd), affinity))
    except Exception:
        return False


def apply_process_priority(priority_label: str) -> None:
    if not IS_WINDOWS:
        return
    mapping = {
        "Normal": 0x00000020,        # NORMAL_PRIORITY_CLASS
        "Above Normal": 0x00008000,  # ABOVE_NORMAL_PRIORITY_CLASS
        "High": 0x00000080,          # HIGH_PRIORITY_CLASS
    }
    cls = mapping.get(priority_label, 0x00000020)
    try:
        kernel32 = ctypes.windll.kernel32
        kernel32.GetCurrentProcess.restype = ctypes.c_void_p
        kernel32.SetPriorityClass.argtypes = [ctypes.c_void_p, ctypes.c_uint]
        handle = kernel32.GetCurrentProcess()
        kernel32.SetPriorityClass(handle, cls)
    except Exception:
        pass
