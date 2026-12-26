package com.prismcam.app.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.prismcam.app.model.VideoCodec
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Unified zero-copy hardware video encoder (H.264/AVC & HEVC/H.265 + optional HLG10 HDR).
 *
 * Implements a strict 3-tier safe MediaCodec configuration fallback so OEM rejections
 * log the exact cause and step down cleanly instead of stalling at 0 frames:
 * - Tier 1: Requested advanced profile (HEVC Main10 HLG10 HDR on API 33+, or High/Baseline SDR)
 * - Tier 2: Safe SDR without explicit profile/level (CBR, I-frame = 1s, 0 B-frames on API 29+)
 * - Tier 3: Minimal universal MediaFormat (width, height, COLOR_FormatSurface, bitrate, fps, i-frame)
 *
 * Captures and concatenates csd-0..csd-2 (VPS+SPS+PPS for HEVC, SPS+PPS for AVC) so DroidCam
 * PC Client receives the exact binary config packet (ptsUs = -1L) on connect.
 */
class VideoHardwareEncoder(
    private val onEncodedChunk: (bytes: ByteArray, ptsUs: Long, isKeyFrame: Boolean, latencyMs: Int, configGen: Long, configBytes: ByteArray?) -> Unit,
    private val onCodecConfigReady: (configBytes: ByteArray, configGen: Long) -> Unit = { _, _ -> }
) {
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val configGenCounter = AtomicLong(0L)

    private var configuredWidth = 0
    private var configuredHeight = 0
    private var configuredFps = 60
    private var configuredCodec: VideoCodec = VideoCodec.H264
    private var configuredHdr = false
    private var currentBitrateBps = DEFAULT_BITRATE_BPS

    @Volatile
    var isHdrActive: Boolean = false
        private set

    @Volatile
    var codecConfig: ByteArray? = null
        private set

    @Volatile
    var currentConfigGen: Long = 0L
        private set

    private val bufferInfo = MediaCodec.BufferInfo()

    @Synchronized
    fun createOrReuseInputSurface(
        videoCodec: VideoCodec,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
        requestHdr: Boolean
    ): Surface? {
        val evenW = (width and 1.inv()).coerceIn(320, 3840)
        val evenH = (height and 1.inv()).coerceIn(240, 2160)
        val safeFps = fps.coerceIn(15, 240)
        val safeBitrate = bitrateBps.coerceIn(MIN_BITRATE_BPS, MAX_BITRATE_BPS)
        val mime = if (videoCodec == VideoCodec.HEVC) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val wantHdr = videoCodec == VideoCodec.HEVC && requestHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        val existing = inputSurface
        if (codec != null &&
            existing != null &&
            existing.isValid &&
            configuredCodec == videoCodec &&
            configuredWidth == evenW &&
            configuredHeight == evenH &&
            configuredFps == safeFps &&
            configuredHdr == wantHdr
        ) {
            if (safeBitrate != currentBitrateBps) setBitrate(safeBitrate)
            return existing
        }

        stop()

        val attempts = buildTieredFormats(mime, videoCodec, evenW, evenH, safeFps, safeBitrate, wantHdr)
        for (attempt in attempts) {
            var encoder: MediaCodec? = null
            try {
                val explicitName = if (attempt.isHdr || safeFps > 60) {
                    try {
                        MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(attempt.format)
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                if (attempt.isHdr && explicitName == null) {
                    Log.w(TAG, "Tier ${attempt.tier} (${attempt.label}): no hardware HEVC Main10 HDR encoder matched; stepping down")
                    continue
                }

                encoder = if (explicitName != null) {
                    MediaCodec.createByCodecName(explicitName)
                } else {
                    MediaCodec.createEncoderByType(mime)
                }

                val caps = try {
                    encoder.codecInfo.getCapabilitiesForType(mime)
                } catch (_: Exception) {
                    null
                }
                val brRange = caps?.videoCapabilities?.bitrateRange
                if (brRange != null) {
                    attempt.format.setInteger(
                        MediaFormat.KEY_BIT_RATE,
                        safeBitrate.coerceIn(brRange.lower, brRange.upper)
                    )
                }

                encoder.configure(attempt.format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = encoder.createInputSurface()
                encoder.start()

                codec = encoder
                inputSurface = surface
                configuredWidth = evenW
                configuredHeight = evenH
                configuredFps = safeFps
                configuredCodec = videoCodec
                configuredHdr = attempt.isHdr
                isHdrActive = attempt.isHdr
                currentBitrateBps = attempt.format.getInteger(MediaFormat.KEY_BIT_RATE)
                codecConfig = null
                running.set(true)

                drainThread = Thread({ drainLoop(encoder) }, "PrismCam-VideoDrain").apply {
                    priority = Thread.NORM_PRIORITY + 1
                    isDaemon = true
                    start()
                }

                val info = "${videoCodec.wireName} Tier ${attempt.tier} (${attempt.label}) ${evenW}x${evenH}@${safeFps}fps hdr=$isHdrActive ${currentBitrateBps / 1_000_000}Mbps"
                WireDiagnostics.setActiveEncoderInfo(info)
                WireDiagnostics.log("ENC", "Started $info")
                return surface
            } catch (e: Exception) {
                WireDiagnostics.log("ENC", "Tier ${attempt.tier} (${attempt.label}) failed: ${e.javaClass.simpleName}: ${e.message}")
                Log.w(TAG, "Tier ${attempt.tier} (${attempt.label}) configure failed: ${e.javaClass.simpleName}: ${e.message}")
                try { encoder?.release() } catch (_: Exception) {}
            }
        }

        WireDiagnostics.setActiveEncoderInfo("ERROR: All 3 tiers failed")
        WireDiagnostics.log("ENC", "ALL 3 tiers failed for ${videoCodec.wireName} ${evenW}x${evenH}@${safeFps}fps")
        return null
    }

    private data class FormatAttempt(val tier: Int, val label: String, val isHdr: Boolean, val format: MediaFormat)

    private fun buildTieredFormats(
        mime: String,
        videoCodec: VideoCodec,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
        wantHdr: Boolean
    ): List<FormatAttempt> {
        val list = mutableListOf<FormatAttempt>()

        // Tier 1: Advanced profile (HLG10 Main10 HDR for HEVC on API 33+, or High/Baseline SDR)
        if (wantHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(
                FormatAttempt(
                    tier = 1,
                    label = "HEVC Main10 HLG10 HDR",
                    isHdr = true,
                    format = MediaFormat.createVideoFormat(mime, width, height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                        setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
                        setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                        setFeatureEnabled(MediaCodecInfo.CodecCapabilities.FEATURE_HdrEditing, true)
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                        setInteger(MediaFormat.KEY_LATENCY, 0)
                    }
                )
            )
        } else {
            // Tier 1: Prefer VBR for sharper high-motion detail at 60 FPS (falls back to CBR in Tier 2).
            val tier1Label = if (videoCodec == VideoCodec.HEVC) "HEVC Main VBR Low-Latency" else "AVC High VBR Low-Latency"
            list.add(
                FormatAttempt(
                    tier = 1,
                    label = tier1Label,
                    isHdr = false,
                    format = MediaFormat.createVideoFormat(mime, width, height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
                            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        } else if (videoCodec == VideoCodec.H264) {
                            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            setInteger(MediaFormat.KEY_LATENCY, 0)
                        }
                        if (videoCodec == VideoCodec.HEVC) {
                            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                        }
                    }
                )
            )
        }

        // Tier 2: Safe SDR without explicit profile/level or latency flags
        list.add(
            FormatAttempt(
                tier = 2,
                label = "${videoCodec.wireName} Safe SDR CBR",
                isHdr = false,
                format = MediaFormat.createVideoFormat(mime, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                }
            )
        )

        // Tier 3: Minimal universal fallback
        list.add(
            FormatAttempt(
                tier = 3,
                label = "${videoCodec.wireName} Minimal Universal",
                isHdr = false,
                format = MediaFormat.createVideoFormat(mime, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
            )
        )

        return list
    }

    @Synchronized
    fun setBitrate(newBitrateBps: Int) {
        val encoder = codec ?: return
        val clamped = newBitrateBps.coerceIn(MIN_BITRATE_BPS, MAX_BITRATE_BPS)
        try {
            val mime = if (configuredCodec == VideoCodec.HEVC) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val range = encoder.codecInfo.getCapabilitiesForType(mime).videoCapabilities?.bitrateRange
            val target = if (range != null) clamped.coerceIn(range.lower, range.upper) else clamped
            encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, target) })
            currentBitrateBps = target
            Log.i(TAG, "Live bitrate updated to ${target / 1_000_000} Mbps")
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun requestKeyFrame() {
        val encoder = codec ?: return
        try {
            encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: Exception) {
        }
    }

    private fun drainLoop(encoder: MediaCodec) {
        var lastPtsUs = 0L
        while (running.get()) {
            val t0 = SystemClock.elapsedRealtime()
            val outIdx = try {
                encoder.dequeueOutputBuffer(bufferInfo, 5_000L)
            } catch (_: Exception) {
                break
            }

            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    try {
                        val outFmt = encoder.outputFormat
                        val parts = (0..2).mapNotNull { idx ->
                            outFmt.getByteBuffer("csd-$idx")?.duplicate()?.let { buf ->
                                ByteArray(buf.remaining()).also { buf.get(it) }
                            }
                        }
                        if (parts.isNotEmpty()) {
                            val total = parts.sumOf { it.size }
                            val combined = ByteArray(total)
                            var offset = 0
                            for (p in parts) {
                                System.arraycopy(p, 0, combined, offset, p.size)
                                offset += p.size
                            }
                            codecConfig = combined
                            val gen = configGenCounter.incrementAndGet()
                            currentConfigGen = gen
                            onCodecConfigReady(combined, gen)
                            WireDiagnostics.log("ENC", "Captured ${configuredCodec.wireName} CSD gen=$gen (${combined.size}B) ${configuredWidth}x${configuredHeight} via FORMAT_CHANGED")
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
                            val ptsUs = bufferInfo.presentationTimeUs
                            val latencyMs = if (lastPtsUs > 0L) {
                                ((ptsUs - lastPtsUs) / 1000L).toInt().coerceIn(1, 100)
                            } else {
                                (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                            }
                            lastPtsUs = ptsUs

                            if (isConfig) {
                                codecConfig = chunk
                                val gen = configGenCounter.incrementAndGet()
                                currentConfigGen = gen
                                onCodecConfigReady(chunk, gen)
                                WireDiagnostics.log("ENC", "Captured inline ${configuredCodec.wireName} CSD gen=$gen (${chunk.size}B) ${configuredWidth}x${configuredHeight}")
                            } else {
                                val cfgSnap = codecConfig
                                val genSnap = currentConfigGen
                                onEncodedChunk(chunk, ptsUs, isKey, latencyMs, genSnap, cfgSnap)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Video encoder drain warning", e)
                    } finally {
                        try { encoder.releaseOutputBuffer(outIdx, false) } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        val t = drainThread
        drainThread = null
        val enc = codec
        codec = null
        val surf = inputSurface
        inputSurface = null
        codecConfig = null
        configuredWidth = 0
        configuredHeight = 0
        configuredHdr = false
        isHdrActive = false
        WireDiagnostics.setActiveEncoderInfo("Idle (stopped)")

        if (t != null && t !== Thread.currentThread()) {
            try { t.join(400) } catch (_: InterruptedException) {}
        }
        try { enc?.stop() } catch (_: Exception) {}
        try { enc?.release() } catch (_: Exception) {}
        try { surf?.release() } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "VideoHardwareEncoder"
        private const val MIN_BITRATE_BPS = 1_000_000
        private const val DEFAULT_BITRATE_BPS = 28_000_000
        private const val MAX_BITRATE_BPS = 65_000_000
    }
}
