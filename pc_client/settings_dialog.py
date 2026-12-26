"""
Emoji-free studio dialogs for PrismCam v3.0 PC Client:
  - SourcePropertiesDialog (Live GPU mini preview, Activate/Deactivate, WiFi IP, Port,
    Enable Audio, Allow AVC/H.264 HW accel, USB-gated Resolution, Video Format,
    auto-discovered Device dropdown + Refresh Device List, Defaults / OK / Cancel)
  - DiagnosticsDialog (Live decoded/written/heartbeat/x64/x86 counters + 1-click Test Pattern)
  - SettingsDialog (5-tab SVG sidebar: General, Audio, Video, Hotkeys, Advanced)
"""

from __future__ import annotations

import copy
from typing import Any, Callable, Optional

import numpy as np
from PySide6.QtCore import QSize, Qt, QTimer, Signal
from PySide6.QtGui import QIcon, QKeySequence
from PySide6.QtWidgets import (
    QCheckBox,
    QComboBox,
    QDialog,
    QFileDialog,
    QFormLayout,
    QGroupBox,
    QHBoxLayout,
    QKeySequenceEdit,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMessageBox,
    QPlainTextEdit,
    QPushButton,
    QScrollArea,
    QSpinBox,
    QStackedWidget,
    QToolButton,
    QVBoxLayout,
    QWidget,
)

from gpu_canvas import GpuPreviewCanvas
from icon_loader import load_svg_icon
from system_utils import (
    get_driver_arch_status,
    get_driver_status,
    launch_driver_installer,
    list_local_ipv4_interfaces,
    resolve_adb_path,
    run_adb_command,
)
from themes import THEME_NAMES


