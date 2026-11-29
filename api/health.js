module.exports = function handler(req, res) {
  res.setHeader("Content-Type", "application/json; charset=utf-8");
  res.setHeader("Cache-Control", "no-store, max-age=0");
  if (req.method !== "GET") {
    res.statusCode = 405;
    return res.end(JSON.stringify({ ok: false, error: "Use GET." }));
  }
  res.statusCode = 200;
  return res.end(JSON.stringify({
    ok: true,
    service: "Ajmat VoiceFlow Gemini Live token broker",
    model: "models/gemini-3.5-transcribe-live",
    configured: Boolean(process.env.GEMINI_API_KEY),
  }));
};
