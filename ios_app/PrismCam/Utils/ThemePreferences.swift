import Foundation

/// Isolated synchronous persistence for the user's selected theme.
/// Read synchronously before the first SwiftUI render so Prism Lime never flashes or overwrites.
enum ThemePreferences {
    private static let key = "prismcam_selected_theme"

    static func loadTheme() -> PrismThemeId {
        let raw = UserDefaults.standard.string(forKey: key)
        return PrismThemeId.fromAny(raw) ?? .prismLime
    }

    static func saveTheme(_ theme: PrismThemeId) {
        UserDefaults.standard.set(theme.rawValue, forKey: key)
        UserDefaults.standard.synchronize()
    }
}
