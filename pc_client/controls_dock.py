"""
Free dockable right-side "PrismCam Controls" remote camera panel.
Shows Phone Model + live Battery % pill + Google Material SVG remote buttons wired
directly to the Android app's HTTP /control?action=...&value=... API.
"""

from __future__ import annotations

from typing import Any, Optional

from PySide6.QtCore import Qt, QTimer, Signal
from PySide6.QtWidgets import (
    QCheckBox,
    QComboBox,
    QDialog,
    QDockWidget,
    QFrame,
    QGridLayout,
    QHBoxLayout,
    QLabel,
    QPushButton,
    QSlider,
    QVBoxLayout,
    QWidget,
)

from icon_loader import load_svg_icon, load_svg_pixmap


class DockClosedHintDialog(QDialog):
    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.setWindowTitle("Dockable Window Closed")
        self.setFixedWidth(400)
        lay = QVBoxLayout(self)
        lay.setSpacing(12)
        msg = QLabel(
            "You just closed a dockable window.\n\n"
            "You can reopen PrismCam Controls anytime from\n"
            "View → PrismCam Controls."
        )
        msg.setWordWrap(True)
        lay.addWidget(msg)
        self.dont_show_cb = QCheckBox("Do not show again")
        lay.addWidget(self.dont_show_cb)
        row = QHBoxLayout()
        row.addStretch()
        ok = QPushButton("OK")
        ok.setObjectName("PrimaryDialogButton")
        ok.clicked.connect(self.accept)
        row.addWidget(ok)
        lay.addLayout(row)


