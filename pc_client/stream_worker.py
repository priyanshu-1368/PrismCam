"""
Dual-codec ultra-low-latency stream worker (QThread) for PrismCam v2.5:
  - H.264 mode via PyAV (av) with fflags=nobuffer, flags=low_delay, probesize=32768, analyzeduration=0
  - MJPEG mode via persistent native HTTP socket (SO_KEEPALIVE, TCP_NODELAY, stale-buffer flush)
  - Auto-detection via /status JSON endpoint on Android server (port 4747)
  - Strict 2.5s true-frame watchdog & smart exponential backoff (1s -> 2s -> 4s -> 5s)
"""

from __future__ import annotations

import http.client
import json
import socket
import threading
import time
from typing import Any, Optional
from urllib.parse import urlparse

import cv2
import numpy as np
from PySide6.QtCore import QThread, Signal

from system_utils import setup_usb_forwarding

try:
    import av  # PyAV for ultra-low-CPU H.264 hardware/fast decoding
except ImportError:  # pragma: no cover
    av = None  # type: ignore[assignment]

FALLBACK_MJPEG_PATHS = ("/video", "/stream", "/mjpeg")
CONNECT_TIMEOUT_SEC = 4.0
READ_TIMEOUT_SEC = 3.0
WATCHDOG_TIMEOUT_SEC = 2.5
CHUNK_SIZE = 16384
MAX_BUFFER_BYTES = 2_500_000
BACKOFF_SCHEDULE = (1.0, 2.0, 4.0, 5.0)


def apply_video_transforms_and_filters(frame_bgr: np.ndarray, cfg: dict[str, Any]) -> np.ndarray:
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

    zoom = int(cfg.get("zoom", 100))
    if zoom > 100:
        h, w = frame_bgr.shape[:2]
        factor = min(max(zoom / 100.0, 1.0), 3.0)
        cw = max(int(w / factor), 16)
        ch = max(int(h / factor), 16)
        x0 = (w - cw) // 2
        y0 = (h - ch) // 2
        frame_bgr = cv2.resize(frame_bgr[y0 : y0 + ch, x0 : x0 + cw], (w, h), interpolation=cv2.INTER_LINEAR)

    brightness = int(cfg.get("brightness", 0))
    contrast = int(cfg.get("contrast", 0))
    if brightness != 0 or contrast != 0:
        frame_bgr = cv2.convertScaleAbs(frame_bgr, alpha=1.0 + (contrast / 100.0), beta=float(brightness) * 1.2)

    saturation = int(cfg.get("saturation", 0))
    if saturation != 0:
        hsv = cv2.cvtColor(frame_bgr, cv2.COLOR_BGR2HSV).astype(np.float32)
        hsv[:, :, 1] = np.clip(hsv[:, :, 1] * max(0.0, 1.0 + (saturation / 100.0)), 0.0, 255.0)
        frame_bgr = cv2.cvtColor(hsv.astype(np.uint8), cv2.COLOR_HSV2BGR)

    return frame_bgr


def parse_host_port(raw_target: str, raw_port: int) -> tuple[str, int]:
    target = raw_target.strip()
    if target.startswith(("http://", "https://")):
        parsed = urlparse(target)
        return parsed.hostname or "127.0.0.1", parsed.port or raw_port or 4747
    if ":" in target:
        parts = target.rsplit(":", 1)
        try:
            return parts[0].strip(), int(parts[1].strip())
        except ValueError:
            return parts[0].strip(), raw_port or 4747
    return target, raw_port or 4747


def _probe_phone_codec(host: str, port: int, bind_ip: Optional[str]) -> Optional[str]:
    source_addr = (bind_ip, 0) if (bind_ip and bind_ip != "Default") else None
    conn: Optional[http.client.HTTPConnection] = None
    try:
        conn = http.client.HTTPConnection(host, port, timeout=2.0, source_address=source_addr)
        conn.request("GET", "/status", headers={"Cache-Control": "no-cache"})
        resp = conn.getresponse()
        if resp.status == 200:
            data = json.loads(resp.read().decode("utf-8", errors="ignore"))
            codec = str(data.get("codec", "")).upper()
            if codec in ("H264", "MJPEG"):
                return codec
    except Exception:
        pass
    finally:
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
    return None


