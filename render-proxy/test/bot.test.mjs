import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import http from "node:http";
import JSZip from "jszip";
import sharp from "sharp";
import { createRequestHandler } from "../server.mjs";
import {
  buildWastickersZip,
  chunkArray,
  convertToStickerWebp,
  createTelegramBot,
  extractPackName,
  generateTrayPng,
  registerTelegramWebhook,
} from "../bot.mjs";

async function makeSamplePngBuffer(width = 100, height = 50) {
  return sharp({
    create: {
      width,
      height,
      channels: 4,
      background: { r: 255, g: 100, b: 20, alpha: 1 },
    },
  })
    .png()
    .toBuffer();
}

test("extractPackName parses t.me and telegram.me sticker/emoji URLs", () => {
  assert.equal(extractPackName("https://t.me/addstickers/Animals_1"), "Animals_1");
  assert.equal(extractPackName("t.me/addemoji/CustomEmojis?foo=1"), "CustomEmojis");
  assert.equal(extractPackName("telegram.me/addstickers/MyPack/"), "MyPack");
  assert.equal(extractPackName("hello world"), null);
  assert.equal(extractPackName("https://t.me/somechannel"), null);
});

test("convertToStickerWebp, generateTrayPng, chunkArray, and buildWastickersZip produce valid .wastickers", async () => {
  const samplePng = await makeSamplePngBuffer(120, 80);
  const webpBuf = await convertToStickerWebp(samplePng);
  const webpMeta = await sharp(webpBuf).metadata();
  assert.equal(webpMeta.format, "webp");
  assert.equal(webpMeta.width, 512);
  assert.equal(webpMeta.height, 512);

  const trayBuf = await generateTrayPng(samplePng);
  const trayMeta = await sharp(trayBuf).metadata();
  assert.equal(trayMeta.format, "png");
  assert.equal(trayMeta.width, 96);
  assert.equal(trayMeta.height, 96);

  const allStickers = Array.from({ length: 35 }, () => webpBuf);
  const chunks = chunkArray(allStickers, 30);
  assert.equal(chunks.length, 2);
  assert.equal(chunks[0].length, 30);
  assert.equal(chunks[1].length, 5);

  const zipBuf = await buildWastickersZip({
    title: "Test Pack (1/2)",
    author: "TG2WA Stickers",
    trayPngBuffer: trayBuf,
    stickerBuffers: chunks[0],
  });

  const loaded = await JSZip.loadAsync(zipBuf);
  assert.equal(await loaded.file("title.txt").async("string"), "Test Pack (1/2)");
  assert.equal(await loaded.file("author.txt").async("string"), "TG2WA Stickers");
  assert.ok(loaded.file("tray.png"));
  assert.ok(loaded.file("01.webp"));
  assert.ok(loaded.file("30.webp"));
  assert.equal(loaded.file("31.webp"), null);
});

test("createTelegramBot handles /start, /help, and lang:toggle in EN and AR", async () => {
  const calls = [];
  const mockFetch = async (url, init) => {
    const method = String(url).split("/").pop();
    const body = init?.body ? JSON.parse(init.body) : null;
    calls.push({ method, body });
    return new Response(
      JSON.stringify({ ok: true, result: { message_id: 101 } }),
      { status: 200 }
    );
  };

  const bot = createTelegramBot({ BOT_TOKEN: "test_token" }, mockFetch);

  // /start for English user
  await bot.handleUpdate({
    message: {
      chat: { id: 42 },
      from: { id: 42, language_code: "en" },
      text: "/start",
    },
  });
  assert.equal(calls[0].method, "sendMessage");
  assert.ok(calls[0].body.text.includes("Welcome to"));
  assert.equal(
    calls[0].body.reply_markup.inline_keyboard[0][0].callback_data,
    "lang:toggle"
  );

  // Toggle to Arabic
  await bot.handleUpdate({
    callback_query: {
      id: "cq-1",
      from: { id: 42, language_code: "en" },
      message: { chat: { id: 42 }, message_id: 101, text: calls[0].body.text },
      data: "lang:toggle",
    },
  });
  assert.equal(calls[1].method, "answerCallbackQuery");
  assert.equal(calls[2].method, "editMessageText");
  assert.ok(calls[2].body.text.includes("أهلاً بك"));

  // /help now remembers Arabic
  await bot.handleUpdate({
    message: {
      chat: { id: 42 },
      from: { id: 42, language_code: "en" },
      text: "/help",
    },
  });
  assert.equal(calls[3].method, "sendMessage");
  assert.ok(calls[3].body.text.includes("طريقة الاستخدام"));
});