class PrismCamControlsDock(QDockWidget):
    control_requested = Signal(str, object)  # action, value
    refresh_requested = Signal()
    user_closed = Signal()

    def __init__(self, icon_color: str = "#CBD5E1", accent_color: str = "#A3E635", parent: Optional[QWidget] = None) -> None:
        super().__init__("PrismCam Controls", parent)
        self.setObjectName("PrismCamControlsDock")
        self.setAllowedAreas(Qt.LeftDockWidgetArea | Qt.RightDockWidgetArea)
        self.setMinimumWidth(240)
        self._icon_color = icon_color
        self._accent = accent_color
        self._suppress_close_signal = False

        host = QWidget()
        root = QVBoxLayout(host)
        root.setContentsMargins(10, 10, 10, 10)
        root.setSpacing(10)

        # Header Card: Phone model + live Battery % pill + Refresh
        header = QFrame()
        header.setObjectName("RemoteCard")
        hl = QHBoxLayout(header)
        hl.setContentsMargins(8, 6, 8, 6)
        hl.setSpacing(6)
        self.model_lbl = QLabel("No Phone Connected")
        self.model_lbl.setStyleSheet("font-weight: 600; font-size: 11px;")
        self.bat_icon = QLabel()
        self.bat_icon.setPixmap(load_svg_pixmap("battery_std", self._accent, 14))
        self.bat_lbl = QLabel("--%")
        self.bat_lbl.setStyleSheet(f"color: {self._accent}; font-weight: 700; font-size: 11px;")
        self.refresh_btn = QPushButton()
        self.refresh_btn.setIcon(load_svg_icon("refresh", self._icon_color, 16))
        self.refresh_btn.setFixedSize(26, 26)
        self.refresh_btn.setToolTip("Refresh phone status")
        self.refresh_btn.clicked.connect(self.refresh_requested.emit)
        hl.addWidget(self.model_lbl, 1)
        hl.addWidget(self.bat_icon)
        hl.addWidget(self.bat_lbl)
        hl.addWidget(self.refresh_btn)
        root.addWidget(header)

        # Quick Action Grid
        grid = QGridLayout()
        grid.setSpacing(6)
        self._btns: list[tuple[QPushButton, str]] = []
        actions = [
            (0, 0, "Flip", "flip_camera_android", "flip"),
            (0, 1, "Mirror", "flip", "mirror"),
            (1, 0, "Rotate 90°", "rotate_right", "rotate_local"),
            (1, 1, "Flash", "flash_on", "flash"),
            (2, 0, "Auto Focus", "center_focus_strong", "af"),
            (2, 1, "OLED Off", "brightness_low", "oled"),
        ]
        for r, c, label, ic, act in actions:
            b = QPushButton(f" {label}")
            b.setIcon(load_svg_icon(ic, self._icon_color, 16))
            b.setObjectName("SecondaryButton")
            b.setMinimumHeight(32)
            b.clicked.connect(lambda _c=False, a=act: self.control_requested.emit(a, None))
            grid.addWidget(b, r, c)
            self._btns.append((b, ic))
        root.addLayout(grid)

        # Exposure (EV) slider
        ev_hdr = QHBoxLayout()
        ev_hdr.addWidget(QLabel("Exposure (EV)"))
        ev_hdr.addStretch()
        self.ev_val_lbl = QLabel("0.0 EV")
        ev_hdr.addWidget(self.ev_val_lbl)
        root.addLayout(ev_hdr)

        self.ev_slider = QSlider(Qt.Horizontal)
        self.ev_slider.setRange(-20, 20)
        self.ev_slider.setValue(0)
        self.ev_slider.valueChanged.connect(self._on_ev_change)
        root.addWidget(self.ev_slider)

        # White Balance selector
        root.addWidget(QLabel("White Balance (WB)"))
        self.wb_combo = QComboBox()
        self.wb_combo.addItems(["Auto", "Daylight", "Cloudy", "Tungsten", "Fluorescent"])
        self.wb_combo.currentTextChanged.connect(lambda t: self.control_requested.emit("wb", t.lower()))
        root.addWidget(self.wb_combo)

        # Zoom slider (1.00x - 8.00x, the phone clamps to what its lens supports)
        zoom_hdr = QHBoxLayout()
        zoom_hdr.addWidget(QLabel("Zoom"))
        zoom_hdr.addStretch()
        self.zoom_lbl = QLabel("1.00x")
        zoom_hdr.addWidget(self.zoom_lbl)
        root.addLayout(zoom_hdr)

        # Send at most ~10 requests per second while dragging
        self._zoom_timer = QTimer(self)
        self._zoom_timer.setSingleShot(True)
        self._zoom_timer.setInterval(100)
        self._zoom_timer.timeout.connect(
            lambda: self.control_requested.emit("zoom", f"{self.zoom_slider.value() / 100:.2f}")
        )
        self.zoom_slider = QSlider(Qt.Horizontal)
        self.zoom_slider.setRange(100, 800)
        self.zoom_slider.valueChanged.connect(self._on_zoom_change)
        root.addWidget(self.zoom_slider)

        # Manual Focus slider
        mf_hdr = QHBoxLayout()
        mf_hdr.addWidget(QLabel("Manual Focus"))
        mf_hdr.addStretch()
        self.mf_lbl = QLabel("Inf")
        mf_hdr.addWidget(self.mf_lbl)
        root.addLayout(mf_hdr)

        self.mf_slider = QSlider(Qt.Horizontal)
        self.mf_slider.setRange(0, 100)
        self.mf_slider.setValue(0)
        self.mf_slider.valueChanged.connect(self._on_mf_change)
        root.addWidget(self.mf_slider)

        root.addStretch()
        free_note = QLabel("PrismCam Controls • 100% Free Remote")
        free_note.setAlignment(Qt.AlignCenter)
        free_note.setStyleSheet("color: #64748B; font-size: 10px;")
        root.addWidget(free_note)

        self.setWidget(host)

    def set_theme_colors(self, icon_color: str, accent_color: str) -> None:
        self._icon_color = icon_color
        self._accent = accent_color
        self.bat_icon.setPixmap(load_svg_pixmap("battery_std", accent_color, 14))
        self.bat_lbl.setStyleSheet(f"color: {accent_color}; font-weight: 700; font-size: 11px;")
        self.refresh_btn.setIcon(load_svg_icon("refresh", icon_color, 16))
        for b, ic in self._btns:
            b.setIcon(load_svg_icon(ic, icon_color, 16))

    def update_phone_meta(self, meta: dict[str, Any]) -> None:
        model = str(meta.get("deviceModel") or "PrismCam Phone")
        bat = meta.get("battery")
        self.model_lbl.setText(model)
        if bat is not None:
            self.bat_lbl.setText(f"{int(bat)}%")
        if "maxZoom" in meta:
            max_z = max(1.0, float(meta["maxZoom"]))
            self.zoom_slider.setMaximum(int(round(max_z * 100)))
        if "zoom" in meta and not self.zoom_slider.isSliderDown() and not self._zoom_timer.isActive():
            z = float(meta["zoom"])
            self.zoom_slider.blockSignals(True)
            self.zoom_slider.setValue(int(round(z * 100)))
            self.zoom_slider.blockSignals(False)
            self.zoom_lbl.setText(f"{z:.2f}x")
        if "wb" in meta:
            wb_val = str(meta["wb"]).capitalize()
            idx = self.wb_combo.findText(wb_val, Qt.MatchFixedString)
            if idx >= 0:
                self.wb_combo.blockSignals(True)
                self.wb_combo.setCurrentIndex(idx)
                self.wb_combo.blockSignals(False)
        if "ev" in meta:
            ev = float(meta["ev"])
            self.ev_slider.blockSignals(True)
            self.ev_slider.setValue(int(round(ev * 10)))
            self.ev_slider.blockSignals(False)
            self.ev_val_lbl.setText(f"{ev:+.1f} EV")

    def _on_zoom_change(self, v: int) -> None:
        self.zoom_lbl.setText(f"{v / 100:.2f}x")
        if not self._zoom_timer.isActive():
            self._zoom_timer.start()

    def _on_ev_change(self, v: int) -> None:
        ev = v / 10.0
        self.ev_val_lbl.setText(f"{ev:+.1f} EV")
        self.control_requested.emit("ev", f"{ev:.1f}")

    def _on_mf_change(self, v: int) -> None:
        norm = v / 100.0
        self.mf_lbl.setText("Inf" if v < 5 else ("Macro" if v > 95 else f"{v}%"))
        self.control_requested.emit("focus", f"{norm:.2f}")

    def closeEvent(self, event) -> None:  # noqa: N802
        if not self._suppress_close_signal:
            self.user_closed.emit()
        super().closeEvent(event)
