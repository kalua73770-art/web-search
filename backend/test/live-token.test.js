const test = require("node:test");
const assert = require("node:assert/strict");
const {
  MODEL,
  normalizeLanguage,
  buildGoogleTokenPayload,
  parseGeminiApiKeys,
  GEMINI_TOKEN_URL,
} = require("../../api/live-token");

test("uses the v1alpha ephemeral-token endpoint and locks Live constraints", () => {
  assert.equal(GEMINI_TOKEN_URL, "https://generativelanguage.googleapis.com/v1alpha/auth_tokens");
  const payload = buildGoogleTokenPayload("auto", 0);
  assert.equal(payload.uses, 1);
  assert.equal(payload.liveConnectConstraints.model, MODEL);
  assert.deepEqual(payload.liveConnectConstraints.config.generationConfig.responseModalities, ["TEXT"]);
  assert.equal(payload.liveConnectConstraints.config.inputAudioTranscription.mode, "VERBATIM");
});

test("auto language allows Gemini to identify the spoken language", () => {
  assert.deepEqual(
    buildGoogleTokenPayload("auto", 0).liveConnectConstraints.config.inputAudioTranscription.languageCodes,
    [],
  );
});

test("Hindi and English selections map to explicit BCP-47 language tags", () => {
  assert.deepEqual(
    buildGoogleTokenPayload("hi", 0).liveConnectConstraints.config.inputAudioTranscription.languageCodes,
    ["hi-IN"],
  );
  assert.deepEqual(
    buildGoogleTokenPayload("english", 0).liveConnectConstraints.config.inputAudioTranscription.languageCodes,
    ["en-US"],
  );
});

test("parses comma-separated API keys, trims whitespace, and ignores empty entries", () => {
  assert.deepEqual(parseGeminiApiKeys(" KEY_ONE ,KEY_TWO,, KEY_THREE "), ["KEY_ONE", "KEY_TWO", "KEY_THREE"]);
  assert.deepEqual(parseGeminiApiKeys(" , , "), []);
});

test("ephemeral token permits one session, with a one-minute start window and 15-minute lifetime", () => {
  const payload = buildGoogleTokenPayload("auto", 1_000);
  assert.equal(payload.newSessionExpireTime, "1970-01-01T00:01:01.000Z");
  assert.equal(payload.expireTime, "1970-01-01T00:15:01.000Z");
  assert.equal(normalizeLanguage("Hinglish"), "auto");
});
