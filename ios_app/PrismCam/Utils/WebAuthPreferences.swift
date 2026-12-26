import Foundation
import Security

/// Cryptographically secure 6-digit (or custom 4–16 char) Web Control Server PIN storage.
enum WebAuthPreferences {
    private static let key = "prismcam_web_access_pin"

    static func getOrCreatePin() -> String {
        if let existing = UserDefaults.standard.string(forKey: key)?.trimmingCharacters(in: .whitespacesAndNewlines),
           existing.count >= 4 {
            return existing
        }
        let fresh = generatePin()
        savePin(fresh)
        return fresh
    }

    static func generatePin() -> String {
        var bytes: UInt32 = 0
        let status = SecRandomCopyBytes(kSecRandomDefault, MemoryLayout<UInt32>.size, &bytes)
        let value = status == errSecSuccess ? (bytes % 1_000_000) : UInt32.random(in: 0..<1_000_000)
        return String(format: "%06u", value)
    }

    @discardableResult
    static func savePin(_ pin: String) -> Bool {
        let clean = pin.trimmingCharacters(in: .whitespacesAndNewlines)
        guard clean.count >= 4 && clean.count <= 16 else { return false }
        UserDefaults.standard.set(clean, forKey: key)
        UserDefaults.standard.synchronize()
        return true
    }

    static func regeneratePin() -> String {
        let fresh = generatePin()
        savePin(fresh)
        return fresh
    }
}
