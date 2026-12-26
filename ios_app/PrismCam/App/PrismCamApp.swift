import SwiftUI

@main
struct PrismCamApp: App {
    @StateObject private var controller = PrismCamController()

    var body: some Scene {
        WindowGroup {
            let palette = PrismPalette.from(controller.config.theme)
            RootContainerView()
                .environmentObject(controller)
                .environment(\.prismPalette, palette)
                .preferredColorScheme(.dark)
        }
    }
}

private struct RootContainerView: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette

    var body: some View {
        // Mutually exclusive top-level routes guarantee ZERO UI bleed-through across all 10 themes.
        ZStack {
            palette.bg.ignoresSafeArea()

            if !controller.hasCameraPermission {
                PermissionView()
            } else if controller.showViewfinder {
                ViewfinderView()
            } else if controller.showSettings {
                SettingsView()
            } else {
                HubView()
            }
        }
        .onAppear {
            if !controller.hasCameraPermission {
                controller.requestPermissions()
            }
        }
    }
}

private struct PermissionView: View {
    @EnvironmentObject private var controller: PrismCamController
    @Environment(\.prismPalette) private var palette

    var body: some View {
        AmbientBackdrop {
            BentoCard(cornerRadius: 24, padding: 24) {
                VStack(spacing: 14) {
                    Image(systemName: "video.fill")
                        .font(.system(size: 32, weight: .bold))
                        .foregroundColor(palette.accentText)
                        .frame(width: 64, height: 64)
                        .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(palette.accent))

                    Text("PrismCam Permissions")
                        .font(.title3.weight(.bold))
                        .foregroundColor(palette.textPrimary)

                    Text("Camera and optional Microphone access are needed when DroidCam PC Client connects to your iPhone.")
                        .font(.subheadline)
                        .foregroundColor(palette.textSecondary)
                        .multilineTextAlignment(.center)

                    Button {
                        controller.requestPermissions()
                    } label: {
                        Text("Grant Access")
                            .font(.headline.weight(.bold))
                            .foregroundColor(palette.accentText)
                            .frame(maxWidth: .infinity)
                            .frame(height: 48)
                            .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(palette.accent))
                    }
                    .buttonStyle(.plain)
                }
                .frame(maxWidth: .infinity)
            }
            .padding(24)
        }
    }
}
