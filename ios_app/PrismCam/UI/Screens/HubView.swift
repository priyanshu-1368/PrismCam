import SwiftUI
import UIKit

struct HubView: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette

    @State private var copiedUrl = false
    @State private var copiedWeb = false
    @State private var revealWebPin = false

    private var config: StreamConfig { controller.config }
    private var tel: StreamTelemetry { controller.telemetry }
    private var glassOn: Bool { config.liquidGlassEnabled }
    private var glassAmt: Double { config.liquidGlassIntensity }

    private var droidCamUrl: String {
        tel.droidCamUrl(port: config.port, mode: config.connectionMode, codec: config.codec)
    }

    private var webUrl: String {
        tel.webControlUrl(webPort: config.webControlPort, mode: config.connectionMode, localhostOnly: config.webLocalhostOnly)
    }

    var body: some View {
        AmbientBackdrop {
            ScrollView {
                VStack(spacing: 14) {
                    // Header Row (Top-right Liquid Glass Settings button — no bottom nav bar!)
                    HStack(alignment: .center) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("PrismCam Hub")
                                .font(.title2.weight(.bold))
                                .foregroundColor(palette.textPrimary)
                            Text("iOS v1.0 • DroidCam + Liquid Glass")
                                .font(.caption)
                                .foregroundColor(palette.textSecondary)
                        }
                        Spacer()
                        Button {
                            controller.showSettings = true
                        } label: {
                            Image(systemName: "gearshape.fill")
                                .font(.system(size: 18, weight: .semibold))
                                .foregroundColor(palette.textPrimary)
                                .frame(width: 44, height: 44)
                                .prismLiquidGlass(cornerRadius: 22, tint: palette.surface, interactive: true, enabled: glassOn, intensity: glassAmt)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Settings")
                    }

                    // Thermal / Low-Battery Warning Banner
                    if config.thermalWarningEnabled && tel.isThermalWarning {
                        BentoCard(cornerRadius: 18, padding: 14, borderOverride: Color(hex: 0xF59E0B), useGlass: glassOn, glassIntensity: glassAmt) {
                            HStack(spacing: 10) {
                                Image(systemName: "exclamationmark.triangle.fill")
                                    .foregroundColor(Color(hex: 0xF59E0B))
                                Text("Warning: \(tel.thermalLabel) • Battery \(tel.batteryPercent)%. Use OLED Blackout while streaming.")
                                    .font(.caption.monospacedDigit())
                                    .foregroundColor(palette.textPrimary)
                            }
                        }
                    }

                    // Standby / Live / Paused Status Card
                    standbyCard

                    // Wi-Fi LAN | USB (Cable) Segmented Bar
                    HStack(spacing: 6) {
                        ForEach(ConnectionMode.allCases) { mode in
                            let selected = config.connectionMode == mode
                            Button {
                                controller.updateConfig { $0.connectionMode = mode }
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: mode == .wifiLAN ? "wifi" : "cable.connector")
                                        .font(.caption.weight(.bold))
                                    Text(mode.label)
                                        .font(.subheadline.weight(.semibold))
                                }
                                .foregroundColor(selected ? palette.accentText : palette.textSecondary)
                                .frame(maxWidth: .infinity)
                                .frame(height: 40)
                                .background(
                                    RoundedRectangle(cornerRadius: 13, style: .continuous)
                                        .fill(selected ? palette.accent : .clear)
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(5)
                    .prismLiquidGlass(cornerRadius: 18, tint: palette.surface, interactive: false, enabled: glassOn, intensity: glassAmt)

                    // DroidCam Endpoint Card (Wi-Fi QR/IP or USB usbmuxd guidance)
                    endpointCard

                    // Web Control Studio Card (STRICTLY hidden when OFF by default)
                    if config.webControlEnabled {
                        webControlCard
                    }

                    // Client Telemetry Card
                    clientStatusCard
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
                .padding(.bottom, 32)
            }
        }
    }

    private var standbyCard: some View {
        let isPaused = tel.isServerPaused
        let isLive = tel.isStreaming || tel.connectedClients > 0
        let statusColor: Color = isLive ? palette.liveRed : (isPaused ? Color(hex: 0xF59E0B) : (tel.isServerRunning ? palette.accent : Color(hex: 0x64748B)))

        return BentoCard(useGlass: glassOn, glassIntensity: glassAmt) {
            HStack {
                HStack(spacing: 8) {
                    Circle().fill(statusColor).frame(width: 9, height: 9)
                    Text(
                        isLive ? "Streaming Headless • Live" :
                            (isPaused ? "Server Paused" :
                                (tel.isServerRunning ? "Ready • Waiting for PC" : "Starting listener..."))
                    )
                    .font(.headline)
                    .foregroundColor(palette.textPrimary)
                    .lineLimit(1)
                }
                Spacer()
                CodecBadge(label: isLive ? "LIVE" : (isPaused ? "PAUSED" : "SENSOR OFF"), color: statusColor)
            }

            Spacer().frame(height: 10)
            Text(
                isPaused
                    ? "Tap \"Go Ready\" to allow PC connections again"
                    : "\(config.resolutionLabel) • \(config.targetFps) FPS • \(config.codec.shortLabel)\(config.hdrEnabled && config.codec == .hevc ? " HDR" : "")  |  \(tel.batteryPercent)% • \(tel.thermalLabel)"
            )
            .font(.caption.monospacedDigit())
            .foregroundColor(palette.textSecondary)

            Spacer().frame(height: 16)
            HStack(spacing: 8) {
                if isPaused {
                    Button {
                        controller.resumeServer()
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "play.fill")
                            Text("Go Ready / Start Listening")
                                .font(.subheadline.weight(.bold))
                        }
                        .foregroundColor(palette.accentText)
                        .frame(maxWidth: .infinity)
                        .frame(height: 44)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(palette.accent))
                    }
                    .buttonStyle(.plain)
                } else if isLive {
                    Button {
                        controller.openViewfinder()
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "video.fill")
                            Text("Open Viewfinder")
                                .font(.subheadline.weight(.bold))
                        }
                        .foregroundColor(palette.accentText)
                        .frame(maxWidth: .infinity)
                        .frame(height: 44)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(palette.accent))
                    }
                    .buttonStyle(.plain)

                    Button {
                        controller.endLiveAndPause()
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "stop.circle.fill")
                            Text("End Live")
                                .font(.subheadline.weight(.bold))
                        }
                        .foregroundColor(.white)
                        .padding(.horizontal, 16)
                        .frame(height: 44)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(palette.liveRed))
                    }
                    .buttonStyle(.plain)
                } else {
                    Button {
                        controller.updateConfig { $0.micMuted.toggle() }
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: config.micMuted ? "mic.slash.fill" : "mic.fill")
                            Text(config.micMuted ? "Mic Off" : "Mic On")
                                .font(.caption.weight(.semibold))
                        }
                        .foregroundColor(config.micMuted ? palette.textSecondary : palette.accent)
                        .padding(.horizontal, 14)
                        .frame(height: 44)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color.white.opacity(0.08)))
                        .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(config.micMuted ? palette.border : palette.accent.opacity(0.5), lineWidth: 1))
                    }
                    .buttonStyle(.plain)

                    Button {
                        controller.openViewfinder()
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "video.fill")
                            Text("Open Viewfinder")
                                .font(.subheadline.weight(.bold))
                        }
                        .foregroundColor(palette.accentText)
                        .frame(maxWidth: .infinity)
                        .frame(height: 44)
                        .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(palette.accent))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private var endpointCard: some View {
        BentoCard(useGlass: glassOn, glassIntensity: glassAmt) {
            HStack {
                Text(config.connectionMode == .wifiLAN ? "DroidCam Endpoint (LAN)" : "DroidCam USB (Wired)")
                    .font(.headline)
                    .foregroundColor(palette.textPrimary)
                Spacer()
                CodecBadge(label: "\(config.codec.shortLabel) • \(config.port)")
            }
            Spacer().frame(height: 14)

            if config.connectionMode == .wifiLAN {
                HStack(alignment: .center, spacing: 14) {
                    if let qr = QRCodeGenerator.generate(from: droidCamUrl, size: 220) {
                        Image(uiImage: qr)
                            .interpolation(.none)
                            .resizable()
                            .scaledToFit()
                            .frame(width: 112, height: 112)
                            .padding(6)
                            .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(.white))
                    }

                    VStack(spacing: 8) {
                        infoMiniBox(title: "Wi-Fi IP", value: tel.localIp, valueColor: palette.accent)
                        Button {
                            controller.showSettings = true
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 1) {
                                    Text("Port").font(.caption2).foregroundColor(palette.textSecondary)
                                    Text("\(config.port)").font(.subheadline.weight(.bold).monospacedDigit()).foregroundColor(palette.textPrimary)
                                }
                                Spacer()
                                Text("EDIT").font(.caption2.weight(.bold)).foregroundColor(palette.accent)
                            }
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(palette.bg.opacity(0.75)))
                            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
                        }
                        .buttonStyle(.plain)

                        Button {
                            UIPasteboard.general.string = droidCamUrl
                            copiedUrl = true
                            DispatchQueue.main.asyncAfter(deadline: .now() + 1.8) { copiedUrl = false }
                        } label: {
                            HStack(spacing: 6) {
                                Image(systemName: copiedUrl ? "checkmark" : "doc.on.doc")
                                    .font(.caption.weight(.bold))
                                Text(copiedUrl ? "Copied URL" : "Copy URL")
                                    .font(.caption.weight(.bold))
                            }
                            .foregroundColor(copiedUrl ? palette.accentText : palette.textPrimary)
                            .frame(maxWidth: .infinity)
                            .frame(height: 36)
                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(copiedUrl ? palette.accent : Color.white.opacity(0.08)))
                            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(copiedUrl ? palette.accent : palette.border, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                    }
                }
            } else {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 10) {
                        Image(systemName: "cable.connector")
                            .font(.title2)
                            .foregroundColor(palette.accent)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Plug-and-Play USB via usbmuxd")
                                .font(.subheadline.weight(.bold))
                                .foregroundColor(palette.textPrimary)
                            Text("No ADB or Developer Mode required on iPhone.")
                                .font(.caption)
                                .foregroundColor(palette.textSecondary)
                        }
                    }
                    Text("1. Connect iPhone to PC with a USB cable.\n2. Tap \"Trust This Computer\" if prompted.\n3. Open DroidCam PC Client -> select USB (port \(config.port)).")
                        .font(.caption)
                        .foregroundColor(palette.textSecondary)
                        .padding(12)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(palette.bg.opacity(0.75)))
                        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
                }
            }
        }
    }

    private var webControlCard: some View {
        BentoCard(useGlass: glassOn, glassIntensity: glassAmt) {
            VStack(spacing: 10) {
                HStack(spacing: 12) {
                    Image(systemName: "globe")
                        .foregroundColor(palette.accent)
                        .frame(width: 40, height: 40)
                        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(palette.accent.opacity(0.14)))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(config.webLocalhostOnly ? "Web Control (Localhost)" : "Web Control Studio")
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(palette.textPrimary)
                        Text(webUrl)
                            .font(.caption.monospacedDigit())
                            .foregroundColor(palette.accent)
                            .lineLimit(1)
                    }
                    Spacer()
                    Button {
                        UIPasteboard.general.string = webUrl
                        copiedWeb = true
                        DispatchQueue.main.asyncAfter(deadline: .now() + 1.8) { copiedWeb = false }
                    } label: {
                        Text(copiedWeb ? "Copied" : "Copy")
                            .font(.caption.weight(.bold))
                            .foregroundColor(copiedWeb ? palette.accentText : palette.textPrimary)
                            .padding(.horizontal, 12)
                            .frame(height: 32)
                            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(copiedWeb ? palette.accent : Color.white.opacity(0.08)))
                    }
                    .buttonStyle(.plain)
                }

                Button {
                    revealWebPin.toggle()
                } label: {
                    HStack {
                        Text(revealWebPin ? "PIN: \(tel.webPin)" : "PIN: •••••• (tap to reveal)")
                            .font(.caption.weight(.semibold).monospacedDigit())
                            .foregroundColor(revealWebPin ? palette.accent : palette.textSecondary)
                        Spacer()
                        Image(systemName: revealWebPin ? "eye.slash" : "eye")
                            .font(.caption)
                            .foregroundColor(palette.textSecondary)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(palette.bg.opacity(0.75)))
                }
                .buttonStyle(.plain)
            }
        }
    }

    private var clientStatusCard: some View {
        let connected = tel.connectedClients > 0
        return BentoCard(useGlass: glassOn, glassIntensity: glassAmt) {
            HStack(spacing: 12) {
                Image(systemName: "desktopcomputer")
                    .font(.system(size: 20))
                    .foregroundColor(connected ? palette.accent : palette.textSecondary)
                    .frame(width: 44, height: 44)
                    .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(connected ? palette.accent.opacity(0.16) : Color.white.opacity(0.06)))

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Circle().fill(connected ? palette.accent : Color(hex: 0x64748B)).frame(width: 7, height: 7)
                        Text(connected ? "PC Connected" : "Waiting for PC...")
                            .font(.subheadline.weight(.semibold))
                            .foregroundColor(palette.textPrimary)
                            .lineLimit(1)
                    }
                    Text(connected ? "\(tel.lastClientIp ?? "Active") • \(tel.activeCodec.shortLabel)\(tel.isHdrActive ? " HDR" : "")" : "Wi-Fi Bonjour + USB :\(config.port)")
                        .font(.caption.monospacedDigit())
                        .foregroundColor(palette.textSecondary)
                        .lineLimit(1)
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 2) {
                    Text(connected ? "\(tel.activeFps) FPS" : "0 FPS")
                        .font(.subheadline.weight(.bold).monospacedDigit())
                        .foregroundColor(connected ? palette.accent : palette.textSecondary)
                    Text(String(format: "%.1f Mbps", tel.bitrateMbps))
                        .font(.caption.monospacedDigit())
                        .foregroundColor(palette.textSecondary)
                }
            }
        }
    }

    private func infoMiniBox(title: String, value: String, valueColor: Color) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(title).font(.caption2).foregroundColor(palette.textSecondary)
            Text(value).font(.subheadline.weight(.bold).monospacedDigit()).foregroundColor(valueColor).lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(palette.bg.opacity(0.75)))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
    }
}
