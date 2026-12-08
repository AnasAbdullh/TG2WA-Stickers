import http from "node:http";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { fileURLToPath } from "node:url";
import { createTelegramBot, registerTelegramWebhook } from "./bot.mjs";

const PACK_NAME_REGEX = /^[a-zA-Z0-9_]{1,64}$/;
const FILE_ID_REGEX = /^[a-zA-Z0-9_-]{10,256}$/;
const GITHUB_LATEST_RELEASE_URL =
  "https://api.github.com/repos/AnasAbdullh/TG2WA-Stickers/releases/latest";
const GITHUB_RELEASES_ATOM_URL =
  "https://github.com/AnasAbdullh/TG2WA-Stickers/releases.atom";
const GITHUB_RELEASES_BASE_URL =
  "https://github.com/AnasAbdullh/TG2WA-Stickers/releases";
const RELEASE_CACHE_TTL_MS = 15 * 60 * 1000;
const PACK_CACHE_TTL_MS = 60 * 1000;
const MAX_PACK_CACHE_ENTRIES = 200;
const PACK_RATE_WINDOW_MS = 60 * 1000;
const PACK_RATE_MAX_REQUESTS = 30;
const FILE_RATE_WINDOW_MS = 60 * 1000;
const FILE_RATE_MAX_REQUESTS = 600;
const REPORT_RATE_WINDOW_MS = 60 * 60 * 1000;
const REPORT_RATE_MAX_REQUESTS = 5;
const MAX_REPORT_BODY_BYTES = 32 * 1024;
const UPSTREAM_TIMEOUT_MS = 15 * 1000;
const FILE_DOWNLOAD_TIMEOUT_MS = 25 * 1000;

function isTimeoutError(err) {
  const name = err?.name;
  return name === "TimeoutError" || name === "AbortError";
}

function fetchWithTimeout(fetchImpl, url, init = {}, timeoutMs = UPSTREAM_TIMEOUT_MS) {
  if (!init.signal && typeof AbortSignal?.timeout === "function") {
    return fetchImpl(url, { ...init, signal: AbortSignal.timeout(timeoutMs) });
  }
  return fetchImpl(url, init);
}