test("createTelegramBot bundles 35-sticker pack via sendMediaGroup, sends single summary with button, and enforces 3/10min rate limit", async () => {
  const samplePng = await makeSamplePngBuffer(64, 64);
  const sentMediaGroups = [];
  const sentDocs = [];
  const editedTexts = [];
  const sentMessages = [];
  const deletedMessageIds = [];
  let fakeNow = 1_700_000_000_000;

  const stickers = Array.from({ length: 35 }, (_, idx) =>
    idx === 0
      ? {
          file_id: "VID_0",
          is_video: true,
          thumbnail: { file_id: "THUMB_0" },
        }
      : {
          file_id: `STK_${idx}`,
          is_animated: false,
          is_video: false,
        }
  );

  const mockFetch = async (url, init) => {
    const s = String(url);
    if (s.includes("/sendMessage")) {
      const body = JSON.parse(init.body);
      sentMessages.push(body);
      return new Response(
        JSON.stringify({ ok: true, result: { message_id: 500 } }),
        { status: 200 }
      );
    }
    if (s.includes("/deleteMessage")) {
      const body = JSON.parse(init.body);
      deletedMessageIds.push(body.message_id);
      return new Response(JSON.stringify({ ok: true, result: true }), {
        status: 200,
      });
    }
    if (s.includes("/editMessageText")) {
      const body = JSON.parse(init.body);
      editedTexts.push(body.text);
      return new Response(JSON.stringify({ ok: true, result: true }), {
        status: 200,
      });
    }
    if (s.includes("/getStickerSet")) {
      return new Response(
        JSON.stringify({
          ok: true,
          result: {
            name: "BigPack",
            title: "Big Pack",
            stickers,
          },
        }),
        { status: 200 }
      );
    }
    if (s.includes("/getFile")) {
      return new Response(
        JSON.stringify({
          ok: true,
          result: { file_path: "stickers/sample.png" },
        }),
        { status: 200 }
      );
    }
    if (s.includes("/file/bot")) {
      return new Response(samplePng, { status: 200 });
    }
    if (s.includes("/sendMediaGroup")) {
      const media = JSON.parse(init.body.get("media"));
      const files = [];
      for (let i = 0; i < media.length; i += 1) {
        const f = init.body.get(`file${i}`);
        files.push({
          filename: f.name,
          caption: media[i].caption ?? null,
          buf: Buffer.from(await f.arrayBuffer()),
        });
      }
      sentMediaGroups.push({ media, files });
      return new Response(JSON.stringify({ ok: true, result: [{ message_id: 601 }] }), {
        status: 200,
      });
    }
    if (s.includes("/sendDocument")) {
      const doc = init.body.get("document");
      const caption = init.body.get("caption");
      const buf = Buffer.from(await doc.arrayBuffer());
      sentDocs.push({ filename: doc.name, caption, buf });
      return new Response(JSON.stringify({ ok: true, result: { message_id: 600 } }), {
        status: 200,
      });
    }
    return new Response(JSON.stringify({ ok: false }), { status: 404 });
  };

  const bot = createTelegramBot(
    { BOT_TOKEN: "test_token" },
    mockFetch,
    () => fakeNow
  );

  await bot.handleUpdate({
    message: {
      chat: { id: 99 },
      from: { id: 99, language_code: "en" },
      text: "https://t.me/addstickers/BigPack",
    },
  });

  // 2 parts -> bundled in a single sendMediaGroup call with NO repeated captions on files
  assert.equal(sentDocs.length, 0);
  assert.equal(sentMediaGroups.length, 1);
  assert.equal(sentMediaGroups[0].files.length, 2);
  assert.equal(sentMediaGroups[0].files[0].filename, "BigPack_part1.wastickers");
  assert.equal(sentMediaGroups[0].files[1].filename, "BigPack_part2.wastickers");
  assert.equal(sentMediaGroups[0].files[0].caption, null);
  assert.equal(sentMediaGroups[0].files[1].caption, null);

  const zip1 = await JSZip.loadAsync(sentMediaGroups[0].files[0].buf);
  const zip2 = await JSZip.loadAsync(sentMediaGroups[0].files[1].buf);
  assert.ok(zip1.file("30.webp"));
  assert.equal(zip1.file("31.webp"), null);
  assert.ok(zip2.file("05.webp"));
  assert.equal(zip2.file("06.webp"), null);

  // One concise summary message with iOS instruction, v1 animated note, and Android inline URL button
  assert.equal(deletedMessageIds.length, 1);
  const summaryMsg = sentMessages[sentMessages.length - 1];
  assert.ok(summaryMsg.text.includes("Big Pack"));
  assert.ok(summaryMsg.text.includes("35 stickers"));
  assert.ok(summaryMsg.text.includes("2 parts"));
  assert.ok(summaryMsg.text.includes("Sticker Maker Studio"));
  assert.ok(summaryMsg.text.includes("v1 note"));
  assert.equal(
    summaryMsg.reply_markup.inline_keyboard[0][0].text,
    "🤖 Android App (Full Animated Support)"
  );
  assert.equal(
    summaryMsg.reply_markup.inline_keyboard[0][0].url,
    "https://github.com/AnasAbdullh/TG2WA-Stickers/releases"
  );

  // 2nd & 3rd packs succeed; 4th is rate-limited
  await bot.handleUpdate({
    message: {
      chat: { id: 99 },
      from: { id: 99, language_code: "en" },
      text: "t.me/addstickers/BigPack",
    },
  });
  await bot.handleUpdate({
    message: {
      chat: { id: 99 },
      from: { id: 99, language_code: "en" },
      text: "t.me/addstickers/BigPack",
    },
  });
  await bot.handleUpdate({
    message: {
      chat: { id: 99 },
      from: { id: 99, language_code: "en" },
      text: "t.me/addstickers/BigPack",
    },
  });
  assert.ok(sentMessages[sentMessages.length - 1].text.includes("Rate limit reached"));
});

