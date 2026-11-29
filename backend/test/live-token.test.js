const test = require("node:test");
const assert = require("node:assert/strict");
const {
  normalizeLanguage,
  buildGoogleTokenPayload,
  parseGeminiApiKeys,
  GEMINI_TOKEN_URL,
} = require("../../api/live-token");

test("creates a one-use token constrained to the Transcribe Live model and text transcription", () => {
  assert.equal(GEMINI_TOKEN_URL, "https://generativelanguage.googleapis.com/v1alpha/auth_tokens");
  const payload = buildGoogleTokenPayload("auto", 0);
  assert.equal(payload.uses, 1);
  assert.equal(payload.newSessionExpireTime, "1970-01-01T00:01:00.000Z");
  assert.equal(payload.expireTime, "1970-01-01T00:15:00.000Z");
  assert.equal(payload.liveConnectConstraints.model, "gemini-3.5-transcribe-live");
  assert.deepEqual(payload.liveConnectConstraints.config, {
    responseModalities: ["TEXT"],
    inputAudioTranscription: { languageCodes: [] },
  });
  assert.equal("bidiGenerateContentSetup" in payload, false);
});

test("binds the selected Hindi and English language codes into token constraints", () => {
  assert.deepEqual(
    buildGoogleTokenPayload("hi", 0).liveConnectConstraints.config.inputAudioTranscription.languageCodes,
    ["hi-IN"]
  );
  assert.deepEqual(
    buildGoogleTokenPayload("en", 0).liveConnectConstraints.config.inputAudioTranscription.languageCodes,
    ["en-US"]
  );
});

test("parses comma-separated API keys, trims whitespace, and ignores empty entries", () => {
  assert.deepEqual(parseGeminiApiKeys(" KEY_ONE ,KEY_TWO,, KEY_THREE "), ["KEY_ONE", "KEY_TWO", "KEY_THREE"]);
  assert.deepEqual(parseGeminiApiKeys(" , , "), []);
});

test("normalizes Hindi, English and auto language preferences", () => {
  assert.equal(normalizeLanguage("Hindi"), "hi");
  assert.equal(normalizeLanguage("English"), "en");
  assert.equal(normalizeLanguage("Hinglish"), "auto");
});