function decodeXmlEntities(str) {
  return String(str || "")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/&amp;/g, "&")
    .replace(/&#(\d+);/g, (_, dec) => String.fromCodePoint(Number(dec)))
    .replace(/&#x([0-9a-fA-F]+);/g, (_, hex) => String.fromCodePoint(parseInt(hex, 16)));
}

function cleanAtomChangelog(rawContent) {
  // Decode outer XML-escaped HTML, normalize block breaks to newlines, then strip tags
  const html = decodeXmlEntities(rawContent);
  const withNewlines = html
    .replace(/<br\s*\/?>/gi, "\n")
    .replace(/<\/(p|div|li|h[1-6]|tr)>/gi, "\n")
    .replace(/<li[^>]*>/gi, "- ");
  const stripped = withNewlines.replace(/<[^>]+>/g, "");
  return decodeXmlEntities(stripped)
    .replace(/\r\n/g, "\n")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

function parseLatestAtomEntry(xml) {
  const entryMatch = xml.match(/<entry\b[^>]*>([\s\S]*?)<\/entry>/i);
  if (!entryMatch) return null;
  const entry = entryMatch[1];

  const linkMatch =
    entry.match(/<link\b[^>]*\bhref=["']([^"']+)["'][^>]*>/i) ||
    entry.match(/<link\b[^>]*>([^<]+)<\/link>/i);
  const rawHref = linkMatch ? decodeXmlEntities(linkMatch[1]).trim() : "";

  let tagName = "";
  const tagFromHref = rawHref.match(/\/releases\/tag\/([^/?#]+)/i);
  if (tagFromHref) {
    tagName = decodeURIComponent(tagFromHref[1]).trim();
  }
  if (!tagName) {
    const idMatch = entry.match(/<id\b[^>]*>([\s\S]*?)<\/id>/i);
    if (idMatch) {
      const parts = decodeXmlEntities(idMatch[1]).trim().split("/");
      tagName = parts[parts.length - 1]?.trim() ?? "";
    }
  }
  if (!tagName) return null;

  const titleMatch = entry.match(/<title\b[^>]*>([\s\S]*?)<\/title>/i);
  const title = titleMatch ? decodeXmlEntities(titleMatch[1]).trim() : tagName;

  const contentMatch = entry.match(/<content\b[^>]*>([\s\S]*?)<\/content>/i);
  const changelog = contentMatch ? cleanAtomChangelog(contentMatch[1]) : "";

  const releaseUrl = rawHref || `${GITHUB_RELEASES_BASE_URL}/tag/${encodeURIComponent(tagName)}`;
  const apkUrl = `${GITHUB_RELEASES_BASE_URL}/download/${encodeURIComponent(tagName)}/app-arm64-v8a-release.apk`;

  return {
    version: tagName.replace(/^v/i, ""),
    tagName,
    title: title || tagName,
    changelog,
    apkUrl,
    releaseUrl,
  };
}

async function fetchLatestFromApi(env, fetchImpl) {
  const headers = {
    "User-Agent": "TG2WA-Proxy",
    Accept: "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
  };
  const githubToken = typeof env.GITHUB_TOKEN === "string" ? env.GITHUB_TOKEN.trim() : "";
  if (githubToken) {
    headers.Authorization = `Bearer ${githubToken}`;
  }

  let ghResp;
  try {
    ghResp = await fetchWithTimeout(fetchImpl, GITHUB_LATEST_RELEASE_URL, { method: "GET", headers });
  } catch (err) {
    return { ok: false, status: 502, detail: `api fetch error: ${err?.message || "network"}` };
  }

  if (!ghResp.ok) {
    const bodyText = await ghResp.text().catch(() => "");
    return {
      ok: false,
      status: ghResp.status,
      detail: bodyText.slice(0, 200) || `GitHub API HTTP ${ghResp.status}`,
    };
  }

  let release;
  try {
    release = await ghResp.json();
  } catch {
    return { ok: false, status: 502, detail: "GitHub API returned invalid JSON" };
  }

  const tagName = String(release?.tag_name ?? "").trim();
  if (!tagName) {
    return { ok: false, status: 502, detail: "GitHub API response missing tag_name" };
  }

  const releaseUrl = String(
    release?.html_url ?? `${GITHUB_RELEASES_BASE_URL}/latest`
  );
  return {
    ok: true,
    data: {
      version: tagName.replace(/^v/i, ""),
      tagName,
      title: String(release?.name ?? tagName).trim() || tagName,
      changelog: String(release?.body ?? "").trim(),
      apkUrl: pickApkAssetUrl(release?.assets, releaseUrl),
      releaseUrl,
    },
  };
}

async function fetchLatestFromAtom(fetchImpl) {
  let atomResp;
  try {
    atomResp = await fetchWithTimeout(fetchImpl, GITHUB_RELEASES_ATOM_URL, {
      method: "GET",
      headers: {
        "User-Agent": "TG2WA-Proxy",
        Accept: "application/atom+xml, application/xml, text/xml",
      },
    });
  } catch (err) {
    return { ok: false, status: 502, detail: `atom fetch error: ${err?.message || "network"}` };
  }

  if (!atomResp.ok) {
    return { ok: false, status: atomResp.status, detail: `GitHub Atom HTTP ${atomResp.status}` };
  }

  const xml = await atomResp.text().catch(() => "");
  const parsed = parseLatestAtomEntry(xml);
  if (!parsed) {
    return { ok: false, status: 404, detail: "No <entry> found in releases.atom" };
  }
  return { ok: true, data: parsed };
}

function pickApkAssetUrl(assets, fallbackUrl) {
  const list = Array.isArray(assets) ? assets : [];
  const validApks = list.filter(
    (asset) =>
      typeof asset?.name === "string" &&
      asset.name.toLowerCase().endsWith(".apk") &&
      typeof asset?.browser_download_url === "string" &&
      asset.browser_download_url.length > 0
  );
  const arm64 = validApks.find((asset) =>
    asset.name.toLowerCase().endsWith("arm64-v8a-release.apk")
  );
  return arm64?.browser_download_url ?? validApks[0]?.browser_download_url ?? fallbackUrl;
}

async function handleGetLatestRelease(env, fetchImpl, releaseCache, nowFn, res) {
  const now = nowFn();
  if (releaseCache.data && now - releaseCache.cachedAt < RELEASE_CACHE_TTL_MS) {
    return sendJson(res, 200, releaseCache.data, {
      "Cache-Control": "public, max-age=300",
    });
  }

  const apiResult = await fetchLatestFromApi(env, fetchImpl);
  if (apiResult.ok) {
    releaseCache.data = apiResult.data;
    releaseCache.cachedAt = now;
    return sendJson(res, 200, apiResult.data, {
      "Cache-Control": "public, max-age=300",
    });
  }

  const atomResult = await fetchLatestFromAtom(fetchImpl);
  if (atomResult.ok) {
    releaseCache.data = atomResult.data;
    releaseCache.cachedAt = now;
    return sendJson(res, 200, atomResult.data, {
      "Cache-Control": "public, max-age=300",
    });
  }

  if (releaseCache.data) {
    return sendJson(res, 200, releaseCache.data, {
      "Cache-Control": "public, max-age=60",
      "X-TG2WA-Stale": "1",
    });
  }

  const isNotFound = apiResult.status === 404 && atomResult.status === 404;
  return sendJson(res, isNotFound ? 404 : 502, {
    error: isNotFound ? "NO_RELEASE_FOUND" : "UPSTREAM_GITHUB_ERROR",
    upstreamStatus: apiResult.status,
    detail: `${apiResult.detail}; fallback: ${atomResult.detail}`,
  });
}

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, X-TG2WA-Key",
};

function sendJson(res, status, body, extraHeaders = {}) {
  const json = JSON.stringify(body);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    ...CORS_HEADERS,
    ...extraHeaders,
  });
  res.end(json);
}

function inferContentType(filePath, upstreamContentType) {
  const lower = (filePath || "").toLowerCase();
  if (lower.endsWith(".webp")) return "image/webp";
  if (lower.endsWith(".webm")) return "video/webm";
  if (lower.endsWith(".tgs")) return "application/x-tgsticker";
  if (lower.endsWith(".png")) return "image/png";
  if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
  if (upstreamContentType && upstreamContentType !== "application/octet-stream") {
    return upstreamContentType;
  }
  return "application/octet-stream";
}

function sanitizeLogText(text) {
  return String(text ?? "")
    .replace(/bot\d{5,}:[A-Za-z0-9_-]{10,}/gi, "bot<REDACTED>")
    .replace(/\b\d{6,12}:[A-Za-z0-9_-]{20,}\b/g, "<REDACTED_TOKEN>");
}

function isStickerSetInvalidError(tgResp, payload) {
  const desc = String(payload?.description ?? "").toLowerCase();
  if (
    desc.includes("stickerset_invalid") ||
    desc.includes("sticker set name invalid") ||
    desc.includes("sticker set not found") ||
    desc.includes("bad request: stickerset")
  ) {
    return true;
  }
  return (
    tgResp.status === 400 ||
    tgResp.status === 404 ||
    payload?.error_code === 400 ||
    payload?.error_code === 404
  );
}

async function handleGetPack(url, env, fetchImpl, packCache, nowFn, res) {
  const name = url.searchParams.get("name")?.trim() ?? "";
  if (!PACK_NAME_REGEX.test(name)) {
    return sendJson(res, 400, {
      ok: false,
      code: "INVALID_PACK_NAME",
      error: "Pack name must match ^[a-zA-Z0-9_]{1,64}$",
    });
  }

  const now = nowFn();
  const cacheKey = name.toLowerCase();
  const cached = packCache.get(cacheKey);
  if (cached && now - cached.cachedAt < PACK_CACHE_TTL_MS) {
    return sendJson(res, 200, cached.data, {
      "Cache-Control": "public, max-age=300",
      "X-TG2WA-Cache": "HIT",
    });
  }

  const tgUrl = `https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/getStickerSet?name=${encodeURIComponent(name)}`;
  const tgResp = await fetchWithTimeout(fetchImpl, tgUrl, { method: "GET" });

  let payload;
  try {
    payload = await tgResp.json();
  } catch {
    return sendJson(res, 502, {
      ok: false,
      code: "UPSTREAM_INVALID_RESPONSE",
      error: "UPSTREAM_INVALID_RESPONSE",
    });
  }

  if (!tgResp.ok || !payload?.ok || !payload?.result) {
    if (tgResp.status === 401 || payload?.error_code === 401) {
      return sendJson(res, 502, {
        ok: false,
        code: "TELEGRAM_AUTH_FAILED",
        error: "TELEGRAM_AUTH_FAILED",
      });
    }
    if (tgResp.status === 429 || payload?.error_code === 429) {
      const retryAfter = String(payload?.parameters?.retry_after ?? 30);
      return sendJson(
        res,
        429,
        {
          ok: false,
          code: "RATE_LIMITED",
          error: "RATE_LIMITED",
          retry_after: Number(retryAfter),
        },
        { "Retry-After": retryAfter }
      );
    }
    if (isStickerSetInvalidError(tgResp, payload)) {
      return sendJson(res, 404, {
        ok: false,
        code: "STICKERSET_INVALID",
        error: "Sticker pack not found, deleted, or unsupported.",
      });
    }
    return sendJson(res, 502, {
      ok: false,
      code: "TELEGRAM_API_ERROR",
      error: "TELEGRAM_API_ERROR",
    });
  }

  const set = payload.result;
  const normalized = {
    name: set.name,
    title: set.title,
    sticker_type: set.sticker_type ?? "regular",
    stickers: (set.stickers ?? []).map((s) => ({
      file_id: s.file_id,
      file_unique_id: s.file_unique_id,
      emoji: s.emoji ?? "😀",
      is_animated: Boolean(s.is_animated),
      is_video: Boolean(s.is_video),
      width: s.width ?? 512,
      height: s.height ?? 512,
    })),
  };

  if (packCache.size >= MAX_PACK_CACHE_ENTRIES) {
    for (const [key, entry] of packCache.entries()) {
      if (now - entry.cachedAt >= PACK_CACHE_TTL_MS) {
        packCache.delete(key);
      }
    }
    if (packCache.size >= MAX_PACK_CACHE_ENTRIES) {
      const oldestKey = packCache.keys().next().value;
      if (oldestKey !== undefined) packCache.delete(oldestKey);
    }
  }
  packCache.set(cacheKey, { data: normalized, cachedAt: now });

  return sendJson(res, 200, normalized, {
    "Cache-Control": "public, max-age=300",
  });
}

async function handleGetFile(url, env, fetchImpl, res) {
  const fileId = url.searchParams.get("file_id")?.trim() ?? "";
  if (!FILE_ID_REGEX.test(fileId)) {
    return sendJson(res, 400, { error: "INVALID_FILE_ID" });
  }

  const getFileUrl = `https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/getFile?file_id=${encodeURIComponent(fileId)}`;
  const metaResp = await fetchWithTimeout(fetchImpl, getFileUrl, { method: "GET" });

  let meta;
  try {
    meta = await metaResp.json();
  } catch {
    return sendJson(res, 502, { error: "UPSTREAM_INVALID_RESPONSE" });
  }

  if (!metaResp.ok || !meta?.ok) {
    if (metaResp.status === 401 || meta?.error_code === 401) {
      return sendJson(res, 502, { error: "TELEGRAM_AUTH_FAILED" });
    }
    if (metaResp.status === 429 || meta?.error_code === 429) {
      const retryAfter = String(meta?.parameters?.retry_after ?? 30);
      return sendJson(
        res,
        429,
        { error: "RATE_LIMITED", retry_after: Number(retryAfter) },
        { "Retry-After": retryAfter }
      );
    }
    const status = metaResp.status === 400 || metaResp.status === 404 ? 404 : 502;
    return sendJson(res, status, {
      error: status === 404 ? "FILE_NOT_FOUND" : "TELEGRAM_API_ERROR",
    });
  }

  const filePath = meta?.result?.file_path;
  if (typeof filePath !== "string" || filePath.trim() === "" || filePath.includes("..")) {
    return sendJson(res, 502, { error: "INVALID_FILE_PATH" });
  }

  const cleanPath = filePath.replace(/^\/+/, "");
  const downloadUrl = `https://api.telegram.org/file/bot${env.TELEGRAM_BOT_TOKEN}/${cleanPath}`;
  const fileResp = await fetchWithTimeout(
    fetchImpl,
    downloadUrl,
    { method: "GET" },
    FILE_DOWNLOAD_TIMEOUT_MS
  );

  if (!fileResp.ok || !fileResp.body) {
    return sendJson(res, fileResp.status === 404 ? 404 : 502, {
      error: "FILE_DOWNLOAD_FAILED",
    });
  }

  const contentType = inferContentType(cleanPath, fileResp.headers.get("Content-Type"));
  const headers = {
    ...CORS_HEADERS,
    "Content-Type": contentType,
    "Cache-Control": "public, max-age=86400",
  };
  const contentLength = fileResp.headers.get("Content-Length");
  if (contentLength) {
    headers["Content-Length"] = contentLength;
  }

  res.writeHead(200, headers);
  const nodeStream = Readable.fromWeb(fileResp.body);
  try {
    await pipeline(nodeStream, res);
  } catch {
    if (!nodeStream.destroyed) nodeStream.destroy();
    if (!res.destroyed) res.destroy();
  }
}

function escapeHtml(str) {
  return String(str || "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;");
}

function readJsonBody(req, maxBytes) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let totalBytes = 0;
    let settled = false;

    req.on("data", (chunk) => {
      if (settled) return;
      totalBytes += chunk.length;
      if (totalBytes > maxBytes) {
        settled = true;
        req.resume();
        const err = new Error("PAYLOAD_TOO_LARGE");
        err.code = "PAYLOAD_TOO_LARGE";
        reject(err);
        return;
      }
      chunks.push(chunk);
    });

    req.on("end", () => {
      if (settled) return;
      settled = true;
      try {
        const raw = Buffer.concat(chunks).toString("utf8").trim();
        const parsed = raw ? JSON.parse(raw) : {};
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
          const err = new Error("INVALID_JSON");
          err.code = "INVALID_JSON";
          reject(err);
          return;
        }
        resolve(parsed);
      } catch {
        const err = new Error("INVALID_JSON");
        err.code = "INVALID_JSON";
        reject(err);
      }
    });

    req.on("error", () => {
      if (settled) return;
      settled = true;
      const err = new Error("BODY_READ_ERROR");
      err.code = "BODY_READ_ERROR";
      reject(err);
    });
  });
}