class SourcePropertiesDialog(QDialog):
    activate_toggled = Signal(str, bool)

    def __init__(
        self,
        source: dict[str, Any],
        is_active: bool = False,
        title: str = "Properties",
        icon: Optional[QIcon] = None,
        icon_color: str = "#CBD5E1",
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle(f"Properties for '{source.get('name', 'Source')}'" if title == "Properties" else title)
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(560, 610)
        self._source = copy.deepcopy(source)
        self._is_active = is_active
        self._icon_color = icon_color

        root = QVBoxLayout(self)
        root.setSpacing(10)

        # Live mini GPU preview at top
        self.mini_preview = GpuPreviewCanvas(interactive=False)
        self.mini_preview._show_selection_box = False
        self.mini_preview.setMinimumHeight(190)
        self.mini_preview.set_source(self._source)
        self.mini_preview.set_standby("No Live Signal", "Click Activate to start streaming")
        root.addWidget(self.mini_preview, 1)

        # Activate / Deactivate button
        act_row = QHBoxLayout()
        self.activate_btn = QPushButton("Deactivate" if is_active else "Activate")
        self.activate_btn.setObjectName("PrimaryDialogButton" if not is_active else "SecondaryButton")
        self.activate_btn.clicked.connect(self._toggle_activate)
        act_row.addWidget(self.activate_btn)
        act_row.addStretch()
        root.addLayout(act_row)

        form = QFormLayout()
        form.setSpacing(8)
        form.setLabelAlignment(Qt.AlignRight)

        self.name_edit = QLineEdit(str(self._source.get("name", "Phone Camera")))
        form.addRow("Source Name", self.name_edit)

        self.mode_combo = QComboBox()
        self.mode_combo.addItem("Wi-Fi (LAN)", "wifi")
        self.mode_combo.addItem("USB (Wired ADB)", "usb")
        self.mode_combo.setCurrentIndex(1 if self._source.get("mode") == "usb" else 0)
        self.mode_combo.currentIndexChanged.connect(self._on_mode_changed)
        form.addRow("Connection Mode", self.mode_combo)

        self.ip_edit = QLineEdit(str(self._source.get("ip", "192.168.1.10")))
        self.ip_edit.setPlaceholderText("e.g. 192.168.1.42")
        form.addRow("WiFi IP", self.ip_edit)

        self.port_spin = QSpinBox()
        self.port_spin.setRange(1, 65535)
        self.port_spin.setValue(int(self._source.get("port", 4747)))
        form.addRow("Port", self.port_spin)

        self.enable_audio_cb = QCheckBox("Enable Audio (OFF by default)")
        self.enable_audio_cb.setChecked(bool(self._source.get("enable_audio", False)))
        form.addRow("", self.enable_audio_cb)

        self.hw_accel_cb = QCheckBox("Allow AVC/H.264 hardware acceleration (D3D11VA / DXVA2)")
        self.hw_accel_cb.setChecked(bool(self._source.get("hw_accel", True)))
        form.addRow("", self.hw_accel_cb)

        self.res_combo = QComboBox()
        self.res_combo.addItem("640x480", "640x480")
        self.res_combo.addItem("1280x720", "1280x720")
        self.res_combo.addItem("1920x1080", "1920x1080")
        self.res_combo.addItem("2560x1440 (USB Only)", "2560x1440")
        self.res_combo.addItem("3840x2160 (USB Only)", "3840x2160")
        ri = self.res_combo.findData(str(self._source.get("resolution", "1920x1080")))
        self.res_combo.setCurrentIndex(ri if ri >= 0 else 2)
        form.addRow("Resolution", self.res_combo)

        self.fmt_combo = QComboBox()
        self.fmt_combo.addItem("AVC/H.264 (Recommended)", "H264")
        self.fmt_combo.addItem("MJPEG (Universal Fallback)", "MJPEG")
        fi = self.fmt_combo.findData(str(self._source.get("video_format", "H264")).upper())
        self.fmt_combo.setCurrentIndex(fi if fi >= 0 else 0)
        form.addRow("Video Format", self.fmt_combo)

        dev_row = QHBoxLayout()
        self.device_combo = QComboBox()
        self.device_combo.setEditable(True)
        self.refresh_dev_btn = QPushButton(" Refresh Device List")
        self.refresh_dev_btn.setIcon(load_svg_icon("refresh", icon_color, 16))
        self.refresh_dev_btn.setObjectName("SecondaryButton")
        self.refresh_dev_btn.clicked.connect(self._refresh_devices)
        dev_row.addWidget(self.device_combo, 1)
        dev_row.addWidget(self.refresh_dev_btn)
        form.addRow("Device", dev_row)

        self.usb_auto_cb = QCheckBox("USB Plug-and-Play Auto-Connect")
        self.usb_auto_cb.setChecked(bool(self._source.get("usb_auto_connect", True)))
        form.addRow("", self.usb_auto_cb)
        root.addLayout(form)

        # Properly spaced Defaults / OK / Cancel buttons
        btns = QHBoxLayout()
        btns.setSpacing(10)
        defaults_btn = QPushButton("Defaults")
        defaults_btn.setObjectName("SecondaryButton")
        defaults_btn.clicked.connect(self._restore_defaults)
        ok_btn = QPushButton("OK")
        ok_btn.setObjectName("PrimaryDialogButton")
        ok_btn.clicked.connect(self.accept)
        cancel_btn = QPushButton("Cancel")
        cancel_btn.setObjectName("SecondaryButton")
        cancel_btn.clicked.connect(self.reject)
        btns.addWidget(defaults_btn)
        btns.addStretch()
        btns.addWidget(ok_btn)
        btns.addWidget(cancel_btn)
        root.addLayout(btns)

        self._on_mode_changed()
        self._refresh_devices()

    def push_frame(self, frame_bgra: Optional[np.ndarray]) -> None:
        self.mini_preview.set_frame_bgra(frame_bgra)

    def _toggle_activate(self) -> None:
        self._is_active = not self._is_active
        self.activate_btn.setText("Deactivate" if self._is_active else "Activate")
        self.activate_btn.setObjectName("SecondaryButton" if self._is_active else "PrimaryDialogButton")
        self.activate_btn.style().unpolish(self.activate_btn)
        self.activate_btn.style().polish(self.activate_btn)
        self.activate_toggled.emit(self._source["id"], self._is_active)

    def _on_mode_changed(self) -> None:
        is_usb = self.mode_combo.currentData() == "usb"
        self.ip_edit.setEnabled(not is_usb)
        self.usb_auto_cb.setEnabled(is_usb)
        if is_usb:
            self.ip_edit.setText("127.0.0.1")
        else:
            cur_res = str(self.res_combo.currentData())
            if cur_res in ("2560x1440", "3840x2160"):
                self.res_combo.setCurrentIndex(2)
        # Strictly lock/disable 2K & 4K visually when on Wi-Fi
        model = self.res_combo.model()
        if hasattr(model, "item"):
            for idx in range(self.res_combo.count()):
                data = str(self.res_combo.itemData(idx))
                item = model.item(idx)
                if item is not None and data in ("2560x1440", "3840x2160"):
                    item.setEnabled(is_usb)

    def _refresh_devices(self) -> None:
        cur_ip = self.ip_edit.text().strip()
        self.device_combo.clear()
        adb_path = resolve_adb_path()
        if adb_path:
            rc, out, _ = run_adb_command(adb_path, ["devices", "-l"], timeout=3.0)
            if rc == 0:
                for line in out.splitlines()[1:]:
                    line = line.strip()
                    if "device" in line and "unauthorized" not in line and "offline" not in line:
                        parts = line.split()
                        serial = parts[0]
                        model = next((p.split("=", 1)[1] for p in parts if p.startswith("model=")), serial)
                        self.device_combo.addItem(f"USB: {model} ({serial})", f"usb:{serial}")
        if cur_ip and cur_ip != "127.0.0.1":
            self.device_combo.addItem(f"Wi-Fi: {cur_ip}:{self.port_spin.value()}", f"wifi:{cur_ip}")
        if self.device_combo.count() == 0:
            self.device_combo.addItem("No USB devices detected (enter Wi-Fi IP)", "")

    def _restore_defaults(self) -> None:
        self.port_spin.setValue(4747)
        self.enable_audio_cb.setChecked(False)
        self.hw_accel_cb.setChecked(True)
        self.res_combo.setCurrentIndex(2)
        self.fmt_combo.setCurrentIndex(0)

    def get_updated_source(self) -> dict[str, Any]:
        mode = str(self.mode_combo.currentData())
        res = str(self.res_combo.currentData())
        if mode == "wifi" and res in ("2560x1440", "3840x2160"):
            res = "1920x1080"
        self._source.update(
            {
                "name": self.name_edit.text().strip() or "Phone Camera",
                "mode": mode,
                "ip": "127.0.0.1" if mode == "usb" else (self.ip_edit.text().strip() or "192.168.1.10"),
                "port": int(self.port_spin.value()),
                "enable_audio": self.enable_audio_cb.isChecked(),
                "audio_muted": not self.enable_audio_cb.isChecked(),
                "hw_accel": self.hw_accel_cb.isChecked(),
                "resolution": res,
                "video_format": str(self.fmt_combo.currentData()),
                "device_label": self.device_combo.currentText(),
                "usb_auto_connect": self.usb_auto_cb.isChecked(),
            }
        )
        return self._source


class DiagnosticsDialog(QDialog):
    def __init__(
        self,
        stats_provider: Callable[[], dict[str, Any]],
        on_toggle_test_pattern: Callable[[bool], None],
        initial_test_pattern: bool,
        logs: list[str],
        icon: Optional[QIcon] = None,
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle("Driver Status & Diagnostics")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(650, 500)
        self._stats_provider = stats_provider
        self._on_toggle_test_pattern = on_toggle_test_pattern

        root = QVBoxLayout(self)
        root.setSpacing(10)

        grp = QGroupBox("Live Pipeline Counters (Shared Memory v2 — BGRA32)")
        form = QFormLayout(grp)
        form.setSpacing(6)
        self.lbl_decoded = QLabel("0")
        self.lbl_written = QLabel("0")
        self.lbl_reader = QLabel("NO")
        self.lbl_arch = QLabel("Checking...")
        self.lbl_detail = QLabel("")
        self.lbl_detail.setWordWrap(True)
        form.addRow("Phone Frames Decoded:", self.lbl_decoded)
        form.addRow("Shared Memory Frames Written:", self.lbl_written)
        form.addRow("OBS / App Driver Reader Active:", self.lbl_reader)
        form.addRow("Driver DLL Registered (x64 / x86):", self.lbl_arch)
        form.addRow("Registry Detail:", self.lbl_detail)
        root.addWidget(grp)

        ctrl_row = QHBoxLayout()
        ctrl_row.setSpacing(10)
        self.test_btn = QPushButton("Send Test Pattern to Virtual Cam")
        self.test_btn.setCheckable(True)
        self.test_btn.setChecked(initial_test_pattern)
        self.test_btn.setObjectName("PrimaryDialogButton" if initial_test_pattern else "SecondaryButton")
        self.test_btn.toggled.connect(self._toggle_pattern)
        inst_btn = QPushButton("Run Install_Driver.bat")
        inst_btn.setObjectName("SecondaryButton")
        inst_btn.clicked.connect(self._run_installer)
        ctrl_row.addWidget(self.test_btn)
        ctrl_row.addWidget(inst_btn)
        ctrl_row.addStretch()
        root.addLayout(ctrl_row)

        root.addWidget(QLabel("Stream & Connection Logs:"))
        self.log_box = QPlainTextEdit()
        self.log_box.setReadOnly(True)
        self.log_box.setPlainText("\n".join(logs[-250:]))
        root.addWidget(self.log_box, 1)

        close_row = QHBoxLayout()
        close_row.addStretch()
        close_btn = QPushButton("Close")
        close_btn.setObjectName("PrimaryDialogButton")
        close_btn.clicked.connect(self.accept)
        close_row.addWidget(close_btn)
        root.addLayout(close_row)

        self._refresh_timer = QTimer(self)
        self._refresh_timer.timeout.connect(self._refresh)
        self._refresh_timer.start(350)
        self._refresh()

    def _toggle_pattern(self, checked: bool) -> None:
        self._on_toggle_test_pattern(checked)
        self.test_btn.setText("Stop Test Pattern" if checked else "Send Test Pattern to Virtual Cam")
        self.test_btn.setObjectName("PrimaryDialogButton" if checked else "SecondaryButton")
        self.test_btn.style().unpolish(self.test_btn)
        self.test_btn.style().polish(self.test_btn)

    def _run_installer(self) -> None:
        ok, msg = launch_driver_installer("Install_Driver.bat")
        QMessageBox.information(self, "Driver Installer", msg if ok else f"Could not launch:\n{msg}")

    def _refresh(self) -> None:
        s = self._stats_provider()
        self.lbl_decoded.setText(str(s.get("decoded", 0)))
        self.lbl_written.setText(str(s.get("written", 0)))
        reader_on = bool(s.get("reader_active", False))
        hb = s.get("reader_heartbeat", 0)
        self.lbl_reader.setText(f"{'YES' if reader_on else 'NO'} (heartbeat #{hb})")
        self.lbl_reader.setStyleSheet("color: #22C55E; font-weight: 700;" if reader_on else "color: #EF4444; font-weight: 700;")
        arch = get_driver_arch_status()
        self.lbl_arch.setText(f"x64: {'YES' if arch['x64'] else 'NO'}   |   x86: {'YES' if arch['x86'] else 'NO'}")
        _, detail = get_driver_status()
        self.lbl_detail.setText(detail)


class SettingsDialog(QDialog):
    settings_applied = Signal(dict)

    def __init__(
        self,
        config: dict[str, Any],
        icon: Optional[QIcon] = None,
        icon_color: str = "#CBD5E1",
        initial_tab: int = 0,
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle("Settings")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(840, 560)
        self._cfg = copy.deepcopy(config)
        self._icon_color = icon_color
        self._hotkey_rows: list[tuple[str, QKeySequenceEdit, QLabel, QWidget]] = []

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        body = QHBoxLayout()
        body.setContentsMargins(0, 0, 0, 0)
        body.setSpacing(0)

        sidebar = QWidget()
        sidebar.setObjectName("SidebarFrame")
        sidebar.setFixedWidth(160)
        sb_layout = QVBoxLayout(sidebar)
        sb_layout.setContentsMargins(0, 8, 0, 8)
        sb_layout.setSpacing(0)

        self.nav_list = QListWidget()
        self.nav_list.setObjectName("SettingsNav")
        self.nav_list.setIconSize(QSize(18, 18))
        for icon_name, label in [
            ("settings", "General"),
            ("volume_up", "Audio"),
            ("tv", "Video"),
            ("keyboard", "Hotkeys"),
            ("build", "Advanced"),
        ]:
            item = QListWidgetItem(load_svg_icon(icon_name, icon_color, 18), label)
            item.setSizeHint(QSize(0, 42))
            self.nav_list.addItem(item)
        sb_layout.addWidget(self.nav_list)
        body.addWidget(sidebar)

        right_wrap = QWidget()
        right_layout = QVBoxLayout(right_wrap)
        right_layout.setContentsMargins(16, 12, 16, 8)
        self.pages = QStackedWidget()
        self.pages.addWidget(self._build_general_page())
        self.pages.addWidget(self._build_audio_page())
        self.pages.addWidget(self._build_video_page())
        self.pages.addWidget(self._build_hotkeys_page())
        self.pages.addWidget(self._build_advanced_page())
        right_layout.addWidget(self.pages, 1)
        body.addWidget(right_wrap, 1)
        root.addLayout(body, 1)

        footer = QHBoxLayout()
        footer.setContentsMargins(16, 10, 18, 14)
        footer.setSpacing(10)
        footer.addStretch()
        self.ok_btn = QPushButton("OK")
        self.ok_btn.setObjectName("PrimaryDialogButton")
        self.cancel_btn = QPushButton("Cancel")
        self.cancel_btn.setObjectName("SecondaryButton")
        self.apply_btn = QPushButton("Apply")
        self.apply_btn.setObjectName("SecondaryButton")

        self.ok_btn.clicked.connect(self._on_ok)
        self.cancel_btn.clicked.connect(self.reject)
        self.apply_btn.clicked.connect(self._apply)
        footer.addWidget(self.ok_btn)
        footer.addWidget(self.cancel_btn)
        footer.addWidget(self.apply_btn)
        root.addLayout(footer)

        self.nav_list.currentRowChanged.connect(self.pages.setCurrentIndex)
        self.nav_list.setCurrentRow(max(0, min(initial_tab, 4)))

    def _build_general_page(self) -> QWidget:
        g = self._cfg["general"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(14)

        grp = QGroupBox("General")
        form = QFormLayout(grp)
        form.setLabelAlignment(Qt.AlignRight)
        form.setSpacing(12)

        self.lang_combo = QComboBox()
        self.lang_combo.addItems(["English"])
        self.lang_combo.setCurrentText(g.get("language", "English"))

        self.theme_combo = QComboBox()
        self.theme_combo.addItems(THEME_NAMES)
        cur_theme = g.get("theme", "Prism Lime")
        self.theme_combo.setCurrentText(cur_theme if cur_theme in THEME_NAMES else "Prism Lime")

        ss_row = QHBoxLayout()
        self.ss_edit = QLineEdit(g.get("screenshots_dir", ""))
        browse_btn = QPushButton("Browse")
        browse_btn.setObjectName("AccentButton")
        browse_btn.clicked.connect(self._browse_screenshots)
        ss_row.addWidget(self.ss_edit, 1)
        ss_row.addWidget(browse_btn)

        self.hide_capture_cb = QCheckBox("Hide PrismCam Client from screen capture")
        self.hide_capture_cb.setChecked(bool(g.get("hide_from_capture", False)))

        form.addRow("Language", self.lang_combo)
        form.addRow("Theme", self.theme_combo)
        form.addRow("Folder for Screenshots", ss_row)
        form.addRow("", self.hide_capture_cb)
        layout.addWidget(grp)

        tray_grp = QGroupBox("System Tray")
        tray_form = QFormLayout(tray_grp)
        tray_form.setSpacing(8)
        self.tray_start_cb = QCheckBox("Minimize to system tray when started")
        self.tray_start_cb.setChecked(bool(g.get("minimize_to_tray_on_start", False)))
        self.tray_always_cb = QCheckBox("Always minimize to system tray instead of task bar")
        self.tray_always_cb.setChecked(bool(g.get("minimize_to_tray_always", False)))
        tray_form.addRow("", self.tray_start_cb)
        tray_form.addRow("", self.tray_always_cb)
        layout.addWidget(tray_grp)
        layout.addStretch()
        return page

    def _build_audio_page(self) -> QWidget:
        a = self._cfg["audio"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(14)

        gen_grp = QGroupBox("General")
        gen_form = QFormLayout(gen_grp)
        gen_form.setLabelAlignment(Qt.AlignRight)
        self.sample_rate_combo = QComboBox()
        self.sample_rate_combo.addItem("48 kHz", 48000)
        self.sample_rate_combo.addItem("44.1 kHz", 44100)
        self.sample_rate_combo.setCurrentIndex(1 if int(a.get("sample_rate", 48000)) == 44100 else 0)
        gen_form.addRow("Sample Rate", self.sample_rate_combo)
        layout.addWidget(gen_grp)

        meters_grp = QGroupBox("Meters")
        meters_form = QFormLayout(meters_grp)
        meters_form.setLabelAlignment(Qt.AlignRight)
        self.decay_combo = QComboBox()
        self.decay_combo.addItems(["Fast", "Medium", "Slow"])
        self.decay_combo.setCurrentText(a.get("decay_rate", "Medium"))
        self.peak_combo = QComboBox()
        self.peak_combo.addItems(["Sample Peak", "True Peak"])
        self.peak_combo.setCurrentText(a.get("peak_meter_type", "Sample Peak"))
        meters_form.addRow("Decay Rate", self.decay_combo)
        meters_form.addRow("Peak Meter Type", self.peak_combo)
        layout.addWidget(meters_grp)

        adv_grp = QGroupBox("Advanced")
        adv_form = QFormLayout(adv_grp)
        adv_form.setLabelAlignment(Qt.AlignRight)
        self.mon_device_combo = QComboBox()
        self.mon_device_combo.addItems(["Default", "Speakers", "Headphones"])
        self.mon_device_combo.setCurrentText(a.get("monitoring_device", "Default"))
        self.disable_ducking_cb = QCheckBox("Disable Windows audio ducking")
        self.disable_ducking_cb.setChecked(bool(a.get("disable_ducking", True)))
        adv_form.addRow("Monitoring Device", self.mon_device_combo)
        adv_form.addRow("", self.disable_ducking_cb)
        layout.addWidget(adv_grp)
        layout.addStretch()
        return page

    def _build_video_page(self) -> QWidget:
        v = self._cfg["video"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(14)

        grp = QGroupBox("Video & Stream Output")
        form = QFormLayout(grp)
        form.setLabelAlignment(Qt.AlignRight)
        form.setSpacing(12)

        self.res_combo = QComboBox()
        self.res_combo.addItem("720p (1280x720)", "1280x720")
        self.res_combo.addItem("1080p (1920x1080)", "1920x1080")
        self.res_combo.addItem("2K / 1440p (2560x1440) — USB Only", "2560x1440")
        self.res_combo.addItem("4K / 2160p (3840x2160) — USB Only", "3840x2160")
        sel_id = self._cfg.get("selected_source_id", "")
        sel_mode = "wifi"
        for s in self._cfg.get("sources", []):
            if s.get("id") == sel_id:
                sel_mode = str(s.get("mode", "wifi"))
                break
        is_usb = sel_mode == "usb"
        cur_res = v.get("base_resolution", "1920x1080")
        if not is_usb and cur_res in ("2560x1440", "3840x2160"):
            cur_res = "1920x1080"
        res_idx = self.res_combo.findData(cur_res)
        self.res_combo.setCurrentIndex(res_idx if res_idx >= 0 else 1)
        rmodel = self.res_combo.model()
        if hasattr(rmodel, "item"):
            for idx in range(self.res_combo.count()):
                data = str(self.res_combo.itemData(idx))
                it = rmodel.item(idx)
                if it is not None and data in ("2560x1440", "3840x2160"):
                    it.setEnabled(is_usb)

        self.fps_combo = QComboBox()
        self.fps_combo.addItem("60 FPS", 60)
        self.fps_combo.addItem("30 FPS", 30)
        self.fps_combo.addItem("24 FPS", 24)
        fps_idx = self.fps_combo.findData(int(v.get("target_fps", 60)))
        self.fps_combo.setCurrentIndex(fps_idx if fps_idx >= 0 else 0)

        self.codec_combo = QComboBox()
        self.codec_combo.addItem("H.264 (Hardware Low-CPU)", "H264")
        self.codec_combo.addItem("MJPEG (Universal Fallback)", "MJPEG")
        self.codec_combo.addItem("Auto (Match Phone)", "Auto")
        codec_idx = self.codec_combo.findData(str(v.get("codec", "H264")))
        self.codec_combo.setCurrentIndex(codec_idx if codec_idx >= 0 else 0)

        self.quality_preset_combo = QComboBox()
        self.quality_preset_combo.addItems(["Standard", "High", "Ultra"])
        self.quality_preset_combo.setCurrentText(v.get("quality_preset", "High"))

        self.headless_cb = QCheckBox("Low-CPU Headless Mode (skip GPU preview while streaming)")
        self.headless_cb.setChecked(bool(v.get("low_cpu_headless", False)))

        wifi_note = QLabel("Note: Wi-Fi (LAN) sources cap at 1080p @ 60 FPS; USB unlocks 1440p / 4K60.")
        wifi_note.setStyleSheet("color: #94A3B8; font-size: 11px;")

        form.addRow("Base Resolution", self.res_combo)
        form.addRow("Target FPS", self.fps_combo)
        form.addRow("Video Format", self.codec_combo)
        form.addRow("Static Quality Profile", self.quality_preset_combo)
        form.addRow("", self.headless_cb)
        form.addRow("", wifi_note)
        layout.addWidget(grp)
        layout.addStretch()
        return page

    def _build_hotkeys_page(self) -> QWidget:
        hk = self._cfg["hotkeys"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(10)

        top_bar = QHBoxLayout()
        top_bar.addWidget(QLabel("Filter"))
        self.hk_filter = QLineEdit()
        top_bar.addWidget(self.hk_filter, 1)
        top_bar.addWidget(QLabel("Filter by Hotkey"))
        self.hk_key_filter = QKeySequenceEdit()
        top_bar.addWidget(self.hk_key_filter, 1)
        clear_btn = QToolButton()
        clear_btn.setIcon(load_svg_icon("delete", self._icon_color, 16))
        clear_btn.setToolTip("Clear filters")
        clear_btn.clicked.connect(self._clear_hotkey_filters)
        top_bar.addWidget(clear_btn)
        layout.addLayout(top_bar)

        self.hk_filter.textChanged.connect(self._filter_hotkeys)
        self.hk_key_filter.keySequenceChanged.connect(self._filter_hotkeys)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        container = QWidget()
        vbox = QVBoxLayout(container)
        vbox.setContentsMargins(10, 10, 10, 10)
        vbox.setSpacing(6)

        def add_hotkey_row(key: str, label_text: str, value: str) -> None:
            row_widget = QWidget()
            hl = QHBoxLayout(row_widget)
            hl.setContentsMargins(0, 1, 0, 1)
            hl.setSpacing(6)
            lbl = QLabel(label_text)
            lbl.setFixedWidth(185)
            lbl.setAlignment(Qt.AlignRight | Qt.AlignVCenter)
            edit = QKeySequenceEdit(QKeySequence(value))
            btn_reset = QToolButton()
            btn_reset.setIcon(load_svg_icon("restart_alt", self._icon_color, 15))
            btn_reset.setToolTip("Reset")
            btn_reset.clicked.connect(lambda _=False, e=edit: e.clear())
            btn_del = QToolButton()
            btn_del.setIcon(load_svg_icon("delete", self._icon_color, 15))
            btn_del.setToolTip("Clear binding")
            btn_del.clicked.connect(lambda _=False, e=edit: e.clear())

            hl.addWidget(lbl)
            hl.addWidget(edit, 1)
            hl.addWidget(btn_reset)
            hl.addWidget(btn_del)
            vbox.addWidget(row_widget)
            self._hotkey_rows.append((key, edit, lbl, row_widget))

        for key, label in [
            ("show_window", "Show"),
            ("hide_window", "Hide"),
            ("start_virtual_cam", "Start Virtual Camera"),
            ("stop_virtual_cam", "Stop Virtual Camera"),
            ("enable_preview", "Enable Preview"),
            ("disable_preview", "Disable Preview"),
            ("screenshot_output", "Screenshot Output"),
            ("screenshot_source", "Screenshot Selected Source"),
        ]:
            add_hotkey_row(key, label, hk.get(key, ""))

        scene_hdr = QLabel("Sources")
        scene_hdr.setStyleSheet("font-weight: 700; padding-top: 10px;")
        vbox.addWidget(scene_hdr)

        src_hks = hk.get("sources", {})
        for src in self._cfg.get("sources", []):
            sid = src["id"]
            sname = src["name"]
            add_hotkey_row(f"src:{sid}:show", f"Show '{sname}'", src_hks.get(f"src:{sid}:show", ""))
            add_hotkey_row(f"src:{sid}:hide", f"Hide '{sname}'", src_hks.get(f"src:{sid}:hide", ""))

        vbox.addStretch()
        scroll.setWidget(container)
        layout.addWidget(scroll, 1)
        return page

    def _build_advanced_page(self) -> QWidget:
        adv = self._cfg["advanced"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(14)

        gen_grp = QGroupBox("General")
        gen_form = QFormLayout(gen_grp)
        gen_form.setLabelAlignment(Qt.AlignRight)
        self.priority_combo = QComboBox()
        self.priority_combo.addItems(["Normal", "Above Normal", "High"])
        self.priority_combo.setCurrentText(adv.get("process_priority", "Normal"))
        gen_form.addRow("Process Priority", self.priority_combo)
        layout.addWidget(gen_grp)

        vid_grp = QGroupBox("Video")
        vid_form = QFormLayout(vid_grp)
        vid_form.setLabelAlignment(Qt.AlignRight)
        self.renderer_combo = QComboBox()
        self.renderer_combo.addItems(["OpenGL (GPU Shader)", "Direct3D 11"])
        self.renderer_combo.setCurrentText(adv.get("renderer", "OpenGL (GPU Shader)"))
        vid_form.addRow("Renderer", self.renderer_combo)
        layout.addWidget(vid_grp)

        net_grp = QGroupBox("Network")
        net_form = QFormLayout(net_grp)
        net_form.setLabelAlignment(Qt.AlignRight)
        self.bind_ip_combo = QComboBox()
        interfaces = list_local_ipv4_interfaces()
        self.bind_ip_combo.addItems(interfaces)
        cur_bind = adv.get("bind_ip", "Default")
        if cur_bind not in interfaces:
            self.bind_ip_combo.addItem(cur_bind)
        self.bind_ip_combo.setCurrentText(cur_bind)
        net_form.addRow("Bind to IP", self.bind_ip_combo)
        layout.addWidget(net_grp)
        layout.addStretch()
        return page

    def _clear_hotkey_filters(self) -> None:
        self.hk_filter.clear()
        self.hk_key_filter.clear()

    def _filter_hotkeys(self) -> None:
        txt = self.hk_filter.text().strip().lower()
        key_txt = self.hk_key_filter.keySequence().toString(QKeySequence.PortableText).lower()
        for _key, edit, lbl, row_widget in self._hotkey_rows:
            match_name = not txt or txt in lbl.text().lower()
            cur_seq = edit.keySequence().toString(QKeySequence.PortableText).lower()
            match_key = not key_txt or key_txt in cur_seq
            row_widget.setVisible(match_name and match_key)

    def _browse_screenshots(self) -> None:
        folder = QFileDialog.getExistingDirectory(self, "Select Screenshots Folder", self.ss_edit.text().strip() or ".")
        if folder:
            self.ss_edit.setText(folder)

    def _collect_config(self) -> dict[str, Any]:
        self._cfg["general"].update(
            {
                "language": self.lang_combo.currentText(),
                "theme": self.theme_combo.currentText(),
                "screenshots_dir": self.ss_edit.text().strip(),
                "hide_from_capture": self.hide_capture_cb.isChecked(),
                "minimize_to_tray_on_start": self.tray_start_cb.isChecked(),
                "minimize_to_tray_always": self.tray_always_cb.isChecked(),
            }
        )
        self._cfg["audio"].update(
            {
                "sample_rate": int(self.sample_rate_combo.currentData()),
                "decay_rate": self.decay_combo.currentText(),
                "peak_meter_type": self.peak_combo.currentText(),
                "monitoring_device": self.mon_device_combo.currentText(),
                "disable_ducking": self.disable_ducking_cb.isChecked(),
            }
        )
        self._cfg["video"].update(
            {
                "base_resolution": str(self.res_combo.currentData()),
                "target_fps": int(self.fps_combo.currentData()),
                "codec": str(self.codec_combo.currentData()),
                "quality_preset": self.quality_preset_combo.currentText(),
                "low_cpu_headless": self.headless_cb.isChecked(),
            }
        )
        self._cfg["advanced"].update(
            {
                "process_priority": self.priority_combo.currentText(),
                "renderer": self.renderer_combo.currentText(),
                "bind_ip": self.bind_ip_combo.currentText(),
            }
        )
        src_hks: dict[str, str] = {}
        for key, edit, _lbl, _row in self._hotkey_rows:
            seq = edit.keySequence().toString(QKeySequence.PortableText)
            if key.startswith("src:"):
                src_hks[key] = seq
            else:
                self._cfg["hotkeys"][key] = seq
        self._cfg["hotkeys"]["sources"] = src_hks
        return copy.deepcopy(self._cfg)

    def _apply(self) -> None:
        self.settings_applied.emit(self._collect_config())

    def _on_ok(self) -> None:
        self._apply()
        self.accept()
