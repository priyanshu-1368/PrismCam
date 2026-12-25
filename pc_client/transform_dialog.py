"""
Edit Transform dialog (Ctrl+E) and Windowed Projector (Preview) floating window
for PrismCam v3.0 Studio PC Client.
"""

from __future__ import annotations

import copy
from typing import Any, Optional

import numpy as np
from PySide6.QtCore import Qt, Signal
from PySide6.QtGui import QIcon
from PySide6.QtWidgets import (
    QComboBox,
    QDialog,
    QDoubleSpinBox,
    QFormLayout,
    QGridLayout,
    QGroupBox,
    QHBoxLayout,
    QLabel,
    QPushButton,
    QSpinBox,
    QVBoxLayout,
    QWidget,
)

from config_manager import make_default_transform
from gpu_canvas import GpuPreviewCanvas


class EditTransformDialog(QDialog):
    transform_changed = Signal(dict)

    def __init__(
        self,
        source_name: str,
        transform: dict[str, Any],
        icon: Optional[QIcon] = None,
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle(f"Edit Transform — {source_name}")
        if icon is not None:
            self.setWindowIcon(icon)
        self.setMinimumWidth(520)
        self._t = copy.deepcopy(make_default_transform())
        self._t.update(transform or {})

        root = QVBoxLayout(self)
        root.setSpacing(12)

        top_grid = QGridLayout()
        top_grid.setSpacing(10)

        # Position / Rotation / Size
        pos_grp = QGroupBox("Transform")
        pf = QFormLayout(pos_grp)
        pos_row = QHBoxLayout()
        self.pos_x = QDoubleSpinBox()
        self.pos_x.setRange(-7680, 7680)
        self.pos_x.setValue(float(self._t["pos_x"]))
        self.pos_y = QDoubleSpinBox()
        self.pos_y.setRange(-4320, 4320)
        self.pos_y.setValue(float(self._t["pos_y"]))
        pos_row.addWidget(QLabel("X:"))
        pos_row.addWidget(self.pos_x)
        pos_row.addWidget(QLabel("Y:"))
        pos_row.addWidget(self.pos_y)
        pf.addRow("Position", pos_row)

        self.rotation = QDoubleSpinBox()
        self.rotation.setRange(-360, 360)
        self.rotation.setSuffix(" °")
        self.rotation.setValue(float(self._t["rotation"]))
        pf.addRow("Rotation", self.rotation)

        size_row = QHBoxLayout()
        self.size_w = QSpinBox()
        self.size_w.setRange(64, 7680)
        self.size_w.setValue(int(self._t.get("width", 1920)))
        self.size_h = QSpinBox()
        self.size_h.setRange(64, 4320)
        self.size_h.setValue(int(self._t.get("height", 1080)))
        size_row.addWidget(QLabel("W:"))
        size_row.addWidget(self.size_w)
        size_row.addWidget(QLabel("H:"))
        size_row.addWidget(self.size_h)
        pf.addRow("Size", size_row)

        scale_row = QHBoxLayout()
        self.scale_x = QDoubleSpinBox()
        self.scale_x.setRange(0.1, 4.0)
        self.scale_x.setSingleStep(0.05)
        self.scale_x.setValue(float(self._t.get("scale_x", 1.0)))
        self.scale_y = QDoubleSpinBox()
        self.scale_y.setRange(0.1, 4.0)
        self.scale_y.setSingleStep(0.05)
        self.scale_y.setValue(float(self._t.get("scale_y", 1.0)))
        scale_row.addWidget(QLabel("X:"))
        scale_row.addWidget(self.scale_x)
        scale_row.addWidget(QLabel("Y:"))
        scale_row.addWidget(self.scale_y)
        pf.addRow("Scale", scale_row)

        self.pos_align = QComboBox()
        self.pos_align.addItems(["Center", "Top Left", "Top Center", "Top Right", "Center Left", "Center Right", "Bottom Left", "Bottom Center", "Bottom Right"])
        self.pos_align.setCurrentText(str(self._t.get("pos_align", "Center")))
        pf.addRow("Positional Alignment", self.pos_align)
        top_grid.addWidget(pos_grp, 0, 0)

        # Bounding box group
        bb_grp = QGroupBox("Bounding Box")
        bf = QFormLayout(bb_grp)
        self.bbox_type = QComboBox()
        self.bbox_type.addItems(["No bounds", "Stretch to bounds", "Scale to inner bounds", "Scale to outer bounds", "Scale to width of bounds", "Scale to height of bounds"])
        self.bbox_type.setCurrentText(str(self._t.get("bbox_type", "Scale to inner bounds")))
        bf.addRow("Bounding Box Type", self.bbox_type)

        self.bbox_align = QComboBox()
        self.bbox_align.addItems(["Center", "Top Left", "Top Center", "Top Right", "Center Left", "Center Right", "Bottom Left", "Bottom Center", "Bottom Right"])
        self.bbox_align.setCurrentText(str(self._t.get("bbox_align", "Center")))
        bf.addRow("Alignment in Box", self.bbox_align)

        bs_row = QHBoxLayout()
        self.bbox_w = QSpinBox()
        self.bbox_w.setRange(64, 7680)
        self.bbox_w.setValue(int(self._t.get("bbox_w", 1920)))
        self.bbox_h = QSpinBox()
        self.bbox_h.setRange(64, 4320)
        self.bbox_h.setValue(int(self._t.get("bbox_h", 1080)))
        bs_row.addWidget(QLabel("W:"))
        bs_row.addWidget(self.bbox_w)
        bs_row.addWidget(QLabel("H:"))
        bs_row.addWidget(self.bbox_h)
        bf.addRow("Bounding Box Size", bs_row)
        top_grid.addWidget(bb_grp, 0, 1)
        root.addLayout(top_grid)

        # Crop group
        crop_grp = QGroupBox("Crop")
        cl = QHBoxLayout(crop_grp)
        self.crop_l = QSpinBox()
        self.crop_r = QSpinBox()
        self.crop_t = QSpinBox()
        self.crop_b = QSpinBox()
        for sp, key in (
            (self.crop_l, "crop_left"),
            (self.crop_r, "crop_right"),
            (self.crop_t, "crop_top"),
            (self.crop_b, "crop_bottom"),
        ):
            sp.setRange(0, 1920)
            sp.setSuffix(" px")
            sp.setValue(int(self._t.get(key, 0)))
        cl.addWidget(QLabel("Left:"))
        cl.addWidget(self.crop_l)
        cl.addWidget(QLabel("Right:"))
        cl.addWidget(self.crop_r)
        cl.addWidget(QLabel("Top:"))
        cl.addWidget(self.crop_t)
        cl.addWidget(QLabel("Bottom:"))
        cl.addWidget(self.crop_b)
        root.addWidget(crop_grp)

        for w in (
            self.pos_x, self.pos_y, self.rotation, self.size_w, self.size_h,
            self.scale_x, self.scale_y, self.bbox_w, self.bbox_h,
            self.crop_l, self.crop_r, self.crop_t, self.crop_b,
        ):
            w.valueChanged.connect(self._emit_live)
        for cb in (self.pos_align, self.bbox_type, self.bbox_align):
            cb.currentTextChanged.connect(self._emit_live)

        footer = QHBoxLayout()
        footer.setSpacing(10)
        reset_btn = QPushButton("Reset")
        reset_btn.setObjectName("SecondaryButton")
        reset_btn.clicked.connect(self._reset)
        close_btn = QPushButton("Close")
        close_btn.setObjectName("PrimaryDialogButton")
        close_btn.clicked.connect(self.accept)
        footer.addWidget(reset_btn)
        footer.addStretch()
        footer.addWidget(close_btn)
        root.addLayout(footer)

    def _collect(self) -> dict[str, Any]:
        return {
            **self._t,
            "pos_x": float(self.pos_x.value()),
            "pos_y": float(self.pos_y.value()),
            "rotation": float(self.rotation.value()),
            "width": int(self.size_w.value()),
            "height": int(self.size_h.value()),
            "scale_x": float(self.scale_x.value()),
            "scale_y": float(self.scale_y.value()),
            "pos_align": self.pos_align.currentText(),
            "bbox_type": self.bbox_type.currentText(),
            "bbox_align": self.bbox_align.currentText(),
            "bbox_w": int(self.bbox_w.value()),
            "bbox_h": int(self.bbox_h.value()),
            "crop_left": int(self.crop_l.value()),
            "crop_right": int(self.crop_r.value()),
            "crop_top": int(self.crop_t.value()),
            "crop_bottom": int(self.crop_b.value()),
        }

    def _emit_live(self) -> None:
        self.transform_changed.emit(self._collect())

    def _reset(self) -> None:
        d = make_default_transform()
        self.pos_x.setValue(d["pos_x"])
        self.pos_y.setValue(d["pos_y"])
        self.rotation.setValue(d["rotation"])
        self.size_w.setValue(d["width"])
        self.size_h.setValue(d["height"])
        self.scale_x.setValue(d["scale_x"])
        self.scale_y.setValue(d["scale_y"])
        self.crop_l.setValue(0)
        self.crop_r.setValue(0)
        self.crop_t.setValue(0)
        self.crop_b.setValue(0)
        self._emit_live()


class WindowedProjectorWindow(QDialog):
    def __init__(self, icon: Optional[QIcon] = None, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.setWindowTitle("Windowed Projector (Preview) — PrismCam")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(960, 540)
        self.setWindowFlag(Qt.WindowMaximizeButtonHint, True)
        self.setWindowFlag(Qt.WindowMinimizeButtonHint, True)

        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)
        self.canvas = GpuPreviewCanvas(interactive=False)
        self.canvas._show_selection_box = False
        self.canvas.set_chrome_color("#000000")
        layout.addWidget(self.canvas, 1)

    def push_frame(self, frame_bgra: Optional[np.ndarray], source: Optional[dict[str, Any]]) -> None:
        self.canvas.set_source(source)
        self.canvas.set_frame_bgra(frame_bgra)
