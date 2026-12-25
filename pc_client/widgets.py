"""
Emoji-free DroidCam / OBS Studio widgets for PrismCam v3.0 PC Client.
Uses dynamically tinted Google Material Symbols SVGs via icon_loader.py.
  - SourcesPanel: Camera SVG + Name + Live Battery % Pill + Eye/Lock SVGs + full right-click menu
  - AudioMixerDock: OBS-style -60..0 dB segmented meters + honors Hide in Mixer
"""

from __future__ import annotations

from typing import Any, Optional

from PySide6.QtCore import QPoint, QRectF, QSize, Qt, Signal
from PySide6.QtGui import QColor, QFont, QLinearGradient, QPainter, QPen
from PySide6.QtWidgets import (
    QFrame,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QMenu,
    QScrollArea,
    QSlider,
    QToolButton,
    QVBoxLayout,
    QWidget,
)

from icon_loader import load_svg_icon, load_svg_pixmap
from themes import THEMES, build_stylesheet, get_theme_palette  # noqa: F401


class DbMeterWidget(QWidget):
    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self._level_db: float = -60.0
        self._peak_db: float = -60.0
        self._muted: bool = True
        self.setFixedHeight(20)
        self.setMinimumWidth(180)

    def set_level_db(self, db: float, decay_step: float = 1.6, muted: bool = True) -> None:
        self._muted = muted
        clamped = -60.0 if muted else max(-60.0, min(0.0, db))
        self._level_db = clamped if clamped >= self._level_db else max(clamped, self._level_db - decay_step)
        self._peak_db = self._level_db if self._level_db >= self._peak_db else max(self._level_db, self._peak_db - decay_step * 0.4)
        self.update()

    def paintEvent(self, _event) -> None:  # noqa: N802
        painter = QPainter(self)
        w = self.width()
        bar_h = 5

        x_20 = (40.0 / 60.0) * w
        x_9 = (51.0 / 60.0) * w
        painter.fillRect(QRectF(0, 0, x_20, bar_h), QColor("#1E4620"))
        painter.fillRect(QRectF(x_20, 0, x_9 - x_20, bar_h), QColor("#573A12"))
        painter.fillRect(QRectF(x_9, 0, w - x_9, bar_h), QColor("#5C1616"))

        norm = max(0.0, min(1.0, (self._level_db + 60.0) / 60.0))
        if not self._muted and norm > 0.005:
            grad = QLinearGradient(0, 0, w, 0)
            grad.setColorAt(0.0, QColor("#22C55E"))
            grad.setColorAt(0.66, QColor("#4ADE80"))
            grad.setColorAt(0.67, QColor("#F59E0B"))
            grad.setColorAt(0.84, QColor("#F59E0B"))
            grad.setColorAt(0.85, QColor("#EF4444"))
            grad.setColorAt(1.0, QColor("#EF4444"))
            painter.fillRect(QRectF(0, 0, w * norm, bar_h), grad)

        peak_norm = max(0.0, min(1.0, (self._peak_db + 60.0) / 60.0))
        if not self._muted and peak_norm > 0.02:
            painter.fillRect(QRectF(min(w - 2.0, peak_norm * w), 0, 2.0, bar_h), QColor("#FFFFFF"))

        painter.setPen(QPen(QColor("#808890"), 1))
        painter.setFont(QFont("Segoe UI", 6))
        for db in range(-60, 1, 1):
            tx = ((db + 60) / 60.0) * w
            if db % 5 == 0:
                painter.drawLine(int(tx), bar_h + 1, int(tx), bar_h + 5)
                if db == -60:
                    painter.drawText(QRectF(0, bar_h + 5, 20, 10), Qt.AlignLeft, "-60")
                elif db == 0:
                    painter.drawText(QRectF(w - 14, bar_h + 5, 14, 10), Qt.AlignRight, "0")
                else:
                    painter.drawText(QRectF(tx - 10, bar_h + 5, 20, 10), Qt.AlignCenter, str(db))
            else:
                painter.drawLine(int(tx), bar_h + 1, int(tx), bar_h + 3)


