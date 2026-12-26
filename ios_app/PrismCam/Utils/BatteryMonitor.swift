import UIKit

final class BatteryMonitor {
    struct Snapshot {
        let percent: Int
        let isCharging: Bool
        let isThermalWarning: Bool
        let thermalLabel: String
    }

    init() {
        UIDevice.current.isBatteryMonitoringEnabled = true
    }

    func read() -> Snapshot {
        let dev = UIDevice.current
        let level = dev.batteryLevel
        let pct = level >= 0 ? Int((level * 100).rounded()) : 100
        let charging = dev.batteryState == .charging || dev.batteryState == .full
        let thermal = ProcessInfo.processInfo.thermalState
        let (warn, label): (Bool, String) = {
            switch thermal {
            case .nominal: return (pct <= 10, "Nominal")
            case .fair: return (pct <= 10, "Warm")
            case .serious: return (true, "High Heat")
            case .critical: return (true, "Critical")
            @unknown default: return (false, "Normal")
            }
        }()
        return Snapshot(percent: pct, isCharging: charging, isThermalWarning: warn, thermalLabel: label)
    }

    static var deviceModelName: String {
        var sysinfo = utsname()
        uname(&sysinfo)
        let mirror = Mirror(reflecting: sysinfo.machine)
        let id = mirror.children.reduce("") { acc, elem in
            guard let v = elem.value as? Int8, v != 0 else { return acc }
            return acc + String(UnicodeScalar(UInt8(v)))
        }
        return id.isEmpty ? UIDevice.current.model : id
    }
}
