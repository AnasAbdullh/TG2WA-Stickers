const PACK_NAME_REGEX = /^[a-zA-Z0-9_]{1,64}$/;
const FILE_ID_REGEX = /^[a-zA-Z0-9_-]{10,256}$/;
const UPSTREAM_TIMEOUT_MS = 15 * 1000;
const FILE_DOWNLOAD_TIMEOUT_MS = 25 * 1000;
const REPORT_RATE_WINDOW_MS = 60 * 60 * 1000;
const REPORT_RATE_MAX_REQUESTS = 5;
const MAX_REPORT_BODY_BYTES = 32 * 1024;

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, X-TG2WA-Key, X-App-Key",
};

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

function jsonResponse(body, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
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

function sanitizeText(text) {
  return String(text ?? "")
    .replace(/bot\d{5,}:[A-Za-z0-9_-]{10,}/gi, "bot<REDACTED>")
    .replace(/\b\d{6,12}:[A-Za-z0-9_-]{20,}\b/g, "<REDACTED_TOKEN>");
}

function escapeHtml(str) {
  return String(str || "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;");
}

function getClientIp(request) {
  const cfIp = request.headers.get("cf-connecting-ip")?.trim();
  if (cfIp) return cfIp;

  const rawXff = request.headers.get("x-forwarded-for");
  if (rawXff && rawXff.trim()) {
    const hops = rawXff
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean);
    if (hops.length > 0) {
      return hops[hops.length - 1];
    }
  }
  return "unknown";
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

async function handleGetPack(url, env) {
  const name = url.searchParams.get("name")?.trim() ?? "";
  if (!PACK_NAME_REGEX.test(name)) {
    return jsonResponse(
      {
        ok: false,
        code: "INVALID_PACK_NAME",
        error: "INVALID_PACK_NAME",
        message: "Pack name must match ^[a-zA-Z0-9_]{1,64}$",
      },
      400
    );
  }

  const tgUrl = `https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/getStickerSet?name=${encodeURIComponent(name)}`;
  const tgResp = await fetchWithTimeout(globalThis.fetch, tgUrl, {
    method: "GET",
    cf: { cacheTtl: 300, cacheEverything: false },
  });

  let payload;
  try {
    payload = await tgResp.json();
  } catch {
    return jsonResponse(
      { ok: false, code: "UPSTREAM_INVALID_RESPONSE", error: "UPSTREAM_INVALID_RESPONSE" },
      502
    );
  }

  if (!tgResp.ok || !payload?.ok || !payload?.result) {
    if (tgResp.status === 401 || payload?.error_code === 401) {
      return jsonResponse(
        { ok: false, code: "TELEGRAM_AUTH_FAILED", error: "TELEGRAM_AUTH_FAILED" },
        502
      );
    }
    if (tgResp.status === 429 || payload?.error_code === 429) {
      const retryAfter = String(payload?.parameters?.retry_after ?? 30);
      return jsonResponse(
        { ok: false, code: "RATE_LIMITED", error: "RATE_LIMITED", retry_after: Number(retryAfter) },
        429,
        { "Retry-After": retryAfter }
      );
    }
    if (isStickerSetInvalidError(tgResp, payload)) {
      return jsonResponse(
        {
          ok: false,
          code: "STICKERSET_INVALID",
          error: "Sticker pack not found, deleted, or unsupported.",
        },
        404
      );
    }
    return jsonResponse(
      { ok: false, code: "TELEGRAM_API_ERROR", error: "TELEGRAM_API_ERROR" },
      502
    );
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

  return jsonResponse(normalized, 200, {
    "Cache-Control": "public, max-age=300",
  });
}

async function handleGetFile(url, env) {
  const fileId = url.searchParams.get("file_id")?.trim() ?? "";
  if (!FILE_ID_REGEX.test(fileId)) {
    return jsonResponse({ error: "INVALID_FILE_ID" }, 400);
  }

  const getFileUrl = `https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/getFile?file_id=${encodeURIComponent(fileId)}`;
  const metaResp = await fetchWithTimeout(globalThis.fetch, getFileUrl, { method: "GET" });

  let meta;
  try {
    meta = await metaResp.json();
  } catch {
    return jsonResponse({ error: "UPSTREAM_INVALID_RESPONSE" }, 502);
  }

  if (!metaResp.ok || !meta?.ok) {
    if (metaResp.status === 401 || meta?.error_code === 401) {
      return jsonResponse({ error: "TELEGRAM_AUTH_FAILED" }, 502);
    }
    if (metaResp.status === 429 || meta?.error_code === 429) {
      const retryAfter = String(meta?.parameters?.retry_after ?? 30);
      return jsonResponse(
        { error: "RATE_LIMITED", retry_after: Number(retryAfter) },
        429,
        { "Retry-After": retryAfter }
      );
    }
    const status = metaResp.status === 400 || metaResp.status === 404 ? 404 : 502;
    return jsonResponse({ error: status === 404 ? "FILE_NOT_FOUND" : "TELEGRAM_API_ERROR" }, status);
  }

  const filePath = meta?.result?.file_path;
  if (typeof filePath !== "string" || filePath.trim() === "" || filePath.includes("..")) {
    return jsonResponse({ error: "INVALID_FILE_PATH" }, 502);
  }

  const cleanPath = filePath.replace(/^\/+/, "");
  const downloadUrl = `https://api.telegram.org/file/bot${env.TELEGRAM_BOT_TOKEN}/${cleanPath}`;
  const fileResp = await fetchWithTimeout(
    globalThis.fetch,
    downloadUrl,
    {
      method: "GET",
      cf: { cacheTtl: 86400, cacheEverything: true },
    },
    FILE_DOWNLOAD_TIMEOUT_MS
  );

  if (!fileResp.ok || !fileResp.body) {
    return jsonResponse({ error: "FILE_DOWNLOAD_FAILED" }, fileResp.status === 404 ? 404 : 502);
  }

  const contentType = inferContentType(cleanPath, fileResp.headers.get("Content-Type"));
  const headers = new Headers(CORS_HEADERS);
  headers.set("Content-Type", contentType);
  headers.set("Cache-Control", "public, max-age=86400");
  const contentLength = fileResp.headers.get("Content-Length");
  if (contentLength) {
    headers.set("Content-Length", contentLength);
  }

  return new Response(fileResp.body, {
    status: 200,
    headers,
  });
}

async function readReportJsonBody(request, maxBytes) {
  const declaredLen = Number(request.headers.get("content-length") ?? "0");
  if (Number.isFinite(declaredLen) && declaredLen > maxBytes) {
    const err = new Error("PAYLOAD_TOO_LARGE");
    err.code = "PAYLOAD_TOO_LARGE";
    throw err;
  }

  const rawBuffer = await request.arrayBuffer();
  if (rawBuffer.byteLength > maxBytes) {
    const err = new Error("PAYLOAD_TOO_LARGE");
    err.code = "PAYLOAD_TOO_LARGE";
    throw err;
  }

  const rawText = new TextDecoder("utf-8").decode(rawBuffer).trim();
  const parsed = rawText ? JSON.parse(rawText) : {};
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    const err = new Error("INVALID_JSON");
    err.code = "INVALID_JSON";
    throw err;
  }
  return parsed;
}

async function handleReportError(request, env, reportRateLimits, nowFn) {
  let body;
  try {
    body = await readReportJsonBody(request, MAX_REPORT_BODY_BYTES);
  } catch (err) {
    if (err?.code === "PAYLOAD_TOO_LARGE") {
      return jsonResponse({ ok: false, error: "Payload too large" }, 413);
    }
    return jsonResponse({ ok: false, error: "Invalid JSON payload" }, 400);
  }

  const ip = getClientIp(request);
  if (
    !checkWindowRateLimit(
      reportRateLimits,
      ip,
      nowFn(),
      REPORT_RATE_WINDOW_MS,
      REPORT_RATE_MAX_REQUESTS
    )
  ) {
    return jsonResponse(
      { ok: false, error: "Too many reports. Try again later." },
      429
    );
  }

  const type =
    typeof body.type === "string" && body.type.trim()
      ? sanitizeText(body.type.trim()).slice(0, 40)
      : "UNKNOWN";
  const appVersion =
    typeof body.appVersion === "string" && body.appVersion.trim()
      ? sanitizeText(body.appVersion.trim()).slice(0, 40)
      : "unknown";
  const deviceModel =
    typeof body.deviceModel === "string" && body.deviceModel.trim()
      ? sanitizeText(body.deviceModel.trim()).slice(0, 80)
      : "unknown";
  const androidVersion =
    typeof body.androidVersion === "string" && body.androidVersion.trim()
      ? sanitizeText(body.androidVersion.trim()).slice(0, 40)
      : "unknown";
  const userMessage =
    typeof body.userMessage === "string" ? sanitizeText(body.userMessage.trim()) : "";
  const stackTrace =
    typeof body.stackTrace === "string" ? sanitizeText(body.stackTrace.trim()) : "";

  if (!stackTrace && !userMessage) {
    return jsonResponse({ ok: false, error: "Empty report" }, 400);
  }

  const botToken = env?.BOT_TOKEN || env?.TELEGRAM_BOT_TOKEN;
  const adminChatId = env?.ADMIN_CHAT_ID;
  if (!botToken || !adminChatId) {
    return jsonResponse({ ok: false, error: "Server reporting not configured" }, 500);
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
    globalThis.fetch,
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
    return jsonResponse({ ok: false, error: "Failed to forward report" }, 502);
  }

  return jsonResponse({ ok: true }, 200);
}

export function createFetchHandler(nowFn = () => Date.now()) {
  const reportRateLimits = new Map();

  return async function handleFetch(request, env = {}) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    try {
      if (url.pathname === "/api/report-error") {
        if (request.method !== "POST") {
          return jsonResponse({ error: "METHOD_NOT_ALLOWED" }, 405);
        }
        const configuredKey =
          typeof env.APP_CLIENT_KEY === "string" ? env.APP_CLIENT_KEY.trim() : "";
        const providedKey =
          request.headers.get("X-TG2WA-Key") ?? request.headers.get("X-App-Key");
        if (configuredKey && providedKey !== configuredKey) {
          return jsonResponse({ error: "UNAUTHORIZED" }, 401);
        }
        return await handleReportError(request, env, reportRateLimits, nowFn);
      }

      if (request.method !== "GET") {
        return jsonResponse({ error: "METHOD_NOT_ALLOWED" }, 405);
      }

      if (!env.TELEGRAM_BOT_TOKEN) {
        return jsonResponse({ error: "SERVER_MISCONFIGURED" }, 500);
      }

      if (url.pathname === "/health") {
        return jsonResponse({ status: "ok" }, 200);
      }

      const configuredKey =
        typeof env.APP_CLIENT_KEY === "string" ? env.APP_CLIENT_KEY.trim() : "";
      const providedKey =
        request.headers.get("X-TG2WA-Key") ?? request.headers.get("X-App-Key");
      if (configuredKey && providedKey !== configuredKey) {
        return jsonResponse({ error: "UNAUTHORIZED" }, 401);
      }

      if (url.pathname === "/api/pack") {
        return await handleGetPack(url, env);
      }
      if (url.pathname === "/api/file") {
        return await handleGetFile(url, env);
      }
      return jsonResponse({ error: "NOT_FOUND" }, 404);
    } catch (err) {
      // Never leak upstream URLs containing TELEGRAM_BOT_TOKEN
      if (isTimeoutError(err)) {
        return jsonResponse(
          { ok: false, code: "UPSTREAM_TIMEOUT", error: "UPSTREAM_TIMEOUT" },
          504
        );
      }
      return jsonResponse(
        { ok: false, code: "INTERNAL_ERROR", error: "INTERNAL_ERROR" },
        500
      );
    }
  };
}

export default {
  fetch: createFetchHandler(),
};
