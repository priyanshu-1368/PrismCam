"""
Portable configuration storage for PrismCam v3.0 Studio PC Client.
Stores all settings, sources, transforms, filters, and hotkeys in
`prismcam_portable_config.json` directly beside PrismCam-Client.exe.
Zero %APPDATA% dependency. Fixed crisp quality profiles only.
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


def make_default_transform() -> dict[str, Any]:
    return {
        "pos_x": 0.0,
        "pos_y": 0.0,
        "rotation": 0.0,
        "scale_x": 1.0,
        "scale_y": 1.0,
        "width": 1920,
        "height": 1080,
        "pos_align": "Center",
        "bbox_type": "Scale to inner bounds",
        "bbox_align": "Center",
        "bbox_w": 1920,
        "bbox_h": 1080,
        "crop_left": 0,
        "crop_right": 0,
        "crop_top": 0,
        "crop_bottom": 0,
        "flip_h": False,
        "flip_v": False,
    }


def make_default_filter(filter_type: str, name: str | None = None) -> dict[str, Any]:
    fid = uuid.uuid4().hex[:8]
    defaults: dict[str, dict[str, Any]] = {
        "Color Correction": {
            "gamma": 0.0,           # -3.0 .. 3.0
            "contrast": 0.0,        # -2.0 .. 2.0
            "brightness": 0.0,      # -1.0 .. 1.0
            "saturation": 0.0,      # -1.0 .. 5.0
            "hue_shift": 0.0,       # -180.0 .. 180.0 (STRICT 0.00 default!)
            "opacity": 1.0,         # 0.0 .. 1.0
            "color_multiply": "#FFFFFF",
            "color_add": "#000000",
        },
        "Chroma Key": {
            "key_color": "#00FF00",
            "similarity": 400,
            "smoothness": 80,
            "spill": 100,
            "opacity": 1.0,
        },
        "Color Key": {
            "key_color": "#00FF00",
            "similarity": 80,
            "smoothness": 1,
            "opacity": 1.0,
        },
        "Luma Key": {
            "luma_max": 1.0,
            "luma_max_smooth": 0.0,
            "luma_min": 0.0,
            "luma_min_smooth": 0.0,
        },
        "Crop/Pad": {
            "left": 0,
            "top": 0,
            "right": 0,
            "bottom": 0,
            "relative": True,
        },
        "Sharpen": {
            "sharpness": 0.08,      # 0.0 .. 1.0
        },
        "Scroll": {
            "speed_x": 0.0,
            "speed_y": 0.0,
            "loop": True,
        },
        "Apply LUT": {
            "path": "",
            "amount": 1.0,
        },
        "Image Mask/Blend": {
            "path": "",
            "type": "Alpha Mask (Color Channel)",
            "opacity": 1.0,
        },
        "Render Delay": {
            "delay_ms": 0,
        },
        "Scaling/Aspect Ratio": {
            "resolution": "Base",
            "filter": "Bicubic",
        },
        # Audio / Video filters
        "Compressor": {"ratio": 10.0, "threshold_db": -18.0, "attack_ms": 6, "release_ms": 60, "output_gain_db": 0.0},
        "Expander": {"ratio": 2.0, "threshold_db": -40.0, "attack_ms": 10, "release_ms": 50, "output_gain_db": 0.0},
        "Gain": {"gain_db": 0.0},
        "Invert Polarity": {},
        "Limiter": {"threshold_db": -6.0, "release_ms": 60},
        "Noise Gate": {"close_threshold_db": -32.0, "open_threshold_db": -26.0, "attack_ms": 25, "hold_ms": 200, "release_ms": 150},
        "Noise Suppression": {"method": "RNNoise", "suppress_db": -30},
        "Video Delay (Async)": {"delay_ms": 0},
    }
    return {
        "id": fid,
        "type": filter_type,
        "name": name or filter_type,
        "enabled": True,
        "params": copy.deepcopy(defaults.get(filter_type, {})),
    }


def make_default_source(
    name: str = "My Phone (Wi-Fi)",
    mode: str = "wifi",
    ip: str = "192.168.1.10",
    port: int = 4747,
    source_type: str = "phone",
) -> dict[str, Any]:
    return {
        "id": uuid.uuid4().hex[:10],
        "name": name,
        "type": source_type,       # "phone" | "color" | "image" | "text"
        "mode": mode,              # "wifi" | "usb"
        "ip": ip,
        "port": port,
        "device_label": "",
        "resolution": "1920x1080",
        "video_format": "H264",    # "H264" | "MJPEG"
        "hw_accel": True,
        "enable_audio": False,
        "color_hex": "#1D4ED8",
        "image_path": "",
        "text_content": "PrismCam Studio",
        "visible": True,
        "locked": False,
        "hide_in_mixer": False,
        "row_color": "",
        "usb_auto_connect": True,
        "audio_volume": 100,       # 0..100
        "audio_muted": True,       # STRICTLY OFF by default
        "transform": make_default_transform(),
        "av_filters": [],
        "effect_filters": [],
    }


def default_config() -> dict[str, Any]:
    wifi_src = make_default_source("My Phone (Wi-Fi)", mode="wifi", ip="192.168.1.10", port=4747)
    usb_src = make_default_source("USB Phone (ADB)", mode="usb", ip="127.0.0.1", port=4747)
    return {
        "general": {
            "language": "English",
            "theme": "Prism Lime",
            "screenshots_dir": get_default_screenshots_dir(),
            "hide_from_capture": False,
            "minimize_to_tray_on_start": False,
            "minimize_to_tray_always": False,
            "always_on_top": False,
            "show_controls": True,
            "show_controls_dock": True,
            "suppress_dock_close_hint": False,
            "show_audio_mixer": True,
            "show_status_bar": True,
            "preview_enabled": True,
        },
        "audio": {
            "sample_rate": 48000,
            "decay_rate": "Medium",
            "peak_meter_type": "Sample Peak",
            "monitoring_device": "Default",
            "disable_ducking": True,
        },
        "video": {
            "base_resolution": "1920x1080",
            "target_fps": 60,
            "codec": "H264",                # "H264" | "MJPEG" | "Auto"
            "quality_preset": "High",       # Static: "Standard" | "High" | "Ultra"
            "low_cpu_headless": False,
        },
        "advanced": {
            "process_priority": "Normal",
            "renderer": "OpenGL (GPU Shader)",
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
        cfg.get("video", {}).pop("adaptive_q", None)

        if not isinstance(cfg.get("sources"), list) or not cfg["sources"]:
            cfg["sources"] = defaults["sources"]
            cfg["selected_source_id"] = defaults["selected_source_id"]
        else:
            template = make_default_source()
            normalized = []
            for src in cfg["sources"]:
                if isinstance(src, dict):
                    item = _deep_merge(template, src)
                    if not item.get("id"):
                        item["id"] = uuid.uuid4().hex[:10]
                    # Guarantee Hue Shift defaults to 0.0 if missing
                    for flt in item.get("effect_filters", []):
                        if isinstance(flt, dict) and flt.get("type") == "Color Correction":
                            flt.setdefault("params", {}).setdefault("hue_shift", 0.0)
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
