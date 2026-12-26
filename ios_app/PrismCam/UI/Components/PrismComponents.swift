import SwiftUI

struct AmbientBackdrop<Content: View>: View {
    @Environment(\.prismPalette) private var palette
    let content: Content

    init(@ViewBuilder content: () -> Content) {
        self.content = content()
    }

    var body: some View {
        ZStack {
            // 100% opaque theme base prevents any ghosting or bleed-through across all 10 themes.
            palette.bg.ignoresSafeArea()

            Circle()
                .fill(
                    RadialGradient(
                        colors: [palette.accent.opacity(0.18), .clear],
                        center: .center,
                        startRadius: 10,
                        endRadius: 180
                    )
                )
                .frame(width: 340, height: 340)
                .offset(x: 130, y: -260)
                .blur(radius: 40)
                .allowsHitTesting(false)

            Circle()
                .fill(
                    RadialGradient(
                        colors: [palette.sectionAccent.opacity(0.14), .clear],
                        center: .center,
                        startRadius: 10,
                        endRadius: 180
                    )
                )
                .frame(width: 340, height: 340)
                .offset(x: -140, y: 290)
                .blur(radius: 44)
                .allowsHitTesting(false)

            content
        }
    }
}

struct BentoCard<Content: View>: View {
    @Environment(\.prismPalette) private var palette
    var cornerRadius: CGFloat = 22
    var padding: CGFloat = 16
    var borderOverride: Color? = nil
    var useGlass: Bool = true
    var glassIntensity: Double = 0.78
    let content: Content

    init(
        cornerRadius: CGFloat = 22,
        padding: CGFloat = 16,
        borderOverride: Color? = nil,
        useGlass: Bool = true,
        glassIntensity: Double = 0.78,
        @ViewBuilder content: () -> Content
    ) {
        self.cornerRadius = cornerRadius
        self.padding = padding
        self.borderOverride = borderOverride
        self.useGlass = useGlass
        self.glassIntensity = glassIntensity
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            content
        }
        .padding(padding)
        .prismLiquidGlass(
            cornerRadius: cornerRadius,
            tint: borderOverride ?? palette.surface,
            interactive: false,
            enabled: useGlass,
            intensity: glassIntensity
        )
        .overlay(
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .stroke(borderOverride ?? .clear, lineWidth: borderOverride == nil ? 0 : 1)
        )
    }
}

struct SelectablePill: View {
    @Environment(\.prismPalette) private var palette
    let title: String
    let selected: Bool
    var enabled: Bool = true
    var height: CGFloat = 36
    let action: () -> Void

    var body: some View {
        Button(action: {
            if enabled { action() }
        }) {
            Text(title)
                .font(.caption.weight(selected ? .bold : .semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .foregroundColor(selected && enabled ? palette.accentText : palette.textSecondary)
                .frame(maxWidth: .infinity)
                .frame(height: height)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(selected && enabled ? palette.accent : Color.white.opacity(0.06))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .stroke(selected && enabled ? palette.accent : Color.white.opacity(0.1), lineWidth: 1)
                )
                .opacity(enabled ? 1 : 0.4)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
    }
}

struct CodecBadge: View {
    @Environment(\.prismPalette) private var palette
    let label: String
    var color: Color? = nil

    var body: some View {
        let tint = color ?? palette.accent
        Text(label)
            .font(.system(size: 10, weight: .bold, design: .rounded))
            .monospacedDigit()
            .foregroundColor(tint)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(tint.opacity(0.16))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .stroke(tint.opacity(0.42), lineWidth: 1)
            )
    }
}
