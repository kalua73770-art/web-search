# Ajmat VoiceFlow 1.5.0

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
- **Hinglish** — sends a Hindi language hint and transliterates Devanagari text into Latin letters using Android ICU on Android 10 or later. Transliteration is best-effort and may not match colloquial spellings exactly.

Changing the language while VoiceFlow is ON reconnects the idle Live session so the next dictation uses the new setting.

## Direct text insertion

The optional Accessibility helper detects the keyboard and focused editable field. It first tries Android's ACTION_SET_TEXT to insert at the current cursor/selection without putting the transcript on the clipboard. To preserve existing text around the cursor, it reads only the currently focused editable field momentarily in memory; it does not log, save, or upload that field content.

Some apps use custom editors that do not support direct insertion. In those cases VoiceFlow falls back to the clipboard and Android paste action. The clipboard may briefly show the system's paste preview in those apps.

## Secure API key handling

The Android app never contains the long-lived Google API key.

1. The app requests a one-use ephemeral token from the Vercel route POST /api/live-token.
2. Vercel reads GEMINI_API_KEY from its Environment Variables and provisions a one-use, short-lived ephemeral token without pre-binding session setup fields.
3. Android connects to BidiGenerateContentConstrained using the access_token query parameter, then sends the Live setup frame. Auto-detect omits languageCodes; Hindi and Hinglish pass hi-IN; English passes en-US.
4. The token is configured for one Live API session and expires.

Required Vercel environment variable: GEMINI_API_KEY

Vercel endpoints:
- GET /api/health — returns service health and whether the secret is configured (never returns the key).
- POST /api/live-token — mints a one-use ephemeral token that expires after 15 minutes; each session must start within 60 seconds.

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

The floating button is hidden when no keyboard is visible and appears when an editable field and software keyboard are detected. Some custom app editors may not expose standard accessibility information, so automatic detection/insertion is best-effort.

## Privacy and limits

The Free Tier model may use submitted audio/transcripts to improve Google products. Do not dictate sensitive legal, financial, or personal information on the Free Tier unless that data handling is acceptable to you. The app sends audio to Google in real time; do not use it without a network connection.

Each ephemeral token is limited to one Live API session. The warm WebSocket is reused across multiple dictated turns by sending audioStreamEnd after each turn. Google may close an individual WebSocket after around 10 minutes; VoiceFlow detects disconnection and reconnects on the next mic tap. Latency, transliteration quality, and app-specific keyboard behavior must be checked on the actual Samsung device.

## Diagnostics

Local logs include connection status, timings, PCM byte counts and errors. Dictated words and focused-field text are not logged. Use Copy diagnostic logs when reporting a problem.
