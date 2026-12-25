"""
Rock-solid native Python MJPEG stream worker (QThread).
Replaces cv2.VideoCapture completely to eliminate black video, endless reconnect loops,
and false "Connected" states.

Matches Android MjpegHttpServer.kt routes:
  - Primary: /video
  - Fallbacks: /stream, /mjpeg
  - Boundary: frame (multipart/x-mixed-replace; boundary=frame)
  - Status telemetry: /status (JSON)
"""

from __future__ import annotations

import http.client
import socket
import threading
import time
from typing import Any, Optional
from urllib.parse import urlparse

import cv2
import numpy as np
from PySide6.QtCore import QThread, Signal

from system_utils import setup_usb_forwarding

# Exact routes from android_app/.../engine/MjpegHttpServer.kt
FALLBACK_MJPEG_PATHS = ("/video", "/stream", "/mjpeg")
CONNECT_TIMEOUT_SEC = 4.0
READ_TIMEOUT_SEC = 3.0
WATCHDOG_TIMEOUT_SEC = 2.5
CHUNK_SIZE = 16384
MAX_BUFFER_BYTES = 2_500_000
BACKOFF_SCHEDULE = (1.0, 2.0, 4.0, 5.0)


def apply_video_transforms_and_filters(frame_bgr: np.ndarray, cfg: dict[str, Any]) -> np.ndarray:
    """Applies rotation, flip, zoom, brightness, contrast, and saturation cleanly."""
    rot = int(cfg.get("rotation_steps", 0)) % 4
    if rot == 1:
        frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_90_CLOCKWISE)
    elif rot == 2:
        frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_180)
    elif rot == 3:
        frame_bgr = cv2.rotate(frame_bgr, cv2.ROTATE_90_COUNTERCLOCKWISE)

    flip_h = bool(cfg.get("flip_h", False))
    flip_v = bool(cfg.get("flip_v", False))
    if flip_h and flip_v:
        frame_bgr = cv2.flip(frame_bgr, -1)
    elif flip_h:
        frame_bgr = cv2.flip(frame_bgr, 1)
    elif flip_v:
        frame_bgr = cv2.flip(frame_bgr, 0)

    # Digital zoom (100%..300%)
    zoom = int(cfg.get("zoom", 100))
    if zoom > 100:
        h, w = frame_bgr.shape[:2]
        factor = min(max(zoom / 100.0, 1.0), 3.0)
        crop_w = max(int(w / factor), 16)
        crop_h = max(int(h / factor), 16)
        x0 = (w - crop_w) // 2
        y0 = (h - crop_h) // 2
        cropped = frame_bgr[y0 : y0 + crop_h, x0 : x0 + crop_w]
        frame_bgr = cv2.resize(cropped, (w, h), interpolation=cv2.INTER_LINEAR)

    brightness = int(cfg.get("brightness", 0))
    contrast = int(cfg.get("contrast", 0))
    if brightness != 0 or contrast != 0:
        alpha = 1.0 + (contrast / 100.0)
        beta = float(brightness) * 1.2
        frame_bgr = cv2.convertScaleAbs(frame_bgr, alpha=alpha, beta=beta)

    saturation = int(cfg.get("saturation", 0))
    if saturation != 0:
        hsv = cv2.cvtColor(frame_bgr, cv2.COLOR_BGR2HSV).astype(np.float32)
        sat_scale = max(0.0, 1.0 + (saturation / 100.0))
        hsv[:, :, 1] = np.clip(hsv[:, :, 1] * sat_scale, 0.0, 255.0)
        frame_bgr = cv2.cvtColor(hsv.astype(np.uint8), cv2.COLOR_HSV2BGR)

    return frame_bgr


def parse_host_port_path(raw_target: str, raw_port: int) -> tuple[str, int, str]:
    target = raw_target.strip()
    if target.startswith(("http://", "https://")):
        parsed = urlparse(target)
        host = parsed.hostname or "127.0.0.1"
        port = parsed.port or raw_port or 4747
        path = parsed.path if parsed.path and parsed.path != "/" else "/video"
        return host, port, path

    if ":" in target:
        parts = target.rsplit(":", 1)
        host = parts[0].strip()
        try:
            port = int(parts[1].strip())
        except ValueError:
            port = raw_port or 4747
    else:
        host = target
        port = raw_port or 4747
    return host, port, "/video"


def _create_persistent_connection(host: str, port: int, bind_ip: Optional[str]) -> http.client.HTTPConnection:
    source_addr = (bind_ip, 0) if (bind_ip and bind_ip != "Default") else None
    conn = http.client.HTTPConnection(
        host=host,
        port=port,
        timeout=CONNECT_TIMEOUT_SEC,
        source_address=source_addr,
    )
    conn.connect()
    sock = conn.sock
    if sock is not None:
        sock.settimeout(READ_TIMEOUT_SEC)
        try:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
        except OSError:
            pass
        try:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass
        try:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 256 * 1024)
        except OSError:
            pass
    return conn


