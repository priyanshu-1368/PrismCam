"""
PrismCam v3.0 Studio MainWindow (PySide6, ZERO OpenCV, ZERO Pillow, ZERO Emojis).
  - GPU QOpenGLWidget + GLSL Fragment Shader preview (Color Correction, Keys, Sharpen, Crop, Transform)
  - Hardware-accelerated H.264 BGRA stream decoder (D3D11VA -> DXVA2 -> CPU)
  - Exact Windows Task Manager per-process CPU % (self + direct children / logical cores, 1000ms)
  - Free dockable PrismCam Controls remote panel wired to Android /control API
  - Live Phone Battery % pill in Sources rows & Remote Controls dock
  - Full OBS-style Filters, Edit Transform (Ctrl+E), Windowed Projector, Context Menus & Hotkeys
"""

from __future__ import annotations

import copy
import os
import threading
import time
from datetime import datetime
from pathlib import Path
from typing import Any, Optional

import numpy as np
from PySide6.QtCore import Qt, QTimer
from PySide6.QtGui import QAction, QColor, QIcon, QImage, QKeySequence, QShortcut
from PySide6.QtWidgets import (
    QApplication,
    QColorDialog,
    QFileDialog,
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

from config_manager import (
    apply_filters_and_transform_bgra,
    load_config,
    make_default_source,
    make_default_transform,
    recompute_effective_filter_state,
    save_config,
)
from controls_dock import DockClosedHintDialog, PrismCamControlsDock
from filters_dialog import FiltersDialog
from gpu_canvas import GpuPreviewCanvas
from icon_loader import clear_icon_cache, load_svg_icon
from settings_dialog import (
    DiagnosticsDialog,
    SettingsDialog,
    SourcePropertiesDialog,
)
from shm_writer import SharedMemoryWriter, generate_test_pattern_bgra
from stream_worker import (
    LatestFrameSlot,
    MjpegStreamWorker,
    fetch_phone_status,
    parse_host_port,
    send_remote_control,
)
from system_utils import (
    apply_process_priority,
    apply_window_capture_exclusion,
    get_driver_status,
    launch_driver_installer,
    resolve_adb_path,
    resolve_asset_path,
    run_adb_command,
)
from themes import build_stylesheet, get_theme_palette
from transform_dialog import EditTransformDialog, WindowedProjectorWindow
from widgets import AudioMixerDock, SourcesPanel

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
        self.setWindowTitle("PrismCam Studio v3.3")
        self.setWindowIcon(self.app_icon)
        self.resize(1220, 760)
        self.setMinimumSize(880, 580)

        self.shm_writer = SharedMemoryWriter()
        self._frame_slots: dict[str, LatestFrameSlot] = {}
        self._last_rendered_seq: int = 0
        self._workers: dict[str, MjpegStreamWorker] = {}
        self._source_status: dict[str, str] = {s["id"]: "disconnected" for s in self.cfg["sources"]}
        self._source_battery: dict[str, int] = {}
        self._source_meta: dict[str, dict[str, Any]] = {}
        self._last_frame_time: dict[str, float] = {}
        self._last_frame_bgra: Optional[np.ndarray] = None
        self._last_resolution: str = "--"
        self._rendered_fps: float = 0.0
        self._last_preview_t: float = 0.0
        self._phone_frames_decoded: int = 0
        self._diag_logs: list[str] = []
        self._shortcuts: list[QShortcut] = []
        self._transform_clipboard: Optional[dict[str, Any]] = None
        self._quitting: bool = False

        # Debounced config writer (500ms) for smooth filter slider drags
        self._config_dirty: bool = False
        self._save_config_timer = QTimer(self)
        self._save_config_timer.setSingleShot(True)
        self._save_config_timer.setInterval(500)
        self._save_config_timer.timeout.connect(self._flush_save_config)

        # Dedicated background Shared Memory writer thread (started at end of __init__)
        self._shm_stop_event = threading.Event()
        self._shm_thread = threading.Thread(target=self._shm_worker_loop, name="PrismCam-SHMWriter", daemon=True)

        # Open floating/modal live preview references
        self._projector: Optional[WindowedProjectorWindow] = None
        self._active_filters_dlg: Optional[FiltersDialog] = None
        self._active_props_dlg: Optional[SourcePropertiesDialog] = None

        # 1-click Test Pattern timer
        self._test_pattern_tick: int = 0
        self._test_pattern_timer = QTimer(self)
        self._test_pattern_timer.timeout.connect(self._tick_test_pattern)

        # Exact Windows Task Manager per-process CPU tracking (self + live direct children)
        self._self_proc = psutil.Process(os.getpid()) if psutil is not None else None
        self._cpu_cores = (psutil.cpu_count(logical=True) or 1) if psutil is not None else 1
        self._tracked_procs: dict[int, Any] = {}
        if self._self_proc is not None:
            try:
                self._self_proc.cpu_percent(None)
                self._tracked_procs[self._self_proc.pid] = self._self_proc
            except Exception:
                pass

        self._usb_auto_timer = QTimer(self)
        self._usb_auto_timer.timeout.connect(self._tick_usb_auto_connect)
        self._usb_auto_timer.start(3500)

        self._build_menu_bar()
        self._build_central_ui()
        self._build_controls_dock()
        self._build_status_bar()
        self._build_tray_icon()

        self._apply_theme_and_preferences(initial=True)
        self._reload_source_lists()
        self._rebuild_hotkeys()
        self._update_toolbar_state()

        self._watchdog_timer = QTimer(self)
        self._watchdog_timer.timeout.connect(self._tick_watchdog_and_meters)
        self._watchdog_timer.start(100)

        # Strict 60 Hz latest-frame pump (ZERO stacked Qt signal queues!)
        self._frame_pump_timer = QTimer(self)
        self._frame_pump_timer.setTimerType(Qt.PreciseTimer)
        self._frame_pump_timer.timeout.connect(self._pump_latest_frame)
        self._frame_pump_timer.start(16)

        self._telemetry_timer = QTimer(self)
        self._telemetry_timer.timeout.connect(self._tick_telemetry)
        self._telemetry_timer.start(1000)
        self._tick_telemetry()

        # Start dedicated SHM writer thread now that all timers and UI attributes exist
        self._shm_thread.start()

        if self.cfg["general"].get("minimize_to_tray_on_start", False) and self._tray is not None:
            QTimer.singleShot(0, self.hide)

    # ------------------------------------------------------------------
    # Menu Bar: File | View | Help
    # ------------------------------------------------------------------
    def _build_menu_bar(self) -> None:
        mb = self.menuBar()
        file_menu = mb.addMenu("File")
        add_menu = file_menu.addMenu("Add")
        add_menu.addAction("PrismCam Phone (Wi-Fi)").triggered.connect(lambda: self._add_source("wifi", "phone"))
        add_menu.addAction("PrismCam Phone (USB ADB)").triggered.connect(lambda: self._add_source("usb", "phone"))
        add_menu.addSeparator()
        add_menu.addAction("Color Source").triggered.connect(lambda: self._add_source("wifi", "color"))
        add_menu.addAction("Image").triggered.connect(lambda: self._add_source("wifi", "image"))
        add_menu.addAction("Text").triggered.connect(lambda: self._add_source("wifi", "text"))

        act_settings = QAction("Settings", self)
        act_settings.setShortcut("Ctrl+,")
        act_settings.triggered.connect(lambda: self._open_settings(0))
        file_menu.addAction(act_settings)

        self.act_always_on_top = QAction("Always On Top", self)
        self.act_always_on_top.setCheckable(True)
        self.act_always_on_top.setChecked(bool(self.cfg["general"].get("always_on_top", False)))
        self.act_always_on_top.toggled.connect(self._toggle_always_on_top)
        file_menu.addAction(self.act_always_on_top)

        file_menu.addAction("Exit").triggered.connect(self._quit_app)

        view_menu = mb.addMenu("View")
        self.act_fullscreen = QAction("Fullscreen Interface", self)
        self.act_fullscreen.setShortcut("F11")
        self.act_fullscreen.setCheckable(True)
        self.act_fullscreen.toggled.connect(self._toggle_fullscreen)
        view_menu.addAction(self.act_fullscreen)

        view_menu.addSeparator()
        self.act_show_controls_dock = QAction("PrismCam Controls", self)
        self.act_show_controls_dock.setCheckable(True)
        self.act_show_controls_dock.setChecked(bool(self.cfg["general"].get("show_controls_dock", True)))
        self.act_show_controls_dock.toggled.connect(self._toggle_controls_dock)
        view_menu.addAction(self.act_show_controls_dock)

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
        view_menu.addAction("Reset UI").triggered.connect(self._reset_ui)

        help_menu = mb.addMenu("Help")
        help_menu.addAction("Driver Status && Diagnostics").triggered.connect(self._open_diagnostics)
        help_menu.addAction("Open Driver Installer").triggered.connect(self._open_driver_installer)
        help_menu.addAction("About PrismCam").triggered.connect(self._show_about)

    # ------------------------------------------------------------------
    # Central UI: GPU GLSL Canvas + Action Bar + Sources / Audio Mixer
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

        self.preview_canvas = GpuPreviewCanvas(interactive=True)
        self.preview_canvas.set_preview_enabled(bool(self.cfg["general"].get("preview_enabled", True)))
        self.preview_canvas.context_action.connect(self._handle_context_action)
        self.preview_canvas.transform_dragged.connect(self._on_canvas_transform_dragged)
        self.preview_canvas.gl_error.connect(lambda msg: self._on_worker_log("gl", msg))
        top_layout.addWidget(self.preview_canvas, 1)

        # Action toolbar — balanced 44px height & 30px buttons so zero bottom clipping
        self.toolbar_frame = QFrame()
        self.toolbar_frame.setObjectName("ToolbarFrame")
        self.toolbar_frame.setFixedHeight(44)
        tb = QHBoxLayout(self.toolbar_frame)
        tb.setContentsMargins(10, 6, 10, 6)
        tb.setSpacing(6)

        self.source_title_lbl = QLabel("No source selected")
        self.source_status_lbl = QLabel("Disconnected")
        self.source_status_lbl.setStyleSheet("color: #EF4444; font-size: 11px;")

        div1 = QFrame()
        div1.setFrameShape(QFrame.VLine)
        div1.setStyleSheet("color: #3A3E43;")

        self.props_btn = QPushButton(" Properties")
        self.props_btn.setObjectName("ToolbarButton")
        self.props_btn.clicked.connect(lambda: self._open_source_properties(self._selected_source_id()))

        self.filters_btn = QPushButton(" Filters")
        self.filters_btn.setObjectName("ToolbarButton")
        self.filters_btn.clicked.connect(lambda: self._open_filters_dialog(self._selected_source_id()))

        self.stream_btn = QPushButton(" Start")
        self.stream_btn.setObjectName("AccentButton")
        self.stream_btn.clicked.connect(self._toggle_selected_stream)

        self.preview_off_btn = QPushButton(" Preview Off (Low CPU)")
        self.preview_off_btn.setObjectName("ToolbarButton")
        self.preview_off_btn.setCheckable(True)
        self.preview_off_btn.setChecked(not bool(self.cfg["general"].get("preview_enabled", True)))
        self.preview_off_btn.toggled.connect(self._toggle_low_cpu_preview)

        self.shot_btn = QPushButton(" Screenshot")
        self.shot_btn.setObjectName("ToolbarButton")
        self.shot_btn.clicked.connect(self._take_screenshot)

        for btn in (self.props_btn, self.filters_btn, self.preview_off_btn, self.shot_btn, self.stream_btn):
            btn.setFixedHeight(30)

        tb.addWidget(self.source_title_lbl)
        tb.addSpacing(6)
        tb.addWidget(self.source_status_lbl)
        tb.addSpacing(6)
        tb.addWidget(div1)
        tb.addWidget(self.props_btn)
        tb.addWidget(self.filters_btn)
        tb.addStretch()
        tb.addWidget(self.preview_off_btn)
        tb.addWidget(self.shot_btn)
        tb.addWidget(self.stream_btn)
        top_layout.addWidget(self.toolbar_frame)
        self.main_splitter.addWidget(top_widget)

        self.bottom_splitter = QSplitter(Qt.Horizontal)
        self.sources_panel = SourcesPanel()
        self.sources_panel.selection_changed.connect(self._on_source_selected)
        self.sources_panel.context_action.connect(self._handle_context_action)
        self.sources_panel.visibility_toggled.connect(self._on_visibility_toggled)
        self.sources_panel.lock_toggled.connect(self._on_lock_toggled)

        self.audio_mixer = AudioMixerDock()
        self.audio_mixer.volume_changed.connect(self._on_audio_volume)
        self.audio_mixer.mute_toggled.connect(self._on_audio_mute)
        self.audio_mixer.audio_settings_requested.connect(lambda: self._open_settings(1))

        self.bottom_splitter.addWidget(self.sources_panel)
        self.bottom_splitter.addWidget(self.audio_mixer)
        self.bottom_splitter.setStretchFactor(0, 1)
        self.bottom_splitter.setStretchFactor(1, 2)
        self.bottom_splitter.setSizes([310, 680])
        self.main_splitter.addWidget(self.bottom_splitter)
        self.main_splitter.setStretchFactor(0, 4)
        self.main_splitter.setStretchFactor(1, 1)
        self.main_splitter.setSizes([520, 170])

        root.addWidget(self.main_splitter, 1)
        self.setCentralWidget(central)

    def _build_controls_dock(self) -> None:
        self.controls_dock = PrismCamControlsDock(parent=self)
        self.controls_dock.control_requested.connect(self._on_remote_control)
        self.controls_dock.refresh_requested.connect(self._refresh_active_phone_meta)
        self.controls_dock.user_closed.connect(self._on_controls_dock_closed)
        self.addDockWidget(Qt.RightDockWidgetArea, self.controls_dock)
        self.controls_dock.setVisible(bool(self.cfg["general"].get("show_controls_dock", True)))

    def _build_status_bar(self) -> None:
        sb = QStatusBar()
        self.setStatusBar(sb)
        self.driver_badge_lbl = QLabel("Driver: Checking...")
        self.driver_badge_lbl.setCursor(Qt.PointingHandCursor)
        self.driver_badge_lbl.mousePressEvent = lambda _e: self._open_diagnostics()
        sb.addWidget(self.driver_badge_lbl)
        self.telemetry_lbl = QLabel("CPU: 0.0%, 0.00 fps")
        self.telemetry_lbl.setStyleSheet("padding-right: 10px; font-weight: 500;")
        sb.addPermanentWidget(self.telemetry_lbl)

    def _build_tray_icon(self) -> None:
        if not QSystemTrayIcon.isSystemTrayAvailable():
            self._tray: Optional[QSystemTrayIcon] = None
            return
        tray = QSystemTrayIcon(self.app_icon, self)
        tray.setToolTip("PrismCam Studio v3.0")
        menu = QMenu()
        menu.addAction("Show PrismCam").triggered.connect(self._restore_from_tray)
        menu.addAction("Settings").triggered.connect(lambda: (self._restore_from_tray(), self._open_settings(0)))
        menu.addSeparator()
        menu.addAction("Exit").triggered.connect(self._quit_app)
        tray.setContextMenu(menu)
        tray.activated.connect(lambda r: self._restore_from_tray() if r == QSystemTrayIcon.DoubleClick else None)
        tray.show()
        self._tray = tray

    def _refresh_toolbar_icons(self, icon_color: str, accent_text: str) -> None:
        self.props_btn.setIcon(load_svg_icon("settings", icon_color, 16))
        self.filters_btn.setIcon(load_svg_icon("tune", icon_color, 16))
        self.shot_btn.setIcon(load_svg_icon("screenshot", icon_color, 16))
        self.preview_off_btn.setIcon(load_svg_icon("visibility_off" if self.preview_off_btn.isChecked() else "visibility", icon_color, 16))
        running = self._selected_source_id() in self._workers
        self.stream_btn.setIcon(load_svg_icon("stop" if running else "play_arrow", accent_text if not running else "#FFFFFF", 16))

    # ------------------------------------------------------------------
    # Theme, Preferences & Exact Windows Task Manager Process CPU %
    # ------------------------------------------------------------------
    def _apply_theme_and_preferences(self, initial: bool = False) -> None:
        g = self.cfg["general"]
        theme_name = g.get("theme", "Prism Lime")
        pal = get_theme_palette(theme_name)
        clear_icon_cache()
        self.setStyleSheet(build_stylesheet(theme_name))
        self.preview_canvas.set_chrome_color(pal["chrome"])
        self.sources_panel.set_theme_colors(pal["text"], pal["accent"])
        self.audio_mixer.set_icon_color(pal["text"])
        self.controls_dock.set_theme_colors(pal["text"], pal["accent"])
        self._refresh_toolbar_icons(pal["text"], pal["accent_text"])

        self.audio_mixer.setVisible(bool(g.get("show_audio_mixer", True)))
        self.statusBar().setVisible(bool(g.get("show_status_bar", True)))
        apply_process_priority(self.cfg["advanced"].get("process_priority", "Normal"))

        if not initial:
            on_top = bool(g.get("always_on_top", False))
            self.setWindowFlag(Qt.WindowStaysOnTopHint, on_top)
            self.show()
            self._reload_source_lists()

        try:
            apply_window_capture_exclusion(int(self.winId()), bool(g.get("hide_from_capture", False)))
        except Exception:
            pass

    def _measure_process_cpu_percent(self) -> float:
        """Exact Windows Task Manager per-process CPU % (self + direct children / logical cores)."""
        if self._self_proc is None or psutil is None:
            return 0.0
        alive: dict[int, Any] = {}
        candidates = [self._self_proc]
        try:
            candidates.extend(self._self_proc.children(recursive=True))
        except Exception:
            pass

        total_pct = 0.0
        for p in candidates:
            pid = p.pid
            cached = self._tracked_procs.get(pid)
            if cached is None:
                try:
                    p.cpu_percent(None)
                except Exception:
                    continue
                alive[pid] = p
                continue
            try:
                total_pct += cached.cpu_percent(None)
                alive[pid] = cached
            except Exception:
                pass
        self._tracked_procs = alive
        normalized = total_pct / max(self._cpu_cores, 1)
        return max(0.0, min(100.0, normalized))

    # ------------------------------------------------------------------
    # Sources & Context Actions
    # ------------------------------------------------------------------
    def _selected_source_id(self) -> str:
        return str(self.cfg.get("selected_source_id", ""))

    def _get_source(self, sid: str) -> Optional[dict[str, Any]]:
        for s in self.cfg["sources"]:
            if s["id"] == sid:
                return s
        return None

    def _reload_source_lists(self) -> None:
        self.sources_panel.set_sources(
            self.cfg["sources"],
            self._selected_source_id(),
            self._source_status,
            self._source_battery,
        )
        self.audio_mixer.set_sources(self.cfg["sources"])
        self.preview_canvas.set_source(self._get_source(self._selected_source_id()))

    def _on_source_selected(self, sid: str) -> None:
        if not sid:
            return
        self.cfg["selected_source_id"] = sid
        save_config(self.cfg)
        self.preview_canvas.set_source(self._get_source(sid))
        meta = self._source_meta.get(sid)
        if meta:
            self.controls_dock.update_phone_meta(meta)
        self._update_toolbar_state()

    def _update_toolbar_state(self) -> None:
        pal = get_theme_palette(self.cfg["general"].get("theme", "Prism Lime"))
        src = self._get_source(self._selected_source_id())
        if src is None:
            self.source_title_lbl.setText("No source selected")
            self.source_status_lbl.setText("Disconnected")
            self.stream_btn.setText(" Start")
            self.props_btn.setEnabled(False)
            self.filters_btn.setEnabled(False)
            return

        self.props_btn.setEnabled(True)
        self.filters_btn.setEnabled(True)
        self.source_title_lbl.setText(src["name"])
        sid = src["id"]
        running = sid in self._workers
        status = self._source_status.get(sid, "disconnected")

        if status == "connected":
            self.source_status_lbl.setText(f"Connected • {self._last_resolution} • {self._rendered_fps:.0f} fps")
            self.source_status_lbl.setStyleSheet("color: #22C55E; font-size: 11px; font-weight: 600;")
        elif status == "reconnecting":
            self.source_status_lbl.setText("Connecting...")
            self.source_status_lbl.setStyleSheet("color: #F59E0B; font-size: 11px; font-weight: 600;")
        else:
            self.source_status_lbl.setText("Disconnected")
            self.source_status_lbl.setStyleSheet("color: #EF4444; font-size: 11px;")

        self.stream_btn.setText(" Stop" if running else " Start")
        self.stream_btn.setObjectName("StopButton" if running else "AccentButton")
        self.stream_btn.style().unpolish(self.stream_btn)
        self.stream_btn.style().polish(self.stream_btn)
        self.stream_btn.setIcon(load_svg_icon("stop" if running else "play_arrow", "#FFFFFF" if running else pal["accent_text"], 16))

    def _handle_context_action(self, action: str, payload: Any) -> None:
        sid = payload if isinstance(payload, str) and self._get_source(payload) else self._selected_source_id()
        src = self._get_source(sid)

        if action == "toggle_preview":
            self.preview_off_btn.setChecked(not bool(payload))
        elif action in ("screenshot_preview", "screenshot_source"):
            self._take_screenshot()
        elif action == "open_projector":
            self._open_projector()
        elif action == "add_wifi":
            self._add_source("wifi", "phone")
        elif action == "add_usb":
            self._add_source("usb", "phone")
        elif action == "add_color":
            self._add_source("wifi", "color")
        elif action == "add_image":
            self._add_source("wifi", "image")
        elif action == "add_text":
            self._add_source("wifi", "text")
        elif src is None:
            return
        elif action == "properties":
            self._open_source_properties(sid)
        elif action == "filters":
            self._open_filters_dialog(sid)
        elif action == "rename":
            self._rename_source(sid)
        elif action == "remove":
            self._remove_source(sid)
        elif action == "hide_in_mixer":
            src["hide_in_mixer"] = bool(payload)
            save_config(self.cfg)
            self.audio_mixer.set_sources(self.cfg["sources"])
        elif action == "toggle_hide_in_mixer":
            src["hide_in_mixer"] = not bool(src.get("hide_in_mixer", False))
            save_config(self.cfg)
            self.audio_mixer.set_sources(self.cfg["sources"])
        elif action == "set_color":
            c = QColorDialog.getColor(QColor(src.get("row_color") or "#FFFFFF"), self, "Source Color")
            if c.isValid():
                src["row_color"] = c.name()
                save_config(self.cfg)
                self._reload_source_lists()
        elif action in ("move_up", "move_down", "move_top", "move_bottom"):
            self._reorder_source(sid, action)
        elif action == "edit_transform":
            self._open_edit_transform(sid)
        elif action == "copy_transform":
            self._transform_clipboard = copy.deepcopy(src.get("transform", make_default_transform()))
        elif action == "paste_transform":
            if self._transform_clipboard:
                src["transform"] = copy.deepcopy(self._transform_clipboard)
                save_config(self.cfg)
                self.preview_canvas.update()
        elif action == "reset_transform":
            src["transform"] = make_default_transform()
            save_config(self.cfg)
            self.preview_canvas.update()
        elif action == "rot_cw":
            t = src.setdefault("transform", make_default_transform())
            t["rotation"] = (float(t.get("rotation", 0.0)) + 90.0) % 360.0
            save_config(self.cfg)
            self.preview_canvas.update()
        elif action == "rot_ccw":
            t = src.setdefault("transform", make_default_transform())
            t["rotation"] = (float(t.get("rotation", 0.0)) - 90.0) % 360.0
            save_config(self.cfg)
            self.preview_canvas.update()
        elif action == "rot_180":
            t = src.setdefault("transform", make_default_transform())
            t["rotation"] = (float(t.get("rotation", 0.0)) + 180.0) % 360.0
            save_config(self.cfg)
            self.preview_canvas.update()
        elif action == "flip_h":
            t = src.setdefault("transform", make_default_transform())
            t["flip_h"] = not bool(t.get("flip_h", False))
            save_config(self.cfg)
            self.preview_canvas.update()
        elif action == "flip_v":
            t = src.setdefault("transform", make_default_transform())
            t["flip_v"] = not bool(t.get("flip_v", False))
            save_config(self.cfg)
            self.preview_canvas.update()
        elif action in ("fit_screen", "stretch_screen", "center_screen", "center_v", "center_h"):
            t = src.setdefault("transform", make_default_transform())
            if action in ("fit_screen", "stretch_screen"):
                t["pos_x"] = 0.0
                t["pos_y"] = 0.0
                t["scale_x"] = 1.0
                t["scale_y"] = 1.0
            elif action == "center_screen":
                t["pos_x"] = 0.0
                t["pos_y"] = 0.0
            elif action == "center_v":
                t["pos_y"] = 0.0
            elif action == "center_h":
                t["pos_x"] = 0.0
            save_config(self.cfg)
            self.preview_canvas.update()

    def _on_canvas_transform_dragged(self, px: float, py: float, sx: float, sy: float) -> None:
        src = self._get_source(self._selected_source_id())
        if not src or src.get("locked", False):
            return
        t = src.setdefault("transform", make_default_transform())
        t["pos_x"] = px
        t["pos_y"] = py
        t["scale_x"] = sx
        t["scale_y"] = sy
        self.preview_canvas.update()

    def _reorder_source(self, sid: str, action: str) -> None:
        lst = self.cfg["sources"]
        idx = next((i for i, s in enumerate(lst) if s["id"] == sid), -1)
        if idx < 0:
            return
        item = lst.pop(idx)
        if action == "move_up":
            lst.insert(max(0, idx - 1), item)
        elif action == "move_down":
            lst.insert(min(len(lst), idx + 1), item)
        elif action == "move_top":
            lst.insert(0, item)
        elif action == "move_bottom":
            lst.append(item)
        save_config(self.cfg)
        self._reload_source_lists()

    def _add_source(self, mode: str, source_type: str = "phone") -> None:
        if source_type == "color":
            c = QColorDialog.getColor(QColor("#1D4ED8"), self, "Pick Color Source")
            if not c.isValid():
                return
            src = make_default_source(f"Color ({c.name().upper()})", source_type="color")
            src["color_hex"] = c.name()
        elif source_type == "image":
            path, _ = QFileDialog.getOpenFileName(self, "Select Image", "", "Images (*.png *.jpg *.jpeg *.bmp *.webp)")
            if not path:
                return
            src = make_default_source(Path(path).name, source_type="image")
            src["image_path"] = path
        elif source_type == "text":
            txt, ok = QInputDialog.getText(self, "Add Text Source", "Text content:", text="PrismCam Studio")
            if not ok:
                return
            src = make_default_source(f"Text: {txt[:16]}", source_type="text")
            src["text_content"] = txt
        else:
            name = "USB Phone (ADB)" if mode == "usb" else "Phone Camera (Wi-Fi)"
            draft = make_default_source(name, mode=mode, ip="127.0.0.1" if mode == "usb" else "192.168.1.10")
            dlg = SourcePropertiesDialog(draft, is_active=False, title=f"Add {name}", icon=self.app_icon, icon_color=get_theme_palette(self.cfg["general"].get("theme", "Prism Lime"))["text"], parent=self)
            if dlg.exec() != SourcePropertiesDialog.Accepted:
                return
            src = dlg.get_updated_source()

        self.cfg["sources"].append(src)
        self.cfg["selected_source_id"] = src["id"]
        self._source_status[src["id"]] = "disconnected"
        save_config(self.cfg)
        self._reload_source_lists()
        self._update_toolbar_state()

    def _open_source_properties(self, sid: str) -> None:
        src = self._get_source(sid)
        if not src:
            return
        pal = get_theme_palette(self.cfg["general"].get("theme", "Prism Lime"))
        dlg = SourcePropertiesDialog(
            src,
            is_active=(sid in self._workers),
            title="Properties",
            icon=self.app_icon,
            icon_color=pal["text"],
            parent=self,
        )
        dlg.activate_toggled.connect(lambda _s, want_on: self._start_stream(sid) if want_on else self._stop_stream(sid))
        self._active_props_dlg = dlg
        try:
            if dlg.exec() == SourcePropertiesDialog.Accepted:
                prev_ep = (src.get("mode"), src.get("ip"), src.get("port"), src.get("video_format"), src.get("resolution"))
                updated = dlg.get_updated_source()
                src.update(updated)
                save_config(self.cfg)
                self._reload_source_lists()
                new_ep = (src.get("mode"), src.get("ip"), src.get("port"), src.get("video_format"), src.get("resolution"))
                if sid in self._workers:
                    if new_ep != prev_ep:
                        # Cleanly kill old socket/worker and reconnect to exact new endpoint
                        self._start_stream(sid)
                    else:
                        self._workers[sid].update_config(src)
                self._update_toolbar_state()
        finally:
            self._active_props_dlg = None

    def _open_filters_dialog(self, sid: str) -> None:
        src = self._get_source(sid)
        if not src:
            return
        pal = get_theme_palette(self.cfg["general"].get("theme", "Prism Lime"))
        dlg = FiltersDialog(src, icon=self.app_icon, icon_color=pal["text"], parent=self)
        dlg.filters_updated.connect(self._on_filters_updated)
        self._active_filters_dlg = dlg
        try:
            if self._last_frame_bgra is not None:
                dlg.push_frame(self._last_frame_bgra)
            dlg.exec()
        finally:
            self._active_filters_dlg = None
            self._flush_save_config()

    def _schedule_save_config(self) -> None:
        self._config_dirty = True
        self._save_config_timer.start()

    def _flush_save_config(self) -> None:
        if self._save_config_timer.isActive():
            self._save_config_timer.stop()
        if self._config_dirty:
            self._config_dirty = False
            save_config(self.cfg)

    def _on_filters_updated(self, sid: str, fx_filters: list) -> None:
        src = self._get_source(sid)
        if not src:
            return
        src["effect_filters"] = fx_filters
        recompute_effective_filter_state(src)
        self._schedule_save_config()
        self.preview_canvas.set_source(src)
        self.preview_canvas.update()
        # Trigger immediate SHM refresh with new filter state
        if self._last_frame_bgra is not None:
            self._force_shm_refresh = True

    def _open_edit_transform(self, sid: str) -> None:
        src = self._get_source(sid)
        if not src:
            return
        dlg = EditTransformDialog(src["name"], src.get("transform", make_default_transform()), icon=self.app_icon, parent=self)

        def apply_tr(tr: dict[str, Any]) -> None:
            src["transform"] = tr
            save_config(self.cfg)
            self.preview_canvas.set_source(src)
            self.preview_canvas.update()

        dlg.transform_changed.connect(apply_tr)
        dlg.exec()

    def _open_projector(self) -> None:
        if self._projector is None:
            self._projector = WindowedProjectorWindow(icon=self.app_icon, parent=None)
        self._projector.show()
        self._projector.raise_()
        if self._last_frame_bgra is not None:
            self._projector.push_frame(self._last_frame_bgra, self._get_source(self._selected_source_id()))

    def _rename_source(self, sid: str) -> None:
        src = self._get_source(sid)
        if not src:
            return
        name, ok = QInputDialog.getText(self, "Rename Source", "Name:", text=src["name"])
        if ok and name.strip():
            src["name"] = name.strip()
            save_config(self.cfg)
            self._reload_source_lists()
            self._update_toolbar_state()

    def _remove_source(self, sid: str) -> None:
        if len(self.cfg["sources"]) <= 1:
            QMessageBox.information(self, "Sources", "At least one source must remain.")
            return
        self._stop_stream(sid)
        self.cfg["sources"] = [s for s in self.cfg["sources"] if s["id"] != sid]
        self._source_status.pop(sid, None)
        self._source_battery.pop(sid, None)
        self.cfg["selected_source_id"] = self.cfg["sources"][0]["id"]
        save_config(self.cfg)
        self._reload_source_lists()
        self._update_toolbar_state()

    # ------------------------------------------------------------------
    # Remote Camera Controls (/control)
    # ------------------------------------------------------------------
    def _on_remote_control(self, action: str, value: Any) -> None:
        src = self._get_source(self._selected_source_id())
        if not src:
            return
        host, port = ("127.0.0.1", int(src.get("port", 4747))) if src.get("mode") == "usb" else parse_host_port(str(src.get("ip", "")), int(src.get("port", 4747)))
        if action == "rotate_local":
            self._handle_context_action("rot_cw", src["id"])
            self._force_shm_refresh = True
            if host:
                threading.Thread(target=send_remote_control, args=(host, port, "rotate", None), daemon=True).start()
            return
        if action == "mirror":
            self._handle_context_action("flip_h", src["id"])
            self._force_shm_refresh = True
            if host:
                threading.Thread(target=send_remote_control, args=(host, port, "mirror", None), daemon=True).start()
            return
        if not host:
            return
        threading.Thread(
            target=send_remote_control,
            args=(host, port, action, value),
            daemon=True,
        ).start()

    def _refresh_active_phone_meta(self) -> None:
        src = self._get_source(self._selected_source_id())
        if not src:
            return
        sid = src["id"]
        host, port = ("127.0.0.1", int(src.get("port", 4747))) if src.get("mode") == "usb" else parse_host_port(str(src.get("ip", "")), int(src.get("port", 4747)))

        def job() -> None:
            meta = fetch_phone_status(host, port, timeout=1.5)
            if meta:
                self._source_meta[sid] = meta
                bat = meta.get("battery")
                if bat is not None:
                    self._source_battery[sid] = int(bat)

        threading.Thread(target=job, daemon=True).start()

    def _on_phone_meta(self, sid: str, meta: dict[str, Any]) -> None:
        self._source_meta[sid] = meta
        bat = meta.get("battery")
        if bat is not None:
            self._source_battery[sid] = int(bat)
            self.sources_panel.update_battery(sid, int(bat))
        if sid == self._selected_source_id():
            self.controls_dock.update_phone_meta(meta)

    def _on_controls_dock_closed(self) -> None:
        self.act_show_controls_dock.blockSignals(True)
        self.act_show_controls_dock.setChecked(False)
        self.act_show_controls_dock.blockSignals(False)
        self.cfg["general"]["show_controls_dock"] = False
        if not self.cfg["general"].get("suppress_dock_close_hint", False) and self.isVisible():
            dlg = DockClosedHintDialog(self)
            dlg.exec()
            if dlg.dont_show_cb.isChecked():
                self.cfg["general"]["suppress_dock_close_hint"] = True
        save_config(self.cfg)

    def _toggle_controls_dock(self, show: bool) -> None:
        self.controls_dock._suppress_close_signal = not show
        self.controls_dock.setVisible(show)
        self.controls_dock._suppress_close_signal = False
        self.cfg["general"]["show_controls_dock"] = show
        save_config(self.cfg)

    # ------------------------------------------------------------------
    # Streaming, Watchdog & Shared Memory v2 (BGRA32)
    # ------------------------------------------------------------------
    def _parse_base_resolution(self, mode: str = "wifi") -> tuple[int, int]:
        raw = str(self.cfg["video"].get("base_resolution", "1920x1080"))
        try:
            w_s, h_s = raw.lower().split("x")
            w, h = int(w_s), int(h_s)
        except Exception:
            w, h = 1920, 1080
        # Strict Wi-Fi 1080p60 cap
        if mode == "wifi" and (w > 1920 or h > 1080):
            return 1920, 1080
        return w, h

    def _toggle_selected_stream(self) -> None:
        sid = self._selected_source_id()
        if not sid:
            return
        if sid in self._workers:
            self._stop_stream(sid)
        else:
            self._start_stream(sid)

    def _start_stream(self, sid: str) -> None:
        src = self._get_source(sid)
        if not src:
            return
        self._stop_stream(sid)
        self._source_status[sid] = "reconnecting"
        self.sources_panel.update_status(sid, "reconnecting")
        slot = self._frame_slots.setdefault(sid, LatestFrameSlot())
        slot.clear()
        self._last_rendered_seq = 0

        worker = MjpegStreamWorker(
            source_id=sid,
            source_config=src,
            frame_slot=slot,
            preferred_codec=str(src.get("video_format") or self.cfg["video"].get("codec", "H264")),
            bind_ip=str(self.cfg["advanced"].get("bind_ip", "Default")),
        )
        worker.status_changed.connect(self._on_worker_status)
        worker.phone_meta.connect(self._on_phone_meta)
        worker.log_message.connect(self._on_worker_log)
        self._workers[sid] = worker
        worker.start()

        if self.cfg["video"].get("low_cpu_headless", False):
            self.preview_off_btn.setChecked(True)
        self._update_toolbar_state()

    def _stop_stream(self, sid: str) -> None:
        worker = self._workers.pop(sid, None)
        if worker is not None:
            worker.request_stop()
            worker.wait(1500)
        slot = self._frame_slots.get(sid)
        if slot is not None:
            slot.clear()
        self._source_status[sid] = "disconnected"
        self._last_frame_time.pop(sid, None)
        self.sources_panel.update_status(sid, "disconnected")
        if sid == self._selected_source_id():
            self._last_frame_bgra = None
            self._rendered_fps = 0.0
            self.preview_canvas.set_standby("Disconnected", "Waiting for signal...")
            if not self._test_pattern_timer.isActive():
                self.shm_writer.set_standby()
        self._update_toolbar_state()

    def _shm_worker_loop(self) -> None:
        last_seq = 0
        last_sid = ""
        while not self._shm_stop_event.is_set():
            if self._test_pattern_timer.isActive():
                time.sleep(0.016)
                continue
            sid = self._selected_source_id()
            slot = self._frame_slots.get(sid)
            if slot is None:
                time.sleep(0.004)
                continue
            seq, frame_bgra, _w, _h, _fps, _ts = slot.snapshot()
            force = getattr(self, "_force_shm_refresh", False)
            if frame_bgra is None or (not force and seq == last_seq and sid == last_sid):
                time.sleep(0.002)
                continue
            self._force_shm_refresh = False
            last_seq = seq
            last_sid = sid

            src = self._get_source(sid)
            tw, th = self._parse_base_resolution(mode=str((src or {}).get("mode", "wifi")))
            try:
                # Fast path bypasses copy/math completely when no active filter or transform!
                out_frame = apply_filters_and_transform_bgra(frame_bgra, src)
                self.shm_writer.write_frame_bgra(
                    out_frame,
                    target_w=tw,
                    target_h=th,
                    flip_h=False,
                    flip_v=False,
                )
            except Exception:
                pass

    def _pump_latest_frame(self) -> None:
        sid = self._selected_source_id()
        slot = self._frame_slots.get(sid)
        if slot is None:
            return
        seq, frame_bgra, w, h, fps, ts = slot.snapshot()
        if frame_bgra is None or seq == self._last_rendered_seq:
            return
        self._last_rendered_seq = seq
        self._phone_frames_decoded += 1
        self._last_frame_time[sid] = ts
        self._last_frame_bgra = frame_bgra
        self._last_resolution = f"{w}x{h}"
        self._rendered_fps = fps

        src = self._get_source(sid)
        now = time.monotonic()

        # Skip GPU preview upload when hidden/minimized or Preview Off; cap preview ~30 fps while virtual cam runs full 60 fps
        if (
            src
            and src.get("visible", True)
            and self.cfg["general"].get("preview_enabled", True)
            and self.isVisible()
            and not self.isMinimized()
            and (now - self._last_preview_t) >= 0.030
        ):
            self._last_preview_t = now
            self.preview_canvas.set_source(src)
            self.preview_canvas.set_frame_bgra(frame_bgra)
            if self._projector and self._projector.isVisible():
                self._projector.push_frame(frame_bgra, src)
            if self._active_filters_dlg is not None:
                self._active_filters_dlg.push_frame(frame_bgra)
            if self._active_props_dlg is not None:
                self._active_props_dlg.push_frame(frame_bgra)

        if self._source_status.get(sid) != "connected":
            self._source_status[sid] = "connected"
            self.sources_panel.update_status(sid, "connected")
            self._update_toolbar_state()

    def _on_worker_status(self, sid: str, status: str, _detail: str) -> None:
        if status == "connected" and sid not in self._last_frame_time:
            return
        self._source_status[sid] = status
        self.sources_panel.update_status(sid, status)
        if sid == self._selected_source_id() and status == "disconnected":
            self._last_frame_bgra = None
            self._rendered_fps = 0.0
            self.preview_canvas.set_standby("Disconnected", "Waiting for signal...")
            if not self._test_pattern_timer.isActive():
                self.shm_writer.set_standby()
        if sid == self._selected_source_id():
            self._update_toolbar_state()

    def _on_worker_log(self, _sid: str, line: str) -> None:
        self._diag_logs.append(line)
        if len(self._diag_logs) > 400:
            self._diag_logs = self._diag_logs[-400:]

    def _tick_watchdog_and_meters(self) -> None:
        now = time.monotonic()
        sid = self._selected_source_id()
        if sid in self._last_frame_time and (now - self._last_frame_time[sid]) > WATCHDOG_UI_TIMEOUT_SEC:
            self._last_frame_time.pop(sid, None)
            self._source_status[sid] = "disconnected"
            self._rendered_fps = 0.0
            self._last_frame_bgra = None
            self.sources_panel.update_status(sid, "disconnected")
            self.preview_canvas.set_standby("Disconnected", "No frames for 2.5s")
            if not self._test_pattern_timer.isActive():
                self.shm_writer.set_standby()
            self._update_toolbar_state()

        # Audio mixer meter decay
        self.audio_mixer.tick_meters(self.cfg["audio"].get("decay_rate", "Medium"), {})

    def _tick_telemetry(self) -> None:
        cpu = self._measure_process_cpu_percent()
        self.telemetry_lbl.setText(f"CPU: {cpu:.1f}%, {self._rendered_fps:.0f} fps")
        # Same number, same moment, in both places
        if self._source_status.get(self._selected_source_id()) == "connected":
            self.source_status_lbl.setText(f"Connected • {self._last_resolution} • {self._rendered_fps:.0f} fps")
        ok, _ = get_driver_status()
        if ok:
            self.driver_badge_lbl.setText("Driver: PrismCam Video (Active)")
            self.driver_badge_lbl.setStyleSheet("color: #22C55E; padding-left: 8px; font-weight: 600;")
        else:
            self.driver_badge_lbl.setText("Driver: Missing (Click to Install)")
            self.driver_badge_lbl.setStyleSheet("color: #F59E0B; padding-left: 8px; font-weight: 600;")

    def _tick_usb_auto_connect(self) -> None:
        src = self._get_source(self._selected_source_id())
        if not src or src.get("mode") != "usb" or not src.get("usb_auto_connect", True):
            return
        if src["id"] in self._workers:
            return
        adb_path = resolve_adb_path()
        if not adb_path:
            return
        rc, out, _ = run_adb_command(adb_path, ["devices"], timeout=2.0)
        if rc == 0 and any(line.endswith("\tdevice") for line in out.splitlines()[1:]):
            self._start_stream(src["id"])

    def _set_test_pattern(self, enabled: bool) -> None:
        if enabled:
            self._test_pattern_tick = 0
            self._test_pattern_timer.start(33)
        else:
            self._test_pattern_timer.stop()
            if self._selected_source_id() not in self._last_frame_time:
                self.shm_writer.set_standby()

    def _tick_test_pattern(self) -> None:
        self._test_pattern_tick += 1
        tw, th = self._parse_base_resolution("wifi")
        pat = generate_test_pattern_bgra(tw, th, self._test_pattern_tick)
        self.shm_writer.write_frame_bgra(pat, target_w=tw, target_h=th)
        if self.cfg["general"].get("preview_enabled", True):
            self.preview_canvas.set_frame_bgra(pat)

    # ------------------------------------------------------------------
    # Miscellaneous UI Actions
    # ------------------------------------------------------------------
    def _on_visibility_toggled(self, sid: str, visible: bool) -> None:
        src = self._get_source(sid)
        if src:
            src["visible"] = visible
            save_config(self.cfg)
            if sid == self._selected_source_id() and not visible:
                self.preview_canvas.set_standby("Source Hidden", "Click Eye icon to show")

    def _on_lock_toggled(self, sid: str, locked: bool) -> None:
        src = self._get_source(sid)
        if src:
            src["locked"] = locked
            save_config(self.cfg)
            self.preview_canvas.update()

    def _on_audio_volume(self, sid: str, vol: int) -> None:
        src = self._get_source(sid)
        if src:
            src["audio_volume"] = vol
            save_config(self.cfg)

    def _on_audio_mute(self, sid: str, muted: bool) -> None:
        src = self._get_source(sid)
        if src:
            src["audio_muted"] = muted
            save_config(self.cfg)

    def _toggle_low_cpu_preview(self, off: bool) -> None:
        enabled = not off
        self.cfg["general"]["preview_enabled"] = enabled
        save_config(self.cfg)
        self.preview_canvas.set_preview_enabled(enabled)
        pal = get_theme_palette(self.cfg["general"].get("theme", "Prism Lime"))
        self.preview_off_btn.setIcon(load_svg_icon("visibility_off" if off else "visibility", pal["text"], 16))

    def _take_screenshot(self) -> None:
        folder = Path(self.cfg["general"].get("screenshots_dir") or ".")
        folder.mkdir(parents=True, exist_ok=True)
        out_path = folder / f"PrismCam_{datetime.now().strftime('%Y%m%d_%H%M%S')}.png"
        if self._last_frame_bgra is not None:
            h, w = self._last_frame_bgra.shape[:2]
            img = QImage(self._last_frame_bgra.data, w, h, w * 4, QImage.Format_ARGB32).copy()
        else:
            img = self.preview_canvas.grab_preview_image()
        img.save(str(out_path), "PNG")
        self.statusBar().showMessage(f"Saved screenshot: {out_path}", 3000)

    def _open_settings(self, tab_idx: int = 0) -> None:
        pal = get_theme_palette(self.cfg["general"].get("theme", "Prism Lime"))
        dlg = SettingsDialog(self.cfg, icon=self.app_icon, icon_color=pal["text"], initial_tab=tab_idx, parent=self)
        dlg.settings_applied.connect(self._on_settings_applied)
        dlg.exec()

    def _on_settings_applied(self, new_cfg: dict[str, Any]) -> None:
        old_fps = int(self.cfg.get("video", {}).get("target_fps", 60))
        self.cfg = new_cfg
        save_config(self.cfg)
        self._apply_theme_and_preferences()
        self._rebuild_hotkeys()
        new_fps = int(self.cfg.get("video", {}).get("target_fps", 60))
        if new_fps != old_fps:
            self._on_remote_control("fps", str(new_fps))

    def _open_diagnostics(self) -> None:
        def stats() -> dict[str, Any]:
            hb, active = self.shm_writer.read_reader_heartbeat()
            return {
                "decoded": self._phone_frames_decoded,
                "written": self.shm_writer.frames_written,
                "reader_heartbeat": hb,
                "reader_active": active,
            }

        dlg = DiagnosticsDialog(
            stats_provider=stats,
            on_toggle_test_pattern=self._set_test_pattern,
            initial_test_pattern=self._test_pattern_timer.isActive(),
            logs=self._diag_logs,
            icon=self.app_icon,
            parent=self,
        )
        dlg.exec()

    def _open_driver_installer(self) -> None:
        ok, msg = launch_driver_installer("Install_Driver.bat")
        QMessageBox.information(self, "Driver Installer", msg if ok else f"Could not launch:\n{msg}")

    def _show_about(self) -> None:
        QMessageBox.about(
            self,
            "About PrismCam Studio",
            "<b>PrismCam Studio v3.3</b><br>"
            "Zero-latency GPU virtual webcam suite.<br>"
            "Live Filters (Preview + Dialog + OBS) • Raw TCP_NODELAY H.264 • BGRA32 Shared Memory v2<br>"
            "DroidCam Client Compatible • Zero Watermarks.",
        )

    def _toggle_always_on_top(self, checked: bool) -> None:
        self.cfg["general"]["always_on_top"] = checked
        save_config(self.cfg)
        self.setWindowFlag(Qt.WindowStaysOnTopHint, checked)
        self.show()

    def _toggle_fullscreen(self, checked: bool) -> None:
        if checked:
            self.showFullScreen()
        else:
            self.showNormal()

    def _toggle_audio_mixer(self, show: bool) -> None:
        self.cfg["general"]["show_audio_mixer"] = show
        save_config(self.cfg)
        self.audio_mixer.setVisible(show)

    def _toggle_status_bar(self, show: bool) -> None:
        self.cfg["general"]["show_status_bar"] = show
        save_config(self.cfg)
        self.statusBar().setVisible(show)

    def _reset_ui(self) -> None:
        self.cfg["general"]["show_audio_mixer"] = True
        self.cfg["general"]["show_status_bar"] = True
        self.cfg["general"]["show_controls_dock"] = True
        self.act_show_mixer.setChecked(True)
        self.act_show_status.setChecked(True)
        self.act_show_controls_dock.setChecked(True)
        self.main_splitter.setSizes([520, 170])
        self.bottom_splitter.setSizes([310, 680])
        save_config(self.cfg)

    def _rebuild_hotkeys(self) -> None:
        for sc in self._shortcuts:
            sc.setParent(None)
            sc.deleteLater()
        self._shortcuts.clear()

        # Built-in studio shortcuts
        builtins = [
            ("Ctrl+E", lambda: self._handle_context_action("edit_transform", None)),
            ("Ctrl+R", lambda: self._handle_context_action("reset_transform", None)),
            ("Ctrl+F", lambda: self._handle_context_action("fit_screen", None)),
            ("Ctrl+S", lambda: self._handle_context_action("stretch_screen", None)),
            ("Ctrl+D", lambda: self._handle_context_action("center_screen", None)),
            ("Ctrl+Up", lambda: self._handle_context_action("move_up", None)),
            ("Ctrl+Down", lambda: self._handle_context_action("move_down", None)),
            ("Ctrl+Home", lambda: self._handle_context_action("move_top", None)),
            ("Ctrl+End", lambda: self._handle_context_action("move_bottom", None)),
        ]
        for seq, fn in builtins:
            sc = QShortcut(QKeySequence(seq), self)
            sc.activated.connect(fn)
            self._shortcuts.append(sc)

    def _restore_from_tray(self) -> None:
        self.showNormal()
        self.activateWindow()
        self.raise_()

    def closeEvent(self, event) -> None:  # noqa: N802
        if not self._quitting and self._tray is not None and self.cfg["general"].get("minimize_to_tray_always", False):
            event.ignore()
            self.hide()
            return
        self._cleanup_all()
        super().closeEvent(event)

    def _quit_app(self) -> None:
        self._quitting = True
        self._cleanup_all()
        QApplication.quit()

    def _cleanup_all(self) -> None:
        self._flush_save_config()
        self._shm_stop_event.set()
        self._frame_pump_timer.stop()
        self._test_pattern_timer.stop()
        self._watchdog_timer.stop()
        self._telemetry_timer.stop()
        self._usb_auto_timer.stop()
        for sid in list(self._workers.keys()):
            w = self._workers.pop(sid, None)
            if w:
                w.request_stop()
                w.wait(1200)
        if self._shm_thread.is_alive():
            self._shm_thread.join(timeout=1.0)
        self.shm_writer.close()
        if self._tray is not None:
            self._tray.hide()
