package com.prismcam.app.engine

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.SystemClock
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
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
import kotlin.math.roundToInt

class CameraStreamEngine(
    private val context: Context,
    private val onEncodedFrame: (jpegBytes: ByteArray, latencyMs: Int) -> Unit,
    private val onCameraCapabilitiesChanged: (hasTorch: Boolean, exposureRange: ExposureRangeInfo) -> Unit
) {
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val converter = YuvToJpegConverter()

    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var imageAnalysisUseCase: ImageAnalysis? = null
    private var currentPreviewView: PreviewView? = null
    private var boundLifecycleOwner: LifecycleOwner? = null

    @Volatile
    private var currentConfig: StreamConfig = StreamConfig()

    @Volatile
    private var isStreamingFrames: Boolean = false

    @Volatile
    private var lastFrameEmitNs: Long = 0L

    fun attachPreviewView(previewView: PreviewView?) {
        currentPreviewView = previewView
        previewUseCase?.setSurfaceProvider(previewView?.surfaceProvider)
    }

    fun setStreamingEnabled(enabled: Boolean) {
        isStreamingFrames = enabled
    }

    fun bind(lifecycleOwner: LifecycleOwner, config: StreamConfig) {
        boundLifecycleOwner = lifecycleOwner
        currentConfig = config

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener(
            {
                try {
                    val provider = providerFuture.get()
                    cameraProvider = provider
                    rebindInternal(provider, lifecycleOwner, config)
                } catch (_: Exception) {
                    // Camera unavailable or lifecycle destroyed
                }
            },
            ContextCompat.getMainExecutor(context)
        )
    }

    fun updateLiveConfig(newConfig: StreamConfig, forceRebind: Boolean = false) {
        val old = currentConfig
        currentConfig = newConfig

        val needsRebind = forceRebind ||
            old.useFrontCamera != newConfig.useFrontCamera ||
            old.resolution != newConfig.resolution ||
            old.targetFps != newConfig.targetFps ||
            old.whiteBalance != newConfig.whiteBalance ||
            old.exposureLocked != newConfig.exposureLocked

        val provider = cameraProvider
        val owner = boundLifecycleOwner
        if (needsRebind && provider != null && owner != null) {
            rebindInternal(provider, owner, newConfig)
            return
        }

        // Apply fast dynamic hardware controls without tearing down the stream
        val camera = activeCamera ?: return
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

    fun tapToFocus(normX: Float, normY: Float) {
        val camera = activeCamera ?: return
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
    }

    private fun rebindInternal(
        provider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        config: StreamConfig
    ) {
        try {
            provider.unbindAll()

            val selector = if (config.useFrontCamera) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }

            val resolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        config.resolution.toLandscapeSize(),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val targetFpsRange = chooseBestFpsRange(provider, selector, config.targetFps)

            val previewBuilder = Preview.Builder()
                .setResolutionSelector(resolutionSelector)
            applyCamera2Interop(previewBuilder, config, targetFpsRange)

            val preview = previewBuilder.build().also {
                it.setSurfaceProvider(currentPreviewView?.surfaceProvider)
            }

            val analysisBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            applyCamera2Interop(analysisBuilder, config, targetFpsRange)

            val analysis = analysisBuilder.build().also { useCase ->
                useCase.setAnalyzer(analysisExecutor) { image ->
                    try {
                        val cfg = currentConfig
                        if (isStreamingFrames) {
                            val minIntervalNs = (1_000_000_000L / cfg.targetFps.coerceIn(15, 60))
                            val nowNs = SystemClock.elapsedRealtimeNanos()
                            if (nowNs - lastFrameEmitNs >= minIntervalNs) {
                                lastFrameEmitNs = nowNs
                                val t0 = SystemClock.elapsedRealtime()
                                val jpeg = converter.convert(
                                    image = image,
                                    quality = cfg.jpegQuality,
                                    mirrorHorizontal = cfg.mirrorEnabled
                                )
                                val encodeMs = (SystemClock.elapsedRealtime() - t0).toInt()
                                if (jpeg != null && jpeg.isNotEmpty()) {
                                    onEncodedFrame(jpeg, encodeMs)
                                }
                            }
                        }
                    } finally {
                        image.close()
                    }
                }
            }

            val camera = provider.bindToLifecycle(
                lifecycleOwner,
                selector,
                preview,
                analysis
            )
            activeCamera = camera
            previewUseCase = preview
            imageAnalysisUseCase = analysis

            // Report camera capabilities to UI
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
        } catch (_: Exception) {
            // Gracefully ignore camera binding failure if hardware is busy
        }
    }

    private fun applyCamera2Interop(
        extenderTarget: Any,
        config: StreamConfig,
        fpsRange: Range<Int>?
    ) {
        when (extenderTarget) {
            is Preview.Builder -> {
                val ext = Camera2Interop.Extender(extenderTarget)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, config.whiteBalance.awbMode)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, config.exposureLocked)
                if (fpsRange != null) {
                    ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                }
            }
            is ImageAnalysis.Builder -> {
                val ext = Camera2Interop.Extender(extenderTarget)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, config.whiteBalance.awbMode)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, config.exposureLocked)
                if (fpsRange != null) {
                    ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                }
            }
        }
    }

    private fun chooseBestFpsRange(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        desiredFps: Int
    ): Range<Int>? {
        return try {
            val info = selector.filter(provider.availableCameraInfos).firstOrNull() ?: return null
            val camera2Info = Camera2CameraInfo.from(info)
            val ranges = camera2Info.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
            ) ?: return null

            ranges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
                ?: ranges.filter { it.upper >= desiredFps }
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
        val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
        val center = factory.createPoint(0.5f, 0.5f)
        val action = FocusMeteringAction.Builder(center, FocusMeteringAction.FLAG_AF)
            .disableAutoCancel()
            .build()
        camera.cameraControl.startFocusAndMetering(action)
    }

    fun unbind() {
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
            // Ignored
        }
        activeCamera = null
        previewUseCase = null
        imageAnalysisUseCase = null
    }

    fun release() {
        unbind()
        analysisExecutor.shutdown()
    }
}
