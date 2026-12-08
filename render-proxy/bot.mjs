import JSZip from "jszip";
import sharp from "sharp";

// Keep libvips memory and thread usage bounded on Render's 512 MB / 0.1 vCPU tier.
sharp.cache(false);
sharp.concurrency(1);

export const APP_STORE_URL =
  "https://apps.apple.com/app/sticker-maker-studio/id1443326857";
export const ANDROID_RELEASES_URL =
  "https://github.com/AnasAbdullh/TG2WA-Stickers/releases";

const STICKER_PACK_URL_REGEX =
  /(?:https?:\/\/)?(?:t\.me|telegram\.me)\/(?:addstickers|addemoji)\/([a-zA-Z0-9_]{1,64})(?:[/?#][^\s]*)?/i;

const MAX_STICKERS_PER_CHUNK = 30;
const MIN_STICKERS_PER_CHUNK = 3;
const MAX_MEDIA_GROUP_ITEMS = 10;
const BATCH_SIZE = 3;
const PROGRESS_THROTTLE_MS = 3500;
const MAX_STATIC_WEBP_BYTES = 100 * 1024;
const USER_RATE_WINDOW_MS = 10 * 60 * 1000;
const USER_RATE_MAX_PACKS = 3;
const MAX_RATE_CACHE = 5000;
const MAX_QUEUE_SIZE = 20;
const MAX_LANG_CACHE = 5000;
const AUTHOR_NAME = "TG2WA Stickers";
const UPSTREAM_TIMEOUT_MS = 15 * 1000;
const FILE_TRANSFER_TIMEOUT_MS = 30 * 1000;

function fetchWithTimeout(fetchImpl, url, init = {}, timeoutMs = UPSTREAM_TIMEOUT_MS) {
  if (!init.signal && typeof AbortSignal?.timeout === "function") {
    return fetchImpl(url, { ...init, signal: AbortSignal.timeout(timeoutMs) });
  }
  return fetchImpl(url, init);
}

export function extractPackName(text) {
  if (typeof text !== "string") return null;
  const match = text.match(STICKER_PACK_URL_REGEX);
  return match ? match[1] : null;
}

export function chunkArray(
  items,
  size = MAX_STICKERS_PER_CHUNK,
  minLastChunk = MIN_STICKERS_PER_CHUNK
) {
  if (!Array.isArray(items) || items.length === 0) return [];
  const chunks = [];
  for (let i = 0; i < items.length; i += size) {
    chunks.push(items.slice(i, i + size));
  }
  if (chunks.length >= 2 && minLastChunk > 1) {
    const last = chunks[chunks.length - 1];
    const prev = chunks[chunks.length - 2];
    if (last.length < minLastChunk) {
      const needed = minLastChunk - last.length;
      if (prev.length - needed >= minLastChunk) {
        const moved = prev.splice(prev.length - needed, needed);
        last.unshift(...moved);
      }
    }
  }
  return chunks;
}

export async function convertToStickerWebp(inputBuffer) {
  const meta = await sharp(inputBuffer).metadata();
  const isStatic512Webp =
    meta.format === "webp" &&
    meta.width === 512 &&
    meta.height === 512 &&
    (!meta.pages || meta.pages <= 1);
  if (isStatic512Webp && inputBuffer.length <= MAX_STATIC_WEBP_BYTES) {
    return inputBuffer;
  }

  let smallest = null;
  for (const quality of [80, 65, 50, 35, 22, 12]) {
    const candidate = await sharp(inputBuffer)
      .resize(512, 512, {
        fit: "contain",
        background: { r: 0, g: 0, b: 0, alpha: 0 },
      })
      .webp({ quality, effort: 1 })
      .toBuffer();
    if (!smallest || candidate.length < smallest.length) {
      smallest = candidate;
    }
    if (candidate.length <= MAX_STATIC_WEBP_BYTES) {
      return candidate;
    }
  }

  // Fallback downscale centered inside 512x512 transparent canvas if 512px still exceeds 100 KB
  for (const innerDim of [384, 256]) {
    const scaled = await sharp(inputBuffer)
      .resize(innerDim, innerDim, {
        fit: "contain",
        background: { r: 0, g: 0, b: 0, alpha: 0 },
      })
      .toBuffer();
    const pad = Math.floor((512 - innerDim) / 2);
    for (const quality of [30, 15]) {
      const candidate = await sharp(scaled)
        .extend({
          top: pad,
          bottom: 512 - innerDim - pad,
          left: pad,
          right: 512 - innerDim - pad,
          background: { r: 0, g: 0, b: 0, alpha: 0 },
        })
        .webp({ quality, effort: 2 })
        .toBuffer();
      if (!smallest || candidate.length < smallest.length) {
        smallest = candidate;
      }
      if (candidate.length <= MAX_STATIC_WEBP_BYTES) {
        return candidate;
      }
    }
  }

  return smallest;
}

export async function generateTrayPng(inputBuffer) {
  return sharp(inputBuffer)
    .resize(96, 96, {
      fit: "contain",
      background: { r: 0, g: 0, b: 0, alpha: 0 },
    })
    .png()
    .toBuffer();
}

export async function buildWastickersZip({
  title,
  author = AUTHOR_NAME,
  trayPngBuffer,
  stickerBuffers,
}) {
  const zip = new JSZip();
  zip.file("title.txt", String(title || "Telegram Stickers").slice(0, 128));
  zip.file("author.txt", String(author || AUTHOR_NAME).slice(0, 128));
  zip.file("tray.png", trayPngBuffer);

  stickerBuffers.forEach((buf, index) => {
    const filename = `${String(index + 1).padStart(2, "0")}.webp`;
    zip.file(filename, buf);
  });

  return zip.generateAsync({
    type: "nodebuffer",
    compression: "DEFLATE",
    compressionOptions: { level: 6 },
  });
}

function buildInlineKeyboard(lang) {
  return {
    inline_keyboard: [
      [
        {
          text: "🌐 English / العربية",
          callback_data: "lang:toggle",
        },
      ],
      [
        {
          text:
            lang === "ar"
              ? "📱 Sticker Maker Studio (آيفون)"
              : "📱 Sticker Maker Studio (iOS)",
          url: APP_STORE_URL,
        },
      ],
      [
        {
          text:
            lang === "ar"
              ? "🤖 تحميل تطبيق أندرويد (APK)"
              : "🤖 Get Android App (APK)",
          url: ANDROID_RELEASES_URL,
        },
      ],
    ],
  };
}

function getMessages(lang) {
  if (lang === "ar") {
    return {
      start:
        "👋 أهلاً بك في بوت <b>TG2WA Stickers</b>!\n\n" +
        "أرسل لي أي رابط حزمة ملصقات أو إيموجي من تليجرام:\n" +
        "• <code>t.me/addstickers/pack_name</code>\n" +
        "• <code>t.me/addemoji/pack_name</code>\n\n" +
        "وسأقوم بتحويلها إلى ملفات <b>.wastickers</b> جاهزة للاستيراد في واتساب على الآيفون عبر تطبيق <b>Sticker Maker Studio</b>.\n\n" +
        "<i>ملاحظة (الإصدار الأول):</i> الملصقات المتحركة (<code>.tgs</code>) والفيديو (<code>.webm</code>) يتم تحويلها باستخدام صورتها المصغّرة الثابتة. للحصول على دعم كامل للملصقات المتحركة والفيديو، جرّب تطبيق الأندرويد!",
      help:
        "📖 <b>طريقة الاستخدام:</b>\n" +
        "1. انسخ رابط حزمة ملصقات أو إيموجي من تليجرام.\n" +
        "2. أرسل الرابط هنا (الحد الأقصى: 3 حزم كل 10 دقائق).\n" +
        "3. افتح ملف <code>.wastickers</code> الناتج ← <b>مشاركة ← Sticker Maker Studio</b> على الآيفون.\n\n" +
        "• يتم تقسيم الحزم الكبيرة تلقائياً إلى أجزاء (30 ملصقاً كحد أقصى لكل جزء).\n" +
        "• يتم تحويل ملصقات <code>.tgs</code> و<code>.webm</code> كملصقات ثابتة من الصورة المصغّرة في هذا الإصدار.",
      invalidLink:
        "📎 أرسل رابط حزمة ملصقات أو إيموجي صالح مثل:\n<code>t.me/addstickers/Animals</code>\nأو اضغط /help للتعليمات.",
      rateLimited: (minutes) =>
        `⏳ لقد وصلت للحد الأقصى (3 حزم كل 10 دقائق). يرجى المحاولة بعد ${minutes} دقيقة.`,
      queueFull:
        "🚦 الخادم مزدحم حالياً بطلبات أخرى. يرجى المحاولة بعد دقيقة.",
      alreadyQueued:
        "⏳ لديك طلب تحويل قيد المعالجة بالفعل. يرجى انتظار انتهائه.",
      queued: (pos) =>
        `⏳ تم وضع الحزمة في الطابور (الترتيب: ${pos}). سيتم البدء قريباً…`,
      fetching: "⏳ جارٍ جلب معلومات حزمة الملصقات…",
      notFound: "❌ لم يتم العثور على حزمة الملصقات. تأكد من صحة الرابط.",
      emptyPack: "❌ لم يتم العثور على ملصقات قابلة للتحويل في هذه الحزمة.",
      converting: (total, parts) =>
        `🔄 جارٍ تحويل ${total} ملصقاً (${parts} ${parts === 1 ? "جزء" : "أجزاء"})…`,
      progress: (done, total) =>
        `🔄 جارٍ التحويل: ${done} / ${total} ملصق…`,
      packaging: (part, totalParts) =>
        `📦 جارٍ تجهيز وإرسال الجزء ${part} من ${totalParts}…`,
      done: (parts) =>
        `✅ تم إرسال ${parts} ${parts === 1 ? "ملف" : "ملفات"} <b>.wastickers</b> بنجاح! افتح الملف في <b>Sticker Maker Studio</b> على الآيفون لإضافته إلى واتساب.`,
      failed: "❌ حدث خطأ أثناء تحويل الحزمة. يرجى المحاولة لاحقاً.",
      langSwitched: "تم تغيير اللغة إلى العربية 🇸🇦",
    };
  }

  return {
    start:
      "👋 Welcome to <b>TG2WA Stickers</b> Bot!\n\n" +
      "Send me any Telegram sticker or emoji pack link:\n" +
      "• <code>t.me/addstickers/pack_name</code>\n" +
      "• <code>t.me/addemoji/pack_name</code>\n\n" +
      "I'll convert it into <b>.wastickers</b> files ready for WhatsApp on iPhone via <b>Sticker Maker Studio</b>.\n\n" +
      "<i>Note (v1):</i> Animated (<code>.tgs</code>) and video (<code>.webm</code>) stickers are converted using their static thumbnails. For full animated/video packs, check out our Android app!",
    help:
      "📖 <b>How to use:</b>\n" +
      "1. Copy a Telegram sticker or emoji pack link.\n" +
      "2. Send the link here (limit: 3 packs per 10 minutes).\n" +
      "3. Tap the <code>.wastickers</code> file → <b>Share → Sticker Maker Studio</b> on iPhone.\n\n" +
      "• Packs with more than 30 stickers are automatically split into chunks of 30.\n" +
      "• Animated (<code>.tgs</code>) and video (<code>.webm</code>) stickers use static thumbnails in v1.",
    invalidLink:
      "📎 Please send a valid Telegram pack link like:\n<code>t.me/addstickers/Animals</code>\nOr send /help for instructions.",
    rateLimited: (minutes) =>
      `⏳ Rate limit reached (max 3 packs per 10 minutes). Please try again in ${minutes} min.`,
    queueFull: "🚦 The conversion queue is currently full. Please try again in a minute.",
    alreadyQueued: "⏳ You already have a conversion in progress. Please wait for it to finish.",
    queued: (pos) => `⏳ Added to queue (position ${pos}). Starting soon…`,
    fetching: "⏳ Fetching sticker pack metadata…",
    notFound: "❌ Sticker pack not found. Please check the link and try again.",
    emptyPack: "❌ No convertible stickers were found in this pack.",
    converting: (total, parts) =>
      `🔄 Converting ${total} stickers (${parts} ${parts === 1 ? "part" : "parts"})…`,
    progress: (done, total) => `🔄 Converting stickers: ${done} / ${total}…`,
    packaging: (part, totalParts) =>
      `📦 Packaging & sending part ${part} of ${totalParts}…`,
    done: (parts) =>
      `✅ Sent ${parts} <b>.wastickers</b> ${parts === 1 ? "file" : "files"}! Open in <b>Sticker Maker Studio</b> on iPhone to import into WhatsApp.`,
    failed: "❌ Failed to convert this sticker pack. Please try again later.",
    langSwitched: "Language switched to English 🇬🇧",
  };
}

function escapeHtml(str) {
  return String(str || "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;");
}

function buildSummaryKeyboard(lang) {
  return {
    inline_keyboard: [
      [
        {
          text:
            lang === "ar"
              ? "🤖 تطبيق أندرويد (دعم كامل للمتحركة)"
              : "🤖 Android App (Full Animated Support)",
          url: ANDROID_RELEASES_URL,
        },
      ],
    ],
  };
}

function buildSummaryMessage({
  lang,
  title,
  totalStickers,
  totalParts,
  hasAnimatedOrVideo,
}) {
  const safeTitle = escapeHtml(String(title || "Stickers").slice(0, 80));
  if (lang === "ar") {
    const partsLabel = totalParts === 1 ? "ملف واحد" : `${totalParts} أجزاء`;
    const lines = [
      `✅ <b>${safeTitle}</b> (${totalStickers} ملصقاً • ${partsLabel})`,
      "📱 <b>آيفون:</b> اضغط على الملف ← مشاركة ← <b>Sticker Maker Studio</b>",
    ];
    if (hasAnimatedOrVideo) {
      lines.push(
        "ℹ️ <i>ملاحظة v1:</i> تم تحويل الملصقات المتحركة/الفيديو كصور ثابتة من المصغّرات."
      );
    }
    return lines.join("\n");
  }

  const partsLabel = totalParts === 1 ? "1 file" : `${totalParts} parts`;
  const lines = [
    `✅ <b>${safeTitle}</b> (${totalStickers} stickers • ${partsLabel})`,
    "📱 <b>iPhone:</b> Tap file → Share → <b>Sticker Maker Studio</b>",
  ];
  if (hasAnimatedOrVideo) {
    lines.push(
      "ℹ️ <i>v1 note:</i> Animated/video stickers were converted using static thumbnails."
    );
  }
  return lines.join("\n");
}

export async function registerTelegramWebhook(env = process.env, fetchImpl = globalThis.fetch) {
  const botToken =
    (typeof env.BOT_TOKEN === "string" && env.BOT_TOKEN.trim()) ||
    (typeof env.TELEGRAM_BOT_TOKEN === "string" && env.TELEGRAM_BOT_TOKEN.trim()) ||
    "";
  const rawWebhookUrl =
    (typeof env.WEBHOOK_URL === "string" && env.WEBHOOK_URL.trim()) ||
    (typeof env.RENDER_EXTERNAL_URL === "string" && env.RENDER_EXTERNAL_URL.trim()) ||
    "";

  if (!botToken || !rawWebhookUrl) {
    return { skipped: true };
  }

  const webhookBase = rawWebhookUrl.replace(/\/+$/, "");
  const targetUrl = `${webhookBase}/api/telegram-webhook`;
  const payload = {
    url: targetUrl,
    allowed_updates: ["message", "callback_query"],
  };
  const secret =
    typeof env.WEBHOOK_SECRET === "string" ? env.WEBHOOK_SECRET.trim() : "";
  if (secret) {
    payload.secret_token = secret;
  }

  try {
    const resp = await fetchWithTimeout(
      fetchImpl,
      `https://api.telegram.org/bot${botToken}/setWebhook`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      }
    );
    const data = await resp.json().catch(() => null);
    if (!resp.ok || !data?.ok) {
      console.error(
        `Telegram setWebhook failed (HTTP ${resp.status}): ${data?.description || "unknown error"}`
      );
      return { ok: false, status: resp.status };
    }
    console.log(`Telegram webhook registered -> ${targetUrl}`);
    return { ok: true, url: targetUrl };
  } catch (err) {
    console.error(`Telegram setWebhook error: ${err?.message || "network"}`);
    return { ok: false, error: err?.message || "network" };
  }
}

export function createTelegramBot(
  env = process.env,
  fetchImpl = globalThis.fetch,
  nowFn = () => Date.now()
) {
  const userLangs = new Map();
  const userRateHistory = new Map();
  const activeUsers = new Set();
  const queue = [];
  let processing = false;

  function getBotToken() {
    const t1 = typeof env.BOT_TOKEN === "string" ? env.BOT_TOKEN.trim() : "";
    const t2 =
      typeof env.TELEGRAM_BOT_TOKEN === "string"
        ? env.TELEGRAM_BOT_TOKEN.trim()
        : "";
    return t1 || t2;
  }

  function getUserLang(userId, languageCode) {
    if (userLangs.has(userId)) {
      return userLangs.get(userId);
    }
    const inferred =
      typeof languageCode === "string" &&
      languageCode.toLowerCase().startsWith("ar")
        ? "ar"
        : "en";
    setUserLang(userId, inferred);
    return inferred;
  }

  function setUserLang(userId, lang) {
    if (userLangs.size >= MAX_LANG_CACHE && !userLangs.has(userId)) {
      const oldestKey = userLangs.keys().next().value;
      if (oldestKey !== undefined) userLangs.delete(oldestKey);
    }
    userLangs.set(userId, lang);
  }

  function pruneUserRateHistory(now) {
    if (userRateHistory.size === 0) return;
    for (const [key, timestamps] of userRateHistory.entries()) {
      const fresh = timestamps.filter((ts) => now - ts < USER_RATE_WINDOW_MS);
      if (fresh.length === 0) {
        userRateHistory.delete(key);
      } else if (fresh.length !== timestamps.length) {
        userRateHistory.set(key, fresh);
      }
    }
    while (userRateHistory.size > MAX_RATE_CACHE) {
      const oldestKey = userRateHistory.keys().next().value;
      if (oldestKey === undefined) break;
      userRateHistory.delete(oldestKey);
    }
  }

  function checkUserRateLimit(userId) {
    const now = nowFn();
    pruneUserRateHistory(now);
    const recent = userRateHistory.get(userId) || [];
    if (recent.length >= USER_RATE_MAX_PACKS) {
      const oldest = recent[0];
      const waitMinutes = Math.max(
        1,
        Math.ceil((USER_RATE_WINDOW_MS - (now - oldest)) / 60000)
      );
      return { allowed: false, waitMinutes };
    }
    return { allowed: true };
  }

  function recordUserRate(userId) {
    const now = nowFn();
    pruneUserRateHistory(now);
    const recent = (userRateHistory.get(userId) || []).filter(
      (ts) => now - ts < USER_RATE_WINDOW_MS
    );
    recent.push(now);
    userRateHistory.set(userId, recent);
  }

  async function tgCall(method, body) {
    const token = getBotToken();
    if (!token) throw new Error("BOT_TOKEN_MISSING");
    const resp = await fetchWithTimeout(fetchImpl, `https://api.telegram.org/bot${token}/${method}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    const json = await resp.json().catch(() => null);
    if (!resp.ok || !json?.ok) {
      const err = new Error(json?.description || `Telegram ${method} HTTP ${resp.status}`);
      err.status = resp.status;
      err.telegramCode = json?.error_code;
      throw err;
    }
    return json.result;
  }

  async function safeEditMessage(chatId, messageId, text, replyMarkup) {
    try {
      const payload = {
        chat_id: chatId,
        message_id: messageId,
        text,
        parse_mode: "HTML",
        disable_web_page_preview: true,
      };
      if (replyMarkup) {
        payload.reply_markup = replyMarkup;
      }
      await tgCall("editMessageText", payload);
    } catch {
      // Ignore "message is not modified" or transient Telegram edit errors
    }
  }

  async function downloadTelegramFile(fileId) {
    const token = getBotToken();
    const metaResp = await fetchWithTimeout(
      fetchImpl,
      `https://api.telegram.org/bot${token}/getFile?file_id=${encodeURIComponent(fileId)}`,
      { method: "GET" }
    );
    const meta = await metaResp.json().catch(() => null);
    const filePath = meta?.result?.file_path;
    if (!metaResp.ok || !meta?.ok || typeof filePath !== "string" || filePath.includes("..")) {
      throw new Error("FILE_META_FAILED");
    }
    const cleanPath = filePath.replace(/^\/+/, "");
    const fileResp = await fetchWithTimeout(
      fetchImpl,
      `https://api.telegram.org/file/bot${token}/${cleanPath}`,
      { method: "GET" },
      FILE_TRANSFER_TIMEOUT_MS
    );
    if (!fileResp.ok) {
      throw new Error(`FILE_DOWNLOAD_HTTP_${fileResp.status}`);
    }
    const arrayBuf = await fileResp.arrayBuffer();
    return Buffer.from(arrayBuf);
  }

  async function sendWastickersDocument({ chatId, filename, zipBuffer }) {
    const token = getBotToken();
    const form = new FormData();
    form.append("chat_id", String(chatId));
    form.append(
      "document",
      new Blob([zipBuffer], { type: "application/octet-stream" }),
      filename
    );

    const resp = await fetchWithTimeout(
      fetchImpl,
      `https://api.telegram.org/bot${token}/sendDocument`,
      {
        method: "POST",
        body: form,
      },
      FILE_TRANSFER_TIMEOUT_MS
    );
    const json = await resp.json().catch(() => null);
    if (!resp.ok || !json?.ok) {
      throw new Error(json?.description || `sendDocument HTTP ${resp.status}`);
    }
    return json.result;
  }

  async function sendWastickersMediaGroup({ chatId, items }) {
    const token = getBotToken();
    const form = new FormData();
    form.append("chat_id", String(chatId));

    const media = items.map((item, idx) => {
      const attachKey = `file${idx}`;
      form.append(
        attachKey,
        new Blob([item.zipBuffer], { type: "application/octet-stream" }),
        item.filename
      );
      return {
        type: "document",
        media: `attach://${attachKey}`,
      };
    });
    form.append("media", JSON.stringify(media));

    const resp = await fetchWithTimeout(
      fetchImpl,
      `https://api.telegram.org/bot${token}/sendMediaGroup`,
      {
        method: "POST",
        body: form,
      },
      FILE_TRANSFER_TIMEOUT_MS
    );
    const json = await resp.json().catch(() => null);
    if (!resp.ok || !json?.ok) {
      throw new Error(json?.description || `sendMediaGroup HTTP ${resp.status}`);
    }
    return json.result;
  }

  async function runConversionJob(job) {
    const { chatId, userId, packName, lang, statusMessageId } = job;
    const msg = getMessages(lang);

    try {
      await safeEditMessage(chatId, statusMessageId, msg.fetching);

      const token = getBotToken();
      const setResp = await fetchWithTimeout(
        fetchImpl,
        `https://api.telegram.org/bot${token}/getStickerSet?name=${encodeURIComponent(packName)}`,
        { method: "GET" }
      );
      const setJson = await setResp.json().catch(() => null);
      if (!setResp.ok || !setJson?.ok || !setJson?.result) {
        await safeEditMessage(chatId, statusMessageId, msg.notFound);
        return;
      }

      const set = setJson.result;
      const stickers = Array.isArray(set.stickers) ? set.stickers : [];
      if (stickers.length === 0) {
        await safeEditMessage(chatId, statusMessageId, msg.emptyPack);
        return;
      }

      // Deduct quota only after confirming the Telegram pack exists and has stickers
      recordUserRate(userId);

      const estimatedParts = Math.ceil(stickers.length / MAX_STICKERS_PER_CHUNK);
      await safeEditMessage(
        chatId,
        statusMessageId,
        msg.converting(stickers.length, estimatedParts)
      );

      let hasAnimatedOrVideo = false;
      const convertedBuffers = [];
      let lastProgressEditAt = nowFn();

      for (let i = 0; i < stickers.length; i += BATCH_SIZE) {
        const batch = stickers.slice(i, i + BATCH_SIZE);
        const batchResults = await Promise.all(
          batch.map(async (s) => {
            const isAnimatedOrVideo = Boolean(s.is_animated || s.is_video);
            if (isAnimatedOrVideo) {
              hasAnimatedOrVideo = true;
            }
            const sourceFileId = isAnimatedOrVideo
              ? s.thumbnail?.file_id || s.thumb?.file_id || null
              : s.file_id;
            if (!sourceFileId) {
              return null;
            }

            try {
              const rawBuf = await downloadTelegramFile(sourceFileId);
              return await convertToStickerWebp(rawBuf);
            } catch {
              // Skip individual broken sticker without failing the entire pack
              return null;
            }
          })
        );

        for (const webpBuf of batchResults) {
          if (webpBuf) {
            convertedBuffers.push(webpBuf);
          }
        }

        const processedCount = Math.min(i + batch.length, stickers.length);
        const now = nowFn();
        if (
          processedCount < stickers.length &&
          now - lastProgressEditAt >= PROGRESS_THROTTLE_MS
        ) {
          lastProgressEditAt = now;
          await safeEditMessage(
            chatId,
            statusMessageId,
            msg.progress(processedCount, stickers.length)
          );
        }
      }

      if (convertedBuffers.length === 0) {
        await safeEditMessage(chatId, statusMessageId, msg.emptyPack);
        return;
      }

      let traySource = convertedBuffers[0];
      const setThumbId = set.thumbnail?.file_id || set.thumb?.file_id;
      if (setThumbId) {
        try {
          traySource = await downloadTelegramFile(setThumbId);
        } catch {
          traySource = convertedBuffers[0];
        }
      }
      const trayPngBuffer = await generateTrayPng(traySource);

      const totalConverted = convertedBuffers.length;
      const chunks = chunkArray(convertedBuffers, MAX_STICKERS_PER_CHUNK);
      const packTitle = String(set.title || packName).trim();
      const safeFileBase = packName.replace(/[^a-zA-Z0-9_-]/g, "_");

      if (chunks.length === 1) {
        await safeEditMessage(chatId, statusMessageId, msg.packaging(1, 1));
        const zipBuffer = await buildWastickersZip({
          title: packTitle,
          author: AUTHOR_NAME,
          trayPngBuffer,
          stickerBuffers: chunks[0],
        });

        await sendWastickersDocument({
          chatId,
          filename: `${safeFileBase}.wastickers`,
          zipBuffer,
        });
        chunks[0] = null;
      } else {
        const chunkGroups = chunkArray(
          chunks.map((stickerBuffers, idx) => ({ partNum: idx + 1, stickerBuffers })),
          MAX_MEDIA_GROUP_ITEMS,
          2
        );

        for (const group of chunkGroups) {
          const mediaItems = [];
          for (const entry of group) {
            await safeEditMessage(
              chatId,
              statusMessageId,
              msg.packaging(entry.partNum, chunks.length)
            );
            const zipBuffer = await buildWastickersZip({
              title: `${packTitle} (${entry.partNum}/${chunks.length})`,
              author: AUTHOR_NAME,
              trayPngBuffer,
              stickerBuffers: entry.stickerBuffers,
            });

            mediaItems.push({
              filename: `${safeFileBase}_part${entry.partNum}.wastickers`,
              zipBuffer,
            });
            chunks[entry.partNum - 1] = null;
          }

          await sendWastickersMediaGroup({ chatId, items: mediaItems });
        }
      }

      await tgCall("deleteMessage", {
        chat_id: chatId,
        message_id: statusMessageId,
      }).catch(() => {});

      await tgCall("sendMessage", {
        chat_id: chatId,
        text: buildSummaryMessage({
          lang,
          title: packTitle,
          totalStickers: totalConverted,
          totalParts: chunks.length,
          hasAnimatedOrVideo,
        }),
        parse_mode: "HTML",
        disable_web_page_preview: true,
        reply_markup: buildSummaryKeyboard(lang),
      });
    } catch {
      await safeEditMessage(chatId, statusMessageId, msg.failed);
    } finally {
      activeUsers.delete(userId);
    }
  }

  async function drainQueue() {
    if (processing) return;
    processing = true;
    try {
      while (queue.length > 0) {
        const job = queue.shift();
        await runConversionJob(job);
      }
    } finally {
      processing = false;
    }
  }

  async function handleUpdate(update) {
    if (!update || typeof update !== "object") return;

    if (update.callback_query) {
      const cq = update.callback_query;
      const userId = cq.from?.id;
      const chatId = cq.message?.chat?.id;
      const messageId = cq.message?.message_id;
      if (!userId || !chatId || !messageId) return;

      if (cq.data === "lang:toggle") {
        const current = getUserLang(userId, cq.from?.language_code);
        const next = current === "ar" ? "en" : "ar";
        setUserLang(userId, next);
        const nextMsg = getMessages(next);
        await tgCall("answerCallbackQuery", {
          callback_query_id: cq.id,
          text: nextMsg.langSwitched,
        }).catch(() => {});

        const isHelp =
          typeof cq.message?.text === "string" &&
          (cq.message.text.includes("How to use") ||
            cq.message.text.includes("طريقة الاستخدام"));
        await safeEditMessage(
          chatId,
          messageId,
          isHelp ? nextMsg.help : nextMsg.start,
          buildInlineKeyboard(next)
        );
      }
      return;
    }

    const message = update.message;
    if (!message || !message.chat || typeof message.text !== "string") return;

    const chatId = message.chat.id;
    const userId = message.from?.id ?? chatId;
    const lang = getUserLang(userId, message.from?.language_code);
    const msg = getMessages(lang);
    const text = message.text.trim();

    if (text.startsWith("/start")) {
      await tgCall("sendMessage", {
        chat_id: chatId,
        text: msg.start,
        parse_mode: "HTML",
        disable_web_page_preview: true,
        reply_markup: buildInlineKeyboard(lang),
      });
      return;
    }

    if (text.startsWith("/help")) {
      await tgCall("sendMessage", {
        chat_id: chatId,
        text: msg.help,
        parse_mode: "HTML",
        disable_web_page_preview: true,
        reply_markup: buildInlineKeyboard(lang),
      });
      return;
    }

    const packName = extractPackName(text);
    if (!packName) {
      await tgCall("sendMessage", {
        chat_id: chatId,
        text: msg.invalidLink,
        parse_mode: "HTML",
        disable_web_page_preview: true,
      });
      return;
    }

    if (activeUsers.has(userId)) {
      await tgCall("sendMessage", {
        chat_id: chatId,
        text: msg.alreadyQueued,
      });
      return;
    }

    if (queue.length >= MAX_QUEUE_SIZE) {
      await tgCall("sendMessage", {
        chat_id: chatId,
        text: msg.queueFull,
      });
      return;
    }

    const rate = checkUserRateLimit(userId);
    if (!rate.allowed) {
      await tgCall("sendMessage", {
        chat_id: chatId,
        text: msg.rateLimited(rate.waitMinutes),
      });
      return;
    }

    activeUsers.add(userId);
    const queuePos = queue.length + (processing ? 1 : 0);
    const initialText = queuePos > 0 ? msg.queued(queuePos) : msg.fetching;

    let sentStatus;
    try {
      sentStatus = await tgCall("sendMessage", {
        chat_id: chatId,
        text: initialText,
        parse_mode: "HTML",
      });
    } catch {
      activeUsers.delete(userId);
      return;
    }

    queue.push({
      chatId,
      userId,
      packName,
      lang,
      statusMessageId: sentStatus.message_id,
    });

    await drainQueue();
  }

  return {
    handleUpdate,
    getQueueLength: () => queue.length,
  };
}
