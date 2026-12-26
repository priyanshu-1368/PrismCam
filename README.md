<div align="center">

<img src="ios_app/PrismCam/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon.png" alt="PrismCam App Icon" width="96" height="96" />

# PrismCam

**Turn your Android or iPhone into a high-FPS, high-bitrate camera &amp; screen-share source for DroidCam PC Client and OBS Studio — complete with an offline, PIN-secured Web Control Studio.**

<p>
  <a href="https://github.com/priyanshu-1368/PrismCam/releases/latest">
    <img src="https://img.shields.io/github/v/release/priyanshu-1368/PrismCam?style=for-the-badge&color=A3E635&labelColor=0B0D0C" alt="Latest Release" />
  </a>
  <a href="https://github.com/priyanshu-1368/PrismCam/actions/workflows/build-apk.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/priyanshu-1368/PrismCam/build-apk.yml?branch=main&style=for-the-badge&label=Android%20APK&labelColor=0B0D0C" alt="Android APK Build Status" />
  </a>
  <a href="https://github.com/priyanshu-1368/PrismCam/actions/workflows/build-ios.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/priyanshu-1368/PrismCam/build-ios.yml?branch=main&style=for-the-badge&label=iOS%20IPA&labelColor=0B0D0C" alt="iOS IPA Build Status" />
  </a>
  <img src="https://img.shields.io/badge/Android-8%E2%80%9317%20(API%2026%E2%80%9337)-3DDC84?style=for-the-badge&labelColor=0B0D0C" alt="Android 8 to 17" />
  <img src="https://img.shields.io/badge/iOS-16%E2%80%9326%2B-0EA5E9?style=for-the-badge&labelColor=0B0D0C" alt="iOS 16 to 26+" />
  <a href="LICENSE">
    <img src="https://img.shields.io/github/license/priyanshu-1368/PrismCam?style=for-the-badge&color=94A3B8&labelColor=0B0D0C" alt="GPL-3.0 License" />
  </a>
</p>

<p>
  <a href="#features">Features</a> &bull;
  <a href="#downloads">Downloads</a> &bull;
  <a href="#setup-guide">Setup Guide</a> &bull;
  <a href="#web-control-studio">Web Control Studio</a> &bull;
  <a href="#build-from-source">Build From Source</a> &bull;
  <a href="#license">License</a>
</p>

</div>

---

## Features

PrismCam ships as two **100% native** mobile apps built directly against low-level platform camera and hardware-encoding APIs — zero cloud relays, zero watermarks, zero subscriptions, and native compatibility with **DroidCam PC Client / OBS Plugin**.

