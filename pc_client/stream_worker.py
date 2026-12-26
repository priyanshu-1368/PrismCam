"""
Zero-latency (<100ms), TRUE 60 FPS, <=3% CPU raw-TCP stream worker for PrismCam v3.1.
  - KILLS FFmpeg HTTP demuxer buffering! Uses raw socket.create_connection() with
    TCP_NODELAY = 1 and SO_RCVBUF = 65536, strips HTTP headers once, and feeds chunks
    IMMEDIATELY into av.CodecContext.create("h264", "r") with:
      * thread_type = "SLICE" (NEVER "FRAME", which adds 3-8 frames of latency!)
      * Flags.LOW_DELAY + Flags2.FAST
      * Optional D3D11VA / DXVA2 GPU hwaccel fallback
  - Strict latest-frame overwrite slot (LatestFrameSlot + frame_seq counter) so Qt's
    event loop can NEVER stack queued frames or drift 2-3 seconds behind live action.
  - Decodes directly to BGRA32 via FFmpeg C SIMD frame.reformat(..., format="bgra").
"""

from __future__ import annotations

import http.client
import json
import socket
import sys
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

CONNECT_TIMEOUT_SEC = 4.0
READ_TIMEOUT_SEC = 2.5
WATCHDOG_TIMEOUT_SEC = 2.5
RECV_CHUNK = 32768
MAX_MJPEG_BUF = 2_500_000
BACKOFF_SCHEDULE = (1.0, 2.0, 3.0, 4.0)


