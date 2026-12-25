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
import androidx.camera.view.PreviewView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.prismcam.app.MainActivity
import com.prismcam.app.PrismCamApp
import com.prismcam.app.engine.AudioLevelMonitor
import com.prismcam.app.engine.CameraStreamEngine
import com.prismcam.app.engine.MjpegHttpServer
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamTelemetry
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

/**
 * Battery-first foreground service owning BOTH the lightweight HTTP server and CameraX.
 * - When connectedClients == 0 and test-camera is OFF: CameraX is 100% UNBOUND (green dot OFF).
 * - Moment a PC connects to /video: automatically binds CameraX + ImageAnalysis & promotes to foreground.
 * - Moment connectedClients drops to 0: immediately unbinds CameraX, releases locks, and returns to Hub.
 */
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

    private val _config = MutableStateFlow(StreamConfig())
    val config: StateFlow<StreamConfig> = _config.asStateFlow()

    private val _telemetry = MutableStateFlow(
        StreamTelemetry(localIp = NetworkUtils.getLocalIpAddress())
    )
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    override fun onCreate() {
        super.onCreate()

        httpServer = MjpegHttpServer(
            port = _config.value.port,
            onClientCountChanged = { count ->
                lifecycleScope.launch(Dispatchers.Main) {
                    handleClientCountChanged(count)
                }
            }
        )
        audioMonitor = AudioLevelMonitor(this)
        cameraEngine = CameraStreamEngine(
            context = this,
            hasActiveConsumers = { httpServer.hasActiveClients() },
            onEncodedFrame = { jpeg, latencyMs ->
                httpServer.publishFrame(jpeg, latencyMs)
            },
            onCameraCapabilitiesChanged = { hasTorch, range ->
                _telemetry.update {
                    it.copy(
                        hasTorch = hasTorch,
                        exposureRange = range
                    )
                }
            }
        )

        observeTelemetryStreams()
        httpServer.start()
        httpServer.updateStatusMeta(
            resolutionLabel = _config.value.resolution.label,
            targetFps = _config.value.targetFps,
            isStreaming = false
        )
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP_STREAM -> stopAllSessions()
        }
        return START_STICKY
    }

    private fun handleClientCountChanged(count: Int) {
        if (count > 0) {
            val hasCamera = hasCameraPermission()
            if (!hasCamera) {
                _telemetry.update {
                    it.copy(
                        connectedClients = count,
                        statusMessage = "NO CAMERA PERMISSION"
                    )
                }
                return
            }

            isTestCameraActive = false
            promoteToForeground()
            acquireLocks()
            cameraEngine.setStreamingEnabled(true)
            cameraEngine.bind(this, _config.value, withAnalysis = true, forceRebind = !cameraEngine.isBound())
            httpServer.updateStatusMeta(_config.value.resolution.label, _config.value.targetFps, isStreaming = true)

            _telemetry.update {
                it.copy(
                    isStreaming = true,
                    isTestCameraActive = false,
                    isCameraActive = true,
                    connectedClients = count,
                    statusMessage = "LIVE"
                )
            }
        } else {
            // Immediate true disconnect cleanup: shut off camera sensor & return to Hub
            cameraEngine.setStreamingEnabled(false)
            httpServer.updateStatusMeta(_config.value.resolution.label, _config.value.targetFps, isStreaming = false)
            if (!isTestCameraActive) {
                cameraEngine.unbind()
                audioMonitor.stop()
            }
            releaseLocks()
            stopForeground(STOP_FOREGROUND_REMOVE)

            _telemetry.update {
                it.copy(
                    isStreaming = false,
                    isCameraActive = isTestCameraActive,
                    connectedClients = 0,
                    lastClientIp = null,
                    activeFps = 0,
                    bitrateMbps = 0f,
                    latencyMs = 0,
                    statusMessage = if (isTestCameraActive) "PREVIEW" else "WAITING"
                )
            }
        }
    }

    private fun observeTelemetryStreams() {
        // Already throttled to 1 Hz inside MjpegHttpServer (except instant 0<->1 client transitions)
        lifecycleScope.launch {
            httpServer.metrics.collectLatest { m ->
                _telemetry.update { current ->
                    val live = m.connectedClients > 0
                    current.copy(
                        isServerRunning = m.isRunning,
                        connectedClients = m.connectedClients,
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

        // Throttle audio level UI updates to max 1 Hz when active (zero churn when idle)
        lifecycleScope.launch {
            audioMonitor.state.collectLatest { audio ->
                val now = System.currentTimeMillis()
                if (now - lastAudioEmitMs < 1000L) return@collectLatest
                lastAudioEmitMs = now
                _telemetry.update {
                    it.copy(
                        audioLevel = audio.level,
                        waveformBars = audio.bars
                    )
                }
            }
        }

        lifecycleScope.launch {
            BatteryMonitor.observe(this@PrismCamService).collectLatest { battery ->
                _telemetry.update {
                    it.copy(
                        batteryPercent = battery.percent,
                        isCharging = battery.isCharging
                    )
                }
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

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /**
     * Explicitly starts preview-only "Test Camera" mode when user taps the button on Hub.
     * Does NOT enable JPEG encoding or wake locks, saving maximum battery.
     */
    fun startTestCamera() {
        if (!hasCameraPermission()) return
        if (httpServer.hasActiveClients()) return

        isTestCameraActive = true
        cameraEngine.setStreamingEnabled(false)
        cameraEngine.bind(this, _config.value, withAnalysis = false, forceRebind = false)
        _telemetry.update {
            it.copy(
                isTestCameraActive = true,
                isCameraActive = true,
                statusMessage = "PREVIEW"
            )
        }
    }

    /**
     * Exits "Test Camera" mode and immediately unbinds CameraX if no PC is connected.
     */
    fun stopTestCamera() {
        isTestCameraActive = false
        if (!httpServer.hasActiveClients()) {
            cameraEngine.setStreamingEnabled(false)
            cameraEngine.unbind()
            audioMonitor.stop()
            _telemetry.update {
                it.copy(
                    isTestCameraActive = false,
                    isCameraActive = false,
                    statusMessage = "WAITING"
                )
            }
        }
    }

    fun attachPreviewView(previewView: PreviewView?, forceRefreshSurface: Boolean = false) {
        cameraEngine.attachPreviewView(previewView, forceRefreshSurface = forceRefreshSurface)
        if (previewView != null && (httpServer.hasActiveClients() || isTestCameraActive)) {
            if (!cameraEngine.isBound() && hasCameraPermission()) {
                val withAnalysis = httpServer.hasActiveClients()
                cameraEngine.bind(this, _config.value, withAnalysis = withAnalysis, forceRebind = true)
            }
        }
    }

    fun detachPreviewView(previewView: PreviewView) {
        cameraEngine.detachPreviewView(previewView)
    }

    fun onUiResume(previewView: PreviewView?) {
        val shouldKeepCamera = httpServer.hasActiveClients() || isTestCameraActive
        if (!shouldKeepCamera) {
            // Strictly stay OFF when no PC is connected!
            cameraEngine.unbind()
            return
        }
        if (!hasCameraPermission()) return

        if (previewView != null) {
            cameraEngine.attachPreviewView(previewView, forceRefreshSurface = true)
        }
        if (!cameraEngine.isBound()) {
            val withAnalysis = httpServer.hasActiveClients()
            cameraEngine.bind(this, _config.value, withAnalysis = withAnalysis, forceRebind = true)
        } else {
            cameraEngine.refreshPreviewSurface()
        }
    }

    fun onUiStop() {
        // Unbind Test Camera when leaving the app; keep foreground stream alive if PC is connected
        if (!httpServer.hasActiveClients()) {
            isTestCameraActive = false
            cameraEngine.unbind()
            audioMonitor.stop()
            _telemetry.update {
                it.copy(
                    isTestCameraActive = false,
                    isCameraActive = false,
                    statusMessage = "WAITING"
                )
            }
        }
    }

    fun stopAllSessions() {
        isTestCameraActive = false
        cameraEngine.setStreamingEnabled(false)
        cameraEngine.unbind()
        audioMonitor.stop()
        releaseLocks()
        httpServer.stop()
        httpServer.start() // Restart clean listener immediately so PC can reconnect cleanly
        stopForeground(STOP_FOREGROUND_REMOVE)
        _telemetry.update {
            it.copy(
                isStreaming = false,
                isTestCameraActive = false,
                isCameraActive = false,
                connectedClients = 0,
                lastClientIp = null,
                activeFps = 0,
                bitrateMbps = 0f,
                latencyMs = 0,
                statusMessage = "WAITING"
            )
        }
    }

    fun updateConfig(transform: (StreamConfig) -> StreamConfig) {
        val updated = transform(_config.value)
        _config.value = updated
        audioMonitor.setMuted(updated.micMuted)
        httpServer.updateStatusMeta(
            resolutionLabel = updated.resolution.label,
            targetFps = updated.targetFps,
            isStreaming = httpServer.hasActiveClients()
        )
        // Only touch CameraX hardware if a stream or Test Camera is actively running!
        if (httpServer.hasActiveClients() || isTestCameraActive) {
            if (cameraEngine.isBound()) {
                cameraEngine.updateLiveConfig(updated)
            } else if (hasCameraPermission()) {
                cameraEngine.bind(
                    this,
                    updated,
                    withAnalysis = httpServer.hasActiveClients(),
                    forceRebind = true
                )
            }
        }
    }

    fun tapToFocus(normX: Float, normY: Float) {
        if (cameraEngine.isBound()) {
            cameraEngine.tapToFocus(normX, normY)
        }
    }

    fun refreshNetworkIp() {
        _telemetry.update { it.copy(localIp = NetworkUtils.getLocalIpAddress()) }
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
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
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PrismCamService::class.java).apply { action = ACTION_STOP_STREAM },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val ip = _telemetry.value.localIp
        val port = _config.value.port
        return NotificationCompat.Builder(this, PrismCamApp.STREAM_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("PrismCam • Streaming Live to PC")
            .setContentText("http://$ip:$port/video")
            .setColor(0xFFA3E635.toInt())
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Disconnect", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "PrismCam::StreamWakeLock"
            )?.apply {
                setReferenceCounted(false)
            }
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(6 * 60 * 60 * 1000L)
        }

        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(lockMode, "PrismCam::WifiLock")?.apply {
                setReferenceCounted(false)
            }
        }
        if (wifiLock?.isHeld == false) {
            wifiLock?.acquire()
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
            // Ignored
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
            // Ignored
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
