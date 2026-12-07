# TG2WA Cloudflare Worker Proxy

Stateless proxy that keeps `TELEGRAM_BOT_TOKEN` off the Android APK while serving Telegram sticker pack metadata and streaming sticker bytes.

## Endpoints

- `GET /api/pack?name=<pack_name>` — Validates `pack_name` against `^[a-zA-Z0-9_]{1,64}$`, calls Telegram `getStickerSet`, and returns normalized pack metadata JSON.
- `GET /api/file?file_id=<file_id>` — Calls Telegram `getFile` and streams raw sticker bytes directly with `Cache-Control: public, max-age=86400`. Never exposes the bot token or raw Telegram file URL.
- `POST /api/report-error` — Validates `X-TG2WA-Key` (if `APP_CLIENT_KEY` is configured), sanitizes and rate-limits crash/issue reports, and forwards them to Telegram `ADMIN_CHAT_ID`.
- `GET /health` — Health check (`{ "status": "ok" }`).

## Deployment

1. Install dependencies & authenticate with Cloudflare:
   ```bash
   cd worker
   npm install
   npx wrangler login
   ```

2. Configure secrets & variables (`TELEGRAM_BOT_TOKEN` from `@BotFather`, optional `APP_CLIENT_KEY`, and optional `ADMIN_CHAT_ID` for `/api/report-error` forwarding):
   ```bash
   npx wrangler secret put TELEGRAM_BOT_TOKEN
   ```
   *(Optional)* Require an `X-TG2WA-Key` header from clients:
   ```bash
   npx wrangler secret put APP_CLIENT_KEY
   ```
   *(Optional)* Set a Telegram chat ID to receive crash and user issue reports from `POST /api/report-error`:
   ```bash
   npx wrangler secret put ADMIN_CHAT_ID
   ```

3. Run locally for testing:
   ```bash
   npx wrangler dev
   ```

4. Deploy to Cloudflare Workers:
   ```bash
   npx wrangler deploy
   ```

5. Set the deployed Worker URL in `android/local.properties` or `android/app/build.gradle.kts` (`TG2WA_PROXY_BASE_URL`):
   ```properties
   TG2WA_PROXY_BASE_URL=https://tg2wa-sticker-proxy.<your-subdomain>.workers.dev
   ```