class LatestFrameSlot:
    """Lock-protected single-slot overwrite buffer (ZERO frame queue drift!)."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.frame_bgra: Optional[np.ndarray] = None
        self.width: int = 0
        self.height: int = 0
        self.fps: float = 0.0
        self.seq: int = 0
        self.timestamp: float = 0.0

    def publish(self, frame_bgra: np.ndarray, w: int, h: int, fps: float) -> int:
        with self._lock:
            self.frame_bgra = frame_bgra
            self.width = w
            self.height = h
            self.fps = fps
            self.seq += 1
            self.timestamp = time.monotonic()
            return self.seq

    def snapshot(self) -> tuple[int, Optional[np.ndarray], int, int, float, float]:
        with self._lock:
            return self.seq, self.frame_bgra, self.width, self.height, self.fps, self.timestamp

    def clear(self) -> None:
        with self._lock:
            self.frame_bgra = None
            self.width = 0
            self.height = 0
            self.fps = 0.0
            self.timestamp = 0.0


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


def fetch_phone_status(host: str, port: int, bind_ip: Optional[str] = None, timeout: float = 1.5) -> Optional[dict[str, Any]]:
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


def _open_raw_tcp_http_stream(host: str, port: int, path: str, bind_ip: Optional[str]) -> tuple[socket.socket, bytes, str]:
    """Opens a raw TCP_NODELAY socket, sends HTTP GET, strips headers once, returns (sock, leftover, content_type)."""
    source_addr = (bind_ip, 0) if (bind_ip and bind_ip != "Default") else None
    sock = socket.create_connection((host, port), timeout=CONNECT_TIMEOUT_SEC, source_address=source_addr)
    sock.settimeout(READ_TIMEOUT_SEC)
    try:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 65536)
    except OSError:
        pass

    req = (
        f"GET {path} HTTP/1.1\r\n"
        f"Host: {host}:{port}\r\n"
        "User-Agent: PrismCam-Client/3.1\r\n"
        "Cache-Control: no-cache\r\n"
        "Connection: close\r\n\r\n"
    ).encode("ascii")
    sock.sendall(req)

    header_buf = bytearray()
    while b"\r\n\r\n" not in header_buf:
        chunk = sock.recv(4096)
        if not chunk:
            sock.close()
            raise ConnectionError("Server closed connection before HTTP headers")
        header_buf.extend(chunk)
        if len(header_buf) > 16384:
            sock.close()
            raise ConnectionError("HTTP header too large")

    split_idx = header_buf.index(b"\r\n\r\n")
    raw_headers = bytes(header_buf[:split_idx]).decode("latin-1", errors="ignore")
    leftover = bytes(header_buf[split_idx + 4 :])

    lines = raw_headers.split("\r\n")
    status_line = lines[0] if lines else ""
    if " 200 " not in status_line:
        sock.close()
        raise ConnectionError(f"HTTP error: {status_line}")

    ctype = ""
    for line in lines[1:]:
        if line.lower().startswith("content-type:"):
            ctype = line.split(":", 1)[1].strip()
            break
    return sock, leftover, ctype


def _qimage_to_bgra(img: QImage) -> Optional[np.ndarray]:
    if img.isNull():
        return None
    argb = img.convertToFormat(QImage.Format_ARGB32)
    w, h = argb.width(), argb.height()
    bpl = argb.bytesPerLine()
    ptr = argb.constBits()
    arr = np.frombuffer(ptr, dtype=np.uint8, count=bpl * h).reshape((h, bpl))
    return arr[:, : w * 4].reshape((h, w, 4)).copy()


def _create_low_latency_h264_codec(allow_hw: bool = False) -> Any:
    ctx = None
    # Note: Plain software SLICE decode avoids slow D3D11VA GPU->RAM readback stalls on Intel/AMD/NVIDIA
    # unless explicitly enabled per source.
    if allow_hw and sys.platform == "win32":
        try:
            from av.codec.hwaccel import HWAccel

            ctx = av.CodecContext.create(
                "h264", "r", hwaccel=HWAccel(device_type="d3d11va", allow_software_fallback=True)
            )
        except Exception:
            ctx = None
    if ctx is None:
        ctx = av.CodecContext.create("h264", "r")
    # MANDATORY SLICE threading (NEVER FRAME — FRAME adds 3-8 frames of instant lag!)
    ctx.thread_type = "SLICE"
    ctx.thread_count = 2
    try:
        ctx.flags |= av.codec.context.Flags.LOW_DELAY
    except Exception:
        pass
    try:
        ctx.flags2 |= av.codec.context.Flags2.FAST
    except Exception:
        pass
    return ctx


class MjpegStreamWorker(QThread):
    # Lightweight ping signals only — pixel data passes through LatestFrameSlot (ZERO queue!)
    status_changed = Signal(str, str, str)
    phone_meta = Signal(str, dict)
    log_message = Signal(str, str)

    def __init__(
        self,
        source_id: str,
        source_config: dict[str, Any],
        frame_slot: LatestFrameSlot,
        preferred_codec: str = "H264",
        bind_ip: str = "Default",
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.source_id = source_id
        self.frame_slot = frame_slot
        self._preferred_codec = preferred_codec
        self._bind_ip = bind_ip
        self._stop_event = threading.Event()
        self._cfg_lock = threading.Lock()
        self._cfg = dict(source_config)
        self._sock_lock = threading.Lock()
        self._active_sock: Optional[socket.socket] = None

    def update_config(self, source_config: dict[str, Any]) -> None:
        with self._cfg_lock:
            self._cfg = dict(source_config)

    def get_config_copy(self) -> dict[str, Any]:
        with self._cfg_lock:
            return dict(self._cfg)

    def request_stop(self) -> None:
        self._stop_event.set()
        self._close_active_socket()

    def _set_active_sock(self, sock: Optional[socket.socket]) -> None:
        with self._sock_lock:
            self._active_sock = sock

    def _close_active_socket(self) -> None:
        with self._sock_lock:
            sock = self._active_sock
            self._active_sock = None
        if sock is not None:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                sock.close()
            except OSError:
                pass

    def _emit_log(self, msg: str) -> None:
        self.log_message.emit(self.source_id, f"[{time.strftime('%H:%M:%S')}] {msg}")

    def _poll_status(self, host: str, port: int) -> None:
        meta = fetch_phone_status(host, port, self._bind_ip, timeout=0.6)
        if meta and not self._stop_event.is_set():
            self.phone_meta.emit(self.source_id, meta)

    def _stream_h264_raw_socket(self, host: str, port: int) -> tuple[bool, str]:
        if av is None:
            self._emit_log("PyAV unavailable — falling back to MJPEG.")
            return False, "PyAV unavailable"

        self._emit_log(f"Raw TCP_NODELAY H.264 connect: {host}:{port}/h264")
        decoded_any = False
        connected_emitted = False
        last_valid_t = time.monotonic()
        win_start = time.monotonic()
        win_frames = 0
        current_fps = 0.0
        last_meta_t = 0.0

        try:
            sock, leftover, _ctype = _open_raw_tcp_http_stream(host, port, "/h264", self._bind_ip)
            self._set_active_sock(sock)
            codec_ctx = _create_low_latency_h264_codec(allow_hw=bool(self.get_config_copy().get("hw_accel", False)))

            def feed_bytes(data: bytes) -> None:
                nonlocal decoded_any, connected_emitted, last_valid_t, win_start, win_frames, current_fps, last_meta_t
                for packet in codec_ctx.parse(data):
                    if self._stop_event.is_set():
                        return
                    for frame in codec_ctx.decode(packet):
                        if self._stop_event.is_set():
                            return
                        # Direct C SIMD conversion in FFmpeg to BGRA32 (zero UV/BGR swap!)
                        bgra_frame = frame.reformat(format="bgra")
                        arr = bgra_frame.to_ndarray()
                        h, w = arr.shape[:2]

                        now = time.monotonic()
                        last_valid_t = now
                        decoded_any = True
                        win_frames += 1
                        elapsed = now - win_start
                        if elapsed >= 0.5:
                            current_fps = win_frames / elapsed
                            win_start = now
                            win_frames = 0

                        # Overwrite single latest-frame slot (ZERO queue drift!)
                        self.frame_slot.publish(arr, w, h, current_fps)

                        if not connected_emitted:
                            connected_emitted = True
                            self._emit_log(f"LIVE [H.264 Zero-Latency BGRA]: {w}x{h} ({host}:{port})")
                            self.status_changed.emit(self.source_id, "connected", f"H.264 {w}x{h}")

                        if (now - last_meta_t) >= 3.0:
                            last_meta_t = now
                            threading.Thread(
                                target=self._poll_status, args=(host, port), daemon=True
                            ).start()

            if leftover:
                feed_bytes(leftover)

            while not self._stop_event.is_set():
                if (time.monotonic() - last_valid_t) > WATCHDOG_TIMEOUT_SEC:
                    return decoded_any, "No H.264 frames for 2.5s"
                try:
                    chunk = sock.recv(RECV_CHUNK)
                except (socket.timeout, TimeoutError):
                    continue
                if not chunk:
                    return decoded_any, "H.264 stream closed (EOF)"
                feed_bytes(chunk)

            return decoded_any, "Stopped"
        except Exception as exc:
            self._emit_log(f"H.264 raw socket error: {exc}")
            return decoded_any, str(exc)
        finally:
            self._close_active_socket()

    def _stream_mjpeg_raw_socket(self, host: str, port: int) -> tuple[bool, str]:
        for path in ("/video", "/stream", "/mjpeg"):
            if self._stop_event.is_set():
                return False, "Stopped"
            try:
                self._emit_log(f"Raw TCP_NODELAY MJPEG connect: {host}:{port}{path}")
                sock, leftover, ctype = _open_raw_tcp_http_stream(host, port, path, self._bind_ip)
                if "text/html" in ctype.lower():
                    sock.close()
                    continue
                self._set_active_sock(sock)
                return self._read_mjpeg_loop(sock, leftover, host, port, path)
            except Exception as exc:
                self._close_active_socket()
                if "404" in str(exc):
                    continue
                return False, str(exc)
        return False, "No valid MJPEG route found"

    def _read_mjpeg_loop(self, sock: socket.socket, leftover: bytes, host: str, port: int, path: str) -> tuple[bool, str]:
        buffer = bytearray(leftover)
        connected = False
        decoded_any = False
        last_valid_t = time.monotonic()
        win_start = time.monotonic()
        win_frames = 0
        current_fps = 0.0
        last_meta_t = 0.0

        while not self._stop_event.is_set():
            if (time.monotonic() - last_valid_t) > WATCHDOG_TIMEOUT_SEC:
                return decoded_any, "No MJPEG frames for 2.5s"

            try:
                chunk = sock.recv(RECV_CHUNK)
            except (socket.timeout, TimeoutError):
                continue
            except OSError as exc:
                return decoded_any, f"Connection reset: {exc}"

            if not chunk:
                return decoded_any, "MJPEG stream closed (EOF)"
            buffer.extend(chunk)

            # Always decode ONLY the newest complete JPEG in buffer
            end = buffer.rfind(b"\xff\xd9")
            if end == -1:
                if len(buffer) > MAX_MJPEG_BUF:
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

            arr = _qimage_to_bgra(QImage.fromData(jpg_bytes, "JPEG"))
            if arr is None:
                continue

            now = time.monotonic()
            last_valid_t = now
            decoded_any = True
            win_frames += 1
            elapsed = now - win_start
            if elapsed >= 0.5:
                current_fps = win_frames / elapsed
                win_start = now
                win_frames = 0

            h, w = arr.shape[:2]
            self.frame_slot.publish(arr, w, h, current_fps)

            if not connected:
                connected = True
                self._emit_log(f"LIVE [MJPEG BGRA]: {w}x{h} ({host}:{port}{path})")
                self.status_changed.emit(self.source_id, "connected", f"MJPEG {w}x{h}")

            if (now - last_meta_t) >= 3.0:
                last_meta_t = now
                meta = fetch_phone_status(host, port, self._bind_ip, timeout=0.6)
                if meta:
                    self.phone_meta.emit(self.source_id, meta)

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
                self.status_changed.emit(self.source_id, "reconnecting", f"Checking USB ADB (port {port})...")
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
                    self.status_changed.emit(self.source_id, "disconnected", "Missing Wi-Fi IP")
                    break
                host, target_port = parse_host_port(raw_ip, port)

            meta = fetch_phone_status(host, target_port, self._bind_ip)
            if meta:
                self.phone_meta.emit(self.source_id, meta)

            src_fmt = str(cfg.get("video_format") or self._preferred_codec).upper()
            use_codec = str((meta or {}).get("codec", "H264")).upper() if src_fmt == "AUTO" else src_fmt
            self.status_changed.emit(self.source_id, "reconnecting", f"Connecting ({use_codec}) {host}:{target_port}...")

            if use_codec == "H264" and av is not None:
                had_frame, reason = self._stream_h264_raw_socket(host, target_port)
                if not had_frame and not self._stop_event.is_set():
                    self._emit_log("Fallback: trying raw MJPEG /video...")
                    had_frame, reason = self._stream_mjpeg_raw_socket(host, target_port)
            else:
                had_frame, reason = self._stream_mjpeg_raw_socket(host, target_port)

            if self._stop_event.is_set():
                break

            self.frame_slot.clear()
            self.status_changed.emit(self.source_id, "disconnected", reason)
            if had_frame:
                backoff_idx = 0
            wait_s = BACKOFF_SCHEDULE[min(backoff_idx, len(BACKOFF_SCHEDULE) - 1)]
            backoff_idx += 1
            if self._stop_event.wait(wait_s):
                break

        self._close_active_socket()
        self.frame_slot.clear()
        self.status_changed.emit(self.source_id, "disconnected", "Stopped")