test("createTelegramBot omits v1 animated note for purely static packs", async () => {
  const samplePng = await makeSamplePngBuffer(64, 64);
  const sentMessages = [];
  const sentDocs = [];

  const stickers = Array.from({ length: 5 }, (_, idx) => ({
    file_id: `STAT_${idx}`,
    is_animated: false,
    is_video: false,
  }));

  const mockFetch = async (url, init) => {
    const s = String(url);
    if (s.includes("/sendMessage")) {
      const body = JSON.parse(init.body);
      sentMessages.push(body);
      return new Response(JSON.stringify({ ok: true, result: { message_id: 800 } }), {
        status: 200,
      });
    }
    if (s.includes("/editMessageText") || s.includes("/deleteMessage")) {
      return new Response(JSON.stringify({ ok: true, result: true }), { status: 200 });
    }
    if (s.includes("/getStickerSet")) {
      return new Response(
        JSON.stringify({
          ok: true,
          result: { name: "PureStatic", title: "Pure Static", stickers },
        }),
        { status: 200 }
      );
    }
    if (s.includes("/getFile")) {
      return new Response(
        JSON.stringify({ ok: true, result: { file_path: "stickers/static.png" } }),
        { status: 200 }
      );
    }
    if (s.includes("/file/bot")) {
      return new Response(samplePng, { status: 200 });
    }
    if (s.includes("/sendDocument")) {
      const doc = init.body.get("document");
      sentDocs.push({ filename: doc.name, caption: init.body.get("caption") });
      return new Response(JSON.stringify({ ok: true, result: { message_id: 801 } }), {
        status: 200,
      });
    }
    return new Response(JSON.stringify({ ok: false }), { status: 404 });
  };

  const bot = createTelegramBot({ BOT_TOKEN: "test_token" }, mockFetch);
  await bot.handleUpdate({
    message: {
      chat: { id: 55 },
      from: { id: 55, language_code: "en" },
      text: "https://t.me/addstickers/PureStatic",
    },
  });

  assert.equal(sentDocs.length, 1);
  assert.equal(sentDocs[0].filename, "PureStatic.wastickers");
  assert.equal(sentDocs[0].caption, null);

  const summary = sentMessages[sentMessages.length - 1];
  assert.ok(summary.text.includes("Pure Static"));
  assert.ok(summary.text.includes("5 stickers"));
  assert.ok(summary.text.includes("1 file"));
  assert.equal(summary.text.includes("v1 note"), false);
  assert.equal(summary.text.includes("static thumbnails"), false);
});