def _create_persistent_connection(host: str, port: int, bind_ip: Optional[str]) -> http.client.HTTPConnection:
    source_addr = (bind_ip, 0) if (bind_ip and bind_ip != "Default") else None
    conn = http.client.HTTPConnection(host=host, port=port, timeout=CONNECT_TIMEOUT_SEC, source_address=source_addr)
    conn.connect()
    sock = conn.sock
    if sock is not None:
        sock.settimeout(READ_TIMEOUT_SEC)
        try:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 256 * 1024)
        except OSError:
            pass
    return conn


class MjpegStreamWorker(QThread):
    frame_ready = Signal(str, object, int, int, float, float)
    status_changed = Signal(str, str, str)
    log_message = Signal(str, str)

    def __init__(
        self,
        source_id: str,
        source_config: dict[str, Any],
        preferred_codec: str = "Auto",
        bind_ip: str = "Default",
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.source_id = source_id
        self._preferred_codec = preferred_codec
        self._bind_ip = bind_ip
        self._stop_event = threading.Event()
        self._cfg_lock = threading.Lock()
        self._cfg = dict(source_config)
        self._conn_lock = threading.Lock()
        self._active_conn: Optional[http.client.HTTPConnection] = None

    def update_config(self, source_config: dict[str, Any]) -> None:
        with self._cfg_lock:
            self._cfg = dict(source_config)

    def set_preferred_codec(self, codec: str) -> None:
        self._preferred_codec = codec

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
        self.log_message.emit(self.source_id, f"[{time.strftime('%H:%M:%S')}] {msg}")

    def _stream_h264_pyav(self, host: str, port: int) -> tuple[bool, str]:
        if av is None:
            self._emit_log("PyAV (av) not installed — falling back to MJPEG.")
            return False, "PyAV unavailable"

        url = f"http://{host}:{port}/h264"
        self._emit_log(f"Opening H.264 stream (low-latency PyAV): {url}")
        container = None
        decoded_any = False
        is_connected_emitted = False
        last_valid_t = time.monotonic()
        win_start = time.monotonic()
        win_frames = 0
        current_fps = 0.0

        try:
            container = av.open(
                url,
                format="h264",
                options={
                    "fflags": "nobuffer",
                    "flags": "low_delay",
                    "probesize": "32768",
                    "analyzeduration": "0",
                    "rw_timeout": "3500000",
                },
                timeout=(CONNECT_TIMEOUT_SEC, READ_TIMEOUT_SEC),
            )
            stream = container.streams.video[0]
            stream.thread_type = "AUTO"

            for frame in container.decode(stream):
                if self._stop_event.is_set():
                    break
                frame_bgr = frame.to_ndarray(format="bgr24")
                now = time.monotonic()
                last_valid_t = now
                decoded_any = True
                win_frames += 1

                elapsed = now - win_start
                if elapsed >= 0.5:
                    current_fps = win_frames / elapsed
                    win_start = now
                    win_frames = 0

                cfg = self.get_config_copy()
                processed = apply_video_transforms_and_filters(frame_bgr, cfg)
                h, w = processed.shape[:2]

                if not is_connected_emitted:
                    is_connected_emitted = True
                    self._emit_log(f"LIVE [H.264]: {w}x{h} from {url}")
                    self.status_changed.emit(self.source_id, "connected", f"H.264 {w}x{h}")

                self.frame_ready.emit(self.source_id, processed, w, h, current_fps, 0.0)

                if (time.monotonic() - last_valid_t) > WATCHDOG_TIMEOUT_SEC:
                    return decoded_any, "H.264 watchdog timeout"

            return decoded_any, "H.264 stream closed (EOF)"
        except Exception as exc:
            self._emit_log(f"H.264 error on {url}: {exc}")
            return decoded_any, str(exc)
        finally:
            if container is not None:
                try:
                    container.close()
                except Exception:
                    pass

    def _stream_mjpeg_native(self, host: str, port: int) -> tuple[bool, str]:
        for path in FALLBACK_MJPEG_PATHS:
            if self._stop_event.is_set():
                return False, "Stopped"
            conn: Optional[http.client.HTTPConnection] = None
            try:
                self._emit_log(f"Opening MJPEG stream: http://{host}:{port}{path}")
                conn = _create_persistent_connection(host, port, self._bind_ip)
                self._set_active_conn(conn)
                conn.request(
                    "GET",
                    path,
                    headers={
                        "Host": f"{host}:{port}",
                        "User-Agent": "PrismCam-Client/2.5",
                        "Cache-Control": "no-cache",
                        "Connection": "keep-alive",
                    },
                )
                resp = conn.getresponse()
                ctype = resp.getheader("Content-Type", "")
                self._emit_log(f"HTTP {resp.status} {resp.reason} | {ctype or 'no content-type'}")
                if resp.status == 404 or "text/html" in ctype.lower():
                    self._close_active_socket()
                    continue
                if resp.status != 200:
                    return False, f"HTTP {resp.status} {resp.reason}"

                return self._read_mjpeg_loop(resp, host, port, path)
            except (socket.timeout, TimeoutError):
                return False, "Connection timed out"
            except OSError as exc:
                return False, str(exc)
            finally:
                if conn is not None:
                    self._close_active_socket()

        return False, "No valid MJPEG route found"

    def _read_mjpeg_loop(self, resp: http.client.HTTPResponse, host: str, port: int, path: str) -> tuple[bool, str]:
        buffer = bytearray()
        connected = False
        decoded_any = False
        last_valid_t = time.monotonic()
        win_start = time.monotonic()
        win_frames = 0
        win_bytes = 0
        current_fps = 0.0
        current_mbps = 0.0

        while not self._stop_event.is_set():
            if (time.monotonic() - last_valid_t) > WATCHDOG_TIMEOUT_SEC:
                self._emit_log(f"Watchdog triggered on {path}: no frames for 2.5s")
                return decoded_any, "No frames for 2.5s"

            try:
                chunk = resp.read1(CHUNK_SIZE) if hasattr(resp, "read1") else resp.read(CHUNK_SIZE)
            except (socket.timeout, TimeoutError):
                continue
            except OSError as exc:
                return decoded_any, f"Connection reset: {exc}"

            if not chunk:
                return decoded_any, "Server closed stream (EOF)"

            buffer.extend(chunk)
            win_bytes += len(chunk)

            # Flush any stale backlog: always decode ONLY the newest complete JPEG
            end = buffer.rfind(b"\xff\xd9")
            if end == -1:
                if len(buffer) > MAX_BUFFER_BYTES:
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

            frame_bgr = cv2.imdecode(np.frombuffer(jpg_bytes, dtype=np.uint8), cv2.IMREAD_COLOR)
            if frame_bgr is None or frame_bgr.size == 0:
                continue

            now = time.monotonic()
            last_valid_t = now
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

            if not connected:
                connected = True
                self._emit_log(f"LIVE [MJPEG]: {w}x{h} from http://{host}:{port}{path}")
                self.status_changed.emit(self.source_id, "connected", f"MJPEG {w}x{h}")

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
                    if self._stop_event.wait(BACKOFF_SCHEDULE[min(backoff_idx, len(BACKOFF_SCHEDULE) - 1)]):
                        break
                    backoff_idx += 1
                    continue
                host, target_port = "127.0.0.1", port
            else:
                raw_ip = str(cfg.get("ip", "")).strip()
                if not raw_ip:
                    self.status_changed.emit(self.source_id, "disconnected", "Missing IP address")
                    break
                host, target_port = parse_host_port(raw_ip, port)

            # Determine active codec
            pref = self._preferred_codec.upper()
            if pref == "AUTO":
                detected = _probe_phone_codec(host, target_port, self._bind_ip)
                use_codec = detected or ("H264" if av is not None else "MJPEG")
            else:
                use_codec = pref

            self.status_changed.emit(self.source_id, "reconnecting", f"Connecting ({use_codec}) to {host}:{target_port}...")

            if use_codec == "H264" and av is not None:
                had_frame, reason = self._stream_h264_pyav(host, target_port)
                if not had_frame and not self._stop_event.is_set() and pref == "AUTO":
                    self._emit_log("Auto fallback: trying MJPEG /video...")
                    had_frame, reason = self._stream_mjpeg_native(host, target_port)
            else:
                had_frame, reason = self._stream_mjpeg_native(host, target_port)

            if self._stop_event.is_set():
                break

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