| Capability | Android (`v4.3`) | iOS (`v1.0`) |
| :--- | :--- | :--- |
| **Camera &amp; Encode Engine** | Native `Camera2` API + `MediaCodec` (`H.264` / `HEVC` / `MJPEG`) | `AVFoundation` + `VideoToolbox` Annex-B (`H.264` / `HEVC` / `MJPEG`) |
| **Supported OS** | Android 8.0 (API 26) – Android 17 (API 37, 16 KB page-size aligned) | iOS 16 – iOS 26+ (no paid entitlements required) |
| **UI Design** | Jetpack Compose Material 3 Frosted Glass + 10 Themes | SwiftUI Adaptive Apple Liquid Glass (`.glassEffect` on iOS 26, `.ultraThinMaterial` fallback on iOS 16–18) + 10 Themes |
| **DroidCam PC Transport** | Wi-Fi LAN + USB (`ADB`), mDNS / NSD discovery | Wi-Fi LAN + USB (`usbmuxd`), Bonjour discovery (`_droidcamobs._tcp`, `_droidcam._tcp`) |
| **Codecs &amp; HDR** | `H.264 / AVC`, `HEVC / H.265` (+ `HLG10` 10-bit HDR on Android 13+), `MJPEG` | `H.264 / AVC`, `HEVC / H.265` (+ `HLG10` 10-bit HDR where supported), `MJPEG` |
| **High-FPS &amp; Resolutions** | Hardware-validated `720p@240`, `1080p@120`, `1440p`, `4K`, exact `1920x1080`, collapsible `Custom` | Hardware-validated `720p@240`, `1080p@120`, `1440p`, `4K`, exact `1920x1080`, collapsible `Custom` |
| **Stream Sources** | Multi-Lens Camera + Screen Share (`MediaProjection`) | Multi-Lens Camera (Ultra Wide, Main Wide, Telephoto, Front, External on iOS 17+) |
| **Pro Viewfinder Controls** | `ProRulerSlider` Zoom &amp; EV, Pinch-to-Zoom, Tap-to-Autofocus reticle, Manual Focus, White Balance, `50/60 Hz` Anti-Banding, OLED Blackout | `ProRulerSlider` Zoom &amp; EV, Pinch-to-Zoom, Tap-to-Autofocus reticle, Manual Focus, White Balance, `50/60 Hz` Anti-Banding, OLED Blackout |
| **Stream Ownership** | Phone-side **`End Live`** stop &amp; anti-auto-reconnect pause (`Go Ready`), live QR code Hub | Phone-side **`End Live`** stop &amp; anti-auto-reconnect pause (`Go Ready`), live QR code Hub |
| **Microphone Audio** | Optional AAC-LC 44.1 kHz mono — **strictly OFF by default** | Optional AAC-LC 44.1 kHz mono — **strictly OFF by default** |
| **Web Control Studio** | Offline, **OFF by default**, 6-digit PIN + 32-byte session token, 5-try/60s lockout, Revoke All, Localhost-only bind | Offline, **OFF by default**, 6-digit PIN + 32-byte session token, 5-try/60s lockout, Revoke All, Localhost-only bind |
| **Wire Diagnostics** | 100-event in-memory ring buffer with one-tap copy | 100-event in-memory ring buffer with one-tap copy |

---

## Downloads

Grab the latest prebuilt release packages directly from GitHub Releases:

