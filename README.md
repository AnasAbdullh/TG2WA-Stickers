# TG2WA Stickers — Telegram to WhatsApp Sticker & Emoji Converter

**TG2WA** is a native Android application (Jetpack Compose + Material 3) paired with a lightweight stateless proxy (`render-proxy/` or `worker/`) that converts Telegram sticker and custom emoji packs locally on-device and exports them directly to **WhatsApp** and **WhatsApp Business** via WhatsApp's official `StickerContentProvider`—without third-party intermediary apps or ads.

---

## Highlights

- **Supports All Telegram Sticker & Emoji Formats**
  - **Static `.webp`** $\rightarrow$ `512×512` transparent WebP (`< 98 KB`)
  - **Video `.webm` (VP9 + Alpha)** $\rightarrow$ `512×512` Animated WebP (`<= 490 KB`, `libvpx-vp9` alpha preservation + `libwebp_anim` + CFR timing)
  - **Animated Vector `.tgs` (GZIP Lottie)** $\rightarrow$ `512×512` Animated WebP (`<= 490 KB`)
  - **Telegram Custom Emoji Packs (`t.me/addemoji/...`)** & **Sticker Packs (`t.me/addstickers/...`)** via direct links (`ACTION_VIEW`) or Android Share (`ACTION_SEND`).
- **On-Device Processing & Auto-Rescue**
  - All decoding, resizing, adaptive compression, and binary WebP/PNG validation (`WebpInspector`) run locally using `FFmpegKit`, `Lottie`, and `WorkManager`.
  - Automatically rescues single-frame or malformed `0×0` `.webm` stickers via lossless 2-frame alpha-delta encoding so single-frame animated stickers are not dropped, and includes an aggressive `384px`-padded fallback pass for large video stickers.
- **Zero-Config Proxy & VPN-Free Networking**
  - Uses `https://tg2wa-proxy.onrender.com` out of the box (configurable in Settings), with a `System DNS -> Cloudflare DoH -> Google DoH` fallback chain and `65s` cold-start read timeout so it works reliably in restricted networks without a VPN.
  - `TELEGRAM_BOT_TOKEN` never ships inside the Android APK.
- **WhatsApp Compliance & Smart Splitting**
  - Automatically separates static and animated stickers, promotes 1–2 stray static stickers in animated packs, and splits packs over 30 stickers while enforcing WhatsApp's `3..30` rule (e.g., `31 -> 28 + 3`).
  - Generates `96×96` PNG tray icons (`<= 48 KB`) with automatic color quantization when needed.
  - Full **English & Arabic (RTL)** UI, persistent offline Room storage in `filesDir`, and chooser support when both WhatsApp and WhatsApp Business are installed.

---

## Project Structure

```text
.
├── android/          # Native Kotlin Android app (Jetpack Compose, Room, WorkManager, FFmpegKit, Lottie)
├── render-proxy/     # Zero-dependency Node.js HTTP proxy for Render (recommended)
└── worker/           # Stateless Cloudflare Worker proxy alternative
```

---

## Building the Android App

### Prerequisites
- Android Studio / JDK 17+ (or Android Studio JBR) and Android SDK (`compileSdk 37`, `minSdk 26`, `targetSdk 35`)

### Build & Test
```powershell
cd android
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon --console=plain
```

### Signed Release APK
1. Create `android/keystore.properties` (excluded from Git):
   ```properties
   storeFile=keystore/tg2wa-release.jks
   storePassword=YOUR_STORE_PASSWORD
   keyAlias=tg2wa_release
   keyPassword=YOUR_KEY_PASSWORD
   ```
2. Optional: override the proxy URL in `android/local.properties`:
   ```properties
   TG2WA_PROXY_BASE_URL=https://your-proxy.onrender.com
   ```
3. Build:
   ```powershell
   .\gradlew.bat testDebugUnitTest assembleRelease --no-daemon --console=plain
   ```
   Output: `android/app/build/outputs/apk/release/app-release.apk`

---

## Deploying the Proxy

### Option A: Render (`render-proxy/`, Zero Dependencies)
1. Deploy `render-proxy/` as a Node Web Service (`node server.mjs`, health check `/health`) using `render-proxy/render.yaml`.
2. Set `TELEGRAM_BOT_TOKEN` (from `@BotFather`) and optionally `APP_CLIENT_KEY` in Render Environment Variables.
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
