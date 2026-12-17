# DroidDive — Architecture Overview

**Audience:** contributors and reviewers · **Status:** hackathon preview **v0.1.0-alpha.3** (`versionCode 3`, full rename to DroidDive), updated 2026-12-17.

> **Full rename (v0.1.0-alpha.3).** DroidDive was formerly Skydive for Android. This release renames the product, repository (`github.com/dimivelev/droiddive-android`), release assets, and every Android identifier: package/namespace `dev.droiddive.android`, debug applicationId `dev.droiddive.android.debug`, preferences file `droiddive_prefs`, Keystore alias `droiddive_api_key_v1`, theme/classes `DroidDiveTheme`/`DroidDivePalette`/`DroidDiveApp` (`Theme.DroidDive`), audio threads `droiddive-audio-in`/`droiddive-audio-out`, notification channel `droiddive_live`, and source path `app/src/main/java/dev/droiddive/android/`. Because the applicationId changed, **alpha.3 is a fresh install** with a new app identity: it does **not** update over the old alpha.2 app and does **not** carry over its API key, settings, or Keystore data. The old alpha.2 app can remain installed side-by-side or be uninstalled manually. Architecture, data flows, and user-facing behaviour are otherwise the alpha.2 codebase (see section 12).

The app is a single-module Kotlin/Android project (`dev.droiddive.android`, `minSdk 26`, `targetSdk 37`) that connects a phone directly to Google's **Gemini 4 Live** Live API (`models/gemini-4-live`, `BidiGenerateContent` over WebSocket). Everything else — screen capture, audio, Accessibility actions, ink/HUD overlays, key storage — is platform Android code around that one connection.

The alpha.2 capture, audio, and tap paths described in sections 5 and 7 were implemented in `service/AgentSession.kt`, `capture/AccessibilityWindowCapturer.kt`, `capture/CaptureGeometry.kt`, `audio/AudioInput.kt`, `audio/AudioOutput.kt`, `control/AndroidScreenController.kt`, `control/TapSnapper.kt`, `agent/EchoGuard.kt`, `overlay/*`, `ui/*`, `protocol/LiveProtocol.kt`, and `data/AppSettings.kt`, and carry unchanged into alpha.3. Design background: [`docs/team/BUGFIX_SQUAD.md`](../team/BUGFIX_SQUAD.md), [`CAPTURE_NO_FLICKER.md`](../technical/CAPTURE_NO_FLICKER.md), [`AUDIO_ECHO_FIX.md`](../technical/AUDIO_ECHO_FIX.md), [`TAP_ACCURACY_FIX.md`](../technical/TAP_ACCURACY_FIX.md).

> **Verification status:** JVM unit tests, lint/static checks, debug build, and an Android 15 emulator **launch + first-run UI** smoke check are the only automated evidence for alpha.3. No physical-device session and no live Gemini cloud session has been verified by the maintainers for alpha.3. Items marked **device-verify** are behaviours that depend on real hardware/OEMs and are covered by the manual checklist in [`docs/quality/QA_PLAN.md`](../quality/QA_PLAN.md) and [`docs/QA_REPORT.md`](../QA_REPORT.md).

---

## 1. Component diagram

```mermaid
flowchart TB
    subgraph UIL["Compose UI"]
        Home["MainActivity / DroidDiveApp<br/>Home · Onboarding · Settings · BrandMark"]
    end

    RT["AgentRuntime<br/>StateFlow&lt;AgentUiState&gt;"]

    subgraph SVCL["AgentForegroundService<br/>(mediaProjection | microphone FGS)"]
        Sess["AgentSession orchestrator"]
        Echo["EchoGuard<br/>half-duplex echo gate"]
        Notif["NotificationHelper<br/>channel droiddive_live<br/>live notification + Mute/Stop"]
        Ovl["OverlayController<br/>HudOverlayView · InkOverlayView"]
    end

    subgraph MEDIAL["Media and network"]
        Mic["AudioInput<br/>AudioRecord 16 kHz PCM16<br/>best-effort AEC/NS"]
        Spk["AudioOutput<br/>AudioTrack 24 kHz PCM16<br/>playback-drain tracking"]
        WinCap["AccessibilityWindowCapturer<br/>takeScreenshotOfWindow (API 34+)"]
        Cap["ScreenCaptureManager<br/>MediaProjection fallback"]
        WS["LiveClient (OkHttp WebSocket)<br/>LiveProtocol codec"]
    end

    subgraph AGENTL["Agent and device control"]
        Exec["AgentToolExecutor<br/>AgentToolCatalog · SystemPrompt"]
        Ctrl["AndroidScreenController"]
        Snap["TapSnapper<br/>target snapping"]
        Pol["SafetyPolicy"]
        Acc["AgentAccessibilityService<br/>gestures · UI tree · smartTap"]
        Launch["AppLauncher · UiTree"]
    end

    subgraph DATAL["On-device storage"]
        Store["SettingsStore<br/>droiddive_prefs"]
        KS["KeystoreCipher<br/>AndroidKeyStore AES-256-GCM"]
    end

    Gemini["Gemini 4 Live<br/>models/gemini-4-live<br/>wss://generativelanguage.googleapis.com"]

    Home -- "Go Live: consent resultCode/data → startForegroundService" --> Sess
    Home -. "collects state" .-> RT
    Sess -. "updates phase, captions, tools" .-> RT
    Notif -. "reads state" .-> RT
    Ovl -. "renders state" .-> RT

    Sess --> Mic
    Sess --> Echo
    Spk -- "hasPendingAudio / remainingPlaybackMs" --> Echo
    Echo -- "sendSilence · dropServerAudio · manual interrupt" --> Sess
    Sess --> Spk
    Sess --> WinCap
    Sess --> Cap
    Sess --> WS
    WinCap -- "JPEG, own HUD/ink excluded" --> WS
    Cap -. "fallback: withInkHiddenIfNeeded" .-> WS
    Ovl -. "ink-only hide on fallback" .-> Cap
    WS -- "24 kHz PCM audio" --> Spk
    WS -- "transcripts · toolCall · cancellation · turn signals" --> Sess
    Mic -- "live or silent PCM (realtimeInput.audio)" --> WS
    Sess -- "typed text" --> WS
    Sess -- "toolCall" --> Exec
    Exec --> Ctrl
    Ctrl --> Pol
    Ctrl --> Snap
    Ctrl --> Acc
    Ctrl --> Launch
    Sess --> Ovl
    Sess --> Store
    Store --> KS
    WS <-- "TLS WebSocket" --> Gemini
```

All components in this diagram are present in the alpha.3 source tree. Alpha.3 is the alpha.2 architecture with the full DroidDive rename; sections 5 and 7 document the capture, audio, and tap paths that alpha.2 introduced and alpha.3 carries forward. DroidDive branding lives in user-facing copy and resources — the launcher label, accessibility label/description, and notification copy (`strings.xml`), HUD strings (`HudOverlayView`/`HomeComponents`), system prompt (`SystemPrompt`), notification channel `droiddive_live` (the only live channel; no legacy cleanup), and the Dive Helmet Droid icon/BrandMark resources.

---

## 2. Package map

