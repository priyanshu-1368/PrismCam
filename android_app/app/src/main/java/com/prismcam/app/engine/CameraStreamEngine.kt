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
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.ImageReader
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
import com.prismcam.app.model.CameraLensInfo
import com.prismcam.app.model.ExposureRangeInfo
import com.prismcam.app.model.FocusMode
import com.prismcam.app.model.StreamConfig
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
    val regularMaxFps: Int,
    val highSpeedMaxFps: Int,
    val hdrSupported: Boolean,
    val hevcSupported: Boolean,
    val hdrStatusNote: String,
    val isHdrActive: Boolean,
    val availableLenses: List<CameraLensInfo>
)

/**
 * Pure native android.hardware.camera2 engine powering PrismCam v4.0.
 *
 * Combines HandyCam's proven DroidCam / high-FPS / HLG10 HDR patterns (GPL-3.0) with PrismCam's
 * instant Pro controls:
 * - Dedicated HandlerThread("PrismCamCamera2") with Semaphore + openingCameraId lock guard
 * - Multi-lens enumeration (Main Wide, Ultrawide, Telephoto, Front, External)
 * - Smart hardware capability probe (720p@240, 1080p@120, 1440p@60, 4K@30/60, custom WxH)
 * - H.264/AVC & HEVC/H.265 share VideoHardwareEncoder with 3-tier safe fallback
 * - Optional HEVC HLG10 10-bit HDR on Android 13+ (disables SDR preview safely during HDR)
 * - MJPEG uses YUV_420_888 ImageReader(maxImages = 2) -> NV21 YuvToJpegConverter only when requested
 * - Constrained High-Speed Capture Session automatically engaged when fps > regularMaxFps
 * - Direct Pro controls: CONTROL_ZOOM_RATIO / SCALER_CROP_REGION, sensor-mapped tap-to-focus + 3s AF restore,
 *   manual focus diopters, AWB, EV, torch, EIS OFF, FAST edge/NR.
 */
