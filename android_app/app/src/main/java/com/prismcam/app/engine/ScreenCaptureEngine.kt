package com.prismcam.app.engine

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.model.VideoCodec
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure Android MediaProjection + VirtualDisplay screen capture engine.
 * - AVC / HEVC: renders VirtualDisplay directly onto VideoHardwareEncoder's Surface (zero copy!)
 * - MJPEG: RGBA_8888 ImageReader(maxImages = 2) -> JPEG compression with fixed quality (50-100%)
 * - Registers mandatory MediaProjection.Callback on Android 14+ (UPSIDE_DOWN_CAKE) before VirtualDisplay.
 */
class ScreenCaptureEngine(
    private val context: Context,
    private val videoEncoder: VideoHardwareEncoder,
    private val hasMjpegConsumers: () -> Boolean,
    private val onEncodedMjpeg: (jpegBytes: ByteArray, latencyMs: Int) -> Unit,
    private val onProjectionStopped: () -> Unit
) {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private val outputStream = ByteArrayOutputStream(256 * 1024)
    private val isActive = AtomicBoolean(false)
    private var lastFrameEmitNs = 0L

    @Volatile
    var activeWidth: Int = 1920
        private set

    @Volatile
    var activeHeight: Int = 1080
        private set

    fun getProjection(): MediaProjection? = mediaProjection

    fun isRunning(): Boolean = isActive.get()

    fun getDisplaySize(): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            StreamResolution.alignToEven(bounds.width(), 320, 3840) to
                StreamResolution.alignToEven(bounds.height(), 240, 2160)
        } else {
            val pt = android.graphics.Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(pt)
            StreamResolution.alignToEven(pt.x, 320, 3840) to
                StreamResolution.alignToEven(pt.y, 240, 2160)
        }
    }

    fun start(
        resultCode: Int,
        data: Intent,
        config: StreamConfig,
        streamCodec: VideoCodec
    ): Boolean {
        stop()
        return try {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mgr.getMediaProjection(resultCode, data) ?: return false
            mediaProjection = projection

            val thread = HandlerThread("PrismCam-ScreenCap").apply { start() }
            val h = Handler(thread.looper)
            handlerThread = thread
            handler = h

            // Mandatory on Android 14+ (API 34) before createVirtualDisplay()
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection stopped by system")
                    if (isActive.compareAndSet(true, false)) {
                        onProjectionStopped()
                    }
                }
            }, h)

            val (dispW, dispH) = getDisplaySize()
            activeWidth = dispW
            activeHeight = dispH
            val density = context.resources.displayMetrics.densityDpi
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION

            if (streamCodec.isHardwareEncoded) {
                val safeFps = config.targetFps.coerceIn(15, 60)
                val bitrate = config.effectiveBitrateBps(dispW, dispH, safeFps)
                val encSurface = videoEncoder.createOrReuseInputSurface(
                    videoCodec = streamCodec,
                    width = dispW,
                    height = dispH,
                    fps = safeFps,
                    bitrateBps = bitrate,
                    requestHdr = false // HDR disabled for screen share
                ) ?: run {
                    stop()
                    return false
                }
                virtualDisplay = projection.createVirtualDisplay(
                    "PrismCamScreen", dispW, dispH, density, flags, encSurface, null, h
                )
            } else {
                val reader = ImageReader.newInstance(dispW, dispH, PixelFormat.RGBA_8888, 2)
                imageReader = reader
                reader.setOnImageAvailableListener({ r ->
                    val image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
                    try {
                        if (!hasMjpegConsumers()) return@setOnImageAvailableListener
                        val targetNs = 1_000_000_000L / config.targetFps.coerceIn(15, 60)
                        val nowNs = SystemClock.elapsedRealtimeNanos()
                        if (lastFrameEmitNs > 0L && (nowNs - lastFrameEmitNs) < (targetNs * 0.85)) return@setOnImageAvailableListener

                        val t0 = SystemClock.elapsedRealtime()
                        val plane = image.planes[0]
                        val buf = plane.buffer
                        val pixelStride = plane.pixelStride
                        val rowStride = plane.rowStride
                        val rowPadding = rowStride - pixelStride * dispW
                        val bmpW = dispW + rowPadding / pixelStride
                        val full = Bitmap.createBitmap(bmpW, dispH, Bitmap.Config.ARGB_8888)
                        full.copyPixelsFromBuffer(buf)
                        val cropped = if (bmpW > dispW) {
                            Bitmap.createBitmap(full, 0, 0, dispW, dispH).also { full.recycle() }
                        } else full
                        outputStream.reset()
                        cropped.compress(Bitmap.CompressFormat.JPEG, config.jpegQuality.coerceIn(50, 100), outputStream)
                        cropped.recycle()

                        lastFrameEmitNs = nowNs
                        val lat = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                        onEncodedMjpeg(outputStream.toByteArray(), lat)
                    } catch (e: Exception) {
                        Log.w(TAG, "Screen MJPEG frame error", e)
                    } finally {
                        try { image.close() } catch (_: Exception) {}
                    }
                }, h)
                virtualDisplay = projection.createVirtualDisplay(
                    "PrismCamScreen", dispW, dispH, density, flags, reader.surface, null, h
                )
            }

            isActive.set(true)
            Log.i(TAG, "Started Screen Share ${dispW}x${dispH} codec=${streamCodec.wireName}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start Screen Share", e)
            stop()
            false
        }
    }

    fun stop() {
        isActive.set(false)
        lastFrameEmitNs = 0L
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        try { handlerThread?.quitSafely() } catch (_: Exception) {}
        handlerThread = null
        handler = null
    }

    companion object {
        private const val TAG = "ScreenCaptureEngine"
    }
}
