import SwiftUI

/// Adaptive Apple Liquid Glass modifier:
/// - On iOS 26+ built with Xcode 26 SDK (`compiler(>=6.2)`): uses native `.glassEffect(...)`
///   for true dynamic refraction, morphing, and specular glass physics.
/// - On iOS 16–18 (or older Xcode SDKs): falls back cleanly to `.ultraThinMaterial` + tinted
///   glass wash + specular rim stroke + soft depth shadow so every iPhone looks unmistakably Liquid Glass.
struct PrismLiquidGlassModifier: ViewModifier {
    let cornerRadius: CGFloat
    let tint: Color?
    let interactive: Bool
    let enabled: Bool
    let intensity: Double

    @Environment(\.prismPalette) private var palette

    func body(content: Content) -> some View {
        if !enabled {
            content
                .background(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .fill(palette.surface)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .stroke(palette.border, lineWidth: 1)
                )
        } else {
            #if compiler(>=6.2)
            if #available(iOS 26.0, *) {
                let effectiveTint = (tint ?? palette.surface).opacity(0.28 + intensity * 0.25)
                if interactive {
                    content
                        .glassEffect(
                            .regular.tint(effectiveTint).interactive(),
                            in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        )
                } else {
                    content
                        .glassEffect(
                            .regular.tint(effectiveTint),
                            in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        )
                }
            } else {
                fallbackGlass(content: content)
            }
            #else
            fallbackGlass(content: content)
            #endif
        }
    }

    @ViewBuilder
    private func fallbackGlass(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        let wash = (tint ?? palette.surface).opacity(0.26 + intensity * 0.34)
        content
            .background(
                shape
                    .fill(.ultraThinMaterial)
                    .overlay(shape.fill(wash))
            )
            .overlay(
                shape.stroke(
                    LinearGradient(
                        colors: [
                            Color.white.opacity(0.22 * intensity + 0.06),
                            palette.border.opacity(0.65),
                            Color.white.opacity(0.05)
                        ],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ),
                    lineWidth: 0.9
                )
            )
            .shadow(color: Color.black.opacity(0.32), radius: 14, x: 0, y: 6)
    }
}

extension View {
    func prismLiquidGlass(
        cornerRadius: CGFloat = 22,
        tint: Color? = nil,
        interactive: Bool = false,
        enabled: Bool = true,
        intensity: Double = 0.78
    ) -> some View {
        modifier(
            PrismLiquidGlassModifier(
                cornerRadius: cornerRadius,
                tint: tint,
                interactive: interactive,
                enabled: enabled,
                intensity: intensity
            )
        )
    }
}
