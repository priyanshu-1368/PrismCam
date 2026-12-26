import SwiftUI
import AVFoundation

struct SettingsView: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette
    @State private var showResetAlert = false

    private var config: StreamConfig { controller.config }
    private var tel: StreamTelemetry { controller.telemetry }

    var body: some View {
        // 100% opaque NavigationStack guarantees ZERO visual bleed-through across all 10 themes.
        NavigationStack {
            ScrollView {
                VStack(spacing: 10) {
                    categoryLink(icon: "video.fill", title: "Source & Camera", subtitle: sourceSummary) {
                        SourceCameraSettingsPage()
                    }
                    categoryLink(icon: "slider.horizontal.3", title: "Video Format & Quality", subtitle: formatSummary) {
                        VideoFormatSettingsPage()
                    }
                    categoryLink(icon: "network", title: "Network & Web Control", subtitle: netSummary) {
                        NetworkWebSettingsPage()
                    }
                    categoryLink(icon: "waveform", title: "Audio", subtitle: config.micMuted ? "Microphone OFF" : "Microphone ON • AAC 44.1 kHz") {
                        AudioSettingsPage()
                    }
                    categoryLink(icon: "paintpalette.fill", title: "Appearance & Controls", subtitle: "\(config.theme.displayName) • Liquid Glass") {
                        AppearanceSettingsPage()
                    }
                    categoryLink(icon: "ant.fill", title: "Diagnostics & Logs", subtitle: "Live DroidCam Handshake & Hardware FPS") {
                        DiagnosticsSettingsPage()
                    }

                    Spacer().frame(height: 6)

                    // Reset Settings (strictly preserves selected Theme!)
                    Button {
                        showResetAlert = true
                    } label: {
                        HStack(spacing: 14) {
                            Image(systemName: "arrow.counterclockwise")
                                .font(.system(size: 18, weight: .bold))
                                .foregroundColor(palette.liveRed)
                                .frame(width: 44, height: 44)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(palette.liveRed.opacity(0.14)))
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Reset Settings")
                                    .font(.headline)
                                    .foregroundColor(palette.liveRed)
                                Text("Restore all camera, video, network & audio defaults (keeps your theme)")
                                    .font(.caption)
                                    .foregroundColor(palette.textSecondary)
                                    .multilineTextAlignment(.leading)
                            }
                            Spacer()
                        }
                        .padding(14)
                        .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(palette.surface))
                        .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(palette.liveRed.opacity(0.5), lineWidth: 1))
                    }
                    .buttonStyle(.plain)

                    Text("PrismCam iOS v1.0 • AVFoundation + VideoToolbox + DroidCam v5")
                        .font(.caption2)
                        .foregroundColor(palette.textSecondary)
                        .padding(.top, 4)
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 28)
            }
            .background(palette.bg.ignoresSafeArea())
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button {
                        controller.showSettings = false
                    } label: {
                        Image(systemName: "chevron.left")
                            .font(.body.weight(.bold))
                            .foregroundColor(palette.textPrimary)
                    }
                }
            }
            .toolbarBackground(palette.bg, for: .navigationBar)
            .toolbarBackground(.visible, for: .navigationBar)
        }
        .alert("Reset Settings?", isPresented: $showResetAlert) {
            Button("Cancel", role: .cancel) {}
            Button("Reset", role: .destructive) {
                controller.resetSettingsKeepTheme()
            }
        } message: {
            Text("Restores camera, video (H.264 1080p60 28 Mbps), network (DroidCam :4747, Web Control OFF, new PIN), and audio (Mic OFF). Your theme (\(config.theme.displayName)) will be preserved.")
        }
    }

    private func categoryLink<Destination: View>(
        icon: String,
        title: String,
        subtitle: String,
        @ViewBuilder destination: @escaping () -> Destination
    ) -> some View {
        NavigationLink(destination: destination()) {
            HStack(spacing: 14) {
                Image(systemName: icon)
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundColor(palette.accent)
                    .frame(width: 44, height: 44)
                    .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(palette.accent.opacity(0.14)))
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.headline)
                        .foregroundColor(palette.textPrimary)
                        .lineLimit(1)
                    Text(subtitle)
                        .font(.caption.monospacedDigit())
                        .foregroundColor(palette.textSecondary)
                        .lineLimit(1)
                }
                Spacer()
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.bold))
                    .foregroundColor(palette.textSecondary)
            }
            .padding(14)
            .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(palette.surface))
            .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(palette.border, lineWidth: 1))
        }
        .buttonStyle(.plain)
    }

    private var sourceSummary: String {
        let lens = tel.availableLenses.first { $0.id == config.selectedCameraId }?.displayName ?? (config.useFrontCamera ? "Front" : "Back Main")
        return "Camera (\(lens)) • \(config.rotate90Enabled ? "Portrait" : "Landscape")"
    }

    private var formatSummary: String {
        switch config.codec {
        case .mjpeg: return "MJPEG • \(config.resolutionLabel) • \(config.targetFps) FPS • Q\(config.jpegQuality)%"
        case .h264: return "H.264 (AVC) • \(config.resolutionLabel) • \(config.targetFps) FPS • \(config.bitrateAuto ? "Auto" : "\(config.bitrateMbps) Mbps")"
        case .hevc: return "HEVC • \(config.resolutionLabel) • \(config.targetFps) FPS • \(config.bitrateAuto ? "Auto" : "\(config.bitrateMbps) Mbps")\(config.hdrEnabled && tel.hdrSupported ? " • HDR" : "")"
        }
    }

    private var netSummary: String {
        if config.webControlEnabled {
            return "Port \(config.port) • Web UI \(config.webLocalhostOnly ? "Localhost" : ":\(config.webControlPort)") (ON)"
        }
        return "Port \(config.port) • Web Control OFF"
    }
}

