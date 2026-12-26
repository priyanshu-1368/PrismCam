"""
Clean, 100% real Effect Filters modal for PrismCam v3.3.
Zero fake/unimplemented ghost filters — ONLY real live-rendered GPU/vectorized filters:
  - Color Correction (Gamma, Contrast, Brightness, Saturation, Hue Shift, Opacity,
    Color Multiply, Color Add)
  - Chroma Key
  - Color Key
  - Luma Key
  - Crop/Pad
  - Sharpen
  - Scroll
Changes apply INSTANTLY to Filters Dialog preview, Main Preview, Windowed Projector,
AND Virtual Camera (OBS / Zoom / Discord).
"""

from __future__ import annotations

import copy
from typing import Any, Optional

import numpy as np
from PySide6.QtCore import QPoint, QSize, Qt, Signal
from PySide6.QtGui import QColor, QIcon
from PySide6.QtWidgets import (
    QCheckBox,
    QColorDialog,
    QDialog,
    QDoubleSpinBox,
    QFormLayout,
    QFrame,
    QHBoxLayout,
    QInputDialog,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMenu,
    QPushButton,
    QScrollArea,
    QSlider,
    QSpinBox,
    QSplitter,
    QToolButton,
    QVBoxLayout,
    QWidget,
)

from config_manager import (
    REAL_EFFECT_FILTER_TYPES,
    make_default_filter,
    recompute_effective_filter_state,
)
from gpu_canvas import GpuPreviewCanvas
from icon_loader import load_svg_icon

_FILTER_CLIPBOARD: Optional[dict[str, Any]] = None


class _FilterRow(QWidget):
    toggled = Signal(str, bool)

    def __init__(self, flt: dict[str, Any], icon_color: str = "#CBD5E1") -> None:
        super().__init__()
        self.filter_id = flt["id"]
        self._icon_color = icon_color
        lay = QHBoxLayout(self)
        lay.setContentsMargins(6, 2, 4, 2)
        lay.setSpacing(6)
        self.name_lbl = QLabel(str(flt.get("name", flt.get("type", "Filter"))))
        self.eye_btn = QToolButton()
        self.eye_btn.setCheckable(True)
        self.eye_btn.setChecked(bool(flt.get("enabled", True)))
        self._sync_eye()
        self.eye_btn.toggled.connect(self._on_toggle)
        lay.addWidget(self.name_lbl, 1)
        lay.addWidget(self.eye_btn)

    def _sync_eye(self) -> None:
        on = self.eye_btn.isChecked()
        self.eye_btn.setIcon(load_svg_icon("visibility" if on else "visibility_off", self._icon_color if on else "#64748B", 16))

    def _on_toggle(self, checked: bool) -> None:
        self._sync_eye()
        self.toggled.emit(self.filter_id, checked)


