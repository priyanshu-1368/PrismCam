"""
Pixel-accurate DroidCam / OBS "Rachni" Studio widgets & themes for PrismCam PC Client.
Default Theme: "Rachni" (#242629/#2B2E31 chrome, #1C1E20 recessed panels, #000000 canvas,
#00BCD4 cyan primary accent, #D84A7E magenta-pink group headers).
Optional Theme: "Prism Lime" (#0B0D0C obsidian + #A3E635 electric lime).
"""

from __future__ import annotations

from typing import Any, Optional

from PySide6.QtCore import QPoint, QRect, QRectF, QSize, Qt, Signal
from PySide6.QtGui import (
    QColor,
    QFont,
    QImage,
    QLinearGradient,
    QPainter,
    QPen,
)
from PySide6.QtWidgets import (
    QFrame,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QMenu,
    QScrollArea,
    QSizePolicy,
    QSlider,
    QToolButton,
    QVBoxLayout,
    QWidget,
)

from themes import THEMES, build_stylesheet, get_theme_palette  # noqa: F401


# ---------------------------------------------------------------------------
# Pure Black 16:9 Live Preview Canvas
# ---------------------------------------------------------------------------
class PreviewCanvas(QWidget):
    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self._image: Optional[QImage] = None
        self._overlay_text: str = ""
        self._sub_text: str = ""
        self._preview_enabled: bool = True
        self.setMinimumSize(480, 270)
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Expanding)
        self.setAttribute(Qt.WA_OpaquePaintEvent, True)

    def set_frame(self, qimage: Optional[QImage]) -> None:
        self._image = qimage
        self.update()

    def set_standby(self, title: str = "", subtitle: str = "") -> None:
        self._image = None
        self._overlay_text = title
        self._sub_text = subtitle
        self.update()

    def set_preview_enabled(self, enabled: bool) -> None:
        self._preview_enabled = enabled
        self.update()

    def paintEvent(self, _event) -> None:  # noqa: N802
        painter = QPainter(self)
        painter.setRenderHint(QPainter.SmoothPixmapTransform, True)

        rect = self.rect()
        # Rachni surrounding stage chrome
        painter.fillRect(rect, QColor("#242629"))

        w, h = rect.width(), rect.height()
        target_ratio = 16.0 / 9.0
        if (w / max(h, 1)) > target_ratio:
            stage_h = max(h - 14, 1)
            stage_w = int(stage_h * target_ratio)
        else:
            stage_w = max(w - 14, 1)
            stage_h = int(stage_w / target_ratio)
        stage_x = (w - stage_w) // 2
        stage_y = (h - stage_h) // 2
        stage_rect = QRect(stage_x, stage_y, stage_w, stage_h)

        # Pure #000000 preview canvas matching Rachni screenshot
        painter.fillRect(stage_rect, QColor("#000000"))

        if not self._preview_enabled:
            self._draw_message(painter, stage_rect, "Preview Disabled", "Virtual camera stream remains active.")
            return

        if self._image is not None and not self._image.isNull():
            scaled = self._image.scaled(stage_rect.size(), Qt.KeepAspectRatio, Qt.SmoothTransformation)
            px = stage_rect.x() + (stage_rect.width() - scaled.width()) // 2
            py = stage_rect.y() + (stage_rect.height() - scaled.height()) // 2
            painter.drawImage(px, py, scaled)
        elif self._overlay_text:
            self._draw_message(painter, stage_rect, self._overlay_text, self._sub_text)

    def _draw_message(self, painter: QPainter, rect: QRect, title: str, subtitle: str) -> None:
        painter.setFont(QFont("Segoe UI", 12, QFont.DemiBold))
        painter.setPen(QColor("#CBD5E1"))
        painter.drawText(QRect(rect.x(), rect.y() + rect.height() // 2 - 20, rect.width(), 24), Qt.AlignCenter, title)
        if subtitle:
            painter.setFont(QFont("Segoe UI", 10))
            painter.setPen(QColor("#64748B"))
            painter.drawText(
                QRect(rect.x() + 16, rect.y() + rect.height() // 2 + 8, rect.width() - 32, 22),
                Qt.AlignCenter,
                subtitle,
            )


# ---------------------------------------------------------------------------
# OBS/Rachni Audio Mixer Dock (-60 to 0 dB with fine ticks)
# ---------------------------------------------------------------------------
class DbMeterWidget(QWidget):
    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self._level_db: float = -60.0
        self._peak_db: float = -60.0
        self._muted: bool = False
        self.setFixedHeight(20)
        self.setMinimumWidth(180)

    def set_level_db(self, db: float, decay_step: float = 1.6, muted: bool = False) -> None:
        self._muted = muted
        clamped = -60.0 if muted else max(-60.0, min(0.0, db))
        self._level_db = clamped if clamped >= self._level_db else max(clamped, self._level_db - decay_step)
        self._peak_db = self._level_db if self._level_db >= self._peak_db else max(self._level_db, self._peak_db - decay_step * 0.4)
        self.update()

    def paintEvent(self, _event) -> None:  # noqa: N802
        painter = QPainter(self)
        w = self.width()
        bar_h = 5

        # OBS zone backgrounds: green (-60..-20), amber (-20..-9), red (-9..0)
        x_20 = (40.0 / 60.0) * w
        x_9 = (51.0 / 60.0) * w
        painter.fillRect(QRectF(0, 0, x_20, bar_h), QColor("#1E4620"))
        painter.fillRect(QRectF(x_20, 0, x_9 - x_20, bar_h), QColor("#573A12"))
        painter.fillRect(QRectF(x_9, 0, w - x_9, bar_h), QColor("#5C1616"))

        # Active signal fill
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

        # Peak tick
        peak_norm = max(0.0, min(1.0, (self._peak_db + 60.0) / 60.0))
        if not self._muted and peak_norm > 0.02:
            painter.fillRect(QRectF(min(w - 2.0, peak_norm * w), 0, 2.0, bar_h), QColor("#FFFFFF"))

        # Fine tick marks & labels (-60 .. 0 dB)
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

    def __init__(self, source: dict[str, Any], parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.source_id = source["id"]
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
        self.mute_btn.setChecked(bool(source.get("audio_muted", False)))
        self.mute_btn.setText("🔇" if self.mute_btn.isChecked() else "🔊")
        self.mute_btn.toggled.connect(self._on_mute)

        self.gear_btn = QToolButton()
        self.gear_btn.setText("⚙")
        self.gear_btn.clicked.connect(lambda: self.gear_clicked.emit(self.source_id))

        ctrl.addWidget(self.slider, 1)
        ctrl.addWidget(self.mute_btn)
        ctrl.addWidget(self.gear_btn)
        layout.addLayout(ctrl)

    def _on_volume(self, value: int) -> None:
        self.volume_changed.emit(self.source_id, value)
        if value == 0:
            self.db_label.setText("-∞ dB")
        else:
            db = (value - 100) * 0.6
            self.db_label.setText(f"{db:.1f} dB")

    def _on_mute(self, muted: bool) -> None:
        self.mute_btn.setText("🔇" if muted else "🔊")
        self.mute_toggled.emit(self.source_id, muted)

    def update_level(self, db: float, decay_step: float) -> None:
        muted = self.mute_btn.isChecked() or self.slider.value() == 0
        self.meter.set_level_db(db, decay_step=decay_step, muted=muted)


class AudioMixerDock(QFrame):
    volume_changed = Signal(str, int)
    mute_toggled = Signal(str, bool)
    audio_settings_requested = Signal()

    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.setObjectName("DockFrame")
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
        pop = QToolButton()
        pop.setText("⧉")
        pop.setEnabled(False)
        hl.addWidget(title)
        hl.addStretch()
        hl.addWidget(pop)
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
            ch = AudioMixerChannel(src)
            ch.volume_changed.connect(self.volume_changed.emit)
            ch.mute_toggled.connect(self.mute_toggled.emit)
            ch.gear_clicked.connect(lambda _id: self.audio_settings_requested.emit())
            self._channels[src["id"]] = ch
            self._list_layout.insertWidget(self._list_layout.count() - 1, ch)

    def tick_meters(self, decay_rate: str, active_levels_db: dict[str, float]) -> None:
        decay_step = {"Fast": 3.2, "Medium": 1.6, "Slow": 0.7}.get(decay_rate, 1.6)
        for sid, ch in self._channels.items():
            ch.update_level(active_levels_db.get(sid, -60.0), decay_step=decay_step)


# ---------------------------------------------------------------------------
# OBS/Rachni Bottom-Left Sources Dock
# ---------------------------------------------------------------------------
class SourceRowWidget(QWidget):
    visibility_toggled = Signal(str, bool)
    lock_toggled = Signal(str, bool)

    def __init__(self, source: dict[str, Any], status: str = "disconnected", parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.source_id = source["id"]

        layout = QHBoxLayout(self)
        layout.setContentsMargins(6, 2, 6, 2)
        layout.setSpacing(6)

        self.icon_label = QLabel("📷")
        self.icon_label.setFixedWidth(18)

        self.name_label = QLabel(source["name"])
        self.name_label.setStyleSheet("font-size: 12px;")

        self.status_dot = QLabel("●")
        self.status_dot.setFixedWidth(12)
        self.set_status(status)

        self.eye_btn = QToolButton()
        self.eye_btn.setCheckable(True)
        self.eye_btn.setChecked(bool(source.get("visible", True)))
        self.eye_btn.setText("👁" if self.eye_btn.isChecked() else "🚫")
        self.eye_btn.setToolTip("Show / Hide")
        self.eye_btn.toggled.connect(self._on_eye)

        self.lock_btn = QToolButton()
        self.lock_btn.setCheckable(True)
        self.lock_btn.setChecked(bool(source.get("locked", False)))
        self.lock_btn.setText("🔒" if self.lock_btn.isChecked() else "🔓")
        self.lock_btn.setToolTip("Lock / Unlock")
        self.lock_btn.toggled.connect(self._on_lock)

        layout.addWidget(self.icon_label)
        layout.addWidget(self.name_label, 1)
        layout.addWidget(self.status_dot)
        layout.addWidget(self.eye_btn)
        layout.addWidget(self.lock_btn)

    def _on_eye(self, checked: bool) -> None:
        self.eye_btn.setText("👁" if checked else "🚫")
        self.visibility_toggled.emit(self.source_id, checked)

    def _on_lock(self, checked: bool) -> None:
        self.lock_btn.setText("🔒" if checked else "🔓")
        self.lock_toggled.emit(self.source_id, checked)

    def set_status(self, status: str) -> None:
        if status == "connected":
            self.status_dot.setStyleSheet("color: #22C55E; font-size: 10px;")
            self.status_dot.setToolTip("Connected (live frames)")
        elif status == "reconnecting":
            self.status_dot.setStyleSheet("color: #F59E0B; font-size: 10px;")
            self.status_dot.setToolTip("Connecting...")
        else:
            self.status_dot.setStyleSheet("color: #EF4444; font-size: 10px;")
            self.status_dot.setToolTip("Disconnected")


class SourcesPanel(QFrame):
    selection_changed = Signal(str)
    add_wifi_clicked = Signal()
    add_usb_clicked = Signal()
    rename_clicked = Signal(str)
    remove_clicked = Signal(str)
    properties_clicked = Signal(str)
    visibility_toggled = Signal(str, bool)
    lock_toggled = Signal(str, bool)

    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.setObjectName("DockFrame")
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
        pop.setText("⧉")
        pop.setEnabled(False)
        hl.addWidget(title)
        hl.addStretch()
        hl.addWidget(pop)
        root.addWidget(header_bar)

        self.list_widget = QListWidget()
        self.list_widget.setContextMenuPolicy(Qt.CustomContextMenu)
        self.list_widget.customContextMenuRequested.connect(self._show_context_menu)
        self.list_widget.currentRowChanged.connect(self._on_row_changed)
        self.list_widget.itemDoubleClicked.connect(lambda item: self.properties_clicked.emit(item.data(Qt.UserRole)))
        root.addWidget(self.list_widget, 1)

    def set_sources(self, sources: list[dict[str, Any]], selected_id: str, statuses: dict[str, str]) -> None:
        self.list_widget.blockSignals(True)
        self.list_widget.clear()
        self._rows.clear()

        selected_row = -1
        for idx, src in enumerate(sources):
            item = QListWidgetItem(self.list_widget)
            item.setData(Qt.UserRole, src["id"])
            row_widget = SourceRowWidget(src, status=statuses.get(src["id"], "disconnected"))
            row_widget.visibility_toggled.connect(self.visibility_toggled.emit)
            row_widget.lock_toggled.connect(self.lock_toggled.emit)
            item.setSizeHint(QSize(0, 28))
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

    def _on_row_changed(self, row: int) -> None:
        item = self.list_widget.item(row)
        if item is not None:
            self.selection_changed.emit(item.data(Qt.UserRole))

    def _show_context_menu(self, pos: QPoint) -> None:
        item = self.list_widget.itemAt(pos)
        menu = QMenu(self)
        add_menu = menu.addMenu("Add")
        act_wifi = add_menu.addAction("Add Wi-Fi Phone")
        act_wifi.triggered.connect(self.add_wifi_clicked.emit)
        act_usb = add_menu.addAction("Add USB (ADB) Phone")
        act_usb.triggered.connect(self.add_usb_clicked.emit)

        if item is not None:
            sid = item.data(Qt.UserRole)
            menu.addSeparator()
            act_props = menu.addAction("Properties")
            act_props.triggered.connect(lambda: self.properties_clicked.emit(sid))
            act_ren = menu.addAction("Rename")
            act_ren.triggered.connect(lambda: self.rename_clicked.emit(sid))
            act_rem = menu.addAction("Remove")
            act_rem.triggered.connect(lambda: self.remove_clicked.emit(sid))

        menu.exec(self.list_widget.mapToGlobal(pos))
