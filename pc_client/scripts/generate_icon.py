"""
Generates pixel-sharp PrismCam PC icons (512x512 RGBA PNG + multi-res Windows ICO)
directly from the Android adaptive launcher icon XML resources:
  - android_app/app/src/main/res/drawable/ic_launcher_background.xml
  - android_app/app/src/main/res/drawable/ic_launcher_foreground.xml
  - android_app/app/src/main/res/values/colors.xml

Uses only the Python standard library (zero external dependencies) with 4x supersampled
anti-aliased SDF rendering so icons look razor-sharp from 16x16 up to 512x512.
"""

from __future__ import annotations

import math
import pathlib
import re
import struct
import xml.etree.ElementTree as ET
import zlib

REPO_ROOT = pathlib.Path(__file__).resolve().parents[2]
RES_DIR = REPO_ROOT / "android_app" / "app" / "src" / "main" / "res"
OUT_DIR = REPO_ROOT / "pc_client" / "assets"

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def parse_hex_color(hex_str: str) -> tuple[int, int, int, int]:
    h = hex_str.strip().lstrip("#")
    if len(h) == 6:
        return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), 255)
    if len(h) == 8:
        a = int(h[0:2], 16)
        r = int(h[2:4], 16)
        g = int(h[4:6], 16)
        b = int(h[6:8], 16)
        return (r, g, b, a)
    raise ValueError(f"Unsupported color format: {hex_str}")


def read_android_palette() -> dict[str, tuple[int, int, int, int]]:
    colors_xml = RES_DIR / "values" / "colors.xml"
    palette: dict[str, tuple[int, int, int, int]] = {}
    if colors_xml.is_file():
        tree = ET.parse(colors_xml)
        for node in tree.getroot().findall("color"):
            name = node.attrib.get("name")
            if name and node.text:
                palette[name] = parse_hex_color(node.text)

    # Also read exact stroke/fill hexes from vector XML files
    for xml_name in ("ic_launcher_background.xml", "ic_launcher_foreground.xml"):
        p = RES_DIR / "drawable" / xml_name
        if not p.is_file():
            continue
        tree = ET.parse(p)
        for path in tree.getroot().findall("path"):
            fc = path.attrib.get(f"{ANDROID_NS}fillColor")
            sc = path.attrib.get(f"{ANDROID_NS}strokeColor")
            if fc and fc.startswith("#") and fc != "#00000000":
                palette[f"{xml_name}:fill:{fc.upper()}"] = parse_hex_color(fc)
            if sc and sc.startswith("#"):
                palette[f"{xml_name}:stroke:{sc.upper()}"] = parse_hex_color(sc)
    return palette


def dist_to_segment(px: float, py: float, ax: float, ay: float, bx: float, by: float) -> float:
    dx = bx - ax
    dy = by - ay
    denom = dx * dx + dy * dy
    if denom <= 1e-12:
        return math.hypot(px - ax, py - ay)
    t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / denom))
    cx = ax + t * dx
    cy = ay + t * dy
    return math.hypot(px - cx, py - cy)


def sdf_rounded_rect(px: float, py: float, cx: float, cy: float, half_w: float, half_h: float, r: float) -> float:
    qx = abs(px - cx) - (half_w - r)
    qy = abs(py - cy) - (half_h - r)
    outside = math.hypot(max(qx, 0.0), max(qy, 0.0))
    inside = min(max(qx, qy), 0.0)
    return outside + inside - r


def sdf_diamond(px: float, py: float, cx: float, cy: float, rx: float, ry: float) -> float:
    # Exact signed distance to diamond with half-extents (rx, ry)
    dx = abs(px - cx)
    dy = abs(py - cy)
    inside = (dx / rx + dy / ry) <= 1.0
    d = dist_to_segment(dx, dy, 0.0, ry, rx, 0.0)
    return -d if inside else d


