import SwiftUI
import UIKit

/// Tactile pro-camera horizontal ruler/tick-bar slider used for BOTH Zoom and Exposure (EV).
/// Renders a rounded track, graduated ticks, active fill bar, glowing vertical indicator line,
/// floating pill readout, Reset chip + double-tap snap, and subtle haptics at major stops.
struct ProRulerSlider: View {
    @Environment(\.prismPalette) private var palette

    let value: Float
    let minValue: Float
    let maxValue: Float
    let defaultValue: Float
    let formattedValue: String
    var logarithmic: Bool = false
    var bipolarOrigin: Float? = nil
    var majorStops: [Float] = []
    var leadingLabel: String = ""
    var trailingLabel: String = ""
    var tickCount: Int = 32
    var glassEnabled: Bool = true
    var glassIntensity: Double = 0.78
    let onValueChange: (Float) -> Void

    @State private var lastTickBucket: Int = -1
    @State private var lastMajorIdx: Int = -1

    private var safeMax: Float { max(maxValue, minValue + 0.05) }

    private func valueToNorm(_ v: Float) -> CGFloat {
        let clamped = min(max(v, minValue), safeMax)
        if logarithmic && minValue > 0 {
            let logRange = max(log(safeMax / minValue), 0.001)
            return CGFloat(min(max(log(clamped / minValue) / logRange, 0), 1))
        }
        return CGFloat(min(max((clamped - minValue) / (safeMax - minValue), 0), 1))
    }

    private func normToValue(_ n: CGFloat) -> Float {
        let clamped = Float(min(max(n, 0), 1))
        if logarithmic && minValue > 0 {
            return minValue * pow(safeMax / minValue, clamped)
        }
        return minValue + clamped * (safeMax - minValue)
    }

    private func updateFromX(_ x: CGFloat, width: CGFloat) {
        let frac = min(max(x / max(width, 1), 0), 1)
        let raw = normToValue(frac)
        let snapped: Float = logarithmic ? (raw * 100).rounded() / 100 : (raw * 10).rounded() / 10
        let clamped = min(max(snapped, minValue), safeMax)

        if let hit = majorStops.firstIndex(where: { abs(clamped - $0) <= (logarithmic ? 0.06 : 0.05) }) {
            if hit != lastMajorIdx {
                lastMajorIdx = hit
                UISelectionFeedbackGenerator().selectionChanged()
            }
        } else {
            lastMajorIdx = -1
            let bucket = Int((frac * 24).rounded())
            if bucket != lastTickBucket {
                lastTickBucket = bucket
                UISelectionFeedbackGenerator().selectionChanged()
            }
        }
        onValueChange(clamped)
    }

    var body: some View {
        let normalized = valueToNorm(value)
        let isAtDefault = abs(value - defaultValue) < (logarithmic ? 0.05 : 0.04)

        VStack(spacing: 8) {
            HStack {
                Text(leadingLabel)
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(palette.textSecondary)
                Spacer()
                HStack(spacing: 6) {
                    Text(formattedValue)
                        .font(.caption.weight(.bold).monospacedDigit())
                        .foregroundColor(palette.accentText)
                        .padding(.horizontal, 11)
                        .padding(.vertical, 4)
                        .background(Capsule().fill(palette.accent))
                        .shadow(color: palette.accent.opacity(0.35), radius: 8)

                    if !isAtDefault {
                        Button {
                            UISelectionFeedbackGenerator().selectionChanged()
                            onValueChange(defaultValue)
                        } label: {
                            Text("Reset")
                                .font(.system(size: 10, weight: .semibold))
                                .foregroundColor(palette.textPrimary)
                                .padding(.horizontal, 8)
                                .padding(.vertical, 4)
                                .background(Capsule().fill(Color.white.opacity(0.12)))
                        }
                        .buttonStyle(.plain)
                    }
                }
                Spacer()
                Text(trailingLabel)
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(palette.textSecondary)
            }

            GeometryReader { geo in
                let w = max(geo.size.width - 20, 1)
                let activeX = 10 + normalized * w
                let originNorm = bipolarOrigin.map { valueToNorm($0) } ?? 0
                let originX = 10 + originNorm * w

                Canvas { ctx, size in
                    let cy = size.height / 2
                    let trackRect = CGRect(x: 10, y: cy - 3, width: w, height: 6)
                    ctx.fill(Path(roundedRect: trackRect, cornerRadius: 3), with: .color(.white.opacity(0.2)))

                    let fillLeft = min(originX, activeX)
                    let fillWidth = abs(activeX - originX)
                    if fillWidth > 1 {
                        let fillRect = CGRect(x: fillLeft, y: cy - 3, width: fillWidth, height: 6)
                        ctx.fill(Path(roundedRect: fillRect, cornerRadius: 3), with: .color(palette.accent.opacity(0.45)))
                    }

                    let step = w / CGFloat(tickCount)
                    for i in 0...tickCount {
                        let x = 10 + CGFloat(i) * step
                        let isMajor = i % 4 == 0
                        let isOrigin = bipolarOrigin != nil && abs(x - originX) < step * 0.4
                        let th: CGFloat = isOrigin ? 22 : (isMajor ? 15 : 8)
                        var p = Path()
                        p.move(to: CGPoint(x: x, y: cy - th / 2))
                        p.addLine(to: CGPoint(x: x, y: cy + th / 2))
                        let color: Color = {
                            if abs(x - activeX) < step * 0.85 { return palette.accent }
                            if isOrigin { return .white.opacity(0.92) }
                            if isMajor { return .white.opacity(0.55) }
                            return palette.textSecondary.opacity(0.35)
                        }()
                        ctx.stroke(p, with: .color(color), style: StrokeStyle(lineWidth: (isMajor || isOrigin) ? 2 : 1.2, lineCap: .round))
                    }

                    var glow = Path()
                    glow.move(to: CGPoint(x: activeX, y: 2))
                    glow.addLine(to: CGPoint(x: activeX, y: size.height - 2))
                    ctx.stroke(glow, with: .color(palette.accent.opacity(0.32)), style: StrokeStyle(lineWidth: 7, lineCap: .round))

                    var needle = Path()
                    needle.move(to: CGPoint(x: activeX, y: 2))
                    needle.addLine(to: CGPoint(x: activeX, y: size.height - 2))
                    ctx.stroke(needle, with: .color(palette.accent), style: StrokeStyle(lineWidth: 3, lineCap: .round))
                }
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            updateFromX(value.location.x - 10, width: w)
                        }
                )
                .simultaneousGesture(
                    TapGesture(count: 2).onEnded {
                        UISelectionFeedbackGenerator().selectionChanged()
                        onValueChange(defaultValue)
                    }
                )
            }
            .frame(height: 36)
            .prismLiquidGlass(cornerRadius: 14, tint: Color.black, interactive: false, enabled: glassEnabled, intensity: glassIntensity)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
    }
}
