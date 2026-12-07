# TG2WA Render Proxy

Stateless Node.js HTTP proxy (`node:http`, `sharp`, `jszip`) and Telegram `.wastickers` conversion bot (`bot.mjs`) mirroring and extending the Worker API (`GET /health`, `GET /api/pack`, `GET /api/file`, `GET /api/latest-release`, `POST /api/report-error`, `POST /api/telegram-webhook`) for regions where `*.workers.dev` is blocked.

## Deploy on Render

1. Push this repository to GitHub (or deploy via Render Blueprint using `render.yaml`).
2. Create a **Web Service** on Render pointing to `render-proxy/`:
   - **Runtime:** Node
   - **Build Command:** `npm install`
   - **Start Command:** `node server.mjs`
   - **Health Check Path:** `/health`
3. Set Environment Variables in Render Dashboard:
   - `TELEGRAM_BOT_TOKEN`: Bot token from `@BotFather` (required)
   - `APP_CLIENT_KEY`: Optional shared header secret checked against `X-TG2WA-Key`
   - `WEBHOOK_SECRET`: Secret token verified via `X-Telegram-Bot-Api-Secret-Token` on `/api/telegram-webhook`
   - `WEBHOOK_URL`: Public `https://<service>.onrender.com` URL for auto-registering the Telegram bot webhook
   - `ADMIN_CHAT_ID`: Optional Telegram chat ID for user bug/issue reports via `/api/report-error`
   - `GITHUB_TOKEN`: Optional GitHub token for higher `/api/latest-release` API rate limits
4. Copy your `https://<service>.onrender.com` URL into the Android app's Settings dialog (**Worker Proxy Settings**) or `android/local.properties` (`TG2WA_PROXY_BASE_URL`).

## Local Run & Tests

```bash
cd render-proxy
npm install
npm test
TELEGRAM_BOT_TOKEN=your_token npm start
```
