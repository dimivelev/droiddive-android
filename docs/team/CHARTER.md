# DroidDive — Team Charter (v1, 2026-12-17)

## Mission
Build an open-source, on-device Android app that gives ordinary Android phones the core
"DroidDive" experience: the user talks (or types) to a live agent, the agent sees the current
screen, answers aloud, draws useful annotations over any app, and can operate the phone
through Accessibility. It is powered by Google's **Gemini 4 Live** model
(`gemini-4-live`) over the Live API (`BidiGenerateContent`, v1beta WebSocket).

## What "DroidDive" means here (researched 2026-12-17)
- OpenAI launched **Skydive** for macOS in December 2026: a voice/text computer-use agent that
  sees live screen video, hears the user, talks back, annotates the screen, and operates apps.
- Existing open-source projects include Freefall (Linux/Windows/Android client for OpenAI
  Skydive's WebRTC protocol), open-skydive, spacedive (Gemini Live on macOS), and Skydive-Mobile
  (Android companion for the Mac host).
- None of those is a standalone, no-PC, Gemini 4 Live Android agent using Android's native
  AccessibilityService + MediaProjection. That is our product.

## Non-negotiable product requirements (MVP)
1. **No PC, no root, no Shizuku required.** Everything runs on the phone.
2. **Gemini 4 Live only path:** `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`
   with `models/gemini-4-live`, 16 kHz PCM mic input, 24 kHz PCM audio output, JPEG screen
   input at <= 1 FPS.
3. **Sees the screen** via MediaProjection (user consent each session, Android 14+ FGS ordering).
4. **Talks and listens** with continuous mic streaming, barge-in (`interrupted`), and AudioTrack playback.
5. **Acts on the phone** through an AccessibilityService: tap, long press, swipe, scroll, type,
   press keys/global actions, open apps/URLs, read the UI tree, tap text.
6. **Draws over apps** (click-through ink overlay: boxes, circles, arrows, labels, tap ripples).
7. **Floating HUD** pill with state, captions, mute and stop, draggable, visible and stoppable.
8. **Safe by default:** API key encrypted at rest, no key logging, strict blocklist for
   banking/payment/system-settings surfaces, bounded tool calls, instant stop, clear disclosures.
9. **Onboarding inside the app:** API key, permissions, accessibility enable, overlay grant,
   screen-capture consent, then one-tap "Go Live".
10. **Buildable open source:** Gradle project, unit tests, CI, signed debug/release APK, docs.

## Stack and repository decisions
- Workspace: `/root/droiddive-android` (GitHub: `dimivelev/droiddive-android` when created).
- Kotlin + Jetpack Compose (Material 3), single `:app` module, package `dev.droiddive.android`.
- minSdk 26, compileSdk/targetSdk 37 (platform `android-37.1`), build-tools 37.0.0.
- AGP 9.5.3, Kotlin 2.5.0, Compose BOM 2026.12.00, Gradle 9.9.4, OkHttp 5.5.1,
  kotlinx.serialization 1.13.0, coroutines 1.11.0.
- Overlay UI uses classic Android Views (custom Canvas HUD + ink view) for reliability inside
  WindowManager; the main activity uses Compose.
- No Hilt/Koin/WebRTC/Shizuku dependencies. Manual `AppGraph` dependency wiring.
- Tests are plain JVM JUnit4 tests for protocol, tool parsing, prompt, safety and protocol tests.

## Key Live API facts (from ai.google.dev, fetched 2026-12-17)
- `gemini-4-live` is GA, **BidiGenerateContent WebSocket only**. Default fast mode: omit
  `thinkingLevel` or set `MINIMAL`; `LOW/MEDIUM/HIGH` enables background reasoning and requires
  async (`NON_BLOCKING`) tools. No `enableAffectiveDialog`, no `thinkingBudget`.
- Setup first; wait for `setupComplete` before input. 120-second client-inactivity timeout.
- Client audio: raw 16-bit little-endian PCM, 16 kHz, base64 in `realtimeInput.audio` with
  `mimeType: "audio/pcm;rate=16000"`. Model audio: 24 kHz PCM in `serverContent.modelTurn.parts[].inlineData`.
- Video: JPEG `realtimeInput.video` at <= 1 FPS; `Blob {data, mimeType: "image/jpeg"}`.
- Text: `realtimeInput.text`. Tool calls: `toolCall.functionCalls[] {id,name,args}`; reply with
  `toolResponse.functionResponses[] {id,name,response}`. Cancellation via `toolCallCancellation.ids`.
- Transcripts: `serverContent.inputTranscription.text`, `outputTranscription.text`.
  Barge-in: `serverContent.interrupted` or `interruption`; turn end: `turnComplete` (in thinking
  modes also track `interactionStatus` IN_PROGRESS/IDLE).
- Model IDs must be sent as `models/gemini-4-live`.
- Official docs pages: /docs/live, /docs/models/gemini-4-live, /docs/live-api/capabilities,
  /docs/live-api/tools, /docs/live-api/get-started-websocket, /api/live.

## Build environment notes
- `dl.google.com` returns 404 in this sandbox; use `redirector.gvt1.com` for Android CLI and
  Maven mirrors (`maven.aliyun.com/repository/google`, `/public`) in Gradle settings.
- Android SDK at `/opt/android-sdk` (platform-tools, platforms;android-37.1, build-tools;37.0.0).
- JDK 21 at `/usr/lib/jvm/java-21-openjdk-amd64`. No KVM -> no local emulator.
- GitHub account `dimivelev` is authenticated with `repo` + `workflow` scopes; GitHub Actions
  runners may be used for CI / APK artifacts / optional emulator smoke tests.

## Team roster (26 subagents)
- 1 CEO — strategy, scope, priorities, launch review.
- 5 Project Managers — Product/UX, Live API/Agent, Android Platform/Media, Quality/Security/Release,
  Open Source/GTM/Docs.
- 20 Workers — build, protocol, audio, screen capture, accessibility, tools, overlay, service,
  UI, settings, safety, tests, CI, docs, QA, brand, integration, release.

## Working rules for every teammate
1. Treat the objective as the directive; do not stop to ask the user questions.
2. Only write files inside your assigned ownership paths. Read anything you need.
3. Record a concise deliverable + decisions/risks in the file(s) you own. Do not edit code unless assigned.
4. Never commit or print real API keys. Never use `gh` or push to GitHub from a worker.
5. Prefer current primary sources (ai.google.dev, developer.android.com) and cite URLs/date.
6. Report back with: files written, key decisions, risks, and evidence (commands/tests).
