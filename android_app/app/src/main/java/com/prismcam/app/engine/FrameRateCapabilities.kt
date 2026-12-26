package com.prismcam.app.engine

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.DynamicRangeProfiles
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Range
import android.util.Size
import com.prismcam.app.model.CameraLensInfo
import com.prismcam.app.model.VideoCodec
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hardware camera lens, codec, HDR, and high-FPS (720p@240 / 1080p@120 / 4K@30+) capability probe.
 * Adapted from HandyCam (GPL-3.0, https://github.com/TomOdellSheetMusic/HandyCam).
 */
object FrameRateCapabilities {

    data class Limits(val regular: Int, val highSpeed: Int) {
        val maximum: Int get() = maxOf(regular, highSpeed)
        // Strictly reserve ConstrainedHighSpeedCaptureSession for >60 FPS (120/240) so 30/60 FPS keep full ISP sharpness.
        fun needsHighSpeed(fps: Int): Boolean = fps > 60 && fps <= highSpeed
    }

    fun clampTarget(fps: Int, maximum: Int): Int = fps.coerceIn(15, maximum.coerceAtLeast(15))

    fun selectRange(ranges: List<Range<Int>>, desiredFps: Int): Range<Int>? {
        if (ranges.isEmpty()) return null
        return ranges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
            ?: ranges.filter { it.upper == desiredFps }.maxByOrNull { it.lower }
            ?: ranges.filter { it.upper >= desiredFps }
                .minWithOrNull(compareBy<Range<Int>> { it.upper }.thenByDescending { it.lower })
            ?: ranges.maxByOrNull { it.upper }
    }

    fun selectHighSpeedRange(ranges: Array<Range<Int>>?, desiredFps: Int): Range<Int>? {
        if (ranges.isNullOrEmpty()) return null
        return ranges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
            ?: ranges.filter { it.upper == desiredFps }.maxByOrNull { it.lower }
            ?: ranges.filter { it.upper >= desiredFps }
                .minWithOrNull(compareBy<Range<Int>> { it.upper }.thenByDescending { it.lower })
            ?: ranges.maxByOrNull { it.upper }
    }

    /**
     * Validates requested capture dimensions against BOTH Camera2 StreamConfigurationMap
     * (MediaCodec output class first, then SurfaceTexture fallback) AND MediaCodecInfo.VideoCapabilities
     * so unsupported sizes like missing exact 2560x1440 never cause grey frames.
     */
    fun selectValidatedVideoSize(
        map: android.hardware.camera2.params.StreamConfigurationMap,
        codec: VideoCodec,
        requestedW: Int,
        requestedH: Int
    ): Size {
        val reqW = maxOf(requestedW, requestedH)
        val reqH = minOf(requestedW, requestedH)
        val isHw = codec.isHardwareEncoded
        val mime = if (codec == VideoCodec.HEVC) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC

        val camCandidates = try {
            if (isHw) {
                val mc = map.getOutputSizes(android.media.MediaCodec::class.java)?.toList().orEmpty()
                val st = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
                when {
                    mc.isNotEmpty() && st.isNotEmpty() -> {
                        val stSet = st.toSet()
                        mc.filter { it in stSet }.ifEmpty { mc }
                    }
                    mc.isNotEmpty() -> mc
                    else -> st
                }
            } else {
                map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            }
        } catch (_: Exception) {
            emptyList()
        }

        if (camCandidates.isEmpty()) return Size(reqW, reqH)

        val encoderCaps = if (isHw) {
            try {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }
                    .mapNotNull { info ->
                        try {
                            val c = info.getCapabilitiesForType(mime)
                            if (MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in c.colorFormats) c.videoCapabilities else null
                        } catch (_: Exception) {
                            null
                        }
                    }
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }

        val verified = if (isHw && encoderCaps.isNotEmpty()) {
            camCandidates.filter { s ->
                s.width % 2 == 0 && s.height % 2 == 0 &&
                    encoderCaps.any { vc ->
                        try { vc.isSizeSupported(s.width, s.height) } catch (_: Exception) { false }
                    }
            }.ifEmpty { camCandidates }
        } else {
            camCandidates
        }

        return selectOutputSize(verified, reqW, reqH) ?: Size(reqW, reqH)
    }

    fun selectOutputSize(sizes: List<Size>, width: Int, height: Int): Size? {
        if (sizes.isEmpty() || width <= 0 || height <= 0) return null
        val w = maxOf(width, height)
        val h = minOf(width, height)
        val targetAspect = w.toFloat() / h.toFloat()
        fun aspectDiff(s: Size) = abs(s.width.toFloat() / s.height.toFloat() - targetAspect)
        fun areaDiff(s: Size) = abs(s.width.toLong() * s.height.toLong() - w.toLong() * h.toLong())
        val landscape = sizes.filter { it.width >= it.height }.ifEmpty { sizes }
        landscape.firstOrNull { it.width == w && it.height == h }?.let { return it }
        val similar = landscape.filter { aspectDiff(it) <= 0.06f }
        return if (similar.isNotEmpty()) {
            similar.minWithOrNull(compareBy<Size> { areaDiff(it) }.thenBy { aspectDiff(it) })
        } else {
            landscape.minWithOrNull(compareBy<Size> { aspectDiff(it) }.thenBy { areaDiff(it) })
        }
    }

    fun resolveCameraId(manager: CameraManager, selection: String): String? {
        return try {
            val ids = manager.cameraIdList
            if (ids.isEmpty()) return null
            if (selection != "back" && selection != "front" && selection in ids) {
                return selection
            }
            val wantedFacing = if (selection == "front") {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            ids.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == wantedFacing
            } ?: ids.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun enumerateLenses(manager: CameraManager): List<CameraLensInfo> {
        return try {
            manager.cameraIdList.map { id ->
                val chars = manager.getCameraCharacteristics(id)
                val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "front"
                    CameraCharacteristics.LENS_FACING_BACK -> "back"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "external"
                    else -> "back"
                }
                val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                val focalStr = focal?.let { String.format("%.1fmm", it) } ?: ""
                val mpStr = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let { sz ->
                    val mp = (sz.width.toLong() * sz.height.toLong()).toDouble() / 1_000_000.0
                    String.format("%.0fMP", mp)
                } ?: ""
                val metaLabel = listOf(focalStr, mpStr).filter { it.isNotEmpty() }.joinToString(" • ")
                val role = when {
                    facing == "front" -> "Front"
                    facing == "external" -> "External"
                    focal != null && focal < 3.0f -> "Ultrawide"
                    focal != null && focal > 10.0f -> "Telephoto"
                    else -> "Main Wide"
                }
                val hlg10 = supportsCameraHlg10(chars)
                CameraLensInfo(
                    id = id,
                    displayName = if (metaLabel.isNotEmpty()) "$role ($metaLabel)" else role,
                    facing = facing,
                    focalLengthLabel = metaLabel,
                    supportsHlg10 = hlg10
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun supportsCameraHlg10(chars: CameraCharacteristics?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || chars == null) return false
        return try {
            chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                ?.supportedProfiles
                ?.contains(DynamicRangeProfiles.HLG10) == true
        } catch (_: Exception) {
            false
        }
    }

    fun supportsHevcHardware(): Boolean {
        return try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun supportsHevcHdrEncoder(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 1920, 1080).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                setFeatureEnabled(MediaCodecInfo.CodecCapabilities.FEATURE_HdrEditing, true)
            }
            MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(fmt) != null
        } catch (_: Exception) {
            false
        }
    }

    fun limits(
        manager: CameraManager,
        selection: String,
        width: Int,
        height: Int,
        codec: VideoCodec
    ): Limits {
        val fallback = Limits(30, 0)
        return try {
            if (width <= 0 || height <= 0) return fallback
            val camId = resolveCameraId(manager, selection) ?: return fallback
            val chars = manager.getCameraCharacteristics(camId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return fallback

            val isHw = codec.isHardwareEncoded
            val mime = if (codec == VideoCodec.HEVC) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val reqW = maxOf(width, height)
            val reqH = minOf(width, height)
            val surfaceSizes = try {
                val mc = map.getOutputSizes(android.media.MediaCodec::class.java)?.toList().orEmpty()
                mc.ifEmpty { map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty() }
            } catch (_: Exception) {
                emptyList()
            }
            val size = if (isHw && surfaceSizes.isNotEmpty()) {
                selectValidatedVideoSize(map, codec, reqW, reqH)
            } else {
                Size(reqW, reqH)
            }

            val encoders = if (isHw) {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                    info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                }
            } else {
                emptyList()
            }

            fun encoderSupports(fps: Int): Boolean {
                if (!isHw) return true
                return encoders.any { info ->
                    try {
                        val caps = info.getCapabilitiesForType(mime)
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats &&
                            caps.videoCapabilities?.areSizeAndRateSupported(size.width, size.height, fps.toDouble()) == true
                    } catch (_: Exception) {
                        false
                    }
                }
            }

            val regular = try {
                val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
                val surfArr = map.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
                val durList = mutableListOf<Long>()
                if (size in yuvSizes) {
                    durList.add(map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, size))
                }
                if (isHw && size in surfArr) {
                    durList.add(map.getOutputMinFrameDuration(SurfaceTexture::class.java, size))
                }
                val validDurs = durList.filter { it > 0L }
                val sensorLimit = if (validDurs.isNotEmpty()) {
                    (1_000_000_000.0 / validDurs.max()).roundToInt()
                } else {
                    60
                }
                val aeRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                val best = aeRanges?.map { minOf(it.upper, sensorLimit) }
                    ?.filter { it > 0 && encoderSupports(it) }
                    ?.maxOrNull()
                best ?: if (sensorLimit >= 30) 30 else sensorLimit.coerceAtLeast(15)
            } catch (_: Exception) {
                30
            }

            val highSpeed = if (isHw) {
                try {
                    val hsSizes = map.highSpeedVideoSizes ?: emptyArray()
                    val matchSize = hsSizes.firstOrNull { it.width == size.width && it.height == size.height }
                        ?: hsSizes.firstOrNull { it.width == reqW && it.height == reqH }
                    if (matchSize != null) {
                        map.getHighSpeedVideoFpsRangesFor(matchSize)
                            ?.map { it.upper }
                            ?.filter { it > 60 && encoderSupports(it) }
                            ?.maxOrNull() ?: 0
                    } else {
                        0
                    }
                } catch (_: Exception) {
                    0
                }
            } else {
                0
            }

            Limits(regular.coerceAtLeast(15), highSpeed)
        } catch (_: Exception) {
            fallback
        }
    }
}