test("POST /api/telegram-webhook routes cleanly and registerTelegramWebhook calls setWebhook", async () => {
  const webhookCalls = [];
  const mockFetch = async (url, init) => {
    webhookCalls.push({ url: String(url), body: JSON.parse(init.body) });
    return new Response(JSON.stringify({ ok: true, result: true }), { status: 200 });
  };

  const regResult = await registerTelegramWebhook(
    { BOT_TOKEN: "bot123", RENDER_EXTERNAL_URL: "https://example.onrender.com/" },
    mockFetch
  );
  assert.equal(regResult.ok, true);
  assert.equal(webhookCalls.length, 1);
  assert.equal(webhookCalls[0].url, "https://api.telegram.org/botbot123/setWebhook");
  assert.equal(
    webhookCalls[0].body.url,
    "https://example.onrender.com/api/telegram-webhook"
  );

  const server = http.createServer(
    createRequestHandler(
      { BOT_TOKEN: "bot123", WEBHOOK_SECRET: "sec123" },
      async () => new Response(JSON.stringify({ ok: true, result: {} }), { status: 200 })
    )
  );
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();
  const baseUrl = `http://127.0.0.1:${port}`;

  try {
    const getRes = await fetch(`${baseUrl}/api/telegram-webhook`);
    assert.equal(getRes.status, 405);

    const unauthRes = await fetch(`${baseUrl}/api/telegram-webhook`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ update_id: 1 }),
    });
    assert.equal(unauthRes.status, 401);

    const badJsonRes = await fetch(`${baseUrl}/api/telegram-webhook`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Telegram-Bot-Api-Secret-Token": "sec123",
      },
      body: "{bad",
    });
    assert.equal(badJsonRes.status, 400);

    const okRes = await fetch(`${baseUrl}/api/telegram-webhook`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Telegram-Bot-Api-Secret-Token": "sec123",
      },
      body: JSON.stringify({ update_id: 2 }),
    });
    assert.equal(okRes.status, 200);
    assert.deepEqual(await okRes.json(), { ok: true });
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});

test("convertToStickerWebp skips re-encoding 512x512 static WebP <= 100 KB and re-encodes larger/other inputs", async () => {
  const static512Webp = await sharp({
    create: {
      width: 512,
      height: 512,
      channels: 4,
      background: { r: 10, g: 20, b: 30, alpha: 1 },
    },
  })
    .webp({ quality: 80 })
    .toBuffer();

  assert.ok(static512Webp.length <= 100 * 1024);
  const passthrough = await convertToStickerWebp(static512Webp);
  assert.equal(passthrough, static512Webp);

  // Create a 512x512 WebP > 100 KB (incompressible random RGBA noise with lossless WebP) to verify compression fallback
  const noisyRaw = crypto.randomBytes(512 * 512 * 4);
  const oversized512Webp = await sharp(noisyRaw, {
    raw: { width: 512, height: 512, channels: 4 },
  })
    .webp({ lossless: true })
    .toBuffer();
  assert.ok(oversized512Webp.length > 100 * 1024);

  const reencoded = await convertToStickerWebp(oversized512Webp);
  assert.notEqual(reencoded, oversized512Webp);
  const meta = await sharp(reencoded).metadata();
  assert.equal(meta.format, "webp");
  assert.equal(meta.width, 512);
  assert.equal(meta.height, 512);
});

