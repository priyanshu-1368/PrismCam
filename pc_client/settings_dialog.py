"""
Studio dialogs for PrismCam PC Client:
  - SourcePropertiesDialog (Add / Edit Wi-Fi or USB Phone, transforms)
  - FiltersDialog (Live Brightness, Contrast, Saturation, Zoom)
  - DiagnosticsDialog (Live connection logs + DirectShow DLL & ADB status)
  - SettingsDialog (5-tab OBS-style settings: General, Audio, Video, Hotkeys, Advanced)
"""

from __future__ import annotations

import copy
from typing import Any, Callable, Optional

from PySide6.QtCore import QSize, Qt, Signal
from PySide6.QtGui import QIcon, QKeySequence
from PySide6.QtWidgets import (
    QCheckBox,
    QComboBox,
    QDialog,
    QDialogButtonBox,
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
    QVBoxLayout,
    QWidget,
)

from system_utils import (
    get_driver_status,
    launch_driver_installer,
    list_local_ipv4_interfaces,
    resolve_adb_path,
    run_adb_command,
)


# ---------------------------------------------------------------------------
# Source Properties Dialog (Add / Edit Phone Source)
# ---------------------------------------------------------------------------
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
        self.setMinimumWidth(420)
        self._source = copy.deepcopy(source)

        root = QVBoxLayout(self)
        form = QFormLayout()
        form.setSpacing(10)

        self.name_edit = QLineEdit(str(self._source.get("name", "Phone Camera")))
        self.mode_combo = QComboBox()
        self.mode_combo.addItem("Wi-Fi (LAN)", "wifi")
        self.mode_combo.addItem("USB (Wired ADB)", "usb")
        cur_mode = self._source.get("mode", "wifi")
        self.mode_combo.setCurrentIndex(1 if cur_mode == "usb" else 0)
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

        self.usb_hint = QLabel("USB mode uses bundled adb.exe and forwards tcp:4747 → 127.0.0.1 automatically.")
        self.usb_hint.setWordWrap(True)
        self.usb_hint.setStyleSheet("color: #94A3B8; font-size: 11px;")
        form.addRow("", self.usb_hint)
        root.addLayout(form)

        # Transforms Group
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

        buttons = QDialogButtonBox(QDialogButtonBox.Ok | QDialogButtonBox.Cancel)
        buttons.accepted.connect(self.accept)
        buttons.rejected.connect(self.reject)
        root.addWidget(buttons)

        self._on_mode_changed()

    def _on_mode_changed(self) -> None:
        is_usb = self.mode_combo.currentData() == "usb"
        self.ip_edit.setEnabled(not is_usb)
        self.usb_hint.setVisible(is_usb)

    def get_updated_source(self) -> dict[str, Any]:
        mode = str(self.mode_combo.currentData())
        self._source["name"] = self.name_edit.text().strip() or "Phone Camera"
        self._source["mode"] = mode
        self._source["ip"] = "127.0.0.1" if mode == "usb" else self.ip_edit.text().strip()
        self._source["port"] = int(self.port_spin.value())
        self._source["flip_h"] = self.flip_h_cb.isChecked()
        self._source["flip_v"] = self.flip_v_cb.isChecked()
        self._source["rotation_steps"] = int(self.rot_combo.currentData())
        return self._source


# ---------------------------------------------------------------------------
# Filters Dialog (Live Brightness, Contrast, Saturation, Zoom)
# ---------------------------------------------------------------------------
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
        self.setMinimumWidth(380)
        self._values = {
            "brightness": int(source.get("brightness", 0)),
            "contrast": int(source.get("contrast", 0)),
            "saturation": int(source.get("saturation", 0)),
            "zoom": int(source.get("zoom", 100)),
        }
        self._sliders: dict[str, QSlider] = {}
        self._labels: dict[str, QLabel] = {}

        root = QVBoxLayout(self)
        form = QFormLayout()
        form.setSpacing(12)

        specs = [
            ("brightness", "Brightness", -100, 100, ""),
            ("contrast", "Contrast", -100, 100, ""),
            ("saturation", "Saturation", -100, 100, ""),
            ("zoom", "Digital Zoom", 100, 300, "%"),
        ]
        for key, label, mn, mx, suffix in specs:
            row = QHBoxLayout()
            slider = QSlider(Qt.Horizontal)
            slider.setRange(mn, mx)
            slider.setValue(self._values[key])
            val_lbl = QLabel(f"{self._values[key]}{suffix}")
            val_lbl.setFixedWidth(44)
            val_lbl.setAlignment(Qt.AlignRight | Qt.AlignVCenter)
            slider.valueChanged.connect(
                lambda v, k=key, lbl=val_lbl, sfx=suffix: self._on_change(k, v, lbl, sfx)
            )
            row.addWidget(slider, 1)
            row.addWidget(val_lbl)
            form.addRow(f"{label}:", row)
            self._sliders[key] = slider
            self._labels[key] = val_lbl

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
        defaults = {"brightness": 0, "contrast": 0, "saturation": 0, "zoom": 100}
        for key, val in defaults.items():
            self._sliders[key].setValue(val)