// MARK: - 1. Source & Camera

private struct SourceCameraSettingsPage: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette
    @State private var customExpanded = false
    @State private var wDraft = "1920"
    @State private var hDraft = "1080"

    var body: some View {
        let cfg = controller.config
        let tel = controller.telemetry
        ScrollView {
            VStack(spacing: 12) {
                opaqueCard("Camera Lens & Orientation") {
                    if !tel.availableLenses.isEmpty {
                        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 6) {
                            ForEach(tel.availableLenses) { lens in
                                SelectablePill(title: lens.displayName, selected: cfg.selectedCameraId == lens.id || (cfg.selectedCameraId == "back" && lens.facing == "back" && lens.id == tel.availableLenses.first(where: { $0.facing == "back" })?.id)) {
                                    controller.updateConfig {
                                        $0.selectedCameraId = lens.id
                                        $0.useFrontCamera = lens.facing == "front"
                                        if lens.facing == "front" { $0.torchEnabled = false }
                                    }
                                }
                            }
                        }
                        Spacer().frame(height: 12)
                    }

                    Toggle("Default Mirror", isOn: Binding(get: { cfg.mirrorEnabled }, set: { v in controller.updateConfig { $0.mirrorEnabled = v } }))
                        .tint(palette.accent).foregroundColor(palette.textPrimary)
                    Toggle("Rotate 90°", isOn: Binding(get: { cfg.rotate90Enabled }, set: { v in controller.updateConfig { $0.rotate90Enabled = v } }))
                        .tint(palette.accent).foregroundColor(palette.textPrimary)
                    Toggle("Pinch-to-Zoom", isOn: Binding(get: { cfg.pinchToZoomEnabled }, set: { v in controller.updateConfig { $0.pinchToZoomEnabled = v } }))
                        .tint(palette.accent).foregroundColor(palette.textPrimary)

                    Text("Video stabilization is OFF for crisp detail and unlocked frame rates.")
                        .font(.caption).foregroundColor(palette.textSecondary).padding(.top, 4)
                }

                opaqueCard("Resolution & Target FPS") {
                    HStack {
                        Text("Resolution").font(.subheadline.weight(.semibold)).foregroundColor(palette.textPrimary)
                        Spacer()
                        Text("\(cfg.activeWidth)×\(cfg.activeHeight)").font(.caption.monospacedDigit()).foregroundColor(palette.accent)
                    }
                    HStack(spacing: 6) {
                        ForEach(StreamResolution.allCases) { res in
                            SelectablePill(title: res.label, selected: !customExpanded && !cfg.useCustomResolution && cfg.resolution == res) {
                                customExpanded = false
                                wDraft = "\(res.width)"; hDraft = "\(res.height)"
                                controller.updateConfig {
                                    $0.resolution = res; $0.useCustomResolution = false
                                    $0.customWidth = res.width; $0.customHeight = res.height
                                }
                            }
                        }
                    }
                    SelectablePill(title: cfg.useCustomResolution ? "Custom (\(cfg.activeWidth)×\(cfg.activeHeight))" : "Custom", selected: customExpanded || cfg.useCustomResolution) {
                        if !customExpanded { wDraft = "\(cfg.activeWidth)"; hDraft = "\(cfg.activeHeight)" }
                        withAnimation(.easeInOut(duration: 0.18)) { customExpanded.toggle() }
                    }
                    if customExpanded {
                        HStack(spacing: 8) {
                            TextField("W", text: $wDraft)
                                .keyboardType(.numberPad)
                                .padding(8).background(palette.bg).cornerRadius(8).foregroundColor(palette.textPrimary)
                            Text("×").foregroundColor(palette.textSecondary)
                            TextField("H", text: $hDraft)
                                .keyboardType(.numberPad)
                                .padding(8).background(palette.bg).cornerRadius(8).foregroundColor(palette.textPrimary)
                            Button("Apply") {
                                let rw = Int(wDraft) ?? 1920; let rh = Int(hDraft) ?? 1080
                                let w = StreamResolution.alignToEven(max(rw, rh), min: 320, max: 3840)
                                let h = StreamResolution.alignToEven(min(rw, rh), min: 240, max: 2160)
                                wDraft = "\(w)"; hDraft = "\(h)"
                                controller.updateConfig {
                                    if let match = StreamResolution.fromDimensions(width: w, height: h) {
                                        $0.resolution = match; $0.useCustomResolution = false
                                        customExpanded = false
                                    } else {
                                        $0.useCustomResolution = true
                                    }
                                    $0.customWidth = w; $0.customHeight = h
                                }
                            }
                            .font(.caption.weight(.bold))
                            .foregroundColor(palette.accentText)
                            .padding(.horizontal, 14).frame(height: 36)
                            .background(RoundedRectangle(cornerRadius: 8).fill(palette.accent))
                        }
                    }

                    HStack {
                        Text("Target FPS").font(.subheadline.weight(.semibold)).foregroundColor(palette.textPrimary)
                        Spacer()
                        Text("HW Max: \(tel.maxSupportedFps)").font(.caption.monospacedDigit()).foregroundColor(palette.accent)
                    }.padding(.top, 6)
                    HStack(spacing: 6) {
                        ForEach([30, 60, 120, 240], id: \.self) { fps in
                            SelectablePill(title: "\(fps)", selected: cfg.targetFps == fps, enabled: fps <= max(tel.maxSupportedFps, 30)) {
                                controller.updateConfig { $0.targetFps = fps }
                            }
                        }
                    }
                    Text("Note: >60 FPS uses high-speed sensor mode and requires bright/DC flicker-free lighting.")
                        .font(.caption2).foregroundColor(palette.textSecondary)
                }

                opaqueCard("Anti-Flicker & White Balance") {
                    Text("Anti-Banding").font(.caption.weight(.semibold)).foregroundColor(palette.textPrimary)
                    HStack(spacing: 6) {
                        ForEach(AntiBandingMode.allCases) { ab in
                            SelectablePill(title: ab.label, selected: cfg.antiBanding == ab, height: 34) {
                                controller.updateConfig { $0.antiBanding = ab }
                            }
                        }
                    }
                    Text("White Balance").font(.caption.weight(.semibold)).foregroundColor(palette.textPrimary).padding(.top, 6)
                    LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible())], spacing: 6) {
                        ForEach(WhiteBalancePreset.allCases) { wb in
                            SelectablePill(title: wb.label, selected: cfg.whiteBalance == wb, height: 34) {
                                controller.updateConfig { $0.whiteBalance = wb }
                            }
                        }
                    }
                }
            }
            .padding(16)
        }
        .background(palette.bg.ignoresSafeArea())
        .navigationTitle("Source & Camera")
    }
}

