const test = require("node:test");
const assert = require("node:assert/strict");
const {
  normalizeLanguage,
  buildGoogleTokenPayload,
  parseGeminiApiKeys,
  GEMINI_TOKEN_URL,
} = require("../../api/live-token");

test("uses the documented v1beta auth_tokens endpoint for session-resumable Live tokens", () => {
  assert.equal(GEMINI_TOKEN_URL, "https://generativelanguage.googleapis.com/v1beta/auth_tokens");
  const payload = buildGoogleTokenPayload("auto", 0);
  assert.equal(payload.uses, 1);
  assert.equal(payload.newSessionExpireTime, "1970-01-01T00:01:00.000Z");
  assert.equal(payload.expireTime, "1970-01-01T12:00:00.000Z");
  assert.equal(payload.liveConnectConstraints.model, "models/gemini-3.5-transcribe-live");
  assert.deepEqual(payload.liveConnectConstraints.config.sessionResumption, {});
});

test("authorizes resumption for Hindi, English and auto-detect sessions", () => {
  for (const language of ["auto", "hi", "en"]) {
    const payload = buildGoogleTokenPayload(language, 0);
    assert.equal(payload.uses, 1);
    assert.deepEqual(payload.liveConnectConstraints.config.sessionResumption, {});
  }
});

test("keeps the ephemeral token expiry inside the documented 20-hour maximum", () => {
  const now = Date.UTC(2026, 10, 30);
  const payload = buildGoogleTokenPayload("auto", now);
  assert.equal(Date.parse(payload.expireTime) - now, 12 * 60 * 60 * 1000);
});

test("parses comma-separated API keys, trims whitespace, and ignores empty entries", () => {
  assert.deepEqual(parseGeminiApiKeys(" KEY_ONE ,KEY_TWO,, KEY_THREE "), ["KEY_ONE", "KEY_TWO", "KEY_THREE"]);
  assert.deepEqual(parseGeminiApiKeys(" , , "), []);
});

test("normalizes Hindi, English and auto language preferences", () => {
  assert.equal(normalizeLanguage("Hindi"), "hi");
  assert.equal(normalizeLanguage("English"), "en");
  assert.equal(normalizeLanguage("Hinglish"), "hi");
});
