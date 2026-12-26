import SwiftUI

struct PrismPalette {
    let bg: Color
    let surface: Color
    let border: Color
    let accent: Color
    let accentText: Color
    let sectionAccent: Color
    let textPrimary: Color
    let textSecondary: Color
    let liveRed: Color

    static func from(_ theme: PrismThemeId) -> PrismPalette {
        PrismPalette(
            bg: Color(hex: theme.bgHex),
            surface: Color(hex: theme.surfaceHex),
            border: Color(hex: theme.borderHex),
            accent: Color(hex: theme.accentHex),
            accentText: Color(hex: theme.accentTextHex),
            sectionAccent: Color(hex: theme.sectionAccentHex),
            textPrimary: Color(hex: 0xF8FAFC),
            textSecondary: Color(hex: 0x94A3B8),
            liveRed: Color(hex: 0xEF4444)
        )
    }
}

extension Color {
    init(hex: UInt32, alpha: Double = 1.0) {
        let r = Double((hex >> 16) & 0xFF) / 255.0
        let g = Double((hex >> 8) & 0xFF) / 255.0
        let b = Double(hex & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: alpha)
    }
}

private struct PrismPaletteKey: EnvironmentKey {
    static let defaultValue: PrismPalette = .from(.prismLime)
}

extension EnvironmentValues {
    var prismPalette: PrismPalette {
        get { self[PrismPaletteKey.self] }
        set { self[PrismPaletteKey.self] = newValue }
    }
}
