import SwiftUI
import AVFoundation

struct ViewfinderView: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette

    @State private var zoomExpanded = false
    @State private var evExpanded = false
    @State private var focusExpanded = false
    @State private var reticle = FocusReticleState()
    @State private var pinchStartZoom: Float? = nil

    private var config: StreamConfig { controller.config }
    private var tel: StreamTelemetry { controller.telemetry }
    private var glassOn: Bool { config.liquidGlassEnabled }
    private var glassAmt: Double { config.liquidGlassIntensity }

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black.ignoresSafeArea()

                // 1. Live AVFoundation preview layer with tap-to-AF + 2-finger pinch-to-zoom (BEHIND sliders!)
                CameraPreviewLayerView(
                    session: controller.cameraEngine.session,
                    mirror: config.mirrorEnabled,
                    rotate90: config.rotate90Enabled,
                    onTap: { viewPoint, devicePoint in
                        guard !config.oledSaverEnabled else { return }
                        reticle = FocusReticleState(point: viewPoint, visible: true, locked: false, timestamp: Date().timeIntervalSince1970)
                        controller.tapToFocus(devicePoint: devicePoint, lockAeAf: false)
                        let ts = reticle.timestamp
                        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
                            if reticle.timestamp == ts { reticle.visible = false }
                        }
                    }
                )
                .ignoresSafeArea()
                .simultaneousGesture(
                    MagnificationGesture()
                        .onChanged { scale in
                            guard config.pinchToZoomEnabled && !config.oledSaverEnabled else { return }
                            if pinchStartZoom == nil { pinchStartZoom = config.zoomRatio }
                            let next = (pinchStartZoom ?? config.zoomRatio) * Float(scale)
                            controller.setZoomRatio(next)
                            evExpanded = false
                            focusExpanded = false
                            zoomExpanded = true
                        }
                        .onEnded { _ in
                            pinchStartZoom = nil
                        }
                )

                // Rule of thirds grid
                if config.gridEnabled && !config.oledSaverEnabled {
                    RuleOfThirdsOverlay()
                        .ignoresSafeArea()
                        .allowsHitTesting(false)
                }

                // Tap-to-focus bracket reticle
                if reticle.visible && config.tapFocusReticleEnabled && !config.oledSaverEnabled {
                    FocusBracketView(color: reticle.locked ? palette.accent : .white)
                        .position(reticle.point)
                        .allowsHitTesting(false)
                }

                // 2. Always-visible Liquid Glass HUD overlays (strictly ABOVE preview gestures!)
                if !config.oledSaverEnabled {
                    VStack {
                        topTelemetryBar
                        Spacer()
                        bottomHudDeck
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                } else {
                    // Pure #000000 OLED Blackout — single tap wakes preview & HUD cleanly
                    Color.black
                        .ignoresSafeArea()
                        .onTapGesture {
                            controller.updateConfig { $0.oledSaverEnabled = false }
                        }
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
    }

    private var topTelemetryBar: some View {
        HStack(spacing: 10) {
            Button {
                controller.closeViewfinder()
            } label: {
                Image(systemName: "chevron.left")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundColor(palette.textPrimary)
                    .frame(width: 40, height: 40)
                    .prismLiquidGlass(cornerRadius: 20, tint: Color.black, interactive: true, enabled: glassOn, intensity: glassAmt)
            }
            .buttonStyle(.plain)

            HStack(spacing: 8) {
                Circle()
                    .fill(tel.isStreaming ? palette.liveRed : palette.accent)
                    .frame(width: 7, height: 7)
                Text(
                    tel.isStreaming
                        ? "LIVE • \(tel.activeCodec.shortLabel)\(tel.isHdrActive ? " HDR" : "") \(config.resolutionLabel) \(tel.activeFps) FPS"
                        : "PREVIEW • \(config.resolutionLabel)"
                )
                .font(.caption.weight(.semibold).monospacedDigit())
                .foregroundColor(palette.textPrimary)
                .lineLimit(1)

                if tel.isStreaming {
                    Text(String(format: "%.1fM", tel.bitrateMbps))
                        .font(.caption2.weight(.bold).monospacedDigit())
                        .foregroundColor(palette.accent)
                }

                HStack(spacing: 2) {
                    Image(systemName: tel.isCharging ? "battery.100.bolt" : "battery.100")
                        .font(.caption2)
                    Text("\(tel.batteryPercent)%")
                        .font(.caption2.monospacedDigit())
                }
                .foregroundColor(tel.batteryPercent <= 10 ? palette.liveRed : palette.textPrimary)
            }
            .padding(.horizontal, 14)
            .frame(height: 40)
            .prismLiquidGlass(cornerRadius: 20, tint: Color.black, interactive: false, enabled: glassOn, intensity: glassAmt)

            Spacer()
        }
    }

    private var bottomHudDeck: some View {
        VStack(spacing: 10) {
            // Quick Zoom Lens Pills
            HStack(spacing: 6) {
                let stops: [(Float, String)] = {
                    var arr: [(Float, String)] = []
                    if tel.minZoomRatio <= 0.68 { arr.append((0.6, "0.6x")) }
                    arr.append((1.0, "1x"))
                    if tel.maxZoomRatio >= 2.0 { arr.append((2.0, "2x")) }
                    if tel.maxZoomRatio >= 5.0 { arr.append((5.0, "5x")) }
                    return arr
                }()
                ForEach(stops, id: \.1) { ratio, label in
                    let active = abs(config.zoomRatio - ratio) < 0.22
                    Button {
                        controller.setZoomRatio(ratio)
                    } label: {
                        Text(active ? String(format: "%.1fx", config.zoomRatio) : label)
                            .font(.caption2.weight(.bold).monospacedDigit())
                            .foregroundColor(active ? palette.accentText : palette.textPrimary)
                            .frame(width: active ? 48 : 38, height: 28)
                            .background(Capsule().fill(active ? palette.accent : .clear))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 6)
            .padding(.vertical, 4)
            .prismLiquidGlass(cornerRadius: 20, tint: Color.black, interactive: false, enabled: glassOn, intensity: glassAmt)

            // Expandable ProRulerSlider for Zoom
            if zoomExpanded {
                ProRulerSlider(
                    value: config.zoomRatio,
                    minValue: max(tel.minZoomRatio, 0.5),
                    maxValue: max(tel.maxZoomRatio, max(tel.minZoomRatio, 0.5) + 0.5),
                    defaultValue: 1.0,
                    formattedValue: String(format: "%.2fx", config.zoomRatio),
                    logarithmic: true,
                    majorStops: [0.6, 1.0, 2.0, 5.0, tel.maxZoomRatio],
                    leadingLabel: String(format: "%.1fx", max(tel.minZoomRatio, 0.5)),
                    trailingLabel: String(format: "%.1fx", tel.maxZoomRatio),
                    glassEnabled: glassOn,
                    glassIntensity: glassAmt
                ) { next in
                    controller.setZoomRatio(next)
                }
                .prismLiquidGlass(cornerRadius: 20, tint: Color.black, interactive: false, enabled: glassOn, intensity: glassAmt)
            }

            // Expandable ProRulerSlider for Exposure (EV)
            if evExpanded {
                let ev = config.exposureEv
                let formatted = abs(ev) < 0.05 ? "0.0 EV" : String(format: ev > 0 ? "+%.1f EV" : "%.1f EV", ev)
                ProRulerSlider(
                    value: ev,
                    minValue: min(tel.minExposureEv, -0.5),
                    maxValue: max(tel.maxExposureEv, 0.5),
                    defaultValue: 0.0,
                    formattedValue: formatted,
                    bipolarOrigin: 0.0,
                    majorStops: [-2, -1, 0, 1, 2],
                    leadingLabel: String(format: "%.1f", tel.minExposureEv),
                    trailingLabel: String(format: "+%.1f", tel.maxExposureEv),
                    tickCount: 24,
                    glassEnabled: glassOn,
                    glassIntensity: glassAmt
                ) { next in
                    controller.setExposureEv(next)
                }
                .prismLiquidGlass(cornerRadius: 20, tint: Color.black, interactive: false, enabled: glassOn, intensity: glassAmt)
            }

            // Expandable Focus Controls
            if focusExpanded {
                VStack(spacing: 10) {
                    HStack(spacing: 6) {
                        ForEach(FocusMode.allCases) { mode in
                            let enabled = mode != .manual || tel.supportsManualFocus
                            SelectablePill(title: mode.label, selected: config.focusMode == mode, enabled: enabled, height: 34) {
                                controller.updateConfig { $0.focusMode = mode }
                            }
                        }
                    }
                    if config.focusMode == .manual && tel.supportsManualFocus {
                        Slider(
                            value: Binding(
                                get: { Double(config.manualFocusNormalized) },
                                set: { v in controller.updateConfig { $0.manualFocusNormalized = Float(v) } }
                            ),
                            in: 0...1
                        )
                        .tint(palette.accent)
                    }
                }
                .padding(14)
                .prismLiquidGlass(cornerRadius: 20, tint: Color.black, interactive: false, enabled: glassOn, intensity: glassAmt)
            }

            // Bottom Liquid Glass Tool Pill
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    hudButton(icon: "arrow.triangle.2.circlepath.camera.fill", label: "Flip", active: config.useFrontCamera) {
                        controller.flipCamera()
                    }
                    hudButton(icon: config.torchEnabled ? "bolt.fill" : "bolt.slash.fill", label: "Flash", active: config.torchEnabled && tel.hasTorch, enabled: tel.hasTorch) {
                        controller.updateConfig { $0.torchEnabled.toggle() }
                    }
                    hudButton(icon: "arrow.left.and.right.righttriangle.left.righttriangle.right.fill", label: "Mirror", active: config.mirrorEnabled) {
                        controller.updateConfig { $0.mirrorEnabled.toggle() }
                    }
                    hudButton(icon: "grid", label: "Grid", active: config.gridEnabled) {
                        controller.updateConfig { $0.gridEnabled.toggle() }
                    }
                    hudButton(icon: "moon.fill", label: "OLED", active: config.oledSaverEnabled) {
                        zoomExpanded = false; evExpanded = false; focusExpanded = false
                        controller.updateConfig { $0.oledSaverEnabled = true }
                    }
                    hudButton(icon: "plus.magnifyingglass", label: "Zoom", active: zoomExpanded || abs(config.zoomRatio - 1.0) > 0.08) {
                        evExpanded = false; focusExpanded = false; zoomExpanded.toggle()
                    }
                    hudButton(icon: "plusminus", label: "EV", active: evExpanded || abs(config.exposureEv) > 0.05) {
                        zoomExpanded = false; focusExpanded = false; evExpanded.toggle()
                    }
                    hudButton(icon: "scope", label: "Focus", active: focusExpanded || config.focusMode == .manual) {
                        zoomExpanded = false; evExpanded = false; focusExpanded.toggle()
                    }
                    if tel.isStreaming || tel.connectedClients > 0 {
                        hudButton(icon: "stop.circle.fill", label: "End Live", active: true, activeBg: palette.liveRed, activeFg: .white) {
                            controller.endLiveAndPause()
                        }
                    }
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 8)
            }
            .prismLiquidGlass(cornerRadius: 34, tint: Color.black, interactive: false, enabled: glassOn, intensity: glassAmt)
        }
    }

    private func hudButton(
        icon: String,
        label: String,
        active: Bool,
        enabled: Bool = true,
        activeBg: Color? = nil,
        activeFg: Color? = nil,
        action: @escaping () -> Void
    ) -> some View {
        let bg = activeBg ?? palette.accent
        let fg = activeFg ?? palette.accentText
        return Button {
            if enabled { action() }
        } label: {
            VStack(spacing: 3) {
                Image(systemName: icon)
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundColor(!enabled ? palette.textSecondary.opacity(0.4) : (active ? fg : palette.textPrimary))
                    .frame(width: 44, height: 44)
                    .background(
                        Circle().fill(!enabled ? Color.black.opacity(0.2) : (active ? bg : Color.white.opacity(0.1)))
                    )
                    .overlay(Circle().stroke(active && enabled ? bg : Color.white.opacity(0.15), lineWidth: 1))
                Text(label)
                    .font(.system(size: 9, weight: .medium))
                    .foregroundColor(active && enabled ? bg : palette.textSecondary)
            }
            .frame(width: 48)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
    }
}

private struct CameraPreviewLayerView: UIViewRepresentable {
    let session: AVCaptureSession
    let mirror: Bool
    let rotate90: Bool
    let onTap: (CGPoint, CGPoint) -> Void

    func makeUIView(context: Context) -> PreviewUIView {
        let v = PreviewUIView()
        v.previewLayer.session = session
        v.previewLayer.videoGravity = .resizeAspectFill
        v.onTap = onTap
        let tap = UITapGestureRecognizer(target: v, action: #selector(PreviewUIView.handleTap(_:)))
        v.addGestureRecognizer(tap)
        return v
    }

    func updateUIView(_ uiView: PreviewUIView, context: Context) {
        uiView.onTap = onTap
        if let conn = uiView.previewLayer.connection {
            if conn.isVideoMirroringSupported {
                conn.automaticallyAdjustsVideoMirroring = false
                conn.isVideoMirrored = mirror
            }
            if #available(iOS 17.0, *) {
                let angle: CGFloat = rotate90 ? 90 : 0
                if conn.isVideoRotationAngleSupported(angle) {
                    conn.videoRotationAngle = angle
                }
            }
        }
    }

    final class PreviewUIView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
        var onTap: ((CGPoint, CGPoint) -> Void)?

        @objc func handleTap(_ gr: UITapGestureRecognizer) {
            let pt = gr.location(in: self)
            let devPt = previewLayer.captureDevicePointConverted(fromLayerPoint: pt)
            onTap?(pt, devPt)
        }
    }
}

