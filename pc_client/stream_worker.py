"""
Hardware-accelerated dual-codec stream worker (QThread) for PrismCam v3.0:
  - ZERO OpenCV / ZERO Pillow! Uses PyAV (d3d11va -> dxva2 -> CPU fallback) for H.264
    and QImage.fromData() for native persistent HTTP MJPEG fallback.
  - Decodes directly to BGRA32 (B, G, R, A) to match OpenGL GL_BGRA, QImage.Format_ARGB32,
    and DirectShow MEDIASUBTYPE_RGB32 -> eliminates blue-skin BGR/RGB/UV swaps!
  - Drops stale queued packets immediately for ultra-low latency & true 60 FPS.
  - Polls /status JSON for live phone battery %, deviceModel, zoom, ev, flash, wb, focusMode.
  - Provides send_remote_control() helper wired to Android GET /control?action=...&value=...
"""

from __future__ import annotations

import http.client
import json
import socket
import threading
import time
from typing import Any, Optional
from urllib.parse import quote, urlparse

import numpy as np
from PySide6.QtCore import QThread, Signal
from PySide6.QtGui import QImage

from system_utils import setup_usb_forwarding

try:
    import av
except ImportError:  # pragma: no cover
    av = None  # type: ignore[assignment]

FALLBACK_MJPEG_PATHS = ("/video", "/stream", "/mjpeg")
CONNECT_TIMEOUT_SEC = 4.0
READ_TIMEOUT_SEC = 3.0
WATCHDOG_TIMEOUT_SEC = 2.5
CHUNK_SIZE = 16384
MAX_BUFFER_BYTES = 2_500_000
BACKOFF_SCHEDULE = (1.0, 2.0, 4.0, 5.0)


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


def fetch_phone_status(host: str, port: int, bind_ip: Optional[str] = None, timeout: float = 1.8) -> Optional[dict[str, Any]]:
    source_addr = (bind_ip, 0) if (bind_ip and bind_ip != "Default") else None
    conn: Optional[http.client.HTTPConnection] = None
    try:
        conn = http.client.HTTPConnection(host, port, timeout=timeout, source_address=source_addr)
        conn.request("GET", "/status", headers={"Cache-Control": "no-cache"})
        resp = conn.getresponse()
        if resp.status == 200:
            data = json.loads(resp.read().decode("utf-8", errors="ignore"))
            if isinstance(data, dict):
                return data
    except Exception:
        pass
    finally:
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
    return None


def send_remote_control(host: str, port: int, action: str, value: Optional[str] = None, timeout: float = 1.5) -> tuple[bool, str]:
    conn: Optional[http.client.HTTPConnection] = None
    try:
        q = f"/control?action={quote(action)}"
        if value is not None:
            q += f"&value={quote(str(value))}"
        conn = http.client.HTTPConnection(host, port, timeout=timeout)
        conn.request("GET", q, headers={"Cache-Control": "no-cache"})
        resp = conn.getresponse()
        body = resp.read().decode("utf-8", errors="ignore")
        return resp.status == 200, body
    except Exception as exc:
        return False, str(exc)
    finally:
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass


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


def _qimage_to_bgra(img: QImage) -> Optional[np.ndarray]:
    if img.isNull():
        return None
    # On little-endian x86/x64 Windows, QImage.Format_ARGB32 memory layout is exact B, G, R, A!
    argb = img.convertToFormat(QImage.Format_ARGB32)
    w, h = argb.width(), argb.height()
    bpl = argb.bytesPerLine()
    ptr = argb.constBits()
    arr = np.frombuffer(ptr, dtype=np.uint8, count=bpl * h).reshape((h, bpl))
    return arr[:, : w * 4].reshape((h, w, 4)).copy()


