import Foundation
import AVFoundation

// MARK: - Connection & Source Modes

enum ConnectionMode: String, CaseIterable, Identifiable, Equatable {
    case wifiLAN = "wifi"
    case usbCable = "usb"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .wifiLAN: return "Wi-Fi LAN"
        case .usbCable: return "USB (Cable)"
        }
    }
}

enum StreamSource: String, CaseIterable, Identifiable, Equatable {
    case camera = "camera"
    var id: String { rawValue }
    var label: String { "Camera" }
}

// MARK: - Exact 10 PrismCam Themes (1-to-1 mirror of Android v4.3, Prism Lime default)

enum PrismThemeId: String, CaseIterable, Identifiable, Equatable {
    case prismLime = "PRISM_LIME"
    case rachniCyan = "RACHNI_CYAN"
    case amoledPitch = "AMOLED_PITCH"
    case crimsonStudio = "CRIMSON_STUDIO"
    case cobaltPro = "COBALT_PRO"
    case amberCinema = "AMBER_CINEMA"
    case ultraviolet = "ULTRAVIOLET"
    case emeraldMatrix = "EMERALD_MATRIX"
    case nordicFrost = "NORDIC_FROST"
    case sakuraDark = "SAKURA_DARK"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .prismLime: return "Prism Lime"
        case .rachniCyan: return "Rachni Cyan"
        case .amoledPitch: return "AMOLED Pitch"
        case .crimsonStudio: return "Crimson Studio"
        case .cobaltPro: return "Cobalt Pro"
        case .amberCinema: return "Amber Cinema"
        case .ultraviolet: return "Ultraviolet"
        case .emeraldMatrix: return "Emerald Matrix"
        case .nordicFrost: return "Nordic Frost"
        case .sakuraDark: return "Sakura Dark"
        }
    }

    var bgHex: UInt32 {
        switch self {
        case .prismLime: return 0x0B0D0C
        case .rachniCyan: return 0x1E2022
        case .amoledPitch: return 0x000000
        case .crimsonStudio: return 0x110D0E
        case .cobaltPro: return 0x0B101B
        case .amberCinema: return 0x12100C
        case .ultraviolet: return 0x0F0B16
        case .emeraldMatrix: return 0x09110E
        case .nordicFrost: return 0x1F242D
        case .sakuraDark: return 0x130D11
        }
    }

    var surfaceHex: UInt32 {
        switch self {
        case .prismLime: return 0x151817
        case .rachniCyan: return 0x2B2E31
        case .amoledPitch: return 0x0D0F10
        case .crimsonStudio: return 0x1C1517
        case .cobaltPro: return 0x131B2E
        case .amberCinema: return 0x1C1914
        case .ultraviolet: return 0x191326
        case .emeraldMatrix: return 0x111E19
        case .nordicFrost: return 0x2A303C
        case .sakuraDark: return 0x1E151B
        }
    }

    var borderHex: UInt32 {
        switch self {
        case .prismLime: return 0x262B29
        case .rachniCyan: return 0x3A3E43
        case .amoledPitch: return 0x222528
        case .crimsonStudio: return 0x33262A
        case .cobaltPro: return 0x243252
        case .amberCinema: return 0x332D22
        case .ultraviolet: return 0x2F2447
        case .emeraldMatrix: return 0x1E362C
        case .nordicFrost: return 0x3B4352
        case .sakuraDark: return 0x362430
        }
    }

    var accentHex: UInt32 {
        switch self {
        case .prismLime: return 0xA3E635
        case .rachniCyan: return 0x00BCD4
        case .amoledPitch: return 0xE2E8F0
        case .crimsonStudio: return 0xEF4444
        case .cobaltPro: return 0x3B82F6
        case .amberCinema: return 0xF59E0B
        case .ultraviolet: return 0xA855F7
        case .emeraldMatrix: return 0x10B981
        case .nordicFrost: return 0x88C0D0
        case .sakuraDark: return 0xF43F5E
        }
    }

    var accentTextHex: UInt32 {
        switch self {
        case .crimsonStudio, .cobaltPro, .ultraviolet, .sakuraDark:
            return 0xFFFFFF
        default:
            return 0x0B0D0C
        }
    }

    var sectionAccentHex: UInt32 {
        switch self {
        case .rachniCyan: return 0xD84A7E
        default: return accentHex
        }
    }

    static func fromAny(_ raw: String?) -> PrismThemeId? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        return allCases.first {
            $0.rawValue.caseInsensitiveCompare(trimmed) == .orderedSame ||
            $0.displayName.caseInsensitiveCompare(trimmed) == .orderedSame
        }
    }
}

// MARK: - Resolution, Codec, Bitrate, Focus, Anti-Banding & White Balance

