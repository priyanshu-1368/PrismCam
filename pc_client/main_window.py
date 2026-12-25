"""
PrismCam Studio MainWindow matching the DroidCam / OBS "Rachni" layout.
Integrates:
  - Native Python MJPEG reader (stream_worker.py) with strict 2.5s watchdog
  - Shared Memory v2 writer (Local\\PrismCamVideoBuffer_v2, bottom-up BGRA32)
  - 1-click Test Pattern generator for instant OBS verification
  - Exact Rachni menu bar, toolbar, Sources dock, Audio Mixer dock, 5-tab Settings, Tray & Hotkeys
"""

from __future__ import annotations

import os
import time
from datetime import datetime
from pathlib import Path
from typing import Any, Optional

import cv2
import numpy as np
from PySide6.QtCore import Qt, QTimer
from PySide6.QtGui import QAction, QIcon, QImage, QKeySequence, QShortcut
from PySide6.QtWidgets import (
    QApplication,
    QFrame,
    QHBoxLayout,
    QInputDialog,
    QLabel,
    QMainWindow,
    QMenu,
    QMessageBox,
    QPushButton,
    QSplitter,
    QStatusBar,
    QSystemTrayIcon,
    QVBoxLayout,
    QWidget,
)

from config_manager import load_config, make_default_source, save_config
from settings_dialog import (
    DiagnosticsDialog,
    FiltersDialog,
    SettingsDialog,
    SourcePropertiesDialog,
)
from shm_writer import SharedMemoryWriter, generate_test_pattern_bgr
from stream_worker import MjpegStreamWorker
from system_utils import (
    apply_process_priority,
    apply_window_capture_exclusion,
    get_driver_status,
    launch_driver_installer,
    resolve_adb_path,
    resolve_asset_path,
    run_adb_command,
)
from widgets import (
    AudioMixerDock,
    PreviewCanvas,
    SourcesPanel,
    build_stylesheet,
)

try:
    import psutil
except ImportError:  # pragma: no cover
    psutil = None  # type: ignore[assignment]

WATCHDOG_UI_TIMEOUT_SEC = 2.5


def load_prismcam_icon() -> QIcon:
    ico = resolve_asset_path("prismcam_icon.ico")
    if ico is not None:
        return QIcon(str(ico))
    png = resolve_asset_path("prismcam_icon.png")
    if png is not None:
        return QIcon(str(png))
    return QIcon()


