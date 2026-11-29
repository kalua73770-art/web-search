# Ajmat VoiceFlow 1.4.4

Ajmat VoiceFlow is an Android voice-typing companion. It keeps the user's existing keyboard (including Samsung Keyboard) and shows a compact floating mic control.

## Cloud transcription

Version 1.4.4 uses Google Gemini 3.5 Transcribe Live:

- Model: `models/gemini-3.5-transcribe-live`
- Connection: direct Android-to-Gemini WebSocket
- Audio: mono PCM16, 16 kHz, streamed in approximately 100 ms chunks
- Transcription: VERBATIM mode, with auto language detection or explicit Hindi/English selection
- Final event: `serverContent.inputTranscription.text`; interim events are shown as listening status
- Offline Whisper is no longer used by the floating dictation flow; a network connection is required.

Audio is streamed to Google while the microphone is active. VoiceFlow does not save dictated text or audio in diagnostic logs. Temporary local WAV data is deleted when dictation finishes or is cancelled.

## Secure API key handling

The Android app never contains the long-lived Google API key.

1. The app requests a one-use ephemeral token from the Vercel route `POST /api/live-token`.
2. Vercel reads `GEMINI_API_KEY` from its Environment Variables and provisions a one-use, short-lived ephemeral token without pre-binding session setup fields.
3. Android connects to `BidiGenerateContentConstrained` using the `access_token` query parameter, then sends the Live setup frame. Auto-detect omits `languageCodes`; Hindi and English pass `hi-IN` or `en-US`.
4. The token is configured for one Live API session and expires.

Required Vercel environment variable:

```text
GEMINI_API_KEY
```

Vercel endpoints:
- `GET /api/health` — returns service health and whether the secret is configured (never returns the key).
- `POST /api/live-token` — mints a one-use ephemeral token that expires after 15 minutes; each session must start within 60 seconds.

The token broker uses a best-effort per-instance IP rate limit. It is suitable for the intended small personal test group, but it is not a substitute for durable user authentication or distributed rate limiting if the app is opened to the public.

## App setup

1. Install Ajmat VoiceFlow and grant Microphone permission.
2. Allow Display over other apps.
3. Enable the optional VoiceFlow Accessibility Paste Helper.
4. Keep Samsung Keyboard selected.
5. Start the floating control. Wait for the Gemini connection, then speak.
6. Press the checkmark to finish; VoiceFlow copies and attempts to paste the final transcript.

Choose Auto Detect, Hindi, or English from the app screen. Auto Detect lets Gemini identify the language.

## Permissions

Required:
- Microphone
- Internet
- Display over other apps
- Notifications on Android 13+ for the foreground microphone service

Optional:
- Accessibility / Paste Helper. It detects the focused editable field and inserts the final transcript. It does not read or store text already in the field.

## Privacy and limits

The Free Tier model may use submitted audio/transcripts to improve Google products. Do not dictate sensitive legal, financial, or personal information on the Free Tier unless that data handling is acceptable to you. The app sends audio to Google in real time; do not use it without a network connection.

Each ephemeral token is limited to one Live API session. Google Live session and account quota limits still apply. Latency and Hindi/Hinglish accuracy must be checked on the actual Samsung device and network; no fixed response time is guaranteed.

## Diagnostics

Local logs include connection status, timings, PCM byte counts and errors. When setup times out, the error now reports the last known stage (token request, WebSocket opening, WebSocket opened, or waiting for `setupComplete`). Dictated words and audio are not logged. Use **Copy diagnostic logs** when reporting a problem.
