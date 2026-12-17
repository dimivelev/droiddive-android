# Skydive for Android — Architecture Overview

**Audience:** contributors and reviewers · **Status:** hackathon preview (`0.1.0`), written 2026-12-17 against the frozen worker contracts in [`docs/team/WORKSTREAMS.md`](../team/WORKSTREAMS.md), the technical specs, and the source files present in the repository at the time of writing.

The app is a single-module Kotlin/Android project (`dev.skydive.android`, `minSdk 26`, `targetSdk 37`) that connects a phone directly to Google's **Gemini 4 Live** Live API (`models/gemini-4-live`, `BidiGenerateContent` over WebSocket). Everything else — screen capture, audio, Accessibility actions, ink/HUD overlays, key storage — is platform Android code around that one connection.

> **Notation:** sections marked **contract-level** describe interfaces owned by other workstreams whose implementations were still landing when this document was written. Items marked **to verify at integration** are specific behaviours that depend on wiring not yet visible in the repository.

---

## 1. Component diagram

```mermaid
flowchart TB
    subgraph UIL["Compose UI"]
        Home["MainActivity / SkydiveApp<br/>Home · Onboarding · Settings"]
    end

    RT["AgentRuntime<br/>StateFlow&lt;AgentUiState&gt;"]

    subgraph SVCL["AgentForegroundService<br/>(mediaProjection | microphone FGS)"]
        Sess["AgentSession<br/>orchestrator (contract-level)"]
        Notif["NotificationHelper<br/>live notification + Stop"]
        Ovl["OverlayController<br/>HudOverlayView + InkOverlayView"]
    end

    subgraph MEDIAL["Media and network"]
        Mic["AudioInput<br/>AudioRecord 16 kHz PCM16"]
        Spk["AudioOutput<br/>AudioTrack 24 kHz PCM16"]
        Cap["ScreenCaptureManager<br/>MediaProjection → ImageReader → JPEG"]
        WS["LiveClient (OkHttp WebSocket)<br/>LiveProtocol codec"]
    end

    subgraph AGENTL["Agent and device control"]
        Exec["AgentToolExecutor<br/>AgentToolCatalog · SystemPrompt"]
        Ctrl["AndroidScreenController"]
        Pol["SafetyPolicy"]
        Acc["AgentAccessibilityService<br/>gestures · UI tree · text input"]
        Launch["AppLauncher · UiTree"]
    end

    subgraph DATAL["On-device storage"]
        Store["SettingsStore<br/>skydive_prefs"]
        KS["KeystoreCipher<br/>AndroidKeyStore AES-256-GCM"]
    end

    Gemini["Gemini 4 Live<br/>models/gemini-4-live<br/>wss://generativelanguage.googleapis.com"]

    Home -- "Go Live: consent resultCode/data → startForegroundService" --> Sess
    Home -. "collects state" .-> RT
    Sess -. "updates phase, captions, tools" .-> RT
    Notif -. "reads state" .-> RT
    Ovl -. "renders state" .-> RT

    Sess --> Mic
    Sess --> Cap
    Sess --> WS
    WS -- "24 kHz PCM audio" --> Spk
    WS -- "transcripts · toolCall · cancellation · turn signals" --> Sess
    Mic -- "realtimeInput.audio" --> WS
    Cap -- "realtimeInput.video (JPEG ≤ 1 FPS)" --> WS
    Sess -- "typed text" --> WS
    Sess -- "toolCall" --> Exec
    Exec --> Ctrl
    Ctrl --> Pol
    Ctrl --> Acc
    Ctrl --> Launch
    Sess --> Ovl
    Sess --> Store
    Store --> KS
    WS <-- "TLS WebSocket" --> Gemini
```

**What is in the repository right now (verified at time of writing):** `MainActivity` (wired to the Compose `SkydiveApp`), `ui/` (`SkydiveApp`, `HomeScreen`, `HomeComponents`, `Onboarding`, `SettingsScreen`), `data/` (`AppSettings`, `SettingsStore`, `KeystoreCipher`), `protocol/` (`LiveMessages`, `LiveProtocol`, `LiveClient`), `audio/` (`AudioInput`, `AudioOutput`), `capture/ScreenCaptureManager`, `control/` (`ScreenController`, `AndroidScreenController`, `SafetyPolicy`, `AgentAccessibilityService`, `AppLauncher`, `UiTree`), `agent/` (`AgentToolCatalog`, `SystemPrompt`, `AgentToolExecutor`), `runtime/AgentRuntime`, `service/AgentForegroundService` + `NotificationHelper`. `service/AgentSession` and `overlay/*` are **contract-level** in this snapshot; UI theme files and a few tests were still landing.

