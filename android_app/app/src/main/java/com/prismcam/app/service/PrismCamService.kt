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

    private val _config = MutableStateFlow(StreamConfig())
    val config: StateFlow<StreamConfig> = _config.asStateFlow()

    private val _telemetry = MutableStateFlow(
        StreamTelemetry(localIp = NetworkUtils.getLocalIpAddress())
    )
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    override fun onCreate() {
        super.onCreate()

        httpServer = MjpegHttpServer(port = _config.value.port)
        audioMonitor = AudioLevelMonitor(this)
        cameraEngine = CameraStreamEngine(
            context = this,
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
            ACTION_START_STREAM -> startStreaming()
            ACTION_STOP_STREAM -> stopStreaming()
        }
        return START_STICKY
    }

    private fun observeTelemetryStreams() {
        lifecycleScope.launch {
            httpServer.metrics.collectLatest { m ->
                _telemetry.update { current ->
                    val status = when {
                        current.isStreaming && m.connectedClients > 0 -> "ACTIVE"
                        current.isStreaming -> "ACTIVE"
                        else -> "STANDBY"
                    }
                    current.copy(
                        isServerRunning = m.isRunning,
                        connectedClients = m.connectedClients,
                        lastClientIp = m.lastClientIp,
                        activeFps = if (current.isStreaming) m.servedFps else 0,
                        bitrateMbps = if (current.isStreaming) m.bitrateMbps else 0f,
                        latencyMs = if (current.isStreaming) m.latencyMs else 0,
                        statusMessage = status
                    )
                }
            }
        }

        lifecycleScope.launch {
            audioMonitor.state.collectLatest { audio ->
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
                _telemetry.update { it.copy(localIp = ip) }
                delay(3000L)
            }
        }
    }

    fun ensureCameraBound(previewView: PreviewView?, forceRebind: Boolean = false) {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) return

        if (previewView != null) {
            cameraEngine.attachPreviewView(previewView, forceRefreshSurface = false)
        }
        if (forceRebind || !cameraEngine.isBound()) {
            cameraEngine.bind(this, _config.value, forceRebind = forceRebind)
            audioMonitor.start()
        }
    }

    fun attachPreviewView(previewView: PreviewView?, forceRefreshSurface: Boolean = false) {
        cameraEngine.attachPreviewView(previewView, forceRefreshSurface = forceRefreshSurface)
    }

    fun detachPreviewView(previewView: PreviewView) {
        cameraEngine.detachPreviewView(previewView)
    }

    fun onUiResume(previewView: PreviewView?) {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) return

        if (previewView != null) {
            cameraEngine.attachPreviewView(previewView, forceRefreshSurface = true)
        }
        if (!cameraEngine.isBound()) {
            // Rebind cleanly after returning from background or if hardware session errored
            cameraEngine.bind(this, _config.value, forceRebind = true)
        } else {
            cameraEngine.refreshPreviewSurface()
        }
        audioMonitor.start()
        audioMonitor.setMuted(_config.value.micMuted)
    }

    fun onUiPause() {
        // Keep camera alive only while actively streaming in ForegroundService mode
        if (!_telemetry.value.isStreaming) {
            audioMonitor.stop()
        }
    }

    fun onUiStop() {
        if (!_telemetry.value.isStreaming) {
            cameraEngine.unbind()
            audioMonitor.stop()
        }
    }

    fun toggleStreaming() {
        if (_telemetry.value.isStreaming) {
            stopStreaming()
        } else {
            startStreaming()
        }
    }

    fun startStreaming() {
        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) return

        promoteToForeground()
        acquireLocks()
        httpServer.start()
        cameraEngine.setStreamingEnabled(true)
        if (!cameraEngine.isBound()) {
            cameraEngine.bind(this, _config.value, forceRebind = true)
        }
        audioMonitor.start()
        audioMonitor.setMuted(_config.value.micMuted)

        val cfg = _config.value
        httpServer.updateStatusMeta(cfg.resolution.label, cfg.targetFps, isStreaming = true)
        _telemetry.update { it.copy(isStreaming = true, statusMessage = "ACTIVE") }
    }

    fun stopStreaming() {
        cameraEngine.setStreamingEnabled(false)
        val cfg = _config.value
        httpServer.updateStatusMeta(cfg.resolution.label, cfg.targetFps, isStreaming = false)
        _telemetry.update {
            it.copy(
                isStreaming = false,
                activeFps = 0,
                bitrateMbps = 0f,
                latencyMs = 0,
                statusMessage = "STANDBY"
            )
        }
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    fun updateConfig(transform: (StreamConfig) -> StreamConfig) {
        val updated = transform(_config.value)
        _config.value = updated
        audioMonitor.setMuted(updated.micMuted)
        httpServer.updateStatusMeta(
            resolutionLabel = updated.resolution.label,
            targetFps = updated.targetFps,
            isStreaming = _telemetry.value.isStreaming
        )
        if (cameraEngine.isBound()) {
            cameraEngine.updateLiveConfig(updated)
        } else {
            val hasCamera = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (hasCamera) {
                cameraEngine.bind(this, updated, forceRebind = true)
            }
        }
    }

    fun tapToFocus(normX: Float, normY: Float) {
        cameraEngine.tapToFocus(normX, normY)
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
            .setContentTitle("PrismCam • Streaming Live")
            .setContentText("http://$ip:$port/video")
            .setColor(0xFFA3E635.toInt())
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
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
        const val ACTION_START_STREAM = "com.prismcam.app.ACTION_START_STREAM"
        const val ACTION_STOP_STREAM = "com.prismcam.app.ACTION_STOP_STREAM"
        private const val NOTIFICATION_ID = 4747
    }
}
