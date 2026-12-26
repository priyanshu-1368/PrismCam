import Foundation
import AVFoundation
import UIKit
import Combine

/// Single-source-of-truth ObservableObject coordinating AVFoundation, VideoToolbox, AudioEngine,
/// DroidCamServer (Wi-Fi + USB usbmuxd), Bonjour, and PIN-secured WebControlServer.
final class PrismCamController: ObservableObject {
    @Published var config: StreamConfig
    @Published var telemetry: StreamTelemetry
    @Published var showSettings: Bool = false
    @Published var showViewfinder: Bool = false
    @Published var hasCameraPermission: Bool = false

    let cameraEngine = CameraEngine()
    private let videoEncoder = HardwareVideoEncoder()
    private let audioEngine = AudioEngine()
    private let droidCamServer: DroidCamServer
    private let webServer = WebControlServer()
    private let bonjour = BonjourPublisher()
    private let batteryMonitor = BatteryMonitor()

    private var telemetryTimer: Timer?
    private var idleStopWorkItem: DispatchWorkItem?
    private var webPin: String
    private var clientCodecOverride: VideoCodec?
    private var clientWidthOverride: Int?
    private var clientHeightOverride: Int?
    private var clientFpsOverride: Int?

    init() {
        signal(SIGPIPE, SIG_IGN)
        let savedTheme = ThemePreferences.loadTheme()
        let pin = WebAuthPreferences.getOrCreatePin()
        self.webPin = pin
        self.config = StreamConfig(theme: savedTheme)
        self.telemetry = StreamTelemetry(
            deviceModel: BatteryMonitor.deviceModelName,
            webPin: pin,
            localIp: NetworkUtils.getLocalIPv4()
        )
        self.droidCamServer = DroidCamServer(port: 4747)
        self.hasCameraPermission = AVCaptureDevice.authorizationStatus(for: .video) == .authorized

        wireCallbacks()
        refreshBatteryAndIp()
        cameraEngine.probeCapabilities(config: config)
        syncServerMeta()

        // Start DroidCam listener (Wi-Fi + USB usbmuxd) + keep-awake guard
        droidCamServer.start()
        if config.mdnsEnabled {
            bonjour.start(port: config.port)
        }
        updateIdleTimer()

        // Web Control Server is STRICTLY OFF by default on fresh install!
        if config.webControlEnabled {
            webServer.start(port: config.webControlPort, localhostOnly: config.webLocalhostOnly)
            telemetry.isWebServerRunning = true
        }

        startTelemetryTimer()
        WireDiagnostics.shared.log("APP", "PrismCam iOS v1.0 ready (DroidCam :\(config.port), Web OFF, Theme=\(savedTheme.displayName))")
    }

    deinit {
        telemetryTimer?.invalidate()
        droidCamServer.stop(markPaused: false)
        webServer.stop()
        bonjour.stop()
        audioEngine.stop()
        videoEncoder.stop()
        cameraEngine.stop()
    }

