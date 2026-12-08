import test from "node:test";
import assert from "node:assert/strict";
import worker, { createFetchHandler } from "../src/index.js";

test("rejects invalid pack name with 400", async () => {
  const req = new Request("https://proxy.example/api/pack?name=bad-name!");
  const res = await worker.fetch(req, { TELEGRAM_BOT_TOKEN: "secret_token" });
  assert.equal(res.status, 400);
  const json = await res.json();
  assert.equal(json.error, "INVALID_PACK_NAME");
});

test("proxies pack metadata without exposing bot token", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (url) => {
    assert.ok(String(url).includes("getStickerSet?name=JihadiAziz"));
    return new Response(
      JSON.stringify({
        ok: true,
        result: {
          name: "JihadiAziz",
          title: "Jihadi Aziz",
          sticker_type: "regular",
          stickers: [
            {
              file_id: "CAACAgQAAxkBAAIB",
              file_unique_id: "AgAD123",
              emoji: "😂",
              is_animated: false,
              is_video: true,
              width: 512,
              height: 512,
            },
          ],
        },
      }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    );
  };

  try {
    const req = new Request("https://proxy.example/api/pack?name=JihadiAziz");
    const res = await worker.fetch(req, { TELEGRAM_BOT_TOKEN: "123456:SECRET" });
    assert.equal(res.status, 200);
    const bodyText = await res.text();
    assert.equal(bodyText.includes("123456:SECRET"), false);
    const json = JSON.parse(bodyText);
    assert.equal(json.name, "JihadiAziz");
    assert.equal(json.stickers.length, 1);
    assert.equal(json.stickers[0].is_video, true);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("classifies Telegram 400/404/STICKERSET_INVALID as HTTP 404 and passes AbortSignal timeouts", async () => {
  const originalFetch = globalThis.fetch;
  let sawAbortSignal = false;
  globalThis.fetch = async (_url, init) => {
    sawAbortSignal = init?.signal instanceof AbortSignal;
    return new Response(
      JSON.stringify({ ok: false, error_code: 400, description: "Bad Request: STICKERSET_INVALID" }),
      { status: 400 }
    );
  };

  try {
    const req = new Request("https://proxy.example/api/pack?name=NonExistentPack");
    const res = await worker.fetch(req, { TELEGRAM_BOT_TOKEN: "123456:SECRET" });
    assert.equal(res.status, 404);
    assert.equal(sawAbortSignal, true);
    const json = await res.json();
    assert.deepEqual(json, {
      ok: false,
      code: "STICKERSET_INVALID",
      error: "Sticker pack not found, deleted, or unsupported.",
    });
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("streams file bytes via /api/file with Cache-Control", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (url) => {
    calls.push(String(url));
    if (String(url).includes("getFile?")) {
      return new Response(
        JSON.stringify({ ok: true, result: { file_id: "CAACAgQAAxkBAAIB", file_path: "stickers/file_1.webm" } }),
        { status: 200 }
      );
    }
    return new Response(new Uint8Array([1, 2, 3, 4]), {
      status: 200,
      headers: { "Content-Type": "application/octet-stream", "Content-Length": "4" },
    });
  };

  try {
    const req = new Request("https://proxy.example/api/file?file_id=CAACAgQAAxkBAAIB");
    const res = await worker.fetch(req, { TELEGRAM_BOT_TOKEN: "123456:SECRET" });
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("Content-Type"), "video/webm");
    assert.equal(res.headers.get("Cache-Control"), "public, max-age=86400");
    const bytes = new Uint8Array(await res.arrayBuffer());
    assert.deepEqual(Array.from(bytes), [1, 2, 3, 4]);
    assert.equal(calls.length, 2);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("responds to /health, OPTIONS, 405, and missing token", async () => {
  const healthRes = await worker.fetch(new Request("https://proxy.example/health"), {
    TELEGRAM_BOT_TOKEN: "secret",
  });
  assert.equal(healthRes.status, 200);
  assert.deepEqual(await healthRes.json(), { status: "ok" });

  const optionsRes = await worker.fetch(
    new Request("https://proxy.example/api/pack", { method: "OPTIONS" }),
    {}
  );
  assert.equal(optionsRes.status, 204);

  const postRes = await worker.fetch(
    new Request("https://proxy.example/api/pack", { method: "POST" }),
    { TELEGRAM_BOT_TOKEN: "secret" }
  );
  assert.equal(postRes.status, 405);

  const misconfiguredRes = await worker.fetch(
    new Request("https://proxy.example/api/pack?name=ValidPack"),
    {}
  );
  assert.equal(misconfiguredRes.status, 500);
});

test("enforces optional APP_CLIENT_KEY only when configured", async () => {
  const openRes = await worker.fetch(new Request("https://proxy.example/api/pack?name=bad!"), {
    TELEGRAM_BOT_TOKEN: "secret",
  });
  assert.equal(openRes.status, 400);

  const deniedRes = await worker.fetch(new Request("https://proxy.example/api/pack?name=ValidPack"), {
    TELEGRAM_BOT_TOKEN: "secret",
    APP_CLIENT_KEY: "client_secret",
  });
  assert.equal(deniedRes.status, 401);

  const allowedHealth = await worker.fetch(new Request("https://proxy.example/health"), {
    TELEGRAM_BOT_TOKEN: "secret",
    APP_CLIENT_KEY: "client_secret",
  });
  assert.equal(allowedHealth.status, 200);

  const allowedApi = await worker.fetch(
    new Request("https://proxy.example/api/pack?name=bad!", {
      headers: { "X-TG2WA-Key": "client_secret" },
    }),
    { TELEGRAM_BOT_TOKEN: "secret", APP_CLIENT_KEY: "client_secret" }
  );
  assert.equal(allowedApi.status, 400);
});

test("rejects path traversal and maps 401 and 429 cleanly", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (url) => {
    const s = String(url);
    if (s.includes("getFile?")) {
      return new Response(
        JSON.stringify({ ok: true, result: { file_id: "CAACAgQAAxkBAAIB", file_path: "../etc/passwd" } }),
        { status: 200 }
      );
    }
    if (s.includes("AuthErr")) {
      return new Response(JSON.stringify({ ok: false, error_code: 401 }), { status: 401 });
    }
    return new Response(
      JSON.stringify({ ok: false, error_code: 429, parameters: { retry_after: 12 } }),
      { status: 429 }
    );
  };

  try {
    const travRes = await worker.fetch(
      new Request("https://proxy.example/api/file?file_id=CAACAgQAAxkBAAIB"),
      { TELEGRAM_BOT_TOKEN: "secret" }
    );
    assert.equal(travRes.status, 502);
    assert.equal((await travRes.json()).error, "INVALID_FILE_PATH");

    const authRes = await worker.fetch(
      new Request("https://proxy.example/api/pack?name=AuthErr"),
      { TELEGRAM_BOT_TOKEN: "secret" }
    );
    assert.equal(authRes.status, 502);
    assert.equal((await authRes.json()).error, "TELEGRAM_AUTH_FAILED");

    const rateRes = await worker.fetch(
      new Request("https://proxy.example/api/pack?name=ValidPack"),
      { TELEGRAM_BOT_TOKEN: "secret" }
    );
    assert.equal(rateRes.status, 429);
    assert.equal(rateRes.headers.get("Retry-After"), "12");
    assert.equal((await rateRes.json()).error, "RATE_LIMITED");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("infers .tgs content type cleanly", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (url) => {
    if (String(url).includes("getFile?")) {
      return new Response(
        JSON.stringify({ ok: true, result: { file_id: "CAACAgQAAxkBAAIC", file_path: "stickers/file_2.tgs" } }),
        { status: 200 }
      );
    }
    return new Response(new Uint8Array([31, 139, 8]), { status: 200 });
  };

  try {
    const res = await worker.fetch(
      new Request("https://proxy.example/api/file?file_id=CAACAgQAAxkBAAIC"),
      { TELEGRAM_BOT_TOKEN: "secret" }
    );
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("Content-Type"), "application/x-tgsticker");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("POST /api/report-error validates APP_CLIENT_KEY, sanitizes, rate-limits, and forwards to Telegram", async () => {
  const originalFetch = globalThis.fetch;
  let fakeNow = 10_000_000;
  const forwarded = [];

  globalThis.fetch = async (url, init) => {
    forwarded.push({ url: String(url), init });
    assert.ok(init?.signal instanceof AbortSignal, "expected AbortSignal timeout on sendMessage");
    return new Response(JSON.stringify({ ok: true, result: { message_id: forwarded.length } }), {
      status: 200,
    });
  };

  try {
    const handler = createFetchHandler(() => fakeNow);
    const env = {
      TELEGRAM_BOT_TOKEN: "999:WORKER_TOKEN",
      ADMIN_CHAT_ID: "-10012345",
      APP_CLIENT_KEY: "app_key_123",
    };

    // GET on /api/report-error -> 405
    const getRes = await handler(
      new Request("https://proxy.example/api/report-error", { method: "GET" }),
      env
    );
    assert.equal(getRes.status, 405);

    // Missing/wrong client key -> 401
    const unauthRes = await handler(
      new Request("https://proxy.example/api/report-error", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ userMessage: "Help" }),
      }),
      env
    );
    assert.equal(unauthRes.status, 401);

    // X-App-Key is accepted alongside X-TG2WA-Key; empty report -> 400
    const emptyRes = await handler(
      new Request("https://proxy.example/api/report-error", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-App-Key": "app_key_123" },
        body: JSON.stringify({ userMessage: "   " }),
      }),
      env
    );
    assert.equal(emptyRes.status, 400);

    // 5 reports from same CF-Connecting-IP succeed, token is redacted, HTML escaped
    for (let i = 0; i < 5; i += 1) {
      const okRes = await handler(
        new Request("https://proxy.example/api/report-error", {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "X-TG2WA-Key": "app_key_123",
            "CF-Connecting-IP": "1.2.3.4",
          },
          body: JSON.stringify({
            type: "USER_ISSUE",
            appVersion: "1.3.0",
            deviceModel: "Pixel 8",
            androidVersion: "14",
            userMessage: `Issue #${i} <script> bot123456:SECRET_ABC_TOKEN_XYZ`,
            stackTrace: "IllegalStateException at Test.kt:1",
          }),
        }),
        env
      );
      assert.equal(okRes.status, 200);
      assert.deepEqual(await okRes.json(), { ok: true });
    }

    assert.equal(forwarded.length, 5);
    assert.ok(forwarded[0].url.includes("/bot999:WORKER_TOKEN/sendMessage"));
    const payload = JSON.parse(forwarded[0].init.body);
    assert.equal(payload.chat_id, "-10012345");
    assert.equal(payload.parse_mode, "HTML");
    assert.ok(payload.text.includes("&lt;script&gt;"));
    assert.ok(!payload.text.includes("SECRET_ABC_TOKEN_XYZ"));

    // 6th request within 1 hour -> 429
    const limitedRes = await handler(
      new Request("https://proxy.example/api/report-error", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-App-Key": "app_key_123",
          "CF-Connecting-IP": "1.2.3.4",
        },
        body: JSON.stringify({ userMessage: "6th request" }),
      }),
      env
    );
    assert.equal(limitedRes.status, 429);

    // Different IP still allowed
    const otherIpRes = await handler(
      new Request("https://proxy.example/api/report-error", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-App-Key": "app_key_123",
          "CF-Connecting-IP": "5.6.7.8",
        },
        body: JSON.stringify({ userMessage: "Other IP" }),
      }),
      env
    );
    assert.equal(otherIpRes.status, 200);

    // Missing ADMIN_CHAT_ID -> 500
    fakeNow += 60 * 60 * 1000 + 1;
    const unconfiguredRes = await handler(
      new Request("https://proxy.example/api/report-error", {
        method: "POST",
        headers: { "Content-Type": "application/json", "CF-Connecting-IP": "1.2.3.4" },
        body: JSON.stringify({ userMessage: "Hello" }),
      }),
      { TELEGRAM_BOT_TOKEN: "secret" }
    );
    assert.equal(unconfiguredRes.status, 500);
    assert.deepEqual(await unconfiguredRes.json(), {
      ok: false,
      error: "Server reporting not configured",
    });
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("returns 504 UPSTREAM_TIMEOUT when upstream Telegram request times out", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => {
    throw new DOMException("The operation timed out.", "TimeoutError");
  };

  try {
    const packRes = await worker.fetch(
      new Request("https://proxy.example/api/pack?name=SlowPack"),
      { TELEGRAM_BOT_TOKEN: "secret" }
    );
    assert.equal(packRes.status, 504);
    const packJson = await packRes.json();
    assert.equal(packJson.ok, false);
    assert.equal(packJson.code, "UPSTREAM_TIMEOUT");

    const fileRes = await worker.fetch(
      new Request("https://proxy.example/api/file?file_id=CAACAgQAAxkBAAIB"),
      { TELEGRAM_BOT_TOKEN: "secret" }
    );
    assert.equal(fileRes.status, 504);
    const fileJson = await fileRes.json();
    assert.equal(fileJson.ok, false);
    assert.equal(fileJson.code, "UPSTREAM_TIMEOUT");
  } finally {
    globalThis.fetch = originalFetch;
  }
});
