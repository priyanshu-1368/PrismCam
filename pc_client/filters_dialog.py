"""
Full OBS-style Filters modal dialog for PrismCam v3.0 Studio PC Client:
  - Left column: stacked Audio/Video Filters & Effect Filters lists with +, -, Up, Down,
    Eye visibility toggle, and right-click Add / Duplicate / Rename / Remove / Copy / Paste.
  - Exact "Please specify the name of the filter" prompt dialog.
  - Right column: live GPU GLSL preview + full parameter controls including:
      Color Correction (Gamma, Contrast, Brightness, Saturation, Hue Shift 0.00 default,
      Opacity, Color Multiply, Color Add), Chroma Key, Color Key, Luma Key, Crop/Pad,
      Sharpen, Scroll, Apply LUT, Image Mask/Blend, Render Delay, Scaling/Aspect Ratio,
      plus Audio/Video filters (Compressor, Expander, Gain, Invert Polarity, Limiter,
      Noise Gate, Noise Suppression, Video Delay Async).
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
    QComboBox,
    QDialog,
    QDoubleSpinBox,
    QFileDialog,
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

from config_manager import make_default_filter, recompute_effective_filter_state
from gpu_canvas import GpuPreviewCanvas
from icon_loader import load_svg_icon

AV_FILTER_TYPES = [
    "Compressor",
    "Expander",
    "Gain",
    "Invert Polarity",
    "Limiter",
    "Noise Gate",
    "Noise Suppression",
    "Video Delay (Async)",
]

EFFECT_FILTER_TYPES = [
    "Apply LUT",
    "Chroma Key",
    "Color Correction",
    "Color Key",
    "Crop/Pad",
    "Image Mask/Blend",
    "Luma Key",
    "Render Delay",
    "Scaling/Aspect Ratio",
    "Scroll",
    "Sharpen",
]

_FILTER_CLIPBOARD: Optional[tuple[str, dict[str, Any]]] = None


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
        name = "visibility" if self.eye_btn.isChecked() else "visibility_off"
        self.eye_btn.setIcon(load_svg_icon(name, self._icon_color if self.eye_btn.isChecked() else "#64748B", 16))

    def _on_toggle(self, checked: bool) -> None:
        self._sync_eye()
        self.toggled.emit(self.filter_id, checked)


class FiltersDialog(QDialog):
    filters_updated = Signal(str, list, list)  # source_id, av_filters, effect_filters

    def __init__(
        self,
        source: dict[str, Any],
        icon: Optional[QIcon] = None,
        icon_color: str = "#CBD5E1",
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self._source = copy.deepcopy(source)
        self._icon_color = icon_color
        self.setWindowTitle(f"Filters for '{self._source.get('name', 'Source')}'")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(960, 640)

        self._active_bucket = "effect"  # "av" | "effect"
        self._active_filter_id: Optional[str] = None

        root = QVBoxLayout(self)
        root.setContentsMargins(10, 10, 10, 10)
        root.setSpacing(10)

        splitter = QSplitter(Qt.Horizontal)

        # Left column: two stacked filter lists
        left = QWidget()
        left.setMinimumWidth(250)
        left.setMaximumWidth(310)
        ll = QVBoxLayout(left)
        ll.setContentsMargins(0, 0, 0, 0)
        ll.setSpacing(8)

        ll.addWidget(QLabel("<b>Audio/Video Filters</b>"))
        self.av_list = QListWidget()
        self.av_list.setContextMenuPolicy(Qt.CustomContextMenu)
        self.av_list.customContextMenuRequested.connect(lambda p: self._show_ctx("av", p))
        self.av_list.currentRowChanged.connect(lambda r: self._on_select("av", r))
        ll.addWidget(self.av_list, 1)
        ll.addLayout(self._make_list_toolbar("av"))

        ll.addWidget(QLabel("<b>Effect Filters</b>"))
        self.fx_list = QListWidget()
        self.fx_list.setContextMenuPolicy(Qt.CustomContextMenu)
        self.fx_list.customContextMenuRequested.connect(lambda p: self._show_ctx("effect", p))
        self.fx_list.currentRowChanged.connect(lambda r: self._on_select("effect", r))
        ll.addWidget(self.fx_list, 2)
        ll.addLayout(self._make_list_toolbar("effect"))
        splitter.addWidget(left)

        # Right column: live GPU preview + parameter form
        right = QWidget()
        rl = QVBoxLayout(right)
        rl.setContentsMargins(6, 0, 0, 0)
        rl.setSpacing(10)

        self.preview = GpuPreviewCanvas(interactive=False)
        self.preview._show_selection_box = False
        self.preview.setMinimumHeight(260)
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

    def _bucket_list(self, bucket: str) -> list[dict[str, Any]]:
        return self._source.setdefault("av_filters" if bucket == "av" else "effect_filters", [])

    def _widget_list(self, bucket: str) -> QListWidget:
        return self.av_list if bucket == "av" else self.fx_list

    def _make_list_toolbar(self, bucket: str) -> QHBoxLayout:
        row = QHBoxLayout()
        row.setSpacing(4)
        for icon_name, tip, fn in (
            ("add", "Add Filter", lambda _c=False, b=bucket: self._open_add_menu(b)),
            ("remove", "Remove Filter", lambda _c=False, b=bucket: self._remove_selected(b)),
            ("arrow_upward", "Move Up", lambda _c=False, b=bucket: self._move_selected(b, -1)),
            ("arrow_downward", "Move Down", lambda _c=False, b=bucket: self._move_selected(b, 1)),
        ):
            btn = QToolButton()
            btn.setIcon(load_svg_icon(icon_name, self._icon_color, 16))
            btn.setToolTip(tip)
            btn.clicked.connect(fn)
            row.addWidget(btn)
        row.addStretch()
        return row

    def _open_add_menu(self, bucket: str) -> None:
        menu = QMenu(self)
        items = AV_FILTER_TYPES if bucket == "av" else EFFECT_FILTER_TYPES
        for ft in items:
            menu.addAction(ft).triggered.connect(lambda _c=False, b=bucket, t=ft: self._add_filter(b, t))
        menu.exec(self.cursor().pos())

    def _add_filter(self, bucket: str, filter_type: str) -> None:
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
        self._bucket_list(bucket).append(flt)
        self._active_bucket = bucket
        self._active_filter_id = flt["id"]
        self._emit_update()
        self._refresh_lists()
        self._rebuild_params()

    def _find_active_filter(self) -> Optional[dict[str, Any]]:
        for flt in self._bucket_list(self._active_bucket):
            if flt["id"] == self._active_filter_id:
                return flt
        return None

    def _remove_by_id(self, bucket: str, fid: str) -> None:
        lst = self._bucket_list(bucket)
        idx = next((i for i, f in enumerate(lst) if f["id"] == fid), -1)
        if idx < 0:
            return
        lst.pop(idx)
        self._active_bucket = bucket
        self._active_filter_id = lst[min(idx, len(lst) - 1)]["id"] if lst else None
        self._emit_update()
        self._refresh_lists()
        self._rebuild_params()

    def _move_by_id(self, bucket: str, fid: str, delta: int) -> None:
        lst = self._bucket_list(bucket)
        row = next((i for i, f in enumerate(lst) if f["id"] == fid), -1)
        new_row = row + delta
        if 0 <= row < len(lst) and 0 <= new_row < len(lst):
            lst[row], lst[new_row] = lst[new_row], lst[row]
            self._active_bucket = bucket
            self._active_filter_id = fid
            self._emit_update()
            self._refresh_lists()

    def _remove_selected(self, bucket: str) -> None:
        if self._active_bucket == bucket and self._active_filter_id:
            self._remove_by_id(bucket, self._active_filter_id)
            return
        lw = self._widget_list(bucket)
        item = lw.currentItem()
        if item is not None:
            self._remove_by_id(bucket, item.data(Qt.UserRole))

    def _move_selected(self, bucket: str, delta: int) -> None:
        if self._active_bucket == bucket and self._active_filter_id:
            self._move_by_id(bucket, self._active_filter_id, delta)
            return
        lw = self._widget_list(bucket)
        item = lw.currentItem()
        if item is not None:
            self._move_by_id(bucket, item.data(Qt.UserRole), delta)

    def _show_ctx(self, bucket: str, pos: QPoint) -> None:
        global _FILTER_CLIPBOARD
        lw = self._widget_list(bucket)
        item = lw.itemAt(pos)
        menu = QMenu(self)
        add_m = menu.addMenu("Add")
        for ft in (AV_FILTER_TYPES if bucket == "av" else EFFECT_FILTER_TYPES):
            add_m.addAction(ft).triggered.connect(lambda _c=False, b=bucket, t=ft: self._add_filter(b, t))

        if item is not None:
            fid = item.data(Qt.UserRole)
            self._active_bucket = bucket
            self._active_filter_id = fid
            menu.addSeparator()
            menu.addAction("Duplicate").triggered.connect(lambda _c=False, b=bucket, f=fid: self._duplicate_filter(b, f))
            menu.addAction("Rename").triggered.connect(lambda _c=False, b=bucket, f=fid: self._rename_filter(b, f))
            menu.addAction("Move Up").triggered.connect(lambda _c=False, b=bucket, f=fid: self._move_by_id(b, f, -1))
            menu.addAction("Move Down").triggered.connect(lambda _c=False, b=bucket, f=fid: self._move_by_id(b, f, 1))
            menu.addAction("Remove").triggered.connect(lambda _c=False, b=bucket, f=fid: self._remove_by_id(b, f))
            menu.addSeparator()
            menu.addAction("Copy").triggered.connect(lambda _c=False, b=bucket, f=fid: self._copy_filter(b, f))
        if _FILTER_CLIPBOARD is not None and _FILTER_CLIPBOARD[0] == bucket:
            menu.addAction("Paste").triggered.connect(lambda: self._paste_filter(bucket))
        menu.exec(lw.mapToGlobal(pos))

    def _duplicate_filter(self, bucket: str, fid: str) -> None:
        lst = self._bucket_list(bucket)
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

    def _rename_filter(self, bucket: str, fid: str) -> None:
        for flt in self._bucket_list(bucket):
            if flt["id"] == fid:
                name, ok = QInputDialog.getText(self, "Rename Filter", "Please specify the name of the filter:", QLineEdit.Normal, flt["name"])
                if ok and name.strip():
                    flt["name"] = name.strip()
                    self._emit_update()
                    self._refresh_lists()
                return

    def _copy_filter(self, bucket: str, fid: str) -> None:
        global _FILTER_CLIPBOARD
        for flt in self._bucket_list(bucket):
            if flt["id"] == fid:
                _FILTER_CLIPBOARD = (bucket, copy.deepcopy(flt))
                return

    def _paste_filter(self, bucket: str) -> None:
        if _FILTER_CLIPBOARD is None or _FILTER_CLIPBOARD[0] != bucket:
            return
        src_flt = _FILTER_CLIPBOARD[1]
        pasted = make_default_filter(src_flt["type"], f"{src_flt['name']} (Pasted)")
        pasted["params"] = copy.deepcopy(src_flt.get("params", {}))
        self._bucket_list(bucket).append(pasted)
        self._active_filter_id = pasted["id"]
        self._emit_update()
        self._refresh_lists()
        self._rebuild_params()

    def _refresh_lists(self) -> None:
        for bucket in ("av", "effect"):
            lw = self._widget_list(bucket)
            lw.blockSignals(True)
            lw.clear()
            sel_row = -1
            for idx, flt in enumerate(self._bucket_list(bucket)):
                item = QListWidgetItem(lw)
                item.setData(Qt.UserRole, flt["id"])
                item.setSizeHint(QSize(0, 28))
                row_w = _FilterRow(flt, self._icon_color)
                row_w.toggled.connect(lambda fid, en, b=bucket: self._toggle_enabled(b, fid, en))
                lw.addItem(item)
                lw.setItemWidget(item, row_w)
                if bucket == self._active_bucket and flt["id"] == self._active_filter_id:
                    sel_row = idx
            if sel_row >= 0:
                lw.setCurrentRow(sel_row)
            lw.blockSignals(False)

    def _toggle_enabled(self, bucket: str, fid: str, enabled: bool) -> None:
        for flt in self._bucket_list(bucket):
            if flt["id"] == fid:
                flt["enabled"] = enabled
                self._emit_update()
                return

    def _on_select(self, bucket: str, row: int) -> None:
        lst = self._bucket_list(bucket)
        if 0 <= row < len(lst):
            other = self._widget_list("effect" if bucket == "av" else "av")
            other.blockSignals(True)
            other.clearSelection()
            other.blockSignals(False)
            self._active_bucket = bucket
            self._active_filter_id = lst[row]["id"]
            self._rebuild_params()

    def _emit_update(self) -> None:
        recompute_effective_filter_state(self._source)
        self.preview.set_source(self._source)
        self.preview.update()
        self.filters_updated.emit(
            self._source["id"],
            copy.deepcopy(self._source.get("av_filters", [])),
            copy.deepcopy(self._source.get("effect_filters", [])),
        )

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
            hint = QLabel("Select or add a filter on the left to adjust live GPU settings.")
            hint.setStyleSheet("color: #94A3B8;")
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
            self._add_float_slider(form, "Similarity", flt, "similarity", 1, 1000, 1)
            self._add_float_slider(form, "Smoothness", flt, "smoothness", 1, 1000, 1)
            if ft == "Chroma Key":
                self._add_float_slider(form, "Key Color Spill", flt, "spill", 1, 1000, 1)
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
            self._add_float_slider(form, "Horizontal Speed", flt, "speed_x", -500.0, 500.0, 1.0)
            self._add_float_slider(form, "Vertical Speed", flt, "speed_y", -500.0, 500.0, 1.0)
            lp = QCheckBox("Loop")
            lp.setChecked(bool(p.get("loop", True)))
            lp.toggled.connect(lambda v: p.__setitem__("loop", v))
            form.addRow("", lp)
        elif ft in ("Apply LUT", "Image Mask/Blend"):
            row = QHBoxLayout()
            edit = QLineEdit(str(p.get("path", "")))
            br = QPushButton("Browse")
            br.setObjectName("SecondaryButton")
            br.clicked.connect(lambda: self._browse_file(edit, p))
            row.addWidget(edit, 1)
            row.addWidget(br)
            form.addRow("Path", row)
            if ft == "Apply LUT":
                self._add_float_slider(form, "Amount", flt, "amount", 0.0, 1.0, 0.01)
            else:
                self._add_float_slider(form, "Opacity", flt, "opacity", 0.0, 1.0, 0.01)
        elif ft in ("Render Delay", "Video Delay (Async)"):
            sp = QSpinBox()
            sp.setRange(0, 500)
            sp.setSuffix(" ms")
            sp.setValue(int(p.get("delay_ms", 0)))
            sp.valueChanged.connect(lambda v: (p.__setitem__("delay_ms", v), self._emit_update()))
            form.addRow("Delay", sp)
        elif ft == "Scaling/Aspect Ratio":
            cb = QComboBox()
            cb.addItems(["Base", "1920x1080", "1280x720", "2560x1440", "3840x2160"])
            cb.setCurrentText(str(p.get("resolution", "Base")))
            cb.currentTextChanged.connect(lambda t: p.__setitem__("resolution", t))
            form.addRow("Resolution", cb)
        elif ft == "Noise Suppression":
            cb = QComboBox()
            cb.addItems(["RNNoise (Higher Quality)", "Lightweight Denoise (Low CPU)"])
            cb.currentTextChanged.connect(lambda t: p.__setitem__("method", t))
            form.addRow("Method", cb)
            self._add_float_slider(form, "Suppression Level (dB)", flt, "suppress_db", -60, 0, 1)
        elif ft == "Gain":
            self._add_float_slider(form, "Gain (dB)", flt, "gain_db", -30.0, 30.0, 0.5)
        elif ft == "Noise Gate":
            self._add_float_slider(form, "Close Threshold (dB)", flt, "close_threshold_db", -96.0, 0.0, 1.0)
            self._add_float_slider(form, "Open Threshold (dB)", flt, "open_threshold_db", -96.0, 0.0, 1.0)
            self._add_float_slider(form, "Attack Time (ms)", flt, "attack_ms", 0, 500, 1)
            self._add_float_slider(form, "Hold Time (ms)", flt, "hold_ms", 0, 1000, 5)
            self._add_float_slider(form, "Release Time (ms)", flt, "release_ms", 0, 1000, 5)
        elif ft in ("Compressor", "Expander", "Limiter"):
            if ft != "Limiter":
                self._add_float_slider(form, "Ratio", flt, "ratio", 1.0, 32.0, 0.5)
            self._add_float_slider(form, "Threshold (dB)", flt, "threshold_db", -60.0, 0.0, 0.5)
            self._add_float_slider(form, "Release (ms)", flt, "release_ms", 1, 1000, 5)
        elif ft == "Invert Polarity":
            form.addRow(QLabel("Inverts audio phase polarity (no additional parameters)."))

        self.params_layout.addLayout(form)
        self.params_layout.addStretch()

    def _browse_file(self, edit: QLineEdit, params: dict[str, Any]) -> None:
        path, _ = QFileDialog.getOpenFileName(self, "Select File")
        if path:
            edit.setText(path)
            params["path"] = path
            self._emit_update()
