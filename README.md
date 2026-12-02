# Ajmat VoiceFlow 1.5.12

Ajmat VoiceFlow is an Android voice-typing companion. It keeps the user's existing keyboard (including Samsung Keyboard) and shows one small floating microphone button.

## One-button dictation

1. Open Ajmat VoiceFlow and tap TURN VOICEFLOW ON once.
2. VoiceFlow can establish a warm Gemini Live connection in the background.
3. Open any text field. When the software keyboard appears, a small floating mic is shown.
4. Tap once to start speaking. Tap again to finish, transcribe, and insert the text.
5. Repeated dictation turns reuse the same Gemini Live WebSocket when the connection remains valid.

The connection is only warmed while VoiceFlow is ON. Turn VoiceFlow OFF to stop the foreground service and close the Live session. Google can close a Live WebSocket after approximately 10 minutes; when that happens, the next mic tap obtains a fresh token and reconnects. A fixed millisecond-level connection time cannot be guaranteed because network and server latency vary.

The "Keep Gemini connected while VoiceFlow is ON" setting is enabled by default. Turn it off to connect only when the mic is tapped.

## Cloud transcription

Version 1.5.0 uses Google Gemini 3.5 Transcribe Live:

- Model: models/gemini-3.5-transcribe-live
- Connection: direct Android-to-Gemini WebSocket
- Audio: mono PCM16, 16 kHz, streamed in approximately 100 ms chunks
- Transcription: verbatim mode, with auto language detection or explicit Hindi/English selection
- Final event: serverContent.inputTranscription.text; interim events are shown as listening status
- Offline Whisper is not used by the floating dictation flow; a network connection is required.

Audio is streamed to Google while the microphone is active. VoiceFlow does not save dictated text or audio in diagnostic logs. Temporary local WAV data is deleted when dictation finishes or is cancelled.

## Output language

Choose one option in the app:

- **Auto detect** — lets Gemini detect the spoken language and keeps the model's original script.
- **Hindi** — sends a Hindi language hint and keeps Devanagari output.
- **English** — sends an English language hint.
- **Hinglish** — leaves language detection open so Hindi-English code-switching is not forced into Hindi-only recognition, then transliterates any Devanagari output into Latin letters using Android ICU. Roman spellings remain best-effort and may not match every colloquial spelling.

Changing the language while VoiceFlow is ON reconnects the idle Live session so the next dictation uses the new setting.

## Direct text insertion

The optional Accessibility helper shows the floating mic when Android reports the software keyboard window; it does not require every app to expose a standard editable node. This is important for custom chat composers and note editors. When insertion is supported, VoiceFlow uses Android's ACTION_SET_TEXT at the current cursor/selection. Placeholder hints such as "Message…" and "Search" are excluded from the existing text, so they are not inserted before the transcript.

The dictated transcript is also copied to the clipboard even when direct insertion succeeds. For custom editors that reject direct insertion, VoiceFlow uses the clipboard and Android paste action. The system may briefly show its paste preview.

## Secure API key handling

The Android app never contains the long-lived Google API key.

1. Android sends health checks and one-use token requests through a small Cloudflare Worker gateway; the gateway forwards only GET /api/health and POST /api/live-token to Vercel. Android falls back to Vercel directly if the gateway is unreachable.
2. The Cloudflare Worker does not store the Gemini API key. Vercel reads GEMINI_API_KEY from its Environment Variables and provisions a one-use, short-lived ephemeral token without pre-binding session setup fields.
3. Android connects directly to Gemini's BidiGenerateContentConstrained WebSocket using the access_token query parameter, then sends the Live setup frame. Auto-detect and Hinglish omit languageCodes; Hindi passes hi-IN; English passes en-US.
4. The token is configured for one Live API session and expires.

Required Vercel environment variable: GEMINI_API_KEY

Backend endpoints (forwarded through the Cloudflare Worker gateway):
- GET /api/health — returns service health and whether the secret is configured (never returns the key).
- POST /api/live-token — mints a one-use ephemeral token that expires after 15 minutes; each session must start within 60 seconds.
- The gateway is restricted to these two paths and forwards the caller IP for the Vercel token broker's rate limiter.

The token broker uses a best-effort per-instance IP rate limit. It is suitable for the intended small personal test group, but it is not a substitute for durable user authentication or distributed rate limiting if the app is opened to the public.

## Permissions

Required:
- Microphone
- Internet
- Display over other apps
- Notifications on Android 13+ for the foreground service

For automatic keyboard visibility detection and insertion:
- Enable Ajmat VoiceFlow in Android Accessibility settings.
- On Android 13+ install flows that restrict accessibility services, open App info and allow restricted settings if Android asks.

The floating button appears when the software keyboard window is detected, even if the active app does not expose a standard editable node. Automatic insertion into custom or protected editors remains app-dependent; the transcript is still available on the clipboard.

## Privacy and limits

The Free Tier model may use submitted audio/transcripts to improve Google products. Do not dictate sensitive legal, financial, or personal information on the Free Tier unless that data handling is acceptable to you. The app sends audio to Google in real time; do not use it without a network connection.

Each ephemeral token is limited to one Live API session. The warm WebSocket is reused across multiple dictated turns by sending audioStreamEnd after each turn. Google may close an individual WebSocket after around 10 minutes; VoiceFlow detects disconnection and reconnects on the next mic tap. Latency, transliteration quality, and app-specific keyboard behavior must be checked on the actual Samsung device.

## Diagnostics

Local logs include connection status, timings, PCM byte counts and errors. Dictated words and focused-field text are not logged. Use Copy diagnostic logs when reporting a problem.