# ---------------------------------------------------------------------------
# Driver Status & Diagnostics Dialog
# ---------------------------------------------------------------------------
class DiagnosticsDialog(QDialog):
    def __init__(
        self,
        logs_provider: Callable[[], list[str]],
        icon: Optional[QIcon] = None,
        parent: Optional[QWidget] = None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle("Driver Status & Diagnostics")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(680, 480)
        self._logs_provider = logs_provider

        root = QVBoxLayout(self)

        # Driver Status Box
        drv_group = QGroupBox("PrismCam Video DirectShow Driver")
        drv_layout = QVBoxLayout(drv_group)
        self.driver_status_lbl = QLabel()
        self.driver_status_lbl.setWordWrap(True)
        drv_btns = QHBoxLayout()
        refresh_btn = QPushButton("Refresh Status")
        refresh_btn.clicked.connect(self._refresh)
        install_btn = QPushButton("Run Install_Driver.bat")
        install_btn.setObjectName("AccentButton")
        install_btn.clicked.connect(self._run_installer)
        drv_btns.addWidget(refresh_btn)
        drv_btns.addWidget(install_btn)
        drv_btns.addStretch()
        drv_layout.addWidget(self.driver_status_lbl)
        drv_layout.addLayout(drv_btns)
        root.addWidget(drv_group)

        # ADB Status Box
        adb_group = QGroupBox("Bundled ADB (USB Wired Mode)")
        adb_layout = QHBoxLayout(adb_group)
        self.adb_lbl = QLabel()
        self.adb_lbl.setWordWrap(True)
        adb_check_btn = QPushButton("Check USB Devices")
        adb_check_btn.clicked.connect(self._check_adb)
        adb_layout.addWidget(self.adb_lbl, 1)
        adb_layout.addWidget(adb_check_btn)
        root.addWidget(adb_group)

        # Live Logs
        log_group = QGroupBox("Live Stream Diagnostics Log")
        log_layout = QVBoxLayout(log_group)
        self.log_view = QPlainTextEdit()
        self.log_view.setReadOnly(True)
        log_layout.addWidget(self.log_view)
        root.addWidget(log_group, 1)

        close_row = QHBoxLayout()
        refresh_logs = QPushButton("Refresh Logs")
        refresh_logs.clicked.connect(self._refresh_logs)
        close_btn = QPushButton("Close")
        close_btn.clicked.connect(self.accept)
        close_row.addWidget(refresh_logs)
        close_row.addStretch()
        close_row.addWidget(close_btn)
        root.addLayout(close_row)

        self._refresh()
        self._refresh_logs()

    def _refresh(self) -> None:
        ok, msg = get_driver_status()
        color = "#22C55E" if ok else "#F59E0B"
        self.driver_status_lbl.setText(f"<span style='color:{color}; font-weight:700;'>●</span> {msg}")
        adb = resolve_adb_path()
        self.adb_lbl.setText(f"ADB path: {adb}" if adb else "Bundled adb.exe not found.")

    def _refresh_logs(self) -> None:
        lines = self._logs_provider()
        self.log_view.setPlainText("\n".join(lines[-300:]) if lines else "No log entries yet.")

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
# Full 5-Tab Settings Dialog (OBS-style left sidebar + stacked pages)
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
        self.setWindowTitle("PrismCam Settings")
        if icon is not None:
            self.setWindowIcon(icon)
        self.resize(780, 540)
        self._cfg = copy.deepcopy(config)
        self._hotkey_edits: dict[str, tuple[QKeySequenceEdit, QWidget]] = {}

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        body = QHBoxLayout()
        body.setContentsMargins(0, 0, 0, 0)
        body.setSpacing(0)

        # Left Sidebar
        sidebar = QWidget()
        sidebar.setObjectName("SidebarFrame")
        sidebar.setFixedWidth(180)
        sb_layout = QVBoxLayout(sidebar)
        sb_layout.setContentsMargins(8, 12, 8, 12)

        self.nav_list = QListWidget()
        nav_items = [
            "⚙  General",
            "🔊  Audio",
            "🎬  Video",
            "⌨  Hotkeys",
            "🛠  Advanced",
        ]
        for label in nav_items:
            item = QListWidgetItem(label)
            item.setSizeHint(QSize(0, 36))
            self.nav_list.addItem(item)
        sb_layout.addWidget(self.nav_list)
        body.addWidget(sidebar)

        # Right Stacked Pages
        self.pages = QStackedWidget()
        self.pages.setContentsMargins(16, 16, 16, 16)
        self.pages.addWidget(self._build_general_page())
        self.pages.addWidget(self._build_audio_page())
        self.pages.addWidget(self._build_video_page())
        self.pages.addWidget(self._build_hotkeys_page())
        self.pages.addWidget(self._build_advanced_page())
        body.addWidget(self.pages, 1)

        root.addLayout(body, 1)

        # Footer buttons: OK / Cancel / Apply
        footer = QHBoxLayout()
        footer.setContentsMargins(12, 8, 12, 12)
        footer.addStretch()
        self.btn_box = QDialogButtonBox(
            QDialogButtonBox.Ok | QDialogButtonBox.Cancel | QDialogButtonBox.Apply
        )
        self.btn_box.accepted.connect(self._on_ok)
        self.btn_box.rejected.connect(self.reject)
        apply_btn = self.btn_box.button(QDialogButtonBox.Apply)
        if apply_btn is not None:
            apply_btn.clicked.connect(self._apply)
        footer.addWidget(self.btn_box)
        root.addLayout(footer)

        self.nav_list.currentRowChanged.connect(self.pages.setCurrentIndex)
        self.nav_list.setCurrentRow(max(0, min(initial_tab, 4)))

    def _build_general_page(self) -> QWidget:
        g = self._cfg["general"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(12)

        grp = QGroupBox("General")
        form = QFormLayout(grp)
        form.setSpacing(10)

        self.lang_combo = QComboBox()
        self.lang_combo.addItems(["English"])
        self.lang_combo.setCurrentText(g.get("language", "English"))

        self.theme_combo = QComboBox()
        self.theme_combo.addItems(["Prism Dark", "Prism Lime"])
        self.theme_combo.setCurrentText(g.get("theme", "Prism Dark"))

        ss_row = QHBoxLayout()
        self.ss_edit = QLineEdit(g.get("screenshots_dir", ""))
        browse_btn = QPushButton("Browse")
        browse_btn.clicked.connect(self._browse_screenshots)
        ss_row.addWidget(self.ss_edit, 1)
        ss_row.addWidget(browse_btn)

        self.hide_capture_cb = QCheckBox("Hide PrismCam Client from screen capture")
        self.hide_capture_cb.setChecked(bool(g.get("hide_from_capture", False)))

        form.addRow("Language:", self.lang_combo)
        form.addRow("Theme:", self.theme_combo)
        form.addRow("Folder for Screenshots:", ss_row)
        form.addRow("", self.hide_capture_cb)
        layout.addWidget(grp)

        tray_grp = QGroupBox("System Tray")
        tray_layout = QVBoxLayout(tray_grp)
        self.tray_start_cb = QCheckBox("Minimize to system tray when started")
        self.tray_start_cb.setChecked(bool(g.get("minimize_to_tray_on_start", False)))
        self.tray_always_cb = QCheckBox("Always minimize to system tray instead of taskbar")
        self.tray_always_cb.setChecked(bool(g.get("minimize_to_tray_always", False)))
        tray_layout.addWidget(self.tray_start_cb)
        tray_layout.addWidget(self.tray_always_cb)
        layout.addWidget(tray_grp)

        layout.addStretch()
        return page

    def _build_audio_page(self) -> QWidget:
        a = self._cfg["audio"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(12)

        grp = QGroupBox("Audio Settings")
        form = QFormLayout(grp)
        form.setSpacing(10)

        self.sample_rate_combo = QComboBox()
        self.sample_rate_combo.addItem("48 kHz", 48000)
        self.sample_rate_combo.addItem("44.1 kHz", 44100)
        self.sample_rate_combo.setCurrentIndex(1 if int(a.get("sample_rate", 48000)) == 44100 else 0)

        self.decay_combo = QComboBox()
        self.decay_combo.addItems(["Fast", "Medium", "Slow"])
        self.decay_combo.setCurrentText(a.get("decay_rate", "Medium"))

        self.peak_combo = QComboBox()
        self.peak_combo.addItems(["Sample Peak", "True Peak"])
        self.peak_combo.setCurrentText(a.get("peak_meter_type", "Sample Peak"))

        self.mon_device_combo = QComboBox()
        self.mon_device_combo.addItems(["Default", "Speakers", "Headphones"])
        self.mon_device_combo.setCurrentText(a.get("monitoring_device", "Default"))

        self.disable_ducking_cb = QCheckBox("Disable Windows audio ducking")
        self.disable_ducking_cb.setChecked(bool(a.get("disable_ducking", True)))

        form.addRow("Sample Rate:", self.sample_rate_combo)
        form.addRow("Decay Rate:", self.decay_combo)
        form.addRow("Peak Meter Type:", self.peak_combo)
        form.addRow("Monitoring Device:", self.mon_device_combo)
        form.addRow("", self.disable_ducking_cb)
        layout.addWidget(grp)
        layout.addStretch()
        return page

    def _build_video_page(self) -> QWidget:
        v = self._cfg["video"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(12)

        grp = QGroupBox("Virtual Camera Output")
        form = QFormLayout(grp)
        form.setSpacing(10)

        self.res_combo = QComboBox()
        self.res_combo.addItems(["1920x1080", "1280x720", "640x480"])
        self.res_combo.setCurrentText(v.get("base_resolution", "1280x720"))

        self.fps_combo = QComboBox()
        self.fps_combo.addItem("60 FPS", 60)
        self.fps_combo.addItem("30 FPS", 30)
        self.fps_combo.setCurrentIndex(0 if int(v.get("target_fps", 30)) == 60 else 1)

        note = QLabel(
            "Frames sent to the PrismCam Video DirectShow driver are aspect-preserved and fitted "
            "to this Base Resolution."
        )
        note.setWordWrap(True)
        note.setStyleSheet("color: #94A3B8; font-size: 11px;")

        form.addRow("Base Resolution:", self.res_combo)
        form.addRow("Target FPS:", self.fps_combo)
        form.addRow("", note)
        layout.addWidget(grp)
        layout.addStretch()
        return page

    def _build_hotkeys_page(self) -> QWidget:
        hk = self._cfg["hotkeys"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(8)

        self.hk_filter = QLineEdit()
        self.hk_filter.setPlaceholderText("Filter hotkeys...")
        self.hk_filter.textChanged.connect(self._filter_hotkeys)
        layout.addWidget(self.hk_filter)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        container = QWidget()
        form = QFormLayout(container)
        form.setSpacing(8)

        global_entries = [
            ("show_window", "Show PrismCam"),
            ("hide_window", "Hide PrismCam"),
            ("start_virtual_cam", "Start Virtual Camera"),
            ("stop_virtual_cam", "Stop Virtual Camera"),
            ("toggle_preview", "Enable / Disable Preview"),
            ("screenshot", "Screenshot Output"),
        ]
        for key, label in global_entries:
            edit = QKeySequenceEdit(QKeySequence(hk.get(key, "")))
            row_lbl = QLabel(label)
            form.addRow(row_lbl, edit)
            self._hotkey_edits[key] = (edit, row_lbl)

        src_hks = hk.get("sources", {})
        for src in self._cfg.get("sources", []):
            sid = src["id"]
            sname = src["name"]
            for suffix, action_lbl in (("show", "Show"), ("hide", "Hide")):
                full_key = f"src:{sid}:{suffix}"
                edit = QKeySequenceEdit(QKeySequence(src_hks.get(full_key, "")))
                row_lbl = QLabel(f"{action_lbl} '{sname}'")
                form.addRow(row_lbl, edit)
                self._hotkey_edits[full_key] = (edit, row_lbl)

        scroll.setWidget(container)
        layout.addWidget(scroll, 1)
        return page

    def _build_advanced_page(self) -> QWidget:
        adv = self._cfg["advanced"]
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(12)

        grp = QGroupBox("Advanced")
        form = QFormLayout(grp)
        form.setSpacing(10)

        self.priority_combo = QComboBox()
        self.priority_combo.addItems(["Normal", "Above Normal", "High"])
        self.priority_combo.setCurrentText(adv.get("process_priority", "Normal"))

        self.renderer_combo = QComboBox()
        self.renderer_combo.addItems(["Qt Software", "OpenGL"])
        self.renderer_combo.setCurrentText(adv.get("renderer", "Qt Software"))

        self.bind_ip_combo = QComboBox()
        interfaces = list_local_ipv4_interfaces()
        self.bind_ip_combo.addItems(interfaces)
        cur_bind = adv.get("bind_ip", "Default")
        if cur_bind not in interfaces:
            self.bind_ip_combo.addItem(cur_bind)
        self.bind_ip_combo.setCurrentText(cur_bind)

        form.addRow("Process Priority:", self.priority_combo)
        form.addRow("Renderer:", self.renderer_combo)
        form.addRow("Bind to IP:", self.bind_ip_combo)
        layout.addWidget(grp)
        layout.addStretch()
        return page

    def _filter_hotkeys(self, text: str) -> None:
        query = text.strip().lower()
        for _key, (edit, lbl) in self._hotkey_edits.items():
            visible = not query or query in lbl.text().lower()
            edit.setVisible(visible)
            lbl.setVisible(visible)

    def _browse_screenshots(self) -> None:
        folder = QFileDialog.getExistingDirectory(
            self,
            "Select Screenshots Folder",
            self.ss_edit.text().strip() or ".",
        )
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
                "base_resolution": self.res_combo.currentText(),
                "target_fps": int(self.fps_combo.currentData()),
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
        for key, (edit, _lbl) in self._hotkey_edits.items():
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
