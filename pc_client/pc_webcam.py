"""
PrismCam PC Virtual Webcam Receiver
Ultra-low-latency MJPEG-to-Virtual-Camera client matching the PrismCam dark Bento UI.
"""

from __future__ import annotations

import threading
import time
import urllib.error
import urllib.request
from typing import Optional

import customtkinter as ctk
import cv2
import numpy as np
from PIL import Image

try:
    import pyvirtualcam
except ImportError:  # pragma: no cover - optional runtime check for clear UX error
    pyvirtualcam = None  # type: ignore[assignment]

# Flagship PrismCam Dark Bento Design System
BG_OBSIDIAN = "#0B0D0C"
SURFACE_BENTO = "#161918"
SURFACE_ELEVATED = "#1F2422"
BORDER_SUBTLE = "#262B29"
LIME_ACCENT = "#A3E635"
LIME_HOVER = "#8FD124"
LIVE_RED = "#EF4444"
LIVE_RED_HOVER = "#DC2626"
TEXT_PRIMARY = "#F8FAFC"
TEXT_SECONDARY = "#94A3B8"


def normalize_stream_url(raw_ip: str, raw_port: str) -> str:
    """Builds a valid MJPEG /video URL from a bare IP, host:port, or full URL."""
    target = raw_ip.strip()
    if not target:
        return ""
    if target.startswith(("http://", "https://")):
        if target.rstrip("/").endswith(("/video", "/stream", "/mjpeg")):
            return target
        return target.rstrip("/") + "/video"

    port = raw_port.strip() or "4747"
    if ":" in target:
        return f"http://{target.rstrip('/')}/video"
    return f"http://{target}:{port}/video"


