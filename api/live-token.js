const MODEL = "models/gemini-3.5-transcribe-live";
const GEMINI_TOKEN_URL = "https://generativelanguage.googleapis.com/v1alpha/auth_tokens";
const RATE_WINDOW_MS = 60_000;
const RATE_LIMIT = 30;
const requestsByIp = new Map();

function parseGeminiApiKeys(value) {
  return String(value || "").split(",").map((key) => key.trim()).filter(Boolean);
}

function shouldTryNextKey(status, data) {
  const message = String(data?.error?.message || "").toLowerCase();
  const statusName = String(data?.error?.status || "").toUpperCase();
  return status === 401 || status === 403 || status === 429 ||
    statusName === "RESOURCE_EXHAUSTED" || statusName === "PERMISSION_DENIED" ||
    /quota|rate.?limit|api key.*(invalid|not valid)|invalid api key/.test(message);
}

function normalizeLanguage(value) {
  const language = String(value || "auto").trim().toLowerCase();
  if (["hi", "hindi", "hi-in"].includes(language)) return "hi";
  if (["en", "english", "en-us"].includes(language)) return "en";
  return "auto";
}

function buildGoogleTokenPayload(language, now = Date.now()) {
  const normalizedLanguage = normalizeLanguage(language);
  const languageCodes = normalizedLanguage === "hi"
    ? ["hi-IN"]
    : normalizedLanguage === "en"
      ? ["en-US"]
      : [];

  // v1alpha REST accepts the wire-level bidiGenerateContentSetup field.
  // The SDK's liveConnectConstraints property is converted to this shape
  // before it is sent; posting the SDK property directly is rejected.
  return {
    uses: 1,
    newSessionExpireTime: new Date(now + 60_000).toISOString(),
    expireTime: new Date(now + 15 * 60_000).toISOString(),
    bidiGenerateContentSetup: {
      model: MODEL,
      generationConfig: { responseModalities: ["TEXT"] },
      inputAudioTranscription: { languageCodes },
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

  const apiKeys = parseGeminiApiKeys(process.env.GEMINI_API_KEY);
  if (!apiKeys.length) {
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

  let lastError = null;
  for (let index = 0; index < apiKeys.length; index += 1) {
    try {
      const googleResponse = await fetch(GEMINI_TOKEN_URL, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-goog-api-key": apiKeys[index],
        },
        body: JSON.stringify(payload),
      });
      const data = await googleResponse.json().catch(() => ({}));
      if (!googleResponse.ok) {
        lastError = data.error?.message || `Google token request failed (${googleResponse.status}).`;
        if (index < apiKeys.length - 1 && shouldTryNextKey(googleResponse.status, data)) continue;
        return sendJson(res, googleResponse.status === 429 ? 429 : 502, {
          error: { code: "GEMINI_TOKEN_ISSUE_FAILED", message: lastError },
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
      lastError = "Could not reach Gemini token service.";
      if (index < apiKeys.length - 1) continue;
    }
  }

  return sendJson(res, 502, {
    error: { code: "GEMINI_UNAVAILABLE", message: lastError || "Could not reach Gemini token service." },
  });
}

module.exports = handler;
module.exports.MODEL = MODEL;
module.exports.GEMINI_TOKEN_URL = GEMINI_TOKEN_URL;
module.exports.normalizeLanguage = normalizeLanguage;
module.exports.parseGeminiApiKeys = parseGeminiApiKeys;
module.exports.shouldTryNextKey = shouldTryNextKey;
module.exports.buildGoogleTokenPayload = buildGoogleTokenPayload;
