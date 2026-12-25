"""
Custom PySide6 studio widgets & themes for PrismCam PC Client:
  - Dual theme QSS generator ("Prism Dark" cyan/slate + "Prism Lime" obsidian/lime)
  - Flicker-free 16:9 PreviewCanvas with true standby overlays
  - OBS-style segmented horizontal AudioMixerDock (dB meter -60..0 dB)
  - Multi-device SourcesPanel (camera icon, live status dot, eye toggle, lock toggle)
"""

from __future__ import annotations

from typing import Any, Optional

from PySide6.QtCore import QRect, QRectF, QSize, Qt, Signal
from PySide6.QtGui import (
    QColor,
    QFont,
    QImage,
    QLinearGradient,
    QPainter,
    QPen,
    QPixmap,
)
from PySide6.QtWidgets import (
    QFrame,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QPushButton,
    QScrollArea,
    QSizePolicy,
    QSlider,
    QToolButton,
    QVBoxLayout,
    QWidget,
)


THEMES: dict[str, dict[str, str]] = {
    "Prism Dark": {
        "bg": "#1E2022",
        "panel": "#2B2E31",
        "sidebar": "#16181A",
        "input": "#1A1C1E",
        "border": "#3A3F44",
        "hover": "#353A40",
        "accent": "#00BCD4",
        "accent_hover": "#26C6DA",
        "accent_text": "#0B0D0C",
        "danger": "#E91E63",
        "danger_hover": "#D81B60",
        "ok": "#22C55E",
        "warn": "#F59E0B",
        "text": "#F1F5F9",
        "muted": "#94A3B8",
    },
    "Prism Lime": {
        "bg": "#0B0D0C",
        "panel": "#161918",
        "sidebar": "#111413",
        "input": "#0E1110",
        "border": "#262B29",
        "hover": "#212624",
        "accent": "#A3E635",
        "accent_hover": "#B4F04F",
        "accent_text": "#0B0D0C",
        "danger": "#EF4444",
        "danger_hover": "#DC2626",
        "ok": "#A3E635",
        "warn": "#F59E0B",
        "text": "#F8FAFC",
        "muted": "#94A3B8",
    },
}


def get_theme_palette(theme_name: str) -> dict[str, str]:
    return THEMES.get(theme_name, THEMES["Prism Dark"])


