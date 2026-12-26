"""
Installed-app configuration storage & single-source-of-truth GPU filter engine
for PrismCam v3.3.
All writable data lives strictly in %LOCALAPPDATA%\\PrismCam\\config.json (via paths.py).
ONLY 100% real, live-rendered GPU/vectorized filters are included (zero fake/ghost filters).
"""

from __future__ import annotations

import copy
import json
import math
import os
import time
import uuid
from typing import Any, Optional

import numpy as np

from paths import get_config_file, get_default_screenshots_dir

REAL_EFFECT_FILTER_TYPES = [
    "Color Correction",
    "Chroma Key",
    "Color Key",
    "Luma Key",
    "Crop/Pad",
    "Sharpen",
    "Scroll",
]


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
            "sharpness": 0.25,
        },
        "Scroll": {
            "speed_x": 0.0,
            "speed_y": 0.0,
            "loop": True,
        },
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
    SINGLE SOURCE OF TRUTH for ALL live filter state.
    1. Resets EVERY parameter to exact identity defaults.
    2. Iterates ONLY over remaining enabled == True filters in REAL_EFFECT_FILTER_TYPES.
    """
    state: dict[str, Any] = {
        "gamma": 0.0,
        "contrast": 0.0,
        "brightness": 0.0,
        "saturation": 0.0,
        "hue_shift": 0.0,
        "hue_rad": 0.0,
        "opacity": 1.0,
        "color_multiply": (1.0, 1.0, 1.0),
        "color_add": (0.0, 0.0, 0.0),
        "crop_left": 0,
        "crop_right": 0,
        "crop_top": 0,
        "crop_bottom": 0,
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
        "sharpen": 0.0,
        "scroll_x": 0.0,
        "scroll_y": 0.0,
        "has_active_filters": False,
    }

    if not source:
        return state

    any_active = False
    for flt in source.get("effect_filters", []):
        if not isinstance(flt, dict) or not flt.get("enabled", True):
            continue
        ftype = flt.get("type", "")
        if ftype not in REAL_EFFECT_FILTER_TYPES:
            continue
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
            if (
                abs(state["gamma"]) > 1e-4
                or abs(state["contrast"]) > 1e-4
                or abs(state["brightness"]) > 1e-4
                or abs(state["saturation"]) > 1e-4
                or abs(state["hue_shift"]) > 1e-4
                or abs(state["opacity"] - 1.0) > 1e-4
                or state["color_multiply"] != (1.0, 1.0, 1.0)
                or state["color_add"] != (0.0, 0.0, 0.0)
            ):
                any_active = True
        elif ftype == "Chroma Key":
            state["chroma_key_enabled"] = True
            state["chroma_color"] = _hex_to_rgb_tuple(p.get("key_color", "#00FF00"), (0.0, 1.0, 0.0))
            state["chroma_sim"] = float(p.get("similarity", 400)) / 1000.0
            state["chroma_smooth"] = float(p.get("smoothness", 80)) / 1000.0
            state["chroma_spill"] = float(p.get("spill", 100)) / 1000.0
            state["opacity"] *= float(p.get("opacity", 1.0))
            any_active = True
        elif ftype == "Color Key":
            state["color_key_enabled"] = True
            state["color_key_color"] = _hex_to_rgb_tuple(p.get("key_color", "#00FF00"), (0.0, 1.0, 0.0))
            state["color_key_sim"] = float(p.get("similarity", 80)) / 1000.0
            state["color_key_smooth"] = float(p.get("smoothness", 1)) / 1000.0
            state["opacity"] *= float(p.get("opacity", 1.0))
            any_active = True
        elif ftype == "Luma Key":
            state["luma_key_enabled"] = True
            state["luma_min"] = float(p.get("luma_min", 0.0))
            state["luma_min_smooth"] = float(p.get("luma_min_smooth", 0.0))
            state["luma_max"] = float(p.get("luma_max", 1.0))
            state["luma_max_smooth"] = float(p.get("luma_max_smooth", 0.0))
            any_active = True
        elif ftype == "Crop/Pad":
            state["crop_left"] += max(0, int(p.get("left", 0)))
            state["crop_top"] += max(0, int(p.get("top", 0)))
            state["crop_right"] += max(0, int(p.get("right", 0)))
            state["crop_bottom"] += max(0, int(p.get("bottom", 0)))
            if state["crop_left"] or state["crop_top"] or state["crop_right"] or state["crop_bottom"]:
                any_active = True
        elif ftype == "Sharpen":
            state["sharpen"] = max(0.0, min(1.0, float(p.get("sharpness", 0.25))))
            if state["sharpen"] > 1e-4:
                any_active = True
        elif ftype == "Scroll":
            state["scroll_x"] += float(p.get("speed_x", 0.0))
            state["scroll_y"] += float(p.get("speed_y", 0.0))
            if abs(state["scroll_x"]) > 1e-4 or abs(state["scroll_y"]) > 1e-4:
                any_active = True

    state["has_active_filters"] = any_active
    source["_effective_filters"] = state
    return state


def has_active_transform(source: Optional[dict[str, Any]]) -> bool:
    if not source:
        return False
    t = source.get("transform", {}) or {}
    return bool(
        t.get("flip_h", False)
        or t.get("flip_v", False)
        or abs(float(t.get("rotation", 0.0)) % 360.0) > 1e-2
        or int(t.get("crop_left", 0)) > 0
        or int(t.get("crop_right", 0)) > 0
        or int(t.get("crop_top", 0)) > 0
        or int(t.get("crop_bottom", 0)) > 0
    )


def apply_filters_and_transform_bgra(
    frame_bgra: np.ndarray,
    source: Optional[dict[str, Any]],
    now_sec: Optional[float] = None,
) -> np.ndarray:
    """
    Bulletproof vectorized NumPy filter + transform processor operating on exact BGRA32.
    Guarantees:
      - Filters Dialog, Main Preview (fallback), Windowed Projector, AND OBS Virtual Camera
        ALL render identical pixel output!
      - Fast path: returns input array untouched (zero copy, zero CPU) when no filters/transforms active.
      - Exact channel order: index 0=B, 1=G, 2=R, 3=A (pure red stays pure red!).
    """
    if source is None:
        return frame_bgra
    eff = recompute_effective_filter_state(source)
    t = source.get("transform", {}) or {}
    need_transform = has_active_transform(source)
    if not eff["has_active_filters"] and not need_transform:
        return frame_bgra

    out = frame_bgra

    # 1. Flip / Rotate (90° increments handled lossless without interpolation)
    if t.get("flip_h", False):
        out = out[:, ::-1, :]
    if t.get("flip_v", False):
        out = out[::-1, :, :]
    rot = int(round(float(t.get("rotation", 0.0)) / 90.0)) % 4
    if rot == 1:
        out = np.rot90(out, k=3)
    elif rot == 2:
        out = np.rot90(out, k=2)
    elif rot == 3:
        out = np.rot90(out, k=1)

    h, w = out.shape[:2]

    # 2. Scroll wrap
    sx = eff["scroll_x"]
    sy = eff["scroll_y"]
    if abs(sx) > 1e-4 or abs(sy) > 1e-4:
        ts = time.monotonic() if now_sec is None else now_sec
        ox = int(math.fmod(sx * ts, max(w, 1)))
        oy = int(math.fmod(sy * ts, max(h, 1)))
        if ox != 0 or oy != 0:
            out = np.roll(out, shift=(oy, ox), axis=(0, 1))

    # 3. Copy before in-place math if we haven't copied yet
    out_f: Optional[np.ndarray] = None
    need_color = (
        abs(eff["gamma"]) > 1e-4
        or abs(eff["contrast"]) > 1e-4
        or abs(eff["brightness"]) > 1e-4
        or abs(eff["saturation"]) > 1e-4
        or abs(eff["hue_shift"]) > 1e-4
        or abs(eff["opacity"] - 1.0) > 1e-4
        or eff["color_multiply"] != (1.0, 1.0, 1.0)
        or eff["color_add"] != (0.0, 0.0, 0.0)
        or eff["chroma_key_enabled"]
        or eff["color_key_enabled"]
        or eff["luma_key_enabled"]
        or eff["sharpen"] > 1e-4
    )

    if need_color:
        # Work in float32 RGB normalized [0..1] for exact identity match with GLSL shader
        bgr = out[:, :, :3].astype(np.float32) * (1.0 / 255.0)
        rgb = bgr[:, :, ::-1]

        # Sharpen (fast 4-neighbor unsharp mask)
        sh = eff["sharpen"]
        if sh > 1e-4 and h >= 3 and w >= 3:
            blur = (
                np.roll(rgb, 1, axis=0)
                + np.roll(rgb, -1, axis=0)
                + np.roll(rgb, 1, axis=1)
                + np.roll(rgb, -1, axis=1)
            ) * 0.25
            rgb = np.clip(rgb + (rgb - blur) * (sh * 2.5), 0.0, 1.0)

        # Gamma
        if abs(eff["gamma"]) > 1e-4:
            g_exp = math.pow(2.0, -eff["gamma"] * 0.5)
            rgb = np.power(np.maximum(rgb, 0.0), g_exp)

        # Contrast & Brightness
        if abs(eff["contrast"]) > 1e-4 or abs(eff["brightness"]) > 1e-4:
            rgb = (rgb - 0.5) * max(0.0, 1.0 + eff["contrast"]) + 0.5 + eff["brightness"]

        # Saturation
        if abs(eff["saturation"]) > 1e-4:
            luma = rgb[:, :, 0] * 0.2126 + rgb[:, :, 1] * 0.7152 + rgb[:, :, 2] * 0.0722
            luma3 = luma[:, :, None]
            rgb = luma3 + (rgb - luma3) * max(0.0, 1.0 + eff["saturation"])

        # Hue Shift (Rodrigues rotation around (1,1,1)/sqrt(3))
        if abs(eff["hue_rad"]) > 1e-4:
            angle = eff["hue_rad"]
            cos_a = math.cos(angle)
            sin_a = math.sin(angle)
            k = 0.57735027
            dot_k = (rgb[:, :, 0] + rgb[:, :, 1] + rgb[:, :, 2]) * k
            cx = k * (rgb[:, :, 2] - rgb[:, :, 1])
            cy = k * (rgb[:, :, 0] - rgb[:, :, 2])
            cz = k * (rgb[:, :, 1] - rgb[:, :, 0])
            rgb_rot = np.empty_like(rgb)
            rgb_rot[:, :, 0] = rgb[:, :, 0] * cos_a + cx * sin_a + k * dot_k * (1.0 - cos_a)
            rgb_rot[:, :, 1] = rgb[:, :, 1] * cos_a + cy * sin_a + k * dot_k * (1.0 - cos_a)
            rgb_rot[:, :, 2] = rgb[:, :, 2] * cos_a + cz * sin_a + k * dot_k * (1.0 - cos_a)
            rgb = rgb_rot

        # Color Multiply & Add
        cm = eff["color_multiply"]
        ca = eff["color_add"]
        if cm != (1.0, 1.0, 1.0):
            rgb = rgb * np.array(cm, dtype=np.float32)
        if ca != (0.0, 0.0, 0.0):
            rgb = rgb + np.array(ca, dtype=np.float32)

        rgb = np.clip(rgb, 0.0, 1.0)
        alpha = np.full((h, w), eff["opacity"], dtype=np.float32)

        # Chroma Key
        if eff["chroma_key_enabled"]:
            kc = np.array(eff["chroma_color"], dtype=np.float32)
            dist = np.linalg.norm(rgb - kc, axis=2)
            sim = eff["chroma_sim"]
            sm = max(eff["chroma_smooth"], 0.001)
            t_k = np.clip((dist - sim) / sm, 0.0, 1.0)
            a_k = t_k * t_k * (3.0 - 2.0 * t_k)
            if eff["chroma_spill"] > 1e-4:
                gray = (rgb[:, :, 0] * 0.299 + rgb[:, :, 1] * 0.587 + rgb[:, :, 2] * 0.114)[:, :, None]
                mix_f = np.clip((1.0 - a_k) * eff["chroma_spill"], 0.0, 1.0)[:, :, None]
                rgb = rgb * (1.0 - mix_f) + gray * mix_f
            alpha *= a_k

        # Color Key
        if eff["color_key_enabled"]:
            kc = np.array(eff["color_key_color"], dtype=np.float32)
            dist = np.linalg.norm(rgb - kc, axis=2)
            sim = eff["color_key_sim"]
            sm = max(eff["color_key_smooth"], 0.001)
            t_k = np.clip((dist - sim) / sm, 0.0, 1.0)
            alpha *= t_k * t_k * (3.0 - 2.0 * t_k)

        # Luma Key
        if eff["luma_key_enabled"]:
            lum = rgb[:, :, 0] * 0.2126 + rgb[:, :, 1] * 0.7152 + rgb[:, :, 2] * 0.0722
            lo_t = np.clip((lum - eff["luma_min"]) / max(eff["luma_min_smooth"], 0.001), 0.0, 1.0)
            hi_t = 1.0 - np.clip((lum - eff["luma_max"]) / max(eff["luma_max_smooth"], 0.001), 0.0, 1.0)
            alpha *= (lo_t * lo_t * (3.0 - 2.0 * lo_t)) * (hi_t * hi_t * (3.0 - 2.0 * hi_t))

        # Apply alpha over black canvas so BGRA virtual cam & previews show exact opacity/keying
        rgb = rgb * alpha[:, :, None]
        out_f = np.empty((h, w, 4), dtype=np.uint8)
        out_f[:, :, 0] = np.clip(rgb[:, :, 2] * 255.0, 0.0, 255.0).astype(np.uint8)  # B
        out_f[:, :, 1] = np.clip(rgb[:, :, 1] * 255.0, 0.0, 255.0).astype(np.uint8)  # G
        out_f[:, :, 2] = np.clip(rgb[:, :, 0] * 255.0, 0.0, 255.0).astype(np.uint8)  # R
        out_f[:, :, 3] = 0xFF
        out = out_f
    else:
        out = np.ascontiguousarray(out)

    # 4. Crop/Pad (zeros cropped margins cleanly)
    cl = max(0, int(t.get("crop_left", 0)) + eff["crop_left"])
    cr = max(0, int(t.get("crop_right", 0)) + eff["crop_right"])
    ct = max(0, int(t.get("crop_top", 0)) + eff["crop_top"])
    cb = max(0, int(t.get("crop_bottom", 0)) + eff["crop_bottom"])
    if cl or cr or ct or cb:
        if out is frame_bgra:
            out = out.copy()
        if ct > 0:
            out[: min(ct, h), :, :3] = 0
        if cb > 0:
            out[max(0, h - cb) :, :, :3] = 0
        if cl > 0:
            out[:, : min(cl, w), :3] = 0
        if cr > 0:
            out[:, max(0, w - cr) :, :3] = 0

    return np.ascontiguousarray(out)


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
                    item.pop("av_filters", None)
                    # Strip any removed ghost filter types on load
                    item["effect_filters"] = [
                        f for f in item.get("effect_filters", [])
                        if isinstance(f, dict) and f.get("type") in REAL_EFFECT_FILTER_TYPES
                    ]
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
