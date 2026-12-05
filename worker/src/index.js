const PACK_NAME_REGEX = /^[a-zA-Z0-9_]{1,64}$/;
const FILE_ID_REGEX = /^[a-zA-Z0-9_-]{10,256}$/;

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, X-TG2WA-Key",
};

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

async function handleGetPack(url, env) {
  const name = url.searchParams.get("name")?.trim() ?? "";
  if (!PACK_NAME_REGEX.test(name)) {
    return jsonResponse(
      { error: "INVALID_PACK_NAME", message: "Pack name must match ^[a-zA-Z0-9_]{1,64}$" },
      400
    );
  }

  const tgUrl = `https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/getStickerSet?name=${encodeURIComponent(name)}`;
  const tgResp = await fetch(tgUrl, {
    method: "GET",
    cf: { cacheTtl: 300, cacheEverything: false },
  });

  let payload;
  try {
    payload = await tgResp.json();
  } catch {
    return jsonResponse({ error: "UPSTREAM_INVALID_RESPONSE" }, 502);
  }

  if (!tgResp.ok || !payload?.ok || !payload?.result) {
    if (tgResp.status === 401 || payload?.error_code === 401) {
      return jsonResponse({ error: "TELEGRAM_AUTH_FAILED" }, 502);
    }
    if (tgResp.status === 429 || payload?.error_code === 429) {
      const retryAfter = String(payload?.parameters?.retry_after ?? 30);
      return jsonResponse(
        { error: "RATE_LIMITED", retry_after: Number(retryAfter) },
        429,
        { "Retry-After": retryAfter }
      );
    }
    if (tgResp.status === 400 || tgResp.status === 404 || payload?.error_code === 400) {
      const status = tgResp.status === 400 ? 400 : 404;
      return jsonResponse({ error: "STICKER_SET_NOT_FOUND" }, status);
    }
    return jsonResponse({ error: "TELEGRAM_API_ERROR" }, 502);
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
  const metaResp = await fetch(getFileUrl, { method: "GET" });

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
  const fileResp = await fetch(downloadUrl, {
    method: "GET",
    cf: { cacheTtl: 86400, cacheEverything: true },
  });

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

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    if (request.method !== "GET") {
      return jsonResponse({ error: "METHOD_NOT_ALLOWED" }, 405);
    }

    if (!env.TELEGRAM_BOT_TOKEN) {
      return jsonResponse({ error: "SERVER_MISCONFIGURED" }, 500);
    }

    const url = new URL(request.url);
    try {
      if (url.pathname === "/health") {
        return jsonResponse({ status: "ok" }, 200);
      }

      const configuredKey = typeof env.APP_CLIENT_KEY === "string" ? env.APP_CLIENT_KEY.trim() : "";
      if (configuredKey && request.headers.get("X-TG2WA-Key") !== configuredKey) {
        return jsonResponse({ error: "UNAUTHORIZED" }, 401);
      }

      if (url.pathname === "/api/pack") {
        return await handleGetPack(url, env);
      }
      if (url.pathname === "/api/file") {
        return await handleGetFile(url, env);
      }
      return jsonResponse({ error: "NOT_FOUND" }, 404);
    } catch {
      // Never leak upstream URLs containing TELEGRAM_BOT_TOKEN
      return jsonResponse({ error: "INTERNAL_ERROR" }, 500);
    }
  },
};
