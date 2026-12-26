package com.prismcam.app.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-copy hardware H.264 (video/avc) Annex-B encoder using MediaCodec.createInputSurface().
 *
 * Fed directly by pure native Camera2 ISP frames on COLOR_FormatSurface:
 * - Zero CPU YUV copying & zero U/V chroma plane swap
 * - H.264 High Profile on API 29+ (with mandatory KEY_MAX_B_FRAMES = 0); Baseline on API 26–28
 * - BITRATE_MODE_VBR with automatic fallback to BITRATE_MODE_CBR
 * - Supports 16 / 28 / 45 / 60 Mbps crisp bitrate options clamped to hardware capabilities
 * - Prepends cached SPS/PPS Annex-B NAL units onto IDR keyframes for instant PC join
 */
class H264HardwareEncoder(
    private val onEncodedChunk: (bytes: ByteArray, isKeyFrame: Boolean, latencyMs: Int) -> Unit
) {
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)

    private var configuredWidth = 0
    private var configuredHeight = 0
    private var configuredFps = 60
    private var currentBitrateBps = DEFAULT_BITRATE_BPS
    private var spsPps: ByteArray? = null

    private val bufferInfo = MediaCodec.BufferInfo()

    @Synchronized
    fun createOrReuseInputSurface(width: Int, height: Int, fps: Int, bitrateBps: Int): Surface? {
        val evenW = (width and 1.inv()).coerceAtLeast(320)
        val evenH = (height and 1.inv()).coerceAtLeast(240)
        val safeFps = fps.coerceIn(15, 60)
        val safeBitrate = bitrateBps.coerceIn(MIN_BITRATE_BPS, MAX_BITRATE_BPS)

        val existingSurface = inputSurface
        if (codec != null &&
            existingSurface != null &&
            existingSurface.isValid &&
            configuredWidth == evenW &&
            configuredHeight == evenH &&
            configuredFps == safeFps
        ) {
            if (safeBitrate != currentBitrateBps) {
                setBitrate(safeBitrate)
            }
            return existingSurface
        }

        stop()

        val encoder = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to instantiate video/avc MediaCodec", e)
            return null
        }

        return try {
            val avcCaps = try {
                encoder.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
            } catch (_: Exception) {
                null
            }
            val bitrateRange = avcCaps?.videoCapabilities?.bitrateRange
            val clampedBitrate = if (bitrateRange != null) {
                safeBitrate.coerceIn(bitrateRange.lower, bitrateRange.upper)
            } else {
                safeBitrate
            }
            val supportsVbr = avcCaps?.encoderCapabilities?.isBitrateModeSupported(
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            ) == true
            val supportsCbr = avcCaps?.encoderCapabilities?.isBitrateModeSupported(
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
            ) == true

            if (avcCaps?.videoCapabilities?.isSizeSupported(evenW, evenH) == false) {
                Log.w(TAG, "Encoder reports ${evenW}x${evenH} unsupported; attempting configure anyway")
            }

            val preferredProfileLevel = chooseProfileLevel(avcCaps, evenW, evenH, safeFps)
            val preferredMode = when {
                supportsVbr -> MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                supportsCbr -> MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                else -> null
            }

            val attempts = buildList {
                // Attempt 1: High profile (API 29+) or Baseline (API 26–28) with VBR -> CBR fallback
                add(
                    buildFormat(
                        width = evenW,
                        height = evenH,
                        fps = safeFps,
                        bitrateBps = clampedBitrate,
                        bitrateMode = preferredMode,
                        profile = preferredProfileLevel?.first,
                        level = preferredProfileLevel?.second,
                        includeLowLatency = true
                    )
                )
                // Attempt 2: CBR fallback without explicit High profile
                if (supportsCbr && preferredMode != MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) {
                    add(
                        buildFormat(
                            width = evenW,
                            height = evenH,
                            fps = safeFps,
                            bitrateBps = clampedBitrate,
                            bitrateMode = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR,
                            profile = null,
                            level = null,
                            includeLowLatency = true
                        )
                    )
                } else {
                    add(
                        buildFormat(
                            width = evenW,
                            height = evenH,
                            fps = safeFps,
                            bitrateBps = clampedBitrate,
                            bitrateMode = preferredMode,
                            profile = null,
                            level = null,
                            includeLowLatency = true
                        )
                    )
                }
                // Attempt 3: Minimal universal fallback
                add(
                    buildFormat(
                        width = evenW,
                        height = evenH,
                        fps = safeFps,
                        bitrateBps = clampedBitrate,
                        bitrateMode = null,
                        profile = null,
                        level = null,
                        includeLowLatency = false
                    )
                )
            }

            var configured = false
            var lastError: Exception? = null
            for ((idx, fmt) in attempts.withIndex()) {
                try {
                    encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    configured = true
                    if (idx > 0) {
                        Log.w(TAG, "H.264 encoder configured using fallback attempt #${idx + 1}")
                    } else {
                        val modeName = when (preferredMode) {
                            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR -> "VBR"
                            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR -> "CBR"
                            else -> "DEFAULT"
                        }
                        val profileName = when (preferredProfileLevel?.first) {
                            MediaCodecInfo.CodecProfileLevel.AVCProfileHigh -> "High"
                            MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline -> "Baseline"
                            else -> "Auto"
                        }
                        Log.i(
                            TAG,
                            "Configured H.264 ${evenW}x${evenH}@${safeFps} profile=$profileName mode=$modeName bitrate=${clampedBitrate / 1_000_000} Mbps"
                        )
                    }
                    break
                } catch (e: Exception) {
                    lastError = e
                    try {
                        encoder.reset()
                    } catch (_: Exception) {
                    }
                }
            }

            if (!configured) {
                throw lastError ?: IllegalStateException("All H.264 encoder configure attempts failed")
            }

            val surface = encoder.createInputSurface()
            encoder.start()

            codec = encoder
            inputSurface = surface
            configuredWidth = evenW
            configuredHeight = evenH
            configuredFps = safeFps
            currentBitrateBps = clampedBitrate
            spsPps = null
            running.set(true)

            drainThread = Thread({ drainLoop(encoder) }, "PrismCam-H264Drain").apply {
                priority = Thread.NORM_PRIORITY + 1
                isDaemon = true
                start()
            }

            surface
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start Surface H.264 encoder", e)
            try {
                encoder.release()
            } catch (_: Exception) {
            }
            stop()
            null
        }
    }

    private fun buildFormat(
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
        bitrateMode: Int?,
        profile: Int?,
        level: Int?,
        includeLowLatency: Boolean
    ): MediaFormat {
        return MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (bitrateMode != null) {
                setInteger(MediaFormat.KEY_BITRATE_MODE, bitrateMode)
            }
            if (profile != null) {
                setInteger(MediaFormat.KEY_PROFILE, profile)
            }
            if (level != null) {
                setInteger(MediaFormat.KEY_LEVEL, level)
            }
            if (includeLowLatency) {
                setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                setInteger(MediaFormat.KEY_PRIORITY, 0) // Realtime priority
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // Mandatory 0 B-frames for zero-reorder low-latency streaming
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LATENCY, 0)
                }
            }
        }
    }

    private fun chooseProfileLevel(
        caps: MediaCodecInfo.CodecCapabilities?,
        width: Int,
        height: Int,
        fps: Int
    ): Pair<Int, Int?>? {
        val levels = caps?.profileLevels ?: return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline to null
        } else {
            null
        }

        // On API 26–28 KEY_MAX_B_FRAMES does not exist, so Baseline guarantees zero B-frame reordering lag
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val baseline = levels
                .filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline }
                .maxByOrNull { it.level }
            return MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline to baseline?.level
        }

        val pixels = width * height
        val neededLevel = when {
            pixels >= 3840 * 2160 && fps >= 50 -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
            pixels >= 2560 * 1440 -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
            pixels >= 1920 * 1080 && fps >= 50 -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
            pixels >= 1920 * 1080 -> MediaCodecInfo.CodecProfileLevel.AVCLevel4
            fps >= 50 -> MediaCodecInfo.CodecProfileLevel.AVCLevel32
            else -> MediaCodecInfo.CodecProfileLevel.AVCLevel31
        }

        val highLevels = levels.filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }
        if (highLevels.isNotEmpty()) {
            val chosen = highLevels
                .filter { it.level >= neededLevel }
                .minByOrNull { it.level }
                ?: highLevels.maxByOrNull { it.level }
            return MediaCodecInfo.CodecProfileLevel.AVCProfileHigh to chosen?.level
        }

        val mainLevels = levels.filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileMain }
        if (mainLevels.isNotEmpty()) {
            val chosen = mainLevels
                .filter { it.level >= neededLevel }
                .minByOrNull { it.level }
                ?: mainLevels.maxByOrNull { it.level }
            return MediaCodecInfo.CodecProfileLevel.AVCProfileMain to chosen?.level
        }

        return null
    }

    @Synchronized
    fun setBitrate(newBitrateBps: Int) {
        val encoder = codec ?: return
        val clamped = newBitrateBps.coerceIn(MIN_BITRATE_BPS, MAX_BITRATE_BPS)
        try {
            val avcRange = encoder.codecInfo
                .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                .videoCapabilities
                ?.bitrateRange
            val target = if (avcRange != null) clamped.coerceIn(avcRange.lower, avcRange.upper) else clamped
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, target)
            }
            encoder.setParameters(params)
            currentBitrateBps = target
            Log.i(TAG, "Updated live H.264 bitrate to ${target / 1_000_000} Mbps")
        } catch (_: Exception) {
            // Optional on some chipsets
        }
    }

    @Synchronized
    fun requestKeyFrame() {
        val encoder = codec ?: return
        try {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            encoder.setParameters(params)
        } catch (_: Exception) {
            // Ignored
        }
    }

    private fun drainLoop(encoder: MediaCodec) {
        var lastPtsUs = 0L
        while (running.get()) {
            val t0 = SystemClock.elapsedRealtime()
            val outIdx = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
            } catch (_: Exception) {
                break
            }

            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    try {
                        val fmt = encoder.outputFormat
                        val csd0 = fmt.getByteBuffer("csd-0")
                        val csd1 = fmt.getByteBuffer("csd-1")
                        val b0 = csd0?.duplicate()?.let { buf ->
                            ByteArray(buf.remaining()).also { buf.get(it) }
                        } ?: ByteArray(0)
                        val b1 = csd1?.duplicate()?.let { buf ->
                            ByteArray(buf.remaining()).also { buf.get(it) }
                        } ?: ByteArray(0)
                        if (b0.isNotEmpty() || b1.isNotEmpty()) {
                            val combined = ByteArray(b0.size + b1.size)
                            System.arraycopy(b0, 0, combined, 0, b0.size)
                            System.arraycopy(b1, 0, combined, b0.size, b1.size)
                            spsPps = combined
                        }
                    } catch (_: Exception) {
                    }
                }
                outIdx >= 0 -> {
                    try {
                        val outBuf = encoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.get(chunk)

                            val flags = bufferInfo.flags
                            val isConfig = (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val isKey = (flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            val latencyMs = if (lastPtsUs > 0L) {
                                ((bufferInfo.presentationTimeUs - lastPtsUs) / 1000L).toInt().coerceIn(1, 60)
                            } else {
                                (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                            }
                            lastPtsUs = bufferInfo.presentationTimeUs

                            if (isConfig) {
                                spsPps = chunk
                            } else if (isKey) {
                                val header = spsPps
                                if (header != null && header.isNotEmpty() && !containsSpsNal(chunk)) {
                                    val combined = ByteArray(header.size + chunk.size)
                                    System.arraycopy(header, 0, combined, 0, header.size)
                                    System.arraycopy(chunk, 0, combined, header.size, chunk.size)
                                    onEncodedChunk(combined, true, latencyMs)
                                } else {
                                    onEncodedChunk(chunk, true, latencyMs)
                                }
                            } else {
                                onEncodedChunk(chunk, false, latencyMs)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "H.264 drain buffer warning", e)
                    } finally {
                        try {
                            encoder.releaseOutputBuffer(outIdx, false)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    private fun containsSpsNal(data: ByteArray): Boolean {
        val scanLimit = minOf(data.size - 4, 128)
        var i = 0
        while (i < scanLimit) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) {
                    if ((data[i + 3].toInt() and 0x1F) == 7) return true
                } else if (i + 4 < data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                    if ((data[i + 4].toInt() and 0x1F) == 7) return true
                }
            }
            i++
        }
        return false
    }

    @Synchronized
    fun stop() {
        running.set(false)
        val t = drainThread
        drainThread = null
        val encoder = codec
        codec = null
        val surface = inputSurface
        inputSurface = null
        spsPps = null
        configuredWidth = 0
        configuredHeight = 0

        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(350)
            } catch (_: InterruptedException) {
            }
        }
        if (encoder != null) {
            try {
                encoder.stop()
            } catch (_: Exception) {
            }
            try {
                encoder.release()
            } catch (_: Exception) {
            }
        }
        if (surface != null) {
            try {
                surface.release()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val TAG = "H264HardwareEncoder"
        private const val MIN_BITRATE_BPS = 2_000_000
        private const val DEFAULT_BITRATE_BPS = 28_000_000
        private const val MAX_BITRATE_BPS = 65_000_000
    }
}
