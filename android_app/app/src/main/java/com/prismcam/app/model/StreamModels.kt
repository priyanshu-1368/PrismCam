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

enum class StreamSource(val label: String, val wireName: String) {
    CAMERA("Camera", "camera"),
    SCREEN("Screen Share", "screen")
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
    );

    companion object {
        fun fromNameOrNull(name: String?): PrismThemeId? {
            if (name.isNullOrBlank()) return null
            return entries.firstOrNull {
                it.displayName.equals(name, ignoreCase = true) || it.name.equals(name, ignoreCase = true)
            }
        }
    }
}

enum class StreamResolution(
    val label: String,
    val width: Int,
    val height: Int,
    val suggestedMaxFps: Int
) {
    HD_720("720p", 1280, 720, 240),
    FHD_1080("1080p", 1920, 1080, 120),
    QHD_1440("1440p", 2560, 1440, 60),
    UHD_4K("4K", 3840, 2160, 30);

    fun toLandscapeSize(): Size = Size(width, height)

    companion object {
        fun alignToEven(value: Int, minVal: Int = 320, maxVal: Int = 3840): Int {
            val clamped = value.coerceIn(minVal, maxVal)
            return (clamped and 1.inv()).coerceAtLeast(minVal)
        }

        fun fromDimensions(w: Int, h: Int): StreamResolution? {
            val lw = maxOf(w, h)
            val lh = minOf(w, h)
            return entries.firstOrNull { it.width == lw && it.height == lh }
        }
    }
}

enum class VideoCodec(
    val label: String,
    val shortLabel: String,
    val wireName: String,
    val droidCamPath: String,
    val mimeType: String
) {
    H264("H.264 / AVC", "AVC", "AVC", "avc", "video/avc"),
    HEVC("HEVC / H.265", "HEVC", "HEVC", "hevc", "video/hevc"),
    MJPEG("MJPEG", "MJPEG", "MJPEG", "jpg", "");

    val isHardwareEncoded: Boolean get() = this != MJPEG

    companion object {
        fun fromWire(raw: String?): VideoCodec {
            return when (raw?.trim()?.lowercase()) {
                "hevc", "h265", "h.265" -> HEVC
                "mjpeg", "mjpg", "jpg", "jpeg" -> MJPEG
                else -> H264
            }
        }
    }
}

enum class BitratePreset(val mbps: Int, val label: String) {
    AUTO(-1, "Auto"),
    M8(8, "8M"),
    M16(16, "16M"),
    M28(28, "28M"),
    M45(45, "45M"),
    M60(60, "60M")
}

enum class AntiBandingMode(val label: String, val wireName: String, val cameraMode: Int) {
    HZ_50("50 Hz", "50hz", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ),
    HZ_60("60 Hz", "60hz", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_60HZ),
    AUTO("Auto", "auto", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO),
    OFF("Off", "off", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_OFF);

    companion object {
        fun fromWire(raw: String?): AntiBandingMode = when (raw?.lowercase()) {
            "60hz", "60" -> HZ_60
            "auto" -> AUTO
            "off" -> OFF
            else -> HZ_50
        }
    }
}

enum class FocusMode(val label: String, val wireName: String) {
    AUTO("Auto", "auto"),
    TAP_LOCK("Tap + Lock", "tap_lock"),
    MANUAL("Pro Manual", "manual");

    companion object {
        fun fromWire(raw: String?): FocusMode = when (raw?.lowercase()) {
            "manual" -> MANUAL
            "tap_lock", "lock" -> TAP_LOCK
            else -> AUTO
        }
    }
}