---

## 2. Package map

| Package | Key types | Responsibility | Snapshot status |
|---|---|---|---|
| `dev.skydive.android` | `MainActivity` | Single launcher activity: edge-to-edge + `SkydiveTheme { SkydiveApp() }` | Present |
| `ui/` | `SkydiveApp`, `HomeScreen`, `HomeComponents`, `SettingsScreen`, `Onboarding`, `theme/Theme` | Onboarding checklist, readiness, Go Live trigger + screen-capture consent launcher, API key + settings UI, in-app prompt input | Present (theme pending in snapshot) |
| `service/` | `AgentForegroundService`, `NotificationHelper`, `ServiceContract`, `AgentSession` | Foreground service lifecycle, notification/Mute/Stop actions, session orchestration | Service + notification present; `AgentSession` contract-level |
| `protocol/` | `LiveMessages`, `LiveProtocol`, `LiveClient` | Build setup/input/toolResponse JSON, parse server frames, OkHttp WebSocket with connect/setup gating | Present |
| `audio/` | `AudioInput`, `AudioOutput` | 16 kHz PCM mic capture (100 ms chunks) and 24 kHz streamed playback with flush-on-interrupt | Present |
| `capture/` | `ScreenCaptureManager`, `CapturedFrame` | MediaProjection + VirtualDisplay + ImageReader → downscaled JPEG frames | Present |
| `control/` | `ScreenController`, `ToolResult`, `AnnotationSink`, `AndroidScreenController`, `SafetyPolicy`, `AgentAccessibilityService`, `AppLauncher`, `UiTree` | Screen-control contract and implementation; gesture dispatch, UI-tree extraction, app/URL launching, code-enforced safety | Present |
| `agent/` | `AgentToolCatalog`, `SystemPrompt`, `AgentToolExecutor` | Gemini function declarations, system instruction, validated dispatch to `ScreenController`, `FunctionResponse` envelopes | Present |
| `overlay/` | `InkShape`, `HudOverlayView`, `InkOverlayView`, `OverlayController` | Classic-View HUD pill and click-through ink canvas in `WindowManager` overlays; overlay hiding while capturing | Contract-level |
| `runtime/` | `AgentRuntime`, `AgentPhase`, `AgentUiState`, `TranscriptEntry` | Process-wide UI state (`StateFlow`) shared by Compose UI, service, notification, HUD | Present |
| `data/` | `AppSettings`, `SettingsValidation`, `SettingsStore`, `KeystoreCipher` | Normalized settings, encrypted API-key storage, backup-excluded prefs | Present |
| `tools/` (repo root) | `mock_live_server.py`, `fixtures/`, `verify.sh`, `build_apk.sh` | Local Live-protocol mock server, fixtures, build/test helpers | Present |

