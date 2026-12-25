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
 * Feeding CameraX frames straight onto COLOR_FormatSurface eliminates ALL CPU YUV-to-NV12/NV21
 * byte copying, completely exterminates U/V chroma plane swap (blue-skin) bugs, minimizes
 * battery/RAM usage, and unlocks rock-solid 1080p60 (Wi-Fi) / 4K60 (USB).
 *
 * Prepends cached SPS/PPS NAL units onto every IDR keyframe so PC clients join immediately.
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
    private var currentBitrateBps = 12_000_000
    private var spsPps: ByteArray? = null

    private val bufferInfo = MediaCodec.BufferInfo()

    @Synchronized
    fun createOrReuseInputSurface(width: Int, height: Int, fps: Int, bitrateBps: Int): Surface? {
        val evenW = (width and 1.inv()).coerceAtLeast(320)
        val evenH = (height and 1.inv()).coerceAtLeast(240)
        val safeFps = fps.coerceIn(15, 60)
        val safeBitrate = bitrateBps.coerceIn(2_000_000, 45_000_000)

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

        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, evenW, evenH).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, safeBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, safeFps)
                setInteger(MediaFormat.KEY_OPERATING_RATE, safeFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0) // Realtime priority
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                )
                // MANDATORY 0 B-frames for zero-reorder <100ms streaming latency
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                } else {
                    setInteger(
                        MediaFormat.KEY_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LATENCY, 0)
                }
            }

            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            encoder.start()

            codec = encoder
            inputSurface = surface
            configuredWidth = evenW
            configuredHeight = evenH
            configuredFps = safeFps
            currentBitrateBps = safeBitrate
            spsPps = null
            running.set(true)

            drainThread = Thread({ drainLoop(encoder) }, "PrismCam-H264Drain").apply {
                priority = Thread.NORM_PRIORITY + 1
                isDaemon = true
                start()
            }

            Log.i(TAG, "Started zero-copy Surface H.264 encoder ${evenW}x${evenH}@${safeFps} (${safeBitrate / 1_000_000} Mbps)")
            surface
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start Surface H.264 encoder", e)
            stop()
            null
        }
    }

    @Synchronized
    fun setBitrate(newBitrateBps: Int) {
        val encoder = codec ?: return
        val clamped = newBitrateBps.coerceIn(2_000_000, 45_000_000)
        try {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, clamped)
            }
            encoder.setParameters(params)
            currentBitrateBps = clamped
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

    @Synchronized
    fun releaseSurfaceIfMatches(surface: Surface) {
        if (inputSurface === surface) {
            stop()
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
                        if (csd0 != null) {
                            val b0 = ByteArray(csd0.remaining()).also { csd0.get(it) }
                            val b1 = if (csd1 != null) {
                                ByteArray(csd1.remaining()).also { csd1.get(it) }
                            } else {
                                ByteArray(0)
                            }
                            spsPps = b0 + b1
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
                                if (header != null && header.isNotEmpty()) {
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
    }
}