test("createTelegramBot throttles progress editMessageText to >= 3500 ms and preserves batch order", async () => {
  let fakeNow = 1_700_000_000_000;
  const progressEdits = [];
  const sentDocs = [];

  // Create 7 distinct 512x512 WebP stickers so we can verify exact order across 3 batches (3, 3, 1)
  const stickerBuffers = await Promise.all(
    Array.from({ length: 7 }, (_, idx) =>
      sharp({
        create: {
          width: 512,
          height: 512,
          channels: 4,
          background: { r: idx * 30, g: 50, b: 100, alpha: 1 },
        },
      })
        .webp({ quality: 80 })
        .toBuffer()
    )
  );

  const stickers = stickerBuffers.map((_, idx) => ({
    file_id: `STK_${idx}`,
    is_animated: false,
    is_video: false,
  }));

  let downloadCount = 0;
  const mockFetch = async (url, init) => {
    const s = String(url);
    if (s.includes("/sendMessage")) {
      return new Response(
        JSON.stringify({ ok: true, result: { message_id: 700 } }),
        { status: 200 }
      );
    }
    if (s.includes("/editMessageText") || s.includes("/deleteMessage")) {
      if (s.includes("/editMessageText")) {
        const body = JSON.parse(init.body);
        if (body.text.includes("Converting stickers:")) {
          progressEdits.push(body.text);
        }
      }
      return new Response(JSON.stringify({ ok: true, result: true }), {
        status: 200,
      });
    }
    if (s.includes("/getStickerSet")) {
      return new Response(
        JSON.stringify({
          ok: true,
          result: { name: "OrderPack", title: "Order Pack", stickers },
        }),
        { status: 200 }
      );
    }
    if (s.includes("/getFile")) {
      const id = new URL(s).searchParams.get("file_id");
      return new Response(
        JSON.stringify({ ok: true, result: { file_path: `stickers/${id}.webp` } }),
        { status: 200 }
      );
    }
    if (s.includes("/file/bot")) {
      const match = s.match(/STK_(\d+)\.webp/);
      const idx = Number(match[1]);
      downloadCount += 1;
      // Advance clock by 2000ms on the 3rd download (end of batch 1) and 2000ms on the 6th (end of batch 2)
      if (downloadCount === 3 || downloadCount === 6) {
        fakeNow += 2000;
      }
      return new Response(stickerBuffers[idx], { status: 200 });
    }
    if (s.includes("/sendDocument")) {
      const doc = init.body.get("document");
      const buf = Buffer.from(await doc.arrayBuffer());
      sentDocs.push(buf);
      return new Response(JSON.stringify({ ok: true, result: { message_id: 701 } }), {
        status: 200,
      });
    }
    return new Response(JSON.stringify({ ok: false }), { status: 404 });
  };

  const bot = createTelegramBot(
    { BOT_TOKEN: "test_token" },
    mockFetch,
    () => fakeNow
  );

  await bot.handleUpdate({
    message: {
      chat: { id: 77 },
      from: { id: 77, language_code: "en" },
      text: "https://t.me/addstickers/OrderPack",
    },
  });

  // Batch 1 (2000ms < 3500ms) skipped; Batch 2 (4000ms >= 3500ms) triggered 1 progress edit
  assert.equal(progressEdits.length, 1);
  assert.ok(progressEdits[0].includes("6 / 7"));

  // Verify exact order of all 7 stickers in the resulting .wastickers ZIP
  assert.equal(sentDocs.length, 1);
  const zip = await JSZip.loadAsync(sentDocs[0]);
  for (let i = 0; i < 7; i += 1) {
    const filename = `${String(i + 1).padStart(2, "0")}.webp`;
    const entryBuf = await zip.file(filename).async("nodebuffer");
    assert.equal(Buffer.compare(entryBuf, stickerBuffers[i]), 0);
  }
});