class PrismCamMainWindow(QMainWindow):
    def __init__(self) -> None:
        super().__init__()
        self.cfg: dict[str, Any] = load_config()
        self.app_icon = load_prismcam_icon()
        self.setWindowTitle("PrismCam Client")
        self.setWindowIcon(self.app_icon)
        self.resize(1060, 740)
        self.setMinimumSize(820, 560)

        self.shm_writer = SharedMemoryWriter()
        self._workers: dict[str, MjpegStreamWorker] = {}
        self._source_status: dict[str, str] = {s["id"]: "disconnected" for s in self.cfg["sources"]}
        self._last_frame_time: dict[str, float] = {}
        self._last_frame_bgr: Optional[np.ndarray] = None
        self._last_resolution: str = "--"
        self._rendered_fps: float = 0.0
        self._phone_frames_decoded: int = 0
        self._diag_logs: list[str] = []
        self._shortcuts: list[QShortcut] = []
        self._quitting: bool = False

        # 1-click Test Pattern timer (pushes color bars into Shared Memory v2)
        self._test_pattern_tick: int = 0
        self._test_pattern_timer = QTimer(self)
        self._test_pattern_timer.timeout.connect(self._tick_test_pattern)

        self._process = psutil.Process(os.getpid()) if psutil is not None else None
        self._cpu_cores = (psutil.cpu_count(logical=True) or 1) if psutil is not None else 1
        if self._process is not None:
            try:
                self._process.cpu_percent(None)
            except Exception:
                pass

        # Gentle USB Plug-and-Play auto-connect check (every 3.5s when idle on USB source)
        self._usb_auto_timer = QTimer(self)
        self._usb_auto_timer.timeout.connect(self._tick_usb_auto_connect)
        self._usb_auto_timer.start(3500)

        self._build_menu_bar()
        self._build_central_ui()
        self._build_status_bar()
        self._build_tray_icon()

        self._apply_theme_and_preferences(initial=True)
        self._reload_source_lists()
        self._rebuild_hotkeys()
        self._update_toolbar_state()

        self._watchdog_timer = QTimer(self)
        self._watchdog_timer.timeout.connect(self._tick_watchdog_and_meters)
        self._watchdog_timer.start(80)

        self._telemetry_timer = QTimer(self)
        self._telemetry_timer.timeout.connect(self._tick_telemetry)
        self._telemetry_timer.start(1000)
        self._tick_telemetry()

        if self.cfg["general"].get("minimize_to_tray_on_start", False) and self._tray is not None:
            QTimer.singleShot(0, self.hide)

    # ------------------------------------------------------------------
    # Exact Rachni Menu Bar: File | View | Help
    # ------------------------------------------------------------------
    def _build_menu_bar(self) -> None:
        mb = self.menuBar()

        # File
        file_menu = mb.addMenu("File")
        add_menu = file_menu.addMenu("Add")
        act_add_wifi = QAction("Add Wi-Fi Phone", self)
        act_add_wifi.triggered.connect(lambda: self._add_source("wifi"))
        act_add_usb = QAction("Add USB (ADB) Phone", self)
        act_add_usb.triggered.connect(lambda: self._add_source("usb"))
        add_menu.addAction(act_add_wifi)
        add_menu.addAction(act_add_usb)

        act_settings = QAction("Settings", self)
        act_settings.setShortcut("Ctrl+,")
        act_settings.triggered.connect(lambda: self._open_settings(0))
        file_menu.addAction(act_settings)

        self.act_always_on_top = QAction("Always On Top", self)
        self.act_always_on_top.setCheckable(True)
        self.act_always_on_top.setChecked(bool(self.cfg["general"].get("always_on_top", False)))
        self.act_always_on_top.toggled.connect(self._toggle_always_on_top)
        file_menu.addAction(self.act_always_on_top)

        act_exit = QAction("Exit", self)
        act_exit.triggered.connect(self._quit_app)
        file_menu.addAction(act_exit)

        # View
        view_menu = mb.addMenu("View")
        self.act_fullscreen = QAction("Fullscreen Interface", self)
        self.act_fullscreen.setShortcut("F11")
        self.act_fullscreen.setCheckable(True)
        self.act_fullscreen.toggled.connect(self._toggle_fullscreen)
        view_menu.addAction(self.act_fullscreen)

        view_menu.addSeparator()

        self.act_show_controls = QAction("PrismCam Controls", self)
        self.act_show_controls.setCheckable(True)
        self.act_show_controls.setChecked(bool(self.cfg["general"].get("show_controls", True)))
        self.act_show_controls.toggled.connect(self._toggle_controls_bar)
        view_menu.addAction(self.act_show_controls)

        self.act_show_mixer = QAction("Audio Mixer", self)
        self.act_show_mixer.setCheckable(True)
        self.act_show_mixer.setChecked(bool(self.cfg["general"].get("show_audio_mixer", True)))
        self.act_show_mixer.toggled.connect(self._toggle_audio_mixer)
        view_menu.addAction(self.act_show_mixer)

        self.act_show_status = QAction("Status Bar", self)
        self.act_show_status.setCheckable(True)
        self.act_show_status.setChecked(bool(self.cfg["general"].get("show_status_bar", True)))
        self.act_show_status.toggled.connect(self._toggle_status_bar)
        view_menu.addAction(self.act_show_status)

        view_menu.addSeparator()

        act_reset_ui = QAction("Reset UI", self)
        act_reset_ui.triggered.connect(self._reset_ui)
        view_menu.addAction(act_reset_ui)

        # Help
        help_menu = mb.addMenu("Help")
        act_diag = QAction("Driver Status && Diagnostics", self)
        act_diag.triggered.connect(self._open_diagnostics)
        help_menu.addAction(act_diag)

        act_installer = QAction("Open Driver Installer", self)
        act_installer.triggered.connect(self._open_driver_installer)
        help_menu.addAction(act_installer)

        act_about = QAction("About PrismCam", self)
        act_about.triggered.connect(self._show_about)
        help_menu.addAction(act_about)

    # ------------------------------------------------------------------
    # Central UI: Black Canvas + Action Bar + Split Sources / Audio Mixer
    # ------------------------------------------------------------------
    def _build_central_ui(self) -> None:
        central = QWidget()
        root = QVBoxLayout(central)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        self.main_splitter = QSplitter(Qt.Vertical)

        top_widget = QWidget()
        top_layout = QVBoxLayout(top_widget)
        top_layout.setContentsMargins(0, 0, 0, 0)
        top_layout.setSpacing(0)

        self.preview_canvas = PreviewCanvas()
        self.preview_canvas.set_preview_enabled(bool(self.cfg["general"].get("preview_enabled", True)))
        top_layout.addWidget(self.preview_canvas, 1)

        # Source Action Bar matching Rachni screenshot
        self.toolbar_frame = QFrame()
        self.toolbar_frame.setObjectName("ToolbarFrame")
        self.toolbar_frame.setFixedHeight(36)
        tb = QHBoxLayout(self.toolbar_frame)
        tb.setContentsMargins(10, 2, 10, 2)
        tb.setSpacing(6)

        self.tb_source_label = QLabel("No source selected")
        self.tb_source_label.setMinimumWidth(140)
        self.tb_status_label = QLabel("● Disconnected")
        self.tb_status_label.setStyleSheet("color: #EF4444; font-size: 11px; font-weight: 600;")

        div1 = QFrame()
        div1.setFrameShape(QFrame.VLine)
        div1.setStyleSheet("color: #3A3E43;")

        self.props_btn = QPushButton("⚙ Properties")
        self.props_btn.setObjectName("FlatToolbarBtn")
        self.props_btn.clicked.connect(lambda: self._open_source_properties(self._selected_source_id()))

        self.filters_btn = QPushButton("◈ Filters")
        self.filters_btn.setObjectName("FlatToolbarBtn")
        self.filters_btn.clicked.connect(self._open_filters)

        div2 = QFrame()
        div2.setFrameShape(QFrame.VLine)
        div2.setStyleSheet("color: #3A3E43;")

        self.preview_off_btn = QPushButton("Preview Off (Low CPU)")
        self.preview_off_btn.setObjectName("FlatToolbarBtn")
        self.preview_off_btn.setCheckable(True)
        self.preview_off_btn.setChecked(not bool(self.cfg["general"].get("preview_enabled", True)))
        self.preview_off_btn.toggled.connect(lambda off: self._set_preview_enabled(not off))

        self.start_stop_btn = QPushButton("Start")
        self.start_stop_btn.setObjectName("AccentButton")
        self.start_stop_btn.setFixedWidth(74)
        self.start_stop_btn.clicked.connect(self._toggle_selected_stream)

        self.screenshot_btn = QPushButton("Screenshot")
        self.screenshot_btn.setObjectName("FlatToolbarBtn")
        self.screenshot_btn.clicked.connect(self._take_screenshot)

        tb.addWidget(self.tb_source_label)
        tb.addWidget(self.tb_status_label)
        tb.addWidget(div1)
        tb.addWidget(self.props_btn)
        tb.addWidget(self.filters_btn)
        tb.addWidget(div2)
        tb.addStretch()
        tb.addWidget(self.preview_off_btn)
        tb.addWidget(self.start_stop_btn)
        tb.addWidget(self.screenshot_btn)

        top_layout.addWidget(self.toolbar_frame)
        self.main_splitter.addWidget(top_widget)

        # Bottom Split Docks: Sources | Audio Mixer
        bottom_wrap = QWidget()
        bw_layout = QVBoxLayout(bottom_wrap)
        bw_layout.setContentsMargins(4, 4, 4, 4)
        bw_layout.setSpacing(0)

        self.bottom_splitter = QSplitter(Qt.Horizontal)
        self.sources_panel = SourcesPanel()
        self.sources_panel.selection_changed.connect(self._on_source_selected)
        self.sources_panel.add_wifi_clicked.connect(lambda: self._add_source("wifi"))
        self.sources_panel.add_usb_clicked.connect(lambda: self._add_source("usb"))
        self.sources_panel.properties_clicked.connect(self._open_source_properties)
        self.sources_panel.rename_clicked.connect(self._rename_source)
        self.sources_panel.remove_clicked.connect(self._remove_source)
        self.sources_panel.visibility_toggled.connect(self._on_source_visibility_toggled)
        self.sources_panel.lock_toggled.connect(self._on_source_lock_toggled)

        self.audio_mixer = AudioMixerDock()
        self.audio_mixer.volume_changed.connect(self._on_audio_volume_changed)
        self.audio_mixer.mute_toggled.connect(self._on_audio_mute_toggled)
        self.audio_mixer.audio_settings_requested.connect(lambda: self._open_settings(1))

        self.bottom_splitter.addWidget(self.sources_panel)
        self.bottom_splitter.addWidget(self.audio_mixer)
        self.bottom_splitter.setStretchFactor(0, 1)
        self.bottom_splitter.setStretchFactor(1, 2)
        self.bottom_splitter.setSizes([300, 740])

        bw_layout.addWidget(self.bottom_splitter)
        self.main_splitter.addWidget(bottom_wrap)
        self.main_splitter.setStretchFactor(0, 4)
        self.main_splitter.setStretchFactor(1, 1)
        self.main_splitter.setSizes([520, 170])

        root.addWidget(self.main_splitter, 1)
        self.setCentralWidget(central)

    # ------------------------------------------------------------------
    # Status Bar & System Tray
    # ------------------------------------------------------------------
    def _build_status_bar(self) -> None:
        sb = QStatusBar()
        self.setStatusBar(sb)

        self.sb_driver_btn = QPushButton("Driver: Checking...")
        self.sb_driver_btn.setObjectName("FlatToolbarBtn")
        self.sb_driver_btn.setStyleSheet("font-size: 11px; padding: 1px 8px;")
        self.sb_driver_btn.clicked.connect(self._open_diagnostics)
        sb.addWidget(self.sb_driver_btn)

        self.sb_telemetry = QLabel("CPU: 0.0%, 0.00 fps")
        self.sb_telemetry.setStyleSheet("padding-right: 10px; font-size: 11px;")
        sb.addPermanentWidget(self.sb_telemetry)

    def _build_tray_icon(self) -> None:
        if not QSystemTrayIcon.isSystemTrayAvailable():
            self._tray: Optional[QSystemTrayIcon] = None
            return
        tray = QSystemTrayIcon(self.app_icon, self)
        tray.setToolTip("PrismCam Client")
        menu = QMenu()
        act_show = menu.addAction("Show PrismCam Client")
        act_show.triggered.connect(self._restore_from_tray)
        act_toggle = menu.addAction("Start / Stop Stream")
        act_toggle.triggered.connect(self._toggle_selected_stream)
        menu.addSeparator()
        act_quit = menu.addAction("Exit")
        act_quit.triggered.connect(self._quit_app)
        tray.setContextMenu(menu)
        tray.activated.connect(self._on_tray_activated)
        tray.show()
        self._tray = tray

    def _on_tray_activated(self, reason) -> None:
        if reason in (QSystemTrayIcon.DoubleClick, QSystemTrayIcon.Trigger):
            if self.isVisible():
                self.hide()
            else:
                self._restore_from_tray()

    def _restore_from_tray(self) -> None:
        self.showNormal()
        self.raise_()
        self.activateWindow()

    # ------------------------------------------------------------------
    # Source CRUD
    # ------------------------------------------------------------------
    def _selected_source_id(self) -> Optional[str]:
        sid = self.cfg.get("selected_source_id")
        if any(s["id"] == sid for s in self.cfg["sources"]):
            return sid
        if self.cfg["sources"]:
            return self.cfg["sources"][0]["id"]
        return None

    def _find_source(self, source_id: Optional[str]) -> Optional[dict[str, Any]]:
        if not source_id:
            return None
        for src in self.cfg["sources"]:
            if src["id"] == source_id:
                return src
        return None

    def _reload_source_lists(self) -> None:
        sel = self._selected_source_id() or ""
        self.sources_panel.set_sources(self.cfg["sources"], sel, self._source_status)
        self.audio_mixer.set_sources(self.cfg["sources"])
        self._update_toolbar_state()

    def _on_source_selected(self, source_id: str) -> None:
        if source_id == self.cfg.get("selected_source_id"):
            return
        self.cfg["selected_source_id"] = source_id
        save_config(self.cfg)
        if not self._test_pattern_timer.isActive():
            self._last_frame_bgr = None
            if self._source_status.get(source_id) != "connected":
                self.shm_writer.set_standby()
                self.preview_canvas.set_standby()
        self._update_toolbar_state()

    def _add_source(self, mode: str = "wifi") -> None:
        default_name = f"Wi-Fi Phone {len(self.cfg['sources']) + 1}" if mode == "wifi" else f"USB Phone {len(self.cfg['sources']) + 1}"
        default_ip = "192.168.1.10" if mode == "wifi" else "127.0.0.1"
        template = make_default_source(name=default_name, mode=mode, ip=default_ip, port=4747)
        dlg = SourcePropertiesDialog(template, title="Add Phone Source", icon=self.app_icon, parent=self)
        if dlg.exec() == SourcePropertiesDialog.Accepted:
            new_src = dlg.get_updated_source()
            self.cfg["sources"].append(new_src)
            self.cfg["selected_source_id"] = new_src["id"]
            self._source_status[new_src["id"]] = "disconnected"
            save_config(self.cfg)
            self._reload_source_lists()
            self._rebuild_hotkeys()

    def _rename_source(self, source_id: str) -> None:
        src = self._find_source(source_id)
        if src is None:
            return
        new_name, ok = QInputDialog.getText(self, "Rename Source", "Source name:", text=src["name"])
        if ok and new_name.strip():
            src["name"] = new_name.strip()
            save_config(self.cfg)
            self._reload_source_lists()
            self._rebuild_hotkeys()

    def _remove_source(self, source_id: str) -> None:
        if len(self.cfg["sources"]) <= 1:
            QMessageBox.information(self, "Sources", "At least one source must remain.")
            return
        src = self._find_source(source_id)
        if src is None:
            return
        if src.get("locked", False):
            QMessageBox.information(self, "Source Locked", f"Unlock '{src['name']}' before removing it.")
            return
        reply = QMessageBox.question(self, "Remove Source", f"Remove '{src['name']}'?", QMessageBox.Yes | QMessageBox.No)
        if reply != QMessageBox.Yes:
            return
        self._stop_worker(source_id)
        self.cfg["sources"] = [s for s in self.cfg["sources"] if s["id"] != source_id]
        self._source_status.pop(source_id, None)
        self._last_frame_time.pop(source_id, None)
        self.cfg["selected_source_id"] = self.cfg["sources"][0]["id"]
        save_config(self.cfg)
        self._reload_source_lists()
        self._rebuild_hotkeys()

    def _open_source_properties(self, source_id: Optional[str]) -> None:
        src = self._find_source(source_id)
        if src is None:
            return
        if src.get("locked", False):
            QMessageBox.information(self, "Source Locked", f"Unlock '{src['name']}' to edit properties.")
            return
        dlg = SourcePropertiesDialog(src, title=f"Properties — {src['name']}", icon=self.app_icon, parent=self)
        if dlg.exec() == SourcePropertiesDialog.Accepted:
            updated = dlg.get_updated_source()
            old_conn = (src.get("mode"), src.get("ip"), src.get("port"))
            new_conn = (updated.get("mode"), updated.get("ip"), updated.get("port"))
            src.update(updated)
            save_config(self.cfg)
            self._reload_source_lists()
            worker = self._workers.get(src["id"])
            if worker is not None:
                if old_conn != new_conn:
                    self._start_worker(src["id"])
                else:
                    worker.update_config(src)

    def _open_filters(self) -> None:
        src = self._find_source(self._selected_source_id())
        if src is None:
            return
        dlg = FiltersDialog(src, icon=self.app_icon, parent=self)

        def on_filters(vals: dict[str, int]) -> None:
            src.update(vals)
            worker = self._workers.get(src["id"])
            if worker is not None:
                worker.update_config(src)

        dlg.filters_changed.connect(on_filters)
        dlg.exec()
        save_config(self.cfg)

    def _on_source_visibility_toggled(self, source_id: str, visible: bool) -> None:
        src = self._find_source(source_id)
        if src is None:
            return
        src["visible"] = visible
        save_config(self.cfg)
        if source_id == self._selected_source_id() and not visible and not self._test_pattern_timer.isActive():
            self.shm_writer.set_standby()
            self.preview_canvas.set_standby("Source Hidden", "Click the eye icon to display this camera.")

    def _on_source_lock_toggled(self, source_id: str, locked: bool) -> None:
        src = self._find_source(source_id)
        if src is not None:
            src["locked"] = locked
            save_config(self.cfg)

    def _on_audio_volume_changed(self, source_id: str, volume: int) -> None:
        src = self._find_source(source_id)
        if src is not None:
            src["audio_volume"] = volume
            save_config(self.cfg)

    def _on_audio_mute_toggled(self, source_id: str, muted: bool) -> None:
        src = self._find_source(source_id)
        if src is not None:
            src["audio_muted"] = muted
            save_config(self.cfg)

    # ------------------------------------------------------------------
    # Stream Lifecycle + True Watchdog + 1-Click Test Pattern
    # ------------------------------------------------------------------
    def _toggle_selected_stream(self) -> None:
        sid = self._selected_source_id()
        if not sid:
            return
        if sid in self._workers:
            self._stop_worker(sid)
        else:
            self._set_test_pattern_active(False)
            self._start_worker(sid)

    def _start_worker(self, source_id: str) -> None:
        src = self._find_source(source_id)
        if src is None:
            return
        # Guarantee strictly ONE worker thread per source
        self._stop_worker(source_id)

        bind_ip = self.cfg.get("advanced", {}).get("bind_ip", "Default")
        preferred_codec = str(self.cfg.get("video", {}).get("codec", "Auto"))
        worker = MjpegStreamWorker(
            source_id=source_id,
            source_config=src,
            preferred_codec=preferred_codec,
            bind_ip=bind_ip,
            parent=self,
        )
        worker.frame_ready.connect(self._on_frame_ready)
        worker.status_changed.connect(self._on_worker_status_changed)
        worker.log_message.connect(self._on_worker_log)
        self._workers[source_id] = worker
        self._source_status[source_id] = "reconnecting"
        self.sources_panel.update_status(source_id, "reconnecting")
        if self.cfg.get("video", {}).get("low_cpu_headless", False):
            self.preview_off_btn.setChecked(True)
        worker.start()
        self._update_toolbar_state()

    def _stop_worker(self, source_id: str) -> None:
        worker = self._workers.pop(source_id, None)
        if worker is not None:
            try:
                worker.frame_ready.disconnect(self._on_frame_ready)
                worker.status_changed.disconnect(self._on_worker_status_changed)
                worker.log_message.disconnect(self._on_worker_log)
            except Exception:
                pass
            worker.request_stop()
            worker.wait(2500)
            worker.deleteLater()

        self._source_status[source_id] = "disconnected"
        self._last_frame_time.pop(source_id, None)
        self.sources_panel.update_status(source_id, "disconnected")

        if source_id == self._selected_source_id() and not self._test_pattern_timer.isActive():
            self._last_frame_bgr = None
            self._rendered_fps = 0.0
            self._last_resolution = "--"
            self.shm_writer.set_standby()
            self.preview_canvas.set_standby()
        self._update_toolbar_state()

    def _stop_all_workers(self) -> None:
        for sid in list(self._workers.keys()):
            self._stop_worker(sid)

    def _parse_base_resolution(self) -> tuple[int, int]:
        raw = str(self.cfg.get("video", {}).get("base_resolution", "1920x1080"))
        try:
            w_s, h_s = raw.lower().split("x")
            w, h = int(w_s), int(h_s)
        except Exception:
            w, h = 1920, 1080

        # Enforce strict Wi-Fi 1080p60 cap
        src = self._find_source(self._selected_source_id())
        if src is not None and str(src.get("mode", "wifi")).lower() == "wifi":
            if w > 1920 or h > 1080:
                w, h = 1920, 1080
        return w, h

    def _tick_usb_auto_connect(self) -> None:
        if self._quitting or self._test_pattern_timer.isActive():
            return
        src = self._find_source(self._selected_source_id())
        if src is None or src.get("mode") != "usb" or not src.get("usb_auto_connect", True):
            return
        if src["id"] in self._workers:
            return
        adb = resolve_adb_path()
        if not adb:
            return
        rc, out, _err = run_adb_command(adb, ["devices"], timeout=2.0)
        if rc == 0 and any("\tdevice" in line for line in out.splitlines()[1:]):
            self._start_worker(src["id"])

    def _set_test_pattern_active(self, enabled: bool) -> None:
        if enabled:
            self._test_pattern_tick = 0
            self._test_pattern_timer.start(33)
            self._on_worker_log("SYSTEM", f"[{time.strftime('%H:%M:%S')}] Test pattern started -> Local\\PrismCamVideoBuffer_v2")
        else:
            if self._test_pattern_timer.isActive():
                self._test_pattern_timer.stop()
                self._on_worker_log("SYSTEM", f"[{time.strftime('%H:%M:%S')}] Test pattern stopped")
                if self._selected_source_id() not in self._workers:
                    self.shm_writer.set_standby()
                    self.preview_canvas.set_standby()
                    self._rendered_fps = 0.0

    def _tick_test_pattern(self) -> None:
        tw, th = self._parse_base_resolution()
        self._test_pattern_tick += 1
        frame_bgr = generate_test_pattern_bgr(tw, th, self._test_pattern_tick)
        self.shm_writer.write_frame_bgr(frame_bgr, target_w=tw, target_h=th)
        self._last_frame_bgr = frame_bgr
        self._rendered_fps = 30.0
        if self.cfg["general"].get("preview_enabled", True):
            rgb = np.ascontiguousarray(cv2.cvtColor(frame_bgr, cv2.COLOR_BGR2RGB))
            rh, rw, ch = rgb.shape
            qimg = QImage(rgb.data, rw, rh, ch * rw, QImage.Format_RGB888).copy()
            self.preview_canvas.set_frame(qimg)

    def _on_frame_ready(
        self,
        source_id: str,
        frame_bgr: np.ndarray,
        width: int,
        height: int,
        fps: float,
        bitrate_mbps: float,
    ) -> None:
        if source_id not in self._workers:
            return

        self._phone_frames_decoded += 1
        self._last_frame_time[source_id] = time.monotonic()
        self._source_status[source_id] = "connected"
        self.sources_panel.update_status(source_id, "connected")

        if source_id != self._selected_source_id():
            return

        src = self._find_source(source_id)
        if src is not None and not src.get("visible", True):
            self.shm_writer.set_standby()
            return

        self._last_frame_bgr = frame_bgr
        self._last_resolution = f"{width}x{height}"
        self._rendered_fps = fps

        tw, th = self._parse_base_resolution()
        self.shm_writer.write_frame_bgr(frame_bgr, target_w=tw, target_h=th)

        if self.cfg["general"].get("preview_enabled", True):
            rgb = np.ascontiguousarray(cv2.cvtColor(frame_bgr, cv2.COLOR_BGR2RGB))
            rh, rw, ch = rgb.shape
            qimg = QImage(rgb.data, rw, rh, ch * rw, QImage.Format_RGB888).copy()
            self.preview_canvas.set_frame(qimg)

        self._update_toolbar_state()

    def _on_worker_status_changed(self, source_id: str, state: str, detail: str) -> None:
        if source_id not in self._workers and state != "disconnected":
            return
        self._source_status[source_id] = state
        self.sources_panel.update_status(source_id, state)

        if source_id == self._selected_source_id() and not self._test_pattern_timer.isActive():
            if state == "disconnected":
                self._rendered_fps = 0.0
                self._last_resolution = "--"
                self._last_frame_bgr = None
                self.shm_writer.set_standby()
                self.preview_canvas.set_standby()
            elif state == "reconnecting":
                self._rendered_fps = 0.0
                self.shm_writer.set_standby()
            self._update_toolbar_state()

    def _on_worker_log(self, source_id: str, line: str) -> None:
        src = self._find_source(source_id)
        prefix = src["name"] if src else source_id
        self._diag_logs.append(f"[{prefix}] {line}")
        if len(self._diag_logs) > 500:
            self._diag_logs = self._diag_logs[-500:]

    def _tick_watchdog_and_meters(self) -> None:
        now = time.monotonic()
        sel_id = self._selected_source_id()
        for sid, status in list(self._source_status.items()):
            if status == "connected" and (now - self._last_frame_time.get(sid, 0.0)) > WATCHDOG_UI_TIMEOUT_SEC:
                self._source_status[sid] = "disconnected"
                self.sources_panel.update_status(sid, "disconnected")
                if sid == sel_id and not self._test_pattern_timer.isActive():
                    self._rendered_fps = 0.0
                    self._last_frame_bgr = None
                    self.shm_writer.set_standby()
                    self.preview_canvas.set_standby()
                    self._update_toolbar_state()

        decay = str(self.cfg.get("audio", {}).get("decay_rate", "Fast"))
        self.audio_mixer.tick_meters(decay_rate=decay, active_levels_db={})

    def _tick_telemetry(self) -> None:
        drv_ok, _msg = get_driver_status()
        self.sb_driver_btn.setText("Driver: Active" if drv_ok else "Driver: Missing")
        self.sb_driver_btn.setStyleSheet(
            f"font-size: 11px; padding: 1px 8px; color: {'#22C55E' if drv_ok else '#F59E0B'};"
        )
        # Fixed normalized CPU % matching Windows Task Manager (prevents 257.8% bug)
        cpu = 0.0
        if self._process is not None:
            try:
                raw_cpu = self._process.cpu_percent(None)
                cpu = min(max(raw_cpu / max(self._cpu_cores, 1), 0.0), 100.0)
            except Exception:
                cpu = 0.0
        self.sb_telemetry.setText(f"CPU: {cpu:.1f}%, {self._rendered_fps:.2f} fps")

    def _update_toolbar_state(self) -> None:
        src = self._find_source(self._selected_source_id())
        if src is None:
            self.tb_source_label.setText("No source selected")
            self.tb_status_label.setText("● Disconnected")
            self.tb_status_label.setStyleSheet("color: #EF4444; font-size: 11px; font-weight: 600;")
            self.start_stop_btn.setText("Start")
            self.start_stop_btn.setObjectName("AccentButton")
            self._restyle(self.start_stop_btn)
            return

        sid = src["id"]
        self.tb_source_label.setText(src["name"])
        state = self._source_status.get(sid, "disconnected")
        running = sid in self._workers

        if state == "connected":
            self.tb_status_label.setText(f"● Connected • {self._last_resolution} • {self._rendered_fps:.0f} fps")
            self.tb_status_label.setStyleSheet("color: #22C55E; font-size: 11px; font-weight: 600;")
        elif state == "reconnecting":
            self.tb_status_label.setText("● Reconnecting...")
            self.tb_status_label.setStyleSheet("color: #F59E0B; font-size: 11px; font-weight: 600;")
        else:
            self.tb_status_label.setText("● Disconnected")
            self.tb_status_label.setStyleSheet("color: #EF4444; font-size: 11px; font-weight: 600;")

        self.start_stop_btn.setText("Stop" if running else "Start")
        self.start_stop_btn.setObjectName("StopButton" if running else "AccentButton")
        self._restyle(self.start_stop_btn)

    def _restyle(self, widget: QWidget) -> None:
        widget.style().unpolish(widget)
        widget.style().polish(widget)

    # ------------------------------------------------------------------
    # Actions, Settings, Hotkeys & View Toggles
    # ------------------------------------------------------------------
    def _take_screenshot(self, source_only: bool = False) -> None:
        if self._last_frame_bgr is None:
            QMessageBox.information(self, "Screenshot", "No live frame available yet.")
            return
        out_dir = Path(self.cfg["general"].get("screenshots_dir", "."))
        out_dir.mkdir(parents=True, exist_ok=True)
        stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
        tag = "Source" if source_only else "Output"
        out_path = out_dir / f"PrismCam_{tag}_{stamp}.png"
        cv2.imwrite(str(out_path), self._last_frame_bgr)

    def _open_settings(self, initial_tab: int = 0) -> None:
        dlg = SettingsDialog(self.cfg, icon=self.app_icon, initial_tab=initial_tab, parent=self)
        dlg.settings_applied.connect(self._on_settings_applied)
        dlg.exec()

    def _on_settings_applied(self, new_cfg: dict[str, Any]) -> None:
        self.cfg = new_cfg
        save_config(self.cfg)
        self._apply_theme_and_preferences(initial=False)
        self._rebuild_hotkeys()

    def _apply_theme_and_preferences(self, initial: bool = False) -> None:
        theme = str(self.cfg["general"].get("theme", "Prism Lime"))
        QApplication.instance().setStyleSheet(build_stylesheet(theme))

        aot = bool(self.cfg["general"].get("always_on_top", False))
        if not initial:
            self._set_always_on_top_flag(aot)
        elif aot:
            self.setWindowFlag(Qt.WindowStaysOnTopHint, True)

        apply_window_capture_exclusion(int(self.winId()), bool(self.cfg["general"].get("hide_from_capture", False)))
        apply_process_priority(str(self.cfg["advanced"].get("process_priority", "Normal")))

        self.toolbar_frame.setVisible(bool(self.cfg["general"].get("show_controls", True)))
        self.audio_mixer.setVisible(bool(self.cfg["general"].get("show_audio_mixer", True)))
        self.statusBar().setVisible(bool(self.cfg["general"].get("show_status_bar", True)))
        self.preview_canvas.set_preview_enabled(bool(self.cfg["general"].get("preview_enabled", True)))

    def _set_always_on_top_flag(self, enabled: bool) -> None:
        was_visible = self.isVisible()
        self.setWindowFlag(Qt.WindowStaysOnTopHint, enabled)
        if was_visible:
            self.show()

    def _toggle_always_on_top(self, checked: bool) -> None:
        self.cfg["general"]["always_on_top"] = checked
        save_config(self.cfg)
        self._set_always_on_top_flag(checked)

    def _toggle_fullscreen(self, checked: bool) -> None:
        self.showFullScreen() if checked else self.showNormal()

    def _toggle_controls_bar(self, checked: bool) -> None:
        self.cfg["general"]["show_controls"] = checked
        save_config(self.cfg)
        self.toolbar_frame.setVisible(checked)

    def _toggle_audio_mixer(self, checked: bool) -> None:
        self.cfg["general"]["show_audio_mixer"] = checked
        save_config(self.cfg)
        self.audio_mixer.setVisible(checked)

    def _toggle_status_bar(self, checked: bool) -> None:
        self.cfg["general"]["show_status_bar"] = checked
        save_config(self.cfg)
        self.statusBar().setVisible(checked)

    def _set_preview_enabled(self, enabled: bool) -> None:
        self.cfg["general"]["preview_enabled"] = enabled
        save_config(self.cfg)
        self.preview_canvas.set_preview_enabled(enabled)
        self.preview_off_btn.blockSignals(True)
        self.preview_off_btn.setChecked(not enabled)
        self.preview_off_btn.blockSignals(False)

    def _reset_ui(self) -> None:
        self.cfg["general"].update(
            {"show_controls": True, "show_audio_mixer": True, "show_status_bar": True, "preview_enabled": True}
        )
        save_config(self.cfg)
        self.act_show_controls.setChecked(True)
        self.act_show_mixer.setChecked(True)
        self.act_show_status.setChecked(True)
        self.preview_canvas.set_preview_enabled(True)
        self.main_splitter.setSizes([520, 170])
        self.bottom_splitter.setSizes([300, 740])

    def _open_driver_installer(self) -> None:
        ok, msg = launch_driver_installer("Install_Driver.bat")
        if not ok:
            QMessageBox.information(self, "Driver Installer", msg)

    def _open_diagnostics(self) -> None:
        def stats_provider() -> dict[str, Any]:
            hb, active = self.shm_writer.read_reader_heartbeat()
            return {
                "decoded": self._phone_frames_decoded,
                "written": self.shm_writer.frames_written,
                "heartbeat": hb,
                "reader_active": active,
            }

        dlg = DiagnosticsDialog(
            stats_provider=stats_provider,
            logs_provider=lambda: list(self._diag_logs),
            is_test_pattern_active=lambda: self._test_pattern_timer.isActive(),
            on_toggle_test_pattern=self._set_test_pattern_active,
            icon=self.app_icon,
            parent=self,
        )
        dlg.exec()

    def _show_about(self) -> None:
        QMessageBox.about(
            self,
            "About PrismCam",
            "<h3>PrismCam Client (Portable)</h3>"
            "<p>Rachni Studio UI • DirectShow <b>PrismCam Video</b> (RGB32 + Shared Memory v2)</p>"
            "<p>Wi-Fi LAN &amp; USB (Bundled ADB) zero-watermark virtual webcam suite.</p>",
        )

    def _rebuild_hotkeys(self) -> None:
        for sc in self._shortcuts:
            sc.setEnabled(False)
            sc.deleteLater()
        self._shortcuts.clear()

        hk = self.cfg.get("hotkeys", {})

        def register(seq_str: str, callback) -> None:
            if not seq_str:
                return
            sc = QShortcut(QKeySequence(seq_str), self)
            sc.setContext(Qt.ApplicationShortcut)
            sc.activated.connect(callback)
            self._shortcuts.append(sc)

        register(hk.get("show_window", ""), self._restore_from_tray)
        register(hk.get("hide_window", ""), self.hide)
        register(
            hk.get("start_virtual_cam", ""),
            lambda: self._start_worker(self._selected_source_id()) if self._selected_source_id() else None,
        )
        register(
            hk.get("stop_virtual_cam", ""),
            lambda: self._stop_worker(self._selected_source_id()) if self._selected_source_id() else None,
        )
        register(hk.get("enable_preview", ""), lambda: self._set_preview_enabled(True))
        register(hk.get("disable_preview", ""), lambda: self._set_preview_enabled(False))
        register(hk.get("screenshot_output", ""), lambda: self._take_screenshot(False))
        register(hk.get("screenshot_source", ""), lambda: self._take_screenshot(True))

        for full_key, seq in hk.get("sources", {}).items():
            if not seq or not full_key.startswith("src:"):
                continue
            parts = full_key.split(":")
            if len(parts) != 3:
                continue
            sid, action = parts[1], parts[2]
            vis = action == "show"
            register(seq, lambda s=sid, v=vis: self._on_source_visibility_toggled(s, v))

    def changeEvent(self, event) -> None:  # noqa: N802
        super().changeEvent(event)
        if (
            event.type() == event.Type.WindowStateChange
            and self.isMinimized()
            and self.cfg["general"].get("minimize_to_tray_always", False)
            and self._tray is not None
        ):
            QTimer.singleShot(0, self.hide)

    def closeEvent(self, event) -> None:  # noqa: N802
        if not self._quitting and self.cfg["general"].get("minimize_to_tray_always", False) and self._tray is not None:
            self.hide()
            event.ignore()
            return
        self._test_pattern_timer.stop()
        self._usb_auto_timer.stop()
        self._stop_all_workers()
        self.shm_writer.close()
        if self._tray is not None:
            self._tray.hide()
        save_config(self.cfg)
        event.accept()

    def _quit_app(self) -> None:
        self._quitting = True
        self.close()
        QApplication.quit()
