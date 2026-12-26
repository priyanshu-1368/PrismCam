package com.prismcam.app.model

import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Size
import androidx.compose.runtime.Immutable

enum class AppTab(val label: String) {
    HUB("Hub"),
    CAMERA("Camera"),
    SETTINGS("Settings")
}

enum class ConnectionMode(val label: String, val wireName: String) {
    WIFI_LAN("Wi-Fi LAN", "wifi"),
    USB_ADB("USB (ADB)", "usb")
}

enum class PrismThemeId(
    val displayName: String,
    val bgHex: Long,
    val surfaceHex: Long,
    val borderHex: Long,
    val accentHex: Long,
    val accentTextHex: Long,
    val sectionAccentHex: Long = accentHex
) {
    PRISM_LIME(
        displayName = "Prism Lime",
        bgHex = 0xFF0B0D0C,
        surfaceHex = 0xFF151817,
        borderHex = 0xFF262B29,
        accentHex = 0xFFA3E635,
        accentTextHex = 0xFF0B0D0C
    ),
    RACHNI_CYAN(
        displayName = "Rachni Cyan",
        bgHex = 0xFF1E2022,
        surfaceHex = 0xFF2B2E31,
        borderHex = 0xFF3A3E43,
        accentHex = 0xFF00BCD4,
        accentTextHex = 0xFF0B0D0C,
        sectionAccentHex = 0xFFD84A7E
    ),
    AMOLED_PITCH(
        displayName = "AMOLED Pitch",
        bgHex = 0xFF000000,
        surfaceHex = 0xFF0D0F10,
        borderHex = 0xFF222528,
        accentHex = 0xFFE2E8F0,
        accentTextHex = 0xFF0B0D0C
    ),
    CRIMSON_STUDIO(
        displayName = "Crimson Studio",
        bgHex = 0xFF110D0E,
        surfaceHex = 0xFF1C1517,
        borderHex = 0xFF33262A,
        accentHex = 0xFFEF4444,
        accentTextHex = 0xFFFFFFFF
    ),
    COBALT_PRO(
        displayName = "Cobalt Pro",
        bgHex = 0xFF0B101B,
        surfaceHex = 0xFF131B2E,
        borderHex = 0xFF243252,
        accentHex = 0xFF3B82F6,
        accentTextHex = 0xFFFFFFFF
    ),
    AMBER_CINEMA(
        displayName = "Amber Cinema",
        bgHex = 0xFF12100C,
        surfaceHex = 0xFF1C1914,
        borderHex = 0xFF332D22,
        accentHex = 0xFFF59E0B,
        accentTextHex = 0xFF0B0D0C
    ),
    ULTRAVIOLET(
        displayName = "Ultraviolet",
        bgHex = 0xFF0F0B16,
        surfaceHex = 0xFF191326,
        borderHex = 0xFF2F2447,
        accentHex = 0xFFA855F7,
        accentTextHex = 0xFFFFFFFF
    ),
    EMERALD_MATRIX(
        displayName = "Emerald Matrix",
        bgHex = 0xFF09110E,
        surfaceHex = 0xFF111E19,
        borderHex = 0xFF1E362C,
        accentHex = 0xFF10B981,
        accentTextHex = 0xFF0B0D0C
    ),
    NORDIC_FROST(
        displayName = "Nordic Frost",
        bgHex = 0xFF1F242D,
        surfaceHex = 0xFF2A303C,
        borderHex = 0xFF3B4352,
        accentHex = 0xFF88C0D0,
        accentTextHex = 0xFF0B0D0C
    ),
    SAKURA_DARK(
        displayName = "Sakura Dark",
        bgHex = 0xFF130D11,
        surfaceHex = 0xFF1E151B,
        borderHex = 0xFF362430,
        accentHex = 0xFFF43F5E,
        accentTextHex = 0xFFFFFFFF
    )
}

enum class StreamResolution(
    val label: String,
    val width: Int,
    val height: Int,
    val defaultQuality: Int,
    val usbOnly: Boolean,
    val h264BitrateBps: Int
) {
    HD_720("720p", 1280, 720, 88, false, 8_000_000),
    FHD_1080("1080p", 1920, 1080, 88, false, 15_000_000),
    QHD_1440("1440p", 2560, 1440, 88, true, 24_000_000),
    UHD_4K("4K", 3840, 2160, 88, true, 32_000_000);

    fun toLandscapeSize(): Size = Size(width, height)
}

enum class VideoCodec(val label: String, val wireName: String) {
    H264("H.264 (Hardware)", "H264"),
    MJPEG("MJPEG (Universal)", "MJPEG")
}