class MjpegStreamWorker(QThread):
    # (source_id, bgra_ndarray, width, height, fps, mbps)
    frame_ready = Signal(str, object, int, int, float, float)
    status_changed = Signal(str, str, str)
    phone_meta = Signal(str, dict)
    log_message = Signal(str, str)

    def __init__(
        self,
        source_id: str,
        source_config: dict[str, Any],
        preferred_codec: str = "H264",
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

    def _open_h264_container(self, url: str, allow_hw: bool):
        base_opts = {
            "fflags": "nobuffer",
            "flags": "low_delay",
            "probesize": "32768",
            "analyzeduration": "0",
            "rw_timeout": "3500000",
        }
        hw_modes = ("d3d11va", "dxva2", None) if allow_hw else (None,)
        last_err: Optional[Exception] = None
        for hw in hw_modes:
            try:
                opts = dict(base_opts)
                if hw:
                    opts["hwaccel"] = hw
                container = av.open(
                    url,
                    format="h264",
                    options=opts,
                    timeout=(CONNECT_TIMEOUT_SEC, READ_TIMEOUT_SEC),
                )
                stream = container.streams.video[0]
                stream.thread_type = "SLICE"
                if hw:
                    self._emit_log(f"H.264 decoder opened with GPU hwaccel={hw}")
                else:
                    self._emit_log("H.264 decoder opened with low-latency CPU SLICE threading")
                return container, stream
            except Exception as exc:
                last_err = exc
        raise last_err or RuntimeError("Unable to open H.264 stream")

    def _stream_h264_pyav(self, host: str, port: int, allow_hw: bool) -> tuple[bool, str]:
        if av is None:
            self._emit_log("PyAV unavailable — falling back to MJPEG.")
            return False, "PyAV unavailable"

        url = f"http://{host}:{port}/h264"
        self._emit_log(f"Connecting H.264: {url}")
        container = None
        decoded_any = False
        is_connected_emitted = False
        win_start = time.monotonic()
        win_frames = 0
        current_fps = 0.0
        last_meta_t = 0.0

        try:
            container, stream = self._open_h264_container(url, allow_hw=allow_hw)
            for frame in container.decode(stream):
                if self._stop_event.is_set():
                    break

                # Direct SIMD conversion to BGRA32 (zero UV/BGR swap!)
                frame_bgra = frame.to_ndarray(format="bgra")
                h, w = frame_bgra.shape[:2]
                decoded_any = True
                win_frames += 1

                now = time.monotonic()
                elapsed = now - win_start
                if elapsed >= 0.5:
                    current_fps = win_frames / elapsed
                    win_start = now
                    win_frames = 0

                if not is_connected_emitted:
                    is_connected_emitted = True
                    self._emit_log(f"LIVE [H.264 BGRA]: {w}x{h} from {url}")
                    self.status_changed.emit(self.source_id, "connected", f"H.264 {w}x{h}")

                self.frame_ready.emit(self.source_id, frame_bgra, w, h, current_fps, 0.0)

                if (now - last_meta_t) >= 2.5:
                    last_meta_t = now
                    meta = fetch_phone_status(host, port, self._bind_ip, timeout=0.9)
                    if meta:
                        self.phone_meta.emit(self.source_id, meta)

            return decoded_any, "H.264 stream closed (EOF)"
        except Exception as exc:
            self._emit_log(f"H.264 error: {exc}")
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
                self._emit_log(f"Connecting MJPEG: http://{host}:{port}{path}")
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
                ctype = resp.getheader("Content-Type", "")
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
        last_meta_t = 0.0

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

            # Drop stale backlog: always decode ONLY the newest complete JPEG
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

            img = QImage.fromData(jpg_bytes, "JPEG")
            frame_bgra = _qimage_to_bgra(img)
            if frame_bgra is None:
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

            h, w = frame_bgra.shape[:2]
            if not connected:
                connected = True
                self._emit_log(f"LIVE [MJPEG BGRA]: {w}x{h} from http://{host}:{port}{path}")
                self.status_changed.emit(self.source_id, "connected", f"MJPEG {w}x{h}")

            self.frame_ready.emit(self.source_id, frame_bgra, w, h, current_fps, current_mbps)

            if (now - last_meta_t) >= 2.5:
                last_meta_t = now
                meta = fetch_phone_status(host, port, self._bind_ip, timeout=0.9)
                if meta:
                    self.phone_meta.emit(self.source_id, meta)

        return decoded_any, "Stopped"

    def run(self) -> None:
        backoff_idx = 0
        while not self._stop_event.is_set():
            cfg = self.get_config_copy()
            mode = str(cfg.get("mode", "wifi")).lower()
            allow_hw = bool(cfg.get("hw_accel", True))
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

            # Query /status once to get device model, battery, and active codec
            meta = fetch_phone_status(host, target_port, self._bind_ip)
            if meta:
                self.phone_meta.emit(self.source_id, meta)

            src_fmt = str(cfg.get("video_format") or self._preferred_codec).upper()
            if src_fmt == "AUTO":
                use_codec = str((meta or {}).get("codec", "H264")).upper()
            else:
                use_codec = src_fmt

            self.status_changed.emit(self.source_id, "reconnecting", f"Connecting ({use_codec}) to {host}:{target_port}...")

            if use_codec == "H264" and av is not None:
                had_frame, reason = self._stream_h264_pyav(host, target_port, allow_hw=allow_hw)
                if not had_frame and not self._stop_event.is_set():
                    self._emit_log("Fallback: trying MJPEG /video...")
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
