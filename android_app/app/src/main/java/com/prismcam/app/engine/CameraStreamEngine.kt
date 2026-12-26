package com.prismcam.app.engine

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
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
import com.prismcam.app.model.FocusMode
import com.prismcam.app.model.StreamConfig
import com.prismcam.app.model.StreamResolution
import com.prismcam.app.model.VideoCodec
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

data class CameraHardwareCapabilities(
    val hasTorch: Boolean,
    val exposureRange: ExposureRangeInfo,
    val minFocusDistance: Float,
    val minZoomRatio: Float,
    val maxZoomRatio: Float,
    val supportedResolutions: Set<StreamResolution>
)

/**
 * Single source of truth for CameraX lifecycle binding.
 * - H.264 mode: binds a second zero-copy Preview use case directly to MediaCodec.createInputSurface()
 *   (COLOR_FormatSurface) -> rock-solid 60 FPS, zero UV plane swap (blue-skin eliminated), low CPU/RAM.
 * - MJPEG mode: binds ImageAnalysis (STRATEGY_KEEP_ONLY_LATEST) -> NV21 YuvToJpegConverter
 *   with fixed crisp JPEG quality (82 / 88 / 92, never adaptive throttling).
 */
class CameraStreamEngine(
    private val context: Context,
    private val hasH264Consumers: () -> Boolean,
    private val hasMjpegConsumers: () -> Boolean,
    private val onEncodedMjpeg: (jpegBytes: ByteArray, latencyMs: Int) -> Unit,
    private val onEncodedH264: (bytes: ByteArray, isKeyFrame: Boolean, latencyMs: Int) -> Unit,
    private val onCapabilitiesChanged: (CameraHardwareCapabilities) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PrismCam-FramePipeline").apply {
            priority = Thread.NORM_PRIORITY
            isDaemon = true
        }
    }
    private val jpegConverter = YuvToJpegConverter()
    private val h264Encoder = H264HardwareEncoder { bytes, isKey, latencyMs ->
        onEncodedH264(bytes, isKey, latencyMs)
    }
    private val isReleased = AtomicBoolean(false)

    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var h264PreviewUseCase: Preview? = null
    private var imageAnalysisUseCase: ImageAnalysis? = null
    private var currentPreviewView: PreviewView? = null
    private var boundLifecycleOwner: LifecycleOwner? = null
    private var activeLensIsFront: Boolean? = null
    private var minFocusDistance: Float = 0f
    private var isCameraError = false

    @Volatile
    private var currentConfig: StreamConfig = StreamConfig()

    @Volatile
    private var isStreamingFrames: Boolean = false

    @Volatile
    private var includeStreamUseCase: Boolean = true

    @Volatile
    private var lastFrameEmitNs: Long = 0L

    private fun runOnMain(block: () -> Unit) {
        if (isReleased.get()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post {
                if (!isReleased.get()) block()
            }
        }
    }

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
        } else {
            analysisExecutor.execute { h264Encoder.stop() }
        }
    }

    fun requestKeyFrame() {
        analysisExecutor.execute { h264Encoder.requestKeyFrame() }
    }

    fun isBound(): Boolean = activeCamera != null && previewUseCase != null && !isCameraError

    fun bind(
        lifecycleOwner: LifecycleOwner,
        config: StreamConfig,
        withAnalysis: Boolean = true,
        forceRebind: Boolean = false
    ) {
        runOnMain {
            val modeChanged = includeStreamUseCase != withAnalysis
            includeStreamUseCase = withAnalysis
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
                old.codec != newConfig.codec ||
                old.whiteBalance != newConfig.whiteBalance ||
                old.exposureLocked != newConfig.exposureLocked

            val provider = cameraProvider
            val owner = boundLifecycleOwner
            if (needsRebind && provider != null && owner != null) {
                analysisExecutor.execute { h264Encoder.stop() }
                rebindInternal(provider, owner, newConfig)
                return@runOnMain
            }

            if (old.qualityPreset != newConfig.qualityPreset) {
                val targetBitrate = (newConfig.resolution.h264BitrateBps * newConfig.qualityPreset.bitrateScale).toInt()
                analysisExecutor.execute { h264Encoder.setBitrate(targetBitrate) }
            }

            val camera = activeCamera ?: return@runOnMain
            if (old.torchEnabled != newConfig.torchEnabled && camera.cameraInfo.hasFlashUnit()) {
                camera.cameraControl.enableTorch(newConfig.torchEnabled)
            }
            if (old.exposureEv != newConfig.exposureEv) {
                applyExposureEv(camera, newConfig.exposureEv)
            }
            if (old.zoomRatio != newConfig.zoomRatio) {
                setZoomRatio(newConfig.zoomRatio)
            }
            if (old.focusMode != newConfig.focusMode ||
                old.manualFocusNormalized != newConfig.manualFocusNormalized ||
                old.focusLocked != newConfig.focusLocked
            ) {
                applyFocusMode(camera, newConfig)
            }
        }
    }

    fun setZoomRatio(ratio: Float) {
        runOnMain {
            val camera = activeCamera ?: return@runOnMain
            val zState = camera.cameraInfo.zoomState.value
            val minZ = zState?.minZoomRatio ?: 1.0f
            val maxZ = zState?.maxZoomRatio ?: 4.0f
            camera.cameraControl.setZoomRatio(ratio.coerceIn(minZ, maxZ))
        }
    }

    fun tapToFocus(normX: Float, normY: Float, lockAeAf: Boolean = false) {
        runOnMain {
            val camera = activeCamera ?: return@runOnMain
            if (currentConfig.focusMode == FocusMode.MANUAL) return@runOnMain
            try {
                Camera2CameraControl.from(camera.cameraControl).clearCaptureRequestOptions()
                val factory = currentPreviewView?.meteringPointFactory ?: SurfaceOrientedMeteringPointFactory(1f, 1f)
                val point = if (currentPreviewView != null) {
                    val pv = currentPreviewView!!
                    factory.createPoint(normX.coerceIn(0f, 1f) * pv.width, normY.coerceIn(0f, 1f) * pv.height)
                } else {
                    factory.createPoint(normX.coerceIn(0f, 1f), normY.coerceIn(0f, 1f))
                }
                val flags = FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                val builder = FocusMeteringAction.Builder(point, flags)
                if (lockAeAf || currentConfig.focusLocked) {
                    builder.disableAutoCancel()
                } else {
                    builder.setAutoCancelDuration(3, TimeUnit.SECONDS)
                }
                camera.cameraControl.startFocusAndMetering(builder.build())
            } catch (e: Exception) {
                Log.w(TAG, "Tap to focus warning", e)
            }
        }
    }

    private fun applyFocusMode(camera: Camera, config: StreamConfig) {
        try {
            val c2Control = Camera2CameraControl.from(camera.cameraControl)
            when (config.focusMode) {
                FocusMode.MANUAL -> {
                    if (minFocusDistance > 0f) {
                        val distance = config.manualFocusNormalized.coerceIn(0f, 1f) * minFocusDistance
                        val opts = CaptureRequestOptions.Builder()
                            .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                            .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, distance)
                            .build()
                        c2Control.setCaptureRequestOptions(opts)
                    }
                }
                FocusMode.AUTO -> {
                    c2Control.clearCaptureRequestOptions()
                    camera.cameraControl.cancelFocusAndMetering()
                }
                FocusMode.TAP_LOCK -> {
                    c2Control.clearCaptureRequestOptions()
                    if (config.focusLocked) {
                        val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
                        val center = factory.createPoint(0.5f, 0.5f)
                        val action = FocusMeteringAction.Builder(
                            center,
                            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                        ).disableAutoCancel().build()
                        camera.cameraControl.startFocusAndMetering(action)
                    } else {
                        camera.cameraControl.cancelFocusAndMetering()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "applyFocusMode warning", e)
        }
    }

    private fun teardownUseCases(provider: ProcessCameraProvider) {
        try {
            imageAnalysisUseCase?.clearAnalyzer()
        } catch (_: Exception) {
        }
        try {
            h264PreviewUseCase?.setSurfaceProvider(null)
        } catch (_: Exception) {
        }
        try {
            previewUseCase?.setSurfaceProvider(null)
        } catch (_: Exception) {
        }
        try {
            provider.unbindAll()
        } catch (e: Exception) {
            Log.w(TAG, "unbindAll warning", e)
        }
        activeCamera = null
        previewUseCase = null
        h264PreviewUseCase = null
        imageAnalysisUseCase = null
        activeLensIsFront = null
        isCameraError = false
    }

    private fun rebindInternal(
        provider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        config: StreamConfig
    ) {
        teardownUseCases(provider)

        val selector = resolveSelector(provider, config.useFrontCamera)
        val bestFpsRange = chooseBestFpsRange(provider, selector, config.targetFps)
        val applyAwb = isAwbModeSupported(provider, selector, config.whiteBalance.awbMode)

        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    config.resolution.toLandscapeSize(),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        // 1. Local UI Viewfinder Preview
        val previewBuilder = Preview.Builder()
            .setResolutionSelector(resolutionSelector)
            .setTargetRotation(Surface.ROTATION_0)
        applyCamera2Interop(previewBuilder, config, bestFpsRange, applyAwb)
        val preview = previewBuilder.build()
        currentPreviewView?.let { preview.setSurfaceProvider(it.surfaceProvider) }

        val useCases = mutableListOf<androidx.camera.core.UseCase>(preview)
        var encoderPreview: Preview? = null
        var analysis: ImageAnalysis? = null

        if (includeStreamUseCase) {
            if (config.codec == VideoCodec.H264) {
                // Zero-copy Surface H.264 encoder fed directly by CameraX/ISP hardware
                val encBuilder = Preview.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setTargetRotation(Surface.ROTATION_90) // Landscape output stream
                applyCamera2Interop(encBuilder, config, bestFpsRange, applyAwb)
                val encPrev = encBuilder.build()
                encPrev.setSurfaceProvider(analysisExecutor) { request ->
                    val cfg = currentConfig
                    val w = request.resolution.width
                    val h = request.resolution.height
                    val bitrate = (cfg.resolution.h264BitrateBps * cfg.qualityPreset.bitrateScale).toInt()
                    val encSurface = h264Encoder.createOrReuseInputSurface(w, h, cfg.targetFps, bitrate)
                    if (encSurface != null && encSurface.isValid) {
                        request.provideSurface(encSurface, analysisExecutor) { result ->
                            h264Encoder.releaseSurfaceIfMatches(result.surface)
                        }
                    } else {
                        request.willNotProvideSurface()
                    }
                }
                encoderPreview = encPrev
                useCases.add(encPrev)
            } else {
                // Fixed-quality MJPEG fallback (verified NV21 V,U interleaving)
                val analysisBuilder = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .setTargetRotation(Surface.ROTATION_0)
                applyCamera2Interop(analysisBuilder, config, bestFpsRange, applyAwb)
                val ia = analysisBuilder.build()
                ia.setAnalyzer(analysisExecutor) { imageProxy ->
                    try {
                        if (!isStreamingFrames || !hasMjpegConsumers()) return@setAnalyzer
                        val cfg = currentConfig
                        val targetNs = 1_000_000_000L / cfg.targetFps.coerceIn(15, 60)
                        val nowNs = SystemClock.elapsedRealtimeNanos()
                        if (lastFrameEmitNs > 0L && (nowNs - lastFrameEmitNs) < (targetNs * 0.85)) return@setAnalyzer

                        val t0 = SystemClock.elapsedRealtime()
                        val jpeg = jpegConverter.convert(
                            image = imageProxy,
                            quality = cfg.qualityPreset.jpegQuality,
                            mirrorHorizontal = cfg.mirrorEnabled
                        )
                        if (jpeg != null) {
                            lastFrameEmitNs = nowNs
                            val latency = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                            onEncodedMjpeg(jpeg, latency)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "MJPEG frame warning", e)
                    } finally {
                        imageProxy.close()
                    }
                }
                analysis = ia
                useCases.add(ia)
            }
        }

        try {
            val camera = provider.bindToLifecycle(
                lifecycleOwner,
                selector,
                *useCases.toTypedArray()
            )
            activeCamera = camera
            previewUseCase = preview
            h264PreviewUseCase = encoderPreview
            imageAnalysisUseCase = analysis
            activeLensIsFront = config.useFrontCamera
            isCameraError = false

            camera.cameraInfo.cameraState.observe(lifecycleOwner) { state ->
                if (state.type == CameraState.Type.CLOSED && state.error != null) {
                    isCameraError = true
                } else if (state.type == CameraState.Type.OPEN) {
                    isCameraError = false
                }
            }

            reportCapabilitiesAndApplyControls(provider, selector, camera, config)
        } catch (e: Exception) {
            Log.e(TAG, "bindToLifecycle failed", e)
            // Fallback: bind Preview + Analysis only if dual Preview surfaces are rejected on legacy hardware
            if (encoderPreview != null) {
                try {
                    teardownUseCases(provider)
                    val fbCamera = provider.bindToLifecycle(lifecycleOwner, selector, preview, encoderPreview)
                    activeCamera = fbCamera
                    previewUseCase = preview
                    h264PreviewUseCase = encoderPreview
                    activeLensIsFront = config.useFrontCamera
                    isCameraError = false
                    reportCapabilitiesAndApplyControls(provider, selector, fbCamera, config)
                } catch (e2: Exception) {
                    Log.e(TAG, "Fallback dual-surface bind failed", e2)
                }
            }
        }
    }

    private fun resolveSelector(provider: ProcessCameraProvider, front: Boolean): CameraSelector {
        val preferred = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val fallback = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        return try {
            if (provider.hasCamera(preferred)) preferred else fallback
        } catch (_: Exception) {
            preferred
        }
    }

    private fun reportCapabilitiesAndApplyControls(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        camera: Camera,
        config: StreamConfig
    ) {
        val hasTorch = camera.cameraInfo.hasFlashUnit()
        val expState = camera.cameraInfo.exposureState
        val step = expState.exposureCompensationStep.toFloat().let { if (it <= 0f) 0.1f else it }
        val range = expState.exposureCompensationRange

        val zState = camera.cameraInfo.zoomState.value
        val minZ = zState?.minZoomRatio ?: 1.0f
        val maxZ = zState?.maxZoomRatio ?: 4.0f

        var minFocus = 0f
        val supportedRes = mutableSetOf(StreamResolution.HD_720, StreamResolution.FHD_1080)
        try {
            val info = selector.filter(provider.availableCameraInfos).firstOrNull()
            if (info != null) {
                val c2Info = Camera2CameraInfo.from(info)
                minFocus = c2Info.getCameraCharacteristic(
                    CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE
                ) ?: 0f
                val streamMap = c2Info.getCameraCharacteristic(
                    CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
                )
                val sizes = streamMap?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
                for (res in StreamResolution.entries) {
                    if (sizes.any { it.width >= res.width && it.height >= res.height }) {
                        supportedRes.add(res)
                    }
                }
            }
        } catch (_: Exception) {
        }

        minFocusDistance = minFocus
        onCapabilitiesChanged(
            CameraHardwareCapabilities(
                hasTorch = hasTorch,
                exposureRange = ExposureRangeInfo(range.lower * step, range.upper * step, step),
                minFocusDistance = minFocus,
                minZoomRatio = minZ,
                maxZoomRatio = maxZ,
                supportedResolutions = supportedRes
            )
        )

        if (hasTorch) camera.cameraControl.enableTorch(config.torchEnabled)
        applyExposureEv(camera, config.exposureEv)
        camera.cameraControl.setZoomRatio(config.zoomRatio.coerceIn(minZ, maxZ))
        applyFocusMode(camera, config)
    }

    private fun applyCamera2Interop(builder: Any, config: StreamConfig, fpsRange: Range<Int>?, applyAwb: Boolean) {
        when (builder) {
            is Preview.Builder -> {
                val ext = Camera2Interop.Extender(builder)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                ext.setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                ext.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                if (applyAwb) ext.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, config.whiteBalance.awbMode)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, config.exposureLocked)
                if (fpsRange != null) ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
            }
            is ImageAnalysis.Builder -> {
                val ext = Camera2Interop.Extender(builder)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                ext.setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                ext.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                if (applyAwb) ext.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, config.whiteBalance.awbMode)
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, config.exposureLocked)
                if (fpsRange != null) ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
            }
        }
    }

    private fun isAwbModeSupported(provider: ProcessCameraProvider, selector: CameraSelector, awbMode: Int): Boolean {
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

    private fun chooseBestFpsRange(provider: ProcessCameraProvider, selector: CameraSelector, desiredFps: Int): Range<Int>? {
        return try {
            val info = selector.filter(provider.availableCameraInfos).firstOrNull() ?: return null
            val c2Info = Camera2CameraInfo.from(info)
            val streamMap = c2Info.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val targetSize = currentConfig.resolution.toLandscapeSize()
            val minDurNs = streamMap?.getOutputMinFrameDuration(ImageFormat.PRIVATE, targetSize) ?: 0L
            if (minDurNs > 0L) {
                Log.i(TAG, "Output minFrameDuration for ${targetSize.width}x${targetSize.height}: ${minDurNs / 1_000_000.0} ms (~${(1_000_000_000.0 / minDurNs).toInt()} max FPS)")
            }
            val ranges = c2Info.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
            ) ?: return null
            Log.i(TAG, "AE FPS ranges: ${ranges.joinToString()} (wanted $desiredFps)")
            // Strictly prefer exact fixed range (e.g. [60, 60]), then highest range ending in 60 (e.g. [30, 60])
            ranges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
                ?: ranges.filter { it.upper == desiredFps }.maxByOrNull { it.lower }
                ?: ranges.filter { it.upper >= desiredFps }.maxByOrNull { it.upper * 100 + it.lower }
                ?: ranges.filter { it.upper >= 30 }.maxByOrNull { it.lower }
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
        val clamped = (targetEv / step).roundToInt().coerceIn(
            state.exposureCompensationRange.lower,
            state.exposureCompensationRange.upper
        )
        camera.cameraControl.setExposureCompensationIndex(clamped)
    }

    fun unbind() {
        analysisExecutor.execute { h264Encoder.stop() }
        runOnMain {
            val provider = cameraProvider ?: return@runOnMain
            teardownUseCases(provider)
        }
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        analysisExecutor.execute { h264Encoder.stop() }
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
