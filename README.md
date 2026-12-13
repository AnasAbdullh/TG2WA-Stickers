<div align="center">

# 🎨 TG2WA Stickers
### Telegram to WhatsApp Sticker & Custom Emoji Converter

[![Latest Release](https://img.shields.io/github/v/release/AnasAbdullh/TG2WA-Stickers?style=for-the-badge&color=25D366&logo=github)](https://github.com/AnasAbdullh/TG2WA-Stickers/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/AnasAbdullh/TG2WA-Stickers/total?style=for-the-badge&color=0088CC&logo=android)](https://github.com/AnasAbdullh/TG2WA-Stickers/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/AnasAbdullh/TG2WA-Stickers/releases/latest)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)

**Native Android app (Jetpack Compose + Material 3) paired with a stateless Node.js proxy & Telegram `.wastickers` bot that converts Telegram sticker & emoji packs locally on-device and exports them directly to WhatsApp & WhatsApp Business — zero ads, zero intermediary apps, VPN-free.**

<p>
  <a href="https://github.com/AnasAbdullh/TG2WA-Stickers/releases/latest">
    <img src="https://img.shields.io/badge/⬇️%20Download%20Latest%20APK-v1.4.3-25D366?style=for-the-badge" alt="Download Latest APK" />
  </a>
</p>

</div>

---

## 📸 Screenshots

| Import & WhatsApp Vault | My Packs | Settings |
| :---: | :---: | :---: |
| <img src="docs/screenshots/Screenshot_2026-12-11-16-27-06-974_com.tg2wa.stickers.jpg" alt="Import and WhatsApp Vault screen" width="250" /> | <img src="docs/screenshots/Screenshot_2026-12-11-16-27-10-629_com.tg2wa.stickers.jpg" alt="My Packs screen" width="250" /> | <img src="docs/screenshots/Screenshot_2026-12-11-16-27-14-325_com.tg2wa.stickers.jpg" alt="Settings screen" width="250" /> |

---

## ✨ Highlights

- **🔄 Full Telegram Format Support** — Handles static `.webp`, animated video `.webm`, vector `.tgs`, and custom emoji packs (`t.me/addemoji/...`) via direct links (`ACTION_VIEW`) or Android Share (`ACTION_SEND`).
- **⚡ 100% On-Device Conversion & Auto-Rescue** — Local processing with `FFmpegKit`, `Lottie`, and `WorkManager`. Automatically rescues malformed/0×0 single-frame `.webm` stickers via lossless 2-frame alpha-delta encoding so no sticker gets silently dropped.
- **🚀 Concurrent Multi-Pack Imports** — Import and convert multiple Telegram sticker packs in parallel without waiting one by one.
- **🌐 VPN-Free & Zero-Config Proxy** — Pre-configured with a stateless Render proxy (`https://tg2wa-proxy.onrender.com`, customizable in Settings) plus a `System DNS → Cloudflare DoH → Google DoH` fallback chain. `TELEGRAM_BOT_TOKEN` never ships inside the APK.
- **📦 Smart WhatsApp Splitting & Compliance** — Automatically separates static and animated stickers, enforces WhatsApp's `3–30` rule (e.g., `31 → 28 + 3`), and generates compliant `96×96` PNG tray icons (`≤ 48 KB`).
- **🗂️ WhatsApp Vault & Re-Signer** — Instant cache-first loading of local WhatsApp stickers with quiet background refresh, live white/black outline preview, quick re-signing for even 1–2 stickers (with automatic transparent padding), and safe original deletion via SAF.
- **🎞️ Media Export (PNG / GIF / MP4)** — Export any sticker or pack cleanly to your device Gallery as lossless transparent `.png`, animated `.gif`, or `.mp4`.
- **💾 Full ZIP Backup & Restore** — Export and restore all saved sticker packs, stickers, and metadata in a single portable archive.
- **🤖 Built-in Telegram `.wastickers` Bot** — Companion Render webhook bot for iPhone/cross-platform users (`bot.mjs`) generating `.wastickers` bundles on the fly.
- **🔔 ABI-Aware Auto-Update Checker & Notices** — Checks GitHub Releases cleanly (`arm64-v8a` / `armeabi-v7a` matching), displays localized release notes, and supports dismissible remote banners.
- **🌍 Bilingual Material 3 UI** — Full **English & Arabic (RTL)** support with localized error handling, dark oceanic theme, offline Room storage, and dual chooser support for **WhatsApp** & **WhatsApp Business**.

---

## 🧩 Supported Formats

| Telegram Source | Output Format | Specs & Limits | Engine |
| :--- | :--- | :--- | :--- |
| **Static `.webp`** | Transparent `.webp` | `512×512`, `< 98 KB` | Android Bitmap / WebP |
| **Video `.webm` (VP9 + Alpha)** | Animated `.webp` | `512×512`, `≤ 490 KB`, CFR + Alpha | `FFmpegKit` (`libvpx-vp9` → `libwebp_anim`) |
| **Vector `.tgs` (GZIP Lottie)** | Animated `.webp` | `512×512`, `≤ 490 KB` | `Lottie` + `FFmpegKit` |
| **Custom Emoji (`addemoji`)** | Static / Animated `.webp` | Auto-scaled & padded to `512×512` | Full Pipeline |

---

## 📥 Installation

1. Go to [**Releases**](https://github.com/AnasAbdullh/TG2WA-Stickers/releases/latest).
2. Download the APK matching your device architecture:
   - **`app-arm64-v8a-release.apk`** (64-bit, recommended for modern Android devices — v1.4.1)
   - **`app-armeabi-v7a-release.apk`** (32-bit, for older ARM devices — v1.4.1)
3. Install the APK, paste any `https://t.me/addstickers/...` or `https://t.me/addemoji/...` link, or import images/videos directly from Gallery or File Manager.

---

## 📂 Project Structure

```text
.
├── .github/workflows/ # CI/CD unit tests & automated signed APK releases on v* tags
├── android/           # Native Kotlin Android app (Jetpack Compose, Room, WorkManager, FFmpegKit, Lottie)
├── docs/screenshots/  # App UI screenshots
├── render-proxy/      # Node.js HTTP proxy & .wastickers Telegram bot for Render (recommended)
└── worker/            # Stateless Cloudflare Worker proxy alternative
```

---

## 🛠️ Building from Source

### Prerequisites

* Android Studio / JDK 17+ and Android SDK (`compileSdk 37`, `minSdk 26`, `targetSdk 35`)

### Debug Build & Unit Tests

```powershell
cd android
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon --console=plain
```

### Signed Release APKs (`arm64-v8a` & `armeabi-v7a` + R8 Shrinking)

1. Create `android/keystore.properties` *(gitignored)*:
```properties
storeFile=keystore/tg2wa-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=tg2wa_release
keyPassword=YOUR_KEY_PASSWORD
```

2. *(Optional)* Override the default proxy URL in `android/local.properties`:
```properties
TG2WA_PROXY_BASE_URL=https://your-proxy.onrender.com
```

3. Build:
```powershell
.\gradlew.bat testDebugUnitTest assembleRelease --no-daemon --console=plain
```

Outputs in `android/app/build/outputs/apk/release/`: `app-arm64-v8a-release.apk` and `app-armeabi-v7a-release.apk`.

*(Pushing a `v*` tag automatically runs all unit tests, signs both ABI APKs, and publishes a GitHub Release via `.github/workflows/ci.yml`.)*

---

## ☁️ Deploying Your Own Proxy

### Option A: Render (`render-proxy/` — Recommended)

1. Deploy `render-proxy/` as a Node Web Service (`npm install`, start `node server.mjs`, health check `/health`) using `render-proxy/render.yaml`.
2. Add `TELEGRAM_BOT_TOKEN` (from `@BotFather`) and optionally `APP_CLIENT_KEY`, `WEBHOOK_SECRET`, `WEBHOOK_URL`, `ADMIN_CHAT_ID`, and `GITHUB_TOKEN` to Render Environment Variables.
3. Run tests locally:
```bash
cd render-proxy
npm install
npm test
```

### Option B: Cloudflare Worker (`worker/`)

```bash
cd worker
npm install
npx wrangler secret put TELEGRAM_BOT_TOKEN
npx wrangler deploy
```