enum StreamResolution: String, CaseIterable, Identifiable, Equatable {
    case hd720 = "720p"
    case fhd1080 = "1080p"
    case qhd1440 = "1440p"
    case uhd4k = "4K"

    var id: String { rawValue }
    var label: String { rawValue }

    var width: Int {
        switch self {
        case .hd720: return 1280
        case .fhd1080: return 1920
        case .qhd1440: return 2560
        case .uhd4k: return 3840
        }
    }

    var height: Int {
        switch self {
        case .hd720: return 720
        case .fhd1080: return 1080
        case .qhd1440: return 1440
        case .uhd4k: return 2160
        }
    }

    /// Strict even-only alignment (NEVER multiple-of-16, so 1920x1080 stays exact 1920x1080).
    static func alignToEven(_ value: Int, min minVal: Int = 320, max maxVal: Int = 3840) -> Int {
        let clamped = Swift.min(Swift.max(value, minVal), maxVal)
        return Swift.max(clamped & ~1, minVal)
    }

    static func fromDimensions(width: Int, height: Int) -> StreamResolution? {
        let lw = Swift.max(width, height)
        let lh = Swift.min(width, height)
        return allCases.first { $0.width == lw && $0.height == lh }
    }
}

enum VideoCodec: String, CaseIterable, Identifiable, Equatable {
    case h264 = "AVC"
    case hevc = "HEVC"
    case mjpeg = "MJPEG"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .h264: return "H.264 / AVC"
        case .hevc: return "HEVC / H.265"
        case .mjpeg: return "MJPEG"
        }
    }

    var shortLabel: String { rawValue }

    var droidCamPath: String {
        switch self {
        case .h264: return "avc"
        case .hevc: return "hevc"
        case .mjpeg: return "jpg"
        }
    }

    var isHardwareEncoded: Bool { self != .mjpeg }

    static func fromWire(_ raw: String?) -> VideoCodec {
        switch raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "hevc", "h265", "h.265": return .hevc
        case "mjpeg", "mjpg", "jpg", "jpeg": return .mjpeg
        default: return .h264
        }
    }
}

enum BitratePreset: Int, CaseIterable, Identifiable, Equatable {
    case auto = -1
    case m8 = 8
    case m16 = 16
    case m28 = 28
    case m45 = 45
    case m60 = 60

    var id: Int { rawValue }
    var label: String {
        self == .auto ? "Auto" : "\(rawValue)M"
    }
}

enum FocusMode: String, CaseIterable, Identifiable, Equatable {
    case auto = "auto"
    case tapLock = "tap_lock"
    case manual = "manual"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Auto"
        case .tapLock: return "Tap + Lock"
        case .manual: return "Pro Manual"
        }
    }

    static func fromWire(_ raw: String?) -> FocusMode {
        switch raw?.lowercased() {
        case "manual": return .manual
        case "tap_lock", "lock": return .tapLock
        default: return .auto
        }
    }
}

enum AntiBandingMode: String, CaseIterable, Identifiable, Equatable {
    case hz50 = "50hz"
    case hz60 = "60hz"
    case auto = "auto"
    case off = "off"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .hz50: return "50 Hz"
        case .hz60: return "60 Hz"
        case .auto: return "Auto"
        case .off: return "Off"
        }
    }

    static func fromWire(_ raw: String?) -> AntiBandingMode {
        switch raw?.lowercased() {
        case "60hz", "60": return .hz60
        case "auto": return .auto
        case "off": return .off
        default: return .hz50
        }
    }
}

enum WhiteBalancePreset: String, CaseIterable, Identifiable, Equatable {
    case auto = "auto"
    case daylight = "daylight"
    case cloudy = "cloudy"
    case tungsten = "tungsten"
    case fluorescent = "fluorescent"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Auto"
        case .daylight: return "Daylight"
        case .cloudy: return "Cloudy"
        case .tungsten: return "Tungsten"
        case .fluorescent: return "Fluorescent"
        }
    }

    var kelvin: Float {
        switch self {
        case .auto: return 5200
        case .daylight: return 5500
        case .cloudy: return 6500
        case .tungsten: return 3200
        case .fluorescent: return 4000
        }
    }

    static func fromWire(_ raw: String?) -> WhiteBalancePreset {
        switch raw?.lowercased() {
        case "daylight": return .daylight
        case "cloudy": return .cloudy
        case "tungsten", "incandescent", "warm": return .tungsten
        case "fluorescent", "cool": return .fluorescent
        default: return .auto
        }
    }
}

// MARK: - Lens, Config & Telemetry

struct CameraLensInfo: Identifiable, Equatable {
    let id: String
    let displayName: String
    let facing: String
    let focalLengthLabel: String
    let supportsHLG10: Bool
}

