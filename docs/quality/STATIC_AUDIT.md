# DroidDive — Static QA Audit (W16)

Date: 2026-12-17 · Scope: `app/src/main/**` + manifest at audit time (AgentRuntime, data, protocol,
audio, capture, control, agent, service, overlay, UI/theme). Method: manual inspection against
CHARTER, WORKSTREAMS, ANDROID_PLATFORM_SPEC, AGENT_PROMPT_AND_TOOLS and QA_PLAN. No Gradle/device
execution (lead runs tests).

## Prioritized findings

| Sev | File:line | Issue | Concrete fix | Owner |
|---|---|---|---|---|
| P0 | `control/AndroidScreenController.kt:440-462` | `getUiTree()` never calls `SafetyPolicy`; returns full UI tree/text of banking/payment/system-settings apps. Spec §5 requires `BLOCKED_SURFACE` for read/action tools. | Compute `pkg` before collecting; call `actionDenied(pkg, "getUiTree")` and fail closed before `UiTree.collect`. | W08 |
| P1 | `control/AndroidScreenController.kt:581-592` + `control/SafetyPolicy.kt:37-39` | Safety checks fail open when foreground package is null/blank (`Allow`); stale `foregroundPackage` or missing root bypasses blocklist. | Deny/null-fail when package unknown in strict mode; derive package from active window immediately before each action. | W08/W07/W13 |
| P1 | `service/AgentForegroundService.kt:279-285` | `startForeground()` always includes `FOREGROUND_SERVICE_TYPE_MICROPHONE`, even if `RECORD_AUDIO` denied; API 34+ throws `SecurityException`, breaking advertised text-only degradation. | Add microphone type only when `RECORD_AUDIO` granted; otherwise `MEDIA_PROJECTION` only and skip `AudioInput`. | W20/W14 |
| P1 | `service/AgentForegroundService.kt:300-319,395-417` | `failStart()` uses `AgentRuntime.setError`, leaving `screenSharing=true`, captions/transcripts and active tool from a torn-down prior session; teardown doesn't reset runtime either. | Call `AgentRuntime.endSession(message)` (or reset) on teardown/failStart so screenSharing/captions/phase are consistent. | W20 |
| P1 | `protocol/LiveProtocol.kt:45-49` + `protocol/LiveClient.kt:100-118` | API key is embedded in the WebSocket URL query (`?key=`), leaking via proxies/logs/crash reports; violates QA PT-15 expectations. | Send `x-goog-api-key` header on `Request.Builder`; keep URL key-free. | W04 |
| P1 | `overlay/OverlayController.kt:304-339` + `service/AgentSession.kt:503-505` | `withOverlaysHidden` runs `block()` on `Dispatchers.Main.immediate`; `AgentSession` passes `capture.captureFrame()` (row-stride copy, scaling, JPEG `compress`) so encoding runs on main thread each frame. | Hide/wait/restore on Main; run `block()` on caller/IO dispatcher. | W09/W14 |
| P1 | `service/AgentSession.kt:400-409,435-470` | `toolCallCancellation` only records ids; an in-flight `executor.execute(call)` is not cancelled, so a gesture still executes after cancellation (only response dropped). | Track per-call Job/token; check cancellation inside `ScreenController` before dispatch and cancel active call; suppress response. | W14 |
| P1 | `agent/AgentTools.kt:17-35` + `agent/AgentToolExecutor.kt` + `agent/SystemPrompt.kt:40-47` | No `ask_confirmation` tool or client-side confirmation gate for irreversible actions; prompt weakens secrets rule (“unless the user explicitly asks”) and diverges from AGENT_PROMPT_AND_TOOLS. | Add `ask_confirmation` with HUD confirm/cancel (60 s timeout) + executor approval gate; align prompt/safety text. | W12 |
| P1 | `service/AgentSession.kt:547-591` | `terminate()` runs on caller thread (main on Stop, OkHttp reader on close/failure) and synchronously joins audio threads (up to ~1 s) plus capture stop. Main-thread block per stop. | Offload joins/releases to `Dispatchers.IO`; keep only flags/overlay hide on Main. | W14 |
| P2 | `capture/ScreenCaptureManager.kt:89-95,273-275,362-383` | `stop()` racing in-progress `start()` can be lost: `stop()` sets `isRunning=false`, then `start()` commits because it only checks local `stopped`. | Add start-generation/cancel token set by `stop()`; re-check under final lock before commit. | W06 |
| P2 | `capture/ScreenCaptureManager.kt:121-129` | No `onCapturedContentResize`; rotation/resize leaves virtual display/reader at old size (spec §1). | Override callback: new `ImageReader`/surface, `resize`/`setSurface`, release old reader. | W06 |
| P2 | `service/AgentSession.kt:161-203` | Screen capture starts before WebSocket connect/setupComplete; frames are gated, but QA §3.1 says no capture before setupComplete. | Start capture in `handleSetupComplete()` with mic/frame loop or document deviation. | W14 |
| P2 | `control/AndroidScreenController.kt:286-305,676-691` | Clipboard fallback writes model-controlled text and never clears clipboard (privacy residue; spec says clear). | Clear clipboard in `finally` after paste. | W08 |
| P2 | `audio/AudioOutput.kt:294-317` | No `AudioManager` audio-focus request/abandon or focus-loss handling (spec §4); usage is `ASSISTANCE_ACCESSIBILITY` vs `USAGE_ASSISTANT`. | Request `AUDIOFOCUS_GAIN_TRANSIENT` + listener, handle loss, abandon on stop. | W05 |
| P2 | `control/UiTree.kt:135-141,208-210` | Screen size from `Resources.getSystem().displayMetrics` can mismatch actual display/cutout/rotation. `interactiveOnly=false` drops unlabeled interactive nodes (`hasLabel || (interactiveOnly && isInteractive)`). | Pass real display bounds into `collect`; include interactive nodes regardless of `interactiveOnly`. | W07 |
| P2 | `overlay/OverlayController.kt:738-757` | `runOnMain` blocks callers (OkHttp reader via `publish()`, IO via `addInk`) on a 2 s latch; slow main stalls WebSocket callbacks/tool actions. | Use `mainHandler.post` for render/ink updates; synchronous wait only where ordering is essential. | W09 |
| P2 | `ui/DroidDiveApp.kt:73-79,253-257` | `store.saveApiKey()` can throw `IllegalArgumentException`/`IllegalStateException` uncaught in Save callback → crash; permission refresh decrypts Keystore on main thread. | Wrap `saveApiKey` in try/catch and surface error; move store reads/hasApiKey to IO. | W10/W03 |
| P2 | `AndroidManifest.xml:64` + `res/xml/network_security_config.xml:10-15` | Release config permits cleartext to `localhost`/`127.0.0.1`/`10.0.2.2`; release QA expects TLS-only. | Move loopback domain-config to debug-only manifest/resource. | W02 |
| P2 | `service/AgentForegroundService.kt` (no `onTaskRemoved`) | Swiping task from Recents leaves FGS/session/overlay running; QA STP-02 expects cleanup. | Override `onTaskRemoved` to stop session/overlays. | W20 |
| P2 | `control/SafetyPolicy.kt:161-163` vs `AGENT_PROMPT_AND_TOOLS.md §5` | Strict limit is 24 tool calls/turn (UI says 24), spec says 20; docs/tests can diverge. | Pick one limit; update policy, UI copy, spec/tests. | W13/W12 |

