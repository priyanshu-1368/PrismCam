package com.prismcam.app.engine

import android.os.SystemClock
import android.util.Log
import android.util.Size
import com.prismcam.app.model.VideoCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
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

data class EncodedPacket(
    val sequence: Long,
    val bytes: ByteArray,
    val ptsUs: Long,
    val isKeyFrame: Boolean,
    val configGen: Long = 0L,
    val configBytes: ByteArray? = null
)

data class ServerMetrics(
    val isRunning: Boolean = false,
    val connectedClients: Int = 0,
    val droidCamClients: Int = 0,
    val audioClients: Int = 0,
    val encodedClients: Int = 0,
    val mjpegClients: Int = 0,
    val lastClientIp: String? = null,
    val servedFps: Int = 0,
    val bitrateMbps: Float = 0f,
    val latencyMs: Int = 0
)

/**
 * Byte-for-byte faithful port of HandyCam's DroidCam OBS / PC Client protocol
 * (GPL-3.0, https://github.com/TomOdellSheetMusic/HandyCam).
 *
 * Key exact wire details matching HandyCam:
 * - Reads initial client request with raw input.read(ByteArray(2048)) so clients omitting
 *   a trailing blank CRLF line never stall until soTimeout.
 * - Matches /v5/video/, /v4/video/, /v3/video/, /v2/video/, /v1/video/, /v2/audio,
 *   /ping, /v1/tally/, /v1/camera/, /battery, /status, /control, /h264, /video.
 * - On DroidCam video/audio sockets: sends NO HTTP 200 header; writes raw 12-byte big-endian
 *   packets directly to socket.getOutputStream():
 *     [8B ptsUs (-1L for CSD config packet)][4B payload.size][payload]
 * - Logs every handshake, route, CSD size, first frame, FPS stall, and EOF/exception reason
 *   into WireDiagnostics.
 */
