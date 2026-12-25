"""
Dynamic-tinted Google Material Symbols (24x24 SVG) icon loader for PrismCam Studio.
Loads crisp vector SVGs from pc_client/assets/icons/*.svg via QSvgRenderer.
Zero emojis anywhere in the PC Client UI.
"""

from __future__ import annotations

from pathlib import Path
from typing import Optional

from PySide6.QtCore import QByteArray, QRectF, QSize, Qt
from PySide6.QtGui import QIcon, QPainter, QPixmap
from PySide6.QtSvg import QSvgRenderer

from system_utils import resolve_asset_path

_ICON_CACHE: dict[tuple[str, str, int], QIcon] = {}
_PIXMAP_CACHE: dict[tuple[str, str, int], QPixmap] = {}


def _resolve_svg_path(name: str) -> Optional[Path]:
    filename = name if name.endswith(".svg") else f"{name}.svg"
    found = resolve_asset_path(f"icons/{filename}")
    if found is not None:
        return found
    local = Path(__file__).resolve().parent / "assets" / "icons" / filename
    return local if local.is_file() else None


def load_svg_pixmap(name: str, color: str = "#E5E7EB", size: int = 18) -> QPixmap:
    key = (name, color.lower(), size)
    cached = _PIXMAP_CACHE.get(key)
    if cached is not None:
        return cached

    pm = QPixmap(QSize(size, size))
    pm.fill(Qt.transparent)

    path = _resolve_svg_path(name)
    if path is not None:
        try:
            svg_text = path.read_text(encoding="utf-8")
            tinted = svg_text.replace("currentColor", color)
            renderer = QSvgRenderer(QByteArray(tinted.encode("utf-8")))
            if renderer.isValid():
                painter = QPainter(pm)
                painter.setRenderHint(QPainter.Antialiasing, True)
                renderer.render(painter, QRectF(0, 0, size, size))
                painter.end()
        except Exception:
            pass

    _PIXMAP_CACHE[key] = pm
    return pm


def load_svg_icon(name: str, color: str = "#E5E7EB", size: int = 18) -> QIcon:
    key = (name, color.lower(), size)
    cached = _ICON_CACHE.get(key)
    if cached is not None:
        return cached
    icon = QIcon(load_svg_pixmap(name, color=color, size=size))
    _ICON_CACHE[key] = icon
    return icon


def clear_icon_cache() -> None:
    _ICON_CACHE.clear()
    _PIXMAP_CACHE.clear()