## Not verified / open items

- No Gradle build/unit-test run by W16 (per rules); compile correctness by inspection only. `InkShapeTest` (W09) not audited.
- No on-device checks for FGS/MediaProjection ordering, overlay touch pass-through, Accessibility binding, Keystore or audio routes (manual QA gates, QA_PLAN §6).
- Re-check `AgentSession`/service after P0/P1 fixes.

## Verified clean

- **AgentRuntime**: `@Synchronized` `StateFlow` mutations; beginSession resets transcripts/frames/error/mic and sets CONNECTING/screenSharing/timestamp; endSession/seal/captions/reset semantics consistent; 24 JVM tests in `AgentRuntimeTest.kt`.
- **Secrets/storage**: Keystore AES-256-GCM, randomized IV, versioned payload, no plaintext logs, exception-safe decrypt; SettingsStore stores ciphertext only, deletes legacy plaintext, validates/normalizes; backup/data-extraction rules exclude `droiddive_prefs.xml`; manifest `allowBackup=false`, `usesCleartextTraffic=false`.
- **Manifest/components**: minimal permissions, Accessibility service protected by `BIND_ACCESSIBILITY_SERVICE` + intent filter, FGS `exported=false` with `mediaProjection|microphone`, `<queries>` for launcher/http(s)/settings, accessibility XML enables gestures/window content without touch exploration.
- **Protocol**: setup uses `models/gemini-4-live`, AUDIO modality, tool declarations only in setup; parser non-throwing, safe base64, response envelope preserves ids/names; `LiveClient` gates sends on open+setupComplete, idempotent close, listener exception isolation, no key logging.
- **FGS ordering**: service calls `startForeground()` before `AgentSession`; capture (`getMediaProjection`) starts after, and `MediaProjection.Callback` is registered before `createVirtualDisplay`; `START_NOT_STICKY`, generation-guarded `onEnded`, immutable PendingIntents, sanitized notification text and private lockscreen visibility.
- **Accessibility/UiTree**: null-checks roots/windows/events, bounded BFS/visits, node recycling, gesture timeout/cancellation guards, password fields refused for setText/paste/tap matching; UiTree masks password text/desc, truncates labels; pure `UiTree` functions covered by 24 JVM tests (`UiTreeTest.kt`).
- **Overlay**: ink uses `TYPE_APPLICATION_OVERLAY`, `FLAG_NOT_TOUCHABLE|FLAG_NOT_FOCUSABLE`, alpha ≤0.79/`maximumObscuringOpacityForTouch`; HUD interactive `WRAP_CONTENT`/`NOT_TOUCH_MODAL`; overlay permission checked before `addView`, add failures caught; `withOverlaysHidden` restores only what it hid; frame loop paced ≤1 FPS.
- **Audio**: AudioInput dedicated audio-priority thread, ~100 ms chunks, mute-by-discard, callback exception containment, bounded stop barrier/release; AudioOutput non-blocking bounded drop-oldest queue, generation-guarded barge-in interrupt/flush, dedicated writer thread, idempotent stop, no lock held across blocking writes.
- **UI**: MainActivity wired to DroidDiveApp/DroidDiveTheme; fresh MediaProjection consent per session with `MediaProjectionConfig` on API 34+ and prerequisite re-verification; Settings keeps API key in composition-only state, masked input, confirmed removal.