class DroidCamStreamServer(
    private val port: Int = 4747,
    private val onClientCountChanged: (totalVideo: Int, encoded: Int, mjpeg: Int, audio: Int) -> Unit,
    private val onStreamRequestHint: (codec: VideoCodec, requestedSize: Size?, requestedFps: Int?) -> Unit,
    private val onRequestKeyFrame: () -> Unit,
    private val getCodecConfig: () -> ByteArray?,
    private val getCodecConfigGen: () -> Long = { 0L },
    private val getAudioConfig: () -> ByteArray?,
    private val onRemoteControl: (action: String, value: String?) -> Boolean
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var acceptJob: Job? = null
    private var metricsJob: Job? = null
    private var serverSocket: ServerSocket? = null

    private val encodedSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val mjpegSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val audioSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val droidCamSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    private val encodedFlow = MutableSharedFlow<EncodedPacket>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val mjpegFlow = MutableSharedFlow<EncodedPacket>(
        replay = 0,
        extraBufferCapacity = 2,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val audioFlow = MutableSharedFlow<EncodedPacket>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val encodedSeq = AtomicLong(0L)
    private val mjpegSeq = AtomicLong(0L)
    private val audioSeq = AtomicLong(0L)
    private val streamStartUs = AtomicLong(-1L)
    private val bytesWindow = AtomicLong(0L)
    private val framesWindow = AtomicInteger(0)
    private val encodeLatencyMs = AtomicInteger(0)
    private val lastClientIp = AtomicReference<String?>(null)
    private val statusJsonRef = AtomicReference("{}")
    private val batteryRef = AtomicInteger(100)
    private val webPortRef = AtomicInteger(8080)

    private val _metrics = MutableStateFlow(ServerMetrics())
    val metrics: StateFlow<ServerMetrics> = _metrics.asStateFlow()

    fun hasActiveVideoClients(): Boolean = encodedSockets.isNotEmpty() || mjpegSockets.isNotEmpty()
    fun hasEncodedClients(): Boolean = encodedSockets.isNotEmpty()
    fun hasMjpegClients(): Boolean = mjpegSockets.isNotEmpty()
    fun hasAudioClients(): Boolean = audioSockets.isNotEmpty()

    fun updateMeta(statusJson: String, batteryPercent: Int, webPort: Int) {
        statusJsonRef.set(statusJson)
        batteryRef.set(batteryPercent)
        webPortRef.set(webPort)
    }

    private fun streamRelativePtsUs(): Long {
        val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
        var start = streamStartUs.get()
        if (start < 0L) {
            if (streamStartUs.compareAndSet(-1L, nowUs)) start = nowUs else start = streamStartUs.get()
        }
        return (nowUs - start).coerceAtLeast(0L)
    }

    fun start() {
        if (acceptJob?.isActive == true) return
        acceptJob = scope.launch {
            try {
                val sock = ServerSocket()
                sock.reuseAddress = true
                sock.bind(InetSocketAddress("0.0.0.0", port))
                serverSocket = sock
                emitImmediateState(true)
                WireDiagnostics.log("SRV", "Listening on 0.0.0.0:$port (HandyCam binary protocol)")

                while (isActive && !sock.isClosed) {
                    val client = try { sock.accept() } catch (_: Exception) { break }
                    launch { handleClient(client) }
                }
            } catch (e: Exception) {
                WireDiagnostics.log("SRV", "Bind/accept error on :$port -> ${e.javaClass.simpleName}: ${e.message}")
                emitImmediateState(false)
            } finally {
                closeServerSocket()
                clearAllClients()
                emitImmediateState(false)
            }
        }

        metricsJob = scope.launch {
            var lastTick = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(1000L)
                pruneDeadSockets()
                val now = SystemClock.elapsedRealtime()
                val elapsedSec = ((now - lastTick).coerceAtLeast(1L)) / 1000f
                lastTick = now

                val enc = encodedSockets.size
                val mjpg = mjpegSockets.size
                val aud = audioSockets.size
                val totalVid = enc + mjpg
                val frames = framesWindow.getAndSet(0)
                val bytes = bytesWindow.getAndSet(0L)
                val fps = if (totalVid > 0) (frames / elapsedSec).toInt() else 0

                _metrics.value = ServerMetrics(
                    isRunning = serverSocket?.isClosed == false,
                    connectedClients = totalVid,
                    droidCamClients = droidCamSockets.size,
                    audioClients = aud,
                    encodedClients = enc,
                    mjpegClients = mjpg,
                    lastClientIp = if (totalVid > 0 || aud > 0) lastClientIp.get() else null,
                    servedFps = fps,
                    bitrateMbps = if (totalVid > 0) (((bytes * 8f) / (elapsedSec * 1_000_000f)) * 10f).toInt() / 10f else 0f,
                    latencyMs = if (totalVid > 0) encodeLatencyMs.get() else 0
                )
            }
        }
    }

    fun publishEncodedFrame(
        bytes: ByteArray,
        isKeyFrame: Boolean,
        latencyMs: Int,
        configGen: Long = 0L,
        configBytes: ByteArray? = null
    ) {
        if (encodedSockets.isEmpty()) return
        val pkt = EncodedPacket(
            sequence = encodedSeq.incrementAndGet(),
            bytes = bytes,
            ptsUs = streamRelativePtsUs(),
            isKeyFrame = isKeyFrame,
            configGen = configGen,
            configBytes = configBytes
        )
        encodeLatencyMs.set(latencyMs.coerceAtLeast(1))
        encodedFlow.tryEmit(pkt)
    }

    fun publishMjpegFrame(jpegBytes: ByteArray, latencyMs: Int) {
        if (mjpegSockets.isEmpty()) return
        val pkt = EncodedPacket(mjpegSeq.incrementAndGet(), jpegBytes, streamRelativePtsUs(), true)
        encodeLatencyMs.set(latencyMs.coerceAtLeast(1))
        mjpegFlow.tryEmit(pkt)
    }

    fun publishAudioFrame(bytes: ByteArray) {
        if (audioSockets.isEmpty()) return
        audioFlow.tryEmit(EncodedPacket(audioSeq.incrementAndGet(), bytes, streamRelativePtsUs(), true))
    }

    private suspend fun handleClient(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.soTimeout = 5_000

            // Exact HandyCam request read: raw InputStream.read(ByteArray) returns immediately
            // even if DroidCam sends a single request line without trailing blank CRLF.
            val input: InputStream = socket.getInputStream()
            val buf = ByteArray(2048)
            val read = try {
                input.read(buf)
            } catch (e: Exception) {
                WireDiagnostics.log("NET", "$remoteIp initial read failed: ${e.javaClass.simpleName}: ${e.message}")
                -1
            }
            if (read <= 0) {
                WireDiagnostics.log("NET", "$remoteIp closed immediately (EOF before request)")
                return
            }

            val rawReq = String(buf, 0, read, StandardCharsets.US_ASCII)
            val firstLine = rawReq.replace("\r", "").lineSequence().firstOrNull()?.trim().orEmpty()
            val parts = firstLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase() ?: "GET"
            val fullTarget = parts.getOrNull(1) ?: "/"
            val path = fullTarget.substringBefore("?")
            val query = if (fullTarget.contains("?")) fullTarget.substringAfter("?") else ""
            val out: OutputStream = socket.getOutputStream()

            WireDiagnostics.log("REQ", "$remoteIp \"$firstLine\"")

            when {
                path.startsWith("/v2/audio") || rawReq.contains("/v2/audio") -> {
                    WireDiagnostics.log("ROUTE", "$remoteIp -> DroidCam AAC audio (/v2/audio)")
                    streamDroidCamAudio(socket, out, remoteIp)
                }
                DROIDCAM_VIDEO_PATH_REGEX.containsMatchIn(path) -> {
                    val segs = path.split('/').filter { it.isNotEmpty() }
                    val fmt = segs.getOrNull(2)?.lowercase() ?: "avc"
                    val (sz, fps) = parseDroidCamParams(path)
                    when {
                        fmt.startsWith("hevc") || fmt.startsWith("h265") -> {
                            WireDiagnostics.log("ROUTE", "$remoteIp -> DroidCam HEVC ($path) reqSize=$sz reqFps=$fps")
                            onStreamRequestHint(VideoCodec.HEVC, sz, fps)
                            streamDroidCamEncoded(socket, out, remoteIp, "HEVC")
                        }
                        fmt.startsWith("avc") || fmt.startsWith("h264") -> {
                            WireDiagnostics.log("ROUTE", "$remoteIp -> DroidCam AVC ($path) reqSize=$sz reqFps=$fps")
                            onStreamRequestHint(VideoCodec.H264, sz, fps)
                            streamDroidCamEncoded(socket, out, remoteIp, "AVC")
                        }
                        fmt.startsWith("jpg") || fmt.startsWith("mjpg") -> {
                            WireDiagnostics.log("ROUTE", "$remoteIp -> DroidCam MJPEG ($path) reqSize=$sz reqFps=$fps")
                            onStreamRequestHint(VideoCodec.MJPEG, sz, fps)
                            streamDroidCamMjpeg(socket, out, remoteIp)
                        }
                        else -> {
                            WireDiagnostics.log("ROUTE", "$remoteIp -> Unsupported DroidCam fmt='$fmt'")
                            writeSimpleResponse(out, "404 Not Found", "text/plain", "Unsupported format")
                        }
                    }
                }
                path == "/ping" -> {
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                }
                path.startsWith("/v1/tally") -> {
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                }
                path.startsWith("/v1/camera") -> {
                    WireDiagnostics.log("ROUTE", "$remoteIp -> DroidCam camera control ($path)")
                    handleDroidCamCameraPath(path, out)
                }
                path == "/h264" -> {
                    WireDiagnostics.log("ROUTE", "$remoteIp -> HTTP Annex-B (/h264)")
                    onStreamRequestHint(VideoCodec.H264, null, null)
                    streamHttpAnnexB(socket, out, remoteIp)
                }
                path == "/video" || path == "/mjpeg" || path == "/stream" -> {
                    WireDiagnostics.log("ROUTE", "$remoteIp -> HTTP Multipart MJPEG ($path)")
                    onStreamRequestHint(VideoCodec.MJPEG, null, null)
                    streamHttpMultipartMjpeg(socket, out, remoteIp)
                }
                path == "/battery" -> {
                    writeSimpleResponse(out, "200 OK", "text/plain; charset=utf-8", batteryRef.get().toString())
                }
                path == "/status" -> {
                    writeSimpleResponse(out, "200 OK", "application/json; charset=utf-8", statusJsonRef.get())
                }
                path == "/control" -> {
                    val params = parseQuery(query)
                    val act = params["action"]?.lowercase().orEmpty()
                    val ok = if (act.isNotEmpty()) onRemoteControl(act, params["value"]) else false
                    writeSimpleResponse(
                        out,
                        if (ok) "200 OK" else "400 Bad Request",
                        "application/json; charset=utf-8",
                        """{"ok":$ok,"action":"${act.replace("\"", "")}"}"""
                    )
                }
                method == "GET" && path == "/" -> {
                    val webPort = webPortRef.get()
                    val html = """
                        <!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><title>PrismCam v4.3</title>
                        <style>body{background:#0B0D0C;color:#F8FAFC;font-family:system-ui,sans-serif;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0}
                        .card{background:#151817;border:1px solid #262B29;border-radius:16px;padding:24px 28px;max-width:440px;text-align:center}
                        a{display:inline-block;margin-top:14px;padding:10px 18px;border-radius:10px;background:#A3E635;color:#0B0D0C;text-decoration:none;font-weight:700}</style></head>
                        <body><div class="card"><h2>PrismCam v4.3 • DroidCam Port ($port)</h2>
                        <p style="color:#94A3B8">Connect DroidCam PC Client / OBS Plugin directly to port $port, or open the offline Web Control Studio:</p>
                        <a id="w" href="http://127.0.0.1:$webPort">Open Web Control Studio (:$webPort)</a>
                        <script>document.getElementById('w').href=location.protocol+'//'+location.hostname+':$webPort';</script></div></body></html>
                    """.trimIndent()
                    writeSimpleResponse(out, "200 OK", "text/html; charset=utf-8", html)
                }
                else -> {
                    WireDiagnostics.log("ROUTE", "$remoteIp -> 404 ($method $path)")
                    writeSimpleResponse(out, "404 Not Found", "text/plain", "Not Found")
                }
            }
        } catch (e: Exception) {
            WireDiagnostics.log("NET", "$remoteIp handler exception: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            closeSocketQuietly(socket)
        }
    }

    private fun handleDroidCamCameraPath(path: String, out: OutputStream) {
        val seg = path.split('/').filter { it.isNotEmpty() }.getOrNull(2)?.lowercase().orEmpty()
        when (seg) {
            "active" -> onRemoteControl("af", null)
            "led_toggle", "flash" -> onRemoteControl("flash", null)
            "autofocus" -> onRemoteControl("af", null)
            "flip" -> onRemoteControl("flip", null)
            "zoom_in" -> onRemoteControl("zoom_in", null)
            "zoom_out" -> onRemoteControl("zoom_out", null)
        }
        out.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        out.flush()
    }

    /** Exact HandyCam StreamPacketWriter.kt framing: 12-byte big-endian [8B ptsUs][4B len][payload]. */
    private fun writeStreamPacket(out: OutputStream, header: ByteArray, ptsUs: Long, payload: ByteArray) {
        val len = payload.size
        header[0] = ((ptsUs ushr 56) and 0xFF).toByte()
        header[1] = ((ptsUs ushr 48) and 0xFF).toByte()
        header[2] = ((ptsUs ushr 40) and 0xFF).toByte()
        header[3] = ((ptsUs ushr 32) and 0xFF).toByte()
        header[4] = ((ptsUs ushr 24) and 0xFF).toByte()
        header[5] = ((ptsUs ushr 16) and 0xFF).toByte()
        header[6] = ((ptsUs ushr 8) and 0xFF).toByte()
        header[7] = (ptsUs and 0xFF).toByte()
        header[8] = ((len ushr 24) and 0xFF).toByte()
        header[9] = ((len ushr 16) and 0xFF).toByte()
        header[10] = ((len ushr 8) and 0xFF).toByte()
        header[11] = (len and 0xFF).toByte()
        out.write(header)
        out.write(payload)
        out.flush()
    }

    private suspend fun streamDroidCamEncoded(socket: Socket, out: OutputStream, remoteIp: String, label: String) {
        // Exact HandyCam protocol: NO HTTP/1.1 200 OK header before binary frames!
        try { socket.sendBufferSize = 128 * 1024 } catch (_: Exception) {}
        lastClientIp.set(remoteIp)
        encodedSockets.add(socket)
        droidCamSockets.add(socket)
        if (encodedSockets.size == 1 && mjpegSockets.isEmpty()) streamStartUs.set(-1L)

        val inbox = Channel<EncodedPacket>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val feeder = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            encodedFlow.collect { inbox.trySend(it) }
        }
        val hdr = ByteArray(12)
        val connectMs = SystemClock.elapsedRealtime()
        notifyChanged()

        var disconnectReason = "loop exited"
        try {
            // Wait up to 8s for Camera2 + MediaCodec to produce CSD (VPS/SPS/PPS) config
            val deadline = SystemClock.elapsedRealtime() + 8_000L
            var cfg: ByteArray? = null
            var polls = 0
            while (currentCoroutineContext().isActive && !socket.isClosed && SystemClock.elapsedRealtime() < deadline) {
                cfg = getCodecConfig()
                if (cfg != null && cfg.isNotEmpty()) break
                polls++
                if (polls % 50 == 0) {
                    WireDiagnostics.log("ENC", "Waiting for $label CSD config for $remoteIp (${SystemClock.elapsedRealtime() - connectMs}ms)")
                }
                delay(15L)
            }
            if (cfg == null || cfg.isEmpty()) {
                disconnectReason = "timeout waiting for $label CSD config (8s)"
                return
            }

            writeStreamPacket(out, hdr, NO_PTS, cfg)
            var sentConfigGen = getCodecConfigGen()
            WireDiagnostics.log("TX", "$remoteIp sent $label config gen=$sentConfigGen pts=-1 size=${cfg.size}B (+${SystemClock.elapsedRealtime() - connectMs}ms)")
            onRequestKeyFrame()

            var waitingForKey = true
            var loggedFirstFrame = false
            var lastSeq = -1L
            var idleCount = 0

            var lastKeyReqMs = connectMs
            while (currentCoroutineContext().isActive && !socket.isClosed && socket.isConnected && !socket.isOutputShutdown) {
                val pkt = withTimeoutOrNull(1_500L) { inbox.receive() }
                if (pkt == null) {
                    idleCount++
                    onRequestKeyFrame()
                    lastKeyReqMs = SystemClock.elapsedRealtime()
                    WireDiagnostics.log("WAIT", "$remoteIp no $label frame in 1.5s (idle=$idleCount)")
                    if (idleCount >= 6) {
                        disconnectReason = "encoder idle timeout (9s no frame)"
                        break
                    }
                    continue
                }
                idleCount = 0

                // Resolution / FPS / codec changed mid-session: ALWAYS emit fresh SPS/PPS/VPS config
                // packet (pts=-1L) before the next IDR so FFmpeg/DroidCam never decodes with stale CSD (grey screen)!
                if (pkt.configGen > 0L && pkt.configGen != sentConfigGen) {
                    val freshCfg = pkt.configBytes ?: getCodecConfig()
                    if (freshCfg != null && freshCfg.isNotEmpty()) {
                        try {
                            writeStreamPacket(out, hdr, NO_PTS, freshCfg)
                            sentConfigGen = pkt.configGen
                            waitingForKey = true
                            onRequestKeyFrame()
                            lastKeyReqMs = SystemClock.elapsedRealtime()
                            WireDiagnostics.log("TX", "$remoteIp RESYNC $label config gen=$sentConfigGen size=${freshCfg.size}B")
                        } catch (ioe: IOException) {
                            disconnectReason = "IOException on config resync: ${ioe.message}"
                            break
                        }
                    }
                    if (!pkt.isKeyFrame) continue
                }

                if (lastSeq >= 0L && pkt.sequence > lastSeq + 1L && !pkt.isKeyFrame) {
                    waitingForKey = true
                    onRequestKeyFrame()
                    lastKeyReqMs = SystemClock.elapsedRealtime()
                    lastSeq = pkt.sequence
                    continue
                }
                lastSeq = pkt.sequence

                if (waitingForKey) {
                    if (!pkt.isKeyFrame) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastKeyReqMs >= 250L) {
                            onRequestKeyFrame()
                            lastKeyReqMs = now
                        }
                        continue
                    }
                    waitingForKey = false
                }

                try {
                    writeStreamPacket(out, hdr, pkt.ptsUs, pkt.bytes)
                } catch (se: SocketException) {
                    disconnectReason = "SocketException: ${se.message}"
                    break
                } catch (ioe: IOException) {
                    disconnectReason = "IOException: ${ioe.message}"
                    break
                }

                if (!loggedFirstFrame) {
                    loggedFirstFrame = true
                    WireDiagnostics.log(
                        "TX",
                        "$remoteIp FIRST $label IDR frame pts=${pkt.ptsUs}us size=${pkt.bytes.size}B (+${SystemClock.elapsedRealtime() - connectMs}ms)"
                    )
                }
                framesWindow.incrementAndGet()
                bytesWindow.addAndGet(pkt.bytes.size.toLong())
            }
        } catch (e: Exception) {
            disconnectReason = "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            feeder.cancel()
            encodedSockets.remove(socket)
            droidCamSockets.remove(socket)
            closeSocketQuietly(socket)
            WireDiagnostics.log("DISC", "$remoteIp $label disconnected after ${SystemClock.elapsedRealtime() - connectMs}ms ($disconnectReason)")
            if (!hasActiveVideoClients()) {
                framesWindow.set(0)
                bytesWindow.set(0L)
            }
            notifyChanged()
        }
    }

    private suspend fun streamDroidCamMjpeg(socket: Socket, out: OutputStream, remoteIp: String) {
        lastClientIp.set(remoteIp)
        mjpegSockets.add(socket)
        droidCamSockets.add(socket)
        if (mjpegSockets.size == 1 && encodedSockets.isEmpty()) streamStartUs.set(-1L)

        val inbox = Channel<EncodedPacket>(capacity = 2, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val feeder = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            mjpegFlow.collect { inbox.trySend(it) }
        }
        val hdr = ByteArray(12)
        val connectMs = SystemClock.elapsedRealtime()
        notifyChanged()

        var reason = "loop exited"
        var loggedFirst = false
        try {
            var idle = 0
            while (currentCoroutineContext().isActive && !socket.isClosed && socket.isConnected && !socket.isOutputShutdown) {
                val pkt = withTimeoutOrNull(1_500L) { inbox.receive() }
                if (pkt == null) {
                    if (++idle >= 6) {
                        reason = "MJPEG idle timeout"
                        break
                    }
                    continue
                }
                idle = 0
                try {
                    writeStreamPacket(out, hdr, pkt.ptsUs, pkt.bytes)
                } catch (e: IOException) {
                    reason = "${e.javaClass.simpleName}: ${e.message}"
                    break
                }
                if (!loggedFirst) {
                    loggedFirst = true
                    WireDiagnostics.log("TX", "$remoteIp FIRST MJPEG frame pts=${pkt.ptsUs}us size=${pkt.bytes.size}B (+${SystemClock.elapsedRealtime() - connectMs}ms)")
                }
                framesWindow.incrementAndGet()
                bytesWindow.addAndGet(pkt.bytes.size.toLong())
            }
        } finally {
            feeder.cancel()
            mjpegSockets.remove(socket)
            droidCamSockets.remove(socket)
            closeSocketQuietly(socket)
            WireDiagnostics.log("DISC", "$remoteIp MJPEG disconnected after ${SystemClock.elapsedRealtime() - connectMs}ms ($reason)")
            notifyChanged()
        }
    }

    private suspend fun streamDroidCamAudio(socket: Socket, out: OutputStream, remoteIp: String) {
        socket.soTimeout = 0
        lastClientIp.set(remoteIp)
        audioSockets.add(socket)
        val inbox = Channel<EncodedPacket>(capacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val feeder = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            audioFlow.collect { inbox.trySend(it) }
        }
        val hdr = ByteArray(12)
        notifyChanged()

        try {
            val deadline = SystemClock.elapsedRealtime() + 3_000L
            var cfg: ByteArray? = null
            while (currentCoroutineContext().isActive && !socket.isClosed && SystemClock.elapsedRealtime() < deadline) {
                cfg = getAudioConfig()
                if (cfg != null && cfg.isNotEmpty()) break
                delay(20L)
            }
            if (cfg == null || cfg.isEmpty()) {
                WireDiagnostics.log("AUD", "$remoteIp audio dropped (Mic OFF or no AAC config)")
                return
            }
            writeStreamPacket(out, hdr, NO_PTS, cfg)
            WireDiagnostics.log("AUD", "$remoteIp sent AAC config size=${cfg.size}B")

            while (currentCoroutineContext().isActive && !socket.isClosed && socket.isConnected && !socket.isOutputShutdown) {
                val pkt = withTimeoutOrNull(1_000L) { inbox.receive() } ?: continue
                try {
                    writeStreamPacket(out, hdr, pkt.ptsUs, pkt.bytes)
                } catch (_: IOException) {
                    break
                }
            }
        } finally {
            feeder.cancel()
            audioSockets.remove(socket)
            closeSocketQuietly(socket)
            notifyChanged()
        }
    }

    private suspend fun streamHttpAnnexB(socket: Socket, out: OutputStream, remoteIp: String) {
        lastClientIp.set(remoteIp)
        encodedSockets.add(socket)
        val inbox = Channel<EncodedPacket>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val feeder = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            encodedFlow.collect { inbox.trySend(it) }
        }
        notifyChanged()

        try {
            out.write(
                ("HTTP/1.1 200 OK\r\nServer: PrismCam/4.1\r\nAccess-Control-Allow-Origin: *\r\n" +
                    "Cache-Control: no-cache, no-store\r\nConnection: close\r\nContent-Type: video/h264\r\n\r\n")
                    .toByteArray(StandardCharsets.US_ASCII)
            )
            out.flush()
            onRequestKeyFrame()

            var waitingForKey = true
            var sentConfig = false
            while (currentCoroutineContext().isActive && !socket.isClosed && !socket.isOutputShutdown) {
                val pkt = withTimeoutOrNull(1_500L) { inbox.receive() }
                if (pkt == null) {
                    onRequestKeyFrame()
                    continue
                }
                if (waitingForKey) {
                    if (!pkt.isKeyFrame) continue
                    waitingForKey = false
                }
                try {
                    if (!sentConfig || pkt.isKeyFrame) {
                        getCodecConfig()?.let { out.write(it) }
                        sentConfig = true
                    }
                    out.write(pkt.bytes)
                    out.flush()
                } catch (_: IOException) {
                    break
                }
                framesWindow.incrementAndGet()
                bytesWindow.addAndGet(pkt.bytes.size.toLong())
            }
        } finally {
            feeder.cancel()
            encodedSockets.remove(socket)
            closeSocketQuietly(socket)
            notifyChanged()
        }
    }

    private suspend fun streamHttpMultipartMjpeg(socket: Socket, out: OutputStream, remoteIp: String) {
        lastClientIp.set(remoteIp)
        mjpegSockets.add(socket)
        val inbox = Channel<EncodedPacket>(capacity = 2, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val feeder = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            mjpegFlow.collect { inbox.trySend(it) }
        }
        notifyChanged()

        try {
            out.write(
                ("HTTP/1.1 200 OK\r\nServer: PrismCam/4.1\r\nAccess-Control-Allow-Origin: *\r\n" +
                    "Cache-Control: no-cache, no-store\r\nConnection: close\r\n" +
                    "Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n\r\n")
                    .toByteArray(StandardCharsets.US_ASCII)
            )
            out.flush()
            while (currentCoroutineContext().isActive && !socket.isClosed && !socket.isOutputShutdown) {
                val pkt = withTimeoutOrNull(1_500L) { inbox.receive() } ?: continue
                val ph = "--$BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${pkt.bytes.size}\r\n\r\n"
                    .toByteArray(StandardCharsets.US_ASCII)
                try {
                    out.write(ph)
                    out.write(pkt.bytes)
                    out.write(CRLF)
                    out.flush()
                } catch (_: IOException) {
                    break
                }
                framesWindow.incrementAndGet()
                bytesWindow.addAndGet(pkt.bytes.size.toLong())
            }
        } finally {
            feeder.cancel()
            mjpegSockets.remove(socket)
            closeSocketQuietly(socket)
            notifyChanged()
        }
    }

    private fun parseDroidCamParams(path: String): Pair<Size?, Int?> {
        val szM = DROIDCAM_SIZE_REGEX.find(path)
        val sz = szM?.let {
            val a = it.groupValues[1].toIntOrNull() ?: 0
            val b = it.groupValues[2].toIntOrNull() ?: 0
            val w = maxOf(a, b)
            val h = minOf(a, b)
            if (w in 320..3840 && h in 240..2160) Size(w, h) else null
        }
        val fps = DROIDCAM_FPS_REGEX.find(path)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return sz to fps
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        }.toMap()
    }

    private fun writeSimpleResponse(out: OutputStream, status: String, contentType: String, bodyText: String) {
        val body = bodyText.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        out.write(header)
        out.write(body)
        out.flush()
    }

    private fun pruneDeadSockets() {
        var changed = false
        for (set in listOf(encodedSockets, mjpegSockets, audioSockets, droidCamSockets)) {
            val it = set.iterator()
            while (it.hasNext()) {
                val s = it.next()
                if (s.isClosed || !s.isConnected || s.isOutputShutdown) {
                    it.remove()
                    closeSocketQuietly(s)
                    changed = true
                }
            }
        }
        if (changed) notifyChanged()
    }

    private fun notifyChanged() {
        val enc = encodedSockets.size
        val mjpg = mjpegSockets.size
        val aud = audioSockets.size
        emitImmediateState(serverSocket?.isClosed == false)
        onClientCountChanged(enc + mjpg, enc, mjpg, aud)
    }

    private fun emitImmediateState(isRunning: Boolean) {
        val enc = encodedSockets.size
        val mjpg = mjpegSockets.size
        val aud = audioSockets.size
        val total = enc + mjpg
        _metrics.value = _metrics.value.copy(
            isRunning = isRunning,
            connectedClients = total,
            droidCamClients = droidCamSockets.size,
            audioClients = aud,
            encodedClients = enc,
            mjpegClients = mjpg,
            lastClientIp = if (total > 0 || aud > 0) lastClientIp.get() else null,
            servedFps = if (total > 0) _metrics.value.servedFps else 0,
            bitrateMbps = if (total > 0) _metrics.value.bitrateMbps else 0f,
            latencyMs = if (total > 0) _metrics.value.latencyMs else 0
        )
    }

    private fun clearAllClients() {
        for (set in listOf(encodedSockets, mjpegSockets, audioSockets, droidCamSockets)) {
            val it = set.iterator()
            while (it.hasNext()) {
                val s = it.next()
                it.remove()
                closeSocketQuietly(s)
            }
        }
    }

    private fun closeSocketQuietly(socket: Socket) {
        try { socket.close() } catch (_: Exception) {}
    }

    private fun closeServerSocket() {
        try { serverSocket?.close() } catch (_: Exception) {} finally { serverSocket = null }
    }

    fun stop() {
        acceptJob?.cancel()
        metricsJob?.cancel()
        acceptJob = null
        metricsJob = null
        clearAllClients()
        closeServerSocket()
        emitImmediateState(false)
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val BOUNDARY = "frame"
        private const val NO_PTS = -1L
        private val CRLF = "\r\n".toByteArray(StandardCharsets.US_ASCII)
        private val DROIDCAM_VIDEO_PATH_REGEX = Regex("""^/v[1-5]/video/""", RegexOption.IGNORE_CASE)
        private val DROIDCAM_SIZE_REGEX = Regex("""(\d{3,4})x(\d{3,4})""")
        private val DROIDCAM_FPS_REGEX = Regex("""/(24|25|30|50|60|120|240)(?:/|$)""")
    }
}