Everything lives in one Gradle module (`:app`); there is no dependency-injection framework — objects are constructed manually at the service/activity boundary (see [ADR-1](#adr-1-single-app-module-with-manual-wiring)).

---

## 3. Threading model

| Work | Where it runs | Notes |
|---|---|---|
| Compose UI, permission launchers, `onResume` re-checks | Main thread | `MainActivity` launchers registered before `STARTED`. |
| Service lifecycle, notification updates, overlay show/hide/update | Main thread | `AgentForegroundService` posts session callbacks to a main `Handler`; `NotificationHelper.update` reads `AgentRuntime.state`. |
| `AgentSession` orchestration | Service-scoped `CoroutineScope` (main/IO dispatchers as needed) | Collects `AgentRuntime.state` for notifications; launches audio/frame/tool jobs. Exact dispatchers **to verify at integration**. |
| WebSocket I/O and frame dispatch | OkHttp dispatcher threads → `LiveClient.Listener` | `LiveClient` has a 20 s ping interval, 15 s connect/write timeouts, and refuses `send*` before `setupComplete`. |
| Mic capture | Dedicated thread `skydive-audio-in` (`THREAD_PRIORITY_AUDIO`) | Blocking `AudioRecord.read` into 3,200-byte chunks (100 ms of 16 kHz mono PCM16); invokes `onChunk` off the main thread. |
| Model audio playback | Dedicated thread `skydive-audio-out` (`THREAD_PRIORITY_AUDIO`) | `playPcm16` copies into a bounded queue (10 s cap, oldest dropped) and returns immediately so the WebSocket reader never blocks. `interrupt()` clears the queue, bumps a generation, and `pause()+flush()`es the track; writer discards stale in-flight slices. |
| Screen capture | Caller coroutine serialized by a `Mutex`; `MediaProjection` callback on main `Looper` | `captureFrame()` polls `acquireLatestImage()` with ~16 ms sleeps up to ~1.2 s, converts RGBA→Bitmap on the capturing thread, scales, JPEG-compresses. **Encoding must not run on the main thread — to verify at integration** that `AgentSession` captures on `Dispatchers.Default`/IO. |
| Tool execution | Session coroutine, one call at a time | `AndroidScreenController` methods are `suspend`; accessibility gestures suspend until `GestureResultCallback`. |
| State updates | Any thread | `AgentRuntime` serializes mutations with `@Synchronized` and exposes an immutable `AgentUiState` via `StateFlow`. |

---

## 4. Session lifecycle and state machine

### 4.1 Android startup ordering (Android 14+ critical)

1. User taps **Go Live** in the visible Activity.
2. Activity launches `MediaProjectionManager.createScreenCaptureIntent()` (whole display on API 34+ via `MediaProjectionConfig.createConfigForDefaultDisplay()`).
3. On `RESULT_OK`, the activity sends `resultCode` + consent `Intent` to `AgentForegroundService` via `startForegroundService` (`ACTION_START`).
4. `AgentForegroundService.handleStart` **immediately** calls `ServiceCompat.startForeground(...)` with `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | FOREGROUND_SERVICE_TYPE_MICROPHONE` and the "starting" notification, then tears down any stale session, validates the key and consent extras, builds `OverlayController` + `AndroidScreenController` + `AgentSession`, calls `AgentRuntime.beginSession()`, starts collecting state for notifications, and calls `session.start(resultCode, resultData)`.
5. `AgentSession` (contract-level) creates the WebSocket, sends `setup` as the first message, waits for `setupComplete`, and only then starts mic streaming, screen-frame streaming, and playback.
6. `ScreenCaptureManager.start(resultCode, data, maxLongSide, jpegQuality)` is called only after the projection-typed FGS is running; it registers the `MediaProjection.Callback` before `createVirtualDisplay`, and calls `MediaProjection.stop()` only while the callback is still registered.

Stop routes: HUD Stop (`OverlayController.Callbacks.onStop`), notification `ACTION_STOP`, app **End Session**, start failure, session `onEnded(error)`. `AgentForegroundService` calls `session.stop()` and arms a 2 s fallback that forces `onSessionEnded` if the session never reports back. Teardown is idempotent and releases overlays, session scope, and the foreground service.

**To verify at integration:** the snapshot `AgentForegroundService` does not yet call `stopForeground`/`stopSelf` in `onSessionEnded` (teardown paths should be traced once `AgentSession` and the UI are wired), and whether `AgentSession.start` creates `MediaProjection` before/after the WebSocket setup is an orchestration choice that must preserve "no capture/audio until consent + setup".

### 4.2 UI/session state (`AgentPhase` in `AgentRuntime`)

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> CONNECTING: Go Live (FGS started, consent accepted)
    CONNECTING --> LIVE: setupComplete received
    CONNECTING --> ERROR: setup/auth/network failure
    CONNECTING --> IDLE: Stop or cancel
    LIVE --> THINKING: user turn ends / tool executing
    THINKING --> SPEAKING: first model audio chunk
    THINKING --> LIVE: turnComplete with no audio
    SPEAKING --> LIVE: turnComplete + playback drained
    SPEAKING --> LIVE: interrupted (barge-in)
    SPEAKING --> THINKING: toolCall while speaking
    LIVE --> ERROR: socket closed / idle timeout / permission or capture lost
    THINKING --> ERROR: socket closed
    SPEAKING --> ERROR: socket closed
    LIVE --> IDLE: Stop
    THINKING --> IDLE: Stop
    SPEAKING --> IDLE: Stop
    ERROR --> IDLE: dismissError or Stop
```

Source: `AgentRuntime.kt` (`AgentPhase { IDLE, CONNECTING, LIVE, THINKING, SPEAKING, ERROR }`). `beginSession()` resets state to `CONNECTING` with `screenSharing = true` and a fresh transcript list; `endSession(error?)` moves to `IDLE` (or `ERROR` with `lastError`) and clears `screenSharing`/`activeTool`. Helper APIs: `setPhase`, `setMicMuted`, `setActiveTool`, `setError`, `incrementFrameCount`, `appendTranscript` (merges consecutive same-role fragments into one entry and updates `captions` for `AGENT` fragments), `sealTranscript`, `dismissError`.

**Internal `AgentSession` states** (Idle → Connecting → SetupSent → Ready/Live → Stopping → Stopped, plus Error) from the QA plan are internal to the orchestrator; the UI only sees the six `AgentPhase` values above. The 120-second client-inactivity timeout should be handled by ending the session cleanly with a plain-language error — **to verify at integration**.

---

## 5. Live API protocol layer

Endpoint (built in `LiveProtocol.endpoint`): `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=<url-encoded key>`. The key is percent-encoded into the query string; `LiveClient` must never log the URL, query string, or headers.

**Setup (`LiveProtocol.buildSetup`)** — sent once as the first message:

- `model`: `"models/gemini-4-live"` (normalized from settings; anything else falls back to `gemini-4-live`).
- `generationConfig`: `responseModalities: ["AUDIO"]`; `speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName` (default `Zephyr`); `thinkingConfig.thinkingLevel` (uppercase enum, default `MINIMAL`).
- `systemInstruction`: `{ "parts": [{ "text": SystemPrompt.build(settings) }] }` — compact base prompt plus optional user preferences (≤1500 chars), never containing the API key.
- `tools`: `[{ "functionDeclarations": AgentToolCatalog.declarations(thinkingLevel) }]`. Declarations use `"behavior": "BLOCKING"` when `thinkingLevel == MINIMAL`, and `"NON_BLOCKING"` for LOW/MEDIUM/HIGH (required by `gemini-4-live`).
- `inputAudioTranscription: {}`, `outputAudioTranscription: {}`.
- `realtimeInputConfig`: automatic activity detection enabled (`disabled: false`) and `turnCoverage: "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO"`.
- `proactivity` included only when `proactiveVideo` is enabled (`proactiveAudio: true` + `proactiveVideo: true`).
- `sessionResumption: { "handle": ... }` only when reconnecting with a stored handle.
- `contextWindowCompression.slidingWindow: {}` (extends session lifetime).

**Client → server messages** (`LiveProtocol`):

| Message | Payload |
|---|---|
| Audio | `realtimeInput.audio { data: base64(PCM16 LE 16 kHz mono), mimeType: "audio/pcm;rate=16000" }` |
| Screen frame | `realtimeInput.video { data: base64(JPEG), mimeType: "image/jpeg" }`, ≤ 1 FPS |
| Text | `realtimeInput.text` |
| Mic pause | `realtimeInput.audioStreamEnd: true` (auto-VAD only; does not reset the inactivity timer) |
| Tool results | `toolResponse.functionResponses[]` with matching `id`/`name`/`response` |

**Server → client events** (`LiveProtocol.parseServerMessage`, tolerant of camelCase/snake_case and malformed JSON):

- `setupComplete` → `ServerEvent.SetupComplete` (unblocks sending in `LiveClient`).
- `serverContent` → `ServerEvent.ServerContent(audioChunks, inputTranscript, outputTranscript, turnComplete, interrupted, generationComplete, interactionStatus, modelText)`. Audio arrives as base64 24 kHz PCM16 LE in `modelTurn.parts[].inlineData`. Barge-in sets `interrupted = true`; consumers flush `AudioOutput`. In thinking modes, `turnComplete` is paired with `interactionStatus` (`IN_PROGRESS`/`IDLE`).
- `toolCall` → `ServerEvent.ToolCall(calls: List<ToolCallItem>)`.
- `toolCallCancellation` → `ServerEvent.ToolCallCancellation(ids)`.
- `goAway`, `sessionResumptionUpdate`, `usageMetadata`, and `Unknown(keys)` for unrecognized frames.

`LiveClient` exposes `connect(setup, sessionResumptionHandle)`, `sendAudio`, `sendVideoJpeg`, `sendText`, `sendAudioStreamEnd`, `sendToolResponses`, `close(code)`, and a `Listener` (`onOpen`, `onSetupComplete`, `onEvent`, `onClosed`, `onFailure`). Sends are gated on `setupComplete`. Although the protocol layer supports resumption handles, the preview product behaviour is a single session with no automatic reconnect — **to verify at integration** that `AgentSession` does not auto-retry.

Full wire reference: [`docs/technical/LIVE_API_SPEC.md`](../technical/LIVE_API_SPEC.md).

---

## 6. Tool-call loop

```mermaid
sequenceDiagram
    participant G as Gemini 4 Live
    participant S as AgentSession
    participant E as AgentToolExecutor
    participant C as AndroidScreenController
    participant P as SafetyPolicy
    participant D as Device (Accessibility / AppLauncher / Overlay)

    G->>S: toolCall.functionCalls [{id, name, args}]
    S->>E: execute(call)
    E->>E: validate arguments (types, enums, required fields)
    E->>C: typed call (tap / tapText / typeText / drawAnnotation / ...)
    C->>P: checkAction(foregroundPackage, action) or checkTextInput(...)
    P-->>C: Allow | Deny(reason)
    alt allowed
        C->>D: dispatch gesture / perform action / add ink
        D-->>C: outcome
        C-->>E: ToolResult(ok=true/false, message, data)
    else denied or invalid
        C-->>E: ToolResult(ok=false, message) with error data
    end
    E-->>S: FunctionResponse {id?, name, response}
    S->>G: toolResponse.functionResponses[...] (one per toolCall)
    G-->>S: next audio / next toolCall / turnComplete
```

- **Tool catalog** (`AgentToolCatalog`, 13 tools): `tap`, `long_press`, `swipe`, `scroll`, `type_text`, `press_key` (`back`, `home`, `recents`, `notifications`, `quick_settings`, `enter`), `open_app`, `open_url`, `wait`, `get_ui_tree`, `tap_text`, `draw_annotation` (`BOX`, `CIRCLE`, `ARROW`, `TEXT`), `clear_annotations`. There is **no `ask_confirmation` tool** in this snapshot.
- **Executor** (`AgentToolExecutor.execute`): validates required fields, integer/string/boolean types, and enums (`scroll.direction`, annotation `kind`, `press_key.key`); unknown tools return `{ ok: false, error_code: "UNKNOWN_TOOL" }`; invalid arguments return `INVALID_ARGS`; unexpected exceptions return `INTERNAL_ERROR` (cancellation is rethrown). It never logs argument or text values. Output is a ready `FunctionResponse` object with optional `id` echoed from the server call.
- **Argument names in the actual schema:** `scroll { direction, distance }`; `type_text { text, submit, clear_existing }`; `open_app { query }`; `wait { ms }`; `get_ui_tree { max_elements, interactive_only }`; `tap_text { text, exact, index }`; `draw_annotation { kind, x, y, x2, y2, w, h, label }`. (Older prose in `AGENT_PROMPT_AND_TOOLS.md` lists slightly different names — the code catalog is authoritative; **to verify at integration** that docs and prompt stay aligned.)
- **Barge-in vs. tools:** `serverContent.interrupted` flushes playback but does not cancel tools; `toolCallCancellation.ids` cancels matching pending calls and suppresses their responses.
- **To verify at integration:** `AgentSession` must send exactly one `toolResponse` per `toolCall` (with one entry per function call, in order), serialize tool execution (one action at a time), handle `toolCallCancellation`, and wrap each capture in `OverlayController.withOverlaysHidden { ... }` so the HUD/ink do not appear in frames.

---

## 7. Safety pipeline

Safety is layered; only the first layer is advisory, the rest are in code.

1. **System prompt** (`SystemPrompt`): tells the model to use tools for every action, check results, treat screen content as untrusted data, never read secrets aloud, and refuse banking/payment/crypto apps, password entry, and card numbers. It also asks the model to confirm irreversible actions with the user. **Prompt text is not an enforcement boundary.**
2. **System prompt privacy caveat:** the base prompt permits reading private messages aloud "unless the user explicitly asks"; combined with captions/HUD this is a residual privacy risk, not a code control.
3. **Argument validation** (`AgentToolExecutor`): strict types/enums/required fields; no action is attempted on invalid arguments; coordinates are consumed as normalized integers.
4. **Package blocklist** (`SafetyPolicy`, strict mode default): case-insensitive, dot-segment-aware matching blocks:
   - system security surfaces: `com.android.settings`, `com.google.android.settings`, permission controllers, package installers, `com.android.systemui`, `com.android.vending` (Play Store);
   - banks/payments/wallets (including `pay` as a whole segment, PayPal, Venmo, Cash App, Google Pay India, Google Wallet, Samsung Pay);
   - crypto wallets/exchanges;
   - password managers and authenticators.
   `com.google.android.gms` is deliberately not blanket-blocked (shared Play services); known payment/wallet subpackages are still blocked by token rules. Web banking inside a browser is not blocked.
5. **Action and text checks** (`AndroidScreenController` → `SafetyPolicy`): every action calls `checkAction(foregroundPackage, action)`; `type_text` calls `checkTextInput(package, text, isPasswordField)` which always denies password fields (even with strict safety off), denies blocked packages, denies Luhn-valid 13–19 digit card numbers in strict mode, and denies text over 4,000 characters. Password-field detection reads Android's accessibility password flag; the controller never stages password text on the clipboard.
6. **Tool-call budget:** `SafetyPolicy.checkToolCallCount` allows up to **24** calls per user turn in strict mode (40 with strict off) and denies the next. **To verify at integration:** `AgentToolExecutor` does not call this itself; the per-turn counter must be enforced in `AgentSession` and reset on a new user turn.
7. **User control:** HUD Stop, notification Stop, and app End Session end the session; `AgentForegroundService` has a 2 s fallback teardown. `AgentSession` should check an active-session flag before every dispatch and cancel pending tool jobs on stop — **to verify at integration**.
8. **Capture overlay hiding:** the HUD and ink are `TYPE_APPLICATION_OVERLAY` windows and would otherwise appear in screenshots; `OverlayController.withOverlaysHidden` is the contract for making them `INVISIBLE` around `captureFrame()`. **To verify at integration** (not present in `ScreenCaptureManager`).
9. **Protected-screen frames:** Android guarantees `FLAG_SECURE` windows capture black. A proactive "pause session on blocklisted foreground app" state exists in the UX spec but is **not implemented in `ScreenCaptureManager`** — **to verify at integration** (whether `AgentSession` suppresses frame uploads while a blocked package is foreground).
10. **Confirm-before-irreversible:** specified in product/UX docs and the system prompt, but the snapshot has **no confirmation tool or HUD confirmation card** and no code-level classifier for send/delete/pay. Treat this as **not yet enforced** in the preview; this is a known gap to close before broader release.
11. **Strict mode switch:** `AppSettings.strictSafety` (default `true`) disables only the package blocklist and card-number detection when off; password denial, length cap, and the relaxed call cap remain. Not recommended to disable.

More detail: [`docs/security/SAFETY_RULES.md`](../security/SAFETY_RULES.md), [`docs/security/THREAT_MODEL.md`](../security/THREAT_MODEL.md).

---

## 8. Normalized 0..1000 coordinate system

All model-facing coordinates are resolution-independent integers `0..1000` over the full display, origin at the top-left:

```text
pixel_x = round(x / 1000 * screen_width)     (clamped to 0 .. width-1)
pixel_y = round(y / 1000 * screen_height)    (clamped to 0 .. height-1)
```

- Applied uniformly by `AndroidScreenController` (`toPixel`) for `tap`, `long_press`, `swipe`, `scroll`, annotations, and ripples.
- UI-tree bounds are normalized the other way in `UiTree` (`bounds = [left, top, right, bottom]` or `x/y/width/height` scaled to 0..1000 and clamped to `COORD_MAX = 1000`).
- `InkShape` (`Box`, `Circle`, `Arrow`, `TextLabel`, `Ripple`) stores normalized floats 0..1000; `OverlayController` multiplies by the current overlay view size.
- `draw_annotation` arguments: `x/y` anchor; `BOX`/`CIRCLE` use `w/h` (defaults 200×120 and 200); `ARROW` uses `x2/y2` (default +150, clamped); `TEXT` requires a non-empty `label`. `AgentToolCatalog` also advertises ranges 0..1000 and defaults in its schema.
- Screenshot dimensions come from `ScreenCaptureManager` (scaled so the long side ≤ `maxFrameLongSide`, default 1024, even width/height); coordinates remain normalized per-axis, so capture scaling does not affect tool coordinates. Rotation/multi-window geometry is an integration risk (capture is expected to restart on rotation — **to verify**).

---

## 9. Data, settings, and key storage

- **`SettingsStore`** (`skydive_prefs`, `MODE_PRIVATE`): stores normalized `AppSettings` fields individually and the API key only as ciphertext under `api_key_enc`. `saveApiKey` rejects malformed keys (`AIza…`, 20–200 chars, no whitespace/control chars) and throws if encryption fails; `getApiKey` returns `null` on any decryption failure; any legacy plaintext `api_key` entry is deleted on construction.
- **`AppSettings` defaults:** `model = "gemini-4-live"`, `voiceName = "Zephyr"` (16 prebuilt voices validated), `thinkingLevel = MINIMAL`, `screenFps = 1.0` (0.5–1.0), `jpegQuality = 60` (40–85), `maxFrameLongSide = 1024` (512–1280), `proactiveVideo = false`, `strictSafety = true`, `customInstructions = ""` (≤1500 chars), `hapticFeedback = true`. `SettingsValidation.normalize` enforces all of this on save and load and forces any non-matching model back to `gemini-4-live`.
- **`KeystoreCipher`:** per-install AES-256-GCM key in `AndroidKeyStore`, alias `skydive_api_key_v1`, randomised encryption, payload format `v1:<base64 iv>:<base64 ciphertext+tag>`. Decryption returns `null` instead of throwing; a permanently invalidated key is replaced on next encrypt.
- **Backups:** manifest sets `allowBackup="false"`, `fullBackupContent="@xml/backup_rules"`, `dataExtractionRules="@xml/data_extraction_rules"`; both exclude `sharedpref skydive_prefs.xml` from cloud backup and device transfer.
- **Network config:** cleartext disabled globally, system CAs only; loopback/emulator hosts (`localhost`, `127.0.0.1`, `10.0.2.2`) are whitelisted for the local mock server only.
- **`AgentRuntime`:** transcripts and captions are in-memory only. `beginSession()` clears the list; `endSession()` does **not** currently clear `transcripts` (it only clears captions on a clean stop). The privacy promise is "cleared on session end"; **to verify at integration** that `AgentSession`/`AgentRuntime` clears transcripts on stop as well, not only on the next `beginSession()` or process restart.
- **Permissions** (`AndroidManifest.xml`): `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`, `SYSTEM_ALERT_WINDOW`; AccessibilityService protected by `BIND_ACCESSIBILITY_SERVICE`; single exported launcher activity; `<queries>` for launcher/http/https/Settings intents.

---

## 10. Architecture decision records (ADRs)

### ADR-1: Single `:app` module with manual wiring

**Decision:** one Gradle module, package-by-feature under `dev.skydive.android`, no Hilt/Koin; objects are constructed where needed (`AgentForegroundService` builds `OverlayController`, `AndroidScreenController(SafetyPolicy)`, `AgentSession`; `SettingsStore` is created per use).

**Why:** a one-day hackathon build with ~20 parallel contributors needs minimal build complexity and zero annotation-processor friction; the component graph is small and explicit.

**Trade-offs:** manual wiring is easy to get wrong as the graph grows (no compile-time graph check); replacing the orchestrator in tests requires constructor seams. Acceptable for the preview; revisit if modules multiply.

### ADR-2: Jetpack Compose for app UI, classic Views for overlays

**Decision:** `MainActivity`/onboarding/settings use Compose + Material 3. The HUD and ink overlay are custom Android `View`s drawn with `Canvas` and added directly to `WindowManager` (`TYPE_APPLICATION_OVERLAY`).

**Why:** `ComposeView` inside a `WindowManager` overlay needs manual setup of `ViewTreeLifecycleOwner`, `SavedStateRegistryOwner`, and `ViewModelStoreOwner` or it crashes/leaks; overlay lifetime is tied to a service, not an Activity. Classic views are lightweight, predictable, and easy to make click-through (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`, alpha ≤ 0.8 on Android 12+ for untrusted-touch pass-through).

**Trade-offs:** two UI toolkits; overlay styling can drift from Compose theme; no Compose previews for HUD/ink. Accepted for reliability under a foreground service.

### ADR-3: Raw WebSocket (`BidiGenerateContent`) instead of WebRTC

**Decision:** connect with OkHttp's `WebSocket` to the v1beta `BidiGenerateContent` endpoint and speak raw JSON + base64 PCM/JPEG.

**Why:** `gemini-4-live` exposes `BidiGenerateContent` over WebSocket only; adding a WebRTC stack would pull in native libraries, permissions, and significant APK size for no protocol benefit. OkHttp is already a small, well-understood dependency. Audio comes in fixed 100 ms PCM chunks, and the server does VAD/barge-in via `interrupted`.

**Trade-offs:** no client-side acoustic echo cancellation or noise suppression from WebRTC (relying on `VOICE_COMMUNICATION` audio source and the server's VAD); barge-in depends on server `interrupted` latency; framing (20 ms slices into 100 ms sends, 10 s playback cap, queue dropping) is hand-written and unit-tested rather than delegated to a media stack.

### ADR-4: Direct user API key for the sideload MVP (ephemeral tokens for production)

**Decision:** users paste their own Gemini API key, which is stored encrypted via Android Keystore and sent directly from the device to Google in the WebSocket URL query. No backend is operated by the project.

**Why:** the project needs a zero-infrastructure, no-PC, inspectable end-to-end slice today; a token-minting backend would add accounts, hosting, and a developer server that receives user metadata — contradicting the "no developer server" property.

**Trade-offs:** a long-lived key lives on the device and is exposed to a compromised/rooted phone for its lifetime; Google explicitly recommends ephemeral tokens for client-side production use. Mitigations: Keystore AES-GCM, backup exclusions, no logging of URL/headers, URL-encoding, system-CA-only TLS, and documented guidance to use restricted keys with quota caps and revoke in AI Studio. **Non-negotiable before broader release:** mint short-lived single-use ephemeral tokens from a backend (see `docs/security/THREAT_MODEL.md` §7.3).

### ADR-5: Synchronous (`BLOCKING`) tools in the default MINIMAL thinking mode

**Decision:** default `thinkingLevel = MINIMAL`, declare tools `BLOCKING`, execute one tool at a time, and reply with one `toolResponse` per `toolCall`. For LOW/MEDIUM/HIGH, the catalog switches every declaration to `NON_BLOCKING` automatically.

**Why:** phone UI actions are sequential; waiting for each result keeps the model's picture of the screen coherent and makes side effects predictable. `gemini-4-live` rejects `BLOCKING` declarations in reasoning modes, so the catalog keys behavior off the setting.

**Trade-offs:** higher latency than concurrent tools; thinking modes need `interactionStatus == IDLE` handling and concurrent tool bookkeeping, which is not part of the MVP path.

---

## 11. Verification strategy

| Layer | What it covers | Where / command |
|---|---|---|
| **JVM unit tests (JUnit4)** | Settings validation/normalization; Live protocol build/parse (setup, audio/video/text/toolResponse, events, malformed frames); audio chunk/queue helpers; tool argument validation & result envelopes; prompt content; `SafetyPolicy` blocklist/card/Luhn/limits; UI-tree parsing/matching; ink geometry; `AgentRuntime` state/transcript behavior | `app/src/test/java/dev/skydive/android/…`, run with `./gradlew :app:testDebugUnitTest` |
| **Protocol mock server & fixtures** | Full client ↔ server handshake and tool-call loop without a real key; scripted scenarios (smoke, auth errors, interruption, tool calls, idle close) | `tools/mock_live_server.py`, `tools/fixtures/`, `docs/technical/MOCK_SERVER.md` (W15) |
| **Static analysis & build** | Lint, manifest/network-config checks, debug APK assembly, CI upload of the APK artifact | `./gradlew :app:lintDebug :app:assembleDebug`; `.github/workflows/ci.yml` (`.github` job runs tests, lint, assembleDebug) |
| **Manual on-device script** | Real Keystore, MediaProjection consent/FGS ordering, mic/AudioTrack/barge-in, Accessibility gestures/UI tree, overlays, Stop cleanup, OEM battery behavior | [`docs/quality/QA_PLAN.md`](../quality/QA_PLAN.md) §6; results go to `docs/QA_REPORT.md` when available |
| **Security review** | Assets/threats/mitigations, key handling, TLS config, backup exclusions, residual risks | [`docs/security/THREAT_MODEL.md`](../security/THREAT_MODEL.md) |

**Explicit sandbox gap:** the build environment has no KVM and no attached phone, so no emulator or physical-device session was run here. Every Android-runtime behaviour above (capture, audio routing/focus, Accessibility dispatch, overlay flags, Keystore, foreground-service ordering on API 34+) is verified only by code review and JVM tests until a human runs the QA script on a real Android 13/14+ device. That gap is a launch gate, not a footnote.

### Integration resolutions (post-build, 2026-12-17)

1. **Tool schema names — resolved by documentation note.** `AgentToolCatalog`/`AgentToolExecutor` use
   `kind/x2/y2/w/h/label`, `ms`, `query`, `distance`, `clear_existing`, `max_elements`;
   `docs/technical/AGENT_PROMPT_AND_TOOLS.md` now opens with an implementation note naming the
   shipped 13-tool catalog as authoritative.
2. **Tool-call limits — resolved.** `SafetyPolicy` enforces 24 calls/turn in strict mode (40
   relaxed); `AgentSession` wires the counter and resets it on new user speech/text; UX and agent
   docs contain matching implementation notes. There is no separate per-minute window in the MVP.
3. **Confirmation actions — accepted MVP gap.** No `ask_confirmation` tool or HUD confirm card exists;
   confirmation of irreversible actions is prompt-only, and README/FAQ/OVERVIEW state this clearly.
4. **Transcript clearing — accepted behavior.** Transcripts stay in memory for the current process
   and are cleared on the next `beginSession`; they are never persisted. Docs use that wording.
5. **Overlay hiding & protected screens — resolved.** `AgentSession` captures inside
   `OverlayController.withOverlaysHidden` (overlays INVISIBLE for 60 ms, capture/JPEG on IO under a
   mutex). With strict safety on, the frame loop skips uploads while the foreground package matches
   the `SafetyPolicy` blocklist; UI-tree reads and actions inside blocked packages are denied.
6. **Session auto-reconnect — resolved.** `AgentSession` is deliberately single-session: closure
   surfaces a clear message and the user taps Go Live again. `LiveClient` still supports resumption
   handles for a future Beta auto-reconnect.
7. **Voice/language — accepted limitation.** `LiveProtocol.buildSetup` does not send
   `speechConfig.languageCode`; prebuilt voices default to `en-US` conditioning while the model can
   still converse in other languages. Device verification of language behavior remains manual.
