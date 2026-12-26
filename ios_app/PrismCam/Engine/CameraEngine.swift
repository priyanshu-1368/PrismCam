import Foundation
import AVFoundation
import UIKit

struct CameraHardwareInfo {
    let availableLenses: [CameraLensInfo]
    let hasTorch: Bool
    let supportsManualFocus: Bool
    let minZoomRatio: Float
    let maxZoomRatio: Float
    let minExposureEv: Float
    let maxExposureEv: Float
    let maxSupportedFps: Int
    let hdrSupported: Bool
    let hdrNote: String
}

/// Native AVFoundation capture engine delivering validated landscape high-FPS frames
/// (720p / 1080p exact / 1440p / 4K / even Custom) with non-interfering live Pro controls.
final class CameraEngine: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    let session = AVCaptureSession()
    private let sessionQueue = DispatchQueue(label: "com.prismcam.ios.camera", qos: .userInteractive)
    private let videoOutputQueue = DispatchQueue(label: "com.prismcam.ios.videoOutput", qos: .userInteractive)
    private let videoOutput = AVCaptureVideoDataOutput()

    private var activeDevice: AVCaptureDevice?
    private var activeInput: AVCaptureDeviceInput?
    private var currentConfig: StreamConfig = StreamConfig()
    private var isStreamingFrames = false
    private var isRunning = false
    private var restoreAFWorkItem: DispatchWorkItem?

    var onSampleBuffer: ((CMSampleBuffer, Int, Int, Int) -> Void)?
    var onCapabilitiesChanged: ((CameraHardwareInfo) -> Void)?

    private(set) var activeWidth: Int = 1920
    private(set) var activeHeight: Int = 1080
    private(set) var activeFps: Int = 60

    private lazy var cachedLenses: [CameraLensInfo] = discoverLenses()

    override init() {
        super.init()
        videoOutput.alwaysDiscardsLateVideoFrames = true
        videoOutput.videoSettings = [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        ]
        videoOutput.setSampleBufferDelegate(self, queue: videoOutputQueue)
    }

    func probeCapabilities(config: StreamConfig) {
        sessionQueue.async { [weak self] in
            guard let self = self else { return }
            self.currentConfig = config
            let dev = self.resolveDevice(selection: config.selectedCameraId, preferFront: config.useFrontCamera)
            self.emitCapabilities(for: dev, config: config)
        }
    }

    func start(config: StreamConfig, streaming: Bool) {
        sessionQueue.async { [weak self] in
            guard let self = self else { return }
            self.currentConfig = config
            self.isStreamingFrames = streaming
            self.configureSessionLocked(config: config)
            if !self.session.isRunning {
                self.session.startRunning()
                self.isRunning = true
            }
            self.applyLiveControlsLocked(config: config)
        }
    }

    func setStreamingEnabled(_ enabled: Bool) {
        isStreamingFrames = enabled
    }

    func stop() {
        sessionQueue.async { [weak self] in
            guard let self = self else { return }
            self.isStreamingFrames = false
            self.restoreAFWorkItem?.cancel()
            if self.session.isRunning {
                self.session.stopRunning()
            }
            self.isRunning = false
        }
    }

    func updateConfig(_ config: StreamConfig, forceReconfigure: Bool = false) {
        sessionQueue.async { [weak self] in
            guard let self = self else { return }
            let old = self.currentConfig
            self.currentConfig = config
            guard self.session.isRunning || forceReconfigure else {
                let dev = self.resolveDevice(selection: config.selectedCameraId, preferFront: config.useFrontCamera)
                self.emitCapabilities(for: dev, config: config)
                return
            }

            let needReconfig = forceReconfigure ||
                old.selectedCameraId != config.selectedCameraId ||
                old.useFrontCamera != config.useFrontCamera ||
                old.activeWidth != config.activeWidth ||
                old.activeHeight != config.activeHeight ||
                old.targetFps != config.targetFps ||
                old.hdrEnabled != config.hdrEnabled ||
                old.rotate90Enabled != config.rotate90Enabled ||
                old.mirrorEnabled != config.mirrorEnabled

            if needReconfig {
                self.configureSessionLocked(config: config)
            }
            self.applyLiveControlsLocked(config: config)
        }
    }

    func setZoomRatio(_ ratio: Float) {
        sessionQueue.async { [weak self] in
            guard let self = self, let dev = self.activeDevice else { return }
            let minZ = Float(dev.minAvailableVideoZoomFactor)
            let maxZ = min(Float(dev.activeFormat.videoMaxZoomFactor), 10.0)
            let clamped = min(max(ratio, minZ), maxZ)
            self.currentConfig.zoomRatio = clamped
            do {
                try dev.lockForConfiguration()
                dev.videoZoomFactor = CGFloat(clamped)
                dev.unlockForConfiguration()
            } catch {}
        }
    }

    func setExposureEv(_ ev: Float) {
        sessionQueue.async { [weak self] in
            guard let self = self, let dev = self.activeDevice else { return }
            let clamped = min(max(ev, dev.minExposureTargetBias), dev.maxExposureTargetBias)
            self.currentConfig.exposureEv = clamped
            do {
                try dev.lockForConfiguration()
                dev.setExposureTargetBias(clamped, completionHandler: nil)
                dev.unlockForConfiguration()
            } catch {}
        }
    }

    func tapToFocus(devicePoint: CGPoint, lockAeAf: Bool) {
        sessionQueue.async { [weak self] in
            guard let self = self, let dev = self.activeDevice else { return }
            if self.currentConfig.focusMode == .manual { return }
            self.restoreAFWorkItem?.cancel()
            do {
                try dev.lockForConfiguration()
                if dev.isFocusPointOfInterestSupported && dev.isFocusModeSupported(.autoFocus) {
                    dev.focusPointOfInterest = devicePoint
                    dev.focusMode = .autoFocus
                }
                if dev.isExposurePointOfInterestSupported && dev.isExposureModeSupported(.autoExpose) {
                    dev.exposurePointOfInterest = devicePoint
                    dev.exposureMode = .autoExpose
                }
                // Preserve live zoom factor!
                let z = CGFloat(min(max(self.currentConfig.zoomRatio, Float(dev.minAvailableVideoZoomFactor)), min(Float(dev.activeFormat.videoMaxZoomFactor), 10.0)))
                dev.videoZoomFactor = z
                dev.unlockForConfiguration()
            } catch {}

            if !lockAeAf {
                let item = DispatchWorkItem { [weak self] in
                    self?.sessionQueue.async {
                        guard let self = self, let dev = self.activeDevice, self.currentConfig.focusMode != .manual else { return }
                        do {
                            try dev.lockForConfiguration()
                            if dev.isFocusModeSupported(.continuousAutoFocus) {
                                dev.focusMode = .continuousAutoFocus
                            }
                            if dev.isExposureModeSupported(.continuousAutoExposure) {
                                dev.exposureMode = .continuousAutoExposure
                            }
                            dev.unlockForConfiguration()
                        } catch {}
                    }
                }
                self.restoreAFWorkItem = item
                DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + 3.0, execute: item)
            }
        }
    }

    private func discoverLenses() -> [CameraLensInfo] {
        var types: [AVCaptureDevice.DeviceType] = [
            .builtInWideAngleCamera,
            .builtInUltraWideCamera,
            .builtInTelephotoCamera
        ]
        if #available(iOS 17.0, *) {
            types.append(.external)
        }
        let discovery = AVCaptureDevice.DiscoverySession(deviceTypes: types, mediaType: .video, position: .unspecified)
        return discovery.devices.map { dev in
            let facing: String = {
                switch dev.position {
                case .front: return "front"
                case .back: return "back"
                default: return "external"
                }
            }()
            let role: String = {
                if #available(iOS 17.0, *), dev.deviceType == .external {
                    return "External"
                }
                switch dev.deviceType {
                case .builtInUltraWideCamera: return "Ultrawide"
                case .builtInTelephotoCamera: return "Telephoto"
                default: return facing == "front" ? "Front" : "Main Wide"
                }
            }()
            let hlg = dev.formats.contains { fmt in
                fmt.supportedColorSpaces.contains(.HLG_BT2020)
            }
            return CameraLensInfo(
                id: dev.uniqueID,
                displayName: facing == "back" ? "Back \(role)" : role,
                facing: facing,
                focalLengthLabel: facing.capitalized,
                supportsHLG10: hlg
            )
        }
    }

    private func resolveDevice(selection: String, preferFront: Bool) -> AVCaptureDevice? {
        if selection != "back" && selection != "front",
           let exact = AVCaptureDevice(uniqueID: selection) {
            return exact
        }
        let pos: AVCaptureDevice.Position = preferFront ? .front : .back
        return AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: pos)
            ?? AVCaptureDevice.default(for: .video)
    }

    private func configureSessionLocked(config: StreamConfig) {
        guard let device = resolveDevice(selection: config.selectedCameraId, preferFront: config.useFrontCamera) else {
            WireDiagnostics.shared.log("CAM", "No compatible AVCaptureDevice found")
            return
        }

        let reqW = config.activeWidth
        let reqH = config.activeHeight
        let reqFps = Double(min(max(config.targetFps, 15), 240))
        let chosen = selectBestFormat(for: device, width: reqW, height: reqH, targetFps: reqFps, preferHdr: config.hdrEnabled && config.codec == .hevc)

        session.beginConfiguration()
        session.sessionPreset = .inputPriority

        if let existing = activeInput {
            session.removeInput(existing)
            activeInput = nil
        }

        do {
            let input = try AVCaptureDeviceInput(device: device)
            if session.canAddInput(input) {
                session.addInput(input)
                activeInput = input
                activeDevice = device
            }
        } catch {
            WireDiagnostics.shared.log("CAM", "Failed to create AVCaptureDeviceInput: \(error.localizedDescription)")
            session.commitConfiguration()
            return
        }

        if !session.outputs.contains(videoOutput) {
            if session.canAddOutput(videoOutput) {
                session.addOutput(videoOutput)
            }
        }

        var finalW = reqW
        var finalH = reqH
        var finalFps = Int(reqFps)

        if let match = chosen {
            do {
                try device.lockForConfiguration()
                device.activeFormat = match.format
                let dims = CMVideoFormatDescriptionGetDimensions(match.format.formatDescription)
                finalW = StreamResolution.alignToEven(Int(dims.width), min: 320, max: 3840)
                finalH = StreamResolution.alignToEven(Int(dims.height), min: 240, max: 2160)
                finalFps = match.fps
                let frameDur = CMTime(value: 1, timescale: CMTimeScale(max(finalFps, 15)))
                device.activeVideoMinFrameDuration = frameDur
                device.activeVideoMaxFrameDuration = frameDur

                if match.isHdr && device.activeFormat.supportedColorSpaces.contains(.HLG_BT2020) {
                    session.automaticallyConfiguresCaptureDeviceForWideColor = false
                    device.activeColorSpace = .HLG_BT2020
                } else {
                    session.automaticallyConfiguresCaptureDeviceForWideColor = true
                }
                device.unlockForConfiguration()
            } catch {
                WireDiagnostics.shared.log("CAM", "lockForConfiguration warning: \(error.localizedDescription)")
            }
        }

        if let conn = videoOutput.connection(with: .video) {
            if conn.isVideoStabilizationSupported {
                conn.preferredVideoStabilizationMode = .off
            }
            if conn.isVideoMirroringSupported {
                conn.automaticallyAdjustsVideoMirroring = false
                conn.isVideoMirrored = config.mirrorEnabled
            }
            if #available(iOS 17.0, *) {
                let angle: CGFloat = config.rotate90Enabled ? 90 : 0
                if conn.isVideoRotationAngleSupported(angle) {
                    conn.videoRotationAngle = angle
                }
            } else {
                if conn.isVideoOrientationSupported {
                    conn.videoOrientation = config.rotate90Enabled ? .portrait : .landscapeRight
                }
            }
        }

        session.commitConfiguration()

        activeWidth = finalW
        activeHeight = finalH
        activeFps = finalFps
        WireDiagnostics.shared.log("SIZE", "req=\(reqW)×\(reqH)@\(Int(reqFps)) -> av=\(finalW)×\(finalH)@\(finalFps) (\(device.localizedName))")
        emitCapabilities(for: device, config: config)
    }

    private struct FormatMatch {
        let format: AVCaptureDevice.Format
        let fps: Int
        let isHdr: Bool
    }

    private func selectBestFormat(
        for device: AVCaptureDevice,
        width: Int,
        height: Int,
        targetFps: Double,
        preferHdr: Bool
    ) -> FormatMatch? {
        let candidates = device.formats.filter { fmt in
            let subType = CMFormatDescriptionGetMediaSubType(fmt.formatDescription)
            return subType == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange ||
                subType == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange ||
                subType == kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
        }
        guard !candidates.isEmpty else { return nil }

        let targetAspect = Double(max(width, height)) / Double(max(min(width, height), 1))
        let targetArea = Int64(width) * Int64(height)

        var best: (FormatMatch, Int, Double, Int64)?

        for fmt in candidates {
            let dims = CMVideoFormatDescriptionGetDimensions(fmt.formatDescription)
            let fw = Int(max(dims.width, dims.height))
            let fh = Int(min(dims.width, dims.height))
            let maxRate = fmt.videoSupportedFrameRateRanges.map(\.maxFrameRate).max() ?? 30
            if maxRate + 0.5 < min(targetFps, 30) { continue }

            let supportsTarget = maxRate + 0.5 >= targetFps
            let chosenFps = supportsTarget ? Int(targetFps) : Int(maxRate.rounded())
            let isHdrFmt = fmt.supportedColorSpaces.contains(.HLG_BT2020) &&
                CMFormatDescriptionGetMediaSubType(fmt.formatDescription) == kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
            if preferHdr && !isHdrFmt { continue }

            let aspectDiff = abs(Double(fw) / Double(max(fh, 1)) - targetAspect)
            let areaDiff = abs(Int64(fw) * Int64(fh) - targetArea)
            let exactPenalty = (fw == width && fh == height && supportsTarget) ? 0 : (supportsTarget ? 1 : 2)
            let scoreTuple = (exactPenalty, aspectDiff, areaDiff)

            if let cur = best {
                if scoreTuple < (cur.1, cur.2, cur.3) {
                    best = (FormatMatch(format: fmt, fps: chosenFps, isHdr: isHdrFmt && preferHdr), scoreTuple.0, scoreTuple.1, scoreTuple.2)
                }
            } else {
                best = (FormatMatch(format: fmt, fps: chosenFps, isHdr: isHdrFmt && preferHdr), scoreTuple.0, scoreTuple.1, scoreTuple.2)
            }
        }

        if best == nil && preferHdr {
            return selectBestFormat(for: device, width: width, height: height, targetFps: targetFps, preferHdr: false)
        }
        return best?.0
    }

    private func applyLiveControlsLocked(config: StreamConfig) {
        guard let dev = activeDevice else { return }
        do {
            try dev.lockForConfiguration()

            let minZ = Float(dev.minAvailableVideoZoomFactor)
            let maxZ = min(Float(dev.activeFormat.videoMaxZoomFactor), 10.0)
            dev.videoZoomFactor = CGFloat(min(max(config.zoomRatio, minZ), maxZ))

            let clampedEv = min(max(config.exposureEv, dev.minExposureTargetBias), dev.maxExposureTargetBias)
            dev.setExposureTargetBias(clampedEv, completionHandler: nil)

            if dev.hasTorch && dev.isTorchModeSupported(.on) && dev.position != .front {
                if config.torchEnabled {
                    try? dev.setTorchModeOn(level: AVCaptureDevice.maxAvailableTorchLevel)
                } else {
                    dev.torchMode = .off
                }
            }

            if config.focusMode == .manual && dev.isLockingFocusWithCustomLensPositionSupported {
                dev.setFocusModeLocked(lensPosition: min(max(config.manualFocusNormalized, 0), 1), completionHandler: nil)
            } else if config.focusMode == .auto && dev.isFocusModeSupported(.continuousAutoFocus) {
                dev.focusMode = .continuousAutoFocus
            }

            if config.whiteBalance == .auto {
                if dev.isWhiteBalanceModeSupported(.continuousAutoWhiteBalance) {
                    dev.whiteBalanceMode = .continuousAutoWhiteBalance
                }
            } else if dev.isLockingWhiteBalanceWithCustomDeviceGainsSupported {
                let temp = AVCaptureDevice.WhiteBalanceTemperatureAndTintValues(temperature: config.whiteBalance.kelvin, tint: 0)
                var gains = dev.deviceWhiteBalanceGains(for: temp)
                let maxGain = dev.maxWhiteBalanceGain
                gains.redGain = min(max(gains.redGain, 1.0), maxGain)
                gains.greenGain = min(max(gains.greenGain, 1.0), maxGain)
                gains.blueGain = min(max(gains.blueGain, 1.0), maxGain)
                dev.setWhiteBalanceModeLocked(with: gains, completionHandler: nil)
            }

            dev.unlockForConfiguration()
        } catch {}

        if let conn = videoOutput.connection(with: .video), conn.isVideoMirroringSupported {
            conn.automaticallyAdjustsVideoMirroring = false
            conn.isVideoMirrored = config.mirrorEnabled
        }
    }

    private func emitCapabilities(for device: AVCaptureDevice?, config: StreamConfig) {
        let minZ = Float(device?.minAvailableVideoZoomFactor ?? 1.0)
        let maxZ = min(Float(device?.activeFormat.videoMaxZoomFactor ?? 6.0), 10.0)
        let minEv = device?.minExposureTargetBias ?? -2.0
        let maxEv = device?.maxExposureTargetBias ?? 2.0
        let maxFps: Int = {
            guard let dev = device else { return 60 }
            let targetW = config.activeWidth
            let targetH = config.activeHeight
            let matching = dev.formats.filter { fmt in
                let d = CMVideoFormatDescriptionGetDimensions(fmt.formatDescription)
                return Int(max(d.width, d.height)) >= targetW && Int(min(d.width, d.height)) >= targetH
            }
            let rate = (matching.isEmpty ? dev.formats : matching)
                .flatMap(\.videoSupportedFrameRateRanges)
                .map(\.maxFrameRate)
                .max() ?? 60
            return Int(rate.rounded())
        }()
        let hdrOk = device?.formats.contains(where: { $0.supportedColorSpaces.contains(.HLG_BT2020) }) ?? false
        let hdrNote = hdrOk ? "HLG10 10-bit ready (HEVC)" : "Selected lens lacks HLG10 HDR"

        let info = CameraHardwareInfo(
            availableLenses: cachedLenses,
            hasTorch: device?.hasTorch == true && device?.position != .front,
            supportsManualFocus: device?.isLockingFocusWithCustomLensPositionSupported == true,
            minZoomRatio: minZ,
            maxZoomRatio: maxZ,
            minExposureEv: max(minEv, -3.0),
            maxExposureEv: min(maxEv, 3.0),
            maxSupportedFps: max(maxFps, 30),
            hdrSupported: hdrOk,
            hdrNote: hdrNote
        )

        let report = """
        Lens: \(device?.localizedName ?? "Default") • Max FPS @ \(config.activeWidth)×\(config.activeHeight): \(info.maxSupportedFps)
        Zoom: \(String(format: "%.2f", minZ))x–\(String(format: "%.2f", maxZ))x • EV: \(String(format: "%.1f", info.minExposureEv))..\(String(format: "%.1f", info.maxExposureEv))
        HEVC=true • HLG10 HDR=\(hdrOk) • ManualFocus=\(info.supportsManualFocus)
        """
        WireDiagnostics.shared.setHardwareReport(report)
        DispatchQueue.main.async { [weak self] in
            self?.onCapabilitiesChanged?(info)
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard isStreamingFrames else { return }
        onSampleBuffer?(sampleBuffer, activeWidth, activeHeight, activeFps)
    }
}