def build_stylesheet(theme_name: str) -> str:
    t = get_theme_palette(theme_name)
    return f"""
        QMainWindow, QDialog {{
            background-color: {t["bg"]};
            color: {t["text"]};
            font-family: "Segoe UI", "Inter", sans-serif;
            font-size: 12px;
        }}
        QWidget {{
            color: {t["text"]};
            font-family: "Segoe UI", "Inter", sans-serif;
        }}
        QMenuBar {{
            background-color: {t["sidebar"]};
            color: {t["text"]};
            border-bottom: 1px solid {t["border"]};
            padding: 2px 4px;
        }}
        QMenuBar::item {{
            background: transparent;
            padding: 4px 10px;
            border-radius: 4px;
        }}
        QMenuBar::item:selected {{
            background-color: {t["hover"]};
        }}
        QMenu {{
            background-color: {t["panel"]};
            border: 1px solid {t["border"]};
            padding: 4px;
        }}
        QMenu::item {{
            padding: 6px 24px 6px 14px;
            border-radius: 4px;
        }}
        QMenu::item:selected {{
            background-color: {t["accent"]};
            color: {t["accent_text"]};
        }}
        QMenu::separator {{
            height: 1px;
            background: {t["border"]};
            margin: 4px 8px;
        }}
        QFrame#DockFrame, QFrame#ToolbarFrame {{
            background-color: {t["panel"]};
            border: 1px solid {t["border"]};
            border-radius: 6px;
        }}
        QFrame#SidebarFrame {{
            background-color: {t["sidebar"]};
            border-right: 1px solid {t["border"]};
        }}
        QLabel#DockHeader {{
            color: {t["muted"]};
            font-size: 11px;
            font-weight: 700;
            letter-spacing: 0.6px;
            padding: 5px 8px;
            background-color: {t["sidebar"]};
            border-bottom: 1px solid {t["border"]};
            border-top-left-radius: 5px;
            border-top-right-radius: 5px;
        }}
        QPushButton {{
            background-color: {t["hover"]};
            border: 1px solid {t["border"]};
            border-radius: 5px;
            color: {t["text"]};
            padding: 5px 12px;
            font-weight: 600;
        }}
        QPushButton:hover {{
            border-color: {t["accent"]};
        }}
        QPushButton:pressed {{
            background-color: {t["input"]};
        }}
        QPushButton#AccentButton {{
            background-color: {t["accent"]};
            border: 1px solid {t["accent"]};
            color: {t["accent_text"]};
            font-weight: 700;
        }}
        QPushButton#AccentButton:hover {{
            background-color: {t["accent_hover"]};
        }}
        QPushButton#StopButton {{
            background-color: {t["danger"]};
            border: 1px solid {t["danger"]};
            color: #FFFFFF;
            font-weight: 700;
        }}
        QPushButton#StopButton:hover {{
            background-color: {t["danger_hover"]};
        }}
        QToolButton {{
            background: transparent;
            border: 1px solid transparent;
            border-radius: 4px;
            padding: 3px;
            color: {t["text"]};
        }}
        QToolButton:hover {{
            background-color: {t["hover"]};
            border-color: {t["border"]};
        }}
        QLineEdit, QSpinBox, QComboBox, QKeySequenceEdit, QPlainTextEdit {{
            background-color: {t["input"]};
            border: 1px solid {t["border"]};
            border-radius: 4px;
            padding: 4px 8px;
            color: {t["text"]};
            selection-background-color: {t["accent"]};
            selection-color: {t["accent_text"]};
        }}
        QLineEdit:focus, QSpinBox:focus, QComboBox:focus, QKeySequenceEdit:focus {{
            border-color: {t["accent"]};
        }}
        QComboBox::drop-down {{
            border: none;
            width: 20px;
        }}
        QComboBox QAbstractItemView {{
            background-color: {t["panel"]};
            border: 1px solid {t["border"]};
            selection-background-color: {t["accent"]};
            selection-color: {t["accent_text"]};
        }}
        QListWidget {{
            background-color: transparent;
            border: none;
            outline: none;
        }}
        QListWidget::item {{
            border-radius: 5px;
            padding: 1px;
            margin: 1px 2px;
        }}
        QListWidget::item:selected {{
            background-color: {t["hover"]};
            border: 1px solid {t["accent"]};
        }}
        QSlider::groove:horizontal {{
            height: 4px;
            background: {t["input"]};
            border: 1px solid {t["border"]};
            border-radius: 2px;
        }}
        QSlider::sub-page:horizontal {{
            background: {t["accent"]};
            border-radius: 2px;
        }}
        QSlider::handle:horizontal {{
            width: 12px;
            height: 12px;
            margin: -5px 0;
            border-radius: 6px;
            background: {t["text"]};
            border: 2px solid {t["accent"]};
        }}
        QStatusBar {{
            background-color: {t["sidebar"]};
            border-top: 1px solid {t["border"]};
            color: {t["muted"]};
            font-size: 11px;
        }}
        QSplitter::handle {{
            background-color: {t["bg"]};
        }}
        QSplitter::handle:horizontal {{
            width: 6px;
        }}
        QSplitter::handle:vertical {{
            height: 6px;
        }}
        QScrollArea {{
            background: transparent;
            border: none;
        }}
        QCheckBox {{
            spacing: 8px;
        }}
        QGroupBox {{
            border: 1px solid {t["border"]};
            border-radius: 6px;
            margin-top: 10px;
            padding: 10px;
            font-weight: 700;
            color: {t["accent"]};
        }}
        QGroupBox::title {{
            subcontrol-origin: margin;
            left: 10px;
            padding: 0 6px;
        }}
    """