class FiltersDialog(QDialog):
    filters_updated = Signal(str, list)  # source_id, effect_filters

    def __init__(
        self,
        source: dict[str, Any],
        icon: Optional[QIcon] = None,
        icon_color: str = "#CBD5E1",
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self._source = copy.deepcopy(source)
        self._source["effect_filters"] = [
            f for f in self._source.get("effect_filters", [])
            if isinstance(f, dict) and f.get("type") in REAL_EFFECT_FILTER_TYPES
        ]
        recompute_effective_filter_state(self._source)
        self._icon_color = icon_color
        self.setWindowTitle(f"Filters for '{self._source.get('name', 'Source')}'")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(940, 620)

        self._active_filter_id: Optional[str] = (
            self._source["effect_filters"][0]["id"] if self._source["effect_filters"] else None
        )

        root = QVBoxLayout(self)
        root.setContentsMargins(10, 10, 10, 10)
        root.setSpacing(10)

        splitter = QSplitter(Qt.Horizontal)

        # Left column: single real Effect Filters list
        left = QWidget()
        left.setMinimumWidth(240)
        left.setMaximumWidth(300)
        ll = QVBoxLayout(left)
        ll.setContentsMargins(0, 0, 0, 0)
        ll.setSpacing(8)

        ll.addWidget(QLabel("<b>Effect Filters (Live GPU)</b>"))
        self.fx_list = QListWidget()
        self.fx_list.setContextMenuPolicy(Qt.CustomContextMenu)
        self.fx_list.customContextMenuRequested.connect(self._show_ctx)
        self.fx_list.currentRowChanged.connect(self._on_select)
        ll.addWidget(self.fx_list, 1)

        bar = QHBoxLayout()
        bar.setSpacing(4)
        for icon_name, tip, fn in (
            ("add", "Add Filter", self._open_add_menu),
            ("remove", "Remove Filter", self._remove_selected),
            ("arrow_upward", "Move Up", lambda: self._move_selected(-1)),
            ("arrow_downward", "Move Down", lambda: self._move_selected(1)),
        ):
            btn = QToolButton()
            btn.setIcon(load_svg_icon(icon_name, self._icon_color, 16))
            btn.setToolTip(tip)
            btn.clicked.connect(fn)
            bar.addWidget(btn)
        bar.addStretch()
        ll.addLayout(bar)
        splitter.addWidget(left)

        # Right column: live filtered preview + controls
        right = QWidget()
        rl = QVBoxLayout(right)
        rl.setContentsMargins(6, 0, 0, 0)
        rl.setSpacing(10)

        self.preview = GpuPreviewCanvas(interactive=False)
        self.preview._show_selection_box = False
        self.preview.setMinimumHeight(270)
        self.preview.set_source(self._source)
        rl.addWidget(self.preview, 2)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        self.params_host = QWidget()
        self.params_layout = QVBoxLayout(self.params_host)
        self.params_layout.setContentsMargins(10, 10, 10, 10)
        self.params_layout.setSpacing(10)
        scroll.setWidget(self.params_host)
        rl.addWidget(scroll, 2)
        splitter.addWidget(right)

        splitter.setStretchFactor(0, 0)
        splitter.setStretchFactor(1, 1)
        root.addWidget(splitter, 1)

        footer = QHBoxLayout()
        footer.setSpacing(10)
        defaults_btn = QPushButton("Defaults")
        defaults_btn.setObjectName("SecondaryButton")
        defaults_btn.clicked.connect(self._reset_current_filter)
        close_btn = QPushButton("Close")
        close_btn.setObjectName("PrimaryDialogButton")
        close_btn.clicked.connect(self.accept)
        footer.addWidget(defaults_btn)
        footer.addStretch()
        footer.addWidget(close_btn)
        root.addLayout(footer)

        self._refresh_lists()
        self._rebuild_params()

    def push_frame(self, frame_bgra: Optional[np.ndarray]) -> None:
        self.preview.set_source(self._source)
        self.preview.set_frame_bgra(frame_bgra)

    def _fx_list(self) -> list[dict[str, Any]]:
        return self._source.setdefault("effect_filters", [])

    def _open_add_menu(self) -> None:
        menu = QMenu(self)
        for ft in REAL_EFFECT_FILTER_TYPES:
            menu.addAction(ft).triggered.connect(lambda _c=False, t=ft: self._add_filter(t))
        menu.exec(self.cursor().pos())

    def _add_filter(self, filter_type: str) -> None:
        name, ok = QInputDialog.getText(
            self,
            "Add Filter",
            "Please specify the name of the filter:",
            QLineEdit.Normal,
            filter_type,
        )
        if not ok or not name.strip():
            return
        flt = make_default_filter(filter_type, name.strip())
        self._fx_list().append(flt)
        self._active_filter_id = flt["id"]
        self._emit_update()
        self._refresh_lists()
        self._rebuild_params()

    def _find_active_filter(self) -> Optional[dict[str, Any]]:
        for flt in self._fx_list():
            if flt["id"] == self._active_filter_id:
                return flt
        return None

    def _remove_by_id(self, fid: str) -> None:
        lst = self._fx_list()
        idx = next((i for i, f in enumerate(lst) if f["id"] == fid), -1)
        if idx < 0:
            return
        lst.pop(idx)
        self._active_filter_id = lst[min(idx, len(lst) - 1)]["id"] if lst else None
        self._emit_update()
        self._refresh_lists()
        self._rebuild_params()

    def _move_by_id(self, fid: str, delta: int) -> None:
        lst = self._fx_list()
        row = next((i for i, f in enumerate(lst) if f["id"] == fid), -1)
        new_row = row + delta
        if 0 <= row < len(lst) and 0 <= new_row < len(lst):
            lst[row], lst[new_row] = lst[new_row], lst[row]
            self._active_filter_id = fid
            self._emit_update()
            self._refresh_lists()

    def _remove_selected(self) -> None:
        if self._active_filter_id:
            self._remove_by_id(self._active_filter_id)
            return
        item = self.fx_list.currentItem()
        if item is not None:
            self._remove_by_id(item.data(Qt.UserRole))

    def _move_selected(self, delta: int) -> None:
        if self._active_filter_id:
            self._move_by_id(self._active_filter_id, delta)
            return
        item = self.fx_list.currentItem()
        if item is not None:
            self._move_by_id(item.data(Qt.UserRole), delta)

    def _show_ctx(self, pos: QPoint) -> None:
        global _FILTER_CLIPBOARD
        item = self.fx_list.itemAt(pos)
        menu = QMenu(self)
        add_m = menu.addMenu("Add")
        for ft in REAL_EFFECT_FILTER_TYPES:
            add_m.addAction(ft).triggered.connect(lambda _c=False, t=ft: self._add_filter(t))

        if item is not None:
            fid = item.data(Qt.UserRole)
            self._active_filter_id = fid
            menu.addSeparator()
            menu.addAction("Duplicate").triggered.connect(lambda _c=False, f=fid: self._duplicate_filter(f))
            menu.addAction("Rename").triggered.connect(lambda _c=False, f=fid: self._rename_filter(f))
            menu.addAction("Move Up").triggered.connect(lambda _c=False, f=fid: self._move_by_id(f, -1))
            menu.addAction("Move Down").triggered.connect(lambda _c=False, f=fid: self._move_by_id(f, 1))
            menu.addAction("Remove").triggered.connect(lambda _c=False, f=fid: self._remove_by_id(f))
            menu.addSeparator()
            menu.addAction("Copy").triggered.connect(lambda _c=False, f=fid: self._copy_filter(f))
        if _FILTER_CLIPBOARD is not None:
            menu.addAction("Paste").triggered.connect(self._paste_filter)
        menu.exec(self.fx_list.mapToGlobal(pos))

    def _duplicate_filter(self, fid: str) -> None:
        lst = self._fx_list()
        for flt in lst:
            if flt["id"] == fid:
                dup = make_default_filter(flt["type"], f"{flt['name']} (Copy)")
                dup["params"] = copy.deepcopy(flt.get("params", {}))
                dup["enabled"] = bool(flt.get("enabled", True))
                lst.append(dup)
                self._active_filter_id = dup["id"]
                self._emit_update()
                self._refresh_lists()
                self._rebuild_params()
                return

    def _rename_filter(self, fid: str) -> None:
        for flt in self._fx_list():
            if flt["id"] == fid:
                name, ok = QInputDialog.getText(self, "Rename Filter", "Please specify the name of the filter:", QLineEdit.Normal, flt["name"])
                if ok and name.strip():
                    flt["name"] = name.strip()
                    self._emit_update()
                    self._refresh_lists()
                return

    def _copy_filter(self, fid: str) -> None:
        global _FILTER_CLIPBOARD
        for flt in self._fx_list():
            if flt["id"] == fid:
                _FILTER_CLIPBOARD = copy.deepcopy(flt)
                return

    def _paste_filter(self) -> None:
        if _FILTER_CLIPBOARD is None:
            return
        pasted = make_default_filter(_FILTER_CLIPBOARD["type"], f"{_FILTER_CLIPBOARD['name']} (Pasted)")
        pasted["params"] = copy.deepcopy(_FILTER_CLIPBOARD.get("params", {}))
        self._fx_list().append(pasted)
        self._active_filter_id = pasted["id"]
        self._emit_update()
        self._refresh_lists()
        self._rebuild_params()

    def _refresh_lists(self) -> None:
        lw = self.fx_list
        lw.blockSignals(True)
        lw.clear()
        sel_row = -1
        for idx, flt in enumerate(self._fx_list()):
            item = QListWidgetItem(lw)
            item.setData(Qt.UserRole, flt["id"])
            item.setSizeHint(QSize(0, 30))
            row_w = _FilterRow(flt, self._icon_color)
            row_w.toggled.connect(self._toggle_enabled)
            lw.addItem(item)
            lw.setItemWidget(item, row_w)
            if flt["id"] == self._active_filter_id:
                sel_row = idx
        if sel_row >= 0:
            lw.setCurrentRow(sel_row)
        lw.blockSignals(False)

    def _toggle_enabled(self, fid: str, enabled: bool) -> None:
        for flt in self._fx_list():
            if flt["id"] == fid:
                flt["enabled"] = enabled
                self._emit_update()
                return

    def _on_select(self, row: int) -> None:
        lst = self._fx_list()
        if 0 <= row < len(lst):
            self._active_filter_id = lst[row]["id"]
            self._rebuild_params()

    def _emit_update(self) -> None:
        recompute_effective_filter_state(self._source)
        self.preview.set_source(self._source)
        self.preview.update()
        self.filters_updated.emit(self._source["id"], copy.deepcopy(self._fx_list()))

    def _reset_current_filter(self) -> None:
        flt = self._find_active_filter()
        if not flt:
            return
        fresh = make_default_filter(flt["type"], flt["name"])
        flt["params"] = fresh["params"]
        self._emit_update()
        self._rebuild_params()

    def _clear_params(self, layout=None) -> None:
        layout = layout or self.params_layout
        while layout.count():
            item = layout.takeAt(0)
            w = item.widget()
            if w is not None:
                w.hide()
                w.deleteLater()
            child = item.layout()
            if child is not None:
                self._clear_params(child)
                child.deleteLater()

    def _add_float_slider(self, form: QFormLayout, label: str, flt: dict[str, Any], key: str, lo: float, hi: float, step: float = 0.01) -> None:
        p = flt["params"]
        cur = float(p.get(key, 0.0))
        safe_step = max(float(step), 1e-4)
        row = QHBoxLayout()
        slider = QSlider(Qt.Horizontal)
        slider.setRange(int(round(lo / safe_step)), int(round(hi / safe_step)))
        slider.setValue(int(round(cur / safe_step)))
        spin = QDoubleSpinBox()
        spin.setRange(lo, hi)
        spin.setSingleStep(safe_step)
        spin.setDecimals(2 if safe_step < 1.0 else 0)
        spin.setValue(cur)
        spin.setFixedWidth(82)

        def on_slide(v: int) -> None:
            fv = float(v * safe_step)
            spin.blockSignals(True)
            spin.setValue(fv)
            spin.blockSignals(False)
            p[key] = fv
            self._emit_update()

        def on_spin(fv: float) -> None:
            slider.blockSignals(True)
            slider.setValue(int(round(fv / safe_step)))
            slider.blockSignals(False)
            p[key] = fv
            self._emit_update()

        slider.valueChanged.connect(on_slide)
        spin.valueChanged.connect(on_spin)
        row.addWidget(slider, 1)
        row.addWidget(spin)
        form.addRow(label, row)

    def _add_color_picker(self, form: QFormLayout, label: str, flt: dict[str, Any], key: str, default_hex: str) -> None:
        p = flt["params"]
        cur = str(p.get(key, default_hex))
        row = QHBoxLayout()
        swatch = QFrame()
        swatch.setFixedSize(26, 22)
        swatch.setStyleSheet(f"background:{cur}; border:1px solid #444; border-radius:4px;")
        code_lbl = QLabel(cur.upper())
        btn = QPushButton("Select color")
        btn.setObjectName("SecondaryButton")

        def pick() -> None:
            c = QColorDialog.getColor(QColor(p.get(key, default_hex)), self, label)
            if c.isValid():
                hx = c.name().upper()
                p[key] = hx
                swatch.setStyleSheet(f"background:{hx}; border:1px solid #444; border-radius:4px;")
                code_lbl.setText(hx)
                self._emit_update()

        btn.clicked.connect(pick)
        row.addWidget(swatch)
        row.addWidget(code_lbl)
        row.addStretch()
        row.addWidget(btn)
        form.addRow(label, row)

    def _rebuild_params(self) -> None:
        self._clear_params()
        flt = self._find_active_filter()
        if not flt:
            hint = QLabel("Click '+' on the left to add a live GPU filter (Color Correction, Chroma Key, Sharpen, etc.).")
            hint.setStyleSheet("color: #94A3B8;")
            hint.setWordWrap(True)
            hint.setAlignment(Qt.AlignCenter)
            self.params_layout.addWidget(hint)
            self.params_layout.addStretch()
            return

        title = QLabel(f"<b>{flt['name']}</b>  <span style='color:#94A3B8;'>({flt['type']})</span>")
        self.params_layout.addWidget(title)
        form = QFormLayout()
        form.setSpacing(10)
        p = flt["params"]
        ft = flt["type"]

        if ft == "Color Correction":
            self._add_float_slider(form, "Gamma", flt, "gamma", -3.0, 3.0, 0.01)
            self._add_float_slider(form, "Contrast", flt, "contrast", -2.0, 2.0, 0.01)
            self._add_float_slider(form, "Brightness", flt, "brightness", -1.0, 1.0, 0.01)
            self._add_float_slider(form, "Saturation", flt, "saturation", -1.0, 5.0, 0.01)
            self._add_float_slider(form, "Hue Shift", flt, "hue_shift", -180.0, 180.0, 0.5)
            self._add_float_slider(form, "Opacity", flt, "opacity", 0.0, 1.0, 0.01)
            self._add_color_picker(form, "Color Multiply", flt, "color_multiply", "#FFFFFF")
            self._add_color_picker(form, "Color Add", flt, "color_add", "#000000")
        elif ft in ("Chroma Key", "Color Key"):
            self._add_color_picker(form, "Key Color", flt, "key_color", "#00FF00")
            self._add_float_slider(form, "Similarity", flt, "similarity", 1, 1000, 5)
            self._add_float_slider(form, "Smoothness", flt, "smoothness", 1, 1000, 5)
            if ft == "Chroma Key":
                self._add_float_slider(form, "Key Color Spill", flt, "spill", 1, 1000, 5)
            self._add_float_slider(form, "Opacity", flt, "opacity", 0.0, 1.0, 0.01)
        elif ft == "Luma Key":
            self._add_float_slider(form, "Luma Max", flt, "luma_max", 0.0, 1.0, 0.01)
            self._add_float_slider(form, "Luma Max Smooth", flt, "luma_max_smooth", 0.0, 1.0, 0.01)
            self._add_float_slider(form, "Luma Min", flt, "luma_min", 0.0, 1.0, 0.01)
            self._add_float_slider(form, "Luma Min Smooth", flt, "luma_min_smooth", 0.0, 1.0, 0.01)
        elif ft == "Crop/Pad":
            for lbl, key in (("Left", "left"), ("Top", "top"), ("Right", "right"), ("Bottom", "bottom")):
                sp = QSpinBox()
                sp.setRange(0, 1920)
                sp.setSuffix(" px")
                sp.setValue(int(p.get(key, 0)))
                sp.valueChanged.connect(lambda v, k=key: (p.__setitem__(k, v), self._emit_update()))
                form.addRow(lbl, sp)
            rel_cb = QCheckBox("Relative")
            rel_cb.setChecked(bool(p.get("relative", True)))
            rel_cb.toggled.connect(lambda v: p.__setitem__("relative", v))
            form.addRow("", rel_cb)
        elif ft == "Sharpen":
            self._add_float_slider(form, "Sharpness", flt, "sharpness", 0.0, 1.0, 0.01)
        elif ft == "Scroll":
            self._add_float_slider(form, "Horizontal Speed", flt, "speed_x", -500.0, 500.0, 5.0)
            self._add_float_slider(form, "Vertical Speed", flt, "speed_y", -500.0, 500.0, 5.0)
            lp = QCheckBox("Loop")
            lp.setChecked(bool(p.get("loop", True)))
            lp.toggled.connect(lambda v: p.__setitem__("loop", v))
            form.addRow("", lp)

        self.params_layout.addLayout(form)
        self.params_layout.addStretch()