test("chunkArray uses balanced splitting matching PackSplitter minLastChunk", () => {
  const mk = (n) => Array.from({ length: n }, (_, i) => i);

  assert.deepEqual(
    chunkArray(mk(31), 30).map((c) => c.length),
    [28, 3]
  );
  assert.deepEqual(
    chunkArray(mk(32), 30).map((c) => c.length),
    [29, 3]
  );
  assert.deepEqual(
    chunkArray(mk(30), 30).map((c) => c.length),
    [30]
  );
  assert.deepEqual(
    chunkArray(mk(61), 30).map((c) => c.length),
    [30, 28, 3]
  );
  assert.deepEqual(
    chunkArray(mk(11), 10, 2).map((c) => c.length),
    [9, 2]
  );
});

test("convertToStickerWebp guarantees output <= 100 KB for high-entropy images", async () => {
  const noisyRaw = crypto.randomBytes(512 * 512 * 4);
  const noisyPng = await sharp(noisyRaw, {
    raw: { width: 512, height: 512, channels: 4 },
  })
    .png()
    .toBuffer();

  const webpBuf = await convertToStickerWebp(noisyPng);
  assert.ok(
    webpBuf.length <= 100 * 1024,
    `Expected <= 102400 bytes, got ${webpBuf.length}`
  );
  const meta = await sharp(webpBuf).metadata();
  assert.equal(meta.format, "webp");
  assert.equal(meta.width, 512);
  assert.equal(meta.height, 512);
});

test("registerTelegramWebhook falls back to TELEGRAM_BOT_TOKEN when BOT_TOKEN is unset", async () => {
  const calledUrls = [];
  const mockFetch = async (url) => {
    calledUrls.push(String(url));
    return new Response(JSON.stringify({ ok: true, result: true }), { status: 200 });
  };

  await registerTelegramWebhook(
    {
      TELEGRAM_BOT_TOKEN: "fallback_secret_token",
      WEBHOOK_URL: "https://example.onrender.com",
    },
    mockFetch
  );

  assert.equal(calledUrls.length, 1);
  assert.ok(calledUrls[0].includes("/botfallback_secret_token/setWebhook"));
});

