package com.prismcam.app.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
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
import com.prismcam.app.engine.AudioLevelMonitor
import com.prismcam.app.engine.CameraStreamEngine
import com.prismcam.app.engine.MjpegHttpServer
import com.prismcam.app.model.ConnectionMode
import com.prismcam.app.model.FocusMode
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.model.StreamTelemetry
import com.prismcam.app.model.VideoCodec
import com.prismcam.app.model.WhiteBalancePreset
import com.prismcam.app.util.BatteryMonitor
import com.prismcam.app.util.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PrismCamService : LifecycleService() {

    inner class LocalBinder : Binder() {
        fun getService(): PrismCamService = this@PrismCamService
    }

    private val binder = LocalBinder()

    private lateinit var httpServer: MjpegHttpServer
    private lateinit var cameraEngine: CameraStreamEngine
    private lateinit var audioMonitor: AudioLevelMonitor

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile
    private var isTestCameraActive = false
    @Volatile
    private var lastAudioEmitMs = 0L
    @Volatile
    private var clientSizeOverride: Size? = null
    @Volatile
    private var clientFpsOverride: Int? = null
    @Volatile
    private var lastHintedCodec: VideoCodec? = null

    private val _config = MutableStateFlow(StreamConfig(micMuted = true)) // Mic OFF by default
    val config: StateFlow<StreamConfig> = _config.asStateFlow()

    private val _telemetry = MutableStateFlow(
        StreamTelemetry(localIp = NetworkUtils.getLocalIpAddress())
    )
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    override fun onCreate() {
        super.onCreate()

        httpServer = createHttpServer(_config.value.port)
        audioMonitor = AudioLevelMonitor(this).apply { setMuted(true) }
        cameraEngine = CameraStreamEngine(
            context = this,
            hasH264Consumers = { httpServer.hasH264Clients() },
            hasMjpegConsumers = { httpServer.hasMjpegClients() },
            onEncodedMjpeg = { jpeg, latencyMs ->
                httpServer.publishFrame(jpeg, latencyMs)
            },
            onEncodedH264 = { bytes, isKey, latencyMs ->
                httpServer.publishH264Chunk(bytes, isKey, latencyMs)
            },
            onCapabilitiesChanged = { caps ->
                _telemetry.update {
                    it.copy(
                        hasTorch = caps.hasTorch,
                        exposureRange = caps.exposureRange,
                        minFocusDistance = caps.minFocusDistance,
                        minZoomRatio = caps.minZoomRatio,
                        maxZoomRatio = caps.maxZoomRatio,
                        supportedResolutions = caps.supportedResolutions
                    )
                }
            }
        )

        observeTelemetryStreams()
        syncServerMeta()
        httpServer.start()
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP_STREAM) {
            stopAllSessions()
        }
        return START_STICKY
    }

    private fun handleClientCountChanged(total: Int, h264: Int, mjpeg: Int) {
        if (total > 0) {
            if (!hasCameraPermission()) {
                _telemetry.update {
                    it.copy(
                        connectedClients = total,
                        h264Clients = h264,
                        mjpegClients = mjpeg,
                        statusMessage = "NO CAMERA PERMISSION"
                    )
                }
                return
            }

            isTestCameraActive = false
            promoteToForeground()
            acquireLocks()
            val cfg = _config.value
            // Strictly H.264 dual-surface (no ImageReader!) whenever an H.264 client is attached;
            // MJPEG ImageReader(maxImages = 2) ONLY when MJPEG-only clients are connected.
            val activeCodec = when {
                h264 > 0 -> VideoCodec.H264
                mjpeg > 0 -> VideoCodec.MJPEG
                else -> lastHintedCodec ?: cfg.codec
            }
            val sizeOverride = clampClientSizeOverride(clientSizeOverride, cfg.connectionMode)
            val fpsOverride = clientFpsOverride
            cameraEngine.setStreamingEnabled(true)
            cameraEngine.start(
                config = cfg,
                withStream = true,
                streamCodec = activeCodec,
                sizeOverride = sizeOverride,
                fpsOverride = fpsOverride
            )
            if (!cfg.micMuted) {
                audioMonitor.setMuted(false)
                audioMonitor.start()
            }
            syncServerMeta(streamingOverride = true, codecOverride = activeCodec)

            _telemetry.update {
                it.copy(
                    isStreaming = true,
                    isTestCameraActive = false,
                    isCameraActive = true,
                    connectedClients = total,
                    h264Clients = h264,
                    mjpegClients = mjpeg,
                    statusMessage = "LIVE"
                )
            }
        } else {
            clientSizeOverride = null
            clientFpsOverride = null
            lastHintedCodec = null
            cameraEngine.setStreamingEnabled(false)
            syncServerMeta(streamingOverride = false)
            if (!isTestCameraActive) {
                cameraEngine.stop()
                audioMonitor.stop()
            }
            releaseLocks()
            stopForeground(STOP_FOREGROUND_REMOVE)

            _telemetry.update {
                it.copy(
                    isStreaming = false,
                    isCameraActive = isTestCameraActive,
                    connectedClients = 0,
                    h264Clients = 0,
                    mjpegClients = 0,
                    lastClientIp = null,
                    activeFps = 0,
                    bitrateMbps = 0f,
                    latencyMs = 0,
                    statusMessage = if (isTestCameraActive) "PREVIEW" else "WAITING"
                )
            }
        }
    }

    private fun clampClientSizeOverride(requested: Size?, mode: ConnectionMode): Size? {
        requested ?: return null
        val w = maxOf(requested.width, requested.height)
        val h = minOf(requested.width, requested.height)
        return if (mode == ConnectionMode.WIFI_LAN && (w > 1920 || h > 1080)) {
            Size(1920, 1080)
        } else {
            Size(w, h)
        }
    }

    private fun createHttpServer(port: Int): MjpegHttpServer = MjpegHttpServer(
        port = port,
        onClientCountChanged = { total, h264, mjpeg ->
            lifecycleScope.launch(Dispatchers.Main) {
                handleClientCountChanged(total, h264, mjpeg)
            }
        },
        onRemoteControl = { action, value ->
            handleRemoteControl(action, value)
        },
        onH264ClientJoined = {
            cameraEngine.requestKeyFrame()
        },
        onStreamRequestHint = { isH264, reqSize, reqFps ->
            lastHintedCodec = if (isH264) VideoCodec.H264 else VideoCodec.MJPEG
            if (reqSize != null) clientSizeOverride = reqSize
            if (reqFps != null) clientFpsOverride = reqFps.coerceIn(15, 60)
        }
    )

    private var serverMetricsJob: kotlinx.coroutines.Job? = null

    private fun observeServerMetrics() {
        serverMetricsJob?.cancel()
        serverMetricsJob = lifecycleScope.launch {
            httpServer.metrics.collectLatest { m ->
                _telemetry.update { current ->
                    val live = m.connectedClients > 0
                    current.copy(
                        isServerRunning = m.isRunning,
                        connectedClients = m.connectedClients,
                        h264Clients = m.h264Clients,
                        mjpegClients = m.mjpegClients,
                        lastClientIp = if (live) m.lastClientIp else null,
                        activeFps = if (live) m.servedFps else 0,
                        bitrateMbps = if (live) m.bitrateMbps else 0f,
                        latencyMs = if (live) m.latencyMs else 0,
                        isStreaming = live,
                        statusMessage = when {
                            live -> "LIVE"
                            isTestCameraActive -> "PREVIEW"
                            else -> "WAITING"
                        }
                    )
                }
            }
        }
    }

    fun updatePort(newPort: Int): Boolean {
        val valid = newPort in 1024..65535
        if (!valid) return false
        if (newPort == _config.value.port && httpServer.metrics.value.isRunning) return true
        _config.update { it.copy(port = newPort) }
        try {
            httpServer.release()
        } catch (_: Exception) {
        }
        httpServer = createHttpServer(newPort)
        syncServerMeta(streamingOverride = false)
        observeServerMetrics()
        httpServer.start()
        _telemetry.update { it.copy(isServerRunning = true, connectedClients = 0, isStreaming = false) }
        return true
    }

    private fun observeTelemetryStreams() {
        observeServerMetrics()

        lifecycleScope.launch {
            audioMonitor.state.collectLatest { audio ->
                val now = System.currentTimeMillis()
                if (now - lastAudioEmitMs < 1000L) return@collectLatest
                lastAudioEmitMs = now
                _telemetry.update {
                    it.copy(audioLevel = audio.level, waveformBars = audio.bars)
                }
            }
        }

        lifecycleScope.launch {
            BatteryMonitor.observe(this@PrismCamService).collectLatest { battery ->
                _telemetry.update {
                    it.copy(
                        batteryPercent = battery.percent,
                        isCharging = battery.isCharging,
                        temperatureC = battery.temperatureC
                    )
                }
                syncServerMeta()
            }
        }

        lifecycleScope.launch {
            while (isActive) {
                val ip = NetworkUtils.getLocalIpAddress()
                if (ip != _telemetry.value.localIp) {
                    _telemetry.update { it.copy(localIp = ip) }
                }
                delay(4000L)
            }
        }
    }

    private fun handleRemoteControl(action: String, value: String?): Boolean {
        return when (action) {
            "flip" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(useFrontCamera = !it.useFrontCamera, torchEnabled = false, focusLocked = false) }
                }
                true
            }
            "flash", "torch" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(torchEnabled = !it.torchEnabled) }
                }
                true
            }
            "mirror" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(mirrorEnabled = !it.mirrorEnabled) }
                }
                true
            }
            "oled" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(oledSaverEnabled = !it.oledSaverEnabled) }
                }
                true
            }
            "zoom_in" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    val cur = _config.value.zoomRatio
                    val maxZ = _telemetry.value.maxZoomRatio
                    setZoomRatio((cur + 0.25f).coerceAtMost(maxZ))
                }
                true
            }
            "zoom_out" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    val cur = _config.value.zoomRatio
                    val minZ = _telemetry.value.minZoomRatio
                    setZoomRatio((cur - 0.25f).coerceAtLeast(minZ))
                }
                true
            }
            "zoom" -> {
                val z = value?.toFloatOrNull() ?: return false
                lifecycleScope.launch(Dispatchers.Main) {
                    val minZ = _telemetry.value.minZoomRatio
                    val maxZ = _telemetry.value.maxZoomRatio
                    setZoomRatio(z.coerceIn(minZ, maxZ))
                }
                true
            }
            "ev" -> {
                val ev = value?.toFloatOrNull() ?: return false
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(exposureEv = ev.coerceIn(-2.0f, 2.0f)) }
                }
                true
            }
            "wb" -> {
                val preset = when (value?.lowercase()) {
                    "daylight" -> WhiteBalancePreset.DAYLIGHT
                    "cloudy" -> WhiteBalancePreset.CLOUDY
                    "tungsten", "warm" -> WhiteBalancePreset.TUNGSTEN
                    "fluorescent", "cool" -> WhiteBalancePreset.FLUORESCENT
                    else -> WhiteBalancePreset.AUTO
                }
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(whiteBalance = preset) }
                }
                true
            }
            "fps" -> {
                val f = value?.toIntOrNull()?.let {
                    when {
                        it >= 50 -> 60
                        it >= 28 -> 30
                        else -> 24
                    }
                } ?: return false
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(targetFps = f) }
                }
                true
            }
            "rotate" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(landscapeLock = !it.landscapeLock) }
                }
                true
            }
            "af" -> {
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(focusMode = FocusMode.AUTO, focusLocked = false) }
                    tapToFocus(0.5f, 0.5f, false)
                }
                true
            }
            "focus" -> {
                val dist = value?.toFloatOrNull() ?: return false
                lifecycleScope.launch(Dispatchers.Main) {
                    updateConfig { it.copy(focusMode = FocusMode.MANUAL, manualFocusNormalized = dist.coerceIn(0f, 1f)) }
                }
                true
            }
            else -> false
        }
    }

    private fun syncServerMeta(streamingOverride: Boolean? = null, codecOverride: VideoCodec? = null) {
        val cfg = _config.value
        val tel = _telemetry.value
        val effectiveSize = clampClientSizeOverride(clientSizeOverride, cfg.connectionMode)
            ?: cfg.resolution.toLandscapeSize()
        httpServer.updateStatusMeta(
            codec = (codecOverride ?: cfg.codec).wireName,
            width = effectiveSize.width,
            height = effectiveSize.height,
            targetFps = clientFpsOverride ?: cfg.targetFps,
            mode = cfg.connectionMode.wireName,
            batteryPercent = tel.batteryPercent,
            micActive = !cfg.micMuted,
            isStreaming = streamingOverride ?: httpServer.hasActiveClients(),
            zoom = cfg.zoomRatio,
            ev = cfg.exposureEv,
            flash = cfg.torchEnabled,
            mirror = cfg.mirrorEnabled,
            oled = cfg.oledSaverEnabled,
            wb = cfg.whiteBalance.label,
            focusMode = cfg.focusMode.label,
            maxZoom = tel.maxZoomRatio
        )
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun currentActiveStreamCodec(): VideoCodec = when {
        httpServer.hasH264Clients() -> VideoCodec.H264
        httpServer.hasMjpegClients() -> VideoCodec.MJPEG
        else -> _config.value.codec
    }

    fun startTestCamera() {
        if (!hasCameraPermission() || httpServer.hasActiveClients()) return
        isTestCameraActive = true
        cameraEngine.setStreamingEnabled(false)
        cameraEngine.start(_config.value, withStream = false)
        _telemetry.update {
            it.copy(isTestCameraActive = true, isCameraActive = true, statusMessage = "PREVIEW")
        }
    }

    fun stopTestCamera() {
        isTestCameraActive = false
        if (!httpServer.hasActiveClients()) {
            cameraEngine.setStreamingEnabled(false)
            cameraEngine.stop()
            audioMonitor.stop()
            _telemetry.update {
                it.copy(isTestCameraActive = false, isCameraActive = false, statusMessage = "WAITING")
            }
        }
    }

    fun attachPreviewView(textureView: TextureView?) {
        cameraEngine.attachPreviewView(textureView)
        if (textureView != null && (httpServer.hasActiveClients() || isTestCameraActive)) {
            if (!cameraEngine.isBound() && hasCameraPermission()) {
                val cfg = _config.value
                cameraEngine.start(
                    config = cfg,
                    withStream = httpServer.hasActiveClients(),
                    streamCodec = currentActiveStreamCodec(),
                    sizeOverride = clampClientSizeOverride(clientSizeOverride, cfg.connectionMode),
                    fpsOverride = clientFpsOverride
                )
            }
        }
    }

    fun detachPreviewView(textureView: TextureView) {
        cameraEngine.detachPreviewView(textureView)
    }

    fun onUiResume(textureView: TextureView?) {
        if (!httpServer.hasActiveClients() && !isTestCameraActive) {
            cameraEngine.stop()
            return
        }
        if (!hasCameraPermission()) return
        if (textureView != null) {
            cameraEngine.attachPreviewView(textureView)
        }
        if (!cameraEngine.isBound()) {
            val cfg = _config.value
            cameraEngine.start(
                config = cfg,
                withStream = httpServer.hasActiveClients(),
                streamCodec = currentActiveStreamCodec(),
                sizeOverride = clampClientSizeOverride(clientSizeOverride, cfg.connectionMode),
                fpsOverride = clientFpsOverride
            )
        }
    }

    fun onUiStop() {
        if (!httpServer.hasActiveClients()) {
            isTestCameraActive = false
            cameraEngine.stop()
            audioMonitor.stop()
            _telemetry.update {
                it.copy(isTestCameraActive = false, isCameraActive = false, statusMessage = "WAITING")
            }
        }
    }

    fun stopAllSessions() {
        isTestCameraActive = false
        clientSizeOverride = null
        clientFpsOverride = null
        lastHintedCodec = null
        cameraEngine.setStreamingEnabled(false)
        cameraEngine.stop()
        audioMonitor.stop()
        releaseLocks()
        httpServer.stop()
        httpServer.start()
        stopForeground(STOP_FOREGROUND_REMOVE)
        _telemetry.update {
            it.copy(
                isStreaming = false,
                isTestCameraActive = false,
                isCameraActive = false,
                connectedClients = 0,
                h264Clients = 0,
                mjpegClients = 0,
                lastClientIp = null,
                activeFps = 0,
                bitrateMbps = 0f,
                latencyMs = 0,
                statusMessage = "WAITING"
            )
        }
    }

    fun updateConfig(transform: (StreamConfig) -> StreamConfig) {
        var updated = transform(_config.value)
        // Enforce strict Wi-Fi 1080p60 cap
        if (updated.connectionMode == ConnectionMode.WIFI_LAN && updated.resolution.usbOnly) {
            updated = updated.copy(resolution = StreamResolution.FHD_1080, targetFps = 60)
        }
        _config.value = updated

        audioMonitor.setMuted(updated.micMuted)
        if (!updated.micMuted && httpServer.hasActiveClients()) {
            audioMonitor.start()
        } else {
            audioMonitor.stop()
        }

        syncServerMeta()
        if (httpServer.hasActiveClients() || isTestCameraActive) {
            if (cameraEngine.isBound()) {
                cameraEngine.updateLiveConfig(updated)
            } else if (hasCameraPermission()) {
                cameraEngine.start(
                    config = updated,
                    withStream = httpServer.hasActiveClients(),
                    streamCodec = currentActiveStreamCodec(),
                    sizeOverride = clampClientSizeOverride(clientSizeOverride, updated.connectionMode),
                    fpsOverride = clientFpsOverride
                )
            }
        }
    }

    fun onPreviewSurfaceAvailable(tv: TextureView, st: android.graphics.SurfaceTexture, w: Int, h: Int) {
        cameraEngine.onPreviewSurfaceAvailable(tv, st, w, h)
    }

    fun onPreviewSurfaceSizeChanged(tv: TextureView, w: Int, h: Int) {
        cameraEngine.onPreviewSurfaceSizeChanged(tv, w, h)
    }

    fun onPreviewSurfaceDestroyed(st: android.graphics.SurfaceTexture) {
        cameraEngine.onPreviewSurfaceDestroyed(st)
    }

    fun setZoomRatio(ratio: Float) {
        _config.update { it.copy(zoomRatio = ratio) }
        cameraEngine.setZoomRatio(ratio)
        syncServerMeta()
    }

    fun tapToFocus(normX: Float, normY: Float, lockAeAf: Boolean = false) {
        if (cameraEngine.isBound()) {
            cameraEngine.tapToFocus(normX, normY, lockAeAf)
        }
    }

    fun refreshNetworkIp() {
        _telemetry.update { it.copy(localIp = NetworkUtils.getLocalIpAddress()) }
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasMic = !_config.value.micMuted && ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            startForeground(NOTIFICATION_ID, notification, serviceType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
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
        val path = if (cfg.codec.wireName == "H264") "/h264" else "/video"
        return NotificationCompat.Builder(this, PrismCamApp.STREAM_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("PrismCam v3.4 • Live (${cfg.codec.wireName})")
            .setContentText("http://$ip:${cfg.port}$path")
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
            wifiLock = wm?.createWifiLock(lockMode, "PrismCam::WifiLock")
                ?.apply { setReferenceCounted(false) }
        }
        if (wifiLock?.isHeld == false) wifiLock?.acquire()
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        releaseLocks()
        audioMonitor.release()
        cameraEngine.release()
        httpServer.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP_STREAM = "com.prismcam.app.ACTION_STOP_STREAM"
        private const val NOTIFICATION_ID = 4747
    }
}
