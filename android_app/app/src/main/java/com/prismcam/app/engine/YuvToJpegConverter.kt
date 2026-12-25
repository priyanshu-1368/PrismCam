package com.prismcam.app.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

class YuvToJpegConverter {

    private var nv21Buffer: ByteArray = ByteArray(0)
    private val outputStream = ByteArrayOutputStream(128 * 1024)
    private val transformedStream = ByteArrayOutputStream(128 * 1024)

    fun convert(
        image: ImageProxy,
        quality: Int,
        mirrorHorizontal: Boolean
    ): ByteArray? {
        return try {
            val width = image.width
            val height = image.height
            val nv21 = imageToNv21(image)
            val clampedQuality = quality.coerceIn(30, 95)

            outputStream.reset()
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            val compressed = yuvImage.compressToJpeg(Rect(0, 0, width, height), clampedQuality, outputStream)
            if (!compressed) return null

            val rawJpeg = outputStream.toByteArray()
            val rotation = image.imageInfo.rotationDegrees

            if (rotation == 0 && !mirrorHorizontal) {
                return rawJpeg
            }

            val decoded = BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.size) ?: return rawJpeg
            val matrix = Matrix().apply {
                if (rotation != 0) {
                    postRotate(rotation.toFloat())
                }
                if (mirrorHorizontal) {
                    postScale(-1f, 1f)
                }
            }
            val transformed = Bitmap.createBitmap(
                decoded,
                0,
                0,
                decoded.width,
                decoded.height,
                matrix,
                true
            )
            if (transformed !== decoded) {
                decoded.recycle()
            }

            transformedStream.reset()
            transformed.compress(Bitmap.CompressFormat.JPEG, clampedQuality, transformedStream)
            transformed.recycle()
            transformedStream.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun imageToNv21(image: ImageProxy): ByteArray {
        val width = image.width
        val height = image.height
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

        yBuffer.rewind()
        uBuffer.rewind()
        vBuffer.rewind()

        // Copy Y plane
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        var pos = 0
        if (yPixelStride == 1 && yRowStride == width) {
            yBuffer.get(nv21Buffer, 0, ySize)
            pos = ySize
        } else {
            val rowData = ByteArray(yRowStride)
            for (row in 0 until height) {
                val remaining = yBuffer.remaining()
                val toRead = minOf(yRowStride, remaining)
                yBuffer.get(rowData, 0, toRead)
                var col = 0
                while (col < width) {
                    nv21Buffer[pos++] = rowData[col * yPixelStride]
                    col++
                }
            }
        }

        // Interleave VU for NV21
        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride

        val uRowData = ByteArray(uRowStride)
        val vRowData = ByteArray(vRowStride)

        for (row in 0 until chromaHeight) {
            val uRemaining = uBuffer.remaining()
            val vRemaining = vBuffer.remaining()
            if (uRemaining <= 0 || vRemaining <= 0) break

            val uRead = minOf(uRowStride, uRemaining)
            val vRead = minOf(vRowStride, vRemaining)
            uBuffer.position(minOf(row * uRowStride, uBuffer.limit()))
            vBuffer.position(minOf(row * vRowStride, vBuffer.limit()))

            val uLineLen = minOf(uRead, uBuffer.remaining())
            val vLineLen = minOf(vRead, vBuffer.remaining())
            uBuffer.get(uRowData, 0, uLineLen)
            vBuffer.get(vRowData, 0, vLineLen)

            for (col in 0 until chromaWidth) {
                val vIdx = col * vPixelStride
                val uIdx = col * uPixelStride
                if (pos + 1 < nv21Buffer.size) {
                    nv21Buffer[pos++] = if (vIdx < vLineLen) vRowData[vIdx] else 128.toByte()
                    nv21Buffer[pos++] = if (uIdx < uLineLen) uRowData[uIdx] else 128.toByte()
                }
            }
        }

        return nv21Buffer
    }
}