// MARK: - 2. Video Format & Quality

private struct VideoFormatSettingsPage: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette

    var body: some View {
        let cfg = controller.config
        let tel = controller.telemetry
        ScrollView {
            VStack(spacing: 12) {
                opaqueCard("Video Format & Encoding") {
                    HStack(spacing: 6) {
                        ForEach(VideoCodec.allCases) { codec in
                            SelectablePill(title: codec.shortLabel, selected: cfg.codec == codec) {
                                controller.updateConfig {
                                    $0.codec = codec
                                    if codec != .hevc { $0.hdrEnabled = false }
                                }
                            }
                        }
                    }

                    if cfg.codec == .mjpeg {
                        HStack {
                            Text("JPEG Quality").font(.subheadline).foregroundColor(palette.textPrimary)
                            Spacer()
                            Text("\(cfg.jpegQuality)%").font(.caption.monospacedDigit()).foregroundColor(palette.accent)
                        }.padding(.top, 8)
                        Slider(
                            value: Binding(get: { Double(cfg.jpegQuality) }, set: { v in controller.updateConfig { $0.jpegQuality = Int(v.rounded()) } }),
                            in: 50...100
                        ).tint(palette.accent)
                    } else {
                        HStack {
                            Text("Bitrate").font(.subheadline).foregroundColor(palette.textPrimary)
                            Spacer()
                            Text(cfg.bitrateAuto ? "Auto" : "\(cfg.bitrateMbps) Mbps").font(.caption.monospacedDigit()).foregroundColor(palette.accent)
                        }.padding(.top, 8)
                        HStack(spacing: 5) {
                            ForEach(BitratePreset.allCases) { p in
                                let sel = (p == .auto && cfg.bitrateAuto) || (!cfg.bitrateAuto && cfg.bitrateMbps == p.rawValue)
                                SelectablePill(title: p.label, selected: sel, height: 32) {
                                    controller.updateConfig {
                                        if p == .auto { $0.bitrateAuto = true }
                                        else { $0.bitrateAuto = false; $0.bitrateMbps = p.rawValue }
                                    }
                                }
                            }
                        }
                        Slider(
                            value: Binding(get: { Double(cfg.bitrateMbps) }, set: { v in controller.updateConfig { $0.bitrateAuto = false; $0.bitrateMbps = Int(v.rounded()) } }),
                            in: 2...60
                        ).tint(palette.accent)

                        if cfg.codec == .hevc {
                            Toggle(
                                "HLG10 HDR (10-bit)",
                                isOn: Binding(get: { cfg.hdrEnabled && tel.hdrSupported }, set: { on in controller.updateConfig { $0.hdrEnabled = on } })
                            )
                            .tint(palette.accent)
                            .foregroundColor(palette.textPrimary)
                            .disabled(!tel.hdrSupported)
                            Text(tel.hdrStatusNote).font(.caption2).foregroundColor(palette.textSecondary)
                        }
                    }
                }
            }
            .padding(16)
        }
        .background(palette.bg.ignoresSafeArea())
        .navigationTitle("Video Format & Quality")
    }
}

