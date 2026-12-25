package com.prismcam.app.engine

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.prismcam.app.model.ExposureRangeInfo
import com.prismcam.app.model.StreamConfig
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Single source of truth for CameraX lifecycle, binding, preview surface attachment,
 * and frame analysis. All ProcessCameraProvider operations run strictly on the main thread.
 */
class CameraStreamEngine(
    private val context: Context,
    private val hasActiveConsumers: () -> Boolean,
    private val onEncodedFrame: (jpegBytes: ByteArray, latencyMs: Int) -> Unit,
    private val onCameraCapabilitiesChanged: (hasTorch: Boolean, exposureRange: ExposureRangeInfo) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PrismCam-FrameAnalyzer").apply {
            priority = Thread.NORM_PRIORITY
            isDaemon = true
        }
    }
    private val converter = YuvToJpegConverter()
    private val isReleased = AtomicBoolean(false)

    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var imageAnalysisUseCase: ImageAnalysis? = null
    private var currentPreviewView: PreviewView? = null
    private var boundLifecycleOwner: LifecycleOwner? = null
    private var activeLensIsFront: Boolean? = null
    private var isCameraError = false

    @Volatile
    private var currentConfig: StreamConfig = StreamConfig()

    @Volatile
    private var isStreamingFrames: Boolean = false

    @Volatile
    private var includeAnalysisUseCase: Boolean = true

    @Volatile
    private var lastFrameEmitNs: Long = 0L

    private fun runOnMain(block: () -> Unit) {
        if (isReleased.get()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post {
                if (!isReleased.get()) {
                    block()
                }
            }
        }
    }

    /**
     * Attaches a PreviewView and refreshes its SurfaceProvider so TextureView-backed previews
     * never stay black after returning from background or switching tabs.
     */
    fun attachPreviewView(previewView: PreviewView?, forceRefreshSurface: Boolean = false) {
        runOnMain {
            val changed = currentPreviewView !== previewView
            currentPreviewView = previewView
            val preview = previewUseCase ?: return@runOnMain
            if (previewView == null) {
                preview.setSurfaceProvider(null)
            } else if (changed || forceRefreshSurface) {
                preview.setSurfaceProvider(null)
                preview.setSurfaceProvider(previewView.surfaceProvider)
            }
        }
    }

    /**
     * Detaches only if the supplied PreviewView is still the active one, preventing Crossfade
     * tab transitions from wiping out the incoming screen's SurfaceProvider.
     */
    fun detachPreviewView(previewView: PreviewView) {
        runOnMain {
            if (currentPreviewView === previewView) {
                currentPreviewView = null
                previewUseCase?.setSurfaceProvider(null)
            }
        }
    }

    fun setStreamingEnabled(enabled: Boolean) {
        isStreamingFrames = enabled
        if (enabled) {
            lastFrameEmitNs = 0L
        }
    }

    fun isBound(): Boolean = activeCamera != null && previewUseCase != null && !isCameraError

    fun bind(
        lifecycleOwner: LifecycleOwner,
        config: StreamConfig,
        withAnalysis: Boolean = true,
        forceRebind: Boolean = false
    ) {
        runOnMain {
            val modeChanged = includeAnalysisUseCase != withAnalysis
            includeAnalysisUseCase = withAnalysis
            boundLifecycleOwner = lifecycleOwner
            currentConfig = config

            val existingProvider = cameraProvider
            if (existingProvider != null) {
                if (forceRebind || modeChanged || !isBound()) {
                    rebindInternal(existingProvider, lifecycleOwner, config)
                } else {
                    refreshPreviewSurface()
                }
                return@runOnMain
            }

            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener(
                {
                    if (isReleased.get()) return@addListener
                    try {
                        val provider = providerFuture.get()
                        cameraProvider = provider
                        val owner = boundLifecycleOwner ?: return@addListener
                        rebindInternal(provider, owner, currentConfig)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to obtain ProcessCameraProvider", e)
                    }
                },
                ContextCompat.getMainExecutor(context)
            )
        }
    }

    fun refreshPreviewSurface() {
        runOnMain {
            val preview = previewUseCase ?: return@runOnMain
            val pv = currentPreviewView ?: return@runOnMain
            preview.setSurfaceProvider(null)
            preview.setSurfaceProvider(pv.surfaceProvider)
        }
    }

    fun updateLiveConfig(newConfig: StreamConfig, forceRebind: Boolean = false) {
        runOnMain {
            val old = currentConfig
            currentConfig = newConfig

            val lensChanged = old.useFrontCamera != newConfig.useFrontCamera ||
                (activeLensIsFront != null && activeLensIsFront != newConfig.useFrontCamera)

            val needsRebind = forceRebind ||
                lensChanged ||
                old.resolution != newConfig.resolution ||
                old.targetFps != newConfig.targetFps ||
                old.whiteBalance != newConfig.whiteBalance ||
                old.exposureLocked != newConfig.exposureLocked

            val provider = cameraProvider
            val owner = boundLifecycleOwner
            if (needsRebind && provider != null && owner != null) {
                rebindInternal(provider, owner, newConfig)
                return@runOnMain
            }

            // Apply fast dynamic hardware controls without tearing down the pipeline
            val camera = activeCamera ?: return@runOnMain
            if (old.torchEnabled != newConfig.torchEnabled && camera.cameraInfo.hasFlashUnit()) {
                camera.cameraControl.enableTorch(newConfig.torchEnabled)
            }
            if (old.exposureEv != newConfig.exposureEv) {
                applyExposureEv(camera, newConfig.exposureEv)
            }
            if (old.focusLocked != newConfig.focusLocked) {
                if (newConfig.focusLocked) {
                    lockCenterFocus(camera)
                } else {
                    camera.cameraControl.cancelFocusAndMetering()
                }
            }
        }
    }

    fun tapToFocus(normX: Float, normY: Float) {
        runOnMain {
            val camera = activeCamera ?: return@runOnMain
            try {
                val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
                val point = factory.createPoint(normX.coerceIn(0f, 1f), normY.coerceIn(0f, 1f))
                val actionBuilder = FocusMeteringAction.Builder(
                    point,
                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                )
                if (currentConfig.focusLocked) {
                    actionBuilder.disableAutoCancel()
                } else {
                    actionBuilder.setAutoCancelDuration(3, TimeUnit.SECONDS)
                }
                camera.cameraControl.startFocusAndMetering(actionBuilder.build())
            } catch (e: Exception) {
                Log.w(TAG, "Tap to focus ignored", e)
            }
        }
    }

    private fun teardownUseCases(provider: ProcessCameraProvider) {
        try {
            imageAnalysisUseCase?.clearAnalyzer()
        } catch (_: Exception) {
            // Ignored
        }
        try {
            previewUseCase?.setSurfaceProvider(null)
        } catch (_: Exception) {
            // Ignored
        }
        try {
            provider.unbindAll()
        } catch (e: Exception) {
            Log.w(TAG, "unbindAll warning", e)
        }
        activeCamera = null
        previewUseCase = null
        imageAnalysisUseCase = null
        activeLensIsFront = null
    }

    private fun resolveSelector(provider: ProcessCameraProvider, wantFront: Boolean): Pair<CameraSelector, Boolean> {
        val preferred = if (wantFront) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        val fallback = if (wantFront) {
            CameraSelector.DEFAULT_BACK_CAMERA
        } else {
            CameraSelector.DEFAULT_FRONT_CAMERA
        }

        return try {
            if (provider.hasCamera(preferred)) {
                preferred to wantFront
            } else if (provider.hasCamera(fallback)) {
                fallback to !wantFront
            } else {
                preferred to wantFront
            }
        } catch (_: Exception) {
            preferred to wantFront
        }
    }

    private fun rebindInternal(
        provider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        config: StreamConfig
    ) {
        // Always unbind cleanly on the main thread before rebinding
        teardownUseCases(provider)
        isCameraError = false
        lastFrameEmitNs = 0L

        val (selector, actualIsFront) = resolveSelector(provider, config.useFrontCamera)

        val bound = bindAttempt(
            provider = provider,
            lifecycleOwner = lifecycleOwner,
            selector = selector,
            config = config,
            useCamera2Overrides = true,
            fallbackLowerFirst = false
        ) || bindAttempt(
            provider = provider,
            lifecycleOwner = lifecycleOwner,
            selector = selector,
            config = config,
            useCamera2Overrides = false,
            fallbackLowerFirst = true
        )

        if (bound) {
            activeLensIsFront = actualIsFront
        } else {
            isCameraError = true
            Log.e(TAG, "CameraX failed to bind both primary and fallback configurations")
        }
    }

    private fun bindAttempt(
        provider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        selector: CameraSelector,
        config: StreamConfig,
        useCamera2Overrides: Boolean,
        fallbackLowerFirst: Boolean
    ): Boolean {
        return try {
            val fallbackRule = if (fallbackLowerFirst) {
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
            } else {
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
            }

            val resolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        config.resolution.toLandscapeSize(),
                        fallbackRule
                    )
                )
                .build()

            val targetFpsRange = if (useCamera2Overrides) {
                chooseBestFpsRange(provider, selector, config.targetFps)
            } else {
                null
            }
            val supportedAwb = if (useCamera2Overrides) {
                isAwbModeSupported(provider, selector, config.whiteBalance.awbMode)
            } else {
                false
            }

            val previewBuilder = Preview.Builder()
                .setResolutionSelector(resolutionSelector)
                .setTargetRotation(Surface.ROTATION_0)

            val analysisBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setTargetRotation(Surface.ROTATION_0)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)

            if (useCamera2Overrides) {
                applyCamera2Interop(
                    builder = previewBuilder,
                    config = config,
                    fpsRange = targetFpsRange,
                    applyAwb = supportedAwb
                )
                applyCamera2Interop(
                    builder = analysisBuilder,
                    config = config,
                    fpsRange = targetFpsRange,
                    applyAwb = supportedAwb
                )
            }

            val preview = previewBuilder.build()
            val bindAnalysis = includeAnalysisUseCase
            val analysis = if (bindAnalysis) {
                analysisBuilder.build().also { useCase ->
                    useCase.setAnalyzer(analysisExecutor) { imageProxy ->
                        try {
                            val cfg = currentConfig
                            if (isStreamingFrames && hasActiveConsumers()) {
                                val minIntervalNs = 1_000_000_000L / cfg.targetFps.coerceIn(15, 60)
                                val nowNs = SystemClock.elapsedRealtimeNanos()
                                if (nowNs - lastFrameEmitNs >= minIntervalNs) {
                                    lastFrameEmitNs = nowNs
                                    val t0 = SystemClock.elapsedRealtime()
                                    val jpeg = converter.convert(
                                        image = imageProxy,
                                        quality = cfg.jpegQuality,
                                        mirrorHorizontal = cfg.mirrorEnabled
                                    )
                                    val encodeMs = (SystemClock.elapsedRealtime() - t0).toInt()
                                    if (jpeg != null && jpeg.isNotEmpty()) {
                                        onEncodedFrame(jpeg, encodeMs)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Frame processing error", e)
                        } finally {
                            imageProxy.close()
                        }
                    }
                }
            } else {
                null
            }

            val camera = if (analysis != null) {
                provider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    analysis
                )
            } else {
                provider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview
                )
            }

            // Attach Preview SurfaceProvider right after bind so TextureView renders immediately
            currentPreviewView?.let { pv ->
                preview.setSurfaceProvider(pv.surfaceProvider)
            }

            activeCamera = camera
            previewUseCase = preview
            imageAnalysisUseCase = analysis

            observeCameraState(camera, lifecycleOwner)
            reportCapabilitiesAndApplyControls(camera, config)
            true
        } catch (e: Exception) {
            Log.w(TAG, "bindAttempt failed (overrides=$useCamera2Overrides)", e)
            teardownUseCases(provider)
            false
        }
    }

    private fun observeCameraState(camera: Camera, lifecycleOwner: LifecycleOwner) {
        camera.cameraInfo.cameraState.observe(lifecycleOwner) { state ->
            val err = state.error
            if (err != null) {
                isCameraError = true
                Log.e(TAG, "Camera state error: ${err.code} (${err.cause?.message})")
            } else if (state.type == CameraState.Type.OPEN) {
                isCameraError = false
            }
        }
    }

    private fun reportCapabilitiesAndApplyControls(camera: Camera, config: StreamConfig) {
        val hasTorch = camera.cameraInfo.hasFlashUnit()
        val exposureState = camera.cameraInfo.exposureState
        val step = exposureState.exposureCompensationStep.toFloat().let { if (it <= 0f) 0.1f else it }
        val range = exposureState.exposureCompensationRange
        onCameraCapabilitiesChanged(
            hasTorch,
            ExposureRangeInfo(
                minEv = range.lower * step,
                maxEv = range.upper * step,
                stepEv = step
            )
        )

        if (hasTorch) {
            camera.cameraControl.enableTorch(config.torchEnabled)
        }
        applyExposureEv(camera, config.exposureEv)
        if (config.focusLocked) {
            lockCenterFocus(camera)
        }
    }

    private fun applyCamera2Interop(
        builder: Any,
        config: StreamConfig,
        fpsRange: Range<Int>?,
        applyAwb: Boolean
    ) {
        when (builder) {
            is Preview.Builder -> {
                val ext = Camera2Interop.Extender(builder)
                if (applyAwb) {
                    ext.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, config.whiteBalance.awbMode)
                }
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, config.exposureLocked)
                if (fpsRange != null) {
                    ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                }
            }
            is ImageAnalysis.Builder -> {
                val ext = Camera2Interop.Extender(builder)
                if (applyAwb) {
                    ext.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, config.whiteBalance.awbMode)
                }
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, config.exposureLocked)
                if (fpsRange != null) {
                    ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                }
            }
        }
    }

    private fun isAwbModeSupported(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        awbMode: Int
    ): Boolean {
        return try {
            val info = selector.filter(provider.availableCameraInfos).firstOrNull() ?: return false
            val modes = Camera2CameraInfo.from(info).getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES
            ) ?: return false
            modes.contains(awbMode)
        } catch (_: Exception) {
            false
        }
    }

    private fun chooseBestFpsRange(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        desiredFps: Int
    ): Range<Int>? {
        return try {
            val info = selector.filter(provider.availableCameraInfos).firstOrNull() ?: return null
            val ranges = Camera2CameraInfo.from(info).getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
            ) ?: return null

            ranges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
                ?: ranges.filter { it.upper >= desiredFps }
                    .maxByOrNull { it.lower }
                ?: ranges.filter { it.upper >= 30 }
                    .maxByOrNull { it.lower }
                ?: ranges.maxByOrNull { it.upper }
        } catch (_: Exception) {
            null
        }
    }

    private fun applyExposureEv(camera: Camera, targetEv: Float) {
        val state = camera.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val step = state.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val rawIndex = (targetEv / step).roundToInt()
        val clamped = rawIndex.coerceIn(
            state.exposureCompensationRange.lower,
            state.exposureCompensationRange.upper
        )
        camera.cameraControl.setExposureCompensationIndex(clamped)
    }

    private fun lockCenterFocus(camera: Camera) {
        try {
            val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
            val center = factory.createPoint(0.5f, 0.5f)
            val action = FocusMeteringAction.Builder(center, FocusMeteringAction.FLAG_AF)
                .disableAutoCancel()
                .build()
            camera.cameraControl.startFocusAndMetering(action)
        } catch (_: Exception) {
            // Fixed-focus lenses (common on front cameras) may reject AF lock
        }
    }

    fun unbind() {
        runOnMain {
            val provider = cameraProvider ?: return@runOnMain
            teardownUseCases(provider)
        }
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        val provider = cameraProvider
        if (provider != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                teardownUseCases(provider)
            } else {
                mainHandler.post { teardownUseCases(provider) }
            }
        }
        analysisExecutor.shutdown()
    }

    companion object {
        private const val TAG = "CameraStreamEngine"
    }
}
