"""
Studio dialogs matching the exact DroidCam / OBS "Rachni" layout:
  - SourcePropertiesDialog (Wi-Fi / USB ADB, Flip H/V, Rotate 90°)
  - FiltersDialog (Brightness, Contrast, Saturation, Zoom)
  - DiagnosticsDialog (Live decoded/written/heartbeat/x64/x86 counters + 1-click Test Pattern!)
  - SettingsDialog (Exact 5-tab Rachni layout: General, Audio, Video, Hotkeys, Advanced)
"""

from __future__ import annotations

import copy
from typing import Any, Callable, Optional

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
    QSlider,
    QSpinBox,
    QStackedWidget,
    QToolButton,
    QVBoxLayout,
    QWidget,
)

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
    def __init__(
        self,
        source: dict[str, Any],
        title: str = "Source Properties",
        icon: Optional[QIcon] = None,
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle(title)
        if icon is not None:
            self.setWindowIcon(icon)
        self.setMinimumWidth(430)
        self._source = copy.deepcopy(source)

        root = QVBoxLayout(self)
        form = QFormLayout()
        form.setSpacing(10)

        self.name_edit = QLineEdit(str(self._source.get("name", "Phone Camera")))
        self.mode_combo = QComboBox()
        self.mode_combo.addItem("Wi-Fi (LAN)", "wifi")
        self.mode_combo.addItem("USB (Wired ADB)", "usb")
        self.mode_combo.setCurrentIndex(1 if self._source.get("mode") == "usb" else 0)
        self.mode_combo.currentIndexChanged.connect(self._on_mode_changed)

        self.ip_edit = QLineEdit(str(self._source.get("ip", "192.168.1.10")))
        self.ip_edit.setPlaceholderText("e.g. 192.168.1.42")
        self.port_spin = QSpinBox()
        self.port_spin.setRange(1, 65535)
        self.port_spin.setValue(int(self._source.get("port", 4747)))

        form.addRow("Source Name:", self.name_edit)
        form.addRow("Connection Mode:", self.mode_combo)
        form.addRow("Phone IP Address:", self.ip_edit)
        form.addRow("Port:", self.port_spin)

        self.usb_hint = QLabel("Uses bundled adb.exe beside PrismCam-Client.exe and forwards tcp:4747 → 127.0.0.1.")
        self.usb_hint.setWordWrap(True)
        self.usb_hint.setStyleSheet("color: #94A3B8; font-size: 11px;")
        self.usb_auto_cb = QCheckBox("USB Plug-and-Play Auto-Connect (auto-detect adb devices)")
        self.usb_auto_cb.setChecked(bool(self._source.get("usb_auto_connect", True)))
        form.addRow("", self.usb_hint)
        form.addRow("", self.usb_auto_cb)
        root.addLayout(form)

        t_group = QGroupBox("Orientation & Flip")
        t_layout = QHBoxLayout(t_group)
        self.flip_h_cb = QCheckBox("Flip Horizontal")
        self.flip_h_cb.setChecked(bool(self._source.get("flip_h", False)))
        self.flip_v_cb = QCheckBox("Flip Vertical")
        self.flip_v_cb.setChecked(bool(self._source.get("flip_v", False)))
        self.rot_combo = QComboBox()
        for deg in (0, 90, 180, 270):
            self.rot_combo.addItem(f"Rotate {deg}°", deg // 90)
        self.rot_combo.setCurrentIndex(int(self._source.get("rotation_steps", 0)) % 4)
        t_layout.addWidget(self.flip_h_cb)
        t_layout.addWidget(self.flip_v_cb)
        t_layout.addWidget(self.rot_combo)
        root.addWidget(t_group)

        btns = QHBoxLayout()
        btns.setSpacing(10)
        btns.addStretch()
        cancel_btn = QPushButton("Cancel")
        cancel_btn.setObjectName("SecondaryButton")
        cancel_btn.clicked.connect(self.reject)
        ok_btn = QPushButton("OK")
        ok_btn.setObjectName("PrimaryDialogButton")
        ok_btn.clicked.connect(self.accept)
        btns.addWidget(ok_btn)
        btns.addWidget(cancel_btn)
        root.addLayout(btns)
        self._on_mode_changed()

    def _on_mode_changed(self) -> None:
        is_usb = self.mode_combo.currentData() == "usb"
        self.ip_edit.setEnabled(not is_usb)
        self.usb_hint.setVisible(is_usb)
        self.usb_auto_cb.setVisible(is_usb)

    def get_updated_source(self) -> dict[str, Any]:
        mode = str(self.mode_combo.currentData())
        self._source["name"] = self.name_edit.text().strip() or "Phone Camera"
        self._source["mode"] = mode
        self._source["ip"] = "127.0.0.1" if mode == "usb" else self.ip_edit.text().strip()
        self._source["port"] = int(self.port_spin.value())
        self._source["usb_auto_connect"] = self.usb_auto_cb.isChecked()
        self._source["flip_h"] = self.flip_h_cb.isChecked()
        self._source["flip_v"] = self.flip_v_cb.isChecked()
        self._source["rotation_steps"] = int(self.rot_combo.currentData())
        return self._source


class FiltersDialog(QDialog):
    filters_changed = Signal(dict)

    def __init__(
        self,
        source: dict[str, Any],
        icon: Optional[QIcon] = None,
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle(f"Filters — {source.get('name', 'Source')}")
        if icon is not None:
            self.setWindowIcon(icon)
        self.setMinimumWidth(400)
        self._values = {
            "brightness": int(source.get("brightness", 0)),
            "contrast": int(source.get("contrast", 0)),
            "saturation": int(source.get("saturation", 0)),
            "zoom": int(source.get("zoom", 100)),
        }
        self._sliders: dict[str, QSlider] = {}

        root = QVBoxLayout(self)
        form = QFormLayout()
        form.setSpacing(12)
        for key, label, mn, mx, suffix in [
            ("brightness", "Brightness", -100, 100, ""),
            ("contrast", "Contrast", -100, 100, ""),
            ("saturation", "Saturation", -100, 100, ""),
            ("zoom", "Digital Zoom", 100, 300, "%"),
        ]:
            row = QHBoxLayout()
            slider = QSlider(Qt.Horizontal)
            slider.setRange(mn, mx)
            slider.setValue(self._values[key])
            val_lbl = QLabel(f"{self._values[key]}{suffix}")
            val_lbl.setFixedWidth(44)
            val_lbl.setAlignment(Qt.AlignRight | Qt.AlignVCenter)
            slider.valueChanged.connect(lambda v, k=key, lbl=val_lbl, sfx=suffix: self._on_change(k, v, lbl, sfx))
            row.addWidget(slider, 1)
            row.addWidget(val_lbl)
            form.addRow(f"{label}:", row)
            self._sliders[key] = slider

        root.addLayout(form)
        bottom = QHBoxLayout()
        reset_btn = QPushButton("Reset Defaults")
        reset_btn.clicked.connect(self._reset)
        close_btn = QPushButton("Close")
        close_btn.setObjectName("AccentButton")
        close_btn.clicked.connect(self.accept)
        bottom.addWidget(reset_btn)
        bottom.addStretch()
        bottom.addWidget(close_btn)
        root.addLayout(bottom)

    def _on_change(self, key: str, value: int, label: QLabel, suffix: str) -> None:
        self._values[key] = value
        label.setText(f"{value}{suffix}")
        self.filters_changed.emit(dict(self._values))

    def _reset(self) -> None:
        for key, val in {"brightness": 0, "contrast": 0, "saturation": 0, "zoom": 100}.items():
            self._sliders[key].setValue(val)


class DiagnosticsDialog(QDialog):
    def __init__(
        self,
        stats_provider: Callable[[], dict[str, Any]],
        logs_provider: Callable[[], list[str]],
        is_test_pattern_active: Callable[[], bool],
        on_toggle_test_pattern: Callable[[bool], None],
        icon: Optional[QIcon] = None,
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle("Driver Status & Diagnostics")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(700, 540)
        self._stats_provider = stats_provider
        self._logs_provider = logs_provider
        self._is_test_pattern_active = is_test_pattern_active
        self._on_toggle_test_pattern = on_toggle_test_pattern

        root = QVBoxLayout(self)

        # Live Pipeline Counters Group
        pipe_grp = QGroupBox("Live Virtual Camera Pipeline (Shared Memory v2)")
        pipe_form = QFormLayout(pipe_grp)
        self.lbl_decoded = QLabel("0")
        self.lbl_written = QLabel("0")
        self.lbl_reader = QLabel("NO")
        self.lbl_arch = QLabel("x64: -- | x86: --")
        pipe_form.addRow("Phone Frames Decoded:", self.lbl_decoded)
        pipe_form.addRow("Shared Memory Frames Written:", self.lbl_written)
        pipe_form.addRow("OBS/App Driver Reader Active:", self.lbl_reader)
        pipe_form.addRow("Driver DLL Registered (x64/x86):", self.lbl_arch)

        btn_row = QHBoxLayout()
        self.test_btn = QPushButton()
        self.test_btn.setCheckable(True)
        self.test_btn.setChecked(self._is_test_pattern_active())
        self.test_btn.clicked.connect(self._toggle_test)
        install_btn = QPushButton("Run Install_Driver.bat")
        install_btn.clicked.connect(self._run_installer)
        btn_row.addWidget(self.test_btn)
        btn_row.addWidget(install_btn)
        btn_row.addStretch()
        pipe_form.addRow("", btn_row)
        root.addWidget(pipe_grp)

        # ADB Group
        adb_grp = QGroupBox("Bundled ADB (USB Wired Mode)")
        adb_layout = QHBoxLayout(adb_grp)
        self.adb_lbl = QLabel()
        self.adb_lbl.setWordWrap(True)
        adb_btn = QPushButton("Check USB Devices")
        adb_btn.clicked.connect(self._check_adb)
        adb_layout.addWidget(self.adb_lbl, 1)
        adb_layout.addWidget(adb_btn)
        root.addWidget(adb_grp)

        # Logs Group
        log_grp = QGroupBox("Connection & MJPEG Diagnostics Log")
        log_layout = QVBoxLayout(log_grp)
        self.log_view = QPlainTextEdit()
        self.log_view.setReadOnly(True)
        log_layout.addWidget(self.log_view)
        root.addWidget(log_grp, 1)

        close_row = QHBoxLayout()
        close_row.addStretch()
        close_btn = QPushButton("Close")
        close_btn.setObjectName("AccentButton")
        close_btn.clicked.connect(self.accept)
        close_row.addWidget(close_btn)
        root.addLayout(close_row)

        self._update_test_btn()
        self._refresh()
        self._timer = QTimer(self)
        self._timer.timeout.connect(self._refresh)
        self._timer.start(500)

    def _update_test_btn(self) -> None:
        active = self.test_btn.isChecked()
        self.test_btn.setText("Stop Test Pattern" if active else "Send Test Pattern to Virtual Cam")
        self.test_btn.setObjectName("StopButton" if active else "AccentButton")
        self.test_btn.style().unpolish(self.test_btn)
        self.test_btn.style().polish(self.test_btn)

    def _toggle_test(self) -> None:
        self._on_toggle_test_pattern(self.test_btn.isChecked())
        self._update_test_btn()

    def _refresh(self) -> None:
        st = self._stats_provider()
        self.lbl_decoded.setText(str(st.get("decoded", 0)))
        self.lbl_written.setText(str(st.get("written", 0)))
        hb = st.get("heartbeat", 0)
        reader_active = bool(st.get("reader_active", False))
        if reader_active:
            self.lbl_reader.setText(f"<span style='color:#22C55E; font-weight:700;'>YES</span>  (heartbeat #{hb})")
        else:
            self.lbl_reader.setText(f"<span style='color:#EF4444; font-weight:700;'>NO</span>  (heartbeat #{hb})")

        arch = get_driver_arch_status()
        x64_txt = "<span style='color:#22C55E;'>YES</span>" if arch["x64"] else "<span style='color:#EF4444;'>NO</span>"
        x86_txt = "<span style='color:#22C55E;'>YES</span>" if arch["x86"] else "<span style='color:#EF4444;'>NO</span>"
        self.lbl_arch.setText(f"x64: {x64_txt}  |  x86: {x86_txt}")

        adb = resolve_adb_path()
        if not self.adb_lbl.text():
            self.adb_lbl.setText(f"ADB path: {adb}" if adb else "Bundled adb.exe not found.")

        lines = self._logs_provider()
        self.log_view.setPlainText("\n".join(lines[-300:]) if lines else "No connection events yet.")

    def _check_adb(self) -> None:
        adb = resolve_adb_path()
        if not adb:
            self.adb_lbl.setText("Bundled adb.exe not found.")
            return
        rc, out, err = run_adb_command(adb, ["devices"])
        self.adb_lbl.setText(out if rc == 0 else (err or "ADB command failed."))

    def _run_installer(self) -> None:
        ok, msg = launch_driver_installer("Install_Driver.bat")
        if not ok:
            QMessageBox.information(self, "Driver Installer", msg)


# ---------------------------------------------------------------------------
# Exact 5-Tab Rachni Settings Dialog
# ---------------------------------------------------------------------------
class SettingsDialog(QDialog):
    settings_applied = Signal(dict)

    def __init__(
        self,
        config: dict[str, Any],
        icon: Optional[QIcon] = None,
        initial_tab: int = 0,
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle("Settings")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(840, 560)
        self._cfg = copy.deepcopy(config)
        self._hotkey_rows: list[tuple[str, QKeySequenceEdit, QLabel, QWidget]] = []

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        body = QHBoxLayout()
        body.setContentsMargins(0, 0, 0, 0)
        body.setSpacing(0)

        # Left Icon Sidebar (#1C1E20)
        sidebar = QWidget()
        sidebar.setObjectName("SidebarFrame")
        sidebar.setFixedWidth(156)
        sb_layout = QVBoxLayout(sidebar)
        sb_layout.setContentsMargins(0, 8, 0, 8)
        sb_layout.setSpacing(0)

        self.nav_list = QListWidget()
        self.nav_list.setObjectName("SettingsNav")
        for label in [
            "⚙   General",
            "🔊  Audio",
            "🖥   Video",
            "⌨   Hotkeys",
            "🛠   Advanced",
        ]:
            item = QListWidgetItem(label)
            item.setSizeHint(QSize(0, 42))
            self.nav_list.addItem(item)
        sb_layout.addWidget(self.nav_list)
        body.addWidget(sidebar)

        # Right Stacked Panel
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

        # Bottom-right high-contrast OK / Cancel / Apply bar (proper spacing, 88x34, 6px radius)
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
        if cur_theme == "Rachni":
            cur_theme = "Rachni Cyan"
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
        self.decay_combo.setCurrentText(a.get("decay_rate", "Fast"))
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
        self.res_combo.addItem("1440p (2560x1440) — USB Only", "2560x1440")
        self.res_combo.addItem("4K (3840x2160) — USB Only", "3840x2160")
        cur_res = v.get("base_resolution", "1920x1080")
        res_idx = self.res_combo.findData(cur_res)
        self.res_combo.setCurrentIndex(res_idx if res_idx >= 0 else 1)

        self.fps_combo = QComboBox()
        self.fps_combo.addItem("60 FPS", 60)
        self.fps_combo.addItem("30 FPS", 30)
        self.fps_combo.addItem("24 FPS", 24)
        cur_fps = int(v.get("target_fps", 60))
        fps_idx = self.fps_combo.findData(cur_fps)
        self.fps_combo.setCurrentIndex(fps_idx if fps_idx >= 0 else 0)

        self.codec_combo = QComboBox()
        self.codec_combo.addItem("Auto (Recommended)", "Auto")
        self.codec_combo.addItem("H.264 (Hardware Low-CPU)", "H264")
        self.codec_combo.addItem("MJPEG (Universal Fallback)", "MJPEG")
        cur_codec = str(v.get("codec", "Auto"))
        codec_idx = self.codec_combo.findData(cur_codec)
        self.codec_combo.setCurrentIndex(codec_idx if codec_idx >= 0 else 0)

        self.smart_quality_cb = QCheckBox("Smart Quality (auto-adapt bitrate / JPEG quality for zero lag)")
        self.smart_quality_cb.setChecked(bool(v.get("smart_quality", True)))

        self.quality_preset_combo = QComboBox()
        self.quality_preset_combo.addItems(["Low", "Balanced", "Ultra"])
        self.quality_preset_combo.setCurrentText(v.get("quality_preset", "Balanced"))

        self.headless_cb = QCheckBox("Low-CPU Headless Mode (hide preview automatically while streaming)")
        self.headless_cb.setChecked(bool(v.get("low_cpu_headless", False)))

        wifi_note = QLabel("Note: Wi-Fi (LAN) sources automatically cap output at 1080p @ 60 FPS.")
        wifi_note.setStyleSheet("color: #94A3B8; font-size: 11px;")

        form.addRow("Base Resolution", self.res_combo)
        form.addRow("Target FPS", self.fps_combo)
        form.addRow("Video Format", self.codec_combo)
        form.addRow("", self.smart_quality_cb)
        form.addRow("Quality Preset", self.quality_preset_combo)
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

        # Top Filter + Filter by Hotkey + Trash clear button
        top_bar = QHBoxLayout()
        top_bar.addWidget(QLabel("Filter"))
        self.hk_filter = QLineEdit()
        top_bar.addWidget(self.hk_filter, 1)
        top_bar.addWidget(QLabel("Filter by Hotkey"))
        self.hk_key_filter = QKeySequenceEdit()
        top_bar.addWidget(self.hk_key_filter, 1)
        clear_btn = QToolButton()
        clear_btn.setText("🗑")
        clear_btn.setToolTip("Clear filters")
        clear_btn.clicked.connect(self._clear_hotkey_filters)
        top_bar.addWidget(clear_btn)
        layout.addLayout(top_bar)

        self.hk_filter.textChanged.connect(self._filter_hotkeys)
        self.hk_key_filter.keySequenceChanged.connect(self._filter_hotkeys)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        container = QWidget()
        container.setStyleSheet("background-color: #242629;")
        vbox = QVBoxLayout(container)
        vbox.setContentsMargins(10, 10, 10, 10)
        vbox.setSpacing(6)

        def add_hotkey_row(key: str, label_text: str, value: str) -> None:
            row_widget = QWidget()
            hl = QHBoxLayout(row_widget)
            hl.setContentsMargins(0, 1, 0, 1)
            hl.setSpacing(6)
            lbl = QLabel(label_text)
            lbl.setFixedWidth(180)
            lbl.setAlignment(Qt.AlignRight | Qt.AlignVCenter)
            edit = QKeySequenceEdit(QKeySequence(value))
            btn_reset = QToolButton()
            btn_reset.setText("↻")
            btn_reset.setToolTip("Reset")
            btn_reset.clicked.connect(lambda _=False, e=edit: e.clear())
            btn_del = QToolButton()
            btn_del.setText("🗑")
            btn_del.setToolTip("Clear binding")
            btn_del.clicked.connect(lambda _=False, e=edit: e.clear())
            btn_add = QToolButton()
            btn_add.setText("＋")
            btn_sub = QToolButton()
            btn_sub.setText("－")
            btn_sub.clicked.connect(lambda _=False, e=edit: e.clear())

            hl.addWidget(lbl)
            hl.addWidget(edit, 1)
            hl.addWidget(btn_reset)
            hl.addWidget(btn_del)
            hl.addWidget(btn_add)
            hl.addWidget(btn_sub)
            vbox.addWidget(row_widget)
            self._hotkey_rows.append((key, edit, lbl, row_widget))

        for key, label in [
            ("show_window", "Show *"),
            ("hide_window", "Hide *"),
            ("start_virtual_cam", "Start Virtual Camera *"),
            ("stop_virtual_cam", "Stop Virtual Camera *"),
            ("enable_preview", "Enable Preview *"),
            ("disable_preview", "Disable Preview *"),
            ("screenshot_output", "Screenshot Output"),
            ("screenshot_source", "Screenshot Selected Source"),
        ]:
            add_hotkey_row(key, label, hk.get(key, ""))

        scene_hdr = QLabel("Scene")
        scene_hdr.setStyleSheet("font-weight: 700; padding-top: 10px;")
        vbox.addWidget(scene_hdr)

        src_hks = hk.get("sources", {})
        for src in self._cfg.get("sources", []):
            sid = src["id"]
            sname = src["name"]
            add_hotkey_row(f"src:{sid}:show", f"Show '{sname}' *", src_hks.get(f"src:{sid}:show", ""))
            add_hotkey_row(f"src:{sid}:hide", f"Hide '{sname}' *", src_hks.get(f"src:{sid}:hide", ""))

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
        self.renderer_combo.addItems(["Direct3D 11", "OpenGL"])
        self.renderer_combo.setCurrentText(adv.get("renderer", "Direct3D 11"))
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
                "smart_quality": self.smart_quality_cb.isChecked(),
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