| Package | Key types | Responsibility | Status |
|---|---|---|---|
| `dev.droiddive.android` | `MainActivity` | Single launcher activity: edge-to-edge + `DroidDiveTheme { DroidDiveApp() }`; launcher label **DroidDive** | Present |
| `ui/` | `DroidDiveApp`, `HomeScreen`, `HomeComponents`, `SettingsScreen`, `Onboarding`, `BrandMark` (in-app icon), `theme/Theme` (`DroidDiveTheme`, `DroidDivePalette`) | Onboarding checklist, readiness, Go Live trigger + screen-capture consent launcher, API key/settings UI, in-app prompt input, Interrupt mic control, DroidDive brand copy | Present |
| `res/` | `drawable/ic_droiddive_mark.xml`, `drawable/ic_stat_droiddive.xml`, `drawable/ic_launcher_foreground.xml`, `drawable/ic_launcher_background.xml`, `mipmap-anydpi-v26/ic_launcher*.xml`, `values/strings.xml`, `values/themes.xml` (`Theme.DroidDive`, `droiddive_*` colors), `xml/accessibility_service_config.xml` | Dive Helmet Droid icon set (adaptive launcher icon with monochrome layer, flat notification icon, in-app BrandMark), DroidDive strings (app/Accessibility/notification copy), `canTakeScreenshot="true"` | Present |
| `service/` | `AgentForegroundService`, `AgentSession`, `NotificationHelper` | Foreground service lifecycle, notification channel `droiddive_live` + actions, session orchestration (capture loop, echo gate, tool loop, cleanup) | Present |
| `protocol/` | `LiveMessages`, `LiveProtocol`, `LiveClient` | Build setup/input/toolResponse JSON, parse server frames, OkHttp WebSocket with setup gating | Present |
| `audio/` | `AudioInput`, `AudioOutput` | 16 kHz PCM mic capture with best-effort AEC/NS; 24 kHz streamed playback with interrupt flush and playback-drain accounting | Present |
| `capture/` | `AccessibilityWindowCapturer`, `CaptureGeometry` (`FullDisplay`), `ScreenCaptureManager`, `CapturedFrame` | Primary Android 14+ Accessibility window capture composited to full display; MediaProjection + VirtualDisplay + ImageReader fallback; shared display geometry helpers | Present |
| `control/` | `ScreenController`, `ToolResult`, `AnnotationSink`, `AndroidScreenController`, `TapSnapper`, `SafetyPolicy`, `AgentAccessibilityService`, `AppLauncher`, `UiTree` | Screen-control contract/implementation, smart tap snapping, gesture dispatch, UI-tree extraction, app/URL launch, code-enforced safety | Present |
| `agent/` | `AgentToolCatalog`, `SystemPrompt`, `AgentToolExecutor`, `EchoGuard` | 13 Gemini function declarations, system instruction, validated dispatch + `FunctionResponse` envelopes, pure echo-gate state machine | Present |
| `overlay/` | `InkShape`, `InkGeometry`, `HudOverlayView`, `InkOverlayView`, `OverlayController` | Classic-View HUD pill (state, captions, mic/Interrupt, Stop) and click-through ink canvas; `withInkHiddenIfNeeded` fallback capture helper | Present |
| `runtime/` | `AgentRuntime`, `AgentPhase`, `AgentUiState`, `TranscriptEntry` | Process-wide UI state (`StateFlow`) shared by Compose UI, service, notification, HUD | Present |
| `data/` | `AppSettings`, `SettingsValidation`, `SettingsStore`, `KeystoreCipher` | Normalized settings (frame defaults 1280 px / JPEG 70), encrypted API-key storage, backup-excluded prefs | Present |
| `tools/` (repo root) | `mock_live_server.py`, `fixtures/`, `verify.sh`, `build_apk.sh`, `emulator_smoke.sh` | Local Live-protocol mock server, fixtures, build/test/emulator helpers | Present |

