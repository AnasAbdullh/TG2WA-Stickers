<div align="center">

# 🎨 TG2WA Stickers
### Telegram to WhatsApp Sticker & Custom Emoji Converter

[![Latest Release](https://img.shields.io/github/v/release/AnasAbdullh/TG2WA-Stickers?style=for-the-badge&color=25D366&logo=github)](https://github.com/AnasAbdullh/TG2WA-Stickers/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/AnasAbdullh/TG2WA-Stickers/total?style=for-the-badge&color=0088CC&logo=android)](https://github.com/AnasAbdullh/TG2WA-Stickers/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/AnasAbdullh/TG2WA-Stickers/releases/latest)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)

**Native Android app (Jetpack Compose + Material 3) paired with a zero-dependency proxy that converts Telegram sticker & emoji packs locally on-device and exports them directly to WhatsApp & WhatsApp Business — zero ads, zero intermediary apps, VPN-free.**

<p>
  <a href="https://github.com/AnasAbdullh/TG2WA-Stickers/releases/latest">
    <img src="https://img.shields.io/badge/⬇️%20Download%20Latest%20APK-v1.1.0-25D366?style=for-the-badge" alt="Download Latest APK" />
  </a>
</p>

</div>

---

## ✨ Highlights

- **🔄 Full Telegram Format Support** — Handles static `.webp`, animated video `.webm`, vector `.tgs`, and custom emoji packs (`t.me/addemoji/...`) via direct links (`ACTION_VIEW`) or Android Share (`ACTION_SEND`).
- **⚡ 100% On-Device Conversion & Auto-Rescue** — Local processing with `FFmpegKit`, `Lottie`, and `WorkManager`. Automatically rescues malformed/0×0 single-frame `.webm` stickers via lossless 2-frame alpha-delta encoding so no sticker gets silently dropped.
- **🌐 VPN-Free & Zero-Config Proxy** — Pre-configured with a stateless Render proxy (`https://tg2wa-proxy.onrender.com`, customizable in Settings) plus a `System DNS → Cloudflare DoH → Google DoH` fallback chain. `TELEGRAM_BOT_TOKEN` never ships inside the APK.
- **📦 Smart WhatsApp Splitting & Compliance** — Automatically separates static and animated stickers, enforces WhatsApp's `3–30` rule (e.g., `31 → 28 + 3`), and generates compliant `96×96` PNG tray icons (`≤ 48 KB`).
- **🔔 Built-in Auto-Update Checker** — Checks GitHub Releases automatically on startup (with **Update** / **Ignore** options) and supports manual checks from Settings.
- **🌍 Bilingual Material 3 UI** — Full **English & Arabic (RTL)** support, offline Room storage, and dual chooser support for **WhatsApp** & **WhatsApp Business**.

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
2. Download **`app-arm64-v8a-release.apk`** (optimized for modern 64-bit Android devices, ~25.8 MB).
3. Install the APK, paste any `https://t.me/addstickers/...` or `https://t.me/addemoji/...` link, and tap **Import**.

---

## 📂 Project Structure

```text
.
├── android/          # Native Kotlin Android app (Jetpack Compose, Room, WorkManager, FFmpegKit, Lottie)
├── render-proxy/     # Zero-dependency Node.js HTTP proxy for Render (recommended)
└── worker/           # Stateless Cloudflare Worker proxy alternative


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

### Signed Release APK (`arm64-v8a` + R8 Shrinking)

1. Create `android/keystore.properties` *(gitignored)*:
```properties
storeFile=keystore/tg2wa-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=tg2wa_release
keyPassword=YOUR_KEY_PASSWORD

```


2. *(Optional)* Override the default proxy URL in `android/local.properties`:
```properties
TG2WA_PROXY_BASE_URL=[https://your-proxy.onrender.com](https://your-proxy.onrender.com)

```


3. Build:
```powershell
.\gradlew.bat testDebugUnitTest assembleRelease --no-daemon --console=plain

```


Output: `android/app/build/outputs/apk/release/app-arm64-v8a-release.apk`

---

## ☁️ Deploying Your Own Proxy

### Option A: Render (`render-proxy/` — Recommended, Zero Dependencies)

1. Deploy `render-proxy/` as a Node Web Service (`node server.mjs`, health check `/health`) using `render-proxy/render.yaml`.
2. Add `TELEGRAM_BOT_TOKEN` (from `@BotFather`) and optionally `APP_CLIENT_KEY` to Render Environment Variables.
3. Run tests locally:
```bash
cd render-proxy
npm test

```



### Option B: Cloudflare Worker (`worker/`)

```bash
cd worker
npm install
npx wrangler secret put TELEGRAM_BOT_TOKEN
npx wrangler deploy

```

---

---