def blend_over(dst: list[float], color: tuple[int, int, int, int], coverage: float) -> None:
    if coverage <= 0.0:
        return
    src_a = (color[3] / 255.0) * max(0.0, min(1.0, coverage))
    if src_a <= 0.0:
        return
    sr, sg, sb = color[0] / 255.0, color[1] / 255.0, color[2] / 255.0
    dr, dg, db, da = dst
    out_a = src_a + da * (1.0 - src_a)
    if out_a <= 1e-12:
        return
    dst[0] = (sr * src_a + dr * da * (1.0 - src_a)) / out_a
    dst[1] = (sg * src_a + dg * da * (1.0 - src_a)) / out_a
    dst[2] = (sb * src_a + db * da * (1.0 - src_a)) / out_a
    dst[3] = out_a


def smooth_coverage(sdf: float, aa: float) -> float:
    if sdf <= -aa:
        return 1.0
    if sdf >= aa:
        return 0.0
    return 0.5 - (sdf / (2.0 * aa))


def sample_icon_pixel(vx: float, vy: float, aa: float, colors: dict[str, tuple[int, int, int, int]]) -> tuple[int, int, int, int]:
    """
    Samples the exact Android adaptive icon (108x108 viewport cropped to the crisp 76x76
    safe-zone [16..92] with rounded squircle mask) so it reads boldly at 16px and 512px.
    """
    c_bg = colors.get("obsidian_bg", (0x0B, 0x0D, 0x0C, 255))
    c_surface = colors.get("bento_surface", (0x16, 0x19, 0x18, 255))
    c_border = colors.get("bento_border", (0x26, 0x2B, 0x29, 255))
    c_ring = colors.get("text_primary", (0xF8, 0xFA, 0xFC, 255))
    c_lime = colors.get("lime_accent", (0xA3, 0xE6, 0x35, 255))
    c_red = colors.get("live_red", (0xEF, 0x44, 0x44, 255))

    # Map viewport [0..108] onto Android launcher visible safe area
    mask_sdf = sdf_rounded_rect(vx, vy, 54.0, 54.0, 39.0, 39.0, 17.0)
    mask_cov = smooth_coverage(mask_sdf, aa)
    if mask_cov <= 0.0:
        return (0, 0, 0, 0)

    px = [0.0, 0.0, 0.0, 0.0]

    # Background base (#0B0D0C)
    blend_over(px, c_bg, 1.0)

    # Subtle outer squircle bevel border (#262B29)
    border_ring_sdf = abs(mask_sdf + 1.0) - 0.85
    blend_over(px, c_border, smooth_coverage(border_ring_sdf, aa))

    # Inner square surface (M18,18 h72 v72 h-72 z -> #161918)
    inner_sq_sdf = sdf_rounded_rect(vx, vy, 54.0, 54.0, 36.0, 36.0, 12.0)
    blend_over(px, c_surface, smooth_coverage(inner_sq_sdf, aa))

    # Background diamond stroke (M54,18 L90,54 L54,90 L18,54 Z, strokeWidth=1)
    bg_diamond_sdf = abs(sdf_diamond(vx, vy, 54.0, 54.0, 36.0, 36.0)) - 0.75
    blend_over(px, c_border, smooth_coverage(bg_diamond_sdf, aa))

    # Outer lens ring (center 54,54 r=24 strokeWidth=3.5 -> #F8FAFC)
    lens_ring_sdf = abs(math.hypot(vx - 54.0, vy - 54.0) - 24.0) - 1.95
    blend_over(px, c_ring, smooth_coverage(lens_ring_sdf, aa))

    # Prism aperture blades diamond (M54,39 L67,54 L54,69 L41,54 Z -> #A3E635)
    prism_sdf = sdf_diamond(vx, vy, 54.0, 54.0, 13.0, 15.0)
    blend_over(px, c_lime, smooth_coverage(prism_sdf, aa))

    # Inner shutter core (center 54,54 r=6 -> #0B0D0C)
    core_sdf = math.hypot(vx - 54.0, vy - 54.0) - 6.0
    blend_over(px, c_bg, smooth_coverage(core_sdf, aa))

    # Live highlight dot (M73,33 A3.5,3.5 -> center 73,36.5 r=3.5 -> #EF4444)
    dot_sdf = math.hypot(vx - 73.0, vy - 36.5) - 3.7
    blend_over(px, c_red, smooth_coverage(dot_sdf, aa))

    # Apply rounded squircle alpha mask
    alpha = max(0, min(255, round(px[3] * mask_cov * 255.0)))
    r = max(0, min(255, round(px[0] * 255.0)))
    g = max(0, min(255, round(px[1] * 255.0)))
    b = max(0, min(255, round(px[2] * 255.0)))
    return (r, g, b, alpha)


