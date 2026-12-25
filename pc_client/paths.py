"""
Single-source-of-truth filesystem paths for installed PrismCam Windows App.
  - Writable runtime data (config.json, logs, Screenshots): strictly %LOCALAPPDATA%\\PrismCam
  - Read-only bundled resources (assets/, adb_bin/, driver DLLs): installation directory
    beside PrismCam-Client.exe (C:\\Program Files\\PrismCam).
  - ZERO portable mode, ZERO %APPDATA% roaming, ZERO UAC VirtualStore writes.
"""

from __future__ import annotations

import os
import sys
from pathlib import Path


def get_install_dir() -> Path:
    if getattr(sys, "frozen", False):
        return Path(os.path.dirname(os.path.abspath(sys.executable)))
    return Path(os.path.dirname(os.path.abspath(__file__)))


def get_data_dir() -> Path:
    local_app_data = os.environ.get("LOCALAPPDATA")
    if local_app_data:
        target = Path(local_app_data) / "PrismCam"
    else:
        # Cross-platform fallback for tests/non-Windows
        target = Path.home() / ".prismcam"
    try:
        target.mkdir(parents=True, exist_ok=True)
    except OSError:
        pass
    return target


def get_config_file() -> Path:
    return get_data_dir() / "config.json"


def get_log_file() -> Path:
    return get_data_dir() / "prismcam.log"


def get_default_screenshots_dir() -> str:
    return str(get_data_dir() / "Screenshots")