export function getClientIp(req) {
  const rawTrueClientIp = req.headers["true-client-ip"];
  const trueClientIp = Array.isArray(rawTrueClientIp) ? rawTrueClientIp[0] : rawTrueClientIp;
  if (typeof trueClientIp === "string" && trueClientIp.trim()) {
    return trueClientIp.trim();
  }

  const rawCfIp = req.headers["cf-connecting-ip"];
  const cfIp = Array.isArray(rawCfIp) ? rawCfIp[0] : rawCfIp;
  if (typeof cfIp === "string" && cfIp.trim()) {
    return cfIp.trim();
  }

  const rawXff = req.headers["x-forwarded-for"];
  const xffStr = Array.isArray(rawXff) ? rawXff[rawXff.length - 1] : rawXff;
  if (typeof xffStr === "string" && xffStr.trim()) {
    // Use rightmost non-empty proxy-appended IP so client-supplied left entries cannot spoof rate limits
    const hops = xffStr
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean);
    if (hops.length > 0) {
      return hops[hops.length - 1];
    }
  }
  return req.socket?.remoteAddress || "unknown";
}

function checkWindowRateLimit(rateMap, ip, now, windowMs, maxRequests) {
  if (rateMap.size > 500) {
    for (const [key, entry] of rateMap.entries()) {
      if (now - entry.windowStart > windowMs) {
        rateMap.delete(key);
      }
    }
    if (rateMap.size > 5000) {
      const oldest = rateMap.keys().next().value;
      if (oldest !== undefined) rateMap.delete(oldest);
    }
  }
  const existing = rateMap.get(ip);
  if (!existing || now - existing.windowStart > windowMs) {
    rateMap.set(ip, { count: 1, windowStart: now });
    return true;
  }
  if (existing.count >= maxRequests) {
    return false;
  }
  existing.count += 1;
  return true;
}