class AudioMixerChannel(QWidget):
    volume_changed = Signal(str, int)
    mute_toggled = Signal(str, bool)
    gear_clicked = Signal(str)

    def __init__(self, source: dict[str, Any], icon_color: str = "#CBD5E1", parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.source_id = source["id"]
        self._icon_color = icon_color
        layout = QVBoxLayout(self)
        layout.setContentsMargins(8, 6, 8, 8)
        layout.setSpacing(3)

        top = QHBoxLayout()
        self.name_label = QLabel(source["name"])
        self.name_label.setStyleSheet("font-weight: 500; font-size: 11px;")
        self.db_label = QLabel("0.0 dB")
        self.db_label.setStyleSheet("color: #CBD5E1; font-size: 11px;")
        top.addWidget(self.name_label)
        top.addStretch()
        top.addWidget(self.db_label)
        layout.addLayout(top)

        self.meter = DbMeterWidget()
        layout.addWidget(self.meter)

        ctrl = QHBoxLayout()
        ctrl.setSpacing(6)
        self.slider = QSlider(Qt.Horizontal)
        self.slider.setRange(0, 100)
        self.slider.setValue(int(source.get("audio_volume", 100)))
        self.slider.valueChanged.connect(self._on_volume)

        self.mute_btn = QToolButton()
        self.mute_btn.setCheckable(True)
        self.mute_btn.setChecked(bool(source.get("audio_muted", True)))
        self._sync_mute_icon()
        self.mute_btn.toggled.connect(self._on_mute)

        self.gear_btn = QToolButton()
        self.gear_btn.setIcon(load_svg_icon("settings", self._icon_color, 16))
        self.gear_btn.clicked.connect(lambda: self.gear_clicked.emit(self.source_id))

        ctrl.addWidget(self.slider, 1)
        ctrl.addWidget(self.mute_btn)
        ctrl.addWidget(self.gear_btn)
        layout.addLayout(ctrl)

    def _sync_mute_icon(self) -> None:
        if self.mute_btn.isChecked():
            self.mute_btn.setIcon(load_svg_icon("volume_off", "#EF4444", 16))
        else:
            self.mute_btn.setIcon(load_svg_icon("volume_up", self._icon_color, 16))

    def _on_volume(self, value: int) -> None:
        self.volume_changed.emit(self.source_id, value)
        if value == 0:
            self.db_label.setText("-inf dB")
        else:
            self.db_label.setText(f"{(value - 100) * 0.6:.1f} dB")

    def _on_mute(self, muted: bool) -> None:
        self._sync_mute_icon()
        self.mute_toggled.emit(self.source_id, muted)

    def update_level(self, db: float, decay_step: float) -> None:
        muted = self.mute_btn.isChecked() or self.slider.value() == 0
        self.meter.set_level_db(db, decay_step=decay_step, muted=muted)


class AudioMixerDock(QFrame):
    volume_changed = Signal(str, int)
    mute_toggled = Signal(str, bool)
    audio_settings_requested = Signal()

    def __init__(self, icon_color: str = "#CBD5E1", parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.setObjectName("DockFrame")
        self._icon_color = icon_color
        self._channels: dict[str, AudioMixerChannel] = {}

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        header_bar = QFrame()
        header_bar.setObjectName("DockHeaderBar")
        header_bar.setFixedHeight(24)
        hl = QHBoxLayout(header_bar)
        hl.setContentsMargins(6, 0, 4, 0)
        title = QLabel("Audio Mixer")
        title.setObjectName("DockHeaderTitle")
        self.pop_btn = QToolButton()
        self.pop_btn.setIcon(load_svg_icon("open_in_new", "#64748B", 13))
        self.pop_btn.setEnabled(False)
        hl.addWidget(title)
        hl.addStretch()
        hl.addWidget(self.pop_btn)
        root.addWidget(header_bar)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        self._container = QWidget()
        self._list_layout = QVBoxLayout(self._container)
        self._list_layout.setContentsMargins(2, 2, 2, 2)
        self._list_layout.setSpacing(2)
        self._list_layout.addStretch()
        scroll.setWidget(self._container)
        root.addWidget(scroll, 1)

    def set_icon_color(self, color: str) -> None:
        self._icon_color = color

    def set_sources(self, sources: list[dict[str, Any]]) -> None:
        for ch in self._channels.values():
            ch.deleteLater()
        self._channels.clear()

        while self._list_layout.count() > 1:
            item = self._list_layout.takeAt(0)
            w = item.widget()
            if w is not None:
                w.deleteLater()

        for src in sources:
            if src.get("hide_in_mixer", False):
                continue
            ch = AudioMixerChannel(src, icon_color=self._icon_color)
            ch.volume_changed.connect(self.volume_changed.emit)
            ch.mute_toggled.connect(self.mute_toggled.emit)
            ch.gear_clicked.connect(lambda _id: self.audio_settings_requested.emit())
            self._channels[src["id"]] = ch
            self._list_layout.insertWidget(self._list_layout.count() - 1, ch)

    def tick_meters(self, decay_rate: str, active_levels_db: dict[str, float]) -> None:
        decay_step = {"Fast": 3.2, "Medium": 1.6, "Slow": 0.7}.get(decay_rate, 1.6)
        for sid, ch in self._channels.items():
            ch.update_level(active_levels_db.get(sid, -60.0), decay_step=decay_step)


class SourceRowWidget(QWidget):
    visibility_toggled = Signal(str, bool)
    lock_toggled = Signal(str, bool)

    def __init__(
        self,
        source: dict[str, Any],
        status: str = "disconnected",
        battery: Optional[int] = None,
        icon_color: str = "#CBD5E1",
        accent_color: str = "#A3E635",
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.source_id = source["id"]
        self._icon_color = icon_color
        self._accent = accent_color

        layout = QHBoxLayout(self)
        layout.setContentsMargins(6, 2, 6, 2)
        layout.setSpacing(6)

        src_type = str(source.get("type", "phone"))
        ic_name = {
            "phone": "videocam",
            "color": "color_lens",
            "image": "image",
            "text": "text_fields",
        }.get(src_type, "videocam")
        self.icon_label = QLabel()
        self.icon_label.setPixmap(load_svg_pixmap(ic_name, icon_color, 16))
        self.icon_label.setFixedWidth(18)

        self.name_label = QLabel(source["name"])
        row_color = str(source.get("row_color", ""))
        self.name_label.setStyleSheet(f"font-size: 12px;{' color:' + row_color + ';' if row_color else ''}")

        # Live Phone Battery Pill
        self.bat_pill = QFrame()
        self.bat_pill.setObjectName("BatteryPill")
        self.bat_pill.setFixedHeight(18)
        self.bat_pill.setStyleSheet(
            f"QFrame#BatteryPill {{ background: rgba(163, 230, 53, 0.12); border: 1px solid {accent_color}; border-radius: 8px; }}"
            " QLabel { border: none; background: transparent; }"
        )
        bp = QHBoxLayout(self.bat_pill)
        bp.setContentsMargins(4, 1, 5, 1)
        bp.setSpacing(2)
        self.bat_icon = QLabel()
        self.bat_icon.setPixmap(load_svg_pixmap("battery_std", accent_color, 12))
        self.bat_lbl = QLabel(f"{int(battery)}%" if battery is not None else "--%")
        self.bat_lbl.setStyleSheet(f"color: {accent_color}; font-size: 9px; font-weight: 700; border: none; background: transparent;")
        bp.addWidget(self.bat_icon)
        bp.addWidget(self.bat_lbl)
        self.bat_pill.setVisible(src_type == "phone" and battery is not None)

        self.status_dot = QFrame()
        self.status_dot.setFixedSize(8, 8)
        self.set_status(status)

        self.eye_btn = QToolButton()
        self.eye_btn.setCheckable(True)
        self.eye_btn.setChecked(bool(source.get("visible", True)))
        self._sync_eye()
        self.eye_btn.setToolTip("Show / Hide")
        self.eye_btn.toggled.connect(self._on_eye)

        self.lock_btn = QToolButton()
        self.lock_btn.setCheckable(True)
        self.lock_btn.setChecked(bool(source.get("locked", False)))
        self._sync_lock()
        self.lock_btn.setToolTip("Lock / Unlock")
        self.lock_btn.toggled.connect(self._on_lock)

        layout.addWidget(self.icon_label)
        layout.addWidget(self.name_label, 1)
        layout.addWidget(self.bat_pill)
        layout.addWidget(self.status_dot)
        layout.addWidget(self.eye_btn)
        layout.addWidget(self.lock_btn)

    def _sync_eye(self) -> None:
        on = self.eye_btn.isChecked()
        self.eye_btn.setIcon(load_svg_icon("visibility" if on else "visibility_off", self._icon_color if on else "#64748B", 15))

    def _sync_lock(self) -> None:
        locked = self.lock_btn.isChecked()
        self.lock_btn.setIcon(load_svg_icon("lock" if locked else "lock_open", "#F59E0B" if locked else "#64748B", 15))

    def _on_eye(self, checked: bool) -> None:
        self._sync_eye()
        self.visibility_toggled.emit(self.source_id, checked)

    def _on_lock(self, checked: bool) -> None:
        self._sync_lock()
        self.lock_toggled.emit(self.source_id, checked)

    def set_battery(self, pct: Optional[int]) -> None:
        if pct is None:
            self.bat_pill.setVisible(False)
            return
        self.bat_lbl.setText(f"{int(pct)}%")
        self.bat_pill.setVisible(True)

    def set_status(self, status: str) -> None:
        if status == "connected":
            c = "#22C55E"
            tip = "Connected (live frames)"
        elif status == "reconnecting":
            c = "#F59E0B"
            tip = "Connecting..."
        else:
            c = "#EF4444"
            tip = "Disconnected"
        self.status_dot.setStyleSheet(f"background: {c}; border-radius: 4px;")
        self.status_dot.setToolTip(tip)


class SourcesPanel(QFrame):
    selection_changed = Signal(str)
    context_action = Signal(str, object)
    visibility_toggled = Signal(str, bool)
    lock_toggled = Signal(str, bool)

    def __init__(self, icon_color: str = "#CBD5E1", accent_color: str = "#A3E635", parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.setObjectName("DockFrame")
        self._icon_color = icon_color
        self._accent = accent_color
        self._rows: dict[str, SourceRowWidget] = {}

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        header_bar = QFrame()
        header_bar.setObjectName("DockHeaderBar")
        header_bar.setFixedHeight(24)
        hl = QHBoxLayout(header_bar)
        hl.setContentsMargins(6, 0, 4, 0)
        title = QLabel("Sources")
        title.setObjectName("DockHeaderTitle")
        pop = QToolButton()
        pop.setIcon(load_svg_icon("open_in_new", "#64748B", 13))
        pop.setEnabled(False)
        hl.addWidget(title)
        hl.addStretch()
        hl.addWidget(pop)
        root.addWidget(header_bar)

        self.list_widget = QListWidget()
        self.list_widget.setContextMenuPolicy(Qt.CustomContextMenu)
        self.list_widget.customContextMenuRequested.connect(self._show_context_menu)
        self.list_widget.currentRowChanged.connect(self._on_row_changed)
        self.list_widget.itemDoubleClicked.connect(
            lambda item: self.context_action.emit("properties", item.data(Qt.UserRole))
        )
        root.addWidget(self.list_widget, 1)

    def set_theme_colors(self, icon_color: str, accent_color: str) -> None:
        self._icon_color = icon_color
        self._accent = accent_color

    def set_sources(
        self,
        sources: list[dict[str, Any]],
        selected_id: str,
        statuses: dict[str, str],
        batteries: dict[str, int],
    ) -> None:
        self.list_widget.blockSignals(True)
        self.list_widget.clear()
        self._rows.clear()

        selected_row = -1
        for idx, src in enumerate(sources):
            item = QListWidgetItem(self.list_widget)
            item.setData(Qt.UserRole, src["id"])
            row_widget = SourceRowWidget(
                src,
                status=statuses.get(src["id"], "disconnected"),
                battery=batteries.get(src["id"]),
                icon_color=self._icon_color,
                accent_color=self._accent,
            )
            row_widget.visibility_toggled.connect(self.visibility_toggled.emit)
            row_widget.lock_toggled.connect(self.lock_toggled.emit)
            item.setSizeHint(QSize(0, 30))
            self.list_widget.addItem(item)
            self.list_widget.setItemWidget(item, row_widget)
            self._rows[src["id"]] = row_widget
            if src["id"] == selected_id:
                selected_row = idx

        if selected_row >= 0:
            self.list_widget.setCurrentRow(selected_row)
        self.list_widget.blockSignals(False)

    def update_status(self, source_id: str, status: str) -> None:
        row = self._rows.get(source_id)
        if row is not None:
            row.set_status(status)

    def update_battery(self, source_id: str, pct: int) -> None:
        row = self._rows.get(source_id)
        if row is not None:
            row.set_battery(pct)

    def _on_row_changed(self, row: int) -> None:
        item = self.list_widget.item(row)
        if item is not None:
            self.selection_changed.emit(item.data(Qt.UserRole))

    def _show_context_menu(self, pos: QPoint) -> None:
        item = self.list_widget.itemAt(pos)
        menu = QMenu(self)
        add_m = menu.addMenu("Add")
        add_m.addAction("PrismCam Phone (Wi-Fi)").triggered.connect(lambda: self.context_action.emit("add_wifi", None))
        add_m.addAction("PrismCam Phone (USB ADB)").triggered.connect(lambda: self.context_action.emit("add_usb", None))
        add_m.addAction("Color Source").triggered.connect(lambda: self.context_action.emit("add_color", None))
        add_m.addAction("Image").triggered.connect(lambda: self.context_action.emit("add_image", None))
        add_m.addAction("Text").triggered.connect(lambda: self.context_action.emit("add_text", None))

        if item is not None:
            sid = item.data(Qt.UserRole)
            self.selection_changed.emit(sid)
            menu.addSeparator()
            order_m = menu.addMenu("Order")
            order_m.addAction("Move Up\tCtrl+Up").triggered.connect(lambda: self.context_action.emit("move_up", sid))
            order_m.addAction("Move Down\tCtrl+Down").triggered.connect(lambda: self.context_action.emit("move_down", sid))
            order_m.addAction("Move to Top\tCtrl+Home").triggered.connect(lambda: self.context_action.emit("move_top", sid))
            order_m.addAction("Move to Bottom\tCtrl+End").triggered.connect(lambda: self.context_action.emit("move_bottom", sid))

            tr_m = menu.addMenu("Transform")
            tr_m.addAction("Edit Transform...\tCtrl+E").triggered.connect(lambda: self.context_action.emit("edit_transform", sid))
            tr_m.addAction("Copy Transform").triggered.connect(lambda: self.context_action.emit("copy_transform", sid))
            tr_m.addAction("Paste Transform").triggered.connect(lambda: self.context_action.emit("paste_transform", sid))
            tr_m.addAction("Reset Transform\tCtrl+R").triggered.connect(lambda: self.context_action.emit("reset_transform", sid))
            tr_m.addSeparator()
            tr_m.addAction("Rotate 90 degrees CW").triggered.connect(lambda: self.context_action.emit("rot_cw", sid))
            tr_m.addAction("Rotate 90 degrees CCW").triggered.connect(lambda: self.context_action.emit("rot_ccw", sid))
            tr_m.addAction("Rotate 180 degrees").triggered.connect(lambda: self.context_action.emit("rot_180", sid))
            tr_m.addSeparator()
            tr_m.addAction("Flip Horizontal").triggered.connect(lambda: self.context_action.emit("flip_h", sid))
            tr_m.addAction("Flip Vertical").triggered.connect(lambda: self.context_action.emit("flip_v", sid))
            tr_m.addSeparator()
            tr_m.addAction("Fit to screen\tCtrl+F").triggered.connect(lambda: self.context_action.emit("fit_screen", sid))
            tr_m.addAction("Stretch to screen\tCtrl+S").triggered.connect(lambda: self.context_action.emit("stretch_screen", sid))
            tr_m.addAction("Center to screen\tCtrl+D").triggered.connect(lambda: self.context_action.emit("center_screen", sid))

            menu.addSeparator()
            menu.addAction("Hide in Mixer").triggered.connect(lambda: self.context_action.emit("toggle_hide_in_mixer", sid))
            menu.addAction("Set Color").triggered.connect(lambda: self.context_action.emit("set_color", sid))
            menu.addAction("Rename").triggered.connect(lambda: self.context_action.emit("rename", sid))
            menu.addAction("Remove").triggered.connect(lambda: self.context_action.emit("remove", sid))
            menu.addSeparator()
            menu.addAction("Filters").triggered.connect(lambda: self.context_action.emit("filters", sid))
            menu.addAction("Properties").triggered.connect(lambda: self.context_action.emit("properties", sid))

        menu.exec(self.list_widget.mapToGlobal(pos))