// Static crisp quality presets for MJPEG fallback (NEVER adaptive throttling)
enum class QualityPreset(val label: String, val jpegQuality: Int) {
    STANDARD("Standard", 82),
    HIGH("High", 88),
    ULTRA("Ultra", 92)
}

enum class H264BitratePreset(val mbps: Int, val label: String) {
    M16(16, "16M"),
    M28(28, "28M"),
    M45(45, "45M"),
    M60(60, "60M")
}

enum class FocusMode(val label: String) {
    AUTO("Auto"),
    TAP_LOCK("Tap + Lock"),
    MANUAL("Pro Manual")
}

enum class WhiteBalancePreset(val label: String, val awbMode: Int) {
    AUTO("Auto", CaptureRequest.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("Daylight", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("Cloudy", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    TUNGSTEN("Tungsten", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("Fluorescent", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
    WARM("Warm", CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT),
    COOL("Cool", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT)
}

@Immutable
data class StreamConfig(
    val theme: PrismThemeId = PrismThemeId.PRISM_LIME,
    val resolution: StreamResolution = StreamResolution.FHD_1080,
    val targetFps: Int = 60,
    val codec: VideoCodec = VideoCodec.H264,
    val h264BitrateMbps: Int = 28,
    val qualityPreset: QualityPreset = QualityPreset.HIGH,
    val jpegQuality: Int = 88,
    val port: Int = 4747,
    val landscapeLock: Boolean = false,
    val useFrontCamera: Boolean = false,
    val torchEnabled: Boolean = false,
    val gridEnabled: Boolean = false,
    val mirrorEnabled: Boolean = false,
    val oledSaverEnabled: Boolean = false,
    val micMuted: Boolean = true, // STRICTLY OFF by default on every launch
    val audioSampleRate: Int = 48000,
    val autoHideDockOnStream: Boolean = true,
    val exposureEv: Float = 0f,
    val whiteBalance: WhiteBalancePreset = WhiteBalancePreset.AUTO,
    val focusMode: FocusMode = FocusMode.AUTO,
    val manualFocusNormalized: Float = 0.25f, // 0f = Infinity, 1f = Macro
    val focusLocked: Boolean = false,
    val exposureLocked: Boolean = false,
    val pinchToZoomEnabled: Boolean = true,
    val zoomRatio: Float = 1.0f,
    val thermalWarningEnabled: Boolean = true,
    val connectionMode: ConnectionMode = ConnectionMode.WIFI_LAN
) {
    val effectiveH264BitrateBps: Int
        get() = h264BitrateMbps.coerceIn(16, 60) * 1_000_000
}

@Immutable
data class ExposureRangeInfo(
    val minEv: Float = -2.0f,
    val maxEv: Float = 2.0f,
    val stepEv: Float = 0.1f
)

@Immutable
data class StreamTelemetry(
    val deviceModel: String = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
    val isStreaming: Boolean = false,
    val isTestCameraActive: Boolean = false,
    val isCameraActive: Boolean = false,
    val isServerRunning: Boolean = false,
    val activeFps: Int = 0,
    val bitrateMbps: Float = 0f,
    val latencyMs: Int = 0,
    val connectedClients: Int = 0,
    val h264Clients: Int = 0,
    val mjpegClients: Int = 0,
    val lastClientIp: String? = null,
    val localIp: String = "0.0.0.0",
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val temperatureC: Float = 28.0f,
    val hasTorch: Boolean = true,
    val minFocusDistance: Float = 0f,
    val minZoomRatio: Float = 1.0f,
    val maxZoomRatio: Float = 4.0f,
    val supportedResolutions: Set<StreamResolution> = setOf(StreamResolution.HD_720, StreamResolution.FHD_1080),
    val audioLevel: Float = 0f,
    val waveformBars: List<Float> = List(24) { 0.08f },
    val exposureRange: ExposureRangeInfo = ExposureRangeInfo(),
    val statusMessage: String = "WAITING"
) {
    val isThermalWarning: Boolean
        get() = temperatureC >= 42.0f || batteryPercent <= 10

    fun streamUrl(port: Int, mode: ConnectionMode, codec: VideoCodec = VideoCodec.H264): String {
        val host = if (mode == ConnectionMode.USB_ADB) "127.0.0.1" else localIp
        val path = if (codec == VideoCodec.H264) "/h264" else "/video"
        return "http://$host:$port$path"
    }
}

@Immutable
data class FocusReticleState(
    val x: Float = 0f,
    val y: Float = 0f,
    val visible: Boolean = false,
    val locked: Boolean = false,
    val timestamp: Long = 0L
)