def render_rgba(size: int, colors: dict[str, tuple[int, int, int, int]]) -> bytes:
    """Renders icon at `size x size` with 2x2 stratified supersampling (fast & crisp)."""
    out = bytearray(size * size * 4)
    # Visible viewport span [14..94] (80 units centered at 54) fills the squircle tightly
    span = 80.0
    origin = 54.0 - span / 2.0
    aa = (span / size) * 0.65
    samples = (0.25, 0.75)

    idx = 0
    for y in range(size):
        for x in range(size):
            ar = ag = ab = aa_sum = 0.0
            for sy in samples:
                vy = origin + ((y + sy) / size) * span
                for sx in samples:
                    vx = origin + ((x + sx) / size) * span
                    r, g, b, a = sample_icon_pixel(vx, vy, aa, colors)
                    af = a / 255.0
                    ar += r * af
                    ag += g * af
                    ab += b * af
                    aa_sum += af
            inv = 4.0
            out_a = aa_sum / inv
            if out_a > 1e-6:
                out[idx] = max(0, min(255, round((ar / inv) / out_a)))
                out[idx + 1] = max(0, min(255, round((ag / inv) / out_a)))
                out[idx + 2] = max(0, min(255, round((ab / inv) / out_a)))
                out[idx + 3] = max(0, min(255, round(out_a * 255.0)))
            idx += 4
    return bytes(out)


def png_chunk(chunk_type: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(chunk_type + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + chunk_type + data + struct.pack(">I", crc)


def encode_png(size: int, rgba: bytes) -> bytes:
    stride = size * 4
    raw = bytearray((stride + 1) * size)
    for y in range(size):
        raw[y * (stride + 1)] = 0  # filter type None
        src_start = y * stride
        dst_start = y * (stride + 1) + 1
        raw[dst_start : dst_start + stride] = rgba[src_start : src_start + stride]

    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw), level=9)
    return (
        b"\x89PNG\r\n\x1a\n"
        + png_chunk(b"IHDR", ihdr)
        + png_chunk(b"IDAT", idat)
        + png_chunk(b"IEND", b"")
    )


def encode_ico(png_entries: list[tuple[int, bytes]]) -> bytes:
    """Encodes a standard multi-resolution Windows .ico file with PNG-compressed images."""
    header = struct.pack("<HHH", 0, 1, len(png_entries))
    offset = 6 + 16 * len(png_entries)
    entries = bytearray()
    payload = bytearray()

    for size, data in png_entries:
        dim = 0 if size >= 256 else size
        entries += struct.pack(
            "<BBBBHHII",
            dim,       # width (0 = 256)
            dim,       # height (0 = 256)
            0,         # palette count
            0,         # reserved
            1,         # color planes
            32,        # bits per pixel
            len(data), # image data size
            offset,    # offset from file start
        )
        payload += data
        offset += len(data)

    return header + bytes(entries) + bytes(payload)


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    colors = read_android_palette()

    # 1. Master 512x512 RGBA PNG
    png_512 = encode_png(512, render_rgba(512, colors))
    png_path = OUT_DIR / "prismcam_icon.png"
    png_path.write_bytes(png_512)

    # 2. Multi-resolution Windows ICO (16, 24, 32, 48, 64, 128, 256)
    ico_sizes = [16, 24, 32, 48, 64, 128, 256]
    entries: list[tuple[int, bytes]] = []
    for sz in ico_sizes:
        entries.append((sz, encode_png(sz, render_rgba(sz, colors))))

    ico_path = OUT_DIR / "prismcam_icon.ico"
    ico_path.write_bytes(encode_ico(entries))

    print(f"Generated {png_path} ({len(png_512):,} bytes)")
    print(f"Generated {ico_path} ({ico_path.stat().st_size:,} bytes) with sizes {ico_sizes}")


if __name__ == "__main__":
    main()
