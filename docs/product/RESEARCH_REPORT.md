# Skydive Android — Research Report

**For:** reviewer · **Date:** 2026-12-17 · **Sources accessed:** 2026-12-17 (unless noted)

## 1. Landscape: what OpenAI Skydive is and why Android needs an equivalent

OpenAI launched **Skydive** on 2026-12-14 inside the ChatGPT desktop app for **macOS 26+**: a live computer-use agent that streams desktop video and mic audio to **GPT-6.1 Terra**, switches between voice and text, replies aloud, annotates over apps, and clicks/types through the desktop ([openai.com/index/meet-skydive](https://openai.com/index/meet-skydive/); [help.openai.com](https://help.openai.com/en/articles/20001745-using-skydive-on-your-mac); [VentureBeat](https://venturebeat.com/orchestration/openai-unveils-skydive-a-persistent-audio-visual-agent-that-controls-your-entire-computer-by-voice-in-near-realtime)). It is proprietary and Mac-bound. 

Open-source work around it is desktop-tethered: **Freefall** (Linux/Windows/Android client for Skydive's WebRTC protocol), **Skydive-Mobile** (Android companion to a Mac host), **spacedive** (Gemini Live agent on macOS), and **open-skydive**. None is a standalone, no-PC, no-root Android agent using native `AccessibilityService` + `MediaProjection`. That gap is our product (`GO_TO_MARKET.md`; GitHub survey 2026-12-17).

## 2. User problem and wedge

On a phone, when someone is stuck in an app, nothing can *see* the screen, *talk* them through it, *point* at the right control, and *do it* on request. Existing computer-use agents need a PC, root, or Shizuku. Target users are everyday navigators (Maya), hands-busy multitaskers (Sam), and low-vision/motor-access users (Rosa) (`PRD.md`).

**Wedge:** phone-native and standalone; open source; bring-your-own Gemini key; **guide-first** annotations ("show me where") build trust before "do it for me"; visible HUD and one-tap Stop. Positioning is honest: "runs on the phone" does **not** mean local processing — screen frames and mic audio go to Google's Gemini API (`THREAT_MODEL.md` §7.2).

## 3. Gemini 4 Live API findings

From `LIVE_API_SPEC.md` and `AGENT_PROMPT_AND_TOOLS.md` (against [ai.google.dev/gemini-api/docs/live](https://ai.google.dev/gemini-api/docs/live), [/models/gemini-4-live](https://ai.google.dev/gemini-api/docs/models/gemini-4-live), [/live-api/tools](https://ai.google.dev/gemini-api/docs/live-api/tools), [/live-api/thinking](https://ai.google.dev/gemini-api/docs/live-api/thinking), [/api/live](https://ai.google.dev/api/live)):

- **Transport:** `gemini-4-live` is **BidiGenerateContent WebSocket only** (v1beta). Raw WebSocket JSON is lowerCamelCase; enums are uppercase. Model resource must be `models/gemini-4-live`.
- **Handshake:** send exactly one `setup` first, then wait for `setupComplete`; never send audio/video/text/tool responses before it.
- **Media:** mic input raw PCM16LE mono 16 kHz (`audio/pcm;rate=16000`); model output 24 kHz PCM16LE (`audio/pcm;rate=24000`), response modality `AUDIO` only; transcripts via top-level `inputAudioTranscription` / `outputAudioTranscription`. Screen frames are JPEG ≤ 1 FPS.
- **Tools:** `toolCall.functionCalls[] {id,name,args}`; reply with one `toolResponse` per `toolCall`, matching `id`/`name` once. The server never executes tools. `toolCallCancellation.ids` is a top-level message; do not respond for cancelled ids.
- **Thinking:** default fast mode (omit `thinkingLevel` or `MINIMAL`) permits **BLOCKING** tools — chosen for sequential UI steps. `LOW/MEDIUM/HIGH` require `NON_BLOCKING` tools and forbid `scheduling`; `turnComplete` fires per utterance, so idle requires `interactionStatus: IDLE`. `thinkingBudget`, `XHIGH`, `enableAffectiveDialog` are rejected.
- **Session:** 120 s client inactivity closes with `1008` (no `GoAway`); Ping/Pong and `audioStreamEnd` do not reset it. Enable `sessionResumption` and `contextWindowCompression.slidingWindow`; handle `goAway` and close codes dynamically.
- **Verified discrepancies:** no `interruption` wire field (use `serverContent.interrupted`); resumption handle field is `newHandle`, not `token`; thinking config lives under `generationConfig`; `systemInstruction` is a `Content` object, not a string; `proactiveAudio: false` errors; session-lifetime docs conflict (~10 vs ~60 min); current docs recommend `gemini-live-1` for new agents while `gemini-4-live` stays GA — keep the model ID in one constant for migration.

## 4. Android platform findings

From `ANDROID_PLATFORM_SPEC.md` ([developer.android.com](https://developer.android.com/media/grow/media-projection), [Android 14 FGS](https://developer.android.com/about/versions/14/changes/fgs-types-required), [AccessibilityService](https://developer.android.com/guide/topics/ui/accessibility/service), [Android 12 untrusted touch](https://developer.android.com/about/versions/12/behavior-changes-12), accessed 2026-12-17):

- **MediaProjection/FGS (API 34+):** fresh user consent every session → start `mediaProjection|microphone` foreground service and call `startForeground()` → only then `getMediaProjection()` → register callback before `createVirtualDisplay()` → create the virtual display once per projection. Rotation uses `onCapturedContentResize`/`resize`/`setSurface`, never a second `createVirtualDisplay`. `onStop()` (user stop, lock on Android 15 QPR1+) must release everything.
- **Capture pipeline:** `ImageReader` RGBA_8888 (≥2 images); handle `rowStride` padding or JPEGs skew; crop, scale long side ≤1024 px, JPEG ~75, drop >500 KB, throttle ≤1 FPS. Our own overlays are captured, so hide HUD/ink (`View.INVISIBLE`, discard intervening frames) before encoding; never use `FLAG_SECURE` on overlays.
- **AccessibilityService:** protected by `BIND_ACCESSIBILITY_SERVICE`; gestures via `dispatchGesture` (tap 50 ms, long-press 600–800 ms, swipe 200–400 ms); text via `ACTION_SET_TEXT`/`ACTION_FOCUS` with paste fallback; UI-tree bounds normalized to 0–1000; mask password nodes; re-check foreground package and blocklist before every action.
- **Overlay touch pass-through:** on API 31+, a non-touchable overlay with `alpha > 0.8` blocks touches; set ink `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` and `alpha ≤ min(0.8, getMaximumObscuringOpacityForTouch())`. HUD is a separate touchable `FLAG_NOT_TOUCH_MODAL` window; overlays use classic Views (`ComposeView` needs manually set lifecycle owners).
- **Audio:** `AudioRecord` `VOICE_COMMUNICATION`, 16 kHz mono, urgent-audio thread; `AudioTrack` `USAGE_ASSISTANT`, 24 kHz mono, low-latency, `pause/flush` on `interrupted`; transient audio focus.
- **Keystore:** per-install AES-256-GCM key in `AndroidKeyStore`, ciphertext + IV in app-private prefs, backups disabled. Sideloaded apps face Android 13+ "Restricted settings" for Accessibility; OEMs (Xiaomi, Huawei, Samsung) need autostart/battery/overlay help. Google Play restricts general AccessibilityService use, so v0.1 targets sideload/GitHub Releases.

## 5. Architecture decision summary

- **Single on-device Android app (Kotlin, Compose UI, classic-View overlays):** no PC, root, Shizuku, or backend.
- **Direct phone → Google WebSocket** via OkHttp with host allowlist, TLS only, system CAs, no cleartext; key sent only at connect, never logged. **BYO long-lived API key** encrypted with Keystore — chosen because there is no backend in a one-day build; ephemeral tokens are the documented production path (`THREAT_MODEL.md` §7.3).
- **Normalized 0–1000 coordinates** across tools and UI tree decouple model vision from device resolution/density and make validation/clamping trivial.
- **Fast mode + BLOCKING tools, 13-tool registry** (tap, long-press, swipe, scroll, type, keys, open app/URL, wait, UI tree, tap text, annotate/clear, ask confirmation) with **code-enforced SafetyGuard** (blocklist, password fields, budgets, cancellation) independent of the prompt; prompt marks screen text as untrusted data against injection.
- **Pure-Kotlin logic** (protocol codec, validation, safety, prompt, state machine) so it is testable on the JVM.

## 6. Key risks, residual gaps and validation plan

**Risks/gaps:** long-lived key on device (accepted for power-user v0.1; move to ephemeral tokens before broader release); prompt injection unsolved (guards + visible HUD + confirmation only reduce it); blocklist is heuristic and misses web banking; free-tier Gemini content may be human-reviewed (disclose; paid tier for sensitive use); `gemini-4-live` recommendation drift; Play policy may reject AccessibilityService; **no local emulator (no KVM)** so hardware paths are unverified until a real phone runs. Doc conflicts to reconcile: `AGENT_PROMPT_AND_TOOLS.md` rejects voice "yes" for confirmations while `UX_FLOWS.md` §6.2 accepts it; PRD P0 breadth exceeds the hackathon slice.

**Validation (`QA_PLAN.md`):** (1) JVM tests against a **mock WebSocket server** — PT-01…16 cover handshake, setup-before-input, PCM/JPEG formats, tool round-trips/cancellation, inactivity timeout, stop cleanup, no-key-in-logs; plus tool validation, safety/blocklist, prompt, state-machine and fake-cipher tests; (2) lint, debug/release builds, APK/secrets/network-config inspection; (3) GitHub Actions CI (tests, lint, builds, secrets scan, best-effort emulator smoke, no live Gemini key); (4) **manual on-device script** on a real Android 14+ phone covering onboarding, Keystore, WebSocket, audio/barge-in, capture, tools, overlay pass-through, HUD, Stop and safety. Every P0 row needs automated plus device evidence before release.

**Sources:** `docs/technical/*`, `docs/product/*`, `docs/security/THREAT_MODEL.md`, `docs/quality/QA_PLAN.md`; web sources accessed 2026-12-17.