enum class WhiteBalancePreset(val label: String, val wireName: String, val awbMode: Int) {
    AUTO("Auto", "auto", CaptureRequest.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("Daylight", "daylight", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("Cloudy", "cloudy", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    TUNGSTEN("Tungsten", "tungsten", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("Fluorescent", "fluorescent", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
    WARM("Warm", "warm", CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT),
    COOL("Cool", "cool", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT);

    companion object {
        fun fromWire(raw: String?): WhiteBalancePreset = when (raw?.lowercase()) {
            "daylight" -> DAYLIGHT
            "cloudy" -> CLOUDY
            "tungsten", "incandescent", "warm" -> TUNGSTEN
            "fluorescent", "cool" -> FLUORESCENT
            else -> AUTO
        }
    }
}

@Immutable
data class CameraLensInfo(
    val id: String,
    val displayName: String,
    val facing: String,
    val focalLengthLabel: String = "",
    val supportsHlg10: Boolean = false
)

@Immutable
data class StreamConfig(
    val theme: PrismThemeId = PrismThemeId.PRISM_LIME,
    val source: StreamSource = StreamSource.CAMERA,
    val resolution: StreamResolution = StreamResolution.FHD_1080,
    val useCustomResolution: Boolean = false,
    val customWidth: Int = 1920,
    val customHeight: Int = 1080,
    val targetFps: Int = 60,
    val codec: VideoCodec = VideoCodec.H264,
    val bitrateAuto: Boolean = false,
    val bitrateMbps: Int = 28,
    val jpegQuality: Int = 85,
    val hdrEnabled: Boolean = false,
    val port: Int = 4747,
    val mdnsEnabled: Boolean = true,
    val webControlEnabled: Boolean = false,
    val webLocalhostOnly: Boolean = false,
    val webControlPort: Int = 8080,
    val landscapeLock: Boolean = false,
    val selectedCameraId: String = "back",
    val useFrontCamera: Boolean = false,
    val torchEnabled: Boolean = false,
    val gridEnabled: Boolean = false,
    val mirrorEnabled: Boolean = false,
    val oledSaverEnabled: Boolean = false,
    val micMuted: Boolean = true, // STRICTLY OFF by default on every launch
    val audioSampleRate: Int = 44100,
    val exposureEv: Float = 0f,
    val antiBanding: AntiBandingMode = AntiBandingMode.HZ_50,
    val whiteBalance: WhiteBalancePreset = WhiteBalancePreset.AUTO,
    val focusMode: FocusMode = FocusMode.AUTO,
    val manualFocusNormalized: Float = 0.25f, // 0f = Infinity, 1f = Macro
    val focusLocked: Boolean = false,
    val exposureLocked: Boolean = false,
    val pinchToZoomEnabled: Boolean = true,
    val tapFocusReticleEnabled: Boolean = true,
    val zoomRatio: Float = 1.0f,
    val thermalWarningEnabled: Boolean = true,
    val connectionMode: ConnectionMode = ConnectionMode.WIFI_LAN
) {
    val activeWidth: Int
        get() = if (useCustomResolution) StreamResolution.alignToEven(maxOf(customWidth, customHeight), 320, 3840) else resolution.width

    val activeHeight: Int
        get() = if (useCustomResolution) StreamResolution.alignToEven(minOf(customWidth, customHeight), 240, 2160) else resolution.height

    val resolutionLabel: String
        get() = if (useCustomResolution) "${activeWidth}x${activeHeight}" else resolution.label

    fun effectiveBitrateBps(width: Int = activeWidth, height: Int = activeHeight, fps: Int = targetFps): Int {
        return if (bitrateAuto) {
            // Generous FPS-proportional bitrate (e.g., ~31 Mbps at 1080p60) to keep 60 FPS razor-sharp.
            ((width.toLong() * height.toLong() * fps.coerceAtLeast(15)) / 4L)
                .toInt()
                .coerceIn(2_000_000, 65_000_000)
        } else {
            bitrateMbps.coerceIn(2, 65) * 1_000_000
        }
    }

    fun toLandscapeSize(): Size = Size(activeWidth, activeHeight)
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
    val isScreenSharing: Boolean = false,
    val isServerRunning: Boolean = false,
    val isServerPaused: Boolean = false,
    val isWebServerRunning: Boolean = false,
    val webPin: String = "",
    val webActiveSessions: Int = 0,
    val isHdrActive: Boolean = false,
    val activeCodec: VideoCodec = VideoCodec.H264,
    val activeSource: StreamSource = StreamSource.CAMERA,
    val activeFps: Int = 0,
    val bitrateMbps: Float = 0f,
    val latencyMs: Int = 0,
    val connectedClients: Int = 0,
    val droidCamClients: Int = 0,
    val audioClients: Int = 0,
    val lastClientIp: String? = null,
    val localIp: String = "0.0.0.0",
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val temperatureC: Float = 28.0f,
    val hasTorch: Boolean = true,
    val minFocusDistance: Float = 0f,
    val minZoomRatio: Float = 1.0f,
    val maxZoomRatio: Float = 4.0f,
    val regularMaxFps: Int = 60,
    val highSpeedMaxFps: Int = 0,
    val activeMaxFps: Int = 60,
    val hdrSupported: Boolean = false,
    val hevcSupported: Boolean = true,
    val hdrStatusNote: String = "",
    val availableLenses: List<CameraLensInfo> = emptyList(),
    val screenWidth: Int = 1920,
    val screenHeight: Int = 1080,
    val audioLevel: Float = 0f,
    val waveformBars: List<Float> = List(24) { 0.08f },
    val exposureRange: ExposureRangeInfo = ExposureRangeInfo(),
    val statusMessage: String = "WAITING"
) {
    val isThermalWarning: Boolean
        get() = temperatureC >= 42.0f || batteryPercent <= 10

    fun droidCamUrl(port: Int, mode: ConnectionMode, codec: VideoCodec): String {
        val host = if (mode == ConnectionMode.USB_ADB) "127.0.0.1" else localIp
        return "http://$host:$port/v5/video/${codec.droidCamPath}"
    }

    fun webControlUrl(webPort: Int, mode: ConnectionMode, localhostOnly: Boolean = false): String {
        val host = if (localhostOnly || mode == ConnectionMode.USB_ADB) "127.0.0.1" else localIp
        return "http://$host:$webPort"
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
