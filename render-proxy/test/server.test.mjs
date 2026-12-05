import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { createRequestHandler } from "../server.mjs";

async function withServer(env, fetchImpl, fn, nowFn = () => Date.now()) {
  const server = http.createServer(createRequestHandler(env, fetchImpl, nowFn));
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  const baseUrl = `http://127.0.0.1:${address.port}`;
  try {
    await fn(baseUrl);
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
}

test("serves /health, CORS OPTIONS, 405, and 500 when token missing", async () => {
  await withServer({}, async () => new Response(), async (baseUrl) => {
    const optRes = await fetch(`${baseUrl}/api/pack`, { method: "OPTIONS" });
    assert.equal(optRes.status, 204);
    assert.equal(optRes.headers.get("access-control-allow-origin"), "*");

    const postRes = await fetch(`${baseUrl}/api/pack`, { method: "POST" });
    assert.equal(postRes.status, 405);

    const noTokenRes = await fetch(`${baseUrl}/health`);
    assert.equal(noTokenRes.status, 500);
    assert.equal((await noTokenRes.json()).error, "SERVER_MISCONFIGURED");
  });

  await withServer({ TELEGRAM_BOT_TOKEN: "secret" }, async () => new Response(), async (baseUrl) => {
    const healthRes = await fetch(`${baseUrl}/health`);
    assert.equal(healthRes.status, 200);
    assert.deepEqual(await healthRes.json(), { status: "ok" });
  });
});

test("enforces optional APP_CLIENT_KEY only when configured", async () => {
  await withServer(
    { TELEGRAM_BOT_TOKEN: "secret", APP_CLIENT_KEY: "my_key" },
    async () => new Response(),
    async (baseUrl) => {
      const healthRes = await fetch(`${baseUrl}/health`);
      assert.equal(healthRes.status, 200);

      const deniedRes = await fetch(`${baseUrl}/api/pack?name=ValidPack`);
      assert.equal(deniedRes.status, 401);
      assert.equal((await deniedRes.json()).error, "UNAUTHORIZED");

      const allowedBadPack = await fetch(`${baseUrl}/api/pack?name=bad!`, {
        headers: { "X-TG2WA-Key": "my_key" },
      });
      assert.equal(allowedBadPack.status, 400);
    }
  );
});

test("proxies /api/pack cleanly without exposing TELEGRAM_BOT_TOKEN", async () => {
  const mockFetch = async (url) => {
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

  await withServer({ TELEGRAM_BOT_TOKEN: "123456:SECRET_TOKEN" }, mockFetch, async (baseUrl) => {
    const res = await fetch(`${baseUrl}/api/pack?name=JihadiAziz`);
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("cache-control"), "public, max-age=300");
    const text = await res.text();
    assert.equal(text.includes("123456:SECRET_TOKEN"), false);
    const json = JSON.parse(text);
    assert.equal(json.name, "JihadiAziz");
    assert.equal(json.stickers.length, 1);
    assert.equal(json.stickers[0].is_video, true);
  });
});

test("forwards Telegram 400/404, 401, and 429 cleanly", async () => {
  const mockFetch = async (url) => {
    const s = String(url);
    if (s.includes("AuthFail")) {
      return new Response(JSON.stringify({ ok: false, error_code: 401 }), { status: 401 });
    }
    if (s.includes("RateLimit")) {
      return new Response(
        JSON.stringify({ ok: false, error_code: 429, parameters: { retry_after: 15 } }),
        { status: 429 }
      );
    }
    return new Response(JSON.stringify({ ok: false, error_code: 400 }), { status: 400 });
  };

  await withServer({ TELEGRAM_BOT_TOKEN: "secret" }, mockFetch, async (baseUrl) => {
    const notFound = await fetch(`${baseUrl}/api/pack?name=MissingPack`);
    assert.equal(notFound.status, 400);
    assert.equal((await notFound.json()).error, "STICKER_SET_NOT_FOUND");

    const authErr = await fetch(`${baseUrl}/api/pack?name=AuthFail`);
    assert.equal(authErr.status, 502);
    assert.equal((await authErr.json()).error, "TELEGRAM_AUTH_FAILED");

    const rateErr = await fetch(`${baseUrl}/api/pack?name=RateLimit`);
    assert.equal(rateErr.status, 429);
    assert.equal(rateErr.headers.get("retry-after"), "15");
    assert.equal((await rateErr.json()).error, "RATE_LIMITED");
  });
});

test("streams /api/file bytes and rejects path traversal", async () => {
  const mockFetch = async (url) => {
    const s = String(url);
    if (s.includes("getFile?file_id=CAACAgQAAxkTRAV")) {
      return new Response(
        JSON.stringify({ ok: true, result: { file_id: "CAACAgQAAxkTRAV", file_path: "../etc/passwd" } }),
        { status: 200 }
      );
    }
    if (s.includes("getFile?")) {
      return new Response(
        JSON.stringify({ ok: true, result: { file_id: "CAACAgQAAxkBAAIB", file_path: "stickers/file_1.webm" } }),
        { status: 200 }
      );
    }
    return new Response(new Uint8Array([10, 20, 30, 40]), {
      status: 200,
      headers: { "Content-Type": "application/octet-stream", "Content-Length": "4" },
    });
  };

  await withServer({ TELEGRAM_BOT_TOKEN: "secret" }, mockFetch, async (baseUrl) => {
    const travRes = await fetch(`${baseUrl}/api/file?file_id=CAACAgQAAxkTRAV`);
    assert.equal(travRes.status, 502);
    assert.equal((await travRes.json()).error, "INVALID_FILE_PATH");

    const fileRes = await fetch(`${baseUrl}/api/file?file_id=CAACAgQAAxkBAAIB`);
    assert.equal(fileRes.status, 200);
    assert.equal(fileRes.headers.get("content-type"), "video/webm");
    assert.equal(fileRes.headers.get("cache-control"), "public, max-age=86400");
    assert.equal(fileRes.headers.get("content-length"), "4");
    const bytes = new Uint8Array(await fileRes.arrayBuffer());
    assert.deepEqual(Array.from(bytes), [10, 20, 30, 40]);
  });
});

test("/api/latest-release extracts arm64-v8a APK and caches for 15 minutes", async () => {
  let fetchCalls = 0;
  let fakeNow = 1_700_000_000_000;
  const mockFetch = async (url, init) => {
    fetchCalls += 1;
    assert.equal(
      String(url),
      "https://api.github.com/repos/AnasAbdullh/TG2WA-Stickers/releases/latest"
    );
    assert.equal(init?.headers?.["User-Agent"], "TG2WA-Proxy");
    return new Response(
      JSON.stringify({
        tag_name: "v1.1.0",
        name: "TG2WA Stickers v1.1.0",
        body: "- In-app update checker\n- Smaller APK",
        html_url: "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.1.0",
        assets: [
          {
            name: "app-armeabi-v7a-release.apk",
            browser_download_url: "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/download/v1.1.0/app-armeabi-v7a-release.apk",
          },
          {
            name: "app-arm64-v8a-release.apk",
            browser_download_url: "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/download/v1.1.0/app-arm64-v8a-release.apk",
          },
        ],
      }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    );
  };

  await withServer(
    { TELEGRAM_BOT_TOKEN: "secret" },
    mockFetch,
    async (baseUrl) => {
      const first = await fetch(`${baseUrl}/api/latest-release`);
      assert.equal(first.status, 200);
      assert.deepEqual(await first.json(), {
        version: "1.1.0",
        tagName: "v1.1.0",
        title: "TG2WA Stickers v1.1.0",
        changelog: "- In-app update checker\n- Smaller APK",
        apkUrl:
          "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/download/v1.1.0/app-arm64-v8a-release.apk",
        releaseUrl: "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.1.0",
      });
      assert.equal(fetchCalls, 1);

      // Within 15 minutes -> cached
      fakeNow += 14 * 60 * 1000;
      const cached = await fetch(`${baseUrl}/api/latest-release`);
      assert.equal(cached.status, 200);
      assert.equal(fetchCalls, 1);

      // After 15 minutes -> re-fetches
      fakeNow += 2 * 60 * 1000;
      const refreshed = await fetch(`${baseUrl}/api/latest-release`);
      assert.equal(refreshed.status, 200);
      assert.equal(fetchCalls, 2);
    },
    () => fakeNow
  );
});

test("/api/latest-release falls back cleanly on assets and handles GitHub errors", async () => {
  const mockFetch = async () =>
    new Response(
      JSON.stringify({
        tag_name: "v1.2.0",
        name: "",
        body: "Notes",
        html_url: "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.2.0",
        assets: [
          {
            name: "app-universal-release.apk",
            browser_download_url: "https://example.com/app-universal-release.apk",
          },
        ],
      }),
      { status: 200 }
    );

  await withServer({}, mockFetch, async (baseUrl) => {
    const res = await fetch(`${baseUrl}/api/latest-release`);
    assert.equal(res.status, 200);
    const json = await res.json();
    assert.equal(json.version, "1.2.0");
    assert.equal(json.title, "v1.2.0");
    assert.equal(json.apkUrl, "https://example.com/app-universal-release.apk");
  });

  await withServer(
    {},
    async () => new Response("Not Found", { status: 404 }),
    async (baseUrl) => {
      const errRes = await fetch(`${baseUrl}/api/latest-release`);
      assert.equal(errRes.status, 404);
      assert.equal((await errRes.json()).error, "NO_RELEASE_FOUND");
    }
  );
});
