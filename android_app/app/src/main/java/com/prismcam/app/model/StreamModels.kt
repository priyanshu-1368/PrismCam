package com.prismcam.app.model

import android.hardware.camera2.CaptureRequest
import android.util.Size
import androidx.compose.runtime.Immutable

enum class AppTab(val label: String) {
    HUB("Hub"),
    CAMERA("Camera"),
    SETTINGS("Settings")
}

enum class ConnectionMode(val label: String) {
    WIFI_LAN("Wi-Fi LAN"),
    USB_ADB("USB (ADB)")
}

enum class StreamResolution(
    val label: String,
    val width: Int,
    val height: Int,
    val defaultQuality: Int
) {
    SD_480("480p", 854, 480, 75),
    HD_720("720p", 1280, 720, 76),
    FHD_1080("1080p", 1920, 1080, 78);

    fun toLandscapeSize(): Size = Size(width, height)
}

enum class WhiteBalancePreset(val label: String, val awbMode: Int) {
    AUTO("Auto", CaptureRequest.CONTROL_AWB_MODE_AUTO),
    WARM("Warm", CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT),
    DAYLIGHT("Daylight", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
    COOL("Cool", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT)
}

@Immutable
data class StreamConfig(
    val resolution: StreamResolution = StreamResolution.FHD_1080,
    val targetFps: Int = 60,
    val jpegQuality: Int = 78,
    val port: Int = 4747,
    val useFrontCamera: Boolean = false,
    val torchEnabled: Boolean = false,
    val gridEnabled: Boolean = false,
    val mirrorEnabled: Boolean = false,
    val oledSaverEnabled: Boolean = false,
    val micMuted: Boolean = false,
    val autoHideDockOnStream: Boolean = true,
    val exposureEv: Float = 0f,
    val whiteBalance: WhiteBalancePreset = WhiteBalancePreset.AUTO,
    val focusLocked: Boolean = false,
    val exposureLocked: Boolean = false,
    val connectionMode: ConnectionMode = ConnectionMode.WIFI_LAN
)

@Immutable
data class ExposureRangeInfo(
    val minEv: Float = -2.0f,
    val maxEv: Float = 2.0f,
    val stepEv: Float = 0.1f
)

@Immutable
data class StreamTelemetry(
    val isStreaming: Boolean = false,
    val isTestCameraActive: Boolean = false,
    val isCameraActive: Boolean = false,
    val isServerRunning: Boolean = false,
    val activeFps: Int = 0,
    val bitrateMbps: Float = 0f,
    val latencyMs: Int = 0,
    val connectedClients: Int = 0,
    val lastClientIp: String? = null,
    val localIp: String = "0.0.0.0",
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val hasTorch: Boolean = true,
    val audioLevel: Float = 0f,
    val waveformBars: List<Float> = List(24) { 0.08f },
    val exposureRange: ExposureRangeInfo = ExposureRangeInfo(),
    val statusMessage: String = "WAITING"
) {
    fun streamUrl(port: Int, mode: ConnectionMode): String {
        val host = if (mode == ConnectionMode.USB_ADB) "127.0.0.1" else localIp
        return "http://$host:$port/video"
    }
}

@Immutable
data class FocusReticleState(
    val x: Float = 0f,
    val y: Float = 0f,
    val visible: Boolean = false,
    val timestamp: Long = 0L
)
