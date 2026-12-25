package com.prismcam.app.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hardware-accelerated low-latency H.264 (video/avc) Annex-B encoder using MediaCodec.
 * - Prepends cached SPS/PPS NAL units onto every IDR keyframe for instant PC client join.
 * - Supports dynamic bitrate updates (PARAMETER_KEY_VIDEO_BITRATE) for Smart Quality.
 * - Reuses YUV conversion buffers to avoid per-frame GC churn.
 */
class H264HardwareEncoder(
    private val onEncodedChunk: (bytes: ByteArray, isKeyFrame: Boolean, latencyMs: Int) -> Unit
) {
    private var codec: MediaCodec? = null
    private var configuredWidth = 0
    private var configuredHeight = 0
    private var configuredFps = 60
    private var currentBitrateBps = 8_000_000
    private var isSemiPlanar = true
    private var spsPps: ByteArray? = null

    private var yuvBuffer: ByteArray = ByteArray(0)
    private var yRowBuffer: ByteArray = ByteArray(0)
    private var uRowBuffer: ByteArray = ByteArray(0)
    private var vRowBuffer: ByteArray = ByteArray(0)

    private val bufferInfo = MediaCodec.BufferInfo()
    private val frameCounter = AtomicInteger(0)

    @Synchronized
    fun ensureStarted(width: Int, height: Int, fps: Int, bitrateBps: Int): Boolean {
        val evenW = (width and 1.inv()).coerceAtLeast(320)
        val evenH = (height and 1.inv()).coerceAtLeast(240)
        val safeFps = fps.coerceIn(15, 60)

        if (codec != null && configuredWidth == evenW && configuredHeight == evenH && configuredFps == safeFps) {
            if (bitrateBps != currentBitrateBps) {
                adjustBitrate(bitrateBps)
            }
            return true
        }

        stop()

        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, evenW, evenH).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                )
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps.coerceIn(1_000_000, 45_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, safeFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                )
                setInteger(MediaFormat.KEY_PRIORITY, 0) // Realtime
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LATENCY, 0)
                }
            }

            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputFormat = encoder.inputFormat
            val colorFmt = if (inputFormat.containsKey(MediaFormat.KEY_COLOR_FORMAT)) {
                inputFormat.getInteger(MediaFormat.KEY_COLOR_FORMAT)
            } else {
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
            }
            isSemiPlanar = colorFmt != MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            encoder.start()

            codec = encoder
            configuredWidth = evenW
            configuredHeight = evenH
            configuredFps = safeFps
            currentBitrateBps = bitrateBps
            spsPps = null
            frameCounter.set(0)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start MediaCodec H.264 encoder", e)
            stop()
            false
        }
    }

    @Synchronized
    fun adjustBitrate(newBitrateBps: Int) {
        val encoder = codec ?: return
        val clamped = newBitrateBps.coerceIn(1_000_000, 45_000_000)
        if (clamped == currentBitrateBps) return
        try {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, clamped)
            }
            encoder.setParameters(params)
            currentBitrateBps = clamped
        } catch (_: Exception) {
            // Some chipsets ignore dynamic bitrate changes
        }
    }

    @Synchronized
    fun encodeFrame(image: ImageProxy, fps: Int, bitrateBps: Int) {
        val width = image.width and 1.inv()
        val height = image.height and 1.inv()
        if (width <= 0 || height <= 0) return

        if (!ensureStarted(width, height, fps, bitrateBps)) return
        val encoder = codec ?: return

        val t0 = SystemClock.elapsedRealtime()
        try {
            val inputIdx = encoder.dequeueInputBuffer(0L)
            if (inputIdx >= 0) {
                val inputBuf = encoder.getInputBuffer(inputIdx)
                if (inputBuf != null) {
                    val yuv = imageToYuv420(image, width, height)
                    inputBuf.clear()
                    val copyLen = minOf(yuv.size, inputBuf.remaining())
                    inputBuf.put(yuv, 0, copyLen)
                    val ptsUs = (frameCounter.getAndIncrement() * 1_000_000L) / configuredFps.coerceAtLeast(1)
                    encoder.queueInputBuffer(inputIdx, 0, copyLen, ptsUs, 0)
                }
            }

            // Drain all available encoded NAL buffers immediately
            while (true) {
                val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 0L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = encoder.outputFormat
                        val csd0 = fmt.getByteBuffer("csd-0")
                        val csd1 = fmt.getByteBuffer("csd-1")
                        if (csd0 != null) {
                            val b0 = ByteArray(csd0.remaining())
                            csd0.get(b0)
                            val b1 = if (csd1 != null) {
                                ByteArray(csd1.remaining()).also { csd1.get(it) }
                            } else {
                                ByteArray(0)
                            }
                            spsPps = b0 + b1
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.get(chunk)

                            val flags = bufferInfo.flags
                            val isConfig = (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val isKey = (flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            val latency = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)

                            if (isConfig) {
                                spsPps = chunk
                            } else if (isKey && spsPps != null) {
                                val header = spsPps!!
                                val combined = ByteArray(header.size + chunk.size)
                                System.arraycopy(header, 0, combined, 0, header.size)
                                System.arraycopy(chunk, 0, combined, header.size, chunk.size)
                                onEncodedChunk(combined, true, latency)
                            } else {
                                onEncodedChunk(chunk, isKey, latency)
                            }
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "H.264 encode frame warning", e)
        }
    }

    private fun imageToYuv420(image: ImageProxy, width: Int, height: Int): ByteArray {
        val ySize = width * height
        val uvSize = ySize / 2
        val total = ySize + uvSize
        if (yuvBuffer.size != total) {
            yuvBuffer = ByteArray(total)
        }

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val yLimit = yBuf.limit()

        var pos = 0
        if (yPixelStride == 1 && yRowStride == width && yLimit >= ySize) {
            yBuf.position(0)
            yBuf.get(yuvBuffer, 0, ySize)
            pos = ySize
        } else {
            if (yRowBuffer.size < yRowStride) yRowBuffer = ByteArray(yRowStride)
            for (row in 0 until height) {
                val start = row * yRowStride
                val toRead = if (start < yLimit) minOf(yRowStride, yLimit - start) else 0
                if (toRead > 0) {
                    yBuf.position(start)
                    yBuf.get(yRowBuffer, 0, toRead)
                }
                if (yPixelStride == 1) {
                    val copyLen = minOf(width, toRead)
                    if (copyLen > 0) System.arraycopy(yRowBuffer, 0, yuvBuffer, pos, copyLen)
                    pos += width
                } else {
                    for (col in 0 until width) {
                        val idx = col * yPixelStride
                        yuvBuffer[pos++] = if (idx < toRead) yRowBuffer[idx] else 0
                    }
                }
            }
        }

        val cw = width / 2
        val ch = height / 2
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        if (uRowBuffer.size < uRowStride) uRowBuffer = ByteArray(uRowStride)
        if (vRowBuffer.size < vRowStride) vRowBuffer = ByteArray(vRowStride)

        if (isSemiPlanar) {
            // NV12 (interleaved U, V)
            for (row in 0 until ch) {
                val uStart = row * uRowStride
                val vStart = row * vRowStride
                val uRead = if (uStart < uLimit) minOf(uRowStride, uLimit - uStart) else 0
                val vRead = if (vStart < vLimit) minOf(vRowStride, vLimit - vStart) else 0
                if (uRead > 0) {
                    uBuf.position(uStart)
                    uBuf.get(uRowBuffer, 0, uRead)
                }
                if (vRead > 0) {
                    vBuf.position(vStart)
                    vBuf.get(vRowBuffer, 0, vRead)
                }
                for (col in 0 until cw) {
                    val ui = col * uPixelStride
                    val vi = col * vPixelStride
                    yuvBuffer[pos++] = if (ui < uRead) uRowBuffer[ui] else 128.toByte()
                    yuvBuffer[pos++] = if (vi < vRead) vRowBuffer[vi] else 128.toByte()
                }
            }
        } else {
            // I420 (planar U then V)
            var uPos = ySize
            var vPos = ySize + (cw * ch)
            for (row in 0 until ch) {
                val uStart = row * uRowStride
                val vStart = row * vRowStride
                val uRead = if (uStart < uLimit) minOf(uRowStride, uLimit - uStart) else 0
                val vRead = if (vStart < vLimit) minOf(vRowStride, vLimit - vStart) else 0
                if (uRead > 0) {
                    uBuf.position(uStart)
                    uBuf.get(uRowBuffer, 0, uRead)
                }
                if (vRead > 0) {
                    vBuf.position(vStart)
                    vBuf.get(vRowBuffer, 0, vRead)
                }
                for (col in 0 until cw) {
                    val ui = col * uPixelStride
                    val vi = col * vPixelStride
                    yuvBuffer[uPos++] = if (ui < uRead) uRowBuffer[ui] else 128.toByte()
                    yuvBuffer[vPos++] = if (vi < vRead) vRowBuffer[vi] else 128.toByte()
                }
            }
        }

        return yuvBuffer
    }

    @Synchronized
    fun stop() {
        val encoder = codec
        codec = null
        spsPps = null
        if (encoder != null) {
            try {
                encoder.stop()
            } catch (_: Exception) {
                // Ignored
            }
            try {
                encoder.release()
            } catch (_: Exception) {
                // Ignored
            }
        }
    }

    companion object {
        private const val TAG = "H264HardwareEncoder"
    }
}