// MARK: - 3. Network & Web Control

private struct NetworkWebSettingsPage: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette
    @State private var droidPort = "4747"
    @State private var webPort = "8080"
    @State private var customPin = ""
    @State private var revealPin = false

    var body: some View {
        let cfg = controller.config
        let tel = controller.telemetry
        ScrollView {
            VStack(spacing: 12) {
                opaqueCard("DroidCam Server (Wi-Fi + USB usbmuxd)") {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Wi-Fi IP (Auto)").font(.caption2).foregroundColor(palette.textSecondary)
                            Text(tel.localIp).font(.headline.monospacedDigit()).foregroundColor(palette.accent)
                        }
                        Spacer()
                        Button("Copy IP") { UIPasteboard.general.string = tel.localIp }
                            .font(.caption.weight(.bold)).foregroundColor(palette.accent)
                    }
                    HStack(spacing: 8) {
                        TextField("Port", text: $droidPort)
                            .keyboardType(.numberPad)
                            .padding(8).background(palette.bg).cornerRadius(8).foregroundColor(palette.textPrimary)
                        Button("Save Port") {
                            if let p = Int(droidPort) { _ = controller.updateDroidCamPort(p) }
                        }
                        .font(.caption.weight(.bold)).foregroundColor(palette.accentText)
                        .padding(.horizontal, 14).frame(height: 36)
                        .background(RoundedRectangle(cornerRadius: 8).fill(palette.accent))
                    }
                    Toggle("Bonjour / mDNS Auto-Discovery", isOn: Binding(get: { cfg.mdnsEnabled }, set: { controller.updateMdnsEnabled($0) }))
                        .tint(palette.accent).foregroundColor(palette.textPrimary)
                }

                opaqueCard("Web Control Server (OFF by default)") {
                    Toggle("Enable Offline Studio Web UI", isOn: Binding(get: { cfg.webControlEnabled }, set: { on in
                        _ = controller.updateWebControl(enabled: on, port: cfg.webControlPort, localhostOnly: cfg.webLocalhostOnly)
                    }))
                    .tint(palette.accent).foregroundColor(palette.textPrimary)

                    Toggle("Localhost Only (127.0.0.1)", isOn: Binding(get: { cfg.webLocalhostOnly }, set: { lo in
                        _ = controller.updateWebControl(enabled: cfg.webControlEnabled, port: cfg.webControlPort, localhostOnly: lo)
                    }))
                    .tint(palette.accent).foregroundColor(palette.textPrimary)

                    HStack(spacing: 8) {
                        TextField("Web Port", text: $webPort)
                            .keyboardType(.numberPad)
                            .padding(8).background(palette.bg).cornerRadius(8).foregroundColor(palette.textPrimary)
                        Button("Save Port") {
                            if let p = Int(webPort) {
                                _ = controller.updateWebControl(enabled: cfg.webControlEnabled, port: p, localhostOnly: cfg.webLocalhostOnly)
                            }
                        }
                        .font(.caption.weight(.bold)).foregroundColor(palette.accentText)
                        .padding(.horizontal, 14).frame(height: 36)
                        .background(RoundedRectangle(cornerRadius: 8).fill(palette.accent))
                    }

                    if cfg.webControlEnabled {
                        let url = tel.webControlUrl(webPort: cfg.webControlPort, mode: cfg.connectionMode, localhostOnly: cfg.webLocalhostOnly)
                        HStack {
                            Text(url).font(.caption.monospacedDigit()).foregroundColor(palette.accent).lineLimit(1)
                            Spacer()
                            Button("Copy") { UIPasteboard.general.string = url }.font(.caption.weight(.bold)).foregroundColor(palette.textPrimary)
                        }.padding(10).background(palette.bg).cornerRadius(10)

                        HStack {
                            Text(revealPin ? tel.webPin : "••••••").font(.headline.monospacedDigit()).foregroundColor(palette.accent)
                            Spacer()
                            Button(revealPin ? "Hide" : "Reveal") { revealPin.toggle() }.font(.caption).foregroundColor(palette.textSecondary)
                            Button("Copy PIN") { UIPasteboard.general.string = tel.webPin }.font(.caption.weight(.bold)).foregroundColor(palette.accent)
                        }.padding(10).background(palette.bg).cornerRadius(10)

                        HStack(spacing: 8) {
                            TextField("Custom PIN (4–16 chars)", text: $customPin)
                                .padding(8).background(palette.bg).cornerRadius(8).foregroundColor(palette.textPrimary)
                            Button("Set") {
                                if controller.setCustomWebPin(customPin) { customPin = ""; revealPin = true }
                            }
                            .font(.caption.weight(.bold)).foregroundColor(palette.textPrimary)
                            .padding(.horizontal, 14).frame(height: 36)
                            .background(RoundedRectangle(cornerRadius: 8).fill(Color.white.opacity(0.1)))
                        }

                        HStack(spacing: 8) {
                            Button("Regenerate PIN") { controller.regenerateWebPin(); revealPin = true }
                                .font(.caption.weight(.semibold)).foregroundColor(palette.textPrimary)
                                .frame(maxWidth: .infinity).frame(height: 36)
                                .background(RoundedRectangle(cornerRadius: 10).fill(Color.white.opacity(0.08)))
                            Button("Kick All (\(tel.webActiveSessions))") { controller.revokeWebSessions() }
                                .font(.caption.weight(.bold)).foregroundColor(palette.liveRed)
                                .frame(maxWidth: .infinity).frame(height: 36)
                                .background(RoundedRectangle(cornerRadius: 10).fill(palette.liveRed.opacity(0.14)))
                        }
                    }
                }
            }
            .padding(16)
        }
        .background(palette.bg.ignoresSafeArea())
        .navigationTitle("Network & Web Control")
        .onAppear {
            droidPort = "\(cfg.port)"
            webPort = "\(cfg.webControlPort)"
        }
    }
}