function checkReportRateLimit(rateMap, ip, now) {
  return checkWindowRateLimit(
    rateMap,
    ip,
    now,
    REPORT_RATE_WINDOW_MS,
    REPORT_RATE_MAX_REQUESTS
  );
}

async function handleReportError(req, env, fetchImpl, rateMap, nowFn, res) {
  let body;
  try {
    body = await readJsonBody(req, MAX_REPORT_BODY_BYTES);
  } catch (err) {
    if (err?.code === "PAYLOAD_TOO_LARGE") {
      return sendJson(res, 413, { ok: false, error: "Payload too large" });
    }
    return sendJson(res, 400, { ok: false, error: "Invalid JSON payload" });
  }

  const ip = getClientIp(req);
  if (!checkReportRateLimit(rateMap, ip, nowFn())) {
    return sendJson(res, 429, {
      ok: false,
      error: "Too many reports. Try again later.",
    });
  }

  const type =
    typeof body.type === "string" && body.type.trim()
      ? body.type.trim().slice(0, 40)
      : "UNKNOWN";
  const appVersion =
    typeof body.appVersion === "string" && body.appVersion.trim()
      ? body.appVersion.trim().slice(0, 40)
      : "unknown";
  const deviceModel =
    typeof body.deviceModel === "string" && body.deviceModel.trim()
      ? body.deviceModel.trim().slice(0, 80)
      : "unknown";
  const androidVersion =
    typeof body.androidVersion === "string" && body.androidVersion.trim()
      ? body.androidVersion.trim().slice(0, 40)
      : "unknown";
  const userMessage = typeof body.userMessage === "string" ? body.userMessage.trim() : "";
  const stackTrace = typeof body.stackTrace === "string" ? body.stackTrace.trim() : "";

  if (!stackTrace && !userMessage) {
    return sendJson(res, 400, { ok: false, error: "Empty report" });
  }

  const botToken = env.BOT_TOKEN || env.TELEGRAM_BOT_TOKEN;
  const adminChatId = env.ADMIN_CHAT_ID;
  if (!botToken || !adminChatId) {
    return sendJson(res, 500, { ok: false, error: "Server reporting not configured" });
  }

  let text = `🚨 <b>TG2WA ${escapeHtml(type)}</b>\n`;
  text += `<b>Version:</b> v${escapeHtml(appVersion)}\n`;
  text += `<b>Device:</b> ${escapeHtml(deviceModel)} (Android ${escapeHtml(androidVersion)})\n\n`;
  if (userMessage) {
    text += `<b>User Note:</b>\n${escapeHtml(userMessage.slice(0, 1000))}\n\n`;
  }
  if (stackTrace) {
    const prefix = "<b>Details:</b>\n<pre>";
    const suffix = "</pre>";
    const maxEscapedLen = Math.max(200, 4096 - text.length - prefix.length - suffix.length);
    let escapedDetails = escapeHtml(stackTrace.slice(0, 2800));
    if (escapedDetails.length > maxEscapedLen) {
      escapedDetails = escapedDetails.slice(0, maxEscapedLen - 3) + "...";
    }
    text += `${prefix}${escapedDetails}${suffix}`;
  }

  const tgRes = await fetchWithTimeout(
    fetchImpl,
    `https://api.telegram.org/bot${botToken}/sendMessage`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        chat_id: adminChatId,
        text,
        parse_mode: "HTML",
        disable_web_page_preview: true,
      }),
    }
  );

  if (!tgRes.ok) {
    return sendJson(res, 502, { ok: false, error: "Failed to forward report" });
  }

  return sendJson(res, 200, { ok: true });
}

