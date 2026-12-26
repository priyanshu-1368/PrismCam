package com.prismcam.app.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.SurfaceTexture
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Size
import android.view.TextureView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.prismcam.app.MainActivity
import com.prismcam.app.PrismCamApp
import com.prismcam.app.engine.AacAudioEncoder
import com.prismcam.app.engine.AudioLevelMonitor
import com.prismcam.app.engine.CameraStreamEngine
import com.prismcam.app.engine.DroidCamStreamServer
import com.prismcam.app.engine.MdnsResponder
import com.prismcam.app.engine.ScreenCaptureEngine
import com.prismcam.app.engine.VideoHardwareEncoder
import com.prismcam.app.engine.WebControlServer
import com.prismcam.app.engine.WireDiagnostics
import com.prismcam.app.model.AntiBandingMode
import com.prismcam.app.model.FocusMode
import com.prismcam.app.model.PrismThemeId
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.model.StreamSource
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.model.VideoCodec
import com.prismcam.app.model.WhiteBalancePreset
import com.prismcam.app.util.BatteryMonitor
import com.prismcam.app.util.NetworkUtils
import com.prismcam.app.util.ThemePreferences
import com.prismcam.app.util.WebAuthPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class PrismCamService : LifecycleService() {

    inner class LocalBinder : Binder() {
        fun getService(): PrismCamService = this@PrismCamService
    }

    private val binder = LocalBinder()

    private lateinit var videoEncoder: VideoHardwareEncoder
    private lateinit var cameraEngine: CameraStreamEngine
    private lateinit var screenEngine: ScreenCaptureEngine
    private lateinit var aacEncoder: AacAudioEncoder
    private lateinit var streamServer: DroidCamStreamServer
    private lateinit var webServer: WebControlServer
    private lateinit var mdnsResponder: MdnsResponder
    private lateinit var audioMonitor: AudioLevelMonitor

    private var serverMetricsJob: Job? = null
    private var idleStopJob: Job? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile private var isTestCameraActive = false
    @Volatile private var isServerPaused = false
    @Volatile private var webPin: String = ""
    @Volatile private var lastAudioEmitMs = 0L
    @Volatile private var clientCodecOverride: VideoCodec? = null
    @Volatile private var clientSizeOverride: Size? = null
    @Volatile private var clientFpsOverride: Int? = null
    @Volatile private var cachedProjectionCode: Int = 0
    @Volatile private var cachedProjectionData: Intent? = null

    private val _config = MutableStateFlow(StreamConfig(micMuted = true)) // Strictly OFF by default
    val config: StateFlow<StreamConfig> = _config.asStateFlow()

    private val _telemetry = MutableStateFlow(
        StreamTelemetry(localIp = NetworkUtils.getLocalIpAddress())
    )
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    override fun onCreate() {
        super.onCreate()

        videoEncoder = VideoHardwareEncoder(
            onEncodedChunk = { bytes, _, isKey, latencyMs, configGen, configBytes ->
                streamServer.publishEncodedFrame(bytes, isKey, latencyMs, configGen, configBytes)
            },
            onCodecConfigReady = { _, _ -> }
        )

        audioMonitor = AudioLevelMonitor(this).apply { setMuted(true) }

        aacEncoder = AacAudioEncoder(
            onConfigReady = { _ -> },
            onEncodedAudio = { bytes, _ ->
                streamServer.publishAudioFrame(bytes)
            }
        )

        cameraEngine = CameraStreamEngine(
            context = this,
            videoEncoder = videoEncoder,
            hasMjpegConsumers = { streamServer.hasMjpegClients() },
            onEncodedMjpeg = { jpeg, latencyMs ->
                streamServer.publishMjpegFrame(jpeg, latencyMs)
            },
            onCapabilitiesChanged = { caps ->
                _telemetry.update {
                    it.copy(
                        hasTorch = caps.hasTorch,
                        exposureRange = caps.exposureRange,
                        minFocusDistance = caps.minFocusDistance,
                        minZoomRatio = caps.minZoomRatio,
                        maxZoomRatio = caps.maxZoomRatio,
                        regularMaxFps = caps.regularMaxFps,
                        highSpeedMaxFps = caps.highSpeedMaxFps,
                        activeMaxFps = maxOf(caps.regularMaxFps, caps.highSpeedMaxFps),
                        hdrSupported = caps.hdrSupported,
                        hevcSupported = caps.hevcSupported,
                        hdrStatusNote = caps.hdrStatusNote,
                        isHdrActive = caps.isHdrActive,
                        availableLenses = caps.availableLenses
                    )
                }
                syncServerMeta()
            }
        )

        screenEngine = ScreenCaptureEngine(
            context = this,
            videoEncoder = videoEncoder,
            hasMjpegConsumers = { streamServer.hasMjpegClients() },
            onEncodedMjpeg = { jpeg, latencyMs ->
                streamServer.publishMjpegFrame(jpeg, latencyMs)
            },
            onProjectionStopped = {
                lifecycleScope.launch(Dispatchers.Main) {
                    cachedProjectionCode = 0
                    cachedProjectionData = null
                    if (_config.value.source == StreamSource.SCREEN) {
                        _config.update { it.copy(source = StreamSource.CAMERA) }
                        if (streamServer.hasActiveVideoClients()) {
                            handleClientCountChanged(
                                streamServer.metrics.value.connectedClients,
                                streamServer.metrics.value.encodedClients,
                                streamServer.metrics.value.mjpegClients,
                                streamServer.metrics.value.audioClients
                            )
                        } else {
                            videoEncoder.stop()
                            aacEncoder.stop()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                        }
                        _telemetry.update { it.copy(isScreenSharing = false, activeSource = StreamSource.CAMERA) }
                    }
                }
            }
        )

        val savedTheme = ThemePreferences.loadTheme(this)
        _config.value = _config.value.copy(theme = savedTheme)
        webPin = WebAuthPreferences.getOrCreatePin(this)

        val (dispW, dispH) = screenEngine.getDisplaySize()
        _telemetry.update {
            it.copy(
                screenWidth = dispW,
                screenHeight = dispH,
                webPin = webPin
            )
        }

        streamServer = createStreamServer(_config.value.port)
        webServer = createWebServer(_config.value.webControlPort, _config.value.webLocalhostOnly)
        mdnsResponder = MdnsResponder(this, _config.value.port)

        observeTelemetry()
        registerNetworkCallback()
        cameraEngine.probeCapabilities(_config.value)
        syncServerMeta()
        streamServer.start()
        if (_config.value.mdnsEnabled) {
            mdnsResponder.start()
        }
        if (_config.value.webControlEnabled) {
            webServer.start()
            _telemetry.update { it.copy(isWebServerRunning = true) }
        }
        WireDiagnostics.log("SVC", "PrismCamService v4.3 ready (DroidCam :${_config.value.port}, Web :${_config.value.webControlPort} enabled=${_config.value.webControlEnabled}, mDNS=${_config.value.mdnsEnabled}, theme=${savedTheme.displayName})")
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP_STREAM) {
            pauseServer()
        }
        return START_STICKY
    }

    private fun createStreamServer(port: Int): DroidCamStreamServer = DroidCamStreamServer(
        port = port,
        onClientCountChanged = { totalVid, encoded, mjpeg, audio ->
            lifecycleScope.launch(Dispatchers.Main) {
                handleClientCountChanged(totalVid, encoded, mjpeg, audio)
            }
        },
        onStreamRequestHint = { reqCodec, reqSize, reqFps ->
            clientCodecOverride = reqCodec
            if (reqSize != null) clientSizeOverride = reqSize
            if (reqFps != null) clientFpsOverride = reqFps.coerceIn(15, 240)
        },
        onRequestKeyFrame = {
            videoEncoder.requestKeyFrame()
        },
        getCodecConfig = {
            videoEncoder.codecConfig
        },
        getCodecConfigGen = {
            videoEncoder.currentConfigGen
        },
        getAudioConfig = {
            aacEncoder.audioConfig
        },
        onRemoteControl = { action, value ->
            handleRemoteControl(action, value).first
        }
    )

    private fun createWebServer(port: Int, localhostOnly: Boolean): WebControlServer = WebControlServer(
        context = this,
        port = port,
        localhostOnly = localhostOnly,
        getPin = { webPin },
        getThemeName = { _config.value.theme.displayName },
        getStateJson = { buildWebStateJson() },
        onControl = { action, value -> handleRemoteControl(action, value) },
        onSessionsChanged = { count -> _telemetry.update { it.copy(webActiveSessions = count) } }
    )

    private fun handleClientCountChanged(totalVid: Int, encoded: Int, mjpeg: Int, audio: Int) {
        if (isServerPaused) return
        val cfg = _config.value
        if (totalVid > 0) {
            idleStopJob?.cancel()
            idleStopJob = null
            val activeCodec = when {
                encoded > 0 -> clientCodecOverride?.takeIf { it.isHardwareEncoded }
                    ?: if (cfg.codec.isHardwareEncoded) cfg.codec else VideoCodec.H264
                mjpeg > 0 -> VideoCodec.MJPEG
                else -> cfg.codec
            }

            if (cfg.source == StreamSource.SCREEN && cachedProjectionData != null) {
                isTestCameraActive = false
                cameraEngine.stop()
                promoteToForeground(isScreen = true)
                acquireLocks()
                if (!screenEngine.isRunning()) {
                    screenEngine.start(cachedProjectionCode, cachedProjectionData!!, cfg, activeCodec)
                }
                startAudioIfNeeded(audio, isScreen = true)
                syncServerMeta(streamingOverride = true, codecOverride = activeCodec)
                _telemetry.update {
                    it.copy(
                        isStreaming = true,
                        isScreenSharing = screenEngine.isRunning(),
                        isCameraActive = false,
                        activeSource = StreamSource.SCREEN,
                        activeCodec = activeCodec,
                        connectedClients = totalVid,
                        droidCamClients = streamServer.metrics.value.droidCamClients,
                        audioClients = audio,
                        statusMessage = "SCREEN LIVE"
                    )
                }
                return
            }

            if (!hasCameraPermission()) {
                _telemetry.update { it.copy(connectedClients = totalVid, statusMessage = "NO CAMERA PERMISSION") }
                return
            }

            isTestCameraActive = false
            screenEngine.stop()
            promoteToForeground(isScreen = false)
            acquireLocks()
            cameraEngine.setStreamingEnabled(true)
            cameraEngine.start(
                config = cfg,
                withStream = true,
                streamCodec = activeCodec,
                sizeOverride = clientSizeOverride,
                fpsOverride = clientFpsOverride
            )
            startAudioIfNeeded(audio, isScreen = false)
            syncServerMeta(streamingOverride = true, codecOverride = activeCodec)
            _telemetry.update {
                it.copy(
                    isStreaming = true,
                    isTestCameraActive = false,
                    isCameraActive = true,
                    isScreenSharing = false,
                    activeSource = StreamSource.CAMERA,
                    activeCodec = activeCodec,
                    connectedClients = totalVid,
                    droidCamClients = streamServer.metrics.value.droidCamClients,
                    audioClients = audio,
                    statusMessage = "LIVE"
                )
            }
        } else {
            // Immediate telemetry reset for UI accuracy, with a 1.5s graceful holdoff before
            // tearing down Camera2/MediaCodec so rapid DroidCam reconnect handshakes never thrash.
            syncServerMeta(streamingOverride = false)
            _telemetry.update {
                it.copy(
                    isStreaming = false,
                    connectedClients = 0,
                    droidCamClients = 0,
                    audioClients = audio,
                    lastClientIp = null,
                    activeFps = 0,
                    bitrateMbps = 0f,
                    latencyMs = 0,
                    statusMessage = if (isTestCameraActive) "PREVIEW" else "WAITING"
                )
            }
            idleStopJob?.cancel()
            idleStopJob = lifecycleScope.launch(Dispatchers.Main) {
                delay(1500L)
                if (streamServer.hasActiveVideoClients()) return@launch
                WireDiagnostics.log("SVC", "Idle 1.5s — stopping Camera2 & encoder cleanly")
                clientCodecOverride = null
                clientSizeOverride = null
                clientFpsOverride = null
                cameraEngine.setStreamingEnabled(false)
                aacEncoder.stop()
                audioMonitor.stop()
                if (!isTestCameraActive) {
                    cameraEngine.stop()
                }
                val latestCfg = _config.value
                if (latestCfg.source != StreamSource.SCREEN || !screenEngine.isRunning()) {
                    screenEngine.stop()
                    releaseLocks()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
                _telemetry.update {
                    it.copy(
                        isCameraActive = isTestCameraActive,
                        isScreenSharing = screenEngine.isRunning(),
                        isHdrActive = false,
                        statusMessage = if (isTestCameraActive) "PREVIEW" else "WAITING"
                    )
                }
            }
        }
    }

    private fun startAudioIfNeeded(audioClients: Int, isScreen: Boolean) {
        val cfg = _config.value
        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!cfg.micMuted && hasMicPerm) {
            audioMonitor.setMuted(false)
            audioMonitor.start()
        } else {
            audioMonitor.setMuted(true)
            audioMonitor.stop()
        }
        val shouldStreamAac = audioClients > 0 && ((isScreen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) || (!cfg.micMuted && hasMicPerm))
        if (shouldStreamAac) {
            aacEncoder.start(mediaProjection = screenEngine.getProjection(), useDeviceAudio = isScreen)
        } else {
            aacEncoder.stop()
        }
    }

    fun startScreenShareWithProjection(resultCode: Int, data: Intent) {
        cachedProjectionCode = resultCode
        cachedProjectionData = data
        isTestCameraActive = false
        cameraEngine.stop()
        _config.update { it.copy(source = StreamSource.SCREEN, hdrEnabled = false, oledSaverEnabled = false) }
        val cfg = _config.value
        promoteToForeground(isScreen = true)
        acquireLocks()
        val ok = screenEngine.start(resultCode, data, cfg, cfg.codec)
        if (ok && streamServer.hasAudioClients()) {
            startAudioIfNeeded(streamServer.metrics.value.audioClients, isScreen = true)
        }
        _telemetry.update {
            it.copy(
                isScreenSharing = ok,
                isCameraActive = false,
                activeSource = if (ok) StreamSource.SCREEN else StreamSource.CAMERA,
                statusMessage = if (ok) "SCREEN READY" else "WAITING"
            )
        }
        if (!ok) {
            cachedProjectionCode = 0
            cachedProjectionData = null
            _config.update { it.copy(source = StreamSource.CAMERA) }
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        syncServerMeta()
    }

    fun switchToCameraSource() {
        screenEngine.stop()
        cachedProjectionCode = 0
        cachedProjectionData = null
        _config.update { it.copy(source = StreamSource.CAMERA) }
        _telemetry.update { it.copy(isScreenSharing = false, activeSource = StreamSource.CAMERA) }
        if (streamServer.hasActiveVideoClients() && hasCameraPermission()) {
            handleClientCountChanged(
                streamServer.metrics.value.connectedClients,
                streamServer.metrics.value.encodedClients,
                streamServer.metrics.value.mjpegClients,
                streamServer.metrics.value.audioClients
            )
        } else {
            releaseLocks()
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        cameraEngine.probeCapabilities(_config.value)
        syncServerMeta()
    }

    fun hasScreenProjectionConsent(): Boolean = cachedProjectionData != null

    fun updatePort(newPort: Int): Boolean {
        if (newPort !in 1024..65535) return false
        if (newPort == _config.value.port && streamServer.metrics.value.isRunning && !isServerPaused) return true
        _config.update { it.copy(port = newPort) }
        isServerPaused = false
        idleStopJob?.cancel()
        idleStopJob = null
        try { streamServer.release() } catch (_: Exception) {}
        try { mdnsResponder.stop() } catch (_: Exception) {}
        streamServer = createStreamServer(newPort)
        mdnsResponder = MdnsResponder(this, newPort)
        observeServerMetrics()
        syncServerMeta(streamingOverride = false)
        streamServer.start()
        if (_config.value.mdnsEnabled) {
            mdnsResponder.start()
        }
        WireDiagnostics.log("SVC", "DroidCam listener restarted on port $newPort (mDNS=${_config.value.mdnsEnabled})")
        _telemetry.update { it.copy(isServerRunning = true, isServerPaused = false, connectedClients = 0, isStreaming = false, statusMessage = "WAITING") }
        return true
    }

    fun updateMdnsEnabled(enabled: Boolean) {
        _config.update { it.copy(mdnsEnabled = enabled) }
        if (enabled && !isServerPaused) {
            mdnsResponder.start()
        } else {
            mdnsResponder.stop()
            if (!enabled) WireDiagnostics.log("mDNS", "Disabled by user")
        }
        syncServerMeta()
    }

    fun updateWebControl(
        enabled: Boolean,
        newPort: Int = _config.value.webControlPort,
        localhostOnly: Boolean = _config.value.webLocalhostOnly
    ): Boolean {
        if (newPort !in 1024..65535) return false
        if (newPort == _config.value.port) return false // keep isolated from DroidCam video port
        val bindChanged = newPort != _config.value.webControlPort || localhostOnly != _config.value.webLocalhostOnly
        _config.update {
            it.copy(
                webControlEnabled = enabled,
                webControlPort = newPort,
                webLocalhostOnly = localhostOnly
            )
        }
        if (!enabled) {
            webServer.stop()
            _telemetry.update { it.copy(isWebServerRunning = false, webActiveSessions = 0) }
        } else if (bindChanged || !webServer.isRunning) {
            try { webServer.release() } catch (_: Exception) {}
            webServer = createWebServer(newPort, localhostOnly)
            webServer.start()
            _telemetry.update { it.copy(isWebServerRunning = true, webActiveSessions = 0) }
        }
        syncServerMeta()
        return true
    }

    fun regenerateWebPin(): String {
        val fresh = WebAuthPreferences.regeneratePin(this)
        webPin = fresh
        webServer.revokeAllSessions()
        _telemetry.update { it.copy(webPin = fresh, webActiveSessions = 0) }
        WireDiagnostics.log("WEB", "PIN regenerated and all browser sessions revoked")
        return fresh
    }

    fun setCustomWebPin(pin: String): Boolean {
        val clean = pin.trim()
        if (clean.length !in 4..16) return false
        if (!WebAuthPreferences.savePin(this, clean)) return false
        webPin = clean
        webServer.revokeAllSessions()
        _telemetry.update { it.copy(webPin = clean, webActiveSessions = 0) }
        WireDiagnostics.log("WEB", "Custom PIN updated and all browser sessions revoked")
        return true
    }

    fun revokeWebSessions() {
        webServer.revokeAllSessions()
        _telemetry.update { it.copy(webActiveSessions = 0) }
    }

    private fun observeServerMetrics() {
        serverMetricsJob?.cancel()
        serverMetricsJob = lifecycleScope.launch {
            streamServer.metrics.collectLatest { m ->
                _telemetry.update { cur ->
                    if (isServerPaused) {
                        cur.copy(
                            isServerRunning = false,
                            isServerPaused = true,
                            isStreaming = false,
                            connectedClients = 0,
                            droidCamClients = 0,
                            audioClients = 0,
                            lastClientIp = null,
                            activeFps = 0,
                            bitrateMbps = 0f,
                            latencyMs = 0,
                            statusMessage = "PAUSED"
                        )
                    } else {
                        val live = m.connectedClients > 0
                        cur.copy(
                            isServerRunning = m.isRunning,
                            isServerPaused = false,
                            connectedClients = m.connectedClients,
                            droidCamClients = m.droidCamClients,
                            audioClients = m.audioClients,
                            lastClientIp = if (live || m.audioClients > 0) m.lastClientIp else null,
                            activeFps = if (live) m.servedFps else 0,
                            bitrateMbps = if (live) m.bitrateMbps else 0f,
                            latencyMs = if (live) m.latencyMs else 0,
                            isStreaming = live,
                            statusMessage = when {
                                live && _config.value.source == StreamSource.SCREEN -> "SCREEN LIVE"
                                live -> "LIVE"
                                screenEngine.isRunning() -> "SCREEN READY"
                                isTestCameraActive -> "PREVIEW"
                                else -> "WAITING"
                            }
                        )
                    }
                }
            }
        }
    }

    private fun observeTelemetry() {
        observeServerMetrics()
        lifecycleScope.launch {
            audioMonitor.state.collectLatest { audio ->
                val now = System.currentTimeMillis()
                if (now - lastAudioEmitMs < 1000L) return@collectLatest
                lastAudioEmitMs = now
                _telemetry.update { it.copy(audioLevel = audio.level, waveformBars = audio.bars) }
            }
        }
        lifecycleScope.launch {
            BatteryMonitor.observe(this@PrismCamService).collectLatest { bat ->
                _telemetry.update {
                    it.copy(batteryPercent = bat.percent, isCharging = bat.isCharging, temperatureC = bat.temperatureC)
                }
                syncServerMeta()
            }
        }
        lifecycleScope.launch {
            while (isActive) {
                refreshNetworkIp()
                delay(15000L)
            }
        }
    }

    private fun registerNetworkCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivityManager = cm
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refreshNetworkIp()
                override fun onLost(network: Network) = refreshNetworkIp()
                override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) = refreshNetworkIp()
                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = refreshNetworkIp()
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        } catch (e: Exception) {
            WireDiagnostics.log("NET", "NetworkCallback unavailable: ${e.message}")
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        try {
            connectivityManager?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {}
        networkCallback = null
    }

    private fun handleRemoteControl(action: String, value: String?): Pair<Boolean, String> {
        return when (action) {
            "flip" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    val cur = _config.value
                    val nextFront = !cur.useFrontCamera
                    val lensId = _telemetry.value.availableLenses.firstOrNull {
                        it.facing == if (nextFront) "front" else "back"
                    }?.id ?: if (nextFront) "front" else "back"
                    updateConfig { it.copy(useFrontCamera = nextFront, selectedCameraId = lensId, torchEnabled = false, focusLocked = false) }
                }
                true to "Camera flipped"
            }
            "lens" -> {
                val id = value ?: return false to "Missing lens ID"
                lifecycleScope.launch(Dispatchers.Main) {
                    val lens = _telemetry.value.availableLenses.firstOrNull { it.id == id }
                    updateConfig {
                        it.copy(
                            selectedCameraId = id,
                            useFrontCamera = lens?.facing == "front",
                            torchEnabled = if (lens?.facing == "front") false else it.torchEnabled
                        )
                    }
                }
                true to "Lens updated"
            }
            "flash", "torch" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(torchEnabled = !it.torchEnabled) }
                }
                true to "Torch toggled"
            }
            "mirror" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(mirrorEnabled = !it.mirrorEnabled) }
                }
                true to "Mirror toggled"
            }
            "rotate" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(landscapeLock = !it.landscapeLock) }
                }
                true to "Rotation toggled"
            }
            "oled" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(oledSaverEnabled = !it.oledSaverEnabled) }
                }
                true to "OLED blackout toggled"
            }
            "mic" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(micMuted = !it.micMuted) }
                }
                true to "Microphone toggled"
            }
            "af" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(focusMode = FocusMode.AUTO, focusLocked = false) }
                    tapToFocus(0.5f, 0.5f, false)
                }
                true to "Auto focus triggered"
            }
            "zoom" -> {
                val z = value?.toFloatOrNull() ?: return false to "Invalid zoom"
                lifecycleScope.launch(Dispatchers.Main) { setZoomRatio(z) }
                true to "Zoom ${String.format("%.2fx", z)}"
            }
            "ev" -> {
                val ev = value?.toFloatOrNull() ?: return false to "Invalid EV"
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(exposureEv = ev.coerceIn(-2.0f, 2.0f)) }
                }
                true to "Exposure updated"
            }
            "antibanding" -> {
                val mode = AntiBandingMode.fromWire(value)
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(antiBanding = mode) }
                }
                true to "Anti-banding: ${mode.label}"
            }
            "wb" -> {
                val preset = WhiteBalancePreset.fromWire(value)
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(whiteBalance = preset) }
                }
                true to "WB: ${preset.label}"
            }
            "focus_mode" -> {
                val fm = FocusMode.fromWire(value)
                lifecycleScope.launch(Dispatchers.Main) { updateConfig { it.copy(focusMode = fm) } }
                true to "Focus: ${fm.label}"
            }
            "manual_focus", "focus" -> {
                val d = value?.toFloatOrNull() ?: return false to "Invalid focus"
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(focusMode = FocusMode.MANUAL, manualFocusNormalized = d.coerceIn(0f, 1f)) }
                }
                true to "Manual focus updated"
            }
            "theme" -> {
                val t = PrismThemeId.fromNameOrNull(value) ?: return false to "Unknown theme"
                lifecycleScope.launch(Dispatchers.Main) { updateConfig { it.copy(theme = t) } }
                true to "Theme: ${t.displayName}"
            }
            "source" -> {
                return if (value.equals("screen", ignoreCase = true)) {
                    if (cachedProjectionData != null) {
                        lifecycleScope.launch(Dispatchers.Main) {
                            startScreenShareWithProjection(cachedProjectionCode, cachedProjectionData!!)
                        }
                        true to "Switched to Screen Share"
                    } else {
                        false to "Tap Screen Share on your phone to grant Android consent"
                    }
                } else {
                    lifecycleScope.launch(Dispatchers.Main) { switchToCameraSource() }
                    true to "Switched to Camera"
                }
            }
            "codec" -> {
                val nextCodec = VideoCodec.fromWire(value)
                if (nextCodec == VideoCodec.HEVC && !_telemetry.value.hevcSupported) {
                    return false to "HEVC not supported on this device"
                }
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig {
                        it.copy(
                            codec = nextCodec,
                            hdrEnabled = if (nextCodec == VideoCodec.HEVC) it.hdrEnabled else false
                        )
                    }
                }
                true to "Codec: ${nextCodec.label}"
            }
            "bitrate_auto" -> {
                val auto = value.equals("true", ignoreCase = true) || value == "1"
                lifecycleScope.launch(Dispatchers.Main) { updateConfig { it.copy(bitrateAuto = auto) } }
                true to if (auto) "Bitrate: Auto" else "Bitrate: Manual"
            }
            "bitrate_mbps" -> {
                val mbps = value?.toIntOrNull()?.coerceIn(2, 60) ?: return false to "Invalid bitrate"
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(bitrateAuto = false, bitrateMbps = mbps) }
                }
                true to "Bitrate: ${mbps} Mbps"
            }
            "jpeg_quality" -> {
                val q = value?.toIntOrNull()?.coerceIn(50, 100) ?: return false to "Invalid quality"
                lifecycleScope.launch(Dispatchers.Main) { updateConfig { it.copy(jpegQuality = q) } }
                true to "JPEG Quality: $q%"
            }
            "hdr" -> {
                val enable = value.equals("true", ignoreCase = true) || value == "1"
                if (enable && (!_telemetry.value.hdrSupported || _config.value.source == StreamSource.SCREEN)) {
                    return false to _telemetry.value.hdrStatusNote.ifEmpty { "HDR unavailable" }
                }
                lifecycleScope.launch(Dispatchers.Main) { updateConfig { it.copy(hdrEnabled = enable) } }
                true to if (enable) "HLG10 HDR enabled" else "HDR disabled"
            }
            "resolution" -> {
                val parts = value?.lowercase()?.split("x") ?: return false to "Invalid resolution"
                val rw = parts.getOrNull(0)?.toIntOrNull() ?: return false to "Invalid width"
                val rh = parts.getOrNull(1)?.toIntOrNull() ?: return false to "Invalid height"
                val alignedW = StreamResolution.alignToEven(maxOf(rw, rh), 320, 3840)
                val alignedH = StreamResolution.alignToEven(minOf(rw, rh), 240, 2160)
                val preset = StreamResolution.fromDimensions(alignedW, alignedH)
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig {
                        if (preset != null) {
                            it.copy(resolution = preset, useCustomResolution = false, customWidth = alignedW, customHeight = alignedH)
                        } else {
                            it.copy(useCustomResolution = true, customWidth = alignedW, customHeight = alignedH)
                        }
                    }
                }
                true to "Resolution: ${alignedW}x${alignedH}"
            }
            "fps" -> {
                val f = value?.toIntOrNull() ?: return false to "Invalid FPS"
                val clamped = f.coerceIn(15, _telemetry.value.activeMaxFps.coerceAtLeast(30))
                lifecycleScope.launch(Dispatchers.Main) { updateConfig { it.copy(targetFps = clamped) } }
                true to "Target FPS: $clamped"
            }
            "restart" -> {
                lifecycleScope.launch(Dispatchers.Main) { restartActiveStream() }
                true to "Stream restarted"
            }
            else -> false to "Unknown action: $action"
        }
    }

    private fun restartActiveStream() {
        val cfg = _config.value
        if (cfg.source == StreamSource.SCREEN && cachedProjectionData != null) {
            screenEngine.start(cachedProjectionCode, cachedProjectionData!!, cfg, cfg.codec)
        } else if (streamServer.hasActiveVideoClients() && hasCameraPermission()) {
            cameraEngine.start(cfg, withStream = true, streamCodec = cfg.codec, forceReconfigure = true)
        } else if (isTestCameraActive && hasCameraPermission()) {
            cameraEngine.start(cfg, withStream = false, forceReconfigure = true)
        }
        syncServerMeta()
    }

    private fun buildWebStateJson(): String {
        val cfg = _config.value
        val tel = _telemetry.value
        val lensesArr = JSONArray().apply {
            for (l in tel.availableLenses) {
                put(JSONObject().apply {
                    put("id", l.id)
                    put("displayName", l.displayName)
                    put("facing", l.facing)
                    put("focalLengthLabel", l.focalLengthLabel)
                    put("supportsHlg10", l.supportsHlg10)
                })
            }
        }
        return JSONObject().apply {
            put("app", "PrismCam")
            put("version", "4.3")
            put("engine", "Camera2")
            put("deviceModel", tel.deviceModel)
            put("theme", cfg.theme.displayName)
            put("isStreaming", tel.isStreaming)
            put("isHdrActive", tel.isHdrActive)
            put("statusMessage", tel.statusMessage)
            put("source", cfg.source.wireName)
            put("codec", cfg.codec.droidCamPath)
            put("codecLabel", cfg.codec.shortLabel)
            put("bitrateAuto", cfg.bitrateAuto)
            put("bitrateMbps", cfg.bitrateMbps)
            put("bitrateMbpsLive", tel.bitrateMbps.toDouble())
            put("jpegQuality", cfg.jpegQuality)
            put("hdrEnabled", cfg.hdrEnabled)
            put("hdrSupported", tel.hdrSupported)
            put("hevcSupported", tel.hevcSupported)
            put("hdrStatusNote", tel.hdrStatusNote)
            put("width", if (cfg.source == StreamSource.SCREEN) tel.screenWidth else cfg.activeWidth)
            put("height", if (cfg.source == StreamSource.SCREEN) tel.screenHeight else cfg.activeHeight)
            put("resolutionLabel", if (cfg.source == StreamSource.SCREEN) "${tel.screenWidth}x${tel.screenHeight}" else cfg.resolutionLabel)
            put("targetFps", cfg.targetFps)
            put("activeFps", tel.activeFps)
            put("regularMaxFps", tel.regularMaxFps)
            put("highSpeedMaxFps", tel.highSpeedMaxFps)
            put("activeMaxFps", tel.activeMaxFps)
            put("latencyMs", tel.latencyMs)
            put("batteryPercent", tel.batteryPercent)
            put("isCharging", tel.isCharging)
            put("temperatureC", tel.temperatureC.toDouble())
            put("availableLenses", lensesArr)
            put("activeCameraId", cfg.selectedCameraId)
            put("useFrontCamera", cfg.useFrontCamera)
            put("zoomRatio", cfg.zoomRatio.toDouble())
            put("minZoomRatio", tel.minZoomRatio.toDouble())
            put("maxZoomRatio", tel.maxZoomRatio.toDouble())
            put("exposureEv", cfg.exposureEv.toDouble())
            put("antiBanding", cfg.antiBanding.wireName)
            put("whiteBalance", cfg.whiteBalance.wireName)
            put("focusMode", cfg.focusMode.wireName)
            put("manualFocusNormalized", cfg.manualFocusNormalized.toDouble())
            put("minFocusDistance", tel.minFocusDistance.toDouble())
            put("torchEnabled", cfg.torchEnabled)
            put("hasTorch", tel.hasTorch)
            put("mirrorEnabled", cfg.mirrorEnabled)
            put("landscapeLock", cfg.landscapeLock)
            put("oledSaverEnabled", cfg.oledSaverEnabled)
            put("micMuted", cfg.micMuted)
            put("droidCamPort", cfg.port)
            put("mdnsEnabled", cfg.mdnsEnabled)
            put("tapFocusReticleEnabled", cfg.tapFocusReticleEnabled)
            put("webControlPort", cfg.webControlPort)
            put("clientCount", tel.connectedClients)
            put("lastClientIp", tel.lastClientIp ?: JSONObject.NULL)
        }.toString()
    }

    private fun syncServerMeta(streamingOverride: Boolean? = null, codecOverride: VideoCodec? = null) {
        val cfg = _config.value
        val tel = _telemetry.value
        val json = buildWebStateJson()
        streamServer.updateMeta(json, tel.batteryPercent, cfg.webControlPort)
        if (streamingOverride != null || codecOverride != null) {
            _telemetry.update {
                it.copy(
                    isStreaming = streamingOverride ?: it.isStreaming,
                    activeCodec = codecOverride ?: cfg.codec
                )
            }
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun startTestCamera() {
        if (!hasCameraPermission() || streamServer.hasActiveVideoClients() || _config.value.source == StreamSource.SCREEN) return
        isTestCameraActive = true
        cameraEngine.setStreamingEnabled(false)
        cameraEngine.start(_config.value, withStream = false)
        _telemetry.update { it.copy(isTestCameraActive = true, isCameraActive = true, statusMessage = "PREVIEW") }
    }

    fun stopTestCamera() {
        isTestCameraActive = false
        if (!streamServer.hasActiveVideoClients()) {
            cameraEngine.setStreamingEnabled(false)
            cameraEngine.stop()
            audioMonitor.stop()
            _telemetry.update { it.copy(isTestCameraActive = false, isCameraActive = false, statusMessage = "WAITING") }
        }
    }

    fun attachPreviewView(textureView: TextureView?) {
        cameraEngine.attachPreviewView(textureView)
        if (textureView != null && _config.value.source == StreamSource.CAMERA &&
            (streamServer.hasActiveVideoClients() || isTestCameraActive) &&
            !cameraEngine.isBound() && hasCameraPermission()
        ) {
            cameraEngine.start(
                config = _config.value,
                withStream = streamServer.hasActiveVideoClients(),
                streamCodec = clientCodecOverride ?: _config.value.codec,
                sizeOverride = clientSizeOverride,
                fpsOverride = clientFpsOverride
            )
        }
    }

    fun detachPreviewView(textureView: TextureView) = cameraEngine.detachPreviewView(textureView)
    fun onPreviewSurfaceAvailable(tv: TextureView, st: SurfaceTexture, w: Int, h: Int) = cameraEngine.onPreviewSurfaceAvailable(tv, st, w, h)
    fun onPreviewSurfaceSizeChanged(tv: TextureView, w: Int, h: Int) = cameraEngine.onPreviewSurfaceSizeChanged(tv, w, h)
    fun onPreviewSurfaceDestroyed(st: SurfaceTexture) = cameraEngine.onPreviewSurfaceDestroyed(st)

    fun onUiResume(textureView: TextureView?) {
        if (_config.value.source == StreamSource.SCREEN) return
        if (!streamServer.hasActiveVideoClients() && !isTestCameraActive) {
            cameraEngine.stop()
            return
        }
        if (!hasCameraPermission()) return
        if (textureView != null) cameraEngine.attachPreviewView(textureView)
        if (!cameraEngine.isBound()) {
            cameraEngine.start(
                config = _config.value,
                withStream = streamServer.hasActiveVideoClients(),
                streamCodec = clientCodecOverride ?: _config.value.codec,
                sizeOverride = clientSizeOverride,
                fpsOverride = clientFpsOverride
            )
        }
    }

    fun onUiStop() {
        if (!streamServer.hasActiveVideoClients()) {
            isTestCameraActive = false
            cameraEngine.stop()
            audioMonitor.stop()
            _telemetry.update {
                it.copy(
                    isTestCameraActive = false,
                    isCameraActive = false,
                    statusMessage = if (isServerPaused) "PAUSED" else "WAITING"
                )
            }
        }
    }

    /** Phone-side "End Live": disconnects all PC clients, releases hardware, and pauses listener to block instant auto-reconnect. */
    fun pauseServer() {
        isServerPaused = true
        idleStopJob?.cancel()
        idleStopJob = null
        isTestCameraActive = false
        clientCodecOverride = null
        clientSizeOverride = null
        clientFpsOverride = null
        cachedProjectionCode = 0
        cachedProjectionData = null
        mdnsResponder.stop()
        streamServer.stop()
        screenEngine.stop()
        cameraEngine.setStreamingEnabled(false)
        cameraEngine.stop()
        videoEncoder.stop()
        aacEncoder.stop()
        audioMonitor.stop()
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        _telemetry.update {
            it.copy(
                isStreaming = false,
                isTestCameraActive = false,
                isCameraActive = false,
                isScreenSharing = false,
                isHdrActive = false,
                isServerRunning = false,
                isServerPaused = true,
                connectedClients = 0,
                droidCamClients = 0,
                audioClients = 0,
                lastClientIp = null,
                activeFps = 0,
                bitrateMbps = 0f,
                latencyMs = 0,
                statusMessage = "PAUSED"
            )
        }
        WireDiagnostics.log("SVC", "USER ended live — sockets closed, Camera2 released, server PAUSED")
    }

    /** Resumes listening on the configured DroidCam port (and mDNS if enabled) after End Live pause. */
    fun resumeServer() {
        if (!isServerPaused && streamServer.metrics.value.isRunning) return
        isServerPaused = false
        streamServer.start()
        if (_config.value.mdnsEnabled) {
            mdnsResponder.start()
        }
        _telemetry.update {
            it.copy(
                isServerRunning = true,
                isServerPaused = false,
                statusMessage = "WAITING"
            )
        }
        WireDiagnostics.log("SVC", "Server resumed — listening on :${_config.value.port} (mDNS=${_config.value.mdnsEnabled})")
    }

    fun stopAllSessions() {
        pauseServer()
        _config.update { it.copy(source = StreamSource.CAMERA) }
    }

    /** Resets every setting back to factory defaults while STRICTLY preserving the user's saved theme. */
    fun resetSettingsKeepTheme() {
        val preservedTheme = ThemePreferences.loadTheme(this)
        idleStopJob?.cancel()
        idleStopJob = null
        isServerPaused = false
        isTestCameraActive = false
        clientCodecOverride = null
        clientSizeOverride = null
        clientFpsOverride = null
        cachedProjectionCode = 0
        cachedProjectionData = null

        screenEngine.stop()
        cameraEngine.setStreamingEnabled(false)
        cameraEngine.stop()
        videoEncoder.stop()
        aacEncoder.stop()
        audioMonitor.stop()
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)

        webServer.stop()
        val freshPin = WebAuthPreferences.regeneratePin(this)
        webPin = freshPin

        val defaults = StreamConfig(theme = preservedTheme)
        _config.value = defaults

        try { streamServer.release() } catch (_: Exception) {}
        try { mdnsResponder.stop() } catch (_: Exception) {}
        try { webServer.release() } catch (_: Exception) {}

        streamServer = createStreamServer(defaults.port)
        webServer = createWebServer(defaults.webControlPort, defaults.webLocalhostOnly)
        mdnsResponder = MdnsResponder(this, defaults.port)
        observeServerMetrics()
        cameraEngine.probeCapabilities(defaults)
        syncServerMeta(streamingOverride = false, codecOverride = defaults.codec)
        streamServer.start()
        if (defaults.mdnsEnabled) mdnsResponder.start()

        _telemetry.update {
            it.copy(
                isStreaming = false,
                isTestCameraActive = false,
                isCameraActive = false,
                isScreenSharing = false,
                isHdrActive = false,
                isServerRunning = true,
                isServerPaused = false,
                isWebServerRunning = false,
                webPin = freshPin,
                webActiveSessions = 0,
                activeSource = StreamSource.CAMERA,
                activeCodec = defaults.codec,
                connectedClients = 0,
                droidCamClients = 0,
                audioClients = 0,
                lastClientIp = null,
                activeFps = 0,
                bitrateMbps = 0f,
                latencyMs = 0,
                statusMessage = "WAITING"
            )
        }
        WireDiagnostics.log("SVC", "Settings reset to defaults (theme preserved: ${preservedTheme.displayName}, new Web PIN generated)")
    }

    fun updateConfig(transform: (StreamConfig) -> StreamConfig) {
        val old = _config.value
        val updated = transform(old)
        _config.value = updated

        if (old.theme != updated.theme) {
            // Synchronous disk commit prevents theme reverting to Prism Lime on fast swipe/force-stop.
            ThemePreferences.saveTheme(this, updated.theme)
        }

        // Clear any stale DroidCam URL override when the user explicitly selects resolution or FPS on phone.
        if (old.resolution != updated.resolution ||
            old.useCustomResolution != updated.useCustomResolution ||
            old.customWidth != updated.customWidth ||
            old.customHeight != updated.customHeight
        ) {
            clientSizeOverride = null
            cameraEngine.clearSizeOverride()
        }
        if (old.targetFps != updated.targetFps) {
            clientFpsOverride = null
            cameraEngine.clearFpsOverride()
        }

        val isScreen = updated.source == StreamSource.SCREEN
        if (old.selectedCameraId != updated.selectedCameraId ||
            old.useFrontCamera != updated.useFrontCamera ||
            old.activeWidth != updated.activeWidth ||
            old.activeHeight != updated.activeHeight ||
            old.codec != updated.codec
        ) {
            cameraEngine.probeCapabilities(updated)
        }

        if (streamServer.hasActiveVideoClients() || isScreen) {
            if (old.micMuted != updated.micMuted) {
                // Dynamically sync FGS type mask on Android 14–17 when mic toggles mid-stream
                promoteToForeground(isScreen = isScreen)
            }
            startAudioIfNeeded(streamServer.metrics.value.audioClients, isScreen = isScreen)
        } else {
            audioMonitor.setMuted(updated.micMuted)
            if (updated.micMuted) audioMonitor.stop()
        }

        if (isScreen && screenEngine.isRunning()) {
            val codecOrFpsChanged = old.codec != updated.codec || old.targetFps != updated.targetFps
            if (codecOrFpsChanged && cachedProjectionData != null) {
                screenEngine.start(cachedProjectionCode, cachedProjectionData!!, updated, updated.codec)
            } else if (old.bitrateAuto != updated.bitrateAuto || old.bitrateMbps != updated.bitrateMbps) {
                videoEncoder.setBitrate(updated.effectiveBitrateBps(screenEngine.activeWidth, screenEngine.activeHeight, updated.targetFps))
            }
        } else if (!isScreen && (streamServer.hasActiveVideoClients() || isTestCameraActive)) {
            if (cameraEngine.isBound()) {
                cameraEngine.updateLiveConfig(updated)
            } else if (hasCameraPermission()) {
                cameraEngine.start(
                    config = updated,
                    withStream = streamServer.hasActiveVideoClients(),
                    streamCodec = updated.codec
                )
            }
        }

        syncServerMeta()
    }

    fun setZoomRatio(ratio: Float) {
        _config.update { it.copy(zoomRatio = ratio) }
        cameraEngine.setZoomRatio(ratio)
        syncServerMeta()
    }

    fun tapToFocus(normX: Float, normY: Float, lockAeAf: Boolean = false) {
        if (cameraEngine.isBound()) cameraEngine.tapToFocus(normX, normY, lockAeAf)
    }

    fun refreshNetworkIp() {
        val ip = NetworkUtils.getLocalIpAddress()
        if (ip != _telemetry.value.localIp) {
            _telemetry.update { it.copy(localIp = ip) }
            WireDiagnostics.log("NET", "Local IP updated: $ip")
        }
    }

    private fun promoteToForeground(isScreen: Boolean) {
        val notification = buildNotification(isScreen)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val baseType = if (isScreen) {
                    if (cachedProjectionData == null) return
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    if (!hasCameraPermission()) return
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }
                val hasMic = !_config.value.micMuted && ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
                    baseType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    baseType
                }
                startForeground(NOTIFICATION_ID, notification, serviceType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (se: SecurityException) {
            android.util.Log.e("PrismCamService", "FGS permission denied: ${se.message}")
            _telemetry.update { it.copy(statusMessage = "FGS PERMISSION DENIED") }
        } catch (ise: IllegalStateException) {
            // Covers ForegroundServiceStartNotAllowedException (API 31+) on Android 15/16/17
            android.util.Log.e("PrismCamService", "FGS start not allowed: ${ise.message}")
            _telemetry.update { it.copy(statusMessage = "OPEN APP TO START") }
        }
    }

    private fun buildNotification(isScreen: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, PrismCamService::class.java).apply { action = ACTION_STOP_STREAM },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cfg = _config.value
        val ip = _telemetry.value.localIp
        val title = if (isScreen) "PrismCam v4.3 • Screen Share" else "PrismCam v4.3 • Live (${cfg.codec.shortLabel})"
        return NotificationCompat.Builder(this, PrismCamApp.STREAM_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle(title)
            .setContentText("DroidCam: $ip:${cfg.port} • Web: :${cfg.webControlPort}")
            .setColor(cfg.theme.accentHex.toInt())
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Disconnect", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PrismCam::StreamWakeLock")
                ?.apply { setReferenceCounted(false) }
        }
        if (wakeLock?.isHeld == false) wakeLock?.acquire(6 * 60 * 60 * 1000L)
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(lockMode, "PrismCam::WifiLock")?.apply { setReferenceCounted(false) }
        }
        if (wifiLock?.isHeld == false) wifiLock?.acquire()
    }

    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
    }

    override fun onDestroy() {
        idleStopJob?.cancel()
        idleStopJob = null
        unregisterNetworkCallback()
        releaseLocks()
        audioMonitor.release()
        aacEncoder.stop()
        screenEngine.stop()
        cameraEngine.release()
        videoEncoder.stop()
        mdnsResponder.stop()
        webServer.release()
        streamServer.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP_STREAM = "com.prismcam.app.ACTION_STOP_STREAM"
        private const val NOTIFICATION_ID = 4747
    }
}
