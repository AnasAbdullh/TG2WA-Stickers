import http from "node:http";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";

const PACK_NAME_REGEX = /^[a-zA-Z0-9_]{1,64}$/;
const FILE_ID_REGEX = /^[a-zA-Z0-9_-]{10,256}$/;
const GITHUB_LATEST_RELEASE_URL =
  "https://api.github.com/repos/AnasAbdullh/TG2WA-Stickers/releases/latest";
const RELEASE_CACHE_TTL_MS = 15 * 60 * 1000;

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

async function handleGetLatestRelease(fetchImpl, releaseCache, nowFn, res) {
  const now = nowFn();
  if (releaseCache.data && now - releaseCache.cachedAt < RELEASE_CACHE_TTL_MS) {
    return sendJson(res, 200, releaseCache.data, {
      "Cache-Control": "public, max-age=300",
    });
  }

  const ghResp = await fetchImpl(GITHUB_LATEST_RELEASE_URL, {
    method: "GET",
    headers: {
      "User-Agent": "TG2WA-Proxy",
      Accept: "application/vnd.github+json",
    },
  });

  if (!ghResp.ok) {
    const status = ghResp.status === 404 ? 404 : 502;
    return sendJson(res, status, {
      error: ghResp.status === 404 ? "NO_RELEASE_FOUND" : "UPSTREAM_GITHUB_ERROR",
    });
  }

  let release;
  try {
    release = await ghResp.json();
  } catch {
    return sendJson(res, 502, { error: "UPSTREAM_INVALID_RESPONSE" });
  }

  const tagName = String(release?.tag_name ?? "").trim();
  if (!tagName) {
    return sendJson(res, 502, { error: "UPSTREAM_INVALID_RESPONSE" });
  }

  const releaseUrl = String(
    release?.html_url ?? "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/latest"
  );
  const parsed = {
    version: tagName.replace(/^v/i, ""),
    tagName,
    title: String(release?.name ?? tagName).trim() || tagName,
    changelog: String(release?.body ?? "").trim(),
    apkUrl: pickApkAssetUrl(release?.assets, releaseUrl),
    releaseUrl,
  };

  releaseCache.data = parsed;
  releaseCache.cachedAt = now;

  return sendJson(res, 200, parsed, {
    "Cache-Control": "public, max-age=300",
  });
}

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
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

async function handleGetPack(url, env, fetchImpl, res) {
  const name = url.searchParams.get("name")?.trim() ?? "";
  if (!PACK_NAME_REGEX.test(name)) {
    return sendJson(res, 400, {
      error: "INVALID_PACK_NAME",
      message: "Pack name must match ^[a-zA-Z0-9_]{1,64}$",
    });
  }

  const tgUrl = `https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/getStickerSet?name=${encodeURIComponent(name)}`;
  const tgResp = await fetchImpl(tgUrl, { method: "GET" });

  let payload;
  try {
    payload = await tgResp.json();
  } catch {
    return sendJson(res, 502, { error: "UPSTREAM_INVALID_RESPONSE" });
  }

  if (!tgResp.ok || !payload?.ok || !payload?.result) {
    if (tgResp.status === 401 || payload?.error_code === 401) {
      return sendJson(res, 502, { error: "TELEGRAM_AUTH_FAILED" });
    }
    if (tgResp.status === 429 || payload?.error_code === 429) {
      const retryAfter = String(payload?.parameters?.retry_after ?? 30);
      return sendJson(
        res,
        429,
        { error: "RATE_LIMITED", retry_after: Number(retryAfter) },
        { "Retry-After": retryAfter }
      );
    }
    if (tgResp.status === 400 || tgResp.status === 404 || payload?.error_code === 400) {
      const status = tgResp.status === 400 ? 400 : 404;
      return sendJson(res, status, { error: "STICKER_SET_NOT_FOUND" });
    }
    return sendJson(res, 502, { error: "TELEGRAM_API_ERROR" });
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
  const metaResp = await fetchImpl(getFileUrl, { method: "GET" });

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
  const fileResp = await fetchImpl(downloadUrl, { method: "GET" });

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
  nodeStream.on("error", () => {
    if (!res.destroyed) res.destroy();
  });
  nodeStream.pipe(res);
}

export function createRequestHandler(
  env = process.env,
  fetchImpl = globalThis.fetch,
  nowFn = () => Date.now()
) {
  const releaseCache = { data: null, cachedAt: 0 };

  return async (req, res) => {
    if (req.method === "OPTIONS") {
      res.writeHead(204, CORS_HEADERS);
      res.end();
      return;
    }

    if (req.method !== "GET") {
      return sendJson(res, 405, { error: "METHOD_NOT_ALLOWED" });
    }

    const host = req.headers.host || "localhost";
    const url = new URL(req.url || "/", `http://${host}`);

    try {
      if (url.pathname === "/api/latest-release") {
        const configuredKey =
          typeof env.APP_CLIENT_KEY === "string" ? env.APP_CLIENT_KEY.trim() : "";
        if (configuredKey && req.headers["x-tg2wa-key"] !== configuredKey) {
          return sendJson(res, 401, { error: "UNAUTHORIZED" });
        }
        return await handleGetLatestRelease(fetchImpl, releaseCache, nowFn, res);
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
        return await handleGetPack(url, env, fetchImpl, res);
      }
      if (url.pathname === "/api/file") {
        return await handleGetFile(url, env, fetchImpl, res);
      }
      return sendJson(res, 404, { error: "NOT_FOUND" });
    } catch {
      // Never leak upstream URLs containing TELEGRAM_BOT_TOKEN
      if (!res.headersSent) {
        sendJson(res, 500, { error: "INTERNAL_ERROR" });
      } else if (!res.destroyed) {
        res.destroy();
      }
    }
  };
}

export function startServer(port = Number(process.env.PORT) || 3000, env = process.env) {
  const server = http.createServer(createRequestHandler(env));
  server.listen(port, "0.0.0.0", () => {
    console.log(`TG2WA Render proxy listening on 0.0.0.0:${port}`);
  });
  return server;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  startServer();
}
