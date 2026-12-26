package com.prismcam.app.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.ImageReader
import android.media.MediaCodec
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import com.prismcam.app.model.ExposureRangeInfo
import com.prismcam.app.model.FocusMode
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.model.VideoCodec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

data class CameraHardwareCapabilities(
    val hasTorch: Boolean,
    val exposureRange: ExposureRangeInfo,
    val minFocusDistance: Float,
    val minZoomRatio: Float,
    val maxZoomRatio: Float,
    val supportedResolutions: Set<StreamResolution>,
    val supportsHighSpeed60Fps: Boolean = false
)

/**
 * Pure native android.hardware.camera2 streaming engine (zero CameraX overhead).
 *
 * Runs all Camera2 lifecycle, session configuration, ImageReader, and Pro control operations
 * on a dedicated HandlerThread("PrismCamCamera2"):
 * - H.264/AVC mode: ONLY 2 surfaces (Preview + MediaCodec.createInputSurface()), zero ImageReader!
 * - MJPEG mode: Preview + YUV_420_888 ImageReader(maxImages = 2) -> NV21 YuvToJpegConverter.
 * - Uses CameraDevice.TEMPLATE_RECORD with EIS OFF, FAST edge/NR, AUTO antibanding.
 * - Automatically uses CameraConstrainedHighSpeedCaptureSession when standard AE ranges cap at 30 FPS
 *   and the sensor advertises 60 FPS constrained high-speed video support (with standard fallback).
 * - Direct repeating CaptureRequest Pro controls: API 30+ CONTROL_ZOOM_RATIO / legacy SCALER_CROP_REGION,
 *   sensor-mapped tap-to-focus + 3s AF restore, manual focus diopters, AWB, EV, and torch.
 */
