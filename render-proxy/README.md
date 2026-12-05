# TG2WA Render Proxy

Zero-dependency Node.js HTTP proxy (`node:http` + global `fetch`) mirroring the Cloudflare Worker API (`GET /health`, `GET /api/pack`, `GET /api/file`) for regions where `*.workers.dev` is blocked.

## Deploy on Render

1. Push this repository to GitHub (or deploy via Render Blueprint using `render.yaml`).
2. Create a **Web Service** on Render pointing to `render-proxy/`:
   - **Runtime:** Node
   - **Build Command:** *(leave empty)*
   - **Start Command:** `node server.mjs`
   - **Health Check Path:** `/health`
3. Set Environment Variables in Render Dashboard:
   - `TELEGRAM_BOT_TOKEN`: Bot token from `@BotFather` (required)
   - `APP_CLIENT_KEY`: Optional shared header secret checked against `X-TG2WA-Key`
4. Copy your `https://<service>.onrender.com` URL into the Android app's Settings dialog (**Worker Proxy Settings**) or `android/local.properties` (`TG2WA_PROXY_BASE_URL`).

## Local Run & Tests

```bash
cd render-proxy
npm test
TELEGRAM_BOT_TOKEN=your_token npm start
```