class MjpegStreamWorker:
    """Reads an MJPEG stream with minimal buffering and pushes frames to pyvirtualcam."""

    def __init__(self) -> None:
        self._stop_event = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._lock = threading.Lock()

        self.latest_preview_frame: Optional[np.ndarray] = None
        self.fps: float = 0.0
        self.bitrate_mbps: float = 0.0
        self.frame_resolution: str = "--"
        self.status_text: str = "STANDBY"
        self.virtual_cam_active: bool = False
        self.virtual_cam_name: str = "Not active"
        self.is_connected: bool = False

        # Live video transform controls
        self.flip_h: bool = False
        self.flip_v: bool = False
        self.rotation_steps: int = 0  # 0, 1 (90), 2 (180), 3 (270)
        self.enable_preview: bool = True

    def start(self, stream_url: str) -> None:
        self.stop()
        self._stop_event.clear()
        self._thread = threading.Thread(
            target=self._run,
            args=(stream_url,),
            daemon=True,
        )
        self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._thread is not None and self._thread.is_alive():
            self._thread.join(timeout=2.0)
        self._thread = None
        with self._lock:
            self.is_connected = False
            self.virtual_cam_active = False
            self.fps = 0.0
            self.bitrate_mbps = 0.0
            self.status_text = "STANDBY"

    def rotate_90(self) -> int:
        self.rotation_steps = (self.rotation_steps + 1) % 4
        return self.rotation_steps * 90

    def get_snapshot(self) -> dict:
        with self._lock:
            frame = self.latest_preview_frame.copy() if self.latest_preview_frame is not None else None
            return {
                "frame": frame,
                "fps": self.fps,
                "bitrate_mbps": self.bitrate_mbps,
                "resolution": self.frame_resolution,
                "status": self.status_text,
                "connected": self.is_connected,
                "vcam_active": self.virtual_cam_active,
                "vcam_name": self.virtual_cam_name,
            }

    def _apply_transforms(self, frame_bgr: np.ndarray) -> np.ndarray:
        if self.rotation_steps == 1:
            frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_90_CLOCKWISE)
        elif self.rotation_steps == 2:
            frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_180)
        elif self.rotation_steps == 3:
            frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_90_COUNTERCLOCKWISE)

        if self.flip_h and self.flip_v:
            frame_bgr = cv2.flip(frame_bgr, -1)
        elif self.flip_h:
            frame_bgr = cv2.flip(frame_bgr, 1)
        elif self.flip_v:
            frame_bgr = cv2.flip(frame_bgr, 0)
        return frame_bgr

    def _open_virtual_cam(self, width: int, height: int):
        if pyvirtualcam is None:
            return None, "Install pyvirtualcam + OBS Studio"
        try:
            cam = pyvirtualcam.Camera(
                width=width,
                height=height,
                fps=30,
                fmt=pyvirtualcam.PixelFormat.RGB,
                print_fps=False,
            )
            return cam, cam.device
        except Exception as exc:
            return None, f"Virtual Cam unavailable ({exc})"

    def _run(self, stream_url: str) -> None:
        vcam = None
        vcam_size = (0, 0)

        while not self._stop_event.is_set():
            with self._lock:
                self.status_text = "CONNECTING..."
                self.is_connected = False

            try:
                req = urllib.request.Request(
                    stream_url,
                    headers={"User-Agent": "PrismCam-PC/1.0", "Cache-Control": "no-cache"},
                )
                with urllib.request.urlopen(req, timeout=6.0) as response:
                    with self._lock:
                        self.is_connected = True
                        self.status_text = "LIVE"

                    buffer = bytearray()
                    window_start = time.monotonic()
                    window_frames = 0
                    window_bytes = 0

                    while not self._stop_event.is_set():
                        chunk = response.read(16384)
                        if not chunk:
                            break
                        buffer.extend(chunk)
                        window_bytes += len(chunk)

                        # Keep only the newest complete JPEG frame for ultra-low latency
                        end = buffer.rfind(b"\xff\xd9")
                        if end == -1:
                            if len(buffer) > 2_000_000:
                                buffer.clear()
                            continue

                        start = buffer.rfind(b"\xff\xd8", 0, end)
                        if start == -1:
                            del buffer[: end + 2]
                            continue

                        jpeg_bytes = bytes(buffer[start : end + 2])
                        del buffer[: end + 2]

                        np_data = np.frombuffer(jpeg_bytes, dtype=np.uint8)
                        frame_bgr = cv2.imdecode(np_data, cv2.IMREAD_COLOR)
                        if frame_bgr is None:
                            continue

                        frame_bgr = self._apply_transforms(frame_bgr)
                        h, w = frame_bgr.shape[:2]

                        # Re-open virtual camera only when frame dimensions change
                        if vcam is None or vcam_size != (w, h):
                            if vcam is not None:
                                try:
                                    vcam.close()
                                except Exception:
                                    pass
                                vcam = None
                            vcam, vcam_info = self._open_virtual_cam(w, h)
                            vcam_size = (w, h) if vcam is not None else (0, 0)
                            with self._lock:
                                self.virtual_cam_active = vcam is not None
                                self.virtual_cam_name = vcam_info

                        frame_rgb = cv2.cvtColor(frame_bgr, cv2.COLOR_BGR2RGB)
                        if vcam is not None:
                            try:
                                if (frame_rgb.shape[1], frame_rgb.shape[0]) != vcam_size:
                                    resized = cv2.resize(frame_rgb, vcam_size)
                                    vcam.send(resized)
                                else:
                                    vcam.send(frame_rgb)
                            except Exception:
                                try:
                                    vcam.close()
                                except Exception:
                                    pass
                                vcam = None
                                with self._lock:
                                    self.virtual_cam_active = False
                                    self.virtual_cam_name = "Stream reset"

                        window_frames += 1
                        now = time.monotonic()
                        elapsed = now - window_start
                        if elapsed >= 0.5:
                            calc_fps = window_frames / elapsed
                            calc_mbps = (window_bytes * 8.0) / (elapsed * 1_000_000.0)
                            window_start = now
                            window_frames = 0
                            window_bytes = 0
                            with self._lock:
                                self.fps = calc_fps
                                self.bitrate_mbps = calc_mbps

                        with self._lock:
                            self.frame_resolution = f"{w}x{h}"
                            if self.enable_preview:
                                self.latest_preview_frame = frame_rgb
                            else:
                                self.latest_preview_frame = None

            except (urllib.error.URLError, TimeoutError, OSError):
                with self._lock:
                    self.is_connected = False
                    self.fps = 0.0
                    self.bitrate_mbps = 0.0
                    self.status_text = "RECONNECTING..."
                if not self._stop_event.wait(1.5):
                    continue
            except Exception as exc:
                with self._lock:
                    self.is_connected = False
                    self.status_text = f"ERROR: {exc}"
                if not self._stop_event.wait(2.0):
                    continue

        if vcam is not None:
            try:
                vcam.close()
            except Exception:
                pass


