package com.prismcam.app.engine

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class JpegFrame(
    val sequence: Long,
    val bytes: ByteArray,
    val timestampMs: Long
)

data class ServerMetrics(
    val isRunning: Boolean = false,
    val connectedClients: Int = 0,
    val lastClientIp: String? = null,
    val servedFps: Int = 0,
    val bitrateMbps: Float = 0f,
    val latencyMs: Int = 0
)

class MjpegHttpServer(
    private val port: Int = 4747,
    private val onClientCountChanged: ((Int) -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var acceptJob: Job? = null
    private var metricsJob: Job? = null
    private var serverSocket: ServerSocket? = null

    private val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    private val frameFlow = MutableSharedFlow<JpegFrame>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val latestFrame = AtomicReference<JpegFrame?>(null)
    private val sequenceCounter = AtomicLong(0L)
    private val bytesWindow = AtomicLong(0L)
    private val framesWindow = AtomicInteger(0)
    private val encodeLatencyMs = AtomicInteger(0)
    private val lastClientAddress = AtomicReference<String?>(null)

    private val statusResolution = AtomicReference("1080p")
    private val statusTargetFps = AtomicInteger(60)
    private val statusStreaming = AtomicReference(false)

    private val _metrics = MutableStateFlow(ServerMetrics())
    val metrics: StateFlow<ServerMetrics> = _metrics.asStateFlow()

    fun hasActiveClients(): Boolean = activeSockets.isNotEmpty()

    fun updateStatusMeta(resolutionLabel: String, targetFps: Int, isStreaming: Boolean) {
        statusResolution.set(resolutionLabel)
        statusTargetFps.set(targetFps)
        statusStreaming.set(isStreaming)
    }

    fun start() {
        if (acceptJob?.isActive == true) return

        acceptJob = scope.launch {
            try {
                val socket = ServerSocket()
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(port))
                serverSocket = socket
                emitImmediateState(isRunning = true)

                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch { handleClient(client) }
                }
            } catch (_: Exception) {
                emitImmediateState(isRunning = false)
            } finally {
                closeSocketQuietly()
                clearAllClients()
                emitImmediateState(isRunning = false)
            }
        }

        // Strict 1 Hz telemetry loop to eliminate Compose recomposition storms
        metricsJob = scope.launch {
            var lastTick = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(1000L)
                pruneDeadSockets()

                val now = SystemClock.elapsedRealtime()
                val elapsedSec = ((now - lastTick).coerceAtLeast(1L)) / 1000f
                lastTick = now

                val clients = activeSockets.size
                val frameCount = framesWindow.getAndSet(0)
                val byteCount = bytesWindow.getAndSet(0L)
                val fps = if (clients > 0) (frameCount / elapsedSec).toInt() else 0
                val mbps = if (clients > 0) (byteCount * 8f) / (elapsedSec * 1_000_000f) else 0f

                _metrics.value = ServerMetrics(
                    isRunning = serverSocket?.isClosed == false,
                    connectedClients = clients,
                    lastClientIp = if (clients > 0) lastClientAddress.get() else null,
                    servedFps = fps,
                    bitrateMbps = ((mbps * 10f).toInt() / 10f),
                    latencyMs = if (clients > 0) encodeLatencyMs.get() else 0
                )
            }
        }
    }

    fun publishFrame(jpegBytes: ByteArray, captureLatencyMs: Int) {
        if (activeSockets.isEmpty()) {
            return
        }
        val frame = JpegFrame(
            sequence = sequenceCounter.incrementAndGet(),
            bytes = jpegBytes,
            timestampMs = SystemClock.elapsedRealtime()
        )
        latestFrame.set(frame)
        encodeLatencyMs.set(captureLatencyMs.coerceAtLeast(1))
        frameFlow.tryEmit(frame)
    }

    private suspend fun handleClient(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.sendBufferSize = 128 * 1024
            socket.soTimeout = 5_000

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
            val requestLine = reader.readLine() ?: return

            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            val path = requestLine.split(" ").getOrNull(1)?.substringBefore("?") ?: "/"
            val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)

            when (path) {
                "/video", "/stream", "/mjpeg" -> streamMjpeg(socket, output, remoteIp)
                "/snapshot", "/shot.jpg" -> serveSnapshot(output)
                "/status" -> serveStatusJson(output)
                else -> serveDashboardHtml(output)
            }
        } catch (_: Exception) {
            // Client disconnected or network reset
        } finally {
            closeClientQuietly(socket)
        }
    }

    private suspend fun streamMjpeg(socket: Socket, output: BufferedOutputStream, remoteIp: String) {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.soTimeout = 4_000

        lastClientAddress.set(remoteIp)
        activeSockets.add(socket)
        notifyClientCountChanged()

        try {
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Server: PrismCam/1.0\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Cache-Control: no-cache, no-store, must-revalidate\r\n")
                append("Pragma: no-cache\r\n")
                append("Expires: 0\r\n")
                append("X-Content-Type-Options: nosniff\r\n")
                append("Connection: close\r\n")
                append("Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n\r\n")
            }
            output.write(headers.toByteArray(StandardCharsets.US_ASCII))
            output.flush()

            var lastSentSequence = -1L
            var idleCycles = 0

            while (currentCoroutineContext().isActive && !socket.isClosed && socket.isConnected && !socket.isOutputShutdown) {
                val frame = withTimeoutOrNull(1_200L) {
                    frameFlow.first { it.sequence > lastSentSequence }
                }

                if (frame == null) {
                    idleCycles++
                    // Probe dead sockets promptly even before camera frames start flowing
                    try {
                        output.flush()
                    } catch (_: IOException) {
                        break
                    }
                    if (idleCycles >= 6) {
                        // Camera didn't produce frames for ~7.2s — close stale connection cleanly
                        break
                    }
                    continue
                }

                idleCycles = 0
                lastSentSequence = frame.sequence

                val partHeader = buildString {
                    append("--$BOUNDARY\r\n")
                    append("Content-Type: image/jpeg\r\n")
                    append("Content-Length: ${frame.bytes.size}\r\n")
                    append("X-Timestamp: ${frame.timestampMs}\r\n\r\n")
                }.toByteArray(StandardCharsets.US_ASCII)

                try {
                    output.write(partHeader)
                    output.write(frame.bytes)
                    output.write(CRLF)
                    output.flush()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    break
                }

                framesWindow.incrementAndGet()
                bytesWindow.addAndGet(frame.bytes.size.toLong())
            }
        } catch (_: IOException) {
            // Broken pipe / reset
        } finally {
            val removed = activeSockets.remove(socket)
            closeClientQuietly(socket)
            if (activeSockets.isEmpty()) {
                latestFrame.set(null)
                framesWindow.set(0)
                bytesWindow.set(0L)
            }
            if (removed) {
                notifyClientCountChanged()
            }
        }
    }

    private fun pruneDeadSockets() {
        var removedAny = false
        val iterator = activeSockets.iterator()
        while (iterator.hasNext()) {
            val s = iterator.next()
            if (s.isClosed || !s.isConnected || s.isOutputShutdown) {
                iterator.remove()
                closeClientQuietly(s)
                removedAny = true
            }
        }
        if (removedAny) {
            if (activeSockets.isEmpty()) {
                latestFrame.set(null)
                framesWindow.set(0)
                bytesWindow.set(0L)
            }
            notifyClientCountChanged()
        }
    }

    private fun notifyClientCountChanged() {
        val count = activeSockets.size
        emitImmediateState(isRunning = serverSocket?.isClosed == false)
        onClientCountChanged?.invoke(count)
    }

    private fun serveSnapshot(output: BufferedOutputStream) {
        val frame = latestFrame.get()
        if (frame == null) {
            val body = "Standby: no PC client streaming".toByteArray(StandardCharsets.UTF_8)
            val response = buildString {
                append("HTTP/1.1 503 Service Unavailable\r\n")
                append("Content-Type: text/plain\r\n")
                append("Content-Length: ${body.size}\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(StandardCharsets.US_ASCII)
            output.write(response)
            output.write(body)
            output.flush()
            return
        }

        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Type: image/jpeg\r\n")
            append("Content-Length: ${frame.bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        output.write(header)
        output.write(frame.bytes)
        output.flush()
    }

    private fun serveStatusJson(output: BufferedOutputStream) {
        val m = _metrics.value
        val json = """
            {"app":"PrismCam","active":${statusStreaming.get()},"resolution":"${statusResolution.get()}","targetFps":${statusTargetFps.get()},"fps":${m.servedFps},"bitrateMbps":${m.bitrateMbps},"latencyMs":${m.latencyMs},"clients":${activeSockets.size},"codec":"MJPEG"}
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${json.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        output.write(header)
        output.write(json)
        output.flush()
    }

    private fun serveDashboardHtml(output: BufferedOutputStream) {
        val html = DASHBOARD_HTML.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Length: ${html.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        output.write(header)
        output.write(html)
        output.flush()
    }

    private fun emitImmediateState(isRunning: Boolean) {
        val count = activeSockets.size
        _metrics.value = _metrics.value.copy(
            isRunning = isRunning,
            connectedClients = count,
            lastClientIp = if (count > 0) lastClientAddress.get() else null,
            servedFps = if (count > 0) _metrics.value.servedFps else 0,
            bitrateMbps = if (count > 0) _metrics.value.bitrateMbps else 0f,
            latencyMs = if (count > 0) _metrics.value.latencyMs else 0
        )
    }

    private fun closeClientQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: Exception) {
            // Ignored
        }
    }

    private fun clearAllClients() {
        val iterator = activeSockets.iterator()
        while (iterator.hasNext()) {
            val s = iterator.next()
            iterator.remove()
            closeClientQuietly(s)
        }
        latestFrame.set(null)
    }

    private fun closeSocketQuietly() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {
            // Ignored
        } finally {
            serverSocket = null
        }
    }

    fun stop() {
        acceptJob?.cancel()
        metricsJob?.cancel()
        acceptJob = null
        metricsJob = null
        clearAllClients()
        closeSocketQuietly()
        emitImmediateState(isRunning = false)
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val BOUNDARY = "frame"
        private val CRLF = "\r\n".toByteArray(StandardCharsets.US_ASCII)

        private val DASHBOARD_HTML = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>PrismCam • Live Studio Feed</title>
              <style>
                :root {
                  --bg: #0B0D0C;
                  --card: #161918;
                  --border: #262B29;
                  --lime: #A3E635;
                  --red: #EF4444;
                  --text: #F8FAFC;
                  --muted: #94A3B8;
                }
                * { box-sizing: border-box; margin: 0; padding: 0; }
                body {
                  background: var(--bg);
                  color: var(--text);
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  min-height: 100vh;
                  display: flex;
                  flex-direction: column;
                  align-items: center;
                  padding: 20px;
                }
                .header {
                  width: 100%;
                  max-width: 1040px;
                  display: flex;
                  justify-content: space-between;
                  align-items: center;
                  background: var(--card);
                  border: 1px solid var(--border);
                  border-radius: 999px;
                  padding: 12px 20px;
                  margin-bottom: 16px;
                }
                .brand { display: flex; align-items: center; gap: 10px; font-weight: 700; letter-spacing: 0.4px; }
                .dot { width: 10px; height: 10px; border-radius: 50%; background: var(--red); box-shadow: 0 0 12px var(--red); }
                .meta { color: var(--muted); font-size: 13px; font-variant-numeric: tabular-nums; }
                .meta strong { color: var(--lime); }
                .stage {
                  width: 100%;
                  max-width: 1040px;
                  background: #000;
                  border: 1px solid var(--border);
                  border-radius: 24px;
                  overflow: hidden;
                  aspect-ratio: 16 / 9;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                }
                .stage img { width: 100%; height: 100%; object-fit: contain; display: block; }
                .bar {
                  width: 100%;
                  max-width: 1040px;
                  display: flex;
                  gap: 10px;
                  justify-content: space-between;
                  margin-top: 14px;
                  flex-wrap: wrap;
                }
                .pill {
                  background: var(--card);
                  border: 1px solid var(--border);
                  border-radius: 16px;
                  padding: 10px 16px;
                  font-size: 13px;
                  color: var(--muted);
                  font-variant-numeric: tabular-nums;
                }
                .pill span { color: var(--text); font-weight: 600; margin-left: 6px; }
                a.btn {
                  background: var(--lime);
                  color: #0B0D0C;
                  text-decoration: none;
                  font-weight: 700;
                  border-radius: 999px;
                  padding: 10px 18px;
                  font-size: 13px;
                }
              </style>
            </head>
            <body>
              <div class="header">
                <div class="brand"><span class="dot"></span> PrismCam Live</div>
                <div class="meta">STATUS: <strong id="st">CONNECTING</strong></div>
              </div>
              <div class="stage">
                <img id="feed" src="/video" alt="PrismCam Live Stream" />
              </div>
              <div class="bar">
                <div class="pill">Resolution<span id="res">--</span></div>
                <div class="pill">FPS<span id="fps">--</span></div>
                <div class="pill">Bitrate<span id="br">--</span></div>
                <div class="pill">Latency<span id="lat">--</span></div>
                <a class="btn" href="/snapshot" target="_blank">Snapshot JPEG</a>
              </div>
              <script>
                async function poll() {
                  try {
                    const r = await fetch('/status', { cache: 'no-store' });
                    const d = await r.json();
                    document.getElementById('st').textContent = d.active ? 'ACTIVE' : 'STANDBY';
                    document.getElementById('res').textContent = d.resolution;
                    document.getElementById('fps').textContent = d.fps + ' FPS';
                    document.getElementById('br').textContent = d.bitrateMbps.toFixed(1) + ' Mbps';
                    document.getElementById('lat').textContent = d.latencyMs + ' ms';
                  } catch (e) {
                    document.getElementById('st').textContent = 'OFFLINE';
                  }
                }
                poll();
                setInterval(poll, 1000);
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