struct StreamConfig: Equatable {
    var theme: PrismThemeId = .prismLime
    var source: StreamSource = .camera
    var resolution: StreamResolution = .fhd1080
    var useCustomResolution: Bool = false
    var customWidth: Int = 1920
    var customHeight: Int = 1080
    var targetFps: Int = 60
    var codec: VideoCodec = .h264
    var bitrateAuto: Bool = false
    var bitrateMbps: Int = 28
    var jpegQuality: Int = 85
    var hdrEnabled: Bool = false
    var port: Int = 4747
    var mdnsEnabled: Bool = true
    var webControlEnabled: Bool = false // STRICTLY OFF by default
    var webLocalhostOnly: Bool = false
    var webControlPort: Int = 8080
    var landscapeLock: Bool = false
    var selectedCameraId: String = "back"
    var useFrontCamera: Bool = false
    var torchEnabled: Bool = false
    var gridEnabled: Bool = false
    var mirrorEnabled: Bool = false
    var rotate90Enabled: Bool = false
    var oledSaverEnabled: Bool = false
    var micMuted: Bool = true // STRICTLY OFF by default
    var exposureEv: Float = 0.0
    var antiBanding: AntiBandingMode = .hz50
    var whiteBalance: WhiteBalancePreset = .auto
    var focusMode: FocusMode = .auto
    var manualFocusNormalized: Float = 0.25
    var focusLocked: Bool = false
    var exposureLocked: Bool = false
    var pinchToZoomEnabled: Bool = true
    var tapFocusReticleEnabled: Bool = true
    var liquidGlassEnabled: Bool = true
    var liquidGlassIntensity: Double = 0.78
    var zoomRatio: Float = 1.0
    var thermalWarningEnabled: Bool = true
    var connectionMode: ConnectionMode = .wifiLAN

    var activeWidth: Int {
        if useCustomResolution {
            return StreamResolution.alignToEven(Swift.max(customWidth, customHeight), min: 320, max: 3840)
        }
        return resolution.width
    }

    var activeHeight: Int {
        if useCustomResolution {
            return StreamResolution.alignToEven(Swift.min(customWidth, customHeight), min: 240, max: 2160)
        }
        return resolution.height
    }

    var resolutionLabel: String {
        useCustomResolution ? "\(activeWidth)×\(activeHeight)" : resolution.label
    }

    func effectiveBitrateBps(width: Int? = nil, height: Int? = nil, fps: Int? = nil) -> Int {
        let w = width ?? activeWidth
        let h = height ?? activeHeight
        let f = Swift.max(fps ?? targetFps, 15)
        if bitrateAuto {
            let computed = Int64(w) * Int64(h) * Int64(f) / 4
            return Int(Swift.min(Swift.max(computed, 2_000_000), 65_000_000))
        }
        return Swift.min(Swift.max(bitrateMbps, 2), 65) * 1_000_000
    }
}

struct StreamTelemetry: Equatable {
    var deviceModel: String = "iPhone"
    var isStreaming: Bool = false
    var isCameraActive: Bool = false
    var isServerRunning: Bool = false
    var isServerPaused: Bool = false
    var isWebServerRunning: Bool = false
    var webPin: String = ""
    var webActiveSessions: Int = 0
    var isHdrActive: Bool = false
    var activeCodec: VideoCodec = .h264
    var activeFps: Int = 0
    var bitrateMbps: Float = 0
    var latencyMs: Int = 0
    var connectedClients: Int = 0
    var droidCamClients: Int = 0
    var audioClients: Int = 0
    var lastClientIp: String? = nil
    var localIp: String = "0.0.0.0"
    var batteryPercent: Int = 100
    var isCharging: Bool = false
    var isThermalWarning: Bool = false
    var thermalLabel: String = "Normal"
    var hasTorch: Bool = false
    var supportsManualFocus: Bool = true
    var minZoomRatio: Float = 1.0
    var maxZoomRatio: Float = 6.0
    var minExposureEv: Float = -2.0
    var maxExposureEv: Float = 2.0
    var maxSupportedFps: Int = 60
    var hdrSupported: Bool = false
    var hevcSupported: Bool = true
    var hdrStatusNote: String = "Checking HLG10 support..."
    var availableLenses: [CameraLensInfo] = []
    var statusMessage: String = "WAITING"

    func droidCamUrl(port: Int, mode: ConnectionMode, codec: VideoCodec) -> String {
        let host = mode == .usbCable ? "127.0.0.1" : localIp
        return "http://\(host):\(port)/v5/video/\(codec.droidCamPath)"
    }

    func webControlUrl(webPort: Int, mode: ConnectionMode, localhostOnly: Bool) -> String {
        let host = (localhostOnly || mode == .usbCable) ? "127.0.0.1" : localIp
        return "http://\(host):\(webPort)"
    }
}

struct FocusReticleState: Equatable {
    var point: CGPoint = .zero
    var visible: Bool = false
    var locked: Bool = false
    var timestamp: TimeInterval = 0
}