class PrismCamApp(ctk.CTk):
    """Dark Bento desktop GUI for PrismCam virtual webcam routing."""

    def __init__(self) -> None:
        super().__init__()
        ctk.set_appearance_mode("dark")
        ctk.set_default_color_theme("dark-blue")

        self.title("PrismCam • Virtual Webcam Receiver")
        self.geometry("860x660")
        self.minsize(740, 560)
        self.configure(fg_color=BG_OBSIDIAN)

        self.worker = MjpegStreamWorker()
        self._streaming = False
        self._preview_ctk_image: Optional[ctk.CTkImage] = None

        self._build_ui()
        self.protocol("WM_DELETE_WINDOW", self._on_close)
        self._ui_loop()

    def _build_ui(self) -> None:
        self.grid_columnconfigure(0, weight=1)
        self.grid_rowconfigure(1, weight=1)

        # Header Pill Card
        header = ctk.CTkFrame(
            self,
            fg_color=SURFACE_BENTO,
            border_color=BORDER_SUBTLE,
            border_width=1,
            corner_radius=20,
        )
        header.grid(row=0, column=0, sticky="ew", padx=18, pady=(16, 10))
        header.grid_columnconfigure(1, weight=1)

        brand_frame = ctk.CTkFrame(header, fg_color="transparent")
        brand_frame.grid(row=0, column=0, sticky="w", padx=18, pady=12)

        self.status_dot = ctk.CTkLabel(
            brand_frame,
            text="●",
            font=ctk.CTkFont(size=14, weight="bold"),
            text_color=TEXT_SECONDARY,
        )
        self.status_dot.pack(side="left", padx=(0, 8))

        ctk.CTkLabel(
            brand_frame,
            text="PrismCam Studio",
            font=ctk.CTkFont(size=18, weight="bold"),
            text_color=TEXT_PRIMARY,
        ).pack(side="left")

        self.status_pill = ctk.CTkLabel(
            header,
            text="STANDBY  •  0.0 FPS  •  0.0 Mbps",
            font=ctk.CTkFont(size=12, weight="bold"),
            text_color=TEXT_SECONDARY,
            fg_color=SURFACE_ELEVATED,
            corner_radius=12,
            padx=14,
            pady=6,
        )
        self.status_pill.grid(row=0, column=2, sticky="e", padx=18, pady=12)

        # Live Preview Stage (Bento Card)
        stage_card = ctk.CTkFrame(
            self,
            fg_color=SURFACE_BENTO,
            border_color=BORDER_SUBTLE,
            border_width=1,
            corner_radius=24,
        )
        stage_card.grid(row=1, column=0, sticky="nsew", padx=18, pady=6)
        stage_card.grid_columnconfigure(0, weight=1)
        stage_card.grid_rowconfigure(0, weight=1)

        self.preview_label = ctk.CTkLabel(
            stage_card,
            text="Enter your phone IP below and click Connect\nto start feeding OBS Virtual Camera (Zoom / Meet / Discord)",
            font=ctk.CTkFont(size=13),
            text_color=TEXT_SECONDARY,
            fg_color="#070808",
            corner_radius=18,
        )
        self.preview_label.grid(row=0, column=0, sticky="nsew", padx=12, pady=12)

        # Bottom Controls Bento Grid
        controls = ctk.CTkFrame(
            self,
            fg_color=SURFACE_BENTO,
            border_color=BORDER_SUBTLE,
            border_width=1,
            corner_radius=24,
        )
        controls.grid(row=2, column=0, sticky="ew", padx=18, pady=(6, 16))
        controls.grid_columnconfigure(0, weight=3)
        controls.grid_columnconfigure(1, weight=1)
        controls.grid_columnconfigure(2, weight=0)
        controls.grid_columnconfigure(3, weight=0)

        # Row 0: Connection Inputs
        self.ip_entry = ctk.CTkEntry(
            controls,
            placeholder_text="Phone IP (e.g. 192.168.1.42)",
            height=42,
            corner_radius=14,
            fg_color=BG_OBSIDIAN,
            border_color=BORDER_SUBTLE,
            text_color=TEXT_PRIMARY,
            placeholder_text_color=TEXT_SECONDARY,
            font=ctk.CTkFont(size=13),
        )
        self.ip_entry.grid(row=0, column=0, sticky="ew", padx=(16, 8), pady=(16, 10))
        self.ip_entry.bind("<Return>", lambda _e: self._toggle_connection())

        self.port_entry = ctk.CTkEntry(
            controls,
            placeholder_text="4747",
            height=42,
            corner_radius=14,
            fg_color=BG_OBSIDIAN,
            border_color=BORDER_SUBTLE,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=13),
        )
        self.port_entry.insert(0, "4747")
        self.port_entry.grid(row=0, column=1, sticky="ew", padx=4, pady=(16, 10))

        self.usb_btn = ctk.CTkButton(
            controls,
            text="USB",
            width=66,
            height=42,
            corner_radius=14,
            fg_color=SURFACE_ELEVATED,
            hover_color="#2A312E",
            border_width=1,
            border_color=BORDER_SUBTLE,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=12, weight="bold"),
            command=self._fill_usb_adb,
        )
        self.usb_btn.grid(row=0, column=2, padx=4, pady=(16, 10))

        self.connect_btn = ctk.CTkButton(
            controls,
            text="Connect",
            width=136,
            height=42,
            corner_radius=14,
            fg_color=LIME_ACCENT,
            hover_color=LIME_HOVER,
            text_color=BG_OBSIDIAN,
            font=ctk.CTkFont(size=13, weight="bold"),
            command=self._toggle_connection,
        )
        self.connect_btn.grid(row=0, column=3, padx=(4, 16), pady=(16, 10))

        # Row 1: Video Transforms & Telemetry
        toggles_row = ctk.CTkFrame(controls, fg_color="transparent")
        toggles_row.grid(row=1, column=0, columnspan=4, sticky="ew", padx=16, pady=(0, 14))

        self.flip_h_var = ctk.BooleanVar(value=False)
        self.flip_v_var = ctk.BooleanVar(value=False)
        self.preview_var = ctk.BooleanVar(value=True)

        ctk.CTkSwitch(
            toggles_row,
            text="Flip H",
            variable=self.flip_h_var,
            progress_color=LIME_ACCENT,
            button_color=TEXT_PRIMARY,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=12),
            command=self._sync_transforms,
        ).pack(side="left", padx=(0, 14))

        ctk.CTkSwitch(
            toggles_row,
            text="Flip V",
            variable=self.flip_v_var,
            progress_color=LIME_ACCENT,
            button_color=TEXT_PRIMARY,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=12),
            command=self._sync_transforms,
        ).pack(side="left", padx=(0, 14))

        self.rotate_btn = ctk.CTkButton(
            toggles_row,
            text="Rotate 0°",
            width=96,
            height=32,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#2A312E",
            border_width=1,
            border_color=BORDER_SUBTLE,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=12, weight="bold"),
            command=self._rotate_video,
        )
        self.rotate_btn.pack(side="left", padx=(0, 16))

        ctk.CTkSwitch(
            toggles_row,
            text="Preview",
            variable=self.preview_var,
            progress_color=LIME_ACCENT,
            button_color=TEXT_PRIMARY,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(size=12),
            command=self._sync_transforms,
        ).pack(side="left")

        self.vcam_label = ctk.CTkLabel(
            toggles_row,
            text="Virtual Cam: Idle",
            font=ctk.CTkFont(size=12),
            text_color=TEXT_SECONDARY,
        )
        self.vcam_label.pack(side="right")

    def _fill_usb_adb(self) -> None:
        self.ip_entry.delete(0, "end")
        self.ip_entry.insert(0, "127.0.0.1")
        if not self.port_entry.get().strip():
            self.port_entry.insert(0, "4747")

    def _sync_transforms(self) -> None:
        self.worker.flip_h = self.flip_h_var.get()
        self.worker.flip_v = self.flip_v_var.get()
        self.worker.enable_preview = self.preview_var.get()
        if not self.worker.enable_preview:
            self.preview_label.configure(
                image=None,
                text="Preview paused (virtual camera output remains active)",
            )

    def _rotate_video(self) -> None:
        angle = self.worker.rotate_90()
        self.rotate_btn.configure(text=f"Rotate {angle}°")

    def _toggle_connection(self) -> None:
        if self._streaming:
            self.worker.stop()
            self._streaming = False
            self.connect_btn.configure(
                text="Connect",
                fg_color=LIME_ACCENT,
                hover_color=LIME_HOVER,
                text_color=BG_OBSIDIAN,
            )
            self.preview_label.configure(
                image=None,
                text="Disconnected. Click Connect to resume streaming.",
            )
            self.vcam_label.configure(text="Virtual Cam: Idle", text_color=TEXT_SECONDARY)
            return

        url = normalize_stream_url(self.ip_entry.get(), self.port_entry.get())
        if not url:
            self.status_pill.configure(text="ENTER PHONE IP ADDRESS", text_color=LIVE_RED)
            return

        self._sync_transforms()
        self.worker.start(url)
        self._streaming = True
        self.connect_btn.configure(
            text="Disconnect",
            fg_color=LIVE_RED,
            hover_color=LIVE_RED_HOVER,
            text_color=TEXT_PRIMARY,
        )

    def _ui_loop(self) -> None:
        snap = self.worker.get_snapshot()

        if self._streaming:
            color = LIME_ACCENT if snap["connected"] else LIVE_RED
            self.status_dot.configure(text_color=color)
            self.status_pill.configure(
                text=f"{snap['status']}  •  {snap['resolution']}  •  {snap['fps']:.1f} FPS  •  {snap['bitrate_mbps']:.1f} Mbps",
                text_color=color,
            )
            vcam_color = LIME_ACCENT if snap["vcam_active"] else TEXT_SECONDARY
            self.vcam_label.configure(
                text=f"Virtual Cam: {snap['vcam_name']}",
                text_color=vcam_color,
            )
        else:
            self.status_dot.configure(text_color=TEXT_SECONDARY)
            self.status_pill.configure(
                text="STANDBY  •  0.0 FPS  •  0.0 Mbps",
                text_color=TEXT_SECONDARY,
            )

        frame_rgb = snap["frame"]
        if self._streaming and self.worker.enable_preview and frame_rgb is not None:
            box_w = max(self.preview_label.winfo_width() - 8, 320)
            box_h = max(self.preview_label.winfo_height() - 8, 180)
            h, w = frame_rgb.shape[:2]
            scale = min(box_w / max(w, 1), box_h / max(h, 1))
            disp_w = max(int(w * scale), 1)
            disp_h = max(int(h * scale), 1)

            pil_img = Image.fromarray(frame_rgb)
            self._preview_ctk_image = ctk.CTkImage(
                light_image=pil_img,
                dark_image=pil_img,
                size=(disp_w, disp_h),
            )
            self.preview_label.configure(image=self._preview_ctk_image, text="")

        self.after(33, self._ui_loop)

    def _on_close(self) -> None:
        self.worker.stop()
        self.destroy()


def main() -> None:
    app = PrismCamApp()
    app.mainloop()


if __name__ == "__main__":
    main()
