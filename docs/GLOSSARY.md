# Glossary — Skydive Android

Concise terms used across product, technical, security, and GTM docs. Where docs conflict, `docs/team/CHARTER.md` and the official Gemini Live API docs (ai.google.dev, accessed 2026-12-17) win.

| Term | Meaning |
|---|---|
| **Skydive (OpenAI)** | OpenAI's December 2026 macOS computer-use mode in the ChatGPT app: it watches the screen, hears/reads the user, answers, annotates, and operates apps with GPT-6.1 Terra. Closed source, macOS only. Our project is independent and unofficial. |
| **Skydive Android** | This project: an open-source, standalone Android app (`dev.skydive.android`) giving phones the core Skydive experience using Gemini 4 Live, with no PC, root, or Shizuku. "On-device" means it runs on the phone — audio and screen frames are processed by Google's Gemini API, not locally. |
| **Gemini 4 Live (`gemini-4-live`)** | Google's GA realtime multimodal model used by the app; send ID as `models/gemini-4-live`. Default fast mode omits `thinkingLevel` or uses `MINIMAL`; `LOW/MEDIUM/HIGH` enables background reasoning with async (`NON_BLOCKING`) tools. |
| **Live API** | Google's low-latency, bidirectional streaming API for Gemini models (voice, video frames, text, and tool calls) over a persistent session. |
| **BidiGenerateContent** | The Live API WebSocket method used here: `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` (v1beta). |
| **Setup handshake (`setup` / `setupComplete`)** | First message on the WebSocket declares model, audio/video modalities, tools, and instructions; the client must wait for `setupComplete` before sending input. Sessions have a 120-second client-inactivity timeout. |
| **PCM audio** | Raw 16-bit little-endian pulse-code modulation audio: mic input is 16 kHz mono (`audio/pcm;rate=16000`), model output is 24 kHz, sent base64-encoded in JSON messages. |
| **`realtimeInput`** | Live API client→server message carrying streaming audio, JPEG video frames (`image/jpeg`, ≤1 FPS), or text during a session. |
| **Barge-in (`interrupted`)** | When the user starts talking over the model, the server sends an interruption signal (`serverContent.interrupted` / `interruption`); the app must stop queued playback immediately so the user can take over. |
| **Turn / `turnComplete`** | A model response cycle. `turnComplete` marks the end of a turn; in thinking modes also track `interactionStatus` (`IN_PROGRESS`/`IDLE`). |
| **Transcription** | Live text of user speech (`serverContent.inputTranscription.text`) and model speech (`outputTranscription.text`) used for captions and logs. |
| **Function calling / tool call** | Model-requested action delivered as `toolCall.functionCalls[] {id,name,args}`; the app executes it and replies with `toolResponse.functionResponses[] {id,name,response}`. In-flight calls can be revoked with `toolCallCancellation.ids`. |
| **MediaProjection** | Android API for screen capture. Requires explicit user consent per session; the app captures JPEG frames (≤1 FPS) and must follow Android 14+ foreground-service start ordering. |
| **Foreground Service (FGS)** | Android service that keeps the live session, microphone, and screen capture running with a persistent notification. Android 14+ requires declaring FGS types (`microphone`, `mediaProjection`) and starting the service while the app is visible. |
| **AccessibilityService** | Android service the user enables in system settings; lets Skydive Android read the UI tree and perform actions: tap, long press, swipe, scroll, type, press keys/global actions, open apps/URLs, tap text. |
| **UI tree / Accessibility node** | The hierarchy of on-screen controls exposed via Accessibility (`AccessibilityNodeInfo`): text, content descriptions, bounds, clickable state — used to locate targets and verify state. |
| **Blocklist / safety gate** | Conservative in-app guardrails that refuse to observe or act on protected surfaces (banking, payments, installers, permission controller, system settings), block typing into password fields, and cap tool calls. Confirmation covers sends/deletes/payments; the user can stop instantly. No "strict security" claims. |
| **Ink overlay** | A click-through, non-focusable system overlay (`SYSTEM_ALERT_WINDOW`) drawn above other apps showing boxes, circles, arrows, labels, and tap ripples without blocking touch. |
| **HUD** | The draggable floating pill/panel showing agent state, live captions, mute, and stop controls. Rendered with classic Android Views/Canvas inside `WindowManager` for reliability. |
| **Onboarding / Go Live** | In-app first-run flow: Gemini API key, permissions, Accessibility enablement, overlay grant, screen-capture consent, then one-tap "Go Live". |
| **API key (BYO key)** | User's own Google AI Studio key for `gemini-4-live`. Encrypted at rest with an Android Keystore-backed key (e.g., AES-GCM), never logged, excluded from backups; billing and quota are between the user and Google. |
| **Obtainium** | Open-source Android app that installs and auto-updates APKs directly from GitHub Releases using a repo URL; our recommended update channel. |
| **F-Droid** | Community FOSS Android app store; planned after launch. Requires free-software dependencies, reproducible builds, metadata, and disclosure of network-service dependencies (Gemini Live). |
| **GitHub Releases** | Primary distribution channel: tagged `vX.Y.Z` releases with signed APK, `SHA-256SUMS`, release notes, and source archives. |
| **Freefall / Skydive-Mobile / spacedive** | Existing open-source alternatives: Freefall (host-based desktop + Android client, MIT), Skydive-Mobile (Android companion to a Mac host, MIT), spacedive (native macOS Gemini Live app, MIT). None is a standalone on-phone Android agent. |
