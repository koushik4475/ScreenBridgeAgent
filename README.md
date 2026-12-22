<p align="center">
  <img src="assets/logo.svg" alt="ScreenBridge Agent Logo" width="112" />
</p>

<h1 align="center">ScreenBridge Agent</h1>

<p align="center">
  Lightweight Android Accessibility &amp; HTTP Bridge Agent for reading screen UI hierarchies and dispatching touch gestures over USB and Wi-Fi.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-38BDF8?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-JVM%2017-818CF8?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Release-v1.0.0-10B981?style=flat-square" alt="Release v1.0.0" />
</p>

---

## Download

Get the latest installable APK from the [**GitHub Releases**](https://github.com/koushik4475/ScreenBridgeAgent/releases/latest) page:

- **`ScreenBridgeAgent-v1.0.0.apk`** — Android 8.0+ (API 26+)
- **`ScreenBridgeAgent-v1.0.0.apk.sha256`** — SHA-256 verification checksum

---

## Features

- **Accessibility UI Bridge** — Reads the live screen UI hierarchy via `ScreenBridgeAccessibilityService`.
- **Gesture Dispatch** — Executes touch/navigation gestures over USB (`adb forward`) or local Wi-Fi.
- **Embedded HTTP Server** — Lightweight `BridgeHttpServer` running directly on the device.
- **Adaptive Material 3 UI** — Clean Day/Night interface with a custom ScreenBridge adaptive launcher icon.

---

## Setup & Usage

1. Download and install **`ScreenBridgeAgent-v1.0.0.apk`** on your Android device (allow **Install unknown apps** if prompted).
2. Open **ScreenBridge Agent**.
3. Enable **ScreenBridge Agent** under **Android Settings → Accessibility → Downloaded apps**.
4. Connect over USB or Wi-Fi and interact with the local HTTP bridge endpoint displayed in the app.

---

## Building from Source

### Prerequisites
- **JDK 17**
- **Android SDK** (`compileSdk 34`, `minSdk 26`)

### Build APK
```bash
# Using Gradle (if gradle wrapper is present) or installed Gradle:
gradle assembleDebug
```
The compiled APK is generated at:
```
app/build/outputs/apk/debug/app-debug.apk
```

---

## Project Structure

```text
ScreenBridgeAgent/
├── assets/
│   └── logo.svg
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/koush/screenbridge/
│       │   ├── MainActivity.kt
│       │   ├── BridgeHttpServer.kt
│       │   └── ScreenBridgeAccessibilityService.kt
│       └── res/
│           ├── drawable/
│           ├── mipmap-anydpi-v26/
│           ├── values/
│           └── xml/
├── build.gradle.kts
├── gradle.properties
└── settings.gradle.kts
```

---

## Security Note

This app uses Android's `BIND_ACCESSIBILITY_SERVICE` permission to inspect UI nodes and dispatch gestures. Only use it on **trusted local networks or USB connections**.