class MjpegStreamWorker(QThread):
    """
    One dedicated QThread per active stream source.
    Emits strict true connection state based ONLY on actual decoded JPEG frames.
    """

    # (source_id, frame_bgr, width, height, fps, bitrate_mbps)
    frame_ready = Signal(str, object, int, int, float, float)
    # (source_id, state: "connected" | "reconnecting" | "disconnected", detail_message)
    status_changed = Signal(str, str, str)
    # (source_id, log_line)
    log_message = Signal(str, str)

    def __init__(
        self,
        source_id: str,
        source_config: dict[str, Any],
        bind_ip: str = "Default",
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.source_id = source_id
        self._stop_event = threading.Event()
        self._cfg_lock = threading.Lock()
        self._cfg = dict(source_config)
        self._bind_ip = bind_ip
        self._conn_lock = threading.Lock()
        self._active_conn: Optional[http.client.HTTPConnection] = None

    def update_config(self, source_config: dict[str, Any]) -> None:
        with self._cfg_lock:
            self._cfg = dict(source_config)

    def get_config_copy(self) -> dict[str, Any]:
        with self._cfg_lock:
            return dict(self._cfg)

    def request_stop(self) -> None:
        self._stop_event.set()
        self._close_active_socket()

    def _set_active_conn(self, conn: Optional[http.client.HTTPConnection]) -> None:
        with self._conn_lock:
            self._active_conn = conn

    def _close_active_socket(self) -> None:
        with self._conn_lock:
            conn = self._active_conn
            self._active_conn = None
        if conn is not None:
            try:
                if conn.sock is not None:
                    try:
                        conn.sock.shutdown(socket.SHUT_RDWR)
                    except OSError:
                        pass
                conn.close()
            except Exception:
                pass

    def _emit_log(self, msg: str) -> None:
        stamp = time.strftime("%H:%M:%S")
        self.log_message.emit(self.source_id, f"[{stamp}] {msg}")

    def _attempt_stream(self, host: str, port: int, preferred_path: str) -> tuple[bool, str]:
        """Tries preferred route then fallback routes. Returns (had_valid_frame, reason)."""
        paths = [preferred_path] + [p for p in FALLBACK_MJPEG_PATHS if p != preferred_path]

        for path in paths:
            if self._stop_event.is_set():
                return False, "Stopped by user"

            conn: Optional[http.client.HTTPConnection] = None
            try:
                self._emit_log(f"Connecting to http://{host}:{port}{path} ...")
                conn = _create_persistent_connection(host, port, self._bind_ip)
                self._set_active_conn(conn)

                conn.request(
                    "GET",
                    path,
                    headers={
                        "Host": f"{host}:{port}",
                        "User-Agent": "PrismCam-Client/3.0",
                        "Cache-Control": "no-cache",
                        "Connection": "keep-alive",
                    },
                )
                resp = conn.getresponse()
                content_type = resp.getheader("Content-Type", "")
                self._emit_log(f"HTTP {resp.status} {resp.reason} | Content-Type: {content_type or 'none'}")

                if resp.status == 404:
                    self._close_active_socket()
                    continue
                if resp.status != 200:
                    reason = f"HTTP {resp.status} {resp.reason}"
                    self._close_active_socket()
                    return False, reason

                if "text/html" in content_type.lower():
                    self._emit_log(f"Route {path} returned HTML instead of MJPEG, trying next route.")
                    self._close_active_socket()
                    continue

                return self._read_mjpeg_stream(resp, host, port, path)
            except (socket.timeout, TimeoutError):
                self._emit_log(f"Timeout on http://{host}:{port}{path}")
                self._close_active_socket()
                return False, "Connection timed out"
            except OSError as exc:
                self._emit_log(f"Socket error on http://{host}:{port}{path}: {exc}")
                self._close_active_socket()
                return False, str(exc)
            except Exception as exc:
                self._emit_log(f"Stream error on http://{host}:{port}{path}: {exc}")
                self._close_active_socket()
                return False, str(exc)
            finally:
                if conn is not None:
                    self._close_active_socket()

        return False, "No valid MJPEG endpoint found (/video, /stream, /mjpeg)"

    def _read_mjpeg_stream(
        self,
        resp: http.client.HTTPResponse,
        host: str,
        port: int,
        path: str,
    ) -> tuple[bool, str]:
        buffer = bytearray()
        is_connected_emitted = False
        last_valid_frame_time = time.monotonic()
        win_start = time.monotonic()
        win_frames = 0
        win_bytes = 0
        current_fps = 0.0
        current_mbps = 0.0
        decoded_any = False

        while not self._stop_event.is_set():
            # Strict watchdog: disconnect immediately if no valid JPEG decoded for 2.5s
            if (time.monotonic() - last_valid_frame_time) > WATCHDOG_TIMEOUT_SEC:
                reason = "No video frames for 2.5s (camera paused or stalled)"
                self._emit_log(f"Watchdog triggered on {path}: {reason}")
                return decoded_any, reason

            try:
                chunk = resp.read1(CHUNK_SIZE) if hasattr(resp, "read1") else resp.read(CHUNK_SIZE)
            except (socket.timeout, TimeoutError):
                if (time.monotonic() - last_valid_frame_time) > WATCHDOG_TIMEOUT_SEC:
                    self._emit_log("Read timeout exceeded watchdog — disconnecting.")
                    return decoded_any, "Stream timed out"
                continue
            except OSError as exc:
                self._emit_log(f"Connection reset: {exc}")
                return decoded_any, f"Connection reset: {exc}"

            if not chunk:
                self._emit_log(f"Server closed stream (EOF) on http://{host}:{port}{path}")
                return decoded_any, "Server closed stream (EOF)"

            buffer.extend(chunk)
            win_bytes += len(chunk)

            # Extract the LATEST complete JPEG frame to minimize glass-to-glass latency
            end = buffer.rfind(b"\xff\xd9")
            if end == -1:
                if len(buffer) > MAX_BUFFER_BYTES:
                    self._emit_log("Cleared oversized MJPEG buffer (>2.5 MB without EOI)")
                    buffer.clear()
                continue

            start = buffer.rfind(b"\xff\xd8", 0, end)
            if start == -1:
                del buffer[: end + 2]
                continue

            jpg_bytes = bytes(buffer[start : end + 2])
            del buffer[: end + 2]

            if len(jpg_bytes) < 128:
                continue

            np_arr = np.frombuffer(jpg_bytes, dtype=np.uint8)
            frame_bgr = cv2.imdecode(np_arr, cv2.IMREAD_COLOR)
            if frame_bgr is None or frame_bgr.size == 0:
                self._emit_log("Skipped corrupt JPEG frame (imdecode returned None)")
                continue

            now = time.monotonic()
            last_valid_frame_time = now
            decoded_any = True
            win_frames += 1

            elapsed = now - win_start
            if elapsed >= 0.5:
                current_fps = win_frames / elapsed
                current_mbps = (win_bytes * 8.0) / (elapsed * 1_000_000.0)
                win_start = now
                win_frames = 0
                win_bytes = 0

            cfg = self.get_config_copy()
            processed = apply_video_transforms_and_filters(frame_bgr, cfg)
            h, w = processed.shape[:2]

            if not is_connected_emitted:
                is_connected_emitted = True
                self._emit_log(f"LIVE: Receiving {w}x{h} MJPEG from http://{host}:{port}{path}")
                self.status_changed.emit(self.source_id, "connected", f"{w}x{h}")

            self.frame_ready.emit(self.source_id, processed, w, h, current_fps, current_mbps)

        return decoded_any, "Stopped"

    def run(self) -> None:
        backoff_idx = 0

        while not self._stop_event.is_set():
            cfg = self.get_config_copy()
            mode = str(cfg.get("mode", "wifi")).lower()
            try:
                port = int(cfg.get("port", 4747))
            except (TypeError, ValueError):
                port = 4747

            if mode == "usb":
                self.status_changed.emit(self.source_id, "reconnecting", "Checking USB ADB...")
                ok, usb_msg = setup_usb_forwarding(port)
                self._emit_log(usb_msg)
                if not ok:
                    self.status_changed.emit(self.source_id, "disconnected", usb_msg)
                    wait_s = BACKOFF_SCHEDULE[min(backoff_idx, len(BACKOFF_SCHEDULE) - 1)]
                    backoff_idx += 1
                    if self._stop_event.wait(wait_s):
                        break
                    continue
                host, target_port, path = "127.0.0.1", port, "/video"
            else:
                raw_ip = str(cfg.get("ip", "")).strip()
                if not raw_ip:
                    self.status_changed.emit(self.source_id, "disconnected", "Missing IP address")
                    break
                host, target_port, path = parse_host_port_path(raw_ip, port)

            self.status_changed.emit(self.source_id, "reconnecting", f"Connecting to {host}:{target_port}...")
            had_frame, reason = self._attempt_stream(host, target_port, path)

            if self._stop_event.is_set():
                break

            # Immediately drop to Disconnected when stream breaks or watchdog trips
            self.status_changed.emit(self.source_id, "disconnected", reason)

            if had_frame:
                backoff_idx = 0
            wait_s = BACKOFF_SCHEDULE[min(backoff_idx, len(BACKOFF_SCHEDULE) - 1)]
            backoff_idx += 1
            self._emit_log(f"Retrying in {wait_s:.0f}s ({reason})")
            if self._stop_event.wait(wait_s):
                break

        self._close_active_socket()
        self.status_changed.emit(self.source_id, "disconnected", "Stopped")
