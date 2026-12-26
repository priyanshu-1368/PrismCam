package com.prismcam.app.engine

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineStart
import android.os.Build
import android.os.SystemClock
import android.util.Size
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
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class StreamPacket(
    val sequence: Long,
    val bytes: ByteArray,
    val isKeyFrame: Boolean,
    val timestampMs: Long
)

data class ServerMetrics(
    val isRunning: Boolean = false,
    val connectedClients: Int = 0,
    val h264Clients: Int = 0,
    val mjpegClients: Int = 0,
    val lastClientIp: String? = null,
    val servedFps: Int = 0,
    val bitrateMbps: Float = 0f,
    val latencyMs: Int = 0
)

class MjpegHttpServer(
    private val port: Int = 4747,
    private val onClientCountChanged: ((total: Int, h264: Int, mjpeg: Int) -> Unit)? = null,
    private val onRemoteControl: ((action: String, value: String?) -> Boolean)? = null,
    private val onH264ClientJoined: (() -> Unit)? = null,
    private val onStreamRequestHint: ((isH264: Boolean, requestedSize: Size?, requestedFps: Int?) -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var acceptJob: Job? = null
    private var metricsJob: Job? = null
    private var serverSocket: ServerSocket? = null

    private val mjpegSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val h264Sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    private val mjpegFlow = MutableSharedFlow<StreamPacket>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val h264Flow = MutableSharedFlow<StreamPacket>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val latestJpeg = AtomicReference<StreamPacket?>(null)
    private val mjpegSeq = AtomicLong(0L)
    private val h264Seq = AtomicLong(0L)
    private val bytesWindow = AtomicLong(0L)
    private val framesWindow = AtomicInteger(0)
    private val encodeLatencyMs = AtomicInteger(0)
    private val lastClientAddress = AtomicReference<String?>(null)

    private val statusCodec = AtomicReference("H264")
    private val statusWidth = AtomicInteger(1920)
    private val statusHeight = AtomicInteger(1080)
    private val statusTargetFps = AtomicInteger(60)
    private val statusMode = AtomicReference("wifi")
    private val statusBattery = AtomicInteger(100)
    private val statusMicActive = AtomicReference(false)
    private val statusStreaming = AtomicReference(false)
    private val statusZoom = AtomicReference(1.0f)
    private val statusEv = AtomicReference(0.0f)
    private val statusFlash = AtomicReference(false)
    private val statusMirror = AtomicReference(false)
    private val statusOled = AtomicReference(false)
    private val statusWb = AtomicReference("Auto")
    private val statusFocusMode = AtomicReference("Auto")
    private val statusMaxZoom = AtomicReference(4.0f)
    private val deviceModelName: String =
        "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}".replace("\"", "")

    private val _metrics = MutableStateFlow(ServerMetrics())
    val metrics: StateFlow<ServerMetrics> = _metrics.asStateFlow()

    fun hasActiveClients(): Boolean = mjpegSockets.isNotEmpty() || h264Sockets.isNotEmpty()
    fun hasH264Clients(): Boolean = h264Sockets.isNotEmpty()
    fun hasMjpegClients(): Boolean = mjpegSockets.isNotEmpty()

    fun updateStatusMeta(
        codec: String,
        width: Int,
        height: Int,
        targetFps: Int,
        mode: String,
        batteryPercent: Int,
        micActive: Boolean,
        isStreaming: Boolean,
        zoom: Float = 1.0f,
        ev: Float = 0.0f,
        flash: Boolean = false,
        mirror: Boolean = false,
        oled: Boolean = false,
        wb: String = "Auto",
        focusMode: String = "Auto",
        maxZoom: Float = 4.0f
    ) {
        statusCodec.set(codec)
        statusWidth.set(width)
        statusHeight.set(height)
        statusTargetFps.set(targetFps)
        statusMode.set(mode)
        statusBattery.set(batteryPercent)
        statusMicActive.set(micActive)
        statusStreaming.set(isStreaming)
        statusZoom.set(zoom)
        statusEv.set(ev)
        statusFlash.set(flash)
        statusMirror.set(mirror)
        statusOled.set(oled)
        statusWb.set(wb)
        statusFocusMode.set(focusMode)
        statusMaxZoom.set(maxZoom)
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

                val hCount = h264Sockets.size
                val mCount = mjpegSockets.size
                val total = hCount + mCount
                val frameCount = framesWindow.getAndSet(0)
                val byteCount = bytesWindow.getAndSet(0L)
                val fps = if (total > 0) (frameCount / elapsedSec).toInt() else 0
                val mbps = if (total > 0) (byteCount * 8f) / (elapsedSec * 1_000_000f) else 0f

                _metrics.value = ServerMetrics(
                    isRunning = serverSocket?.isClosed == false,
                    connectedClients = total,
                    h264Clients = hCount,
                    mjpegClients = mCount,
                    lastClientIp = if (total > 0) lastClientAddress.get() else null,
                    servedFps = fps,
                    bitrateMbps = (mbps * 10f).toInt() / 10f,
                    latencyMs = if (total > 0) encodeLatencyMs.get() else 0
                )
            }
        }
    }

    fun publishFrame(jpegBytes: ByteArray, captureLatencyMs: Int) {
        if (mjpegSockets.isEmpty()) return
        val pkt = StreamPacket(
            sequence = mjpegSeq.incrementAndGet(),
            bytes = jpegBytes,
            isKeyFrame = true,
            timestampMs = SystemClock.elapsedRealtime()
        )
        latestJpeg.set(pkt)
        encodeLatencyMs.set(captureLatencyMs.coerceAtLeast(1))
        mjpegFlow.tryEmit(pkt)
    }

    fun publishH264Chunk(bytes: ByteArray, isKeyFrame: Boolean, captureLatencyMs: Int) {
        if (h264Sockets.isEmpty()) return
        val pkt = StreamPacket(
            sequence = h264Seq.incrementAndGet(),
            bytes = bytes,
            isKeyFrame = isKeyFrame,
            timestampMs = SystemClock.elapsedRealtime()
        )
        encodeLatencyMs.set(captureLatencyMs.coerceAtLeast(1))
        h264Flow.tryEmit(pkt)
    }

    private suspend fun handleClient(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.sendBufferSize = 64 * 1024
            socket.soTimeout = 5_000

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
            val requestLine = reader.readLine() ?: return

            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            val fullTarget = requestLine.split(" ").getOrNull(1) ?: "/"
            val path = fullTarget.substringBefore("?")
            val query = if (fullTarget.contains("?")) fullTarget.substringAfter("?") else ""
            val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)

            when {
                path == "/h264" -> {
                    onStreamRequestHint?.invoke(true, null, null)
                    streamH264(socket, output, remoteIp, droidCamFramed = false)
                }
                path.startsWith("/v5/video/avc") -> {
                    val (sz, fps) = parseDroidCamStreamParams(path)
                    onStreamRequestHint?.invoke(true, sz, fps)
                    streamH264(socket, output, remoteIp, droidCamFramed = true)
                }
                path == "/video" || path == "/stream" || path == "/mjpeg" -> {
                    onStreamRequestHint?.invoke(false, null, null)
                    streamMjpeg(socket, output, remoteIp)
                }
                path.startsWith("/v5/video/jpg") -> {
                    val (sz, fps) = parseDroidCamStreamParams(path)
                    onStreamRequestHint?.invoke(false, sz, fps)
                    streamMjpeg(socket, output, remoteIp)
                }
                path == "/snapshot" || path == "/shot.jpg" -> serveSnapshot(output)
                path == "/status" -> serveStatusJson(output)
                path == "/battery" -> servePlainText(output, statusBattery.get().toString())
                path == "/ping" -> servePlainText(output, "pong")
                path == "/v1/tally" -> servePlainText(output, "{\"ok\":true}", "application/json; charset=utf-8")
                path == "/control" -> serveControl(output, query)
                else -> serveDashboardHtml(output)
            }
        } catch (_: Exception) {
            // Client closed
        } finally {
            closeClientQuietly(socket)
        }
    }

    private fun parseDroidCamStreamParams(path: String): Pair<Size?, Int?> {
        val sizeMatch = DROIDCAM_SIZE_REGEX.find(path)
        val parsedSize = if (sizeMatch != null) {
            val a = sizeMatch.groupValues[1].toIntOrNull() ?: 0
            val b = sizeMatch.groupValues[2].toIntOrNull() ?: 0
            val w = maxOf(a, b)
            val h = minOf(a, b)
            if (w in 320..3840 && h in 240..2160) Size(w, h) else null
        } else {
            null
        }
        val fpsMatch = DROIDCAM_FPS_REGEX.find(path)
        val parsedFps = fpsMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        return parsedSize to parsedFps
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            k to v
        }.toMap()
    }

    private fun serveControl(output: BufferedOutputStream, query: String) {
        val params = parseQueryParams(query)
        val action = params["action"]?.lowercase() ?: ""
        val value = params["value"]
        val ok = if (action.isNotEmpty()) {
            onRemoteControl?.invoke(action, value) ?: false
        } else {
            false
        }
        val body = """{"ok":$ok,"action":"${action.replace("\"", "")}"}"""
            .toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ${if (ok) "200 OK" else "400 Bad Request"}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        output.write(header)
        output.write(body)
        output.flush()
    }

    private fun servePlainText(output: BufferedOutputStream, text: String, contentType: String = "text/plain; charset=utf-8") {
        val body = text.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        output.write(header)
        output.write(body)
        output.flush()
    }

    private suspend fun streamH264(socket: Socket, output: BufferedOutputStream, remoteIp: String, droidCamFramed: Boolean = false) {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.sendBufferSize = 64 * 1024
        socket.soTimeout = 4_000

        lastClientAddress.set(remoteIp)
        h264Sockets.add(socket)
        val inbox = Channel<StreamPacket>(capacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val feeder = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            h264Flow.collect { inbox.trySend(it) }
        }
        // Reusable 12-byte big-endian framing header for DroidCam /v5/video/avc (ZERO per-frame ByteBuffer GC churn!)
        val frameHdr = ByteArray(12)
        notifyClientCountChanged()
        onH264ClientJoined?.invoke()

        try {
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Server: PrismCam/3.4\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Cache-Control: no-cache, no-store, must-revalidate\r\n")
                append("Pragma: no-cache\r\n")
                append("Connection: close\r\n")
                append("Content-Type: video/h264\r\n\r\n")
            }
            output.write(headers.toByteArray(StandardCharsets.US_ASCII))
            output.flush()

            var lastSentSequence = -1L
            var waitedForKeyFrame = false
            var idleCycles = 0

            while (currentCoroutineContext().isActive && !socket.isClosed && socket.isConnected && !socket.isOutputShutdown) {
                val pkt = withTimeoutOrNull(1_200L) {
                    inbox.receive()
                }
                if (pkt == null) {
                    idleCycles++
                    onH264ClientJoined?.invoke()
                    try {
                        output.flush()
                    } catch (_: IOException) {
                        break
                    }
                    if (idleCycles >= 6) break
                    continue
                }
                idleCycles = 0

                // Drop intermediate non-IDR frames if this socket fell behind so lag never accumulates
                if (lastSentSequence >= 0L && pkt.sequence > lastSentSequence + 1L && !pkt.isKeyFrame) {
                    onH264ClientJoined?.invoke()
                    waitedForKeyFrame = false
                    lastSentSequence = pkt.sequence
                    continue
                }
                lastSentSequence = pkt.sequence

                if (!waitedForKeyFrame) {
                    if (!pkt.isKeyFrame) continue
                    waitedForKeyFrame = true
                }

                try {
                    if (droidCamFramed) {
                        val tsUs = pkt.timestampMs * 1000L
                        val len = pkt.bytes.size
                        frameHdr[0] = ((tsUs ushr 56) and 0xFF).toByte()
                        frameHdr[1] = ((tsUs ushr 48) and 0xFF).toByte()
                        frameHdr[2] = ((tsUs ushr 40) and 0xFF).toByte()
                        frameHdr[3] = ((tsUs ushr 32) and 0xFF).toByte()
                        frameHdr[4] = ((tsUs ushr 24) and 0xFF).toByte()
                        frameHdr[5] = ((tsUs ushr 16) and 0xFF).toByte()
                        frameHdr[6] = ((tsUs ushr 8) and 0xFF).toByte()
                        frameHdr[7] = (tsUs and 0xFF).toByte()
                        frameHdr[8] = ((len ushr 24) and 0xFF).toByte()
                        frameHdr[9] = ((len ushr 16) and 0xFF).toByte()
                        frameHdr[10] = ((len ushr 8) and 0xFF).toByte()
                        frameHdr[11] = (len and 0xFF).toByte()
                        output.write(frameHdr)
                    }
                    output.write(pkt.bytes)
                    output.flush()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    break
                }

                framesWindow.incrementAndGet()
                bytesWindow.addAndGet(pkt.bytes.size.toLong())
            }
        } catch (_: IOException) {
            // Broken pipe
        } finally {
            feeder.cancel()
            val removed = h264Sockets.remove(socket)
            closeClientQuietly(socket)
            if (!hasActiveClients()) {
                framesWindow.set(0)
                bytesWindow.set(0L)
            }
            if (removed) notifyClientCountChanged()
        }
    }

    private suspend fun streamMjpeg(socket: Socket, output: BufferedOutputStream, remoteIp: String) {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.soTimeout = 4_000

        lastClientAddress.set(remoteIp)
        mjpegSockets.add(socket)
        notifyClientCountChanged()

        try {
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Server: PrismCam/3.4\r\n")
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
                    mjpegFlow.first { it.sequence > lastSentSequence }
                }

                if (frame == null) {
                    idleCycles++
                    try {
                        output.flush()
                    } catch (_: IOException) {
                        break
                    }
                    if (idleCycles >= 6) break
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
            // Broken pipe
        } finally {
            val removed = mjpegSockets.remove(socket)
            closeClientQuietly(socket)
            if (mjpegSockets.isEmpty()) latestJpeg.set(null)
            if (!hasActiveClients()) {
                framesWindow.set(0)
                bytesWindow.set(0L)
            }
            if (removed) notifyClientCountChanged()
        }
    }

    private fun pruneDeadSockets() {
        var changed = false
        for (set in listOf(h264Sockets, mjpegSockets)) {
            val it = set.iterator()
            while (it.hasNext()) {
                val s = it.next()
                if (s.isClosed || !s.isConnected || s.isOutputShutdown) {
                    it.remove()
                    closeClientQuietly(s)
                    changed = true
                }
            }
        }
        if (changed) {
            if (mjpegSockets.isEmpty()) latestJpeg.set(null)
            if (!hasActiveClients()) {
                framesWindow.set(0)
                bytesWindow.set(0L)
            }
            notifyClientCountChanged()
        }
    }

    private fun notifyClientCountChanged() {
        val h = h264Sockets.size
        val m = mjpegSockets.size
        emitImmediateState(isRunning = serverSocket?.isClosed == false)
        onClientCountChanged?.invoke(h + m, h, m)
    }

    private fun serveSnapshot(output: BufferedOutputStream) {
        val frame = latestJpeg.get()
        if (frame == null) {
            val body = "Standby: no MJPEG snapshot available".toByteArray(StandardCharsets.UTF_8)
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
        val w = statusWidth.get()
        val h = statusHeight.get()
        val resLabel = when {
            w >= 3840 -> "4K"
            w >= 2560 -> "1440p"
            w >= 1920 -> "1080p"
            else -> "720p"
        }
        val json = """
            {"app":"PrismCam","version":"3.4","engine":"Camera2","port":$port,"deviceModel":"$deviceModelName","active":${statusStreaming.get()},"codec":"${statusCodec.get()}","width":$w,"height":$h,"resolution":"$resLabel","fps":${m.servedFps},"targetFps":${statusTargetFps.get()},"mode":"${statusMode.get()}","battery":${statusBattery.get()},"mic":${statusMicActive.get()},"bitrateMbps":${m.bitrateMbps},"latencyMs":${m.latencyMs},"clients":${h264Sockets.size + mjpegSockets.size},"zoom":${statusZoom.get()},"maxZoom":${statusMaxZoom.get()},"ev":${statusEv.get()},"flash":${statusFlash.get()},"mirror":${statusMirror.get()},"oled":${statusOled.get()},"wb":"${statusWb.get()}","focusMode":"${statusFocusMode.get()}"}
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
        val h = h264Sockets.size
        val m = mjpegSockets.size
        val total = h + m
        _metrics.value = _metrics.value.copy(
            isRunning = isRunning,
            connectedClients = total,
            h264Clients = h,
            mjpegClients = m,
            lastClientIp = if (total > 0) lastClientAddress.get() else null,
            servedFps = if (total > 0) _metrics.value.servedFps else 0,
            bitrateMbps = if (total > 0) _metrics.value.bitrateMbps else 0f,
            latencyMs = if (total > 0) _metrics.value.latencyMs else 0
        )
    }

    private fun closeClientQuietly(socket: Socket) {
        try { socket.close() } catch (_: Exception) {}
    }

    private fun clearAllClients() {
        for (set in listOf(h264Sockets, mjpegSockets)) {
            val it = set.iterator()
            while (it.hasNext()) {
                val s = it.next()
                it.remove()
                closeClientQuietly(s)
            }
        }
        latestJpeg.set(null)
    }

    private fun closeSocketQuietly() {
        try { serverSocket?.close() } catch (_: Exception) {} finally { serverSocket = null }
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
        private val DROIDCAM_SIZE_REGEX = Regex("""(\d{3,4})x(\d{3,4})""")
        private val DROIDCAM_FPS_REGEX = Regex("""/(24|25|30|50|60)(?:/|$)""")

        private val DASHBOARD_HTML = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>PrismCam v3.4 • Live Feed</title>
              <style>
                body { background:#0B0D0C; color:#F8FAFC; font-family:system-ui,sans-serif; margin:0; padding:20px; display:flex; flex-direction:column; align-items:center; }
                .card { background:#151817; border:1px solid #262B29; border-radius:20px; padding:12px 18px; width:100%; max-width:960px; display:flex; justify-content:space-between; margin-bottom:14px; }
                .stage { background:#000; border:1px solid #262B29; border-radius:20px; overflow:hidden; width:100%; max-width:960px; aspect-ratio:16/9; }
                img { width:100%; height:100%; object-fit:contain; display:block; }
                strong { color:#A3E635; }
              </style>
            </head>
            <body>
              <div class="card"><span><b>PrismCam v3.4</b></span><span id="meta">Connecting...</span></div>
              <div class="stage"><img src="/video" alt="PrismCam MJPEG Fallback" /></div>
              <script>
                async function p(){try{const d=await (await fetch('/status',{cache:'no-store'})).json();document.getElementById('meta').innerHTML='<strong>'+(d.active?'LIVE':'STANDBY')+'</strong> • '+d.deviceModel+' • '+d.codec+' • '+d.resolution+' '+d.fps+' FPS • Battery '+d.battery+'%';}catch(e){}}
                p(); setInterval(p, 1000);
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