private struct RuleOfThirdsOverlay: View {
    var body: some View {
        Canvas { ctx, size in
            let color = Color.white.opacity(0.22)
            for i in 1...2 {
                let x = size.width * CGFloat(i) / 3
                let y = size.height * CGFloat(i) / 3
                var v = Path(); v.move(to: CGPoint(x: x, y: 0)); v.addLine(to: CGPoint(x: x, y: size.height))
                var h = Path(); h.move(to: CGPoint(x: 0, y: y)); h.addLine(to: CGPoint(x: size.width, y: y))
                ctx.stroke(v, with: .color(color), lineWidth: 1)
                ctx.stroke(h, with: .color(color), lineWidth: 1)
            }
        }
    }
}

private struct FocusBracketView: View {
    let color: Color
    var body: some View {
        Canvas { ctx, size in
            let len: CGFloat = 14
            let w = size.width
            let h = size.height
            var p = Path()
            p.move(to: CGPoint(x: 0, y: len)); p.addLine(to: CGPoint(x: 0, y: 0)); p.addLine(to: CGPoint(x: len, y: 0))
            p.move(to: CGPoint(x: w - len, y: 0)); p.addLine(to: CGPoint(x: w, y: 0)); p.addLine(to: CGPoint(x: w, y: len))
            p.move(to: CGPoint(x: 0, y: h - len)); p.addLine(to: CGPoint(x: 0, y: h)); p.addLine(to: CGPoint(x: len, y: h))
            p.move(to: CGPoint(x: w - len, y: h)); p.addLine(to: CGPoint(x: w, y: h)); p.addLine(to: CGPoint(x: w, y: h - len))
            ctx.stroke(p, with: .color(color), style: StrokeStyle(lineWidth: 2, lineCap: .round))
        }
        .frame(width: 68, height: 68)
    }
}