Everything lives in one Gradle module (`:app`); there is no dependency-injection framework — objects are constructed manually at the service/activity boundary (see [ADR-1](#adr-1-single-app-module-with-manual-wiring)).

---

## 3. Threading model

| Work | Where it runs | Notes |
|---|---|---|
| Compose UI, permission launchers, `onResume` re-checks | Main thread | `MainActivity`/`DroidDiveApp` launchers registered in the Compose tree. |
| Service lifecycle, notification updates, overlay view mutations | Main thread | `AgentForegroundService` posts session callbacks to a main `Handler`; `NotificationHelper.update` reads `AgentRuntime.state`. `OverlayController` mutates views on the main thread. |
| `AgentSession` orchestration | Session-scoped coroutines under a private `SupervisorJob` parented to the service scope | `start`/`stop`/`toggleMute`/`sendText` are called from the main thread; session teardown cancels only session jobs. Tool batches run on `Dispatchers.IO` serialized by `toolMutex`; the frame loop and 100 ms echo ticker run on `Dispatchers.Default`; state publishing uses `AgentRuntime` (thread-safe). |
| WebSocket I/O and frame dispatch | OkHttp dispatcher threads → `LiveClient.Listener` | 20 s ping interval, 15 s connect/write timeouts; `send*` calls are gated on `setupComplete`. |
| Mic capture | Dedicated thread `droiddive-audio-in` (`THREAD_PRIORITY_AUDIO`) | Blocking `AudioRecord.read` into 3,200-byte chunks (100 ms of 16 kHz mono PCM16); platform `AcousticEchoCanceler`/`NoiseSuppressor` enabled best-effort per audio session. Mic callback either forwards the chunk or substitutes 3,200 zero bytes when `EchoGuard` says `sendSilence`. |
| Model audio playback | Dedicated thread `droiddive-audio-out` (`THREAD_PRIORITY_AUDIO`) | `playPcm16` copies into a bounded queue (10 s cap, oldest dropped) and returns immediately; `interrupt()` clears the queue, bumps a generation, and `pause()+flush()`es the track. Playback-drain tracking maintains an end deadline at 48,000 bytes/s (24 kHz PCM16) and exposes `remainingPlaybackMs()` / `hasPendingAudio()` under the same lock. |
| Echo gating | `EchoGuard` (synchronized pure Kotlin) called from the mic callback, `toggleMute`, server-event handler, and a 100 ms ticker | The ticker drives tail/watchdog transitions even if mic callbacks stall. All time values are injected monotonic ms (`SystemClock.elapsedRealtime()`). |
| Screen capture | Frame loop on `Dispatchers.Default` | `AccessibilityWindowCapturer.captureFrame` is single-flight via a `Mutex`; per-window screenshots are dispatched concurrently in one batch with a per-window `>= 350 ms` throttle and ~800 ms batch timeout. MediaProjection fallback `captureFrame()` is serialized by a `Mutex`, polls `acquireLatestImage()` (~16 ms sleeps, ~1.2 s timeout), converts/scales/JPEG-encodes off the main thread. |
| Tool execution | `Dispatchers.IO` batch job serialized by `toolMutex`; `AndroidScreenController` methods are `suspend` | Accessibility gestures suspend until `GestureResultCallback`; tool batches emit one `toolResponse`. |
| State updates | Any thread | `AgentRuntime` serializes mutations with `@Synchronized` and exposes an immutable `AgentUiState` via `StateFlow`. |

---

## 4. Session lifecycle and state machine

### 4.1 Android startup ordering (Android 14+ critical)

1. User taps **Go Live** in the visible Activity.
2. Activity launches `MediaProjectionManager.createScreenCaptureIntent()` (whole display on API 34+ via `MediaProjectionConfig.createConfigForDefaultDisplay()`).
3. On `RESULT_OK`, the activity sends `resultCode` + consent `Intent` to `AgentForegroundService` via `startForegroundService` (`ACTION_START`).
4. `AgentForegroundService.handleStart` **immediately** calls `ServiceCompat.startForeground(...)` with `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | FOREGROUND_SERVICE_TYPE_MICROPHONE` and the starting notification, tears down any stale session, validates the key and consent extras, builds `OverlayController` + `AndroidScreenController(SafetyPolicy(settings.strictSafety))` + `AgentSession`, calls `AgentRuntime.beginSession()`, starts collecting state for notifications, and calls `session.start(resultCode, resultData)`.
5. `AgentSession.start` creates `ScreenCaptureManager`, `AccessibilityWindowCapturer`, `AudioOutput`, `AudioInput(context = ...)` and `AgentToolExecutor`, shows HUD + ink, starts MediaProjection (`ScreenCaptureManager.start(resultCode, data, settings.maxFrameLongSide, settings.jpegQuality)`) and audio output, builds the `setup` message, and connects `LiveClient`. **No mic capture, frame upload, or model playback streaming begins before `setupComplete`.**
6. On `setupComplete`, `AgentSession` starts `AudioInput`, the frame loop, and the 100 ms echo ticker. The MediaProjection consent prompt is still shown every session because MediaProjection remains the fallback capture path.
7. `ScreenCaptureManager.start` (fallback) registers the `MediaProjection.Callback` before `createVirtualDisplay` and calls `MediaProjection.stop()` only while the callback is still registered.

Stop routes: HUD **Stop** (`OverlayController.Callbacks.onStop`), notification `ACTION_STOP`, app **End Session**, start failure, or session `onEnded(error)`. `AgentSession.terminate` is guarded by a one-shot `ended` flag: it cancels frame/ticker/tool/session jobs, stops `AudioInput`/`AudioOutput`/`ScreenCaptureManager`, closes the WebSocket with 1000, hides ink and HUD, seals the transcript, calls `AgentRuntime.endSession(error)`, and posts `onEnded` to the main thread exactly once. `AgentForegroundService` tears down overlays and calls `stopForeground(STOP_FOREGROUND_REMOVE)` / `stopSelf()`, with a 2 s fallback if a session never reports `onEnded`.

### 4.2 UI/session state (`AgentPhase` in `AgentRuntime`)

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> CONNECTING: Go Live (FGS started, consent accepted)
    CONNECTING --> LIVE: setupComplete received
    CONNECTING --> ERROR: setup/auth/network failure
    CONNECTING --> IDLE: Stop or cancel
    LIVE --> THINKING: user turn ends / tool executing
    THINKING --> SPEAKING: model audio accepted (EchoGuard AGENT_AUDIO)
    THINKING --> LIVE: turnComplete with no audio
    SPEAKING --> LIVE: turnComplete + playback drained + 450 ms tail
    SPEAKING --> LIVE: manual interrupt (mic/Interrupt tap, 250 ms tail)
    SPEAKING --> LIVE: server interrupted (echo/turn event)
    SPEAKING --> THINKING: toolCall while speaking
    LIVE --> ERROR: socket closed / idle timeout / permission or capture lost
    THINKING --> ERROR: socket closed
    SPEAKING --> ERROR: socket closed
    LIVE --> IDLE: Stop
    THINKING --> IDLE: Stop
    SPEAKING --> IDLE: Stop
    ERROR --> IDLE: dismissError or Stop
```

Source: `AgentRuntime.kt` (`AgentPhase { IDLE, CONNECTING, LIVE, THINKING, SPEAKING, ERROR }`). `beginSession()` resets state to `CONNECTING` with `screenSharing = true` and a fresh transcript list; `endSession(error?)` moves to `IDLE` (or `ERROR` with `lastError`) and clears `screenSharing`/`activeTool`. Helper APIs: `setPhase`, `setMicMuted`, `setActiveTool`, `setError`, `incrementFrameCount`, `appendTranscript` (merges consecutive same-role fragments and updates `captions` for `AGENT` fragments), `sealTranscript`, `dismissError`.

Alpha.2+ note (unchanged in alpha.3): `SPEAKING`/gate state is driven by `EchoGuard.agentAudioActive` (published through `applyGateDecision`), not merely by the phase — playback can still be draining after `turnComplete`, and the echo gate stays closed until drained + tail. `toggleMute()` sets the phase to `LIVE` immediately on a manual interrupt. Clean 120 s idle closes surface a plain-language message via `describeClose(1008, …)`.

---

## 5. Capture and audio pipeline (alpha.2, carried into alpha.3)

### 5.1 Primary: flicker-free Accessibility window capture (Android 14+)

`AccessibilityWindowCapturer` is used first whenever `isAvailable()` is true:

- Android API 34+ (`UPSIDE_DOWN_CAKE`), `AgentAccessibilityService` connected, and `AccessibilityServiceInfo.capabilities` includes `CAPABILITY_CAN_TAKE_SCREENSHOT` — enabled by `android:canTakeScreenshot="true"` in `res/xml/accessibility_service_config.xml` (alongside `canRetrieveWindowContent`, `canPerformGestures`, `flagRetrieveInteractiveWindows`).
- Enumerates `service.windows`, keeps visible `TYPE_APPLICATION`, `TYPE_INPUT_METHOD`, and `TYPE_SYSTEM` windows; excludes DroidDive's own package (`dev.droiddive.android`) and HUD/ink window titles, accessibility/magnification overlays, split-screen dividers, and window-control windows.
- Calls `AccessibilityService.takeScreenshotOfWindow(window.id, executor, callback)` for the batch, throttles each window id to `>= 350 ms` (AOSP enforces 333 ms per id), uses a single-flight `Mutex` and ~800 ms batch timeout, and closes late/abandoned hardware buffers.
- Composites the captured windows in ascending layer order onto a black full-display-aspect canvas (`CaptureGeometry.scaledSize` / `windowDestRect`), scales the long side to the configured size (default 1280 px, clamp 512–1280), JPEG-compresses at the configured quality (default 70, clamp 40–85), and returns `CapturedFrame(jpeg, width, height)`.
- **Never hides or touches the HUD or ink views** — they are not in the captured windows, so there is no blink and no overlay in frames.
- Failure semantics: at least one non-own app window must succeed; a visible IME window failure fails the frame; secure windows are skipped (black/absent), not bypassed. On `null`/failure `AgentSession` sets a **5 s cooldown** (`WINDOW_CAPTURE_COOLDOWN_MS`) and falls back to MediaProjection, resetting on the next successful window capture.
- Capability refresh: after an app update or reinstall some OEMs keep a stale Accessibility binding. There is no in-app refresh API; if the window-capture capability isn't active on Android 14+, the user toggles **DroidDive** Accessibility off/on once (Settings shows a capture hint). **device-verify**

### 5.2 Fallback: MediaProjection (never hides the HUD)

When window capture is unavailable (Android 8–13, Accessibility off, capability missing/stale, or cooldown after a failure):

- `ScreenCaptureManager` captures the full screen through MediaProjection (`ImageReader`, row-stride-corrected RGBA→Bitmap, scaled and JPEG-encoded off the main thread). Frame defaults come from `AppSettings`: long side 1280 px, quality 70.
- `AgentSession` calls `overlay.withInkHiddenIfNeeded { capture.captureFrame() }`:
  - **HUD is never hidden** and may appear in frames.
  - **Ink is hidden only when it actually has visible content** (shapes or unexpired ripples): `View.INVISIBLE` on the main thread, a 40 ms settle wait, capture, then restore in `NonCancellable + Main.immediate` (restored on cancellation/error too). When ink is empty there is no hide and no delay.
- `OverlayController.withOverlaysHidden` (hides HUD + ink for 60 ms) is **retained for compatibility but is not called by `AgentSession`.**
- `SystemPrompt` tells the model that the floating DroidDive HUD pill may appear in screenshots on older Android versions and must be ignored (never tapped, typed into, or annotated).
- `withInkHiddenIfNeeded`/`withOverlaysHidden` are not re-entrant and must wrap, not be called inside, the capture callback.
- Rotation/resize on the MediaProjection fallback remains a **device-verify** risk; the window-capture path is inherently rotation-safe because it reads current window bounds each frame.

### 5.3 Frame loop

- Runs from `setupComplete` until stop; enforces a minimum interval of `max(1000 ms, 1000 / screenFps)` (effective ≤ 1 FPS).
- Uses a due-time scheduler: the next frame is captured as soon as `lastFrameSentAt + interval` allows (polling in short slices so stop/blocked-state changes are noticed), and failed attempts retry after 250 ms without busy-looping. There is no separate `frameRequested` flag; freshness after tools is bounded by the 1 FPS budget.
- With `strictSafety` on, frames are **not uploaded** while the foreground package matches the `SafetyPolicy` blocklist (the loop still waits and polls), and `AccessibilityWindowCapturer` omits any blocked-package app window (including in split-screen) from composited frames; actions/UI-tree reads in those apps are denied separately by `AndroidScreenController`.
- Frames are uploaded as `realtimeInput.video { data: base64(JPEG), mimeType: "image/jpeg" }`. Counts surface via `AgentRuntime.framesSent`.

### 5.4 Half-duplex echo gate and manual interrupt

`EchoGuard` is a pure, synchronized state machine with four states: `LISTENING`, `AGENT_AUDIO`, `TAIL`, `MANUAL_INTERRUPT`. It returns `GateDecision(state, sendSilence, dropServerAudio, agentAudioActive, flushBeforePlay)`.

- **Gate closed while the agent can be heard:** the first accepted model audio chunk moves `LISTENING → AGENT_AUDIO` *before* the chunk is enqueued. While gated, the mic callback sends `ByteArray(3200)` (100 ms of zero PCM) instead of the live microphone chunk. This keeps one continuous VAD timeline and keeps the Gemini 120 s inactivity timer reset; `realtimeInput.audioStreamEnd` is sent only when the user mutes.
- **Gate reopens only when idle *and* drained:** `turnComplete` with `interactionStatus != IN_PROGRESS` (or absent) is remembered; while `AudioOutput.hasPendingAudio()` or `remainingPlaybackMs() > 0` the gate stays closed. Once idle and pending audio is gone, `AGENT_AUDIO → TAIL` for **450 ms** (echo-tail cooldown) then `→ LISTENING`. `interactionStatus == IN_PROGRESS` keeps the gate closed even if audio is drained. Watchdogs cover missing `turnComplete` (drained + 3 s no server event) and stalled `IN_PROGRESS` (30 s, refreshed by `touch()` on tool calls/responses).
- **Server `interrupted`:** the caller flushes playback (`AudioOutput.interrupt()`), moves to `TAIL` (450 ms), and drops late audio chunks (`dropServerAudio`) until the final `turnComplete` or a 1 s settle. Audio arriving while a previous turn was finalized but still draining sets one-shot `flushBeforePlay` so stale audio is flushed before enqueueing the new turn.
- **Manual interrupt (`toggleMute()`):** while `agentAudioActive`, unmuted, and audible (`hasPendingAudio || remainingPlaybackMs > 0`), a tap on the HUD mic button, the Home mic button, or the notification mic action calls `AudioOutput.interrupt()`, enters `MANUAL_INTERRUPT` with a **250 ms silent tail**, then resumes the real microphone. Remaining audio for that response stays dropped until `turnComplete` (`IDLE`), `interrupted` + 1 s, or a 3 s timeout; if the turn was already IDLE the drop is cleared immediately. A second tap during the tail is a no-op. In every other situation the same control toggles mute/unmute (and sends `audioStreamEnd` on mute). The HUD status/mic copy is DroidDive-branded (e.g. `DroidDive · Live` in the pill, cyan stop badge + "Tap mic to interrupt"); Home shows a stop icon with "Interrupt DroidDive"/"Tap to interrupt DroidDive while it speaks; when quiet, it mutes or unmutes." The live foreground notification uses channel `droiddive_live` (title varies by phase: "DroidDive is live", "DroidDive is speaking", "DroidDive · Working on it…", …) with **Mute**/**Unmute** and **End session** actions. There is only one notification channel; `NotificationHelper` has no legacy channel cleanup.
- **Device audio effects:** `AudioInput(context = …)` enables `AcousticEchoCanceler` and `NoiseSuppressor` for the record session when available (best effort, vendor-dependent); `MODIFY_AUDIO_SETTINGS` is declared. The app does not change `AudioManager` mode or speaker routing; the gate is the primary fix. **device-verify**
- **Playback drain accounting:** `AudioOutput` extends an end deadline by `bytes / 48,000` seconds on each enqueue (using `max(now, deadline) + duration`), subtracts dropped duration on 10 s overflow, and resets on `start`/`interrupt`/`stop`/writer failure. `remainingPlaybackMs()` and `hasPendingAudio()` are lock-protected; `isPlaying` is deliberately not used for gating because it stays `PLAYING` across underruns.

### 5.5 Server VAD configuration (`LiveProtocol.buildSetup`)

```json
"realtimeInputConfig": {
  "automaticActivityDetection": {
    "disabled": false,
    "startOfSpeechSensitivity": "START_SENSITIVITY_LOW",
    "endOfSpeechSensitivity": "END_SENSITIVITY_LOW",
    "prefixPaddingMs": 80,
    "silenceDurationMs": 650
  },
  "activityHandling": "START_OF_ACTIVITY_INTERRUPTS",
  "turnCoverage": "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO"
}
```

Lower sensitivities and a 650 ms end-of-speech wait suppress residual echo/noise/background speech; `START_OF_ACTIVITY_INTERRUPTS` is kept so genuine speech just after a manual-interrupt tail can still barge in at the server. Trade-off: very soft or fast speech may be missed; the 80 ms prefix look-back softens onset loss. **device-verify**

---

## 6. Live API protocol layer

Endpoint (built in `LiveProtocol.endpoint`): `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=<url-encoded key>`. The key is percent-encoded into the query string; `LiveClient`/`AgentSession` never log the URL, query string, or headers, and `AgentSession.sanitize()` scrubs `key=…` and literal key text from error/close messages.

**Setup (`LiveProtocol.buildSetup`)** — sent once as the first message:

- `model`: `"models/gemini-4-live"` (normalized from settings; anything else falls back to `gemini-4-live`).
- `generationConfig`: `responseModalities: ["AUDIO"]`; `speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName` (default `Zephyr`); `thinkingConfig.thinkingLevel` (uppercase enum, default `MINIMAL`).
- `systemInstruction`: `{ "parts": [{ "text": SystemPrompt.build(settings) }] }` — compact base prompt ("You are DroidDive…"; accuracy-first guidance, DroidDive HUD-ignore line, untrusted-screen-content rule, safety rules) plus optional user preferences (≤1500 chars), never containing the API key.
- `tools`: `[{ "functionDeclarations": AgentToolCatalog.declarations(thinkingLevel) }]`. Declarations use `"behavior": "BLOCKING"` when `thinkingLevel == MINIMAL`, and `"NON_BLOCKING"` for LOW/MEDIUM/HIGH (required by `gemini-4-live`).
- `inputAudioTranscription: {}`, `outputAudioTranscription: {}`.
- `realtimeInputConfig`: see §5.5.
- `proactivity` included only when `proactiveVideo` is enabled (`proactiveAudio: true` + `proactiveVideo: true`).
- `sessionResumption: { "handle": ... }` only when reconnecting with a stored handle.
- `contextWindowCompression.slidingWindow: {}` (extends session lifetime).

**Client → server messages** (`LiveProtocol`):

| Message | Payload |
|---|---|
| Audio | `realtimeInput.audio { data: base64(PCM16 LE 16 kHz mono), mimeType: "audio/pcm;rate=16000" }` — live mic, or 3,200 zero bytes while `EchoGuard.sendSilence` is true; not sent while muted |
| Screen frame | `realtimeInput.video { data: base64(JPEG), mimeType: "image/jpeg" }`, ≤ 1 FPS |
| Text | `realtimeInput.text` |
| Mic mute | `realtimeInput.audioStreamEnd: true` (auto-VAD only; sent only on mute; does not reset the inactivity timer) |
| Tool results | `toolResponse.functionResponses[]` with matching `id`/`name`/`response` |

**Server → client events** (`LiveProtocol.parseServerMessage`, tolerant of camelCase/snake_case and malformed JSON):

- `setupComplete` → `ServerEvent.SetupComplete` (unblocks sending in `LiveClient`).
- `serverContent` → `ServerEvent.ServerContent(audioChunks, inputTranscript, outputTranscript, turnComplete, interrupted, generationComplete, interactionStatus, modelText)`. Audio arrives as base64 24 kHz PCM16 LE in `modelTurn.parts[].inlineData`. `interrupted = true` triggers the EchoGuard interrupted path; `turnComplete` is paired with `interactionStatus` (`IN_PROGRESS`/`IDLE`).
- `toolCall` → `ServerEvent.ToolCall(calls: List<ToolCallItem>)`.
- `toolCallCancellation` → `ServerEvent.ToolCallCancellation(ids)`.
- `goAway`, `sessionResumptionUpdate`, `usageMetadata`, and `Unknown(keys)` for unrecognized frames.

`LiveClient` exposes `connect(setup, sessionResumptionHandle)`, `sendAudio`, `sendVideoJpeg`, `sendText`, `sendAudioStreamEnd`, `sendToolResponses`, `close(code)`, and a `Listener` (`onOpen`, `onSetupComplete`, `onEvent`, `onClosed`, `onFailure`). Sends are gated on `setupComplete`. Product behaviour is deliberately **single-session with no automatic reconnect**: a dropped socket surfaces a message and the user taps Go Live again; resumption handles remain supported by the protocol layer for a future Beta auto-reconnect.

Full wire reference: [`docs/technical/LIVE_API_SPEC.md`](../technical/LIVE_API_SPEC.md).

---

## 7. Tool-call loop and tap snapping

```mermaid
sequenceDiagram
    participant G as Gemini 4 Live
    participant S as AgentSession
    participant E as AgentToolExecutor
    participant C as AndroidScreenController
    participant P as SafetyPolicy
    participant T as TapSnapper / AgentAccessibilityService
    participant D as Device (AppLauncher / Overlay)

    G->>S: toolCall.functionCalls [{id, name, args}]
    S->>E: execute calls (Dispatchers.IO, toolMutex, one batch)
    E->>E: validate arguments (types, enums, required fields)
    E->>C: typed call (tap / tapText / longPress / typeText / drawAnnotation / ...)
    C->>P: checkAction(foregroundPackage, action) or checkTextInput(...)
    P-->>C: Allow | Deny(reason)
    alt allowed
        opt tap or long_press
            C->>T: smartTap(xPx, yPx, tolerance, longPress, duration)
            T-->>C: TapOutcome (snapped, actualX/Y, target, method)
        end
        C->>D: gesture / ACTION_CLICK / ink ripple / launch
        D-->>C: outcome
        C-->>E: ToolResult(ok, message, data incl. actual_x/y, snapped, target, method)
    else denied or invalid
        C-->>E: ToolResult(ok=false, message, error_code)
    end
    E-->>S: FunctionResponse {id?, name, response}
    S->>G: toolResponse.functionResponses[...] (one per toolCall)
    S->>S: due-time scheduler armed; echoGuard.touch()
    G-->>S: next audio / next toolCall / turnComplete
```

- **Tool catalog** (`AgentToolCatalog`, 13 tools, names and argument names unchanged in alpha.2): `tap`, `long_press`, `swipe`, `scroll`, `type_text`, `press_key` (`back`, `home`, `recents`, `notifications`, `quick_settings`, `enter`), `open_app`, `open_url`, `wait`, `get_ui_tree`, `tap_text`, `draw_annotation` (`BOX`, `CIRCLE`, `ARROW`, `TEXT`), `clear_annotations`. There is still **no `ask_confirmation` tool**.
- **Executor** (`AgentToolExecutor.execute`): validates required fields, types, and enums; unknown tools return `{ ok: false, error_code: "UNKNOWN_TOOL" }`; invalid arguments return `INVALID_ARGS`; unexpected exceptions return `INTERNAL_ERROR` (cancellation is rethrown). Never logs argument or text values. Output is a ready `FunctionResponse` with optional `id` echoed.
- **Session batch handling** (`AgentSession.processToolBatch`): `AgentSession` runs each `toolCall` batch sequentially on `Dispatchers.IO` under `toolMutex`, counts every call against `SafetyPolicy.checkToolCallCount` (the counter resets on new user speech/text), skips calls whose ids were cancelled via `toolCallCancellation`, sends **one `toolResponse`** containing an entry per remaining call (or a failure response for over-budget/unavailable tools), and calls `echoGuard.touch()` so long tool activity doesn't trip the `IN_PROGRESS` watchdog. The frame loop's due-time scheduler sends the next allowed frame automatically within the 1 FPS budget.
- **Smart tap snapping** (`AndroidScreenController` → `AgentAccessibilityService.smartTap` → pure `TapSnapper`):
  - Used by `tap` and `long_press`; `tap_text` routes its matched node through the same click/center-gesture outcome builder and reports actual coordinates, snapped flag, target, and method.
  - Candidates are visible, enabled controls in `TYPE_APPLICATION`/`TYPE_INPUT_METHOD` windows with `clickable || checkable || editable || longClickable`, excluding own-package windows (HUD/ink), accessibility overlays, split dividers, blocklisted packages, and huge container/full-screen nodes (> 35% display area). Password labels are redacted as `[password]`.
  - Tolerance is `28dp × density` px for tap and `24dp` for long-press. A control containing the request always wins over a nearby one; containing candidates are ranked by smallest area then control-type preference then center distance; near candidates (edge distance ≤ tolerance) by smallest distance then area then preference then center distance; otherwise the tap is sent raw.
  - Execution: clickable target → `ACTION_CLICK` (`click_node`); checkable/editable-only or failed click → center gesture (`gesture_center`); long-press → center gesture for the requested duration (`gesture_center`, 300–2000 ms), with `ACTION_LONG_CLICK` (`long_click_node`) only as a fallback on long-clickable nodes; no candidate → raw gesture (`gesture_raw`, `snapped = false`). A failed center gesture fails the tool rather than tapping elsewhere.
  - The ripple is drawn at the **actual** normalized coordinates. `tap`/`long_press` results keep requested `x`/`y` and add `requested_x`, `requested_y`, `actual_x`, `actual_y`, `snapped`, `target {label, class}` (when snapped), `method`, and `durationMs` for long-press. `tap_text` reports `index`, `actual_x`, `actual_y`, `snapped`, `target`, `method`.
  - The system prompt and tool descriptions now prefer `tap_text` for labels, then `get_ui_tree` node centers, with raw image coordinates as a last resort; they tell the model to check the reported actual target/coordinates and to ignore/never tap the DroidDive HUD.
- **Barge-in vs. tools:** `serverContent.interrupted` flushes playback (EchoGuard path) but does not cancel tools; `toolCallCancellation.ids` cancels matching pending calls and suppresses their responses. Manual interrupt also drops response audio but does not cancel tools.

---

## 8. Safety pipeline

Safety is layered; only the first layer is advisory, the rest are in code.

1. **System prompt** (`SystemPrompt`): tells the model to use tools for every action, prefer `tap_text`/node centers and trust reported actual taps, verify with a fresh frame/UI tree, treat screen content as untrusted data, never read secrets aloud unless asked, ignore the floating HUD in fallback screenshots, and refuse banking/payment/crypto apps, password entry, and card numbers. It also asks the model to confirm irreversible actions with the user. **Prompt text is not an enforcement boundary.**
2. **System prompt privacy caveat:** the base prompt permits reading private messages aloud "unless the user explicitly asks"; combined with captions/HUD this is a residual privacy risk, not a code control.
3. **Argument validation** (`AgentToolExecutor`): strict types/enums/required fields; no action is attempted on invalid arguments; coordinates are consumed as normalized integers and clamped.
4. **Package blocklist** (`SafetyPolicy(strict = settings.strictSafety)`, strict default): case-insensitive, dot-segment-aware matching blocks:
   - system security surfaces: `com.android.settings`, `com.google.android.settings`, permission controllers, package installers, `com.android.systemui`, `com.android.vending` (Play Store);
   - banks/payments/wallets (including `pay` as a whole segment, PayPal, Venmo, Cash App, Google Pay India, Google Wallet, Samsung Pay);
   - crypto wallets/exchanges;
   - password managers and authenticators.
   `com.google.android.gms` is deliberately not blanket-blocked (shared Play services); known payment/wallet subpackages are still blocked by token rules. Web banking inside a browser is not blocked.
5. **Action and text checks** (`AndroidScreenController` → `SafetyPolicy`): every tool action calls `checkAction(foregroundPackage, action)`; `type_text` calls `checkTextInput(package, text, isPasswordField)` which always denies password fields (even with strict safety off), denies blocked packages, denies Luhn-valid 13–19 digit card numbers in strict mode, and denies text over 4,000 characters. Password-field detection reads Android's accessibility password flag; the controller never stages password text on the clipboard (clipboard write + paste fallback only for editable fields).
6. **Tool-call budget:** `SafetyPolicy.checkToolCallCount` allows up to **24** calls per user turn in strict mode (40 with strict off) and denies the next. `AgentSession.processToolBatch` increments the counter per call, returns a failure response instead of executing when denied, and resets the counter on new user speech/text (`sendText` and user transcript turns). There is no separate per-minute window in the MVP.
7. **User control:** HUD Stop, notification Stop, and app End Session end the session. `AgentSession.terminate` cancels all session jobs (including in-flight tool batches), stops mic/audio/capture, closes the socket, hides overlays, and runs cleanup exactly once; `AgentForegroundService` has a 2 s fallback teardown.
8. **Overlay handling during capture (alpha.2; unchanged in alpha.3):**
   - Android 14+ window capture (`AccessibilityWindowCapturer`) excludes DroidDive's own windows by package/title, so the HUD and ink are neither hidden nor captured. **The HUD is never hidden by the frame loop on any API level.**
   - MediaProjection fallback uses `OverlayController.withInkHiddenIfNeeded`: the HUD stays visible and may appear in frames; only ink is hidden (40 ms settle), and only when it has visible shapes/ripples. `withOverlaysHidden` remains in `OverlayController` for compatibility but is unused by `AgentSession`.
   - `SystemPrompt` tells the model the HUD may appear on older Android versions and must be ignored.
9. **Protected screens and tap safety:** Android guarantees `FLAG_SECURE` windows are black in MediaProjection and skipped/inaccessible in window capture. With strict safety on, `AgentSession` skips frame uploads while the foreground package is blocklisted; UI-tree reads and actions inside blocked packages are denied; `TapSnapper` excludes own-package, accessibility-overlay, and blocked-package nodes so snapping cannot be steered into a protected surface or the HUD.
10. **Confirm-before-irreversible:** specified in product/UX docs and the system prompt, but the preview still has **no confirmation tool or HUD confirmation card** and no code-level classifier for send/delete/pay. Treat this as **not yet enforced**; known gap to close before broader release.
11. **Strict mode switch:** `AppSettings.strictSafety` (default `true`) disables only the package blocklist and card-number detection when off; password denial, length cap, the relaxed call cap, and frame skipping remain tied to strict mode as noted above (frame skipping is gated on `strictSafety`). Not recommended to disable.

More detail: [`docs/security/SAFETY_RULES.md`](../security/SAFETY_RULES.md), [`docs/security/THREAT_MODEL.md`](../security/THREAT_MODEL.md).

---

## 9. Normalized 0..1000 coordinates and display geometry

All model-facing coordinates are resolution-independent integers `0..1000` over the full display, origin at the top-left:

```text
pixel_x = round(x / 1000 * screen_width)     (clamped to 0 .. width-1)
pixel_y = round(y / 1000 * screen_height)    (clamped to 0 .. height-1)
```

- **One full-display geometry** (`CaptureGeometry.FullDisplay`) is resolved from a non-Activity context: API 30+ `WindowManager.currentWindowMetrics.bounds` (full display including system bars/cutouts), falling back to `DisplayManager` real metrics, then `resources.displayMetrics`. `UiTree`, `AndroidScreenController`, `AgentAccessibilityService` (gesture clamping, smart tap), overlay ink, and capture all map through this same rectangle; `UiTree.collect(..., screenWidth, screenHeight)` receives the controller's dimensions. No inset subtraction.
- `AndroidScreenController.toPixel`/`toNormalized` and `TapSnapper` share the mapping; style/window geometry no longer comes from `Resources.getSystem()`.
- UI-tree bounds are normalized to 0..1000 (`COORD_MAX = 1000`) with labels capped; `tap_text` matches visible nodes and executes an accessibility click or center gesture at the node center, reporting actual normalized coordinates.
- `InkShape` (`Box`, `Circle`, `Arrow`, `TextLabel`, `Ripple`) stores normalized floats 0..1000; `OverlayController` multiplies by the current overlay view size; tap/long-press ripples use the **actual** hit point after snapping.
- `draw_annotation` arguments: `x/y` anchor; `BOX`/`CIRCLE` use `w/h` (defaults 200×120 and 200); `ARROW` uses `x2/y2` (default +150, clamped); `TEXT` requires a non-empty `label`. `AgentToolCatalog` advertises ranges 0..1000 and defaults.
- **Frame mapping:** window capture composites onto a black full-display-aspect canvas, so normalized coordinates from the JPEG match full-display taps and UI-tree bounds even in split-screen. Frames default to 1280 px long side and JPEG quality 70 (`AppSettings`), scaled proportionally (`CaptureGeometry.scaledSize`), so capture scaling never changes normalized coordinates.

---

## 10. Data, settings, and key storage

- **Full rename (alpha.3):** every user-facing and internal identifier is now DroidDive — package/namespace `dev.droiddive.android` (debug applicationId `dev.droiddive.android.debug`), preferences `droiddive_prefs` (`droiddive_prefs.xml`), Keystore alias `droiddive_api_key_v1`, theme/classes `DroidDiveTheme`/`DroidDivePalette`/`DroidDiveApp`/`Theme.DroidDive`, audio threads `droiddive-audio-in`/`droiddive-audio-out`, notification channel `droiddive_live` (channel name "DroidDive live session"; no legacy channel), source path `app/src/main/java/dev/droiddive/android/`, repository `github.com/dimivelev/droiddive-android`, and release assets `droiddive-0.1.0-alpha.3-debug.apk`/`droiddive-debug.apk` under tag `v0.1.0-alpha.3`. User-facing copy and resources read DroidDive (app/Accessibility labels, strings, HUD/notification hints, system prompt, Settings/Onboarding, Dive Helmet Droid icon/BrandMark). Because the applicationId changed (`versionCode 3`), **alpha.3 is a fresh install**: it does not install over the old alpha.2 app, and no API key, settings, or Keystore data is migrated or read from it. The old alpha.2 app can stay installed side-by-side or be uninstalled manually; users re-enter the API key and re-grant permissions for DroidDive.
- **`SettingsStore`** (`droiddive_prefs`, `MODE_PRIVATE`): stores normalized `AppSettings` fields individually and the API key only as ciphertext under `api_key_enc`. `saveApiKey` rejects malformed keys (`AIza…`, 20–200 chars, no whitespace/control chars) and throws if encryption fails; `getApiKey` returns `null` on any decryption failure; any legacy plaintext `api_key` entry is deleted on construction.
- **`AppSettings` defaults (alpha.2, carried into alpha.3):** `model = "gemini-4-live"`, `voiceName = "Zephyr"` (16 prebuilt voices validated), `thinkingLevel = MINIMAL`, `screenFps = 1.0` (0.5–1.0), `jpegQuality = 70` (40–85), `maxFrameLongSide = 1280` (512–1280; Settings offers 768/1024/1280 px), `proactiveVideo = false`, `strictSafety = true`, `customInstructions = ""` (≤1500 chars), `hapticFeedback = true`. `SettingsValidation.normalize` enforces these on save and load and forces any non-matching model back to `gemini-4-live`.
- **`KeystoreCipher`:** per-install AES-256-GCM key in `AndroidKeyStore`, alias `droiddive_api_key_v1`, randomised encryption, payload format `v1:<base64 iv>:<base64 ciphertext+tag>`. Decryption returns `null` instead of throwing; a permanently invalidated key is replaced on next encrypt.
- **Backups:** manifest sets `allowBackup="false"`, `fullBackupContent="@xml/backup_rules"`, `dataExtractionRules="@xml/data_extraction_rules"`; both exclude `sharedpref droiddive_prefs.xml` from cloud backup and device transfer.
- **Network config:** cleartext disabled globally, system CAs only; loopback/emulator hosts (`localhost`, `127.0.0.1`, `10.0.2.2`) are whitelisted for the local mock server only.
- **`AgentRuntime`:** transcripts and captions are in-memory only. `beginSession()` clears the list and `endSession()` clears captions on a clean stop, but `endSession()` does **not** clear `transcripts`; entries remain in memory until the next `beginSession()` or process death. This is accepted behavior and docs use that wording ("cleared when the session ends — at the latest when the next session starts — and when the app restarts").
- **Permissions** (`AndroidManifest.xml`): `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`, `SYSTEM_ALERT_WINDOW`; AccessibilityService protected by `BIND_ACCESSIBILITY_SERVICE` with `android:canTakeScreenshot="true"`; single exported launcher activity; `<queries>` for launcher/http/https/Settings intents.

---

## 11. Architecture decision records (ADRs)

### ADR-1: Single `:app` module with manual wiring

**Decision:** one Gradle module, package-by-feature under `dev.droiddive.android`, no Hilt/Koin; objects are constructed where needed (`AgentForegroundService` builds `OverlayController`, `AndroidScreenController(SafetyPolicy)`, `AgentSession`; `AgentSession` owns capture/audio/echo collaborators; `SettingsStore` is created per use).

**Why:** a one-day hackathon build with ~20 parallel contributors needs minimal build complexity and zero annotation-processor friction; the component graph is small and explicit.

**Trade-offs:** manual wiring is easy to get wrong as the graph grows (no compile-time graph check); replacing the orchestrator in tests requires constructor seams (`clientFactory`, context/service providers exist for this). Acceptable for the preview; revisit if modules multiply.

### ADR-2: Jetpack Compose for app UI, classic Views for overlays

**Decision:** `MainActivity`/onboarding/settings use Compose + Material 3. The HUD and ink overlay are custom Android `View`s drawn with `Canvas` and added directly to `WindowManager` (`TYPE_APPLICATION_OVERLAY`).

**Why:** `ComposeView` inside a `WindowManager` overlay needs manual setup of `ViewTreeLifecycleOwner`, `SavedStateRegistryOwner`, and `ViewModelStoreOwner` or it crashes/leaks; overlay lifetime is tied to a service, not an Activity. Classic views are lightweight, predictable, easy to make click-through (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`, alpha ≤ 0.8 on Android 12+ for untrusted-touch pass-through), and easy to toggle for the MediaProjection fallback (`withInkHiddenIfNeeded`).

**Trade-offs:** two UI toolkits; overlay styling can drift from Compose theme; no Compose previews for HUD/ink. Accepted for reliability under a foreground service.

### ADR-3: Raw WebSocket (`BidiGenerateContent`) instead of WebRTC

**Decision:** connect with OkHttp's `WebSocket` to the v1beta `BidiGenerateContent` endpoint and speak raw JSON + base64 PCM/JPEG.

**Why:** `gemini-4-live` exposes `BidiGenerateContent` over WebSocket only; adding a WebRTC stack would pull in native libraries, permissions, and significant APK size for no protocol benefit. Audio comes in fixed 100 ms PCM chunks, and the server does VAD via `interrupted`.

**Trade-offs:** no WebRTC acoustic echo cancellation; alpha.2 compensates with a half-duplex echo gate (silent uplink while the agent is audible/draining + tail), manual mic-button interrupt, tuned server VAD, and best-effort platform `AcousticEchoCanceler`/`NoiseSuppressor`. Voice barge-in (talking over the agent) is intentionally sacrificed to eliminate self-interruption. Framing/queueing/drain accounting are hand-written and unit-tested.

### ADR-4: Direct user API key for the sideload MVP (ephemeral tokens for production)

**Decision:** users paste their own Gemini API key, which is stored encrypted via Android Keystore and sent directly from the device to Google in the WebSocket URL query. No backend is operated by the project.

**Why:** the project needs a zero-infrastructure, no-PC, inspectable end-to-end slice today; a token-minting backend would add accounts, hosting, and a developer server that receives user metadata — contradicting the "no developer server" property.

**Trade-offs:** a long-lived key lives on the device and is exposed to a compromised/rooted phone for its lifetime; Google explicitly recommends ephemeral tokens for client-side production use. Mitigations: Keystore AES-GCM, backup exclusions, no logging of URL/headers (with `sanitize()` scrubbing `key=` and literal key text from errors), URL-encoding, system-CA-only TLS, and documented guidance to use restricted keys with quota caps and revoke in AI Studio. **Non-negotiable before broader release:** mint short-lived single-use ephemeral tokens from a backend (see `docs/security/THREAT_MODEL.md` §7.3).

### ADR-5: Synchronous (`BLOCKING`) tools in the default MINIMAL thinking mode

**Decision:** default `thinkingLevel = MINIMAL`, declare tools `BLOCKING`, execute tools sequentially, and reply with one `toolResponse` per `toolCall`. For LOW/MEDIUM/HIGH, the catalog switches every declaration to `NON_BLOCKING` automatically.

**Why:** phone UI actions are sequential; waiting for each result keeps the model's picture of the screen coherent and makes side effects predictable. `gemini-4-live` rejects `BLOCKING` declarations in reasoning modes, so the catalog keys behavior off the setting.

**Trade-offs:** higher latency than concurrent tools; thinking modes need `interactionStatus == IDLE` handling and concurrent tool bookkeeping, which is not part of the MVP path.

### ADR-6: Accessibility window capture primary, MediaProjection fallback (alpha.2)

**Decision:** on API 34+ with Accessibility enabled and the screenshot capability granted, capture visible app windows with `AccessibilityService.takeScreenshotOfWindow` and composite them onto a black full-display-aspect canvas. Otherwise fall back to MediaProjection, keeping the HUD visible and hiding only non-empty ink.

**Why:** MediaProjection captures overlay windows, so the alpha.1 workaround hid the HUD + ink for ~60 ms on every frame, which visibly blinked the pill at 1 Hz. Window capture excludes overlays by design, gives higher-fidelity frames, and matches the unified full-display geometry. Keeping the HUD visible in fallback (instead of flickering) and hiding only ink minimizes disruption while still keeping annotations out of most fallback frames.

**Trade-offs:** two capture paths to test; the Accessibility path depends on service capability/binding (stale after updates on some OEMs — user toggles Accessibility off/on) and skips secure windows; the fallback still includes the HUD in frames (mitigated by a prompt instruction to ignore it) and MediaProjection rotation handling remains a device-verification risk. A 5 s cooldown avoids retry storms when window capture fails.

### ADR-7: Half-duplex echo gate with manual interrupt instead of voice barge-in (alpha.2)

**Decision:** while model audio is active/audible/draining (plus a 450 ms tail), send silent PCM instead of live mic audio; interrupt only via the mic/Interrupt control (250 ms tail, drop the rest of the response), with platform AEC/NS best-effort and lower/slower server VAD.

**Why:** alpha.1's always-open mic let speaker echo trigger server VAD (`interrupted`), so the agent cut itself off mid-sentence. Lowering VAD sensitivity alone cannot filter echo. Silence keeps the VAD timeline continuous and resets the inactivity timer without stream churn; a manual control is deterministic and works with any hardware.

**Trade-offs:** hands-free voice barge-in is lost — the user must tap the HUD/Home mic button (or notification action) to interrupt. Silent input still costs input tokens (though `TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO` excludes it from the user context), and a device with long audio output latency may need a larger tail than 450 ms if testing shows early mic release. Muted sessions still rely on the server's 120 s inactivity close.

---

## 12. Verification strategy and status

| Layer | What it covers | Where / command |
|---|---|---|
| **JVM unit tests (JUnit4)** | Settings validation/normalization; Live protocol build/parse (setup incl. VAD fields, audio/video/text/toolResponse, events, malformed frames); tool validation & prompt; `SafetyPolicy`; UI-tree/test; `EchoGuard` state transitions and 3,200-byte silence; `AudioOutput` drain math; `TapSnapper` geometry/tie-breaks/long-press; `CaptureGeometry` scaled sizes/window rects; `AgentRuntime`; ink geometry; `LiveClient` integration against a mock WebSocket | `app/src/test/java/dev/droiddive/android/…` (`EchoGuardTest`, `TapSnapperTest`, `CaptureGeometryTest`, `LiveClientIntegrationTest`, `LiveProtocolTest`, …), run with `./gradlew :app:testDebugUnitTest` |
| **Protocol mock server & fixtures** | Client ↔ server handshake and tool-call loop without a real key | `tools/mock_live_server.py`, `tools/fixtures/`, [`docs/technical/MOCK_SERVER.md`](../technical/MOCK_SERVER.md) |
| **Static analysis & build** | Lint, manifest/network-config checks, debug APK assembly, CI upload of the APK artifact | `./gradlew :app:lintDebug :app:assembleDebug`; `.github/workflows/ci.yml` |
| **Emulator smoke test** | GitHub Actions run `50091708563` at commit `4d57864`: build job + Android 15 (API 35) AVD launch and first-run UI check for the **alpha.3 DroidDive build** (package `dev.droiddive.android.debug`, DroidDive home/UI, adb-grantable permission effects) — **launch/UI only; no live Gemini session** | `tools/emulator_smoke.sh`; timings/evidence in [`docs/QA_REPORT.md`](../QA_REPORT.md) and [`docs/RELEASE_NOTES.md`](../RELEASE_NOTES.md); screenshots `docs/evidence/alpha3/emulator-home.png`, `emulator-ready.png` |
| **Manual on-device script** | Real Keystore, MediaProjection consent/FGS ordering, **window-capture capability refresh and no-flicker check**, **echo gate/manual interrupt on speaker and headset**, **snap accuracy on real layouts**, mic/AudioTrack focus, Accessibility gestures/UI tree, overlays, Stop cleanup, OEM battery behavior, **fresh install with new package** (old alpha.2 side-by-side or uninstalled, key re-entry, permission/Accessibility re-grant, Dive Helmet Droid launcher/notification icons) | [`docs/quality/QA_PLAN.md`](../quality/QA_PLAN.md) §6; on-device checklist in `docs/QA_REPORT.md` (results pending real-phone test) |
| **Security review** | Assets/threats/mitigations, key handling, TLS config, backup exclusions, residual risks | [`docs/security/THREAT_MODEL.md`](../security/THREAT_MODEL.md) |

**Verification status (alpha.3):** alpha.3 is the full-rename release on the alpha.2 codebase. Automated evidence: **257 JVM tests across 13 suites** (protocol/setup incl. VAD fields, `EchoGuard`, `AudioOutput` drain math, `TapSnapper`, `CaptureGeometry`, `SafetyPolicy`, prompt/tools, `AgentRuntime`, ink geometry, `LiveClient` integration), lint/static checks, the debug APK (14,595,516 bytes, SHA-256 `378f851d132147e2e24fdfeebeb4372bc257b8cb67ee3564e345a6ec1fc0a525`), and GitHub Actions run `50091708563` at commit `4d57864`, which passed the build job and the Android 15 (API 35) emulator smoke check covering **launch and first-run UI of the DroidDive build only**. The emulator check does not exercise a live Gemini session, screen capture, audio, Accessibility actions, or a physical-device install. **No physical-device run and no live Gemini API session has been executed by the maintainers for alpha.3**, so window capture (HUD exclusion, secure-window fallback, capability refresh), echo-gate behaviour on real speakers/headsets, manual interrupt latency, tap snapping on real UIs, fresh-install/side-by-side behavior, and Keystore/FGS ordering remain a human launch gate with the QA checklist. Lint results, timings, screenshots, and the archived alpha.1/alpha.2 reports are in `docs/QA_REPORT.md`, `docs/RELEASE_NOTES.md`, and `docs/evidence/`.

### Integration status (alpha.2, carried into alpha.3)

1. **Tool schema names — resolved.** `AgentToolCatalog`/`AgentToolExecutor` names and arguments are unchanged in alpha.2 and alpha.3 (13 tools); `docs/technical/AGENT_PROMPT_AND_TOOLS.md` notes the shipped catalog as authoritative.
2. **Tool-call limits — resolved.** `SafetyPolicy` enforces 24 calls/turn in strict mode (40 relaxed); `AgentSession.processToolBatch` wires the counter per call and resets it on new user speech/text. No per-minute window.
3. **Confirmation actions — accepted MVP gap.** No `ask_confirmation` tool or HUD confirm card; confirmation of irreversible actions is prompt-only (documented in README/FAQ/PRIVACY).
4. **Transcript clearing — accepted behavior.** Transcripts stay in memory and are cleared on the next `beginSession()`; nothing is persisted.
5. **Overlay hiding — superseded in alpha.2.** `AccessibilityWindowCapturer` is primary on API 34+ (never hides overlays); MediaProjection fallback uses `withInkHiddenIfNeeded` (ink only, only when visible; HUD never hidden). `withOverlaysHidden` remains in `OverlayController` but is unused by `AgentSession`. With strict safety on, frames from blocked foreground apps are skipped and actions/UI-tree reads in them are denied.
6. **Session auto-reconnect — resolved (single-session by design).** Closure surfaces a message and the user taps Go Live again; resumption handles remain in `LiveClient` for future work.
7. **Voice/language — accepted limitation.** `LiveProtocol.buildSetup` does not send `speechConfig.languageCode`; prebuilt voices default to `en-US` conditioning while the model may still converse in other languages. Device verification remains manual.
8. **Echo gate and manual interrupt (alpha.2) — implemented, device-verify.** `EchoGuard` + `AudioOutput` drain tracking + `AudioInput` AEC/NS + VAD LOW/LOW 80 ms/650 ms + HUD/Home Interrupt UI are wired and unit-tested; real-speaker/headset behaviour (including whether 450 ms tail is sufficient on slow-output devices) needs on-device confirmation.
9. **Tap accuracy (alpha.2) — implemented, device-verify.** `TapSnapper`, unified `CaptureGeometry.FullDisplay`, 1280 px / JPEG 70 defaults, actual-hit ripple and response payload, and fresh-frame scheduling are wired and unit-tested; snapping thresholds and real-world accuracy need on-device confirmation. `tap_text` parity is covered via its shared outcome plumbing.
10. **Release version — `0.1.0-alpha.3` (`versionCode 3`, full rename to DroidDive).** Debug-signed preview, same debug signing certificate (`8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0`). Repository `github.com/dimivelev/droiddive-android`; release tag `v0.1.0-alpha.3`; assets `droiddive-0.1.0-alpha.3-debug.apk` / `droiddive-debug.apk`; APK size 14,595,516 bytes, SHA-256 `378f851d132147e2e24fdfeebeb4372bc257b8cb67ee3564e345a6ec1fc0a525`.
11. **Full rename (alpha.3) — implemented, fresh install.** User-facing name, launcher label, Accessibility label/description, adaptive launcher icon, notification icon (`ic_stat_droiddive.xml`), in-app BrandMark (`ic_droiddive_mark.xml`), HUD/notification/prompt/settings copy, release assets, and docs are DroidDive. Notification channel is `droiddive_live` only (no legacy channel cleanup). Internal identifiers are also DroidDive: package/namespace `dev.droiddive.android` (debug `dev.droiddive.android.debug`), prefs `droiddive_prefs`, Keystore alias `droiddive_api_key_v1`, classes `DroidDiveTheme`/`DroidDivePalette`/`DroidDiveApp`/`Theme.DroidDive`, audio threads `droiddive-audio-in`/`droiddive-audio-out`, source path `dev/droiddive/android/`. Because the applicationId changed, alpha.3 is a **fresh install**: it does not update over the old alpha.2 app and does not inherit its API key, settings, or Accessibility binding; old alpha.2 can stay installed side-by-side or be uninstalled manually. The alpha.3 emulator smoke check covers launch/first-run UI only; real-device visual/RTL/branding checks, key re-entry/Accessibility re-grant, and fresh-install/side-by-side behavior remain on the manual checklist.
