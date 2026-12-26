import Foundation

/// Thread-safe 100-entry wire diagnostics ring buffer for live inspection in Settings -> Diagnostics & Logs.
final class WireDiagnostics: ObservableObject {
    static let shared = WireDiagnostics()
    private static let maxEntries = 100

    private let lock = NSLock()
    private var buffer: [String] = []
    private let formatter: DateFormatter = {
        let df = DateFormatter()
        df.dateFormat = "HH:mm:ss.SSS"
        return df
    }()

    @Published private(set) var logs: [String] = []
    @Published private(set) var hardwareReport: String = "Probing AVFoundation camera formats..."
    @Published private(set) var activeEncoderInfo: String = "Idle (no encoder active)"

    private init() {}

    func log(_ category: String, _ message: String) {
        lock.lock()
        let ts = formatter.string(from: Date())
        let line = "[\(ts)] [\(category)] \(message)"
        if buffer.count >= Self.maxEntries {
            buffer.removeFirst()
        }
        buffer.append(line)
        let snapshot = buffer
        lock.unlock()

        DispatchQueue.main.async { [weak self] in
            self?.logs = snapshot
        }
    }

    func setHardwareReport(_ report: String) {
        DispatchQueue.main.async { [weak self] in
            self?.hardwareReport = report
        }
    }

    func setActiveEncoderInfo(_ info: String) {
        DispatchQueue.main.async { [weak self] in
            self?.activeEncoderInfo = info
        }
    }

    func clear() {
        lock.lock()
        buffer.removeAll()
        lock.unlock()
        DispatchQueue.main.async { [weak self] in
            self?.logs = []
        }
    }

    func dumpText() -> String {
        lock.lock()
        let snapshot = buffer
        lock.unlock()
        var lines = [
            "=== PrismCam iOS v1.0 Wire Diagnostics ===",
            hardwareReport,
            "Encoder: \(activeEncoderInfo)",
            "--- Last \(snapshot.count) Events ---"
        ]
        lines.append(contentsOf: snapshot)
        return lines.joined(separator: "\n")
    }
}