export function createRequestHandler(
  env = process.env,
  fetchImpl = globalThis.fetch,
  nowFn = () => Date.now()
) {
  const releaseCache = { data: null, cachedAt: 0 };
  const packCache = new Map();
  const packRateLimits = new Map();
  const fileRateLimits = new Map();
  const reportRateLimits = new Map();
  let warnedUnsetWebhookSecret = false;
  const telegramBot = createTelegramBot(env, fetchImpl, nowFn);

  return async (req, res) => {
    if (req.method === "OPTIONS") {
      res.writeHead(204, CORS_HEADERS);
      res.end();
      return;
    }

    const host = req.headers.host || "localhost";
    const url = new URL(req.url || "/", `http://${host}`);

    try {
      if (url.pathname === "/api/telegram-webhook") {
        if (req.method !== "POST") {
          return sendJson(res, 405, { error: "METHOD_NOT_ALLOWED" });
        }
        const configuredSecret =
          typeof env.WEBHOOK_SECRET === "string" ? env.WEBHOOK_SECRET.trim() : "";
        if (!configuredSecret) {
          if (!warnedUnsetWebhookSecret) {
            warnedUnsetWebhookSecret = true;
            console.warn(
              "[TG2WA Proxy] WEBHOOK_SECRET is unset; rejecting /api/telegram-webhook requests (503)."
            );
          }
          return sendJson(res, 503, { error: "WEBHOOK_SECRET_NOT_CONFIGURED" });
        }
        if (req.headers["x-telegram-bot-api-secret-token"] !== configuredSecret) {
          return sendJson(res, 401, { error: "UNAUTHORIZED" });
        }
        const botToken =
          (typeof env.BOT_TOKEN === "string" && env.BOT_TOKEN.trim()) ||
          (typeof env.TELEGRAM_BOT_TOKEN === "string" && env.TELEGRAM_BOT_TOKEN.trim());
        if (!botToken) {
          return sendJson(res, 500, { error: "SERVER_MISCONFIGURED" });
        }
        let update;
        try {
          update = await readJsonBody(req, 1024 * 1024);
        } catch (err) {
          if (err?.code === "PAYLOAD_TOO_LARGE") {
            return sendJson(res, 413, { ok: false, error: "Payload too large" });
          }
          return sendJson(res, 400, { ok: false, error: "Invalid JSON payload" });
        }
        sendJson(res, 200, { ok: true });
        telegramBot.handleUpdate(update).catch((err) => {
          console.error("Telegram webhook processing error:", err?.message || err);
        });
        return;
      }

      if (url.pathname === "/api/report-error") {
        if (req.method !== "POST") {
          return sendJson(res, 405, { error: "METHOD_NOT_ALLOWED" });
        }
        const configuredKey =
          typeof env.APP_CLIENT_KEY === "string" ? env.APP_CLIENT_KEY.trim() : "";
        if (configuredKey && req.headers["x-tg2wa-key"] !== configuredKey) {
          return sendJson(res, 401, { error: "UNAUTHORIZED" });
        }
        return await handleReportError(req, env, fetchImpl, reportRateLimits, nowFn, res);
      }

      if (req.method !== "GET") {
        return sendJson(res, 405, { error: "METHOD_NOT_ALLOWED" });
      }

      if (url.pathname === "/api/latest-release") {
        const configuredKey =
          typeof env.APP_CLIENT_KEY === "string" ? env.APP_CLIENT_KEY.trim() : "";
        if (configuredKey && req.headers["x-tg2wa-key"] !== configuredKey) {
          return sendJson(res, 401, { error: "UNAUTHORIZED" });
        }
        return await handleGetLatestRelease(env, fetchImpl, releaseCache, nowFn, res);
      }

      if (!env.TELEGRAM_BOT_TOKEN) {
        return sendJson(res, 500, { error: "SERVER_MISCONFIGURED" });
      }

      if (url.pathname === "/health") {
        return sendJson(res, 200, { status: "ok" });
      }

      const configuredKey = typeof env.APP_CLIENT_KEY === "string" ? env.APP_CLIENT_KEY.trim() : "";
      if (configuredKey) {
        const providedKey = req.headers["x-tg2wa-key"];
        if (providedKey !== configuredKey) {
          return sendJson(res, 401, { error: "UNAUTHORIZED" });
        }
      }

      if (url.pathname === "/api/pack") {
        const ip = getClientIp(req);
        if (!checkWindowRateLimit(packRateLimits, ip, nowFn(), PACK_RATE_WINDOW_MS, PACK_RATE_MAX_REQUESTS)) {
          return sendJson(res, 429, {
            ok: false,
            code: "RATE_LIMITED",
            error: "RATE_LIMITED",
          });
        }
        return await handleGetPack(url, env, fetchImpl, packCache, nowFn, res);
      }
      if (url.pathname === "/api/file") {
        const ip = getClientIp(req);
        if (!checkWindowRateLimit(fileRateLimits, ip, nowFn(), FILE_RATE_WINDOW_MS, FILE_RATE_MAX_REQUESTS)) {
          return sendJson(res, 429, {
            ok: false,
            code: "RATE_LIMITED",
            error: "RATE_LIMITED",
          });
        }
        return await handleGetFile(url, env, fetchImpl, res);
      }
      return sendJson(res, 404, { error: "NOT_FOUND" });
    } catch (err) {
      // Never leak upstream URLs containing TELEGRAM_BOT_TOKEN
      console.error(
        `[TG2WA Proxy] ${req.method} ${url.pathname} failed:`,
        sanitizeLogText(err?.message || err)
      );
      if (!res.headersSent) {
        if (isTimeoutError(err)) {
          sendJson(res, 504, {
            ok: false,
            code: "UPSTREAM_TIMEOUT",
            error: "UPSTREAM_TIMEOUT",
          });
        } else {
          sendJson(res, 500, {
            ok: false,
            code: "INTERNAL_ERROR",
            error: "INTERNAL_ERROR",
          });
        }
      } else if (!res.destroyed) {
        res.destroy();
      }
    }
  };
}

export function startServer(port = Number(process.env.PORT) || 3000, env = process.env) {
  const configuredSecret =
    typeof env.WEBHOOK_SECRET === "string" ? env.WEBHOOK_SECRET.trim() : "";
  if (!configuredSecret) {
    console.warn(
      "[TG2WA Proxy] Startup warning: WEBHOOK_SECRET is unset; /api/telegram-webhook will accept requests without secret verification."
    );
  }
  const server = http.createServer(createRequestHandler(env));
  server.listen(port, "0.0.0.0", () => {
    console.log(`TG2WA Render proxy listening on 0.0.0.0:${port}`);
    registerTelegramWebhook(env).catch(() => {});
  });

  const shutdown = (signal) => {
    console.log(`[TG2WA Proxy] Received ${signal}, closing HTTP server gracefully…`);
    const forceTimer = setTimeout(() => process.exit(0), 5000);
    if (typeof forceTimer.unref === "function") forceTimer.unref();
    server.close(() => {
      clearTimeout(forceTimer);
      process.exit(0);
    });
  };
  process.on("SIGTERM", () => shutdown("SIGTERM"));
  process.on("SIGINT", () => shutdown("SIGINT"));
  return server;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  startServer();
}