> **[Download Latest Release — PrismCam (`APK` + `IPA` + `SHA256SUMS.txt`)](https://github.com/priyanshu-1368/PrismCam/releases/latest)**

| Platform | File | Notes |
| :--- | :--- | :--- |
| **Android** (API 26–37) | `PrismCam-Android-v4.3.apk` | Ready to install immediately (no keystore setup required) |
| **iOS** (iOS 16–26+) | `PrismCam-iOS-v1.0.ipa` | Unsigned IPA — sideload with a free Apple ID via Sideloadly / AltStore / SideStore |
| **Checksums** | `SHA256SUMS.txt` | SHA-256 digests for verifying downloaded archives |

---

## Setup Guide

### 1. Android Installation (`PrismCam-Android-v4.3.apk`)
1. Download `PrismCam-Android-v4.3.apk` from the [Latest Release](https://github.com/priyanshu-1368/PrismCam/releases/latest).
2. Open the `.apk` on your phone and allow **Install unknown apps** if prompted.
3. Launch **PrismCam**, grant Camera permission when prompted (Microphone stays muted by default until toggled ON), and leave the app on the **Hub** screen.
4. Connect via **Wi-Fi** (same LAN as your PC, port `4747`) or **USB (ADB)** (enable *Developer Options → USB Debugging* on the phone and connect via cable).

### 2. iOS Installation (`PrismCam-iOS-v1.0.ipa` — No App Store Required)
PrismCam iOS ships with **zero paid-only entitlements**, so it installs cleanly with a **free Apple ID**:

1. Download `PrismCam-iOS-v1.0.ipa` from the [Latest Release](https://github.com/priyanshu-1368/PrismCam/releases/latest).
2. Sideload it using any standard tool:
   - **Sideloadly** (Windows / macOS): drag `PrismCam-iOS-v1.0.ipa`, sign in with your Apple ID, and click **Start**.
   - **AltStore / SideStore**: import the `.ipa` from your iPhone's **Files** app inside the **My Apps** tab.
3. On your iPhone, trust the developer profile under **Settings → General → VPN &amp; Device Management → Developer App → Trust**.
4. Enable **Settings → Privacy &amp; Security → Developer Mode** (required on iOS 16+), then restart if prompted.
5. Launch **PrismCam** and allow Camera and Local Network permissions.

### 3. Connecting to DroidCam PC Client / OBS Studio
- **Default Port:** `4747` (editable in Settings). Close or force-stop the official DroidCam mobile app if it is installed so both apps do not compete for port `4747`.
- **Wi-Fi LAN:** Select your phone from automatic mDNS / Bonjour discovery (`_droidcamobs._tcp` / `_droidcam._tcp`), or enter the IP and port shown on the PrismCam **Hub** screen.
- **USB Wired — Android:** Enable USB Debugging and choose your device in DroidCam PC Client's USB tab (ADB).
- **USB Wired — iOS:** Plug your iPhone into your PC with a Lightning or USB-C cable and tap **Trust This Computer** — Apple's `usbmuxd` forwards directly to `127.0.0.1:4747` with zero extra drivers or debugging toggles.
- **Recommended Codec:** **`H.264 / AVC`** for lowest latency and CPU usage; **`HEVC / H.265`** (with optional `HLG10` HDR) for higher efficiency; **`MJPEG`** for universal fallback.
- **Disconnecting From Your Phone:** Tap the red **`End Live`** button on either the **Hub** or **Viewfinder** screen. PrismCam closes all active sockets, releases the camera hardware, and pauses the listener so the PC client does not immediately hijack the stream back until you tap **`Go Ready`**.

---

## Web Control Studio

Both Android and iOS bundle an offline, zero-dependency **Web Control Studio** served directly from your phone — no internet connection, no external CDNs, and zero MJPEG preview overhead so video FPS stays untouched.

- **Disabled by default** for security.
- Enable it under **Settings → Network &amp; Web Control**, then note the **6-digit Access PIN** (generated via `SecureRandom` / `SecRandomCopyBytes`; editable 4–16 characters).
- Open `http://<PHONE_IP>:8080` in any PC browser on your local network (or enable **Localhost-Only Bind** to restrict access to `127.0.0.1:8080` over USB).
- Enter the PIN to unlock remote controls: lens switching, flip/mirror/rotate, torch, autofocus, manual focus, zoom, exposure (EV), white balance, mic mute, stream source (`Camera` / `Screen Share` on Android), codec (`AVC` / `HEVC` / `MJPEG`), bitrate/JPEG quality, HDR, resolution, FPS, and theme selection.
- Security hardening includes constant-time PIN comparison, random 32-byte session tokens (`HttpOnly; SameSite=Strict` cookie and Bearer header), automatic **60-second IP lockout after 5 failed attempts** (`HTTP 429`), and a one-tap **Revoke All Sessions** control on the phone.

---

<details>
<summary><strong>10 Built-in Studio Themes (Prism Lime Default)</strong></summary>

<br />

Themes are persisted synchronously so your selected palette survives fast app restarts on both Android and iOS.

| Theme | Background | Surface | Accent |
| :--- | :--- | :--- | :--- |
| **Prism Lime** *(default)* | `#0B0D0C` | `#151817` | `#A3E635` |
| **Rachni Cyan** | `#1E2022` | `#2B2E31` | `#00BCD4` |
| **AMOLED Pitch** | `#000000` | `#0D0F10` | `#E2E8F0` |
| **Crimson Studio** | `#110D0E` | `#1C1517` | `#EF4444` |
| **Cobalt Pro** | `#0B101B` | `#131B2E` | `#3B82F6` |
| **Amber Cinema** | `#12100C` | `#1C1914` | `#F59E0B` |
| **Ultraviolet** | `#0F0B16` | `#191326` | `#A855F7` |
| **Emerald Matrix** | `#09110E` | `#111E19` | `#10B981` |
| **Nordic Frost** | `#1F242D` | `#2A303C` | `#88C0D0` |
| **Sakura Dark** | `#130D11` | `#1E151B` | `#F43F5E` |

</details>

## Build From Source

<details>
<summary><strong>Repository Structure &amp; Local Build Commands</strong></summary>

<br />

```text
PrismCam/
├── .github/workflows/
│   ├── build-apk.yml          # Automated Android APK build (API 26–37, Gradle 9.3.1)
│   ├── build-ios.yml          # Automated unsigned iOS IPA build (macos-26-intel, XcodeGen + Xcode 26.6)
│   └── release.yml            # Tag/manual release pipeline (APK + IPA + SHA256SUMS.txt)
├── android_app/               # Native Kotlin / Jetpack Compose / Camera2 / MediaCodec app (v4.3)
│   └── app/src/main/
│       ├── assets/web_control/ # Offline Web Control Studio UI & Material SVG icons
│       └── java/com/prismcam/app/
│           ├── engine/        # Camera2, MediaCodec, ScreenCapture, DroidCam server, WebControlServer
│           ├── model/         # StreamConfig, telemetry, resolutions, themes
│           ├── service/       # Foreground service & lifecycle owner
│           ├── ui/            # HubScreen, ViewfinderScreen, SettingsScreen, theme & components
│           └── util/          # ThemePreferences, WebAuthPreferences, QR, Battery, Network
├── ios_app/                   # Native Swift / SwiftUI / AVFoundation / VideoToolbox app (v1.0)
│   ├── project.yml            # XcodeGen project specification (no checked-in .xcodeproj)
│   └── PrismCam/
│       ├── App/               # App entry point & mutually exclusive root navigation
│       ├── Engine/            # CameraEngine, HardwareVideoEncoder, DroidCamServer, Bonjour, WebControl
│       ├── Models/            # Mirror of Android v4.3 config, telemetry & 10 themes
│       ├── Resources/         # AppIcon asset catalog & bundled offline web_control/
│       ├── UI/                # LiquidGlass modifier, HubView, ViewfinderView, SettingsView
│       └── Utils/             # Synchronous ThemePreferences, Keychain/SecRandom PIN, WireDiagnostics
└── LICENSE                    # GNU General Public License v3.0
```

### Build Android Locally
Requires **JDK 17**, **Android SDK (API 37 or 36)**, and **Gradle 9.3.1** (or Android Studio):

```bash
cd android_app
gradle assembleDebug --no-daemon      # Installable debug APK
gradle assembleRelease --no-daemon    # Minified release build (add your own signing config)
```

Output: `android_app/app/build/outputs/apk/debug/app-debug.apk`

### Build iOS Locally (macOS + Xcode 26)
The Xcode project is generated dynamically from [ios_app/project.yml](ios_app/project.yml) via **XcodeGen**:

```bash
# Install XcodeGen (universal binary release)
curl -fsSL https://github.com/yonaskolb/XcodeGen/releases/latest/download/xcodegen.zip -o /tmp/xcodegen.zip
unzip -q -o /tmp/xcodegen.zip -d /tmp
sudo /tmp/xcodegen/install.sh /usr/local

cd ios_app
xcodegen generate
xcodebuild \
  -project PrismCam.xcodeproj \
  -scheme PrismCam \
  -configuration Release \
  -sdk iphoneos \
  -derivedDataPath build \
  CODE_SIGNING_ALLOWED=NO \
  CODE_SIGNING_REQUIRED=NO \
  CODE_SIGN_IDENTITY="" \
  build

mkdir -p ipa_out/Payload
cp -R build/Build/Products/Release-iphoneos/PrismCam.app ipa_out/Payload/PrismCam.app
(cd ipa_out && zip -r -y ../PrismCam-iOS-v1.0.ipa Payload)
```

### Triggering a Release
Push a tag matching `v*` (for example `git tag v4.4 && git push origin v4.4`) or run **Actions → Release PrismCam (Android APK + iOS IPA) → Run workflow** manually. GitHub Actions builds both platforms, computes `SHA256SUMS.txt`, and publishes the GitHub Release automatically.

</details>

---

## Credits &amp; Acknowledgements

- **[HandyCam (`TomOdellSheetMusic/HandyCam`)](https://github.com/TomOdellSheetMusic/HandyCam)** — reference for the GPL-3.0 DroidCam wire protocol behavior and high-FPS streaming design.
- **[DroidCam / Dev47Apps](https://droidcam.app/)** — for the DroidCam PC Client and OBS Studio Plugin ecosystem.
- **[ZXing](https://github.com/zxing/zxing)** — QR code generation on Android.
- **[XcodeGen](https://github.com/yonaskolb/XcodeGen)** — reproducible Xcode project generation in CI.

## License

PrismCam is free software released under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) for full terms.
