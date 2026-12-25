"""
Portable configuration storage for PrismCam PC Client.
Stores all settings, sources, and hotkeys in `prismcam_portable_config.json`
directly beside PrismCam-Client.exe (or script directory when run from source).
No %APPDATA% dependency.
"""

from __future__ import annotations

import copy
import json
import os
import sys
import uuid
from pathlib import Path
from typing import Any

CONFIG_FILENAME = "prismcam_portable_config.json"


def get_app_base_dir() -> Path:
    if getattr(sys, "frozen", False):
        return Path(os.path.dirname(os.path.abspath(sys.executable)))
    return Path(os.path.dirname(os.path.abspath(__file__)))


def get_config_path() -> Path:
    return get_app_base_dir() / CONFIG_FILENAME


def get_default_screenshots_dir() -> str:
    return str(get_app_base_dir() / "Screenshots")


def make_default_source(
    name: str = "My Phone (Wi-Fi)",
    mode: str = "wifi",
    ip: str = "192.168.1.10",
    port: int = 4747,
) -> dict[str, Any]:
    return {
        "id": uuid.uuid4().hex[:10],
        "name": name,
        "mode": mode,          # "wifi" | "usb"
        "ip": ip,
        "port": port,
        "visible": True,
        "locked": False,
        "flip_h": False,
        "flip_v": False,
        "rotation_steps": 0,   # 0, 1 (90), 2 (180), 3 (270)
        "brightness": 0,       # -100..100
        "contrast": 0,         # -100..100
        "saturation": 0,       # -100..100
        "zoom": 100,           # 100..300 (%)
        "usb_auto_connect": True,
        "audio_volume": 100,   # 0..100
        "audio_muted": True,   # Mic OFF by default
    }


def default_config() -> dict[str, Any]:
    wifi_src = make_default_source("My Phone (Wi-Fi)", mode="wifi", ip="192.168.1.10", port=4747)
    usb_src = make_default_source("USB Phone (ADB)", mode="usb", ip="127.0.0.1", port=4747)
    return {
        "general": {
            "language": "English",
            "theme": "Prism Lime",       # Default across Android & PC
            "screenshots_dir": get_default_screenshots_dir(),
            "hide_from_capture": False,
            "minimize_to_tray_on_start": False,
            "minimize_to_tray_always": False,
            "always_on_top": False,
            "show_controls": True,
            "show_audio_mixer": True,
            "show_status_bar": True,
            "preview_enabled": True,
        },
        "audio": {
            "sample_rate": 48000,        # 48000 | 44100
            "decay_rate": "Medium",      # "Fast" | "Medium" | "Slow"
            "peak_meter_type": "Sample Peak",  # "Sample Peak" | "True Peak"
            "monitoring_device": "Default",
            "disable_ducking": True,
        },
        "video": {
            "base_resolution": "1920x1080",  # 1280x720 | 1920x1080 | 2560x1440 (USB) | 3840x2160 (USB)
            "target_fps": 60,                # 24 | 30 | 60
            "codec": "Auto",                 # "Auto" | "H264" | "MJPEG"
            "smart_quality": True,
            "quality_preset": "Balanced",    # "Low" | "Balanced" | "Ultra"
            "low_cpu_headless": False,
        },
        "advanced": {
            "process_priority": "Normal",   # "Normal" | "Above Normal" | "High"
            "renderer": "Direct3D 11",      # "Direct3D 11" | "OpenGL"
            "bind_ip": "Default",
        },
        "hotkeys": {
            "show_window": "",
            "hide_window": "",
            "start_virtual_cam": "",
            "stop_virtual_cam": "",
            "enable_preview": "",
            "disable_preview": "",
            "screenshot_output": "",
            "screenshot_source": "",
            "sources": {},
        },
        "sources": [wifi_src, usb_src],
        "selected_source_id": wifi_src["id"],
    }


def _deep_merge(defaults: dict[str, Any], loaded: dict[str, Any]) -> dict[str, Any]:
    merged = copy.deepcopy(defaults)
    for key, val in loaded.items():
        if key in merged and isinstance(merged[key], dict) and isinstance(val, dict):
            merged[key] = _deep_merge(merged[key], val)
        else:
            merged[key] = val
    return merged


def load_config() -> dict[str, Any]:
    defaults = default_config()
    path = get_config_path()
    if not path.is_file():
        return defaults
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(raw, dict):
            return defaults
        cfg = _deep_merge(defaults, raw)
        if not isinstance(cfg.get("sources"), list) or not cfg["sources"]:
            cfg["sources"] = defaults["sources"]
            cfg["selected_source_id"] = defaults["selected_source_id"]
        else:
            # Ensure every source has all required fields
            template = make_default_source()
            normalized = []
            for src in cfg["sources"]:
                if isinstance(src, dict):
                    item = copy.deepcopy(template)
                    item.update(src)
                    if not item.get("id"):
                        item["id"] = uuid.uuid4().hex[:10]
                    normalized.append(item)
            if not normalized:
                normalized = defaults["sources"]
            cfg["sources"] = normalized
            ids = {s["id"] for s in normalized}
            if cfg.get("selected_source_id") not in ids:
                cfg["selected_source_id"] = normalized[0]["id"]
        return cfg
    except Exception:
        return defaults


def save_config(cfg: dict[str, Any]) -> bool:
    try:
        path = get_config_path()
        tmp_path = path.with_suffix(".tmp")
        tmp_path.write_text(json.dumps(cfg, indent=2), encoding="utf-8")
        os.replace(tmp_path, path)
        return True
    except Exception:
        return False
