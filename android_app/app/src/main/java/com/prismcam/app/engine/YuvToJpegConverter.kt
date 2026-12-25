package com.prismcam.app.engine

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

/**
 * Low-allocation YUV_420_888 -> NV21 -> JPEG converter with direct YUV rotation & mirroring.
 * Eliminates Bitmap decode/allocate/re-encode overhead for smooth 30/60 FPS streaming.
 */
class YuvToJpegConverter {

    private var nv21Buffer: ByteArray = ByteArray(0)
    private var transformedNv21Buffer: ByteArray = ByteArray(0)
    private var yRowBuffer: ByteArray = ByteArray(0)
    private var uRowBuffer: ByteArray = ByteArray(0)
    private var vRowBuffer: ByteArray = ByteArray(0)
    private val outputStream = ByteArrayOutputStream(256 * 1024)
    private val compressRect = Rect()

    fun convert(
        image: ImageProxy,
        quality: Int,
        mirrorHorizontal: Boolean
    ): ByteArray? {
        return try {
            val width = image.width and 1.inv()
            val height = image.height and 1.inv()
            if (width <= 0 || height <= 0) return null

            val nv21 = imageToNv21(image, width, height)
            val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360

            val encodeBuffer: ByteArray
            val outWidth: Int
            val outHeight: Int

            if (rotation == 0 && !mirrorHorizontal) {
                encodeBuffer = nv21
                outWidth = width
                outHeight = height
            } else {
                val swap = rotation == 90 || rotation == 270
                outWidth = if (swap) height else width
                outHeight = if (swap) width else height
                encodeBuffer = transformNv21(
                    src = nv21,
                    width = width,
                    height = height,
                    rotationDegrees = rotation,
                    mirrorHorizontal = mirrorHorizontal
                )
            }

            // Keep JPEG quality balanced for ultra-low latency and smooth 30/60 FPS
            val clampedQuality = quality.coerceIn(55, 85)
            outputStream.reset()
            compressRect.set(0, 0, outWidth, outHeight)

            val yuvImage = YuvImage(encodeBuffer, ImageFormat.NV21, outWidth, outHeight, null)
            val ok = yuvImage.compressToJpeg(compressRect, clampedQuality, outputStream)
            if (!ok) null else outputStream.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun imageToNv21(image: ImageProxy, width: Int, height: Int): ByteArray {
        val ySize = width * height
        val uvSize = ySize / 2
        val requiredSize = ySize + uvSize

        if (nv21Buffer.size != requiredSize) {
            nv21Buffer = ByteArray(requiredSize)
        }

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val yLimit = yBuffer.limit()

        var pos = 0
        if (yPixelStride == 1 && yRowStride == width && yLimit >= ySize) {
            yBuffer.position(0)
            yBuffer.get(nv21Buffer, 0, ySize)
            pos = ySize
        } else {
            if (yRowBuffer.size < yRowStride) {
                yRowBuffer = ByteArray(yRowStride)
            }
            for (row in 0 until height) {
                val rowStart = row * yRowStride
                if (rowStart >= yLimit) {
                    val remainingPixels = (ySize - pos).coerceAtLeast(0)
                    if (remainingPixels > 0) {
                        nv21Buffer.fill(0, pos, pos + remainingPixels)
                    }
                    pos = ySize
                    break
                }
                val toRead = minOf(yRowStride, yLimit - rowStart)
                yBuffer.position(rowStart)
                yBuffer.get(yRowBuffer, 0, toRead)
                if (yPixelStride == 1) {
                    val copyLen = minOf(width, toRead)
                    System.arraycopy(yRowBuffer, 0, nv21Buffer, pos, copyLen)
                    if (copyLen < width) {
                        nv21Buffer.fill(0, pos + copyLen, pos + width)
                    }
                    pos += width
                } else {
                    for (col in 0 until width) {
                        val idx = col * yPixelStride
                        nv21Buffer[pos++] = if (idx < toRead) yRowBuffer[idx] else 0
                    }
                }
            }
        }

        // Interleave V, U bytes for NV21 format using reusable row scratch buffers
        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride
        val uLimit = uBuffer.limit()
        val vLimit = vBuffer.limit()

        if (uRowBuffer.size < uRowStride) {
            uRowBuffer = ByteArray(uRowStride)
        }
        if (vRowBuffer.size < vRowStride) {
            vRowBuffer = ByteArray(vRowStride)
        }

        // Fast path: already semi-planar NV21-compatible VU layout
        if (uPixelStride == 2 && vPixelStride == 2 && vRowStride == uRowStride) {
            for (row in 0 until chromaHeight) {
                val uStart = row * uRowStride
                val vStart = row * vRowStride
                val vToRead = if (vStart < vLimit) minOf(vRowStride, vLimit - vStart) else 0
                val uToRead = if (uStart < uLimit) minOf(uRowStride, uLimit - uStart) else 0
                if (vToRead > 0) {
                    vBuffer.position(vStart)
                    vBuffer.get(vRowBuffer, 0, vToRead)
                }
                if (uToRead > 0) {
                    uBuffer.position(uStart)
                    uBuffer.get(uRowBuffer, 0, uToRead)
                }
                for (col in 0 until chromaWidth) {
                    val idx = col * 2
                    nv21Buffer[pos++] = if (idx < vToRead) vRowBuffer[idx] else 128.toByte()
                    nv21Buffer[pos++] = if (idx < uToRead) uRowBuffer[idx] else 128.toByte()
                }
            }
        } else {
            for (row in 0 until chromaHeight) {
                val uStart = row * uRowStride
                val vStart = row * vRowStride
                val vToRead = if (vStart < vLimit) minOf(vRowStride, vLimit - vStart) else 0
                val uToRead = if (uStart < uLimit) minOf(uRowStride, uLimit - uStart) else 0
                if (vToRead > 0) {
                    vBuffer.position(vStart)
                    vBuffer.get(vRowBuffer, 0, vToRead)
                }
                if (uToRead > 0) {
                    uBuffer.position(uStart)
                    uBuffer.get(uRowBuffer, 0, uToRead)
                }
                for (col in 0 until chromaWidth) {
                    val vIdx = col * vPixelStride
                    val uIdx = col * uPixelStride
                    nv21Buffer[pos++] = if (vIdx < vToRead) vRowBuffer[vIdx] else 128.toByte()
                    nv21Buffer[pos++] = if (uIdx < uToRead) uRowBuffer[uIdx] else 128.toByte()
                }
            }
        }

        return nv21Buffer
    }

    private fun transformNv21(
        src: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean
    ): ByteArray {
        val ySize = width * height
        val requiredSize = ySize + (ySize / 2)
        if (transformedNv21Buffer.size != requiredSize) {
            transformedNv21Buffer = ByteArray(requiredSize)
        }
        val dst = transformedNv21Buffer

        val swap = rotationDegrees == 90 || rotationDegrees == 270
        val outWidth = if (swap) height else width
        val outHeight = if (swap) width else height

        // Transform Y plane
        var srcIdx = 0
        for (sy in 0 until height) {
            for (sx in 0 until width) {
                var rx: Int
                var ry: Int
                when (rotationDegrees) {
                    90 -> {
                        rx = height - 1 - sy
                        ry = sx
                    }
                    180 -> {
                        rx = width - 1 - sx
                        ry = height - 1 - sy
                    }
                    270 -> {
                        rx = sy
                        ry = width - 1 - sx
                    }
                    else -> {
                        rx = sx
                        ry = sy
                    }
                }
                if (mirrorHorizontal) {
                    rx = outWidth - 1 - rx
                }
                dst[ry * outWidth + rx] = src[srcIdx++]
            }
        }

        // Transform interleaved VU chroma plane (2 bytes per 2x2 block)
        val cw = width / 2
        val ch = height / 2
        val outCw = outWidth / 2
        var srcUvIdx = ySize
        for (cy in 0 until ch) {
            for (cx in 0 until cw) {
                var rcx: Int
                var rcy: Int
                when (rotationDegrees) {
                    90 -> {
                        rcx = ch - 1 - cy
                        rcy = cx
                    }
                    180 -> {
                        rcx = cw - 1 - cx
                        rcy = ch - 1 - cy
                    }
                    270 -> {
                        rcx = cy
                        rcy = cw - 1 - cx
                    }
                    else -> {
                        rcx = cx
                        rcy = cy
                    }
                }
                if (mirrorHorizontal) {
                    rcx = outCw - 1 - rcx
                }
                val dstUvIdx = ySize + ((rcy * outCw + rcx) shl 1)
                dst[dstUvIdx] = src[srcUvIdx]
                dst[dstUvIdx + 1] = src[srcUvIdx + 1]
                srcUvIdx += 2
            }
        }

        return dst
    }
}