    private func wireCallbacks() {
        videoEncoder.onEncodedChunk = { [weak self] data, isKey, latencyMs, gen, cfgBytes in
            self?.droidCamServer.publishVideo(
                data: data,
                isKeyFrame: isKey,
                latencyMs: latencyMs,
                configGen: gen,
                configBytes: cfgBytes
            )
        }

        audioEngine.onEncodedAudio = { [weak self] data in
            self?.droidCamServer.publishAudio(data: data)
        }

        cameraEngine.onSampleBuffer = { [weak self] sampleBuf, w, h, fps in
            guard let self = self else { return }
            let activeCodec = self.clientCodecOverride ?? self.config.codec
            let bitrate = self.config.effectiveBitrateBps(width: w, height: h, fps: fps)
            self.videoEncoder.encode(
                sampleBuffer: sampleBuf,
                codec: activeCodec,
                width: w,
                height: h,
                fps: fps,
                bitrateBps: bitrate,
                jpegQuality: self.config.jpegQuality,
                requestHdr: self.config.hdrEnabled && activeCodec == .hevc
            )
        }

        cameraEngine.onCapabilitiesChanged = { [weak self] info in
            guard let self = self else { return }
            self.telemetry.availableLenses = info.availableLenses
            self.telemetry.hasTorch = info.hasTorch
            self.telemetry.supportsManualFocus = info.supportsManualFocus
            self.telemetry.minZoomRatio = info.minZoomRatio
            self.telemetry.maxZoomRatio = info.maxZoomRatio
            self.telemetry.minExposureEv = info.minExposureEv
            self.telemetry.maxExposureEv = info.maxExposureEv
            self.telemetry.maxSupportedFps = info.maxSupportedFps
            self.telemetry.hdrSupported = info.hdrSupported
            self.telemetry.hdrStatusNote = info.hdrNote
            self.syncServerMeta()
        }

        droidCamServer.getCodecConfig = { [weak self] in
            guard let self = self else { return (nil, 0) }
            return (self.videoEncoder.codecConfig, self.videoEncoder.currentConfigGen)
        }

        droidCamServer.getAudioConfig = { [weak self] in
            self?.audioEngine.audioConfig ?? Data([0x12, 0x08])
        }

        droidCamServer.onRequestKeyFrame = { [weak self] in
            self?.videoEncoder.requestKeyFrame()
        }

        droidCamServer.onStreamHint = { [weak self] codec, w, h, fps in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.clientCodecOverride = codec
                if let w = w, let h = h {
                    self.clientWidthOverride = w
                    self.clientHeightOverride = h
                }
                if let fps = fps {
                    self.clientFpsOverride = fps
                }
            }
        }

        droidCamServer.onClientCountChanged = { [weak self] videoCount, audioCount, codecHint in
            DispatchQueue.main.async {
                self?.handleClientsChanged(videoCount: videoCount, audioCount: audioCount, codecHint: codecHint)
            }
        }

        droidCamServer.onMetrics = { [weak self] m in
            guard let self = self else { return }
            self.telemetry.isServerRunning = m.isRunning
            self.telemetry.isServerPaused = m.isPaused
            self.telemetry.connectedClients = m.connectedClients
            self.telemetry.droidCamClients = m.droidCamClients
            self.telemetry.audioClients = m.audioClients
            self.telemetry.lastClientIp = m.lastClientIp
            self.telemetry.activeFps = m.connectedClients > 0 ? m.servedFps : 0
            self.telemetry.bitrateMbps = m.connectedClients > 0 ? m.bitrateMbps : 0
            self.telemetry.latencyMs = m.connectedClients > 0 ? m.latencyMs : 0
            self.telemetry.isStreaming = m.connectedClients > 0
            if m.isPaused {
                self.telemetry.statusMessage = "PAUSED"
            } else if m.connectedClients > 0 {
                self.telemetry.statusMessage = "LIVE"
            } else if self.showViewfinder {
                self.telemetry.statusMessage = "PREVIEW"
            } else {
                self.telemetry.statusMessage = "WAITING"
            }
            self.updateIdleTimer()
        }

        droidCamServer.onRemoteControl = { [weak self] action, value in
            guard let self = self else { return false }
            return self.handleRemoteControl(action: action, value: value).0
        }