# ---------------------------------------------------------------------------
# Center 16:9 Live Preview Canvas
# ---------------------------------------------------------------------------
class PreviewCanvas(QWidget):
    """Hardware-friendly matte-black canvas displaying live QImage frames cleanly."""

    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self._image: Optional[QImage] = None
        self._overlay_text: str = "Disconnected — Waiting for signal..."
        self._sub_text: str = "Click Start or configure a phone source below."
        self._preview_enabled: bool = True
        self._accent_color = QColor("#00BCD4")
        self.setMinimumSize(480, 270)
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Expanding)
        self.setAttribute(Qt.WA_OpaquePaintEvent, True)

    def set_theme_accent(self, hex_color: str) -> None:
        self._accent_color = QColor(hex_color)
        self.update()

    def set_frame(self, qimage: Optional[QImage]) -> None:
        self._image = qimage
        self.update()

    def set_standby(self, title: str, subtitle: str = "") -> None:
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
        painter.setRenderHint(QPainter.Antialiasing, True)

        rect = self.rect()
        # Outer obsidian stage
        painter.fillRect(rect, QColor("#0B0D0C"))

        # Maintain 16:9 inner stage border
        w, h = rect.width(), rect.height()
        target_ratio = 16.0 / 9.0
        if (w / max(h, 1)) > target_ratio:
            stage_h = h - 12
            stage_w = int(stage_h * target_ratio)
        else:
            stage_w = w - 12
            stage_h = int(stage_w / target_ratio)
        stage_x = (w - stage_w) // 2
        stage_y = (h - stage_h) // 2
        stage_rect = QRect(stage_x, stage_y, max(stage_w, 1), max(stage_h, 1))

        painter.fillRect(stage_rect, QColor("#070808"))
        painter.setPen(QPen(QColor("#262B29"), 1))
        painter.drawRect(stage_rect)

        if not self._preview_enabled:
            self._draw_centered_message(
                painter,
                stage_rect,
                "Preview Disabled",
                "Virtual camera output continues running in the background.",
            )
            return

        if self._image is not None and not self._image.isNull():
            scaled = self._image.scaled(
                stage_rect.size(),
                Qt.KeepAspectRatio,
                Qt.SmoothTransformation,
            )
            px = stage_rect.x() + (stage_rect.width() - scaled.width()) // 2
            py = stage_rect.y() + (stage_rect.height() - scaled.height()) // 2
            painter.drawImage(px, py, scaled)
        else:
            self._draw_centered_message(painter, stage_rect, self._overlay_text, self._sub_text)

    def _draw_centered_message(self, painter: QPainter, rect: QRect, title: str, subtitle: str) -> None:
        title_font = QFont("Segoe UI", 14, QFont.DemiBold)
        sub_font = QFont("Segoe UI", 10)
        painter.setFont(title_font)
        painter.setPen(QColor("#E2E8F0"))
        title_rect = QRect(rect.x(), rect.y() + rect.height() // 2 - 26, rect.width(), 28)
        painter.drawText(title_rect, Qt.AlignCenter, title)

        if subtitle:
            painter.setFont(sub_font)
            painter.setPen(QColor("#64748B"))
            sub_rect = QRect(rect.x() + 20, rect.y() + rect.height() // 2 + 6, rect.width() - 40, 24)
            painter.drawText(sub_rect, Qt.AlignCenter, subtitle)


# ---------------------------------------------------------------------------
# OBS-Style Horizontal Segmented dB Audio Meter
# ---------------------------------------------------------------------------
class DbMeterWidget(QWidget):
    """Segmented horizontal audio level meter (-60 dB to 0 dB) with peak hold."""

    def __init__(self, parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self._level_db: float = -60.0
        self._peak_db: float = -60.0
        self._muted: bool = False
        self.setFixedHeight(16)
        self.setMinimumWidth(140)

    def set_level_db(self, db: float, decay_step: float = 1.6, muted: bool = False) -> None:
        self._muted = muted
        clamped = -60.0 if muted else max(-60.0, min(0.0, db))
        if clamped >= self._level_db:
            self._level_db = clamped
        else:
            self._level_db = max(clamped, self._level_db - decay_step)

        if self._level_db >= self._peak_db:
            self._peak_db = self._level_db
        else:
            self._peak_db = max(self._level_db, self._peak_db - decay_step * 0.45)
        self.update()

    def paintEvent(self, _event) -> None:  # noqa: N802
        painter = QPainter(self)
        w = self.width()
        h = self.height()
        meter_h = 8
        bar_rect = QRectF(0, 0, w, meter_h)

        # Dark meter trough
        painter.fillRect(bar_rect, QColor("#111315"))

        # Active gradient fill (green -> amber -> red)
        norm = max(0.0, min(1.0, (self._level_db + 60.0) / 60.0))
        if not self._muted and norm > 0.0:
            grad = QLinearGradient(0, 0, w, 0)
            grad.setColorAt(0.0, QColor("#22C55E"))
            grad.setColorAt(0.65, QColor("#84CC16"))
            grad.setColorAt(0.83, QColor("#F59E0B"))
            grad.setColorAt(1.0, QColor("#EF4444"))
            painter.fillRect(QRectF(0, 0, w * norm, meter_h), grad)

        # Peak hold tick
        peak_norm = max(0.0, min(1.0, (self._peak_db + 60.0) / 60.0))
        if not self._muted and peak_norm > 0.02:
            px = min(w - 2.0, peak_norm * w)
            painter.fillRect(QRectF(px, 0, 2.0, meter_h), QColor("#FFFFFF"))

        # Subtle segment dividers
        painter.setPen(QPen(QColor("#1E2022"), 1))
        step = max(w / 24.0, 6.0)
        x = step
        while x < w:
            painter.drawLine(int(x), 0, int(x), meter_h)
            x += step

        # dB ticks labels underneath
        painter.setFont(QFont("Segoe UI", 7))
        painter.setPen(QColor("#64748B"))
        for db_mark in (-60, -40, -20, -10, 0):
            tx = ((db_mark + 60) / 60.0) * w
            label = str(db_mark)
            if db_mark == -60:
                painter.drawText(QRectF(0, meter_h + 1, 24, 9), Qt.AlignLeft, label)
            elif db_mark == 0:
                painter.drawText(QRectF(w - 18, meter_h + 1, 18, 9), Qt.AlignRight, label)
            else:
                painter.drawText(QRectF(tx - 12, meter_h + 1, 24, 9), Qt.AlignCenter, label)


class AudioMixerChannel(QWidget):
    volume_changed = Signal(str, int)
    mute_toggled = Signal(str, bool)
    gear_clicked = Signal(str)

    def __init__(self, source: dict[str, Any], parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.source_id = source["id"]
        layout = QVBoxLayout(self)
        layout.setContentsMargins(8, 6, 8, 6)
        layout.setSpacing(4)

        top = QHBoxLayout()
        self.name_label = QLabel(source["name"])
        self.name_label.setStyleSheet("font-weight: 600; font-size: 11px;")
        self.db_label = QLabel("-∞ dB")
        self.db_label.setStyleSheet("color: #94A3B8; font-size: 10px;")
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
        self.mute_btn.setToolTip("Mute / Unmute")
        self.mute_btn.toggled.connect(self._on_mute)

        self.gear_btn = QToolButton()
        self.gear_btn.setText("⚙")
        self.gear_btn.setToolTip("Audio settings")
        self.gear_btn.clicked.connect(lambda: self.gear_clicked.emit(self.source_id))

        ctrl.addWidget(self.slider, 1)
        ctrl.addWidget(self.mute_btn)
        ctrl.addWidget(self.gear_btn)
        layout.addLayout(ctrl)

    def _on_volume(self, value: int) -> None:
        self.volume_changed.emit(self.source_id, value)

    def _on_mute(self, muted: bool) -> None:
        self.mute_btn.setText("🔇" if muted else "🔊")
        self.mute_toggled.emit(self.source_id, muted)

    def update_level(self, db: float, decay_step: float) -> None:
        muted = self.mute_btn.isChecked() or self.slider.value() == 0
        scaled_db = -60.0 if muted else db + (self.slider.value() - 100) * 0.25
        self.meter.set_level_db(scaled_db, decay_step=decay_step, muted=muted)
        if muted or scaled_db <= -59.5:
            self.db_label.setText("-∞ dB")
        else:
            self.db_label.setText(f"{scaled_db:.1f} dB")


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

        header = QLabel("AUDIO MIXER")
        header.setObjectName("DockHeader")
        root.addWidget(header)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        self._container = QWidget()
        self._list_layout = QVBoxLayout(self._container)
        self._list_layout.setContentsMargins(4, 4, 4, 4)
        self._list_layout.setSpacing(4)
        self._list_layout.addStretch()
        scroll.setWidget(self._container)
        root.addWidget(scroll, 1)

        note = QLabel("Standby • Audio stream endpoint ready for upcoming Android PCM feed")
        note.setStyleSheet("color: #64748B; font-size: 10px; padding: 4px 8px;")
        root.addWidget(note)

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
            db = active_levels_db.get(sid, -60.0)
            ch.update_level(db, decay_step=decay_step)


# ---------------------------------------------------------------------------
# Bottom-Left Sources Panel (OBS-style multi-device list)
# ---------------------------------------------------------------------------
class SourceRowWidget(QWidget):
    visibility_toggled = Signal(str, bool)
    lock_toggled = Signal(str, bool)

    def __init__(self, source: dict[str, Any], status: str = "disconnected", parent: Optional[QWidget] = None) -> None:
        super().__init__(parent)
        self.source_id = source["id"]

        layout = QHBoxLayout(self)
        layout.setContentsMargins(6, 4, 6, 4)
        layout.setSpacing(6)

        self.status_dot = QLabel("●")
        self.status_dot.setFixedWidth(12)
        self.set_status(status)

        mode_icon = "📷" if source.get("mode") == "wifi" else "🔌"
        self.icon_label = QLabel(mode_icon)
        self.icon_label.setFixedWidth(18)

        self.name_label = QLabel(source["name"])
        self.name_label.setStyleSheet("font-size: 12px; font-weight: 500;")

        self.eye_btn = QToolButton()
        self.eye_btn.setCheckable(True)
        self.eye_btn.setChecked(bool(source.get("visible", True)))
        self.eye_btn.setText("👁" if self.eye_btn.isChecked() else "🚫")
        self.eye_btn.setToolTip("Show / Hide Source")
        self.eye_btn.toggled.connect(self._on_eye)

        self.lock_btn = QToolButton()
        self.lock_btn.setCheckable(True)
        self.lock_btn.setChecked(bool(source.get("locked", False)))
        self.lock_btn.setText("🔒" if self.lock_btn.isChecked() else "🔓")
        self.lock_btn.setToolTip("Lock / Unlock Source")
        self.lock_btn.toggled.connect(self._on_lock)

        layout.addWidget(self.status_dot)
        layout.addWidget(self.icon_label)
        layout.addWidget(self.name_label, 1)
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
            self.status_dot.setStyleSheet("color: #22C55E; font-size: 11px;")
            self.status_dot.setToolTip("Connected (receiving live frames)")
        elif status == "reconnecting":
            self.status_dot.setStyleSheet("color: #F59E0B; font-size: 11px;")
            self.status_dot.setToolTip("Connecting / Reconnecting...")
        else:
            self.status_dot.setStyleSheet("color: #EF4444; font-size: 11px;")
            self.status_dot.setToolTip("Disconnected")


class SourcesPanel(QFrame):
    selection_changed = Signal(str)
    add_clicked = Signal()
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

        header = QLabel("SOURCES")
        header.setObjectName("DockHeader")
        root.addWidget(header)

        self.list_widget = QListWidget()
        self.list_widget.currentRowChanged.connect(self._on_row_changed)
        root.addWidget(self.list_widget, 1)

        footer = QHBoxLayout()
        footer.setContentsMargins(6, 4, 6, 6)
        footer.setSpacing(4)

        self.add_btn = QToolButton()
        self.add_btn.setText("＋")
        self.add_btn.setToolTip("Add Source")
        self.add_btn.clicked.connect(self.add_clicked.emit)

        self.remove_btn = QToolButton()
        self.remove_btn.setText("－")
        self.remove_btn.setToolTip("Remove Selected Source")
        self.remove_btn.clicked.connect(self._emit_remove)

        self.props_btn = QToolButton()
        self.props_btn.setText("⚙")
        self.props_btn.setToolTip("Source Properties")
        self.props_btn.clicked.connect(self._emit_props)

        footer.addWidget(self.add_btn)
        footer.addWidget(self.remove_btn)
        footer.addStretch()
        footer.addWidget(self.props_btn)
        root.addLayout(footer)

    def set_sources(
        self,
        sources: list[dict[str, Any]],
        selected_id: str,
        statuses: dict[str, str],
    ) -> None:
        self.list_widget.blockSignals(True)
        self.list_widget.clear()
        self._rows.clear()

        selected_row = 0
        for idx, src in enumerate(sources):
            item = QListWidgetItem(self.list_widget)
            item.setData(Qt.UserRole, src["id"])
            row_widget = SourceRowWidget(src, status=statuses.get(src["id"], "disconnected"))
            row_widget.visibility_toggled.connect(self.visibility_toggled.emit)
            row_widget.lock_toggled.connect(self.lock_toggled.emit)
            item.setSizeHint(QSize(0, 34))
            self.list_widget.addItem(item)
            self.list_widget.setItemWidget(item, row_widget)
            self._rows[src["id"]] = row_widget
            if src["id"] == selected_id:
                selected_row = idx

        if self.list_widget.count() > 0:
            self.list_widget.setCurrentRow(selected_row)
        self.list_widget.blockSignals(False)

    def update_status(self, source_id: str, status: str) -> None:
        row = self._rows.get(source_id)
        if row is not None:
            row.set_status(status)

    def current_source_id(self) -> Optional[str]:
        item = self.list_widget.currentItem()
        if item is None:
            return None
        return item.data(Qt.UserRole)

    def _on_row_changed(self, row: int) -> None:
        item = self.list_widget.item(row)
        if item is not None:
            self.selection_changed.emit(item.data(Qt.UserRole))

    def _emit_remove(self) -> None:
        sid = self.current_source_id()
        if sid:
            self.remove_clicked.emit(sid)

    def _emit_props(self) -> None:
        sid = self.current_source_id()
        if sid:
            self.properties_clicked.emit(sid)
