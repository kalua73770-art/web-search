# VoiceFlow Gemini Live token broker

Vercel Node.js functions used by the Android application.

- `POST /api/live-token`: provisions a single-use, short-lived token locked to `models/gemini-3.5-transcribe-live`, TEXT output and VERBATIM transcription.
- `GET /api/health`: reports service health and whether the server key is configured. It never returns the key.
- Required Vercel environment variable: `GEMINI_API_KEY`.

The long-lived Google API key remains on Vercel. Android receives only an ephemeral token, valid for one Live API session. The token endpoint has a best-effort per-instance IP limit; it is not a substitute for user authentication or a durable distributed rate limiter.