test("failed getStickerSet requests do not consume user rate-limit quota", async () => {
  const pngBuf = await makeSamplePngBuffer(64, 64);
  const messages = [];
  let fakeNow = 10_000_000;

  const mockFetch = async (url, init) => {
    const s = String(url);
    if (s.includes("/getStickerSet")) {
      const parsed = new URL(s);
      const name = parsed.searchParams.get("name");
      if (name?.startsWith("Missing")) {
        return new Response(
          JSON.stringify({ ok: false, error_code: 400, description: "Bad Request: STICKERSET_INVALID" }),
          { status: 400 }
        );
      }
      return new Response(
        JSON.stringify({
          ok: true,
          result: {
            name,
            title: name,
            stickers: [
              { file_id: "STK_1", file_unique_id: "U1", is_animated: false, is_video: false },
            ],
          },
        }),
        { status: 200 }
      );
    }
    if (s.includes("/getFile")) {
      return new Response(
        JSON.stringify({ ok: true, result: { file_path: "stickers/s1.png" } }),
        { status: 200 }
      );
    }
    if (s.includes("/file/bot")) {
      return new Response(pngBuf, { status: 200 });
    }
    if (s.includes("/sendMessage")) {
      const body = JSON.parse(init.body);
      messages.push(body.text);
      return new Response(JSON.stringify({ ok: true, result: { message_id: messages.length } }), {
        status: 200,
      });
    }
    if (s.includes("/sendDocument")) {
      return new Response(JSON.stringify({ ok: true, result: { message_id: 99 } }), { status: 200 });
    }
    return new Response(JSON.stringify({ ok: true, result: true }), { status: 200 });
  };

  const bot = createTelegramBot({ BOT_TOKEN: "test_token" }, mockFetch, () => fakeNow);

  const sendLink = (pack) =>
    bot.handleUpdate({
      message: {
        chat: { id: 888 },
        from: { id: 888, language_code: "en" },
        text: `https://t.me/addstickers/${pack}`,
      },
    });

  // 4 failing packs should not burn any of the 3 rate-limit slots
  for (let i = 1; i <= 4; i += 1) {
    await sendLink(`Missing${i}`);
  }
  assert.ok(!messages.some((m) => m.includes("Too many") || m.includes("wait")));

  // Next 3 valid packs succeed; only the 4th valid pack hits the rate limit
  await sendLink("Valid1");
  await sendLink("Valid2");
  await sendLink("Valid3");
  assert.ok(!messages.some((m) => m.includes("wait")));

  await sendLink("Valid4");
  assert.ok(messages.some((m) => m.includes("limit") || m.includes("wait")));
});

test("POST /api/telegram-webhook fails closed (503) when WEBHOOK_SECRET is unset or blank", async () => {
  const server = http.createServer(
    createRequestHandler(
      { BOT_TOKEN: "bot123", WEBHOOK_SECRET: "   " },
      async () => new Response(JSON.stringify({ ok: true, result: {} }), { status: 200 })
    )
  );
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();
  const baseUrl = `http://127.0.0.1:${port}`;

  try {
    const res = await fetch(`${baseUrl}/api/telegram-webhook`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ update_id: 99 }),
    });
    assert.equal(res.status, 503);
    assert.equal((await res.json()).error, "WEBHOOK_SECRET_NOT_CONFIGURED");
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});

test("createTelegramBot attaches AbortSignal timeouts and recovers queue after upstream timeout", async () => {
  const seenSignals = [];
  const editedOrSent = [];
  let shouldTimeout = true;

  const mockFetch = async (url, init) => {
    seenSignals.push(init?.signal instanceof AbortSignal);
    const s = String(url);
    if (s.includes("/sendMessage")) {
      const body = JSON.parse(init.body);
      editedOrSent.push(body.text);
      return new Response(JSON.stringify({ ok: true, result: { message_id: 901 } }), { status: 200 });
    }
    if (s.includes("/editMessageText")) {
      const body = JSON.parse(init.body);
      editedOrSent.push(body.text);
      return new Response(JSON.stringify({ ok: true, result: true }), { status: 200 });
    }
    if (s.includes("/getStickerSet")) {
      if (shouldTimeout) {
        throw new DOMException("Timed out", "TimeoutError");
      }
      return new Response(
        JSON.stringify({ ok: false, error_code: 400, description: "STICKERSET_INVALID" }),
        { status: 400 }
      );
    }
    return new Response(JSON.stringify({ ok: true, result: true }), { status: 200 });
  };

  const bot = createTelegramBot({ BOT_TOKEN: "test_token" }, mockFetch);
  await bot.handleUpdate({
    message: {
      chat: { id: 12 },
      from: { id: 12, language_code: "en" },
      text: "https://t.me/addstickers/HungPack",
    },
  });
  assert.ok(seenSignals.every(Boolean));
  assert.ok(editedOrSent.some((t) => t.includes("Failed to convert")));
  assert.equal(bot.getQueueLength(), 0);

  shouldTimeout = false;
  await bot.handleUpdate({
    message: {
      chat: { id: 12 },
      from: { id: 12, language_code: "en" },
      text: "https://t.me/addstickers/NextPack",
    },
  });
  assert.ok(editedOrSent.some((t) => t.includes("not found")));
});
