<p align="center">
  <img src="assets/logo.svg" alt="ScreenBridge Agent Logo" width="112" />
</p>

<h1 align="center">ScreenBridge Agent</h1>

<p align="center">
  Secure Android Accessibility &amp; HTTP Bridge Agent with <strong>in-app connection approval notifications</strong>, multi-phone USB support, and automatic GitHub update alerts.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-38BDF8?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-JVM%2017-818CF8?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Release-v1.1.0-10B981?style=flat-square" alt="Release v1.1.0" />
</p>

---

## Download

Get the latest installable APK from the [**GitHub Releases**](https://github.com/koushik4475/ScreenBridgeAgent/releases/latest) page:

- **`ScreenBridgeAgent-v1.1.0.apk`** — Android 8.0+ (API 26+)
- **`ScreenBridgeAgent-v1.1.0.apk.sha256`** — SHA-256 verification checksum

> Installed apps automatically check GitHub Releases and fire an **update notification** when a newer version is published.

---

## What's New in v1.1.0

- **Connection Approval Prompts & Notifications:** Every new client must call `POST /pair` and be explicitly approved (**Allow once**, **Always**, or **Deny**) from the Android notification or inside the app. Unapproved requests to `/tree`, `/tap`, `/swipe`, and `/action` return **`401 Unauthorized`**.
- **256-bit Bearer Token Security:** Tokens are generated with `SecureRandom`, delivered once, and stored hashed (SHA-256) on the device. Revoke any device anytime with one tap.
- **USB-Only by Default:** Binds to `127.0.0.1:8765` until you explicitly toggle **Allow Wi-Fi connections** in the app.
- **Multi-Phone USB Support:** Every device reports a unique `deviceId` (`SB-XXXXXX`) and `model` in `/status`.
- **In-App Update Notifications:** Automatic update checks against GitHub Releases with a one-tap **Download APK** banner and notification.
- **Global Actions Endpoint:** Added `/action?name=back|home|recents`.

---

## Multi-Phone USB Setup

When 2+ Android phones have USB debugging enabled, check their serials and forward each to a separate local port:

```bash
adb devices

adb -s <PHONE_1_SERIAL> forward tcp:8765 tcp:8765
adb -s <PHONE_2_SERIAL> forward tcp:8766 tcp:8765
```

---

## Pairing & API Flow

```bash
# 1. Identify device (no auth required)
curl http://localhost:8765/status

# 2. Request connection approval (triggers notification on phone!)
curl -X POST http://localhost:8765/pair \
  -H "Content-Type: application/json" \
  -d '{"clientName":"My Laptop"}'

# 3. Poll until approved on the phone (receives Bearer token once)
curl "http://localhost:8765/pair/status?requestId=<REQUEST_ID>"

# 4. Call protected endpoints with Bearer token
curl -H "Authorization: Bearer <TOKEN>" http://localhost:8765/tree
curl -H "Authorization: Bearer <TOKEN>" "http://localhost:8765/tap?x=540&y=1200"
curl -H "Authorization: Bearer <TOKEN>" "http://localhost:8765/swipe?x1=500&y1=1600&x2=500&y2=400&duration=300"
curl -H "Authorization: Bearer <TOKEN>" "http://localhost:8765/action?name=home"

# 5. Type / paste text (e.g. into inputs or Termux)
curl -X POST http://localhost:8765/type \
  -H "Authorization: Bearer <TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"text":"pkg update -y","paste":true,"submit":true}'

# 6. Capture screenshot (Android 11+ / API 30+)
curl -H "Authorization: Bearer <TOKEN>" "http://localhost:8765/screenshot?quality=75&maxWidth=1080" -o screen.jpg
```

---

## Building from Source

```bash
gradle assembleDebug
```
Output: `app/build/outputs/apk/debug/app-debug.apk`
