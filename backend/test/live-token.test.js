const test = require("node:test");
const assert = require("node:assert/strict");
const {
  normalizeLanguage,
  buildGoogleTokenPayload,
  parseGeminiApiKeys,
  GEMINI_TOKEN_URL,
} = require("../../api/live-token");

test("uses the known-good VoiceFlow v1alpha ephemeral-token route", () => {
  assert.equal(GEMINI_TOKEN_URL, "https://generativelanguage.googleapis.com/v1alpha/auth_tokens");
});

test("keeps the known-good token payload unconstrained and one-use", () => {
  const payload = buildGoogleTokenPayload("auto", 0);
  assert.deepEqual(payload, {
    uses: 1,
    newSessionExpireTime: "1970-01-01T00:01:00.000Z",
    expireTime: "1970-01-01T00:15:00.000Z",
  });
  assert.equal("liveConnectConstraints" in payload, false);
});

test("creates the same compatible token payload for Hindi, English and auto-detect", () => {
  for (const language of ["auto", "hi", "en"]) {
    const payload = buildGoogleTokenPayload(language, 0);
    assert.equal(payload.uses, 1);
    assert.equal("liveConnectConstraints" in payload, false);
  }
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
