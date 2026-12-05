import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.js";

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

test("forwards Telegram 400/404 as STICKER_SET_NOT_FOUND", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () =>
    new Response(JSON.stringify({ ok: false, error_code: 400, description: "Bad Request: STICKERSET_INVALID" }), {
      status: 400,
    });

  try {
    const req = new Request("https://proxy.example/api/pack?name=NonExistentPack");
    const res = await worker.fetch(req, { TELEGRAM_BOT_TOKEN: "123456:SECRET" });
    assert.equal(res.status, 400);
    const json = await res.json();
    assert.deepEqual(json, { error: "STICKER_SET_NOT_FOUND" });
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