// MARK: - 4. Audio

private struct AudioSettingsPage: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette

    var body: some View {
        let micStatus = AVCaptureDevice.authorizationStatus(for: .audio)
        ScrollView {
            VStack(spacing: 12) {
                opaqueCard("Microphone") {
                    HStack {
                        Text("Permission Status").font(.caption).foregroundColor(palette.textSecondary)
                        Spacer()
                        CodecBadge(label: micStatus == .authorized ? "GRANTED" : "PROMPT/OFF")
                    }
                    Toggle("Enable Microphone", isOn: Binding(get: { !controller.config.micMuted }, set: { on in controller.updateConfig { $0.micMuted = !on } }))
                        .tint(palette.accent).foregroundColor(palette.textPrimary)
                    Text("Microphone is strictly OFF by default on every app launch for privacy and battery savings.")
                        .font(.caption).foregroundColor(palette.textSecondary)
                }
            }.padding(16)
        }
        .background(palette.bg.ignoresSafeArea())
        .navigationTitle("Audio")
    }
}

// MARK: - 5. Appearance & Controls

private struct AppearanceSettingsPage: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette

    var body: some View {
        let cfg = controller.config
        ScrollView {
            VStack(spacing: 12) {
                opaqueCard("Theme (10 Synced Themes)") {
                    LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 8) {
                        ForEach(PrismThemeId.allCases) { theme in
                            let selected = cfg.theme == theme
                            Button {
                                controller.setTheme(theme)
                            } label: {
                                HStack(spacing: 8) {
                                    Circle()
                                        .fill(selected ? Color(hex: theme.accentTextHex) : Color(hex: theme.accentHex))
                                        .frame(width: 12, height: 12)
                                    Text(theme.displayName)
                                        .font(.caption.weight(selected ? .bold : .semibold))
                                        .foregroundColor(selected ? Color(hex: theme.accentTextHex) : palette.textPrimary)
                                        .lineLimit(1)
                                    Spacer()
                                }
                                .padding(.horizontal, 10)
                                .frame(height: 40)
                                .background(RoundedRectangle(cornerRadius: 12).fill(selected ? Color(hex: theme.accentHex) : Color(hex: theme.surfaceHex)))
                                .overlay(RoundedRectangle(cornerRadius: 12).stroke(selected ? Color(hex: theme.accentHex) : palette.border, lineWidth: 1))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                opaqueCard("Apple Liquid Glass & Viewfinder") {
                    Toggle("Adaptive Liquid Glass", isOn: Binding(get: { cfg.liquidGlassEnabled }, set: { v in controller.updateConfig { $0.liquidGlassEnabled = v } }))
                        .tint(palette.accent).foregroundColor(palette.textPrimary)
                    if cfg.liquidGlassEnabled {
                        HStack {
                            Text("Glass Intensity").font(.caption).foregroundColor(palette.textSecondary)
                            Spacer()
                            Text("\(Int((cfg.liquidGlassIntensity * 100).rounded()))%").font(.caption.monospacedDigit()).foregroundColor(palette.accent)
                        }
                        Slider(value: Binding(get: { cfg.liquidGlassIntensity }, set: { v in controller.updateConfig { $0.liquidGlassIntensity = v } }), in: 0.2...1.0)
                            .tint(palette.accent)
                    }
                    Toggle("Tap-to-Focus Reticle", isOn: Binding(get: { cfg.tapFocusReticleEnabled }, set: { v in controller.updateConfig { $0.tapFocusReticleEnabled = v } }))
                        .tint(palette.accent).foregroundColor(palette.textPrimary)
                    Toggle("Thermal / Low-Battery Warning", isOn: Binding(get: { cfg.thermalWarningEnabled }, set: { v in controller.updateConfig { $0.thermalWarningEnabled = v } }))
                        .tint(palette.accent).foregroundColor(palette.textPrimary)
                }
            }.padding(16)
        }
        .background(palette.bg.ignoresSafeArea())
        .navigationTitle("Appearance & Controls")
    }
}

// MARK: - 6. Diagnostics & Logs

private struct DiagnosticsSettingsPage: View {
    @ObservedObject private var diag = WireDiagnostics.shared
    @Environment(\.prismPalette) private var palette

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                opaqueCard("Hardware Report") {
                    Text(diag.hardwareReport)
                        .font(.system(size: 11, design: .monospaced))
                        .foregroundColor(palette.textPrimary)
                    Text("Encoder: \(diag.activeEncoderInfo)")
                        .font(.system(size: 11, design: .monospaced))
                        .foregroundColor(palette.accent)
                        .padding(.top, 4)
                }

                opaqueCard("Live Wire Log (\(diag.logs.count)/100)") {
                    HStack {
                        Button("Copy Log") { UIPasteboard.general.string = diag.dumpText() }
                            .font(.caption.weight(.bold)).foregroundColor(palette.accentText)
                            .padding(.horizontal, 12).frame(height: 30)
                            .background(RoundedRectangle(cornerRadius: 8).fill(palette.accent))
                        Spacer()
                        Button("Clear") { diag.clear() }
                            .font(.caption.weight(.semibold)).foregroundColor(palette.textPrimary)
                            .padding(.horizontal, 12).frame(height: 30)
                            .background(RoundedRectangle(cornerRadius: 8).fill(Color.white.opacity(0.1)))
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        if diag.logs.isEmpty {
                            Text("No wire events yet. Connect DroidCam PC Client over Wi-Fi or USB to inspect live logs.")
                                .font(.caption).foregroundColor(palette.textSecondary)
                        } else {
                            ForEach(Array(diag.logs.reversed().enumerated()), id: \.offset) { _, line in
                                Text(line)
                                    .font(.system(size: 10, design: .monospaced))
                                    .foregroundColor(palette.textPrimary)
                                    .textSelection(.enabled)
                            }
                        }
                    }
                    .padding(10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(palette.bg)
                    .cornerRadius(10)
                }
            }.padding(16)
        }
        .background(palette.bg.ignoresSafeArea())
        .navigationTitle("Diagnostics & Logs")
    }
}

private extension View {
    @ViewBuilder
    func opaqueCard<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        OpaqueCardContainer(title: title, content: content)
    }
}

private struct OpaqueCardContainer<Content: View>: View {
    @Environment(\.prismPalette) private var palette
    let title: String
    let content: Content

    init(title: String, @ViewBuilder content: () -> Content) {
        self.title = title
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title)
                .font(.headline)
                .foregroundColor(palette.sectionAccent)
            content
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(palette.surface))
        .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(palette.border, lineWidth: 1))
    }
}
