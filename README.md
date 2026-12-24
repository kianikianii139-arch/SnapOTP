# SnapOTP (Offline Camera OTP Scanner & Auto-Paster for Android)

### Download APK
- **[SnapOTP-lite.apk (2.6 MB — Recommended)](https://github.com/kianikianii139-arch/SnapOTP/raw/main/downloads/SnapOTP-lite.apk)** — Fast download, uses Android's built-in Google Play Services OCR engine (needs Wi-Fi once on first scan, then works offline).
- **[SnapOTP-full-offline.apk (48 MB)](https://github.com/kianikianii139-arch/SnapOTP/raw/main/downloads/SnapOTP-full-offline.apk)** — Includes the full bundled offline ML Kit OCR model inside the APK.

Built specifically for **non-PTA / Wi-Fi-only Android phones** that receive OTP verification codes on a second phone.

- **100% Offline & Private** — Bundled Google ML Kit text recognition (`text-recognition:16.0.1`), **no `INTERNET` permission** (explicitly stripped in the merged manifest), and OTP codes stay in memory only (never saved to disk).
- **Floating Bubble Over Any App** — Tap the small draggable button while inside WhatsApp, Google, JazzCash, Easypaisa, SadaPay, NayaPay, or banking apps.
- **Instant Live OCR + Shutter Photo** — Aim your camera at the SMS screen on your other phone to read the code automatically (or tap the shutter button / pick a photo from gallery).
- **Smart Auto-Paste** — Uses an optional Accessibility Service to return directly to the waiting login screen and fill either a single OTP box or split digit boxes (`[ ][ ][ ][ ][ ][ ]`). Always copies to clipboard as a backup with optional 60-second auto-clear.
- **Quick Settings Tile** — Add **Scan OTP** to your notification shade for quick scanning even without the bubble.

## How to Install & Set Up on Your Non-PTA Android Phone

1. Transfer `SnapOTP.apk` to your phone (USB cable, Bluetooth, Nearby Share/Quick Share, or Wi-Fi).
2. Tap `SnapOTP.apk` to install it (allow "Install unknown apps" if asked).
3. Open **SnapOTP** and complete the 3 quick setup steps:
   - **1. Camera Access** → Allow.
   - **2. Floating Bubble** → Enable *"Display over other apps"*.
   - **3. Auto-Paste Service** → Enable **SnapOTP Auto-Paste** in Accessibility settings.
     - *Android 13/14/15 tip*: If Accessibility says *"Restricted setting"*, open **App Info → ⋮ (top-right) → Allow restricted settings**, then return and enable **SnapOTP Auto-Paste**.
4. Tap **Start Floating Bubble**.
5. Open any app asking for an OTP, tap the floating icon, point at the code on your other phone — done!

## Build From Source

```bash
gradle :app:testDebugUnitTest :app:assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`
