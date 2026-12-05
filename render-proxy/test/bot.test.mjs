import test from "node:test";
import assert from "node:assert/strict";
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

test("createTelegramBot converts 35-sticker pack into 2 .wastickers files and enforces 3/10min rate limit", async () => {
  const samplePng = await makeSamplePngBuffer(64, 64);
  const sentDocs = [];
  const editedTexts = [];
  const sentMessages = [];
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
      sentMessages.push(body.text);
      return new Response(
        JSON.stringify({ ok: true, result: { message_id: 500 } }),
        { status: 200 }
      );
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

  assert.equal(sentDocs.length, 2);
  assert.equal(sentDocs[0].filename, "BigPack_part1.wastickers");
  assert.equal(sentDocs[1].filename, "BigPack_part2.wastickers");
  assert.ok(sentDocs[0].caption.includes("Sticker Maker Studio"));
  assert.ok(sentDocs[0].caption.includes("TG2WA-Stickers/releases"));
  assert.ok(sentDocs[0].caption.includes("static thumbnails"));

  const zip1 = await JSZip.loadAsync(sentDocs[0].buf);
  const zip2 = await JSZip.loadAsync(sentDocs[1].buf);
  assert.ok(zip1.file("30.webp"));
  assert.equal(zip1.file("31.webp"), null);
  assert.ok(zip2.file("05.webp"));
  assert.equal(zip2.file("06.webp"), null);
  assert.ok(editedTexts.some((t) => t.includes("Sent 2")));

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
  assert.ok(sentMessages[sentMessages.length - 1].includes("Rate limit reached"));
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
