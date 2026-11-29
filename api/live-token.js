const MODEL = "models/gemini-3.5-transcribe-live";
const RATE_WINDOW_MS = 60_000;
const RATE_LIMIT = 30;
const requestsByIp = new Map();

function normalizeLanguage(value) {
  const language = String(value || "auto").trim().toLowerCase();
  if (["hi", "hindi", "hi-in"].includes(language)) return "hi";
  if (["en", "english", "en-us"].includes(language)) return "en";
  return "auto";
}

function buildGoogleTokenPayload(language, now = Date.now()) {
  const normalized = normalizeLanguage(language);
  const languageCodes = normalized === "hi"
    ? ["hi-IN"]
    : normalized === "en"
      ? ["en-US"]
      : [];

  return {
    uses: 1,
    newSessionExpireTime: new Date(now + 60_000).toISOString(),
    expireTime: new Date(now + 15 * 60_000).toISOString(),
    liveConnectConstraints: {
      model: MODEL,
      config: {
        generationConfig: { responseModalities: ["TEXT"] },
        inputAudioTranscription: {
          mode: "VERBATIM",
          languageCodes,
        },
      },
    },
  };
}

function sendJson(res, status, body) {
  res.statusCode = status;
  res.setHeader("Content-Type", "application/json; charset=utf-8");
  res.setHeader("Cache-Control", "no-store, max-age=0");
  res.setHeader("Pragma", "no-cache");
  res.end(JSON.stringify(body));
}

function allowRequest(ip, now = Date.now()) {
  const current = requestsByIp.get(ip);
  if (!current || now - current.startedAt >= RATE_WINDOW_MS) {
    requestsByIp.set(ip, { startedAt: now, count: 1 });
    return true;
  }
  if (current.count >= RATE_LIMIT) return false;
  current.count += 1;
  return true;
}

async function handler(req, res) {
  res.setHeader("Access-Control-Allow-Origin", "*");
  res.setHeader("Access-Control-Allow-Methods", "POST, OPTIONS");
  res.setHeader("Access-Control-Allow-Headers", "Content-Type");
  if (req.method === "OPTIONS") {
    res.statusCode = 204;
    return res.end();
  }
  if (req.method !== "POST") {
    return sendJson(res, 405, { error: { code: "METHOD_NOT_ALLOWED", message: "Use POST." } });
  }

  const apiKey = process.env.GEMINI_API_KEY;
  if (!apiKey) {
    return sendJson(res, 503, {
      error: {
        code: "MISSING_API_KEY",
        message: "GEMINI_API_KEY is not configured in Vercel Environment Variables.",
      },
    });
  }

  const ip = String(req.headers["x-forwarded-for"] || req.socket?.remoteAddress || "unknown")
    .split(",")[0].trim();
  if (!allowRequest(ip)) {
    return sendJson(res, 429, {
      error: { code: "RATE_LIMITED", message: "Too many token requests. Try again shortly." },
    });
  }

  let body = req.body;
  if (typeof body === "string") {
    try { body = JSON.parse(body); } catch (_) { body = {}; }
  }
  const language = normalizeLanguage(body && body.language);
  const payload = buildGoogleTokenPayload(language);

  try {
    const googleResponse = await fetch("https://generativelanguage.googleapis.com/v1beta/auth_tokens", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "x-goog-api-key": apiKey,
      },
      body: JSON.stringify(payload),
    });
    const data = await googleResponse.json().catch(() => ({}));
    if (!googleResponse.ok) {
      const status = googleResponse.status === 429 ? 429 : 502;
      return sendJson(res, status, {
        error: {
          code: "GEMINI_TOKEN_ISSUE_FAILED",
          message: data.error?.message || "Google could not issue a Live API token.",
        },
      });
    }
    if (typeof data.name !== "string" || !data.name.startsWith("auth_tokens/")) {
      return sendJson(res, 502, {
        error: { code: "INVALID_GEMINI_TOKEN_RESPONSE", message: "Google returned an invalid ephemeral token." },
      });
    }

    return sendJson(res, 200, {
      token: data.name,
      model: MODEL,
      language,
      expiresAt: data.expireTime || payload.expireTime,
    });
  } catch (error) {
    return sendJson(res, 502, {
      error: { code: "GEMINI_UNAVAILABLE", message: "Could not reach Gemini token service." },
    });
  }
}

module.exports = handler;
module.exports.MODEL = MODEL;
module.exports.normalizeLanguage = normalizeLanguage;
module.exports.buildGoogleTokenPayload = buildGoogleTokenPayload;