class CameraStreamEngine(
    private val context: Context,
    private val hasH264Consumers: () -> Boolean,
    private val hasMjpegConsumers: () -> Boolean,
    private val onEncodedMjpeg: (jpegBytes: ByteArray, latencyMs: Int) -> Unit,
    private val onEncodedH264: (bytes: ByteArray, isKeyFrame: Boolean, latencyMs: Int) -> Unit,
    private val onCapabilitiesChanged: (CameraHardwareCapabilities) -> Unit
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraThread = HandlerThread("PrismCamCamera2").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val cameraExecutor = Executor { command ->
        if (!isReleased.get()) {
            cameraHandler.post(command)
        }
    }
    private val mjpegExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PrismCam-MjpegWorker").apply {
            priority = Thread.NORM_PRIORITY
            isDaemon = true
        }
    }

    private val jpegConverter = YuvToJpegConverter()
    private val h264Encoder = H264HardwareEncoder { bytes, isKey, latencyMs ->
        onEncodedH264(bytes, isKey, latencyMs)
    }

    private val isReleased = AtomicBoolean(false)
    private val cameraOpenCloseLock = Semaphore(1)
    private val openLockHeld = AtomicBoolean(false)
    private val imageReaderLock = Any()
    private val mjpegBusy = AtomicBoolean(false)
    private val lastFrameEmitNs = AtomicLong(0L)
    private val sensorFramesCounter = AtomicInteger(0)
    private val sensorFpsWindowStartMs = AtomicLong(0L)

    // Camera2 state (accessed strictly on PrismCamCamera2 thread unless volatile)
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var imageReaderClosed = true
    private var isHighSpeedSession = false
    private var activeCameraId: String? = null
    private var openingCameraId: String? = null
    private var activeCharacteristics: CameraCharacteristics? = null
    private var activeStreamMap: StreamConfigurationMap? = null
    private var activeLensIsFront: Boolean = false
    private var activeSensorOrientation: Int = 90
    private var activeArraySize: Rect? = null
    private var activeZoomRatioRange: Range<Float>? = null
    private var activeMaxDigitalZoom: Float = 4.0f
    private var activeMinFocusDistance: Float = 0f
    private var activeHasFlash: Boolean = false
    private var activeMaxAfRegions: Int = 0
    private var activeMaxAeRegions: Int = 0
    private var activeExposureRange: Range<Int> = Range(0, 0)
    private var activeExposureStep: Float = 0.1f
    private var activeVideoSize: Size = Size(1920, 1080)
    private var activePreviewSize: Size = Size(1920, 1080)
    private var activeFpsRange: Range<Int>? = null
    private var activeSessionCodec: VideoCodec? = null
    private var activeSessionWithStream: Boolean = false
    private var activeSessionHasPreview: Boolean = false
    private var activeSessionRequestedSize: Size? = null
    private var activeSessionRequestedFps: Int = 60
    private var activeEncoderSurface: Surface? = null
    private var sessionGeneration: Long = 0L

    private val repeatingCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            s: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val count = sensorFramesCounter.incrementAndGet()
            val now = SystemClock.elapsedRealtime()
            val start = sensorFpsWindowStartMs.get()
            if (now - start >= 2000L) {
                val fps = (count * 1000.0) / (now - start).coerceAtLeast(1L)
                sensorFramesCounter.set(0)
                sensorFpsWindowStartMs.set(now)
                if (isStreamingFrames) {
                    Log.i(TAG, "Camera2 sensor delivery: ${"%.1f".format(fps)} FPS (${activeVideoSize.width}x${activeVideoSize.height}, range=$activeFpsRange)")
                }
            }
        }
    }

    // Desired state
    @Volatile
    private var currentConfig: StreamConfig = StreamConfig()

    @Volatile
    private var desiredActive: Boolean = false

    @Volatile
    private var desiredWithStream: Boolean = false

    @Volatile
    private var desiredCodec: VideoCodec = VideoCodec.H264

    @Volatile
    private var desiredSizeOverride: Size? = null

    @Volatile
    private var desiredFpsOverride: Int? = null

    @Volatile
    private var isStreamingFrames: Boolean = false

    @Volatile
    private var cameraCurrentlyOpen: Boolean = false

    // Preview TextureView & Surface state
    @Volatile
    private var attachedTextureView: TextureView? = null
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var previewSurfaceSize: Size? = null
    private var previewViewWidth: Int = 0
    private var previewViewHeight: Int = 0

    // Focus/AF state on cameraHandler
    private var manualAfRegions: Array<MeteringRectangle>? = null
    private var manualAeRegions: Array<MeteringRectangle>? = null
    private var temporaryAfAutoActive: Boolean = false
    private val restoreAfRunnable = Runnable {
        if (isReleased.get()) return@Runnable
        temporaryAfAutoActive = false
        if (!currentConfig.focusLocked && currentConfig.focusMode != FocusMode.MANUAL) {
            manualAfRegions = null
            manualAeRegions = null
            sendAfCancelAndRestoreRepeating()
        }
    }

    private fun acquireOpenLock(): Boolean {
        val ok = try {
            cameraOpenCloseLock.tryAcquire(2500, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        if (ok) openLockHeld.set(true)
        return ok
    }

    private fun releaseOpenLock() {
        if (openLockHeld.compareAndSet(true, false)) {
            cameraOpenCloseLock.release()
        }
    }

    fun isBound(): Boolean = cameraCurrentlyOpen && captureSession != null

    fun attachPreviewView(textureView: TextureView?) {
        mainHandler.post {
            if (isReleased.get()) return@post
            attachedTextureView = textureView
            if (textureView != null && textureView.isAvailable) {
                val st = textureView.surfaceTexture
                if (st != null) {
                    onPreviewSurfaceAvailable(textureView, st, textureView.width, textureView.height)
                }
            }
        }
    }

    fun detachPreviewView(textureView: TextureView) {
        if (attachedTextureView === textureView) {
            attachedTextureView = null
        }
        val st = textureView.surfaceTexture
        if (st != null) {
            onPreviewSurfaceDestroyed(st)
        }
    }

    fun onPreviewSurfaceAvailable(
        textureView: TextureView,
        surfaceTexture: SurfaceTexture,
        width: Int,
        height: Int
    ) {
        if (isReleased.get()) return
        attachedTextureView = textureView
        cameraHandler.post {
            val sameTexture = activeSurfaceTexture === surfaceTexture
            activeSurfaceTexture = surfaceTexture
            previewViewWidth = width.coerceAtLeast(1)
            previewViewHeight = height.coerceAtLeast(1)
            applyPreviewMatrixOnMain()

            if (!desiredActive) return@post
            if (cameraDevice == null) {
                openCameraOnThread()
            } else if (!sameTexture || !activeSessionHasPreview) {
                createCaptureSessionOnThread(forceStandard = false)
            }
        }
    }

    fun onPreviewSurfaceSizeChanged(
        textureView: TextureView,
        width: Int,
        height: Int
    ) {
        if (isReleased.get()) return
        attachedTextureView = textureView
        cameraHandler.post {
            previewViewWidth = width.coerceAtLeast(1)
            previewViewHeight = height.coerceAtLeast(1)
            applyPreviewMatrixOnMain()
        }
    }

    /**
     * Synchronously removes the preview Surface from the active CameraCaptureSession before
     * TextureView frees its SurfaceTexture BufferQueue (prevents Camera2 HAL deadlocks/crashes).
     */
    fun onPreviewSurfaceDestroyed(surfaceTexture: SurfaceTexture) {
        if (isReleased.get()) return
        if (Looper.myLooper() == cameraThread.looper) {
            handleSurfaceDestroyedOnThread(surfaceTexture)
            return
        }
        val latch = CountDownLatch(1)
        cameraHandler.post {
            try {
                handleSurfaceDestroyedOnThread(surfaceTexture)
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(600, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
    }

    private fun handleSurfaceDestroyedOnThread(surfaceTexture: SurfaceTexture) {
        if (activeSurfaceTexture !== surfaceTexture) return
        activeSurfaceTexture = null
        previewViewWidth = 0
        previewViewHeight = 0

        if (captureSession != null && activeSessionHasPreview) {
            closeSessionOnThread()
        }
        releasePreviewSurfaceWrapper()

        if (desiredActive && desiredWithStream && cameraDevice != null) {
            // Keep streaming headless (encoder/ImageReader only) when UI goes to background
            createCaptureSessionOnThread(forceStandard = false)
        } else if (!desiredWithStream && cameraDevice != null) {
            // Test Camera exited -> fully release sensor
            closeCameraOnThread()
        }
    }

    fun setStreamingEnabled(enabled: Boolean) {
        isStreamingFrames = enabled
        if (enabled) {
            lastFrameEmitNs.set(0L)
        } else {
            cameraHandler.post { h264Encoder.stop() }
        }
    }

    fun requestKeyFrame() {
        cameraHandler.post { h264Encoder.requestKeyFrame() }
    }

    fun start(
        config: StreamConfig,
        withStream: Boolean,
        streamCodec: VideoCodec = config.codec,
        sizeOverride: Size? = null,
        fpsOverride: Int? = null,
        forceReconfigure: Boolean = false
    ) {
        cameraHandler.post {
            if (isReleased.get()) return@post
            val oldConfig = currentConfig
            val oldWithStream = desiredWithStream
            val oldCodec = desiredCodec
            val oldSizeOverride = desiredSizeOverride
            val oldFpsOverride = desiredFpsOverride

            currentConfig = config
            desiredActive = true
            desiredWithStream = withStream
            desiredCodec = streamCodec
            desiredSizeOverride = sizeOverride
            desiredFpsOverride = fpsOverride

            val targetCameraId = selectCameraId(config.useFrontCamera)
            val lensChanged = activeCameraId != null && activeCameraId != targetCameraId
            val effectiveSize = sizeOverride ?: config.resolution.toLandscapeSize()
            val effectiveFps = fpsOverride ?: config.targetFps

            if (cameraDevice == null || lensChanged) {
                if (lensChanged) {
                    closeCameraOnThread()
                }
                openCameraOnThread()
                return@post
            }

            val sessionChanged = forceReconfigure ||
                captureSession == null ||
                oldWithStream != withStream ||
                oldCodec != streamCodec ||
                oldSizeOverride != sizeOverride ||
                oldFpsOverride != fpsOverride ||
                activeSessionRequestedSize != effectiveSize ||
                activeSessionRequestedFps != effectiveFps ||
                activeSessionWithStream != withStream ||
                activeSessionCodec != streamCodec

            if (sessionChanged) {
                if (oldConfig.codec != streamCodec || oldSizeOverride != sizeOverride ||
                    oldConfig.resolution != config.resolution || oldFpsOverride != fpsOverride ||
                    oldConfig.targetFps != config.targetFps
                ) {
                    h264Encoder.stop()
                }
                createCaptureSessionOnThread(forceStandard = false)
            } else {
                updateBitrateIfNeeded(config, oldConfig)
                updateRepeatingRequestOnThread()
            }
        }
    }

    fun updateLiveConfig(newConfig: StreamConfig, forceReconfigure: Boolean = false) {
        cameraHandler.post {
            if (isReleased.get()) return@post
            val old = currentConfig
            currentConfig = newConfig
            if (!desiredActive) return@post

            val effectiveCodec = if (desiredWithStream) desiredCodec else newConfig.codec
            val lensChanged = activeLensIsFront != newConfig.useFrontCamera
            val bitrateChanged = old.h264BitrateMbps != newConfig.h264BitrateMbps ||
                old.qualityPreset != newConfig.qualityPreset

            if (lensChanged) {
                manualAfRegions = null
                manualAeRegions = null
                temporaryAfAutoActive = false
                cameraHandler.removeCallbacks(restoreAfRunnable)
                closeCameraOnThread()
                openCameraOnThread()
                return@post
            }

            val needsSessionRestart = forceReconfigure ||
                captureSession == null ||
                (desiredSizeOverride == null && old.resolution != newConfig.resolution) ||
                (desiredFpsOverride == null && old.targetFps != newConfig.targetFps) ||
                (desiredWithStream && activeSessionCodec != effectiveCodec)

            if (needsSessionRestart) {
                createCaptureSessionOnThread(forceStandard = false)
                return@post
            }

            if (bitrateChanged && activeSessionCodec == VideoCodec.H264) {
                updateBitrateIfNeeded(newConfig, old)
            }

            if (old.focusMode != newConfig.focusMode || old.focusLocked != newConfig.focusLocked) {
                temporaryAfAutoActive = false
                cameraHandler.removeCallbacks(restoreAfRunnable)
                if (!newConfig.focusLocked && newConfig.focusMode != FocusMode.MANUAL) {
                    manualAfRegions = null
                    manualAeRegions = null
                }
            }

            updateRepeatingRequestOnThread()
            if (old.mirrorEnabled != newConfig.mirrorEnabled) {
                applyPreviewMatrixOnMain()
            }
        }
    }

    private fun updateBitrateIfNeeded(newConfig: StreamConfig, oldConfig: StreamConfig) {
        if (newConfig.h264BitrateMbps != oldConfig.h264BitrateMbps || newConfig.qualityPreset != oldConfig.qualityPreset) {
            h264Encoder.setBitrate(newConfig.effectiveH264BitrateBps)
        }
    }

    fun setZoomRatio(ratio: Float) {
        cameraHandler.post {
            if (isReleased.get()) return@post
            val minZ = activeZoomRatioRange?.lower ?: 1.0f
            val maxZ = activeZoomRatioRange?.upper ?: activeMaxDigitalZoom
            val clamped = ratio.coerceIn(minZ, maxZ)
            currentConfig = currentConfig.copy(zoomRatio = clamped)
            updateRepeatingRequestOnThread()
        }
    }

    fun tapToFocus(normX: Float, normY: Float, lockAeAf: Boolean = false) {
        cameraHandler.post {
            if (isReleased.get()) return@post
            val session = captureSession ?: return@post
            val device = cameraDevice ?: return@post
            if (currentConfig.focusMode == FocusMode.MANUAL) return@post

            val rect = activeArraySize ?: return@post
            val meteringRect = computeMeteringRectangle(normX, normY, rect)

            cameraHandler.removeCallbacks(restoreAfRunnable)
            if (activeMaxAfRegions > 0) {
                manualAfRegions = arrayOf(meteringRect)
            }
            if (activeMaxAeRegions > 0) {
                manualAeRegions = arrayOf(meteringRect)
            }
            temporaryAfAutoActive = true

            if (lockAeAf) {
                currentConfig = currentConfig.copy(focusLocked = true, exposureLocked = true)
            }

            try {
                // First push idle repeating request with updated regions + AF_MODE_AUTO
                updateRepeatingRequestOnThread()

                // Fire one-shot AF trigger start
                val triggerBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                configureBaseRequest(triggerBuilder)
                addActiveTargets(triggerBuilder)
                if (isAfModeSupported(CaptureRequest.CONTROL_AF_MODE_AUTO)) {
                    triggerBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                }
                triggerBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)

                if (session is CameraConstrainedHighSpeedCaptureSession) {
                    val burst = session.createHighSpeedRequestList(triggerBuilder.build())
                    session.captureBurst(burst, null, cameraHandler)
                } else {
                    session.capture(triggerBuilder.build(), null, cameraHandler)
                }

                // Restore continuous video AF after 3s unless AE/AF locked
                if (!lockAeAf && !currentConfig.focusLocked) {
                    cameraHandler.postDelayed(restoreAfRunnable, 3000L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Native Camera2 tap-to-focus warning", e)
            }
        }
    }

    private fun sendAfCancelAndRestoreRepeating() {
        val session = captureSession ?: return
        val device = cameraDevice ?: return
        try {
            val cancelBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            configureBaseRequest(cancelBuilder)
            addActiveTargets(cancelBuilder)
            cancelBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
            if (session is CameraConstrainedHighSpeedCaptureSession) {
                session.captureBurst(session.createHighSpeedRequestList(cancelBuilder.build()), null, cameraHandler)
            } else {
                session.capture(cancelBuilder.build(), null, cameraHandler)
            }
        } catch (_: Exception) {
        }
        updateRepeatingRequestOnThread()
    }

    fun stop() {
        cameraHandler.post {
            desiredActive = false
            desiredWithStream = false
            desiredSizeOverride = null
            desiredFpsOverride = null
            isStreamingFrames = false
            cameraHandler.removeCallbacks(restoreAfRunnable)
            temporaryAfAutoActive = false
            manualAfRegions = null
            manualAeRegions = null
            closeCameraOnThread()
        }
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        desiredActive = false
        desiredWithStream = false
        isStreamingFrames = false

        if (Looper.myLooper() == cameraThread.looper) {
            cameraHandler.removeCallbacks(restoreAfRunnable)
            closeCameraOnThread()
        } else {
            val latch = CountDownLatch(1)
            cameraHandler.post {
                try {
                    cameraHandler.removeCallbacks(restoreAfRunnable)
                    closeCameraOnThread()
                } finally {
                    latch.countDown()
                }
            }
            try {
                latch.await(2000, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
            }
        }

        mjpegExecutor.shutdownNow()
        cameraThread.quitSafely()
    }

    private fun selectCameraId(preferFront: Boolean): String? {
        return try {
            val desiredFacing = if (preferFront) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            val ids = cameraManager.cameraIdList
            ids.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == desiredFacing
            } ?: ids.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enumerate Camera2 IDs", e)
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraOnThread() {
        if (isReleased.get() || !desiredActive) return
        val cameraId = selectCameraId(currentConfig.useFrontCamera) ?: return
        if (cameraDevice?.id == cameraId) {
            if (captureSession == null) {
                createCaptureSessionOnThread(forceStandard = false)
            }
            return
        }
        if (openingCameraId == cameraId) {
            // Already opening on PrismCamCamera2 looper; do not block waiting on our own callback
            return
        }

        if (!acquireOpenLock()) {
            Log.e(TAG, "Timed out waiting for Camera2 open/close lock")
            return
        }

        try {
            loadCharacteristics(cameraId)
            openingCameraId = cameraId
            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (openingCameraId == device.id) openingCameraId = null
                        releaseOpenLock()
                        val stillWantedId = selectCameraId(currentConfig.useFrontCamera)
                        if (isReleased.get() || !desiredActive || device.id != stillWantedId) {
                            try {
                                device.close()
                            } catch (_: Exception) {
                            }
                            if (!isReleased.get() && desiredActive && stillWantedId != null && device.id != stillWantedId) {
                                openCameraOnThread()
                            }
                            return
                        }
                        cameraDevice = device
                        activeCameraId = device.id
                        cameraCurrentlyOpen = true
                        Log.i(TAG, "Opened native Camera2 device id=${device.id} (front=$activeLensIsFront, sensorOrientation=$activeSensorOrientation)")
                        createCaptureSessionOnThread(forceStandard = false)
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        if (openingCameraId == device.id) openingCameraId = null
                        releaseOpenLock()
                        Log.w(TAG, "Camera2 device id=${device.id} disconnected")
                        if (cameraDevice === device) {
                            cameraDevice = null
                            cameraCurrentlyOpen = false
                            closeSessionOnThread()
                            h264Encoder.stop()
                            closeImageReaderOnThread()
                        }
                        try {
                            device.close()
                        } catch (_: Exception) {
                        }
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        if (openingCameraId == device.id) openingCameraId = null
                        releaseOpenLock()
                        Log.e(TAG, "Camera2 device id=${device.id} error=$error")
                        if (cameraDevice === device) {
                            cameraDevice = null
                            cameraCurrentlyOpen = false
                            closeSessionOnThread()
                            h264Encoder.stop()
                            closeImageReaderOnThread()
                        }
                        try {
                            device.close()
                        } catch (_: Exception) {
                        }
                    }
                },
                cameraHandler
            )
        } catch (e: Exception) {
            if (openingCameraId == cameraId) openingCameraId = null
            releaseOpenLock()
            Log.e(TAG, "Failed to open Camera2 id=$cameraId", e)
        }
    }

    private fun loadCharacteristics(cameraId: String) {
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        activeCharacteristics = chars
        activeStreamMap = map
        activeLensIsFront = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        activeSensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: if (activeLensIsFront) 270 else 90
        activeArraySize = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        activeHasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        activeMinFocusDistance = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        activeMaxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        activeMaxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        activeMaxDigitalZoom = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4.0f).coerceAtLeast(1.0f)

        activeZoomRatioRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else {
            null
        }
        val minZ = activeZoomRatioRange?.lower ?: 1.0f
        val maxZ = activeZoomRatioRange?.upper ?: activeMaxDigitalZoom

        val compRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
        val compStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()
            ?.let { if (it <= 0f) 0.1f else it } ?: 0.1f
        activeExposureRange = compRange
        activeExposureStep = compStep

        val codecSizes = try {
            map?.getOutputSizes(MediaCodec::class.java)
        } catch (_: Exception) {
            null
        } ?: emptyArray()
        val yuvSizes = try {
            map?.getOutputSizes(ImageFormat.YUV_420_888)
        } catch (_: Exception) {
            null
        } ?: emptyArray()
        val allSizes = if (codecSizes.isNotEmpty()) codecSizes else yuvSizes

        val supportedRes = mutableSetOf<StreamResolution>()
        for (res in StreamResolution.entries) {
            if (allSizes.any { it.width >= res.width && it.height >= res.height }) {
                supportedRes.add(res)
            }
        }
        if (supportedRes.isEmpty()) {
            supportedRes.add(StreamResolution.HD_720)
            supportedRes.add(StreamResolution.FHD_1080)
        }

        val hasHsCap = hasHighSpeedCapability(chars)
        val hsSizes = if (hasHsCap) {
            try { map?.highSpeedVideoSizes ?: emptyArray() } catch (_: Exception) { emptyArray() }
        } else emptyArray()
        val supportsHs60 = hasHsCap && hsSizes.any { sz ->
            val hsRanges = try { map?.getHighSpeedVideoFpsRangesFor(sz) } catch (_: Exception) { null }
            hsRanges?.any { it.upper == 60 } == true
        }

        val caps = CameraHardwareCapabilities(
            hasTorch = activeHasFlash,
            exposureRange = ExposureRangeInfo(compRange.lower * compStep, compRange.upper * compStep, compStep),
            minFocusDistance = activeMinFocusDistance,
            minZoomRatio = minZ,
            maxZoomRatio = maxZ,
            supportedResolutions = supportedRes,
            supportsHighSpeed60Fps = supportsHs60
        )
        mainHandler.post {
            if (!isReleased.get()) onCapabilitiesChanged(caps)
        }
    }

    private fun hasHighSpeedCapability(chars: CameraCharacteristics?): Boolean {
        val caps = chars?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return false
        return caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)
    }

    private fun createCaptureSessionOnThread(forceStandard: Boolean) {
        val device = cameraDevice ?: return
        val chars = activeCharacteristics ?: return
        val map = activeStreamMap ?: return
        if (isReleased.get() || !desiredActive) return

        closeSessionOnThread()

        val cfg = currentConfig
        val useStream = desiredWithStream
        val streamCodec = if (useStream) desiredCodec else cfg.codec
        val requestedSize = desiredSizeOverride ?: cfg.resolution.toLandscapeSize()
        val requestedFps = (desiredFpsOverride ?: cfg.targetFps).coerceIn(15, 60)

        val videoSize = chooseOptimalSize(
            map = map,
            codec = streamCodec,
            requested = requestedSize
        )
        activeVideoSize = videoSize
        activeSessionRequestedSize = requestedSize
        activeSessionRequestedFps = requestedFps
        activeSessionWithStream = useStream
        activeSessionCodec = if (useStream) streamCodec else null

        // Check standard 60 FPS capabilities & minFrameDuration
        val stdAeRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
        val codecMinDurNs = try {
            map.getOutputMinFrameDuration(MediaCodec::class.java, videoSize)
        } catch (_: Exception) {
            0L
        }
        val previewMinDurNs = try {
            map.getOutputMinFrameDuration(SurfaceTexture::class.java, videoSize)
        } catch (_: Exception) {
            0L
        }
        val stdMaxFps = if (codecMinDurNs > 0L) (1_000_000_000.0 / codecMinDurNs).toInt() else 0
        Log.i(
            TAG,
            "Camera2 id=${device.id} size=${videoSize.width}x${videoSize.height} codec=$streamCodec reqFps=$requestedFps " +
                "minDurMs=${"%.2f".format(codecMinDurNs / 1_000_000.0)} (preview=${"%.2f".format(previewMinDurNs / 1_000_000.0)}) " +
                "maxStdFps=$stdMaxFps AE_FPS_RANGES=[${stdAeRanges.joinToString()}]"
        )

        // Check constrained high-speed support for true 60 FPS fallback
        val hsCapable = hasHighSpeedCapability(chars)
        val hsSizes = if (hsCapable) {
            try { map.highSpeedVideoSizes ?: emptyArray() } catch (_: Exception) { emptyArray() }
        } else {
            emptyArray()
        }
        if (hsCapable && hsSizes.isNotEmpty()) {
            val hsSummary = hsSizes.joinToString { sz ->
                val rs = try { map.getHighSpeedVideoFpsRangesFor(sz)?.joinToString() ?: "" } catch (_: Exception) { "" }
                "${sz.width}x${sz.height}:[$rs]"
            }
            Log.i(TAG, "Constrained high-speed video caps: $hsSummary")
        }

        val stdBestRange = pickBestStandardFpsRange(stdAeRanges, requestedFps)
        val stdSupports60 = stdBestRange != null && stdBestRange.upper >= 60 && (codecMinDurNs <= 0L || codecMinDurNs <= 17_500_000L)

        val hsMatchRange = if (!forceStandard && useStream && streamCodec == VideoCodec.H264 && requestedFps >= 60 && hsCapable && hsSizes.contains(videoSize)) {
            val hsRanges = try { map.getHighSpeedVideoFpsRangesFor(videoSize) } catch (_: Exception) { null }
            pickBestHighSpeed60Range(hsRanges)
        } else {
            null
        }

        val useHighSpeed = !forceStandard && !stdSupports60 && hsMatchRange != null
        activeFpsRange = if (useHighSpeed) hsMatchRange else stdBestRange
        Log.i(
            TAG,
            "Selected FPS mode: ${if (useHighSpeed) "CONSTRAINED_HIGH_SPEED" else "STANDARD"} range=${activeFpsRange}"
        )

        // Choose preview size (must match videoSize for constrained high-speed sessions!)
        val previewSize = if (useHighSpeed) {
            videoSize
        } else {
            choosePreviewSize(map, videoSize)
        }
        activePreviewSize = previewSize

        val targets = mutableListOf<Surface>()
        val st = activeSurfaceTexture
        if (st != null) {
            try {
                st.setDefaultBufferSize(previewSize.width, previewSize.height)
                if (previewSurface == null || previewSurfaceSize != previewSize || previewSurface?.isValid != true) {
                    releasePreviewSurfaceWrapper()
                    previewSurface = Surface(st)
                    previewSurfaceSize = previewSize
                }
                previewSurface?.let { ps ->
                    if (ps.isValid) {
                        targets.add(ps)
                        activeSessionHasPreview = true
                    } else {
                        activeSessionHasPreview = false
                    }
                }
                applyPreviewMatrixOnMain()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to prepare preview TextureView surface", e)
                activeSessionHasPreview = false
            }
        } else {
            activeSessionHasPreview = false
        }

        // Attach stream target surface:
        // - H.264: ZERO-COPY MediaCodec.createInputSurface() ONLY (NO ImageReader!)
        // - MJPEG: YUV_420_888 ImageReader(maxImages = 2)
        activeEncoderSurface = null
        if (useStream) {
            if (streamCodec == VideoCodec.H264) {
                closeImageReaderOnThread()
                val encSurface = h264Encoder.createOrReuseInputSurface(
                    width = videoSize.width,
                    height = videoSize.height,
                    fps = requestedFps,
                    bitrateBps = cfg.effectiveH264BitrateBps
                )
                if (encSurface != null && encSurface.isValid) {
                    activeEncoderSurface = encSurface
                    targets.add(encSurface)
                } else {
                    Log.e(TAG, "H.264 encoder surface unavailable")
                }
            } else {
                h264Encoder.stop()
                val reader = createMjpegImageReader(videoSize)
                reader.surface?.let { if (it.isValid) targets.add(it) }
            }
        } else {
            h264Encoder.stop()
            closeImageReaderOnThread()
        }

        if (targets.isEmpty()) {
            Log.w(TAG, "No valid Camera2 target surfaces available yet; waiting for preview or encoder")
            return
        }

        val myGeneration = ++sessionGeneration
        val stateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (isReleased.get() || !desiredActive || cameraDevice !== device || myGeneration != sessionGeneration) {
                    try { session.close() } catch (_: Exception) {}
                    return
                }
                captureSession = session
                isHighSpeedSession = session is CameraConstrainedHighSpeedCaptureSession
                sensorFramesCounter.set(0)
                sensorFpsWindowStartMs.set(SystemClock.elapsedRealtime())
                Log.i(
                    TAG,
                    "Camera2 session configured (${if (isHighSpeedSession) "HIGH_SPEED" else "STANDARD"}) " +
                        "surfaces=${targets.size} preview=$activeSessionHasPreview stream=${if (useStream) streamCodec.wireName else "NONE"}"
                )
                updateRepeatingRequestOnThread()
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                try { session.close() } catch (_: Exception) {}
                if (myGeneration != sessionGeneration) return
                if (useHighSpeed) {
                    Log.w(TAG, "Constrained high-speed session rejected; falling back to standard session")
                    createCaptureSessionOnThread(forceStandard = true)
                } else {
                    Log.e(TAG, "Standard Camera2 capture session configure failed for ${videoSize.width}x${videoSize.height}")
                }
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val outputConfigs = targets.map { OutputConfiguration(it) }
                val sessionType = if (useHighSpeed) {
                    SessionConfiguration.SESSION_HIGH_SPEED
                } else {
                    SessionConfiguration.SESSION_REGULAR
                }
                device.createCaptureSession(
                    SessionConfiguration(sessionType, outputConfigs, cameraExecutor, stateCallback)
                )
            } else {
                @Suppress("DEPRECATION")
                if (useHighSpeed) {
                    device.createConstrainedHighSpeedCaptureSession(targets, stateCallback, cameraHandler)
                } else {
                    device.createCaptureSession(targets, stateCallback, cameraHandler)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "createCaptureSession threw exception", e)
            if (useHighSpeed) {
                createCaptureSessionOnThread(forceStandard = true)
            }
        }
    }

    private fun createMjpegImageReader(size: Size): ImageReader {
        closeImageReaderOnThread()
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        synchronized(imageReaderLock) {
            imageReader = reader
            imageReaderClosed = false
        }
        reader.setOnImageAvailableListener({ r ->
            val image = try {
                r.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener

            if (!isStreamingFrames || !hasMjpegConsumers() || !mjpegBusy.compareAndSet(false, true)) {
                safeCloseImage(image)
                return@setOnImageAvailableListener
            }

            val cfg = currentConfig
            val targetNs = 1_000_000_000L / cfg.targetFps.coerceIn(15, 60)
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val prev = lastFrameEmitNs.get()
            if (prev > 0L && (nowNs - prev) < (targetNs * 0.85)) {
                mjpegBusy.set(false)
                safeCloseImage(image)
                return@setOnImageAvailableListener
            }

            try {
                mjpegExecutor.execute {
                    try {
                        val t0 = SystemClock.elapsedRealtime()
                        val jpeg = jpegConverter.convert(
                            image = image,
                            quality = cfg.qualityPreset.jpegQuality,
                            rotationDegrees = 0, // Sensor native landscape WxH
                            mirrorHorizontal = cfg.mirrorEnabled
                        )
                        if (jpeg != null) {
                            lastFrameEmitNs.set(nowNs)
                            val latency = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                            onEncodedMjpeg(jpeg, latency)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "MJPEG convert warning", e)
                    } finally {
                        safeCloseImage(image)
                        mjpegBusy.set(false)
                    }
                }
            } catch (_: Exception) {
                safeCloseImage(image)
                mjpegBusy.set(false)
            }
        }, cameraHandler)
        return reader
    }

    private fun safeCloseImage(image: android.media.Image) {
        synchronized(imageReaderLock) {
            try {
                image.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun closeImageReaderOnThread() {
        synchronized(imageReaderLock) {
            imageReaderClosed = true
            try {
                imageReader?.setOnImageAvailableListener(null, null)
            } catch (_: Exception) {
            }
            try {
                imageReader?.close()
            } catch (_: Exception) {
            }
            imageReader = null
        }
    }

    private fun addActiveTargets(builder: CaptureRequest.Builder) {
        if (activeSessionHasPreview) {
            previewSurface?.let { if (it.isValid) builder.addTarget(it) }
        }
        if (activeSessionWithStream) {
            if (activeSessionCodec == VideoCodec.H264) {
                activeEncoderSurface?.let { if (it.isValid) builder.addTarget(it) }
            } else if (activeSessionCodec == VideoCodec.MJPEG) {
                synchronized(imageReaderLock) {
                    if (!imageReaderClosed) {
                        imageReader?.surface?.let { if (it.isValid) builder.addTarget(it) }
                    }
                }
            }
        }
    }

    private fun updateRepeatingRequestOnThread() {
        val session = captureSession ?: return
        val device = cameraDevice ?: return
        try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            configureBaseRequest(builder)
            addActiveTargets(builder)

            if (session is CameraConstrainedHighSpeedCaptureSession) {
                val requestList = session.createHighSpeedRequestList(builder.build())
                session.setRepeatingBurst(requestList, repeatingCaptureCallback, cameraHandler)
            } else {
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, cameraHandler)
            }
        } catch (e: Exception) {
            Log.w(TAG, "updateRepeatingRequest failed", e)
        }
    }

    private fun configureBaseRequest(builder: CaptureRequest.Builder) {
        val cfg = currentConfig
        val chars = activeCharacteristics

        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)

        // Low-latency video tuning: disable EIS, use FAST edge & noise reduction, AUTO antibanding
        if (isIntKeySupported(chars, CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)) {
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        }
        if (isIntKeySupported(chars, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CaptureRequest.EDGE_MODE_FAST)) {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
        }
        if (isIntKeySupported(chars, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
        }
        if (isIntKeySupported(chars, CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)
        }

        // Target FPS range
        activeFpsRange?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }

        // White balance (AWB)
        if (isIntKeySupported(chars, CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES, cfg.whiteBalance.awbMode)) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, cfg.whiteBalance.awbMode)
        }

        // Exposure compensation (EV) & AE lock
        if (activeExposureStep > 0f && activeExposureRange.upper > activeExposureRange.lower) {
            val evIdx = (cfg.exposureEv / activeExposureStep).roundToInt()
                .coerceIn(activeExposureRange.lower, activeExposureRange.upper)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIdx)
        }
        builder.set(CaptureRequest.CONTROL_AE_LOCK, cfg.exposureLocked)

        // Torch / Flash
        if (activeHasFlash && !activeLensIsFront) {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (cfg.torchEnabled) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
            )
        } else {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
        }

        // Zoom: API 30+ CONTROL_ZOOM_RATIO (supports ultra-wide <1.0x!) vs API 26–29 SCALER_CROP_REGION
        val zRange = activeZoomRatioRange
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && zRange != null) {
            val clamped = cfg.zoomRatio.coerceIn(zRange.lower, zRange.upper)
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clamped)
        } else {
            val active = activeArraySize
            if (active != null) {
                val clamped = cfg.zoomRatio.coerceIn(1.0f, activeMaxDigitalZoom)
                val cropW = (active.width() / clamped).roundToInt().coerceIn(2, active.width())
                val cropH = (active.height() / clamped).roundToInt().coerceIn(2, active.height())
                val left = active.left + (active.width() - cropW) / 2
                val top = active.top + (active.height() - cropH) / 2
                builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
            }
        }

        // Metering regions (omit when null so fresh TEMPLATE_RECORD keeps default full-frame metering)
        val afRegions = manualAfRegions
        if (activeMaxAfRegions > 0 && afRegions != null) {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, afRegions)
        }
        val aeRegions = manualAeRegions
        if (activeMaxAeRegions > 0 && aeRegions != null) {
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, aeRegions)
        }

        // Focus mode: Manual diopters / Temporary Auto tap / Continuous Video
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        when {
            cfg.focusMode == FocusMode.MANUAL && activeMinFocusDistance > 0f && isAfModeSupported(CaptureRequest.CONTROL_AF_MODE_OFF) -> {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                val diopter = cfg.manualFocusNormalized.coerceIn(0f, 1f) * activeMinFocusDistance
                builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, diopter)
            }
            temporaryAfAutoActive && isAfModeSupported(CaptureRequest.CONTROL_AF_MODE_AUTO) -> {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            }
            isAfModeSupported(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) -> {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }
            isAfModeSupported(CaptureRequest.CONTROL_AF_MODE_AUTO) -> {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            }
        }
    }

    private fun isAfModeSupported(mode: Int): Boolean =
        isIntKeySupported(activeCharacteristics, CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, mode)

    private fun isIntKeySupported(
        chars: CameraCharacteristics?,
        key: CameraCharacteristics.Key<IntArray>,
        value: Int
    ): Boolean {
        val arr = chars?.get(key) ?: return false
        return arr.contains(value)
    }

    private fun pickBestStandardFpsRange(ranges: Array<Range<Int>>, desiredFps: Int): Range<Int>? {
        if (ranges.isEmpty()) return null
        return ranges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
            ?: ranges.filter { it.upper == desiredFps }.maxByOrNull { it.lower }
            ?: if (desiredFps >= 60) {
                ranges.filter { it.upper >= 60 }.maxByOrNull { it.upper * 100 + it.lower }
                    ?: ranges.filter { it.upper >= 30 }.maxByOrNull { it.lower }
                    ?: ranges.maxByOrNull { it.upper }
            } else {
                ranges.filter { it.upper >= desiredFps }.minByOrNull { abs(it.upper - desiredFps) * 100 - it.lower }
                    ?: ranges.maxByOrNull { it.upper }
            }
    }

    private fun pickBestHighSpeed60Range(ranges: Array<Range<Int>>?): Range<Int>? {
        if (ranges.isNullOrEmpty()) return null
        return ranges.firstOrNull { it.lower == 60 && it.upper == 60 }
            ?: ranges.filter { it.upper == 60 }.maxByOrNull { it.lower }
    }

    private fun chooseOptimalSize(map: StreamConfigurationMap, codec: VideoCodec, requested: Size): Size {
        val candidates = try {
            if (codec == VideoCodec.H264) {
                map.getOutputSizes(MediaCodec::class.java) ?: map.getOutputSizes(SurfaceTexture::class.java)
            } else {
                map.getOutputSizes(ImageFormat.YUV_420_888)
            }
        } catch (_: Exception) {
            null
        } ?: return requested

        val reqW = maxOf(requested.width, requested.height)
        val reqH = minOf(requested.width, requested.height)
        val landscape = candidates.filter { it.width >= it.height }
        if (landscape.isEmpty()) return requested

        landscape.firstOrNull { it.width == reqW && it.height == reqH }?.let { return it }

        val targetRatio = reqW.toFloat() / reqH.toFloat()
        val sameAspect = landscape.filter { abs((it.width.toFloat() / it.height.toFloat()) - targetRatio) < 0.08f }
        if (sameAspect.isNotEmpty()) {
            return sameAspect.filter { it.width <= reqW }.maxByOrNull { it.width }
                ?: sameAspect.minByOrNull { abs(it.width - reqW) }
                ?: requested
        }
        return landscape.minByOrNull { abs(it.width - reqW) + abs(it.height - reqH) } ?: requested
    }

    private fun choosePreviewSize(map: StreamConfigurationMap, videoSize: Size): Size {
        val candidates = try {
            map.getOutputSizes(SurfaceTexture::class.java)
        } catch (_: Exception) {
            null
        } ?: return videoSize

        val maxPreviewW = minOf(videoSize.width, 1920)
        val maxPreviewH = minOf(videoSize.height, 1080)
        val targetRatio = videoSize.width.toFloat() / videoSize.height.toFloat()
        val landscape = candidates.filter { it.width >= it.height }
        if (landscape.isEmpty()) return videoSize

        if (videoSize.width <= 1920 && landscape.any { it.width == videoSize.width && it.height == videoSize.height }) {
            return videoSize
        }
        val matchingAspect = landscape.filter {
            it.width <= maxPreviewW && it.height <= maxPreviewH &&
                abs((it.width.toFloat() / it.height.toFloat()) - targetRatio) < 0.08f
        }
        return matchingAspect.maxByOrNull { it.width }
            ?: landscape.filter { it.width <= maxPreviewW && it.height <= maxPreviewH }.maxByOrNull { it.width * it.height }
            ?: videoSize
    }

    private fun getDisplayRotation(): Int {
        val tvDisplay = attachedTextureView?.display
        if (tvDisplay != null) {
            return tvDisplay.rotation
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val svcDisplay = context.display
                if (svcDisplay != null) return svcDisplay.rotation
            } catch (_: Exception) {
                // Plain Service context has no associated display on API 30+
            }
        }
        return try {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation
                ?: Surface.ROTATION_0
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
    }

    private fun applyPreviewMatrixOnMain() {
        val preview = activePreviewSize
        val vw = previewViewWidth
        val vh = previewViewHeight
        val sensorOrient = activeSensorOrientation
        mainHandler.post {
            val tv = attachedTextureView ?: return@post
            val curW = if (tv.width > 0) tv.width else vw
            val curH = if (tv.height > 0) tv.height else vh
            if (curW <= 0 || curH <= 0 || preview.width <= 0 || preview.height <= 0) return@post
            val rotation = tv.display?.rotation ?: Surface.ROTATION_0
            val matrix = Matrix()
            val viewRect = RectF(0f, 0f, curW.toFloat(), curH.toFloat())
            val cx = viewRect.centerX()
            val cy = viewRect.centerY()
            val sensorIsPortraitRelative = sensorOrient == 90 || sensorOrient == 270

            if (sensorIsPortraitRelative) {
                if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
                    val bufferRect = RectF(0f, 0f, preview.height.toFloat(), preview.width.toFloat())
                    bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
                    matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
                    val scale = maxOf(
                        curH.toFloat() / preview.height.toFloat(),
                        curW.toFloat() / preview.width.toFloat()
                    )
                    matrix.postScale(scale, scale, cx, cy)
                    matrix.postRotate((90 * (rotation - 2)).toFloat(), cx, cy)
                } else {
                    val contentW = preview.height.toFloat()
                    val contentH = preview.width.toFloat()
                    val scale = maxOf(curW.toFloat() / contentW, curH.toFloat() / contentH)
                    matrix.postScale((contentW * scale) / curW.toFloat(), (contentH * scale) / curH.toFloat(), cx, cy)
                    if (rotation == Surface.ROTATION_180) {
                        matrix.postRotate(180f, cx, cy)
                    }
                }
            } else {
                val contentW = preview.width.toFloat()
                val contentH = preview.height.toFloat()
                val scale = maxOf(curW.toFloat() / contentW, curH.toFloat() / contentH)
                matrix.postScale((contentW * scale) / curW.toFloat(), (contentH * scale) / curH.toFloat(), cx, cy)
            }
            tv.setTransform(matrix)
        }
    }

    private fun computeMeteringRectangle(normX: Float, normY: Float, activeRect: Rect): MeteringRectangle {
        val rotation = getDisplayRotation()
        val displayDeg = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val vw = previewViewWidth.coerceAtLeast(1).toFloat()
        val vh = previewViewHeight.coerceAtLeast(1).toFloat()
        val preview = activePreviewSize
        val swapForDisplay = (activeSensorOrientation == 90 || activeSensorOrientation == 270) &&
            (displayDeg == 0 || displayDeg == 180)
        val contentW = if (swapForDisplay) preview.height.toFloat() else preview.width.toFloat()
        val contentH = if (swapForDisplay) preview.width.toFloat() else preview.height.toFloat()

        // Undo center-crop transform directly in upright display space
        val scale = maxOf(vw / contentW, vh / contentH)
        val drawnW = contentW * scale
        val drawnH = contentH * scale
        val cropLeft = (drawnW - vw) * 0.5f
        val cropTop = (drawnH - vh) * 0.5f
        var u = ((normX.coerceIn(0f, 1f) * vw + cropLeft) / drawnW).coerceIn(0f, 1f)
        var v = ((normY.coerceIn(0f, 1f) * vh + cropTop) / drawnH).coerceIn(0f, 1f)

        if (currentConfig.mirrorEnabled) u = 1f - u
        if (activeLensIsFront) u = 1f - u

        val sensorRotDeg = if (activeLensIsFront) {
            (activeSensorOrientation + displayDeg) % 360
        } else {
            (activeSensorOrientation - displayDeg + 360) % 360
        }
        val sx: Float
        val sy: Float
        when (sensorRotDeg) {
            90 -> {
                sx = v
                sy = 1f - u
            }
            180 -> {
                sx = 1f - u
                sy = 1f - v
            }
            270 -> {
                sx = 1f - v
                sy = u
            }
            else -> {
                sx = u
                sy = v
            }
        }

        val aw = activeRect.width()
        val ah = activeRect.height()
        val halfW = (aw * 0.06f).roundToInt().coerceAtLeast(16)
        val halfH = (ah * 0.06f).roundToInt().coerceAtLeast(16)
        val cx = activeRect.left + (sx * aw).roundToInt()
        val cy = activeRect.top + (sy * ah).roundToInt()

        val left = (cx - halfW).coerceIn(activeRect.left, activeRect.right - 2)
        val top = (cy - halfH).coerceIn(activeRect.top, activeRect.bottom - 2)
        val width = (halfW * 2).coerceAtMost(activeRect.right - left).coerceAtLeast(2)
        val height = (halfH * 2).coerceAtMost(activeRect.bottom - top).coerceAtLeast(2)

        return MeteringRectangle(left, top, width, height, MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    private fun closeSessionOnThread() {
        sessionGeneration++
        val session = captureSession
        captureSession = null
        isHighSpeedSession = false
        activeSessionHasPreview = false
        activeSessionWithStream = false
        activeEncoderSurface = null
        if (session != null) {
            try { session.stopRepeating() } catch (_: Exception) {}
            try { session.close() } catch (_: Exception) {}
        }
    }

    private fun releasePreviewSurfaceWrapper() {
        try {
            previewSurface?.release()
        } catch (_: Exception) {
        }
        previewSurface = null
        previewSurfaceSize = null
    }

    private fun closeCameraOnThread() {
        closeSessionOnThread()
        h264Encoder.stop()
        closeImageReaderOnThread()
        releasePreviewSurfaceWrapper()

        val dev = cameraDevice
        cameraDevice = null
        cameraCurrentlyOpen = false
        activeCameraId = null
        if (dev != null) {
            if (acquireOpenLock()) {
                try {
                    dev.close()
                } catch (_: Exception) {
                } finally {
                    releaseOpenLock()
                }
            } else {
                try {
                    dev.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    companion object {
        private const val TAG = "CameraStreamEngine"
    }
}
