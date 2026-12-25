"""
Installed-app configuration storage & single-source-of-truth filter state evaluator
for PrismCam v3.1.
All writable data lives strictly in %LOCALAPPDATA%\\PrismCam\\config.json (via paths.py).
"""

from __future__ import annotations

import copy
import json
import math
import os
import uuid
from typing import Any, Optional

from paths import get_config_file, get_default_screenshots_dir


def get_config_path():
    return get_config_file()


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
            "gamma": 0.0,
            "contrast": 0.0,
            "brightness": 0.0,
            "saturation": 0.0,
            "hue_shift": 0.0,
            "opacity": 1.0,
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
            "sharpness": 0.08,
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


def _hex_to_rgb_tuple(hex_str: str, fallback: tuple[float, float, float]) -> tuple[float, float, float]:
    s = str(hex_str or "").strip().lstrip("#")
    if len(s) != 6:
        return fallback
    try:
        return (int(s[0:2], 16) / 255.0, int(s[2:4], 16) / 255.0, int(s[4:6], 16) / 255.0)
    except ValueError:
        return fallback


def recompute_effective_filter_state(source: Optional[dict[str, Any]]) -> dict[str, Any]:
    """
    SINGLE SOURCE OF TRUTH for ALL video/audio filter state!
    1. FIRST resets every single parameter back to exact identity defaults.
    2. THEN iterates ONLY over remaining filters where enabled == True.
    Guarantees deleting or disabling a filter vanishes instantaneously with zero ghost state.
    """
    state: dict[str, Any] = {
        # Video Color Correction identity defaults
        "gamma": 0.0,
        "contrast": 0.0,
        "brightness": 0.0,
        "saturation": 0.0,
        "hue_shift": 0.0,
        "hue_rad": 0.0,
        "opacity": 1.0,
        "color_multiply": (1.0, 1.0, 1.0),
        "color_add": (0.0, 0.0, 0.0),
        # Crop / Pad
        "crop_left": 0,
        "crop_right": 0,
        "crop_top": 0,
        "crop_bottom": 0,
        # Keys
        "chroma_key_enabled": False,
        "chroma_color": (0.0, 1.0, 0.0),
        "chroma_sim": 0.4,
        "chroma_smooth": 0.08,
        "chroma_spill": 0.1,
        "color_key_enabled": False,
        "color_key_color": (0.0, 1.0, 0.0),
        "color_key_sim": 0.08,
        "color_key_smooth": 0.01,
        "luma_key_enabled": False,
        "luma_min": 0.0,
        "luma_min_smooth": 0.0,
        "luma_max": 1.0,
        "luma_max_smooth": 0.0,
        # Effects
        "sharpen": 0.0,
        "scroll_x": 0.0,
        "scroll_y": 0.0,
        "lut_enabled": False,
        "lut_path": "",
        "lut_amount": 1.0,
        "render_delay_ms": 0,
        # Audio
        "gain_db": 0.0,
        "noise_suppression": False,
        "noise_gate": False,
        "invert_polarity": False,
    }

    if not source:
        return state

    # Merge effect filters cleanly (only enabled == True)
    for flt in source.get("effect_filters", []):
        if not isinstance(flt, dict) or not flt.get("enabled", True):
            continue
        ftype = flt.get("type", "")
        p = flt.get("params", {}) or {}
        if ftype == "Color Correction":
            state["gamma"] = float(p.get("gamma", 0.0))
            state["contrast"] = float(p.get("contrast", 0.0))
            state["brightness"] = float(p.get("brightness", 0.0))
            state["saturation"] = float(p.get("saturation", 0.0))
            hs = float(p.get("hue_shift", 0.0))
            state["hue_shift"] = hs
            state["hue_rad"] = math.radians(hs)
            state["opacity"] *= float(p.get("opacity", 1.0))
            state["color_multiply"] = _hex_to_rgb_tuple(p.get("color_multiply", "#FFFFFF"), (1.0, 1.0, 1.0))
            state["color_add"] = _hex_to_rgb_tuple(p.get("color_add", "#000000"), (0.0, 0.0, 0.0))
        elif ftype == "Chroma Key":
            state["chroma_key_enabled"] = True
            state["chroma_color"] = _hex_to_rgb_tuple(p.get("key_color", "#00FF00"), (0.0, 1.0, 0.0))
            state["chroma_sim"] = float(p.get("similarity", 400)) / 1000.0
            state["chroma_smooth"] = float(p.get("smoothness", 80)) / 1000.0
            state["chroma_spill"] = float(p.get("spill", 100)) / 1000.0
            state["opacity"] *= float(p.get("opacity", 1.0))
        elif ftype == "Color Key":
            state["color_key_enabled"] = True
            state["color_key_color"] = _hex_to_rgb_tuple(p.get("key_color", "#00FF00"), (0.0, 1.0, 0.0))
            state["color_key_sim"] = float(p.get("similarity", 80)) / 1000.0
            state["color_key_smooth"] = float(p.get("smoothness", 1)) / 1000.0
            state["opacity"] *= float(p.get("opacity", 1.0))
        elif ftype == "Luma Key":
            state["luma_key_enabled"] = True
            state["luma_min"] = float(p.get("luma_min", 0.0))
            state["luma_min_smooth"] = float(p.get("luma_min_smooth", 0.0))
            state["luma_max"] = float(p.get("luma_max", 1.0))
            state["luma_max_smooth"] = float(p.get("luma_max_smooth", 0.0))
        elif ftype == "Crop/Pad":
            state["crop_left"] += max(0, int(p.get("left", 0)))
            state["crop_top"] += max(0, int(p.get("top", 0)))
            state["crop_right"] += max(0, int(p.get("right", 0)))
            state["crop_bottom"] += max(0, int(p.get("bottom", 0)))
        elif ftype == "Sharpen":
            state["sharpen"] = max(0.0, min(1.0, float(p.get("sharpness", 0.08))))
        elif ftype == "Scroll":
            state["scroll_x"] += float(p.get("speed_x", 0.0))
            state["scroll_y"] += float(p.get("speed_y", 0.0))
        elif ftype == "Apply LUT":
            lp = str(p.get("path", "")).strip()
            if lp:
                state["lut_enabled"] = True
                state["lut_path"] = lp
                state["lut_amount"] = float(p.get("amount", 1.0))
        elif ftype == "Render Delay":
            state["render_delay_ms"] = max(0, int(p.get("delay_ms", 0)))

    # Audio/Video filters
    for flt in source.get("av_filters", []):
        if not isinstance(flt, dict) or not flt.get("enabled", True):
            continue
        ftype = flt.get("type", "")
        p = flt.get("params", {}) or {}
        if ftype == "Gain":
            state["gain_db"] += float(p.get("gain_db", 0.0))
        elif ftype == "Noise Suppression":
            state["noise_suppression"] = True
        elif ftype == "Noise Gate":
            state["noise_gate"] = True
        elif ftype == "Invert Polarity":
            state["invert_polarity"] = not state["invert_polarity"]
        elif ftype == "Video Delay (Async)":
            state["render_delay_ms"] = max(state["render_delay_ms"], max(0, int(p.get("delay_ms", 0))))

    source["_effective_filters"] = state
    return state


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
        "type": source_type,
        "mode": mode,
        "ip": ip,
        "port": port,
        "device_label": "",
        "resolution": "1920x1080",
        "video_format": "H264",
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
        "audio_volume": 100,
        "audio_muted": True,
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
            "codec": "H264",
            "quality_preset": "High",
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
    path = get_config_file()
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
            template = make_default_source()
            normalized = []
            for src in cfg["sources"]:
                if isinstance(src, dict):
                    item = _deep_merge(template, src)
                    if not item.get("id"):
                        item["id"] = uuid.uuid4().hex[:10]
                    recompute_effective_filter_state(item)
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
        path = get_config_file()
        path.parent.mkdir(parents=True, exist_ok=True)
        # Strip transient runtime cache key before serializing
        clean = copy.deepcopy(cfg)
        for src in clean.get("sources", []):
            if isinstance(src, dict):
                src.pop("_effective_filters", None)
        tmp_path = path.with_suffix(".tmp")
        tmp_path.write_text(json.dumps(clean, indent=2), encoding="utf-8")
        os.replace(tmp_path, path)
        return True
    except Exception:
        return False