class CameraStreamEngine(
    private val context: Context,
    private val videoEncoder: VideoHardwareEncoder,
    private val hasMjpegConsumers: () -> Boolean,
    private val onEncodedMjpeg: (jpegBytes: ByteArray, latencyMs: Int) -> Unit,
    private val onCapabilitiesChanged: (CameraHardwareCapabilities) -> Unit
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraThread = HandlerThread("PrismCamCamera2").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val cameraExecutor = Executor { command ->
        if (!isReleased.get()) cameraHandler.post(command)
    }
    private val mjpegExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PrismCam-MjpegWorker").apply {
            priority = Thread.NORM_PRIORITY
            isDaemon = true
        }
    }

    private val jpegConverter = YuvToJpegConverter()
    private val isReleased = AtomicBoolean(false)
    private val cameraOpenCloseLock = Semaphore(1)
    private val openLockHeld = AtomicBoolean(false)
    private val imageReaderLock = Any()
    private val mjpegBusy = AtomicBoolean(false)
    private val lastFrameEmitNs = AtomicLong(0L)
    private val sensorFramesCounter = AtomicInteger(0)
    private val sensorFpsWindowStartMs = AtomicLong(0L)

    private val cachedLenses: List<CameraLensInfo> by lazy {
        FrameRateCapabilities.enumerateLenses(cameraManager)
    }
    private val cachedHevcSupported: Boolean by lazy {
        FrameRateCapabilities.supportsHevcHardware()
    }
    private val cachedHevcHdrEncoder: Boolean by lazy {
        FrameRateCapabilities.supportsHevcHdrEncoder()
    }

    // Camera2 state (PrismCamCamera2 thread unless volatile)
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
    private var activeFpsLimits: FrameRateCapabilities.Limits = FrameRateCapabilities.Limits(60, 0)
    private var activeSessionCodec: VideoCodec? = null
    private var activeSessionHdr: Boolean = false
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
                    val msg = "Camera2 sensor: ${"%.1f".format(fps)} FPS (${activeVideoSize.width}x${activeVideoSize.height}, hs=$isHighSpeedSession, hdr=$activeSessionHdr)"
                    Log.i(TAG, msg)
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

    // Preview TextureView state
    @Volatile
    private var attachedTextureView: TextureView? = null
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var previewSurfaceSize: Size? = null
    private var previewViewWidth: Int = 0
    private var previewViewHeight: Int = 0

    // AF / metering state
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
        val ok = try { cameraOpenCloseLock.tryAcquire(2500, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { false }
        if (ok) openLockHeld.set(true)
        return ok
    }

    private fun releaseOpenLock() {
        if (openLockHeld.compareAndSet(true, false)) {
            cameraOpenCloseLock.release()
        }
    }

    fun isBound(): Boolean = cameraCurrentlyOpen && captureSession != null

    /** Query hardware capabilities immediately for Hub/Settings/Web UI even while camera sensor is idle! */
    fun probeCapabilities(config: StreamConfig) {
        cameraHandler.post {
            if (isReleased.get()) return@post
            try {
                val selection = resolveSelectionKey(config)
                val id = FrameRateCapabilities.resolveCameraId(cameraManager, selection) ?: return@post
                val chars = cameraManager.getCameraCharacteristics(id)
                val fpsLimits = FrameRateCapabilities.limits(
                    cameraManager, id, config.activeWidth, config.activeHeight, config.codec
                )
                val hlgLens = FrameRateCapabilities.supportsCameraHlg10(chars)
                val hdrOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && hlgLens && cachedHevcHdrEncoder
                val hdrNote = when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> "HDR requires Android 13+"
                    !hlgLens -> "Selected lens lacks HLG10 support"
                    !cachedHevcHdrEncoder -> "No HEVC Main10 HDR hardware encoder"
                    else -> "HLG10 10-bit ready (disables preview while active)"
                }
                val zRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                } else null
                val maxZ = zRange?.upper ?: (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4.0f)
                val minZ = zRange?.lower ?: 1.0f
                val expRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
                val expStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()?.let { if (it <= 0f) 0.1f else it } ?: 0.1f
                val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

                val caps = CameraHardwareCapabilities(
                    hasTorch = hasFlash,
                    exposureRange = ExposureRangeInfo(expRange.lower * expStep, expRange.upper * expStep, expStep),
                    minFocusDistance = minFocus,
                    minZoomRatio = minZ,
                    maxZoomRatio = maxZ,
                    regularMaxFps = fpsLimits.regular,
                    highSpeedMaxFps = fpsLimits.highSpeed,
                    hdrSupported = hdrOk,
                    hevcSupported = cachedHevcSupported,
                    hdrStatusNote = hdrNote,
                    isHdrActive = activeSessionHdr && videoEncoder.isHdrActive,
                    availableLenses = cachedLenses
                )
                mainHandler.post { if (!isReleased.get()) onCapabilitiesChanged(caps) }
            } catch (e: Exception) {
                Log.w(TAG, "probeCapabilities warning", e)
            }
        }
    }

    private fun resolveSelectionKey(config: StreamConfig): String {
        val sel = config.selectedCameraId
        if (sel != "back" && sel != "front" && sel.isNotBlank()) return sel
        return if (config.useFrontCamera) "front" else "back"
    }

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
        if (st != null) onPreviewSurfaceDestroyed(st)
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

            if (!desiredActive || activeSessionHdr) return@post
            if (cameraDevice == null) {
                openCameraOnThread()
            } else if (!sameTexture || !activeSessionHasPreview) {
                createCaptureSessionOnThread(forceStandard = false)
            }
        }
    }

    fun onPreviewSurfaceSizeChanged(textureView: TextureView, width: Int, height: Int) {
        if (isReleased.get()) return
        attachedTextureView = textureView
        cameraHandler.post {
            previewViewWidth = width.coerceAtLeast(1)
            previewViewHeight = height.coerceAtLeast(1)
            applyPreviewMatrixOnMain()
        }
    }

    fun onPreviewSurfaceDestroyed(surfaceTexture: SurfaceTexture) {
        if (isReleased.get()) return
        if (Looper.myLooper() == cameraThread.looper) {
            handleSurfaceDestroyedOnThread(surfaceTexture)
            return
        }
        val latch = CountDownLatch(1)
        cameraHandler.post {
            try { handleSurfaceDestroyedOnThread(surfaceTexture) } finally { latch.countDown() }
        }
        try { latch.await(600, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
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
            createCaptureSessionOnThread(forceStandard = false)
        } else if (!desiredWithStream && cameraDevice != null) {
            closeCameraOnThread()
        }
    }

    fun setStreamingEnabled(enabled: Boolean) {
        isStreamingFrames = enabled
        if (enabled) {
            lastFrameEmitNs.set(0L)
        } else {
            cameraHandler.post { videoEncoder.stop() }
        }
    }

    fun clearSizeOverride() {
        desiredSizeOverride = null
    }

    fun clearFpsOverride() {
        desiredFpsOverride = null
    }

    fun requestKeyFrame() {
        cameraHandler.post { videoEncoder.requestKeyFrame() }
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
            val oldCfg = currentConfig
            val oldWithStream = desiredWithStream
            val oldCodec = desiredCodec
            val oldSizeOvr = desiredSizeOverride
            val oldFpsOvr = desiredFpsOverride

            currentConfig = config
            desiredActive = true
            desiredWithStream = withStream
            desiredCodec = streamCodec
            desiredSizeOverride = sizeOverride
            desiredFpsOverride = fpsOverride

            val targetId = FrameRateCapabilities.resolveCameraId(cameraManager, resolveSelectionKey(config))
            val lensChanged = activeCameraId != null && activeCameraId != targetId
            val effSize = sizeOverride ?: config.toLandscapeSize()
            val effFps = fpsOverride ?: config.targetFps

            if (cameraDevice == null || lensChanged) {
                if (lensChanged) closeCameraOnThread()
                openCameraOnThread()
                return@post
            }

            val needReconfig = forceReconfigure ||
                captureSession == null ||
                oldWithStream != withStream ||
                oldCodec != streamCodec ||
                oldSizeOvr != sizeOverride ||
                oldFpsOvr != fpsOverride ||
                activeSessionRequestedSize != effSize ||
                activeSessionRequestedFps != effFps ||
                activeSessionHdr != (streamCodec == VideoCodec.HEVC && config.hdrEnabled) ||
                activeSessionWithStream != withStream ||
                activeSessionCodec != streamCodec

            if (needReconfig) {
                if (oldCfg.codec != streamCodec || oldCfg.hdrEnabled != config.hdrEnabled ||
                    oldSizeOvr != sizeOverride || oldCfg.activeWidth != config.activeWidth ||
                    oldCfg.activeHeight != config.activeHeight || oldFpsOvr != fpsOverride ||
                    oldCfg.targetFps != config.targetFps
                ) {
                    videoEncoder.stop()
                }
                createCaptureSessionOnThread(forceStandard = false)
            } else {
                updateBitrateIfNeeded(config, oldCfg)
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

            val targetId = FrameRateCapabilities.resolveCameraId(cameraManager, resolveSelectionKey(newConfig))
            if (activeCameraId != null && targetId != activeCameraId) {
                manualAfRegions = null
                manualAeRegions = null
                temporaryAfAutoActive = false
                cameraHandler.removeCallbacks(restoreAfRunnable)
                closeCameraOnThread()
                openCameraOnThread()
                return@post
            }

            val effCodec = if (desiredWithStream) desiredCodec else newConfig.codec
            val needSessionRestart = forceReconfigure ||
                captureSession == null ||
                (desiredSizeOverride == null && (old.activeWidth != newConfig.activeWidth || old.activeHeight != newConfig.activeHeight)) ||
                (desiredFpsOverride == null && old.targetFps != newConfig.targetFps) ||
                (desiredWithStream && activeSessionCodec != effCodec) ||
                (old.hdrEnabled != newConfig.hdrEnabled && effCodec == VideoCodec.HEVC)

            if (needSessionRestart) {
                val encParamsChanged = (desiredSizeOverride == null && (old.activeWidth != newConfig.activeWidth || old.activeHeight != newConfig.activeHeight)) ||
                    (desiredFpsOverride == null && old.targetFps != newConfig.targetFps) ||
                    (desiredWithStream && activeSessionCodec != effCodec) ||
                    (old.hdrEnabled != newConfig.hdrEnabled && effCodec == VideoCodec.HEVC)
                // Always close old session & clear stale SPS/PPS before reconfiguring new WxH/FPS/codec.
                closeSessionOnThread()
                if (encParamsChanged) {
                    videoEncoder.stop()
                }
                createCaptureSessionOnThread(forceStandard = false)
                return@post
            }

            if (activeSessionCodec?.isHardwareEncoded == true) {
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
            if (old.mirrorEnabled != newConfig.mirrorEnabled) applyPreviewMatrixOnMain()
        }
    }

    private fun updateBitrateIfNeeded(newConfig: StreamConfig, oldConfig: StreamConfig) {
        if (newConfig.bitrateAuto != oldConfig.bitrateAuto || newConfig.bitrateMbps != oldConfig.bitrateMbps) {
            val br = newConfig.effectiveBitrateBps(activeVideoSize.width, activeVideoSize.height, activeSessionRequestedFps)
            videoEncoder.setBitrate(br)
        }
    }

    fun setZoomRatio(ratio: Float) {
        cameraHandler.post {
            if (isReleased.get()) return@post
            val minZ = activeZoomRatioRange?.lower ?: 1.0f
            val maxZ = activeZoomRatioRange?.upper ?: activeMaxDigitalZoom
            currentConfig = currentConfig.copy(zoomRatio = ratio.coerceIn(minZ, maxZ))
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
            val mRect = computeMeteringRectangle(normX, normY, rect)

            cameraHandler.removeCallbacks(restoreAfRunnable)
            if (activeMaxAfRegions > 0) manualAfRegions = arrayOf(mRect)
            if (activeMaxAeRegions > 0) manualAeRegions = arrayOf(mRect)
            temporaryAfAutoActive = true
            if (lockAeAf) {
                currentConfig = currentConfig.copy(focusLocked = true, exposureLocked = true)
            }

            try {
                updateRepeatingRequestOnThread()
                val tb = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                configureBaseRequest(tb)
                addActiveTargets(tb)
                if (isAfModeSupported(CaptureRequest.CONTROL_AF_MODE_AUTO)) {
                    tb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                }
                tb.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                if (session is CameraConstrainedHighSpeedCaptureSession) {
                    session.captureBurst(session.createHighSpeedRequestList(tb.build()), null, cameraHandler)
                } else {
                    session.capture(tb.build(), null, cameraHandler)
                }
                if (!lockAeAf && !currentConfig.focusLocked) {
                    cameraHandler.postDelayed(restoreAfRunnable, 3000L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Tap-to-focus warning", e)
            }
        }
    }

    private fun sendAfCancelAndRestoreRepeating() {
        val session = captureSession ?: return
        val device = cameraDevice ?: return
        try {
            val cb = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            configureBaseRequest(cb)
            addActiveTargets(cb)
            cb.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
            if (session is CameraConstrainedHighSpeedCaptureSession) {
                session.captureBurst(session.createHighSpeedRequestList(cb.build()), null, cameraHandler)
            } else {
                session.capture(cb.build(), null, cameraHandler)
            }
        } catch (_: Exception) {}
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
            try { latch.await(2000, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        }
        mjpegExecutor.shutdownNow()
        cameraThread.quitSafely()
    }

    @SuppressLint("MissingPermission")
    private fun openCameraOnThread() {
        if (isReleased.get() || !desiredActive) return
        val cameraId = FrameRateCapabilities.resolveCameraId(cameraManager, resolveSelectionKey(currentConfig)) ?: return
        if (cameraDevice?.id == cameraId) {
            if (captureSession == null) createCaptureSessionOnThread(forceStandard = false)
            return
        }
        if (openingCameraId == cameraId) return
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
                        val wanted = FrameRateCapabilities.resolveCameraId(cameraManager, resolveSelectionKey(currentConfig))
                        if (isReleased.get() || !desiredActive || device.id != wanted) {
                            try { device.close() } catch (_: Exception) {}
                            if (!isReleased.get() && desiredActive && wanted != null && device.id != wanted) {
                                openCameraOnThread()
                            }
                            return
                        }
                        cameraDevice = device
                        activeCameraId = device.id
                        cameraCurrentlyOpen = true
                        Log.i(TAG, "Opened Camera2 id=${device.id} front=$activeLensIsFront orient=$activeSensorOrientation")
                        createCaptureSessionOnThread(forceStandard = false)
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        if (openingCameraId == device.id) openingCameraId = null
                        releaseOpenLock()
                        if (cameraDevice === device) {
                            cameraDevice = null
                            cameraCurrentlyOpen = false
                            closeSessionOnThread()
                            videoEncoder.stop()
                            closeImageReaderOnThread()
                        }
                        try { device.close() } catch (_: Exception) {}
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        if (openingCameraId == device.id) openingCameraId = null
                        releaseOpenLock()
                        Log.e(TAG, "Camera2 device error=$error on id=${device.id}")
                        if (cameraDevice === device) {
                            cameraDevice = null
                            cameraCurrentlyOpen = false
                            closeSessionOnThread()
                            videoEncoder.stop()
                            closeImageReaderOnThread()
                        }
                        try { device.close() } catch (_: Exception) {}
                    }
                },
                cameraHandler
            )
        } catch (e: Exception) {
            if (openingCameraId == cameraId) openingCameraId = null
            releaseOpenLock()
            Log.e(TAG, "openCamera failed for id=$cameraId", e)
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
        } else null
        val compRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
        val compStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()?.let { if (it <= 0f) 0.1f else it } ?: 0.1f
        activeExposureRange = compRange
        activeExposureStep = compStep
        emitCapabilities(chars, cameraId, desiredCodec, activeSessionHdr)
    }

    private fun emitCapabilities(
        chars: CameraCharacteristics?,
        cameraId: String,
        codec: VideoCodec,
        hdrActive: Boolean
    ) {
        val cfg = currentConfig
        val limits = FrameRateCapabilities.limits(cameraManager, cameraId, cfg.activeWidth, cfg.activeHeight, codec)
        activeFpsLimits = limits
        val hlgLens = FrameRateCapabilities.supportsCameraHlg10(chars)
        val hdrOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && hlgLens && cachedHevcHdrEncoder
        val hdrNote = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> "HDR requires Android 13+"
            !hlgLens -> "Selected lens lacks HLG10 support"
            !cachedHevcHdrEncoder -> "No HEVC Main10 HDR hardware encoder"
            else -> "HLG10 10-bit ready (disables preview while active)"
        }
        val minZ = activeZoomRatioRange?.lower ?: 1.0f
        val maxZ = activeZoomRatioRange?.upper ?: activeMaxDigitalZoom
        val caps = CameraHardwareCapabilities(
            hasTorch = activeHasFlash,
            exposureRange = ExposureRangeInfo(activeExposureRange.lower * activeExposureStep, activeExposureRange.upper * activeExposureStep, activeExposureStep),
            minFocusDistance = activeMinFocusDistance,
            minZoomRatio = minZ,
            maxZoomRatio = maxZ,
            regularMaxFps = limits.regular,
            highSpeedMaxFps = limits.highSpeed,
            hdrSupported = hdrOk,
            hevcSupported = cachedHevcSupported,
            hdrStatusNote = hdrNote,
            isHdrActive = hdrActive,
            availableLenses = cachedLenses
        )
        mainHandler.post { if (!isReleased.get()) onCapabilitiesChanged(caps) }
        val aeStr = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.joinToString() ?: "none"
        WireDiagnostics.setHardwareReport(
            "Lens: $cameraId • AE FPS: [$aeStr]\n" +
                "Limits @ ${cfg.activeWidth}x${cfg.activeHeight} (${codec.shortLabel}): Reg=${limits.regular} HS=${limits.highSpeed}\n" +
                "Zoom: ${"%.2f".format(minZ)}x–${"%.2f".format(maxZ)}x • AntiBanding=${cfg.antiBanding.label}\n" +
                "HEVC=$cachedHevcSupported • HDR=$hdrOk ($hdrNote) • MinFocus=${"%.2f".format(activeMinFocusDistance)}D"
        )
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
        val requestedSize = desiredSizeOverride ?: cfg.toLandscapeSize()
        val rawReqFps = (desiredFpsOverride ?: cfg.targetFps).coerceIn(15, 240)

        val videoSize = FrameRateCapabilities.selectValidatedVideoSize(map, streamCodec, requestedSize.width, requestedSize.height)
        val limits = FrameRateCapabilities.limits(cameraManager, device.id, videoSize.width, videoSize.height, streamCodec)
        activeFpsLimits = limits
        val clampedFps = if (forceStandard) {
            rawReqFps.coerceAtMost(limits.regular.coerceAtLeast(30))
        } else {
            FrameRateCapabilities.clampTarget(rawReqFps, limits.maximum)
        }

        val wantHdr = useStream &&
            streamCodec == VideoCodec.HEVC &&
            cfg.hdrEnabled &&
            FrameRateCapabilities.supportsCameraHlg10(chars) &&
            cachedHevcHdrEncoder &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        val stdRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
        val hsSizes = try { map.highSpeedVideoSizes?.toList().orEmpty() } catch (_: Exception) { emptyList() }
        val hsMatchSize = hsSizes.firstOrNull { it.width == videoSize.width && it.height == videoSize.height }
        val hsRanges = if (hsMatchSize != null) {
            try { map.getHighSpeedVideoFpsRangesFor(hsMatchSize) } catch (_: Exception) { null }
        } else null
        // Strictly use standard CameraCaptureSession for 30 & 60 FPS so full-quality ISP sharpening runs!
        val useHighSpeed = !forceStandard &&
            !wantHdr &&
            useStream &&
            streamCodec.isHardwareEncoded &&
            clampedFps > 60 &&
            limits.needsHighSpeed(clampedFps) &&
            hsRanges != null &&
            hsRanges.any { it.upper >= clampedFps }

        activeVideoSize = videoSize
        activeSessionRequestedSize = requestedSize
        activeSessionRequestedFps = clampedFps
        activeSessionWithStream = useStream
        activeSessionCodec = if (useStream) streamCodec else null
        activeFpsRange = if (useHighSpeed) {
            FrameRateCapabilities.selectHighSpeedRange(hsRanges, clampedFps)
        } else {
            FrameRateCapabilities.selectRange(stdRanges, clampedFps)
        }

        Log.i(
            TAG,
            "Camera2 id=${device.id} req=${requestedSize.width}x${requestedSize.height} -> cam2=${videoSize.width}x${videoSize.height} " +
                "codec=${streamCodec.wireName} fps=$clampedFps (regMax=${limits.regular}, hsMax=${limits.highSpeed}) hs=$useHighSpeed wantHdr=$wantHdr range=$activeFpsRange"
        )
        WireDiagnostics.log(
            "SIZE",
            "req=${requestedSize.width}x${requestedSize.height} -> cam2=${videoSize.width}x${videoSize.height}@${clampedFps} (${streamCodec.shortLabel}, hs=$useHighSpeed, range=$activeFpsRange)"
        )

        // Build stream target surface first so we know if Tier 1 HDR actually succeeded
        val targets = mutableListOf<Surface>()
        var actualHdr = false
        activeEncoderSurface = null
        if (useStream) {
            if (streamCodec.isHardwareEncoded) {
                closeImageReaderOnThread()
                val bitrate = cfg.effectiveBitrateBps(videoSize.width, videoSize.height, clampedFps)
                val encSurface = videoEncoder.createOrReuseInputSurface(
                    videoCodec = streamCodec,
                    width = videoSize.width,
                    height = videoSize.height,
                    fps = clampedFps,
                    bitrateBps = bitrate,
                    requestHdr = wantHdr
                )
                if (encSurface != null && encSurface.isValid) {
                    activeEncoderSurface = encSurface
                    actualHdr = videoEncoder.isHdrActive
                    targets.add(encSurface)
                } else {
                    Log.e(TAG, "VideoHardwareEncoder returned no valid surface")
                }
            } else {
                videoEncoder.stop()
                createMjpegImageReader(videoSize).surface?.let { if (it.isValid) targets.add(it) }
            }
        } else {
            videoEncoder.stop()
            closeImageReaderOnThread()
        }
        activeSessionHdr = actualHdr

        // Preview surface (disabled during HLG10 HDR to prevent SDR/HDR surface conflict)
        val previewSize = if (useHighSpeed) videoSize else choosePreviewSize(map, videoSize)
        activePreviewSize = previewSize
        val st = activeSurfaceTexture
        if (!actualHdr && st != null) {
            try {
                st.setDefaultBufferSize(previewSize.width, previewSize.height)
                if (previewSurface == null || previewSurfaceSize != previewSize || previewSurface?.isValid != true) {
                    releasePreviewSurfaceWrapper()
                    previewSurface = Surface(st)
                    previewSurfaceSize = previewSize
                }
                previewSurface?.let { ps ->
                    if (ps.isValid) {
                        targets.add(0, ps) // preview first
                        activeSessionHasPreview = true
                    } else activeSessionHasPreview = false
                }
                applyPreviewMatrixOnMain()
            } catch (e: Exception) {
                Log.w(TAG, "Preview surface setup warning", e)
                activeSessionHasPreview = false
            }
        } else {
            activeSessionHasPreview = false
        }

        // HandyCam-proven ISP keep-alive consumer: when streaming H.264/HEVC headless
        // (no TextureView preview attached) on standard non-HDR sessions, attach a tiny
        // draining YUV_420_888 ImageReader so MediaTek/Realme/Xiaomi HALs start pushing
        // frames into MediaCodec.createInputSurface() immediately!
        if (useStream && streamCodec.isHardwareEncoded && !useHighSpeed && !actualHdr && !activeSessionHasPreview) {
            val dummySize = chooseDummyConsumerSize(map, videoSize)
            createDummyConsumerReader(dummySize)?.surface?.let { if (it.isValid) targets.add(it) }
        } else if (streamCodec.isHardwareEncoded) {
            closeImageReaderOnThread()
        }

        emitCapabilities(chars, device.id, streamCodec, actualHdr)

        if (targets.isEmpty()) {
            Log.w(TAG, "No target surfaces available yet")
            return
        }

        val myGen = ++sessionGeneration
        val stateCb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (isReleased.get() || !desiredActive || cameraDevice !== device || myGen != sessionGeneration) {
                    try { session.close() } catch (_: Exception) {}
                    return
                }
                captureSession = session
                isHighSpeedSession = session is CameraConstrainedHighSpeedCaptureSession
                sensorFramesCounter.set(0)
                sensorFpsWindowStartMs.set(SystemClock.elapsedRealtime())
                Log.i(TAG, "Session ready hs=$isHighSpeedSession hdr=$actualHdr targets=${targets.size}")
                WireDiagnostics.log("CAM2", "Session ready id=${device.id} ${videoSize.width}x${videoSize.height}@${clampedFps} hs=$isHighSpeedSession hdr=$actualHdr preview=$activeSessionHasPreview targets=${targets.size}")
                updateRepeatingRequestOnThread()
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                try { session.close() } catch (_: Exception) {}
                if (myGen != sessionGeneration) return
                if (useHighSpeed) {
                    Log.w(TAG, "High-speed session failed; stepping down to standard session")
                    createCaptureSessionOnThread(forceStandard = true)
                } else if (actualHdr) {
                    Log.w(TAG, "HDR session failed; stepping down to SDR")
                    currentConfig = currentConfig.copy(hdrEnabled = false)
                    videoEncoder.stop()
                    createCaptureSessionOnThread(forceStandard = true)
                } else {
                    Log.e(TAG, "Camera2 capture session configure failed for ${videoSize.width}x${videoSize.height}")
                }
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val outputConfigs = targets.map { surf ->
                    OutputConfiguration(surf).apply {
                        if (actualHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && surf === activeEncoderSurface) {
                            setDynamicRangeProfile(DynamicRangeProfiles.HLG10)
                        }
                    }
                }
                val sType = if (useHighSpeed) SessionConfiguration.SESSION_HIGH_SPEED else SessionConfiguration.SESSION_REGULAR
                val sessionCfg = SessionConfiguration(sType, outputConfigs, cameraExecutor, stateCb)
                activeFpsRange?.let { range ->
                    val params = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                    params.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
                    sessionCfg.setSessionParameters(params.build())
                }
                device.createCaptureSession(sessionCfg)
            } else {
                @Suppress("DEPRECATION")
                if (useHighSpeed) {
                    device.createConstrainedHighSpeedCaptureSession(targets, stateCb, cameraHandler)
                } else {
                    device.createCaptureSession(targets, stateCb, cameraHandler)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "createCaptureSession failed", e)
            if (useHighSpeed) createCaptureSessionOnThread(forceStandard = true)
        }
    }

    private fun chooseDummyConsumerSize(map: StreamConfigurationMap, videoSize: Size): Size {
        val yuvSizes = try { map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty() } catch (_: Exception) { emptyList() }
        val small = yuvSizes.filter { it.width >= 320 && it.height >= 240 && it.width <= 640 && it.height <= 480 }
            .minByOrNull { abs(it.width.toFloat() / it.height.toFloat() - videoSize.width.toFloat() / videoSize.height.toFloat()) }
        return small ?: Size(minOf(videoSize.width, 640).coerceAtLeast(320), minOf(videoSize.height, 360).coerceAtLeast(240))
    }

    private fun createDummyConsumerReader(size: Size): ImageReader? {
        closeImageReaderOnThread()
        return try {
            val reader = ImageReader.newInstance(size.width.coerceAtLeast(320), size.height.coerceAtLeast(240), ImageFormat.YUV_420_888, 2)
            synchronized(imageReaderLock) {
                imageReader = reader
                imageReaderClosed = false
            }
            reader.setOnImageAvailableListener({ r ->
                val img = try { r.acquireLatestImage() } catch (_: Exception) { null }
                if (img != null) safeCloseImage(img)
            }, cameraHandler)
            reader
        } catch (e: Exception) {
            WireDiagnostics.log("CAM2", "Dummy consumer ImageReader warning: ${e.message}")
            null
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
            val image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            if (!isStreamingFrames || !hasMjpegConsumers() || !mjpegBusy.compareAndSet(false, true)) {
                safeCloseImage(image)
                return@setOnImageAvailableListener
            }
            val cfg = currentConfig
            val targetNs = 1_000_000_000L / (desiredFpsOverride ?: cfg.targetFps).coerceIn(15, 60)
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
                            quality = cfg.jpegQuality.coerceIn(50, 100),
                            rotationDegrees = 0,
                            mirrorHorizontal = cfg.mirrorEnabled
                        )
                        if (jpeg != null) {
                            lastFrameEmitNs.set(nowNs)
                            onEncodedMjpeg(jpeg, (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1))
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
        synchronized(imageReaderLock) { try { image.close() } catch (_: Exception) {} }
    }

    private fun closeImageReaderOnThread() {
        synchronized(imageReaderLock) {
            imageReaderClosed = true
            try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
            try { imageReader?.close() } catch (_: Exception) {}
            imageReader = null
        }
    }

    private fun addActiveTargets(builder: CaptureRequest.Builder) {
        if (activeSessionHasPreview) previewSurface?.let { if (it.isValid) builder.addTarget(it) }
        if (activeSessionWithStream) {
            if (activeSessionCodec?.isHardwareEncoded == true) {
                activeEncoderSurface?.let { if (it.isValid) builder.addTarget(it) }
                synchronized(imageReaderLock) {
                    if (!imageReaderClosed) imageReader?.surface?.let { if (it.isValid) builder.addTarget(it) }
                }
            } else if (activeSessionCodec == VideoCodec.MJPEG) {
                synchronized(imageReaderLock) {
                    if (!imageReaderClosed) imageReader?.surface?.let { if (it.isValid) builder.addTarget(it) }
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
                session.setRepeatingBurst(session.createHighSpeedRequestList(builder.build()), repeatingCaptureCallback, cameraHandler)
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

        if (isIntKeySupported(chars, CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)) {
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        }
        // Keep full-quality ISP sharpening & detail for 30/60 FPS standard sessions;
        // preserve FAST only for >60 FPS constrained high-speed sessions.
        if (!isHighSpeedSession) {
            if (isIntKeySupported(chars, CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
            }
            when {
                isIntKeySupported(chars, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CaptureRequest.EDGE_MODE_HIGH_QUALITY) ->
                    builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                isIntKeySupported(chars, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CaptureRequest.EDGE_MODE_FAST) ->
                    builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
            }
            when {
                isIntKeySupported(chars, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY) ->
                    builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                isIntKeySupported(chars, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL) ->
                    builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)
                isIntKeySupported(chars, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, CaptureRequest.NOISE_REDUCTION_MODE_FAST) ->
                    builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
            }
        } else {
            if (isIntKeySupported(chars, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CaptureRequest.EDGE_MODE_FAST)) {
                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
            }
            if (isIntKeySupported(chars, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
            }
        }
        // Apply user-configured Anti-Banding (defaults to 50 Hz to eliminate indoor LED/tubelight flicker!).
        val desiredAb = cfg.antiBanding.cameraMode
        if (isIntKeySupported(chars, CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES, desiredAb)) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, desiredAb)
        } else if (isIntKeySupported(chars, CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)
        }

        activeFpsRange?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }

        if (isIntKeySupported(chars, CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES, cfg.whiteBalance.awbMode)) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, cfg.whiteBalance.awbMode)
        }

        if (activeExposureStep > 0f && activeExposureRange.upper > activeExposureRange.lower) {
            val evIdx = (cfg.exposureEv / activeExposureStep).roundToInt()
                .coerceIn(activeExposureRange.lower, activeExposureRange.upper)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIdx)
        }
        builder.set(CaptureRequest.CONTROL_AE_LOCK, cfg.exposureLocked)

        if (activeHasFlash && !activeLensIsFront) {
            builder.set(CaptureRequest.FLASH_MODE, if (cfg.torchEnabled) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        } else {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
        }

        val zRange = activeZoomRatioRange
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && zRange != null) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, cfg.zoomRatio.coerceIn(zRange.lower, zRange.upper))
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

        val afRegions = manualAfRegions
        if (activeMaxAfRegions > 0 && afRegions != null) builder.set(CaptureRequest.CONTROL_AF_REGIONS, afRegions)
        val aeRegions = manualAeRegions
        if (activeMaxAeRegions > 0 && aeRegions != null) builder.set(CaptureRequest.CONTROL_AE_REGIONS, aeRegions)

        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        when {
            cfg.focusMode == FocusMode.MANUAL && activeMinFocusDistance > 0f && isAfModeSupported(CaptureRequest.CONTROL_AF_MODE_OFF) -> {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, cfg.manualFocusNormalized.coerceIn(0f, 1f) * activeMinFocusDistance)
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

    private fun isIntKeySupported(chars: CameraCharacteristics?, key: CameraCharacteristics.Key<IntArray>, value: Int): Boolean {
        val arr = chars?.get(key) ?: return false
        return arr.contains(value)
    }

    private fun chooseOptimalSize(map: StreamConfigurationMap, codec: VideoCodec, requested: Size): Size {
        val candidates = try {
            if (codec.isHardwareEncoded) {
                map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
            } else {
                map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            }
        } catch (_: Exception) {
            emptyList()
        }
        return FrameRateCapabilities.selectOutputSize(candidates, requested.width, requested.height) ?: requested
    }

    private fun choosePreviewSize(map: StreamConfigurationMap, videoSize: Size): Size {
        val candidates = try { map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty() } catch (_: Exception) { emptyList() }
        if (candidates.isEmpty()) return videoSize
        val maxW = minOf(videoSize.width, 1920)
        val maxH = minOf(videoSize.height, 1080)
        val targetRatio = videoSize.width.toFloat() / videoSize.height.toFloat()
        val landscape = candidates.filter { it.width >= it.height }
        if (videoSize.width <= 1920 && landscape.any { it.width == videoSize.width && it.height == videoSize.height }) {
            return videoSize
        }
        val match = landscape.filter {
            it.width <= maxW && it.height <= maxH && abs(it.width.toFloat() / it.height.toFloat() - targetRatio) < 0.08f
        }
        return match.maxByOrNull { it.width }
            ?: landscape.filter { it.width <= maxW && it.height <= maxH }.maxByOrNull { it.width * it.height }
            ?: videoSize
    }

    private fun getDisplayRotation(): Int {
        val tvDisplay = attachedTextureView?.display
        if (tvDisplay != null) return tvDisplay.rotation
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try { context.display?.let { return it.rotation } } catch (_: Exception) {}
        }
        return try {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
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
            val swapPortrait = sensorOrient == 90 || sensorOrient == 270
            if (swapPortrait) {
                if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
                    val bufRect = RectF(0f, 0f, preview.height.toFloat(), preview.width.toFloat())
                    bufRect.offset(cx - bufRect.centerX(), cy - bufRect.centerY())
                    matrix.setRectToRect(viewRect, bufRect, Matrix.ScaleToFit.FILL)
                    val scale = maxOf(curH.toFloat() / preview.height, curW.toFloat() / preview.width)
                    matrix.postScale(scale, scale, cx, cy)
                    matrix.postRotate((90 * (rotation - 2)).toFloat(), cx, cy)
                } else {
                    val cw = preview.height.toFloat()
                    val ch = preview.width.toFloat()
                    val scale = maxOf(curW / cw, curH / ch)
                    matrix.postScale((cw * scale) / curW, (ch * scale) / curH, cx, cy)
                    if (rotation == Surface.ROTATION_180) matrix.postRotate(180f, cx, cy)
                }
            } else {
                val cw = preview.width.toFloat()
                val ch = preview.height.toFloat()
                val scale = maxOf(curW / cw, curH / ch)
                matrix.postScale((cw * scale) / curW, (ch * scale) / curH, cx, cy)
            }
            tv.setTransform(matrix)
        }
    }

    private fun computeMeteringRectangle(normX: Float, normY: Float, activeRect: Rect): MeteringRectangle {
        val displayDeg = when (getDisplayRotation()) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val vw = previewViewWidth.coerceAtLeast(1).toFloat()
        val vh = previewViewHeight.coerceAtLeast(1).toFloat()
        val preview = activePreviewSize
        val swap = (activeSensorOrientation == 90 || activeSensorOrientation == 270) && (displayDeg == 0 || displayDeg == 180)
        val cw = if (swap) preview.height.toFloat() else preview.width.toFloat()
        val ch = if (swap) preview.width.toFloat() else preview.height.toFloat()
        val scale = maxOf(vw / cw, vh / ch)
        val drawnW = cw * scale
        val drawnH = ch * scale
        var u = ((normX.coerceIn(0f, 1f) * vw + (drawnW - vw) * 0.5f) / drawnW).coerceIn(0f, 1f)
        var v = ((normY.coerceIn(0f, 1f) * vh + (drawnH - vh) * 0.5f) / drawnH).coerceIn(0f, 1f)
        if (currentConfig.mirrorEnabled) u = 1f - u
        if (activeLensIsFront) u = 1f - u
        val rot = if (activeLensIsFront) (activeSensorOrientation + displayDeg) % 360 else (activeSensorOrientation - displayDeg + 360) % 360
        val (sx, sy) = when (rot) {
            90 -> v to (1f - u)
            180 -> (1f - u) to (1f - v)
            270 -> (1f - v) to u
            else -> u to v
        }
        val aw = activeRect.width()
        val ah = activeRect.height()
        val hw = (aw * 0.06f).roundToInt().coerceAtLeast(16)
        val hh = (ah * 0.06f).roundToInt().coerceAtLeast(16)
        val cx = activeRect.left + (sx * aw).roundToInt()
        val cy = activeRect.top + (sy * ah).roundToInt()
        val left = (cx - hw).coerceIn(activeRect.left, activeRect.right - 2)
        val top = (cy - hh).coerceIn(activeRect.top, activeRect.bottom - 2)
        return MeteringRectangle(left, top, (hw * 2).coerceAtMost(activeRect.right - left).coerceAtLeast(2), (hh * 2).coerceAtMost(activeRect.bottom - top).coerceAtLeast(2), MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    private fun closeSessionOnThread() {
        sessionGeneration++
        val session = captureSession
        captureSession = null
        isHighSpeedSession = false
        activeSessionHasPreview = false
        activeSessionWithStream = false
        activeSessionHdr = false
        activeEncoderSurface = null
        if (session != null) {
            try { session.stopRepeating() } catch (_: Exception) {}
            try { session.close() } catch (_: Exception) {}
        }
    }

    private fun releasePreviewSurfaceWrapper() {
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
        previewSurfaceSize = null
    }

    private fun closeCameraOnThread() {
        closeSessionOnThread()
        videoEncoder.stop()
        closeImageReaderOnThread()
        releasePreviewSurfaceWrapper()
        val dev = cameraDevice
        cameraDevice = null
        cameraCurrentlyOpen = false
        activeCameraId = null
        if (dev != null) {
            if (acquireOpenLock()) {
                try { dev.close() } catch (_: Exception) {} finally { releaseOpenLock() }
            } else {
                try { dev.close() } catch (_: Exception) {}
            }
        }
    }

    companion object {
        private const val TAG = "CameraStreamEngine"
    }
}