        webServer.getPin = { [weak self] in self?.webPin ?? "" }
        webServer.getThemeName = { [weak self] in self?.config.theme.displayName ?? "Prism Lime" }
        webServer.getStateJson = { [weak self] in self?.buildWebStateJson() ?? "{}" }
        webServer.onControl = { [weak self] action, value in
            self?.handleRemoteControl(action: action, value: value) ?? (false, "Unavailable")
        }
        webServer.onSessionsChanged = { [weak self] count in
            self?.telemetry.webActiveSessions = count
        }
    }

    // MARK: - Permissions

    func requestPermissions() {
        AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
            DispatchQueue.main.async {
                self?.hasCameraPermission = granted
                if granted, let cfg = self?.config {
                    self?.cameraEngine.probeCapabilities(config: cfg)
                }
            }
        }
        AVCaptureDevice.requestAccess(for: .audio) { _ in }
    }

    // MARK: - Headless Stream Lifecycle & End Live / Pause

    private func handleClientsChanged(videoCount: Int, audioCount: Int, codecHint: VideoCodec?) {
        if telemetry.isServerPaused { return }
        if videoCount > 0 {
            idleStopWorkItem?.cancel()
            idleStopWorkItem = nil
            let effectiveCodec = codecHint ?? clientCodecOverride ?? config.codec
            telemetry.activeCodec = effectiveCodec
            var effectiveCfg = config
            if let cw = clientWidthOverride, let ch = clientHeightOverride {
                effectiveCfg.useCustomResolution = true
                effectiveCfg.customWidth = cw
                effectiveCfg.customHeight = ch
            }
            if let cf = clientFpsOverride {
                effectiveCfg.targetFps = min(cf, max(telemetry.maxSupportedFps, 30))
            }
            guard hasCameraPermission else {
                telemetry.statusMessage = "NO CAMERA PERMISSION"
                return
            }
            cameraEngine.setStreamingEnabled(true)
            cameraEngine.start(config: effectiveCfg, streaming: true)
            if audioCount > 0 && !config.micMuted {
                audioEngine.start()
            } else {
                audioEngine.stop()
            }
            telemetry.isCameraActive = true
            telemetry.isStreaming = true
            telemetry.isHdrActive = videoEncoder.isHdrActive
            updateIdleTimer()
        } else {
            idleStopWorkItem?.cancel()
            let item = DispatchWorkItem { [weak self] in
                guard let self = self, !self.droidCamServer.hasActiveVideoClients() else { return }
                self.clientCodecOverride = nil
                self.clientWidthOverride = nil
                self.clientHeightOverride = nil
                self.clientFpsOverride = nil
                self.audioEngine.stop()
                self.videoEncoder.stop()
                self.cameraEngine.setStreamingEnabled(false)
                if !self.showViewfinder {
                    self.cameraEngine.stop()
                    self.telemetry.isCameraActive = false
                }
                self.telemetry.isHdrActive = false
                self.updateIdleTimer()
                WireDiagnostics.shared.log("SVC", "Idle 1.5s — stopped encoder cleanly")
            }
            idleStopWorkItem = item
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.5, execute: item)
        }
        syncServerMeta()
    }

    func openViewfinder() {
        guard hasCameraPermission else {
            requestPermissions()
            return
        }
        showViewfinder = true
        if !droidCamServer.hasActiveVideoClients() {
            cameraEngine.start(config: config, streaming: false)
            telemetry.isCameraActive = true
        }
        updateIdleTimer()
    }

    func closeViewfinder() {
        config.oledSaverEnabled = false
        showViewfinder = false
        if !droidCamServer.hasActiveVideoClients() {
            cameraEngine.stop()
            telemetry.isCameraActive = false
        }
        updateIdleTimer()
    }

    /// Phone-side End Live: closes sockets, releases camera + encoder, pauses server to block auto-reconnect.
    func endLiveAndPause() {
        idleStopWorkItem?.cancel()
        idleStopWorkItem = nil
        clientCodecOverride = nil
        clientWidthOverride = nil
        clientHeightOverride = nil
        clientFpsOverride = nil
        config.oledSaverEnabled = false
        showViewfinder = false

        bonjour.stop()
        droidCamServer.stop(markPaused: true)
        audioEngine.stop()
        cameraEngine.stop()
        videoEncoder.stop()

        telemetry.isStreaming = false
        telemetry.isCameraActive = false
        telemetry.isServerRunning = false
        telemetry.isServerPaused = true
        telemetry.isHdrActive = false
        telemetry.connectedClients = 0
        telemetry.activeFps = 0
        telemetry.bitrateMbps = 0
        telemetry.lastClientIp = nil
        telemetry.statusMessage = "PAUSED"
        updateIdleTimer()
        WireDiagnostics.shared.log("SVC", "USER ended live — sockets closed, camera released, server PAUSED")
    }

    func resumeServer() {
        droidCamServer.start()
        if config.mdnsEnabled {
            bonjour.start(port: config.port)
        }
        telemetry.isServerRunning = true
        telemetry.isServerPaused = false
        telemetry.statusMessage = "WAITING"
        updateIdleTimer()
        WireDiagnostics.shared.log("SVC", "Server resumed — listening on :\(config.port)")
    }

    // MARK: - Config Updates (Persistent Theme, Live Camera Controls, Exact Resolution)

    func setTheme(_ theme: PrismThemeId) {
        ThemePreferences.saveTheme(theme)
        config.theme = theme
        syncServerMeta()
    }

    func updateConfig(_ mutate: (inout StreamConfig) -> Void) {
        let old = config
        mutate(&config)
        let updated = config

        if old.theme != updated.theme {
            ThemePreferences.saveTheme(updated.theme)
        }
        if old.resolution != updated.resolution ||
            old.useCustomResolution != updated.useCustomResolution ||
            old.customWidth != updated.customWidth ||
            old.customHeight != updated.customHeight {
            clientWidthOverride = nil
            clientHeightOverride = nil
        }
        if old.targetFps != updated.targetFps {
            clientFpsOverride = nil
        }
        if old.codec != updated.codec {
            clientCodecOverride = nil
        }
        if old.micMuted != updated.micMuted {
            if !updated.micMuted && droidCamServer.hasActiveVideoClients() {
                audioEngine.start()
            } else {
                audioEngine.stop()
            }
        }
        if old.activeWidth != updated.activeWidth || old.activeHeight != updated.activeHeight || old.codec != updated.codec {
            videoEncoder.stop()
        }
        cameraEngine.updateConfig(updated)
        syncServerMeta()
    }

    func setZoomRatio(_ ratio: Float) {
        let clamped = min(max(ratio, telemetry.minZoomRatio), telemetry.maxZoomRatio)
        config.zoomRatio = clamped
        cameraEngine.setZoomRatio(clamped)
    }

    func setExposureEv(_ ev: Float) {
        let clamped = min(max(ev, telemetry.minExposureEv), telemetry.maxExposureEv)
        config.exposureEv = clamped
        cameraEngine.setExposureEv(clamped)
    }

    func tapToFocus(devicePoint: CGPoint, lockAeAf: Bool) {
        cameraEngine.tapToFocus(devicePoint: devicePoint, lockAeAf: lockAeAf)
    }

    func flipCamera() {
        updateConfig { cfg in
            cfg.useFrontCamera.toggle()
            cfg.selectedCameraId = cfg.useFrontCamera ? "front" : "back"
            cfg.torchEnabled = false
            cfg.zoomRatio = 1.0
        }
    }

    // MARK: - Network & Web Control Settings

    func updateDroidCamPort(_ newPort: Int) -> Bool {
        guard (1024...65535).contains(newPort), newPort != config.webControlPort else { return false }
        config.port = newPort
        droidCamServer.updatePort(newPort)
        if config.mdnsEnabled {
            bonjour.start(port: newPort)
        }
        telemetry.isServerPaused = false
        telemetry.isServerRunning = true
        syncServerMeta()
        return true
    }

    func updateMdnsEnabled(_ enabled: Bool) {
        config.mdnsEnabled = enabled
        if enabled && !telemetry.isServerPaused {
            bonjour.start(port: config.port)
        } else {
            bonjour.stop()
        }
        syncServerMeta()
    }

    func updateWebControl(enabled: Bool, port: Int, localhostOnly: Bool) -> Bool {
        guard (1024...65535).contains(port), port != config.port else { return false }
        config.webControlEnabled = enabled
        config.webControlPort = port
        config.webLocalhostOnly = localhostOnly
        if enabled {
            webServer.start(port: port, localhostOnly: localhostOnly)
            telemetry.isWebServerRunning = true
        } else {
            webServer.stop()
            telemetry.isWebServerRunning = false
            telemetry.webActiveSessions = 0
        }
        syncServerMeta()
        return true
    }

    func regenerateWebPin() {
        let fresh = WebAuthPreferences.regeneratePin()
        webPin = fresh
        telemetry.webPin = fresh
        webServer.revokeAllSessions()
    }

    func setCustomWebPin(_ pin: String) -> Bool {
        guard WebAuthPreferences.savePin(pin) else { return false }
        webPin = pin.trimmingCharacters(in: .whitespacesAndNewlines)
        telemetry.webPin = webPin
        webServer.revokeAllSessions()
        return true
    }

    func revokeWebSessions() {
        webServer.revokeAllSessions()
    }

    /// Resets every camera, video, network & audio setting back to defaults while PRESERVING the user's saved theme.
    func resetSettingsKeepTheme() {
        let preserved = ThemePreferences.loadTheme()
        idleStopWorkItem?.cancel()
        idleStopWorkItem = nil
        clientCodecOverride = nil
        clientWidthOverride = nil
        clientHeightOverride = nil
        clientFpsOverride = nil
        showViewfinder = false

        webServer.stop()
        let freshPin = WebAuthPreferences.regeneratePin()
        webPin = freshPin

        audioEngine.stop()
        cameraEngine.stop()
        videoEncoder.stop()

        let defaults = StreamConfig(theme: preserved)
        config = defaults

        droidCamServer.updatePort(defaults.port)
        if defaults.mdnsEnabled { bonjour.start(port: defaults.port) }
        cameraEngine.probeCapabilities(config: defaults)

        telemetry.isStreaming = false
        telemetry.isCameraActive = false
        telemetry.isServerRunning = true
        telemetry.isServerPaused = false
        telemetry.isWebServerRunning = false
        telemetry.webPin = freshPin
        telemetry.webActiveSessions = 0
        telemetry.activeCodec = defaults.codec
        telemetry.connectedClients = 0
        telemetry.activeFps = 0
        telemetry.bitrateMbps = 0
        telemetry.lastClientIp = nil
        telemetry.statusMessage = "WAITING"
        syncServerMeta()
        updateIdleTimer()
        WireDiagnostics.shared.log("SVC", "Settings reset (theme preserved: \(preserved.displayName), new Web PIN generated)")
    }

    // MARK: - Remote Control & JSON Telemetry Sync

    private func handleRemoteControl(action: String, value: String?) -> (Bool, String) {
        switch action {
        case "flip":
            DispatchQueue.main.async { self.flipCamera() }
            return (true, "Camera flipped")
        case "lens":
            guard let id = value else { return (false, "Missing lens ID") }
            DispatchQueue.main.async {
                let lens = self.telemetry.availableLenses.first { $0.id == id }
                self.updateConfig {
                    $0.selectedCameraId = id
                    $0.useFrontCamera = lens?.facing == "front"
                    if lens?.facing == "front" { $0.torchEnabled = false }
                }
            }
            return (true, "Lens updated")
        case "flash", "torch":
            DispatchQueue.main.async { self.updateConfig { $0.torchEnabled.toggle() } }
            return (true, "Torch toggled")
        case "mirror":
            DispatchQueue.main.async { self.updateConfig { $0.mirrorEnabled.toggle() } }
            return (true, "Mirror toggled")
        case "rotate":
            DispatchQueue.main.async { self.updateConfig { $0.rotate90Enabled.toggle() } }
            return (true, "Rotation toggled")
        case "oled":
            DispatchQueue.main.async { self.updateConfig { $0.oledSaverEnabled.toggle() } }
            return (true, "OLED blackout toggled")
        case "mic":
            DispatchQueue.main.async { self.updateConfig { $0.micMuted.toggle() } }
            return (true, "Microphone toggled")
        case "af":
            DispatchQueue.main.async { self.tapToFocus(devicePoint: CGPoint(x: 0.5, y: 0.5), lockAeAf: false) }
            return (true, "Auto focus triggered")
        case "zoom":
            guard let v = value, let z = Float(v) else { return (false, "Invalid zoom") }
            DispatchQueue.main.async { self.setZoomRatio(z) }
            return (true, String(format: "Zoom %.2fx", z))
        case "ev":
            guard let v = value, let ev = Float(v) else { return (false, "Invalid EV") }
            DispatchQueue.main.async { self.setExposureEv(ev) }
            return (true, String(format: "EV %.1f", ev))
        case "wb":
            let preset = WhiteBalancePreset.fromWire(value)
            DispatchQueue.main.async { self.updateConfig { $0.whiteBalance = preset } }
            return (true, "WB: \(preset.label)")
        case "manual_focus", "focus":
            guard let v = value, let d = Float(v) else { return (false, "Invalid focus") }
            DispatchQueue.main.async {
                self.updateConfig {
                    $0.focusMode = .manual
                    $0.manualFocusNormalized = min(max(d, 0), 1)
                }
            }
            return (true, "Manual focus updated")
        case "theme":
            guard let t = PrismThemeId.fromAny(value) else { return (false, "Unknown theme") }
            DispatchQueue.main.async { self.setTheme(t) }
            return (true, "Theme: \(t.displayName)")
        case "codec":
            let c = VideoCodec.fromWire(value)
            DispatchQueue.main.async {
                self.updateConfig {
                    $0.codec = c
                    if c != .hevc { $0.hdrEnabled = false }
                }
            }
            return (true, "Codec: \(c.label)")
        case "bitrate_auto":
            let auto = value?.lowercased() == "true" || value == "1"
            DispatchQueue.main.async { self.updateConfig { $0.bitrateAuto = auto } }
            return (true, auto ? "Bitrate: Auto" : "Bitrate: Manual")
        case "bitrate_mbps":
            guard let v = value, let mbps = Int(v) else { return (false, "Invalid bitrate") }
            DispatchQueue.main.async {
                self.updateConfig {
                    $0.bitrateAuto = false
                    $0.bitrateMbps = min(max(mbps, 2), 60)
                }
            }
            return (true, "Bitrate: \(mbps) Mbps")
        case "jpeg_quality":
            guard let v = value, let q = Int(v) else { return (false, "Invalid quality") }
            DispatchQueue.main.async { self.updateConfig { $0.jpegQuality = min(max(q, 50), 100) } }
            return (true, "JPEG Quality: \(q)%")
        case "hdr":
            let on = value?.lowercased() == "true" || value == "1"
            DispatchQueue.main.async { self.updateConfig { $0.hdrEnabled = on && self.telemetry.hdrSupported } }
            return (true, on ? "HLG10 HDR enabled" : "HDR disabled")
        case "resolution":
            let parts = (value?.lowercased() ?? "").split(separator: "x")
            guard parts.count == 2, let rw = Int(parts[0]), let rh = Int(parts[1]) else {
                return (false, "Invalid resolution")
            }
            let w = StreamResolution.alignToEven(max(rw, rh), min: 320, max: 3840)
            let h = StreamResolution.alignToEven(min(rw, rh), min: 240, max: 2160)
            DispatchQueue.main.async {
                self.updateConfig {
                    if let match = StreamResolution.fromDimensions(width: w, height: h) {
                        $0.resolution = match
                        $0.useCustomResolution = false
                    } else {
                        $0.useCustomResolution = true
                    }
                    $0.customWidth = w
                    $0.customHeight = h
                }
            }
            return (true, "Resolution: \(w)×\(h)")
        case "fps":
            guard let v = value, let fps = Int(v) else { return (false, "Invalid FPS") }
            DispatchQueue.main.async { self.updateConfig { $0.targetFps = min(max(fps, 15), max(self.telemetry.maxSupportedFps, 30)) } }
            return (true, "Target FPS: \(fps)")
        case "antibanding":
            let mode = AntiBandingMode.fromWire(value)
            DispatchQueue.main.async { self.updateConfig { $0.antiBanding = mode } }
            return (true, "Anti-banding: \(mode.label)")
        default:
            return (false, "Unknown action")
        }
    }

    private func buildWebStateJson() -> String {
        let lenses = telemetry.availableLenses.map { l -> [String: Any] in
            [
                "id": l.id,
                "displayName": l.displayName,
                "facing": l.facing,
                "focalLengthLabel": l.focalLengthLabel,
                "supportsHlg10": l.supportsHLG10
            ]
        }
        let dict: [String: Any] = [
            "app": "PrismCam",
            "version": "1.0-iOS",
            "engine": "AVFoundation+VideoToolbox",
            "deviceModel": telemetry.deviceModel,
            "theme": config.theme.displayName,
            "isStreaming": telemetry.isStreaming,
            "isHdrActive": telemetry.isHdrActive,
            "statusMessage": telemetry.statusMessage,
            "source": "camera",
            "codec": config.codec.droidCamPath,
            "codecLabel": config.codec.shortLabel,
            "bitrateAuto": config.bitrateAuto,
            "bitrateMbps": config.bitrateMbps,
            "bitrateMbpsLive": telemetry.bitrateMbps,
            "jpegQuality": config.jpegQuality,
            "hdrEnabled": config.hdrEnabled,
            "hdrSupported": telemetry.hdrSupported,
            "hevcSupported": telemetry.hevcSupported,
            "hdrStatusNote": telemetry.hdrStatusNote,
            "width": config.activeWidth,
            "height": config.activeHeight,
            "resolutionLabel": config.resolutionLabel,
            "targetFps": config.targetFps,
            "activeFps": telemetry.activeFps,
            "activeMaxFps": telemetry.maxSupportedFps,
            "latencyMs": telemetry.latencyMs,
            "batteryPercent": telemetry.batteryPercent,
            "isCharging": telemetry.isCharging,
            "availableLenses": lenses,
            "activeCameraId": config.selectedCameraId,
            "useFrontCamera": config.useFrontCamera,
            "zoomRatio": config.zoomRatio,
            "minZoomRatio": telemetry.minZoomRatio,
            "maxZoomRatio": telemetry.maxZoomRatio,
            "exposureEv": config.exposureEv,
            "antiBanding": config.antiBanding.rawValue,
            "whiteBalance": config.whiteBalance.rawValue,
            "focusMode": config.focusMode.rawValue,
            "manualFocusNormalized": config.manualFocusNormalized,
            "minFocusDistance": telemetry.supportsManualFocus ? 1.0 : 0.0,
            "torchEnabled": config.torchEnabled,
            "hasTorch": telemetry.hasTorch,
            "mirrorEnabled": config.mirrorEnabled,
            "landscapeLock": config.landscapeLock,
            "oledSaverEnabled": config.oledSaverEnabled,
            "micMuted": config.micMuted,
            "droidCamPort": config.port,
            "webControlPort": config.webControlPort,
            "clientCount": telemetry.connectedClients,
            "lastClientIp": telemetry.lastClientIp ?? NSNull()
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: dict),
              let str = String(data: data, encoding: .utf8) else {
            return "{}"
        }
        return str
    }

    private func syncServerMeta() {
        droidCamServer.updateMeta(statusJson: buildWebStateJson(), batteryPercent: telemetry.batteryPercent)
    }

    private func updateIdleTimer() {
        let shouldStayAwake = telemetry.isServerRunning || telemetry.isStreaming || showViewfinder || config.oledSaverEnabled
        DispatchQueue.main.async {
            UIApplication.shared.isIdleTimerDisabled = shouldStayAwake
        }
    }

    private func refreshBatteryAndIp() {
        let snap = batteryMonitor.read()
        telemetry.batteryPercent = snap.percent
        telemetry.isCharging = snap.isCharging
        telemetry.isThermalWarning = snap.isThermalWarning
        telemetry.thermalLabel = snap.thermalLabel
        let ip = NetworkUtils.getLocalIPv4()
        if ip != telemetry.localIp {
            telemetry.localIp = ip
            WireDiagnostics.shared.log("NET", "Local IP updated: \(ip)")
        }
        syncServerMeta()
    }

    private func startTelemetryTimer() {
        telemetryTimer?.invalidate()
        telemetryTimer = Timer.scheduledTimer(withTimeInterval: 3.0, repeats: true) { [weak self] _ in
            self?.refreshBatteryAndIp()
        }
    }
}
