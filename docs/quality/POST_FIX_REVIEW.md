# DroidDive — Post-Fix Review (W19)

## v0.1.0-alpha.2 Addendum (latest — 2026-12-17)

**Status:** alpha.2 bugfix release; current verification is recorded in
[`docs/quality/ALPHA2_RELEASE_QA.md`](ALPHA2_RELEASE_QA.md) and the top addendum of
[`docs/QA_REPORT.md`](../QA_REPORT.md). W16 review history below is preserved; the alpha.1
versionName/asset mismatch item is resolved in alpha.2 (`versionCode 2`,
`versionName 0.1.0-alpha.2-debug`). **The alpha.1 sections below are historical.**

### Final alpha.2 evidence (frozen source)

- **Tests:** 257/257 pass, 0 failures/errors/skipped across **13 suites** (fresh
  `:app:testDebugUnitTest --rerun-tasks --no-daemon -Dorg.gradle.jvmargs=-Xmx2g --max-workers=2`,
  W19 run `2026-12-17T05:45:18Z–05:45:20Z`; new `EchoGuardTest` 20, `CaptureGeometryTest` 31,
  `TapSnapperTest` 21; `LiveProtocolTest` 29).
- **Lint:** **0 errors / 70 warnings / 4 hints** (`lint-results-debug.xml`, 74 issues; `UseRequiresApi`
  4, `InlinedApi` 2, `UnusedAttribute` 1 on `canTakeScreenshot`, etc.).
- **APK/dist:** `app-debug.apk` = **14,594,306 bytes**, SHA-256
  **`a4b55a1ba17b69aec1917ac115ced59cf4dc2445d5e45c9df4d49ba209e616a7`**; canonical lead clean build
  + W19 assemble kept the same hash; `dist/` contains only alpha.2 versioned + generic APKs and
  `SHA256SUMS` (verified); `apksigner` passes v2 with debug cert SHA-256
  `8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0` (same cert as alpha.1 release).
- **Mock Live server:** 8/8 PASS.
- **CI/emulator:** alpha.2 GitHub Actions run `49986972140` at commit `9480854` **passed both
  jobs** — build job (257 tests, lint, assembleDebug, APK artifact) and API 35 emulator smoke
  (launch/first-run UI only: cold launch 2.53 s, 0 `FATAL EXCEPTION`, relaunch 1.86 s; evidence
  `docs/evidence/alpha2/`). Alpha.1 run `49974988011`/`1ef30d2` evidence remains archived in
  `docs/QA_REPORT.md`. Physical-device/live-key verification for alpha.2 remains pending; PM-4
  gate (`docs/quality/ALPHA2_SECURITY_GATE.md`) is GO-WITH-CAVEATS for sideload alpha.2 only.

### W27 audit (HUD flicker / echo / tap accuracy) status

| Finding | Status | Evidence (current source) |
|---|---|---|
| P1 `AudioOutput` overflow overstates playback deadline | **Fixed** | `AudioOutput.kt:167-181` subtracts dropped duration before extending deadline; resets on interrupt/stop/fail (`187-206`, `333-347`) |
| P1 `ScreenCaptureManager` defaults 1024/60 + no rotation resize | **Fixed (static; device pending)** | `ScreenCaptureManager.kt:579-584` 1280/70; `ensureCurrentGeometry()` `291-343` recreates/resize VirtualDisplay+ImageReader; no direct JVM test |
| P2 interrupt UI mismatch (SPEAKING while gate inactive) | **Fixed** | `AgentSession.kt:685-693` (drained `IN_PROGRESS` → `THINKING`); `510-537` phase handling |
| P2 prompt omissions | **Mostly fixed** | `SystemPrompt.kt:20-29,44-46` full-display/system bars, HUD fallback warning, tap/long-press/method; still **468 words** vs ≤420 design target (test cap 480) |
| P2 long-press 24 dp / clamp / ripples before success | **Partial** | tap `137-138` & long-press `184-185` move ripple after `outcome.ok`; **`tapText` still ripples before success** (`AndroidScreenController.kt:567-569`); long-press uses `LONG_PRESS_TOLERANCE_DP=24f` (`882`) while prompt/tool text says 28dp; `snapTolerancePx` clamps `24..96 px` (`705-717`) |
| P2 screenshot error codes unclassified | **Open (residual)** | `WindowOutcome.Failure(errorCode)` (`AccessibilityWindowCapturer.kt:829`), `onFailure` (`520-524`); never classified; all failures get one 5 s cooldown (`AgentSession.kt:783`) |
| P2 >6 windows selection may drop active/focused system UI | **Open (residual)** | `AccessibilityWindowCapturer.kt:422-436` still `ime + apps + system`, `take(6)` |
| P2 day-1 display bounds snapshot not rechecked mid-batch | **Open (residual)** | `AccessibilityWindowCapturer.kt:126` read once before batch; no re-read before compositing (`172-211`) |
| P2 test gaps (capturer, AgentSession wiring, overlay hide, fallback rotation, AudioOutput overflow) | **Open (residual)** | 257 tests are pure helpers/state; Android-dependent paths only static/device-verify |
| W27 dead `frameRequested` | **Fixed (removed)** | 0 occurrences in `app/src/main`; loop scheduling via `lastFrameSentAt`/`retryAt` (`AgentSession.kt:709-758`); `docs/architecture/OVERVIEW.md:202,308,314` still stale |
| W27 `NewApi` lint on capturer | **Fixed** | Lint 0 errors; 4 `UseRequiresApi` warnings remain on `@TargetApi` helpers |

### Late security-gate hardening (after W27/PM-4 review)

- **Blocked-package app windows excluded from composited frames:** `AccessibilityWindowCapturer`
  constructor takes `isBlockedPackage: (String?) -> Boolean = { false }` (`61`); `snapshotWindows`
  skips `TYPE_APPLICATION` windows whose root package matches (`337-343`, helper `410-420`);
  `AgentSession` wires `strictSafety && pkg != null && safetyPolicy.isBlockedPackage(pkg)`
  (`AgentSession.kt:160-166`). This closes the split-screen blocked-pane exposure noted in
  `ALPHA2_SECURITY_GATE.md`; the separate `runFrameLoop` strict-safety skip (`AgentSession.kt:722`,
  `810-816`) remains, with the null/unknown-package caveat below.
- **Accessibility disclosure updated:** `strings.xml:8` now says DroidDive “can capture the app
  window (a screenshot, on Android 14+)”; verified in final APK resources via `aapt2 dump
  resources`. `accessibility_service_config.xml:10` declares `canTakeScreenshot="true"`.

### Remaining alpha.2 / carried-over residuals (not waived by W19)

- **W27 P2s still open:** failure classification/cooldown; `>6` window selection; mid-batch
  rotation bounds; prompt length 468 >420; long-press 24dp vs prompt/tool “28dp”; tolerance clamp
  24–96px; `tapText` ripple on failure; missing JVM tests for Android-dependent capturer/session/
  audio-tracker/rotation paths; all three fixes **device-verification pending**.
- **Alpha.1 P1 carryovers unchanged:** API key still in `?key=` URL query (`LiveProtocol.kt:49`,
  `LiveClient.kt:116`); no `ask_confirmation`/code confirmation gate (`AgentTools.kt:18-34`,
  `SystemPrompt.kt:55-58`); in-flight `toolCallCancellation` not cancelling a running
  `executor.execute` (`AgentSession.kt:543-552,578-612`, execute `600`); synchronous `terminate()`
  audio/capture joins (`AgentSession.kt:835-886`, `874-876`); FGS unconditional microphone type
  (`AgentForegroundService.kt:309-315`, lint `InlinedApi:312`, manifest text-only comment `22`).
- **Alpha.1 P2 carryovers:** loopback cleartext whitelist in main `network_security_config.xml:10-16`;
  frame-loop skip fails open for null cached `foregroundPackage` (`AgentSession.kt:810-816`) and a
  window whose root package is unknown isn't caught by the new capturer filter; no audio focus;
  reserved permissions (`ACCESS_NETWORK_STATE`, `MODIFY_AUDIO_SETTINGS`, `WAKE_LOCK`) lead-accepted
  low-risk; debug-only `PreviewActivity`; release build/signing not inspected.
- **Alpha.2 new behavior caveats:** voice barge-in is intentionally disabled (manual mic/Interrupt
  button only, 250 ms tail; 450 ms echo tail, AEC/NS vendor-dependent, gated silence may bill input
  audio tokens); fallback (<API 34/stale capability) includes HUD in MediaProjection frames and
  hides ink 40 ms only when visible; window capture requires API 34+ and a fresh Accessibility
  binding after update (user toggle off/on).
- **Docs follow-up — resolved by lead after W19 pass:** `docs/architecture/OVERVIEW.md` no longer
  references removed `frameRequested` and uses actual method names (`click_node`/`long_click_node`);
  README links the alpha.2 QA addendum, cites ≈14.6 MB, and references passed alpha.2 emulator run
  `49986972140` (`docs/evidence/alpha2/`); `ALPHA2_SECURITY_GATE.md` carries a post-review hardening
  note for disclosure + blocked-pane fixes; `BUGFIX_SQUAD.md` cites the final `a4b55a1b…` APK.

All alpha.1 line references below are historical for the alpha.1 tree and superseded by this
addendum for release decisions; the alpha.2 canonical artifact is `a4b55a1b…e616a7` (14,594,306
bytes).

---

# Archive — v0.1.0-alpha.1 Post-Fix Review (historical, preserved)

Date: 2026-12-17 (post-fix update at time of alpha.1; superseded by the alpha.2 addendum above)
Reviewer: W19 — Release & Integration QA Engineer
Scope: re-check every finding in `docs/quality/STATIC_AUDIT.md` (W16) against current source after
the lead's post-audit and final fixes. Method: static source inspection with `file:line` evidence,
final local verification `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
(green: 184/184 tests across 10 suites; lint **0 errors / 61 warnings / 4 hints**), mock Live client
8/8 PASS, final APK inspection (`aapt2`, `apkanalyzer`, `apksigner`; 14,603,833 bytes, SHA-256
`056711e526883c2277dc6dda15597a3a4c371999b666de59d78c4e4bc4505e43`), and external GitHub Actions
CI runs `49971419513` at commit `7111b21` (build job) and `49974988011` at commit `1ef30d2`
(build job + API 35 emulator smoke job, both green). **Emulator coverage is launch/UI/onboarding
only; all "fixed" results below are source/build/test/CI/emulator-smoke verified, not physical-
device verified.**

Status key: **Fixed** = defect no longer present in current source; **Partial** = main risk fixed
but a related residual remains; **Open** = defect still present; **Accepted residual (alpha)** =
still open but explicitly disclosed/limited for the debug preview (waiver still needed before a
broader release if it violates QA exit criteria).

## 1. Lead-listed post-audit fixes — verified

| Fix claimed by lead | Verified? | Evidence |
|---|---|---|
| `getUiTree()` safety check | **Yes — Fixed** | `control/AndroidScreenController.kt:440-467`: resolves package from fresh root/current package (`446-451`), calls `actionDenied(pkg, "getUiTree")` before `UiTree.collect` (`452-457`), recycles the root on denial (`455`), only then collects/returns nodes (`458-466`). The old bypass is closed. |
| Fail-closed unknown package | **Yes — Fixed at controller layer** | `control/AndroidScreenController.kt:587-596`: in strict mode, `packageName.isNullOrBlank()` returns a failure result before `SafetyPolicy.checkAction`; applied to `tap` (`89`), `long_press` (`115`), `swipe` (`150`), `scroll` (`189`), `typeText` (`259`), `press_key` (`346`), `getUiTree` (`452`), `tapText` (`475`). `currentPackage()` (`579-584`) uses `service.foregroundPackage ?: service.rootPackage()`. Residual nuance: `SafetyPolicy.checkAction` itself still allows null/blank (`SafetyPolicy.kt:37-39,65-73`); protection lives in the controller; `foregroundPackage` is event-driven (`AgentAccessibilityService.kt:44,69-87`) rather than atomically re-read for every gesture (see §3). |
| `withOverlaysHidden` runs capture on IO with mutex | **Yes — Fixed** | `overlay/OverlayController.kt:85` declares `captureGate = Mutex()`; `296-350` locks it (`311`), hides views + waits settle on Main (`314-330`), runs `block()` inside `withContext(Dispatchers.IO)` (`332`), and restores only what it hid on `NonCancellable + Dispatchers.Main.immediate` (`334-347`). Main-thread JPEG encoding removed. |
| `failStart` uses `AgentRuntime.endSession` | **Yes — Fixed** | `service/AgentForegroundService.kt:425-451`: stops session/overlay, sanitizes message, then calls `AgentRuntime.endSession(safeMessage)` at `449` after teardown (comment at `445-446` explains ordering). `onSessionEnded` also calls `AgentRuntime.endSession(message)` at `417` when an error is present. Stale screenSharing/captions/active tool from a torn-down session are cleared. |
| `onTaskRemoved` stops session | **Yes — Fixed** | `service/AgentForegroundService.kt:124-136`: if `agentSession != null`, calls `stopSessionFromUser()` (`351-383`) which stops the session with a 2 s safety fallback (`365-382`); otherwise stops a non-foreground service (`132-134`). |
| `buildSetup` wraps tools correctly | **Yes — Fixed** | `protocol/LiveProtocol.kt:119-121` emits `tools` via `normalizeTools(tools)` (`330-340`): raw declarations are wrapped in a single `{"functionDeclarations":[...]}`; already-wrapped `Tool` objects are passed through. Tests added/updated: `LiveProtocolTest.kt:183-206` (raw declarations wrapped; wrapped input unchanged); 28/28 `LiveProtocolTest` and 13/13 `ProtocolFixtureTest` PASS. |
| Test bug fixes | **Yes — verified by execution** | W19 fresh `:app:testDebugUnitTest --rerun-tasks --console=plain`: `BUILD SUCCESSFUL in 47s`, 27/27 tasks executed, 184/184 tests PASS across 10 suites; final combined `testDebugUnitTest :lintDebug :assembleDebug` run green with same 184/184 tests. See `docs/QA_REPORT.md` §1.2. |
| Lint error fixed (`AudioInput.createRecord`) | **Yes — Fixed** | `audio/AudioInput.kt:224-227` now has `@SuppressLint("MissingPermission")` on `createRecord()` (matching `start()` at line 58); current `lint-results-debug.xml` has **0 errors**, 61 warnings, 4 hints (65 total). |
| Blocked-foreground screen frames skipped (added protection) | **Yes — Added** | `service/AgentSession.kt:494-544`: `runFrameLoop()` checks `settings.strictSafety && isBlockedForegroundApp()` at `503-509` and delays/continues before `captureFrame()` (`511-513`) and upload; `isBlockedForegroundApp()` (`538-544`) checks `AgentAccessibilityService.instance()?.foregroundPackage` against `safetyPolicy.isBlockedPackage(pkg)`. Blocked actions and UI-tree reads were already denied; blocked banking/payment/password/system-settings frames are now not uploaded while Strict safety is on and the foreground package matches the blocklist. |
| Final APK + dist checksums | **Yes — Verified** | Final `app-debug.apk` = 14,603,833 bytes, SHA-256 `056711e526883c2277dc6dda15597a3a4c371999b666de59d78c4e4bc4505e43`; both `dist/` copies match; `dist/SHA256SUMS` verifies; `apksigner verify` v2 cert `8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0`. |
| CI build job + emulator smoke | **Yes — external evidence** | GitHub Actions run `49974988011` at commit `1ef30d2`: build job (184 tests, lint, assembleDebug, artifact) and API 35 emulator smoke job both succeeded — cold launch 1.67 s, clean home screenshot, 0 `FATAL EXCEPTION`, permissions granted via adb, relaunch 1.72 s, onboarding 1→3 of 5 ready (`docs/evidence/emulator-2026-12-17/`). Live capture/audio/cloud loop still unverified. CI artifact is runner-debug-signed and not the release asset. |

Additional fix verified in current source (not in the lead's post-audit list): **ScreenCaptureManager
start/stop race** — `capture/ScreenCaptureManager.kt:89-97` starts a generation token, `151-171`
re-checks `stopped`/`isRunning`/`generation` under lock before committing, and `releaseResources()`
(`362-382`) increments generation and clears state.

## 2. Full W16 findings register

| Sev | W16 finding | Status | Current evidence / residual detail |
|---|---|---|---|
| P0 | `getUiTree()` returned full tree/text from blocked banking/payment/settings surfaces | **Fixed** | `AndroidScreenController.kt:440-467`; `actionDenied` before collect; root recycled on deny. (Not unit-testable on JVM because controller depends on AccessibilityService; static review only.) |
| Added protection | Blocked banking/payment/password/system-settings screens could still have frames uploaded while user handles them | **Fixed (added after W16)** | `AgentSession.kt:494-544`: `runFrameLoop()` skips capture/upload when `settings.strictSafety && isBlockedForegroundApp()` (`503-509`); helper (`538-544`) checks cached `AgentAccessibilityService.instance()?.foregroundPackage` via `safetyPolicy.isBlockedPackage`. Actions and UI-tree reads were already denied; now frames from a blocked foreground app are also not uploaded while Strict safety is on. Residual nuance: check relies on non-null tracked foreground package; null/unknown package returns false here, though actions/UI tree fail closed in controller. |
| P1 | Safety checks fail open for null/blank foreground package; stale `foregroundPackage` | **Fixed (controller-level)** | Strict null/blank denial `AndroidScreenController.kt:587-596`; `getUiTree` reads fresh root package (`446-451`). Residual: other actions rely on cached `foregroundPackage` updated on window events (`AgentAccessibilityService.kt:69-87`), so a fast app switch between event and gesture remains a theoretical race; `SafetyPolicy.kt:65-73` itself does not fail closed. |
| P1 | FGS always includes `FOREGROUND_SERVICE_TYPE_MICROPHONE`, even if `RECORD_AUDIO` denied | **Open (residual)** | `AgentForegroundService.kt:309-315` still unconditionally ORs `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or FOREGROUND_SERVICE_TYPE_MICROPHONE` for API >= Q. Start failure is caught (`295-299`) and becomes an error, so no crash escapes, but there is no text-only degradation: UI requires mic (`DroidDiveApp.kt:102,187-197`) and `handleSetupComplete` ends session if mic fails to start (`AgentSession.kt:291-308`). Manifest comment `AndroidManifest.xml:22` claims text-only degradation — inaccurate. Lint also warns `InlinedApi` at line 312 (constant requires API 30, guard is API 29). |
| P1 | `failStart()` left `screenSharing`, captions, active tool stale | **Fixed** | `AgentForegroundService.kt:425-451`; `AgentRuntime.endSession(safeMessage)` at `449` after session/overlay teardown. |
| P1 | API key embedded in WebSocket URL query (`?key=`) | **Open (residual)** | `protocol/LiveProtocol.kt:41-50` still computes `"$baseUrl?key=$encoded"`; `protocol/LiveClient.kt:102-120` builds `Request.Builder().url(url).build()` with no `x-goog-api-key` header. Tests assert the current query form (`LiveProtocolTest.kt:39-49`; `LiveClientIntegrationTest.kt:130`). Key can leak via proxy logs/URL crash metadata; QA PT-15 expects header/URL-free key. |
| P1 | `withOverlaysHidden` encoded JPEG on main thread | **Fixed** | `overlay/OverlayController.kt:85,310-350` (mutex + Main hide/restore + IO block). |
| P1 | `toolCallCancellation` only dropped response; in-flight tool still executed | **Open (residual)** | `service/AgentSession.kt:401-409` adds ids to `cancelledIds` and clears `activeTool` UI, but `processToolBatch` (`436-470`) only checks `cancelledIds` before (`441`) and after (`469`) `executor.execute(call)` (`458`). There is no per-call `Job`/token cancellation, so a gesture already running can complete after server cancellation; only its response is suppressed (`469`). |
| P1 | No `ask_confirmation` tool / client-side confirmation gate; prompt weakens secrets rule | **Open — accepted residual (alpha), documented** | `agent/AgentTools.kt:18-34` still declares 13 tools (no `ask_confirmation`); `agent/SystemPrompt.kt:40-42` still says "unless the user explicitly asks for that content"; `44-47` relies on prompt-only confirmation. README (`README.md:107,124`), USER_GUIDE (`docs/USER_GUIDE.md:133,147`), and `docs/security/SAFETY_RULES.md` openly say there is no confirm card and warn users to do sends/deletes/payments/calls/installs themselves. This is a known alpha limitation; it remains a P1 against W16 and should be fixed or explicitly waived before a broader release. |
| P1 | `terminate()` ran synchronously on caller thread (main/OkHttp) joining audio threads | **Open (residual)** | `service/AgentSession.kt:563-607`: `terminate()` snapshots components then calls `audioInput?.stop()` (`595`), `audioOutput?.stop()` (`596`), `captureManager?.stop()` (`597`), `liveClient?.close()` (`598`) synchronously on the caller thread. `AudioInput.stop()` (`AudioInput.kt:130-160`) joins reader up to 500 ms and waits up to 250 ms on emit barrier. Called from main via service stop (`AgentForegroundService.kt:351-363`) and from OkHttp reader via `finish()` (`AgentSession.kt:558-561, 264-275`). Main-thread stall/ANR risk remains. |
| P2 | `ScreenCaptureManager.stop()` racing in-progress `start()` | **Fixed** | `ScreenCaptureManager.kt:89-97, 151-171, 362-382` (generation token + stopped flag + lock re-check). |
| P2 | No `onCapturedContentResize`; rotation/resize leaves old capture size | **Open (residual)** | No resize callback in `ScreenCaptureManager.kt` (callback at `122-135` only overrides `onStop`). Virtual display/ImageReader keep initial width/height after rotation. |
| P2 | Screen capture started before WebSocket connect/setupComplete | **Open — documented deviation** | `AgentSession.kt:162-206`: `capture.start()` at `171` and `audioOutput.start()` precede `client.connect(setup)` at `204`. Frames/audio are not transmitted until setupComplete (`279-320` gates mic/frame loop), so no frames hit the wire before setup, but capture/mic resources are active earlier than QA_PLAN §3.1 wording. |
| P2 | Clipboard fallback writes model-controlled text and never clears clipboard | **Open (residual)** | `AndroidScreenController.kt:287-301` copies text when `setText` fails; `copyToClipboard` (`688-703`) calls `setPrimaryClip` with no `clearPrimaryClip` in `finally`. Text can remain in the clipboard after the action. |
| P2 | No `AudioManager` audio-focus request/abandon or focus-loss handling | **Open (residual)** | `audio/AudioOutput.kt:294-317` sets `USAGE_ASSISTANCE_ACCESSIBILITY` and builds `AudioTrack`; no `AudioManager` focus calls. `MODIFY_AUDIO_SETTINGS` is declared (`AndroidManifest.xml:10`) and kept by lead decision as a reserved permission for planned audio routing/focus hardening (low-risk residual, not a blocker). |
| P2 | UiTree uses `Resources.getSystem().displayMetrics`; `interactiveOnly=false` drops unlabeled interactive nodes | **Open (residual)** | `control/UiTree.kt:133-141` reads system display metrics (cutout/rotation mismatch possible); `211` filters `hasLabel || (interactiveOnly && isInteractive)`. |
| P2 | `OverlayController.runOnMain` blocks callers up to 2 s | **Open (residual)** | `overlay/OverlayController.kt:742-767`: cross-thread callers post to main and `latch.await(MAX_MAIN_WAIT_MS=2000ms)` (`77`). Slow main thread can stall OkHttp callbacks/tool updates. |
| P2 | `store.saveApiKey()` could crash Save callback; Keystore reads on main | **Partial** | Crash guard added: `ui/DroidDiveApp.kt:265-273` wraps `saveApiKey` in try/catch and sets guidance. Residual: `refreshPermissions()` calls `store.hasApiKey()` (`73-84`) invoked from `LaunchedEffect` on main (`98-99`) and resume observer — Keystore decrypt still on main. |
| P2 | Release network config permits cleartext to loopback/emulator host | **Open (residual)** | `res/xml/network_security_config.xml:10-16` (main source set, shared with release) allows cleartext to `localhost`, `127.0.0.1`, `10.0.2.2`; manifest references it at `AndroidManifest.xml:64`. Base config is TLS-only/system CAs (`4-8`), and `usesCleartextTraffic=false` (`68`), but QA_PLAN expects loopback allowance moved to a debug-only manifest/resource. |
| P2 | No `onTaskRemoved` cleanup | **Fixed** | `AgentForegroundService.kt:124-136`. |
| P2 | Strict tool-call limit 24 vs spec body 20 | **Open (documentation residual)** | Code: `SafetyPolicy.kt:98,160-163` STRICT 24 / RELAXED 40; tests `SafetyPolicyTest.kt:299-311`. UI copy/README/USER_GUIDE/`SAFETY_RULES.md` say 24. `docs/technical/AGENT_PROMPT_AND_TOOLS.md:3-11` implementation note says 24, but body line 295 still says "max 20 tool calls per user turn". Choose one number across spec/body and code. |

## 3. Remaining risks and why they are (or are not) acceptable

### Open P1s — not waived by W19; require fix or explicit release-lead/PM-4 waiver

1. **API key in WebSocket query string** (`LiveProtocol.kt:41-50`, `LiveClient.kt:102-120`) — This is
   a one-subsystem fix (send `x-goog-api-key` header on `Request.Builder`, keep URL key-free, update
   endpoint tests and mock/integration tests) and directly reduces credential leakage via proxy
   logs/URLs. Recommended before public distribution. Why not fixed here: W04/lead-owned protocol
   files; W19 must not edit production Kotlin.
2. **In-flight tool cancellation not wired** (`AgentSession.kt:401-409,436-470`) — Server
   `toolCallCancellation` only suppresses the response; an already-dispatched gesture can finish.
   This is a safety/control gap (QA TL-07 / PT-10). Why not fixed here: orchestrator-owned; needs a
   per-call Job/token and cancellation checks in `AndroidScreenController`.
3. **No code-enforced confirmation gate** (`AgentTools.kt:18-34`, `SystemPrompt.kt:40-47`) — Model
   is only instructed to ask before high-impact actions. Documented clearly as a known limitation
   in README/USER_GUIDE/SAFETY_RULES; acceptable only for a hacker/preview alpha where users are
   warned to do sends/deletes/payments/calls/installs themselves. Not acceptable as a silent
   production control; HUD-confirmed `ask_confirmation` remains the planned fix.
4. **Blocking `terminate()`** (`AgentSession.kt:563-607`) — Stop from HUD/notification can block
   main up to ~1 s while audio threads join; could cause visible jank/ANR edge cases. Offloading
   joins to `Dispatchers.IO` is the planned fix. Not device-tested, so actual impact is unmeasured.
5. **Unconditional microphone FGS type** (`AgentForegroundService.kt:309-315`) — Normal UI requires
   mic permission and catches `SecurityException`, so practical crash likelihood is low; however it
   breaks the advertised text-only degradation and carries an API 29/30 `InlinedApi` warning
   (`FOREGROUND_SERVICE_TYPE_MICROPHONE` is API 30; current guard is Q/29). Fix: add MICROPHONE
   only when `RECORD_AUDIO` is granted (and guard API 30+ constant), or remove "text-only"
   claim/implement text-only mode.

**Added protection (no longer an open gap):** blocked banking/payment/password/system-settings
surfaces are now denied for actions and UI-tree reads **and** skipped for screen-frame uploads:
`AgentSession.kt:494-544` checks `settings.strictSafety && isBlockedForegroundApp()` before
`captureFrame()`/upload (`503-509`), with `isBlockedForegroundApp()` testing the tracked
`foregroundPackage` against `safetyPolicy.isBlockedPackage` (`538-544`). Caveat: the frame-skip
check uses the cached foreground package and only runs when Strict safety is on (null/unknown
package is not skipped by this loop, while controller actions/UI tree still fail closed).

### Accepted residual P2/P3s for the debug preview (documented, low immediate impact)

- **Capture starts before setupComplete** (`AgentSession.kt:162-206`) — no frames/audio are sent
  before setup (`279-320` gates streams), so privacy/wire behavior is acceptable; only resource
  lifetime differs from QA plan wording. Revisit if setup failure cleanup is hardened.
- **Clipboard not cleared** (`AndroidScreenController.kt:688-703`) — only used as fallback when
  Accessibility `ACTION_SET_TEXT` fails; leaves typed text on clipboard. Low frequency, but a
  leftover text privacy risk.
- **No audio focus handling** (`AudioOutput.kt:294-317`) — playback works via dedicated AudioTrack;
  other media apps may mix/continue instead of pausing. Usability issue, not safety-critical.
- **UiTree metrics/interactiveOnly** (`UiTree.kt:133-141,211`) — bounds mismatch on rotation/cutout
  and missed unlabeled clickable nodes degrade tool accuracy, not safety; blocklist/password checks
  still apply.
- **runOnMain 2 s latch** (`OverlayController.kt:742-767`) — only a risk if the main thread stalls;
  no device evidence yet. UI ordering is currently simpler to keep deterministic.
- **Main-thread Keystore reads** (`DroidDiveApp.kt:73-84,98-99`) — small prefs/Keystore decrypt on
  resume; potential jank, not a crash. Crash on save is fixed (`265-273`).
- **Loopback cleartext exception** (`network_security_config.xml:10-16`) — only `localhost`,
  `127.0.0.1`, `10.0.2.2`; production endpoint is still `wss://` to Google with system-CA-only
  base config. Move to debug-only resource before release to satisfy "TLS-only release config".
- **No resize handling** (`ScreenCaptureManager.kt`) — rotation/resize may stretch/leave stale
  frame dimensions; orientation changes during live use degrade vision, no crash observed in static
  review.
- **Tool-call limit doc drift** (24 vs 20 in `AGENT_PROMPT_AND_TOOLS.md:295`) — implementation/tests/UI
  agree on 24; fix the stale spec sentence.
- **Stale `foregroundPackage` race** — event-driven tracking is updated on window-state/windows
  changes (`AgentAccessibilityService.kt:69-87`), and `getUiTree` re-reads root package; other
  actions read cached property. Fast app-switch race remains theoretical; manual QA TL-09/SAF-03
  should probe it.
- **Reserved permissions (lead-accepted, not a blocker)** — `ACCESS_NETWORK_STATE`,
  `MODIFY_AUDIO_SETTINGS`, `WAKE_LOCK` are declared with no current code usage. Lead decision
  (2026-12-17) is to **keep** them for planned network-state UI, audio routing/focus hardening, and
  wake-lock hardening; document as low-risk residuals and revisit before a broader release.
- **Debug-only component** — `androidx.compose.ui.tooling.PreviewActivity` is exported in the
  debug APK only (from `debugImplementation` ui-tooling); release build not inspected.
- **Test fake key / CI gap** — `LiveClientIntegrationTest.kt:354` `TEST_KEY` was renamed to
  `test-api-key-not-real-1234567890` (non-secret fake); full-key regex scan is clean. Short
  `AIzaTestKey_…` fakes remain in `LiveProtocolTest.kt` as documented non-secret test strings and
  do not match the 35-char real-key shape. CI build job and API 35 emulator smoke job passed (run
  `49974988011`, commit `1ef30d2`); CI still has no dedicated `secrets-scan` job (advisory, not a
  blocker). CI's runner-signed APK differs from the local release asset hash.

## 4. Action list for the lead (ordered)

1. **Move API key to `x-goog-api-key` header** (`LiveProtocol.kt`, `LiveClient.kt`,
   `LiveProtocolTest.kt`, `LiveClientIntegrationTest.kt`) and verify no URL query key remains.
2. **Wire real tool-call cancellation** in `AgentSession`/`AgentToolExecutor`/controller so
   `toolCallCancellation` aborts an in-flight tool (QA PT-10/TL-07).
3. **Make `terminate()` non-blocking** by moving audio/capture joins/releases to
   `Dispatchers.IO`.
4. **FGS type selection**: include MICROPHONE only when `RECORD_AUDIO` is granted (and guard the
   API 30 constant); either implement text-only mode or remove the manifest comment claiming it.
5. **Confirmation gate (optional for alpha, required for broader release):** add
   HUD-confirmed `ask_confirmation` / executor approval gate or keep the documented alpha
   limitation with explicit release-lead/PM-4 waiver.
6. **Hygiene before broader release**: move loopback cleartext config to debug-only; align APK
   `versionName` with `v0.1.0-alpha.1`; reconcile 20 vs 24 tool limit doc; consider CI
   `secrets-scan` job; revisit reserved permissions only if they remain unused at release.
7. **Run `docs/QA_REPORT.md` §6 on a real device** (Android 14+ primary, Android 13/8 if possible)
   with a real test Gemini key before calling the build device-verified. The CI emulator smoke
   test has passed (run `49974988011`, launch/onboarding only).
8. **Build/inspect release APK** when release signing is wired: confirm `debuggable=false`, no
   `PreviewActivity`, no test classes, no `AIza` full-key pattern, v2/v3 signature, and publish
   SHA-256 in `dist/SHA256SUMS` and `docs/RELEASE_NOTES.md`.

## 5. Verification status caveat

All line numbers reference the final repository state inspected on 2026-12-17 after the final fixes
(lint annotation, blocked-frame skip) and before this documentation update. W19's initial pass wrote
only `tools/make_release.sh`, `dist/*`, `docs/QA_REPORT.md`, `docs/quality/POST_FIX_REVIEW.md`, and
`docs/RELEASE_NOTES.md`; it did not edit production Kotlin, resources, or Gradle build files. This
follow-up updated only `docs/QA_REPORT.md`, `docs/quality/POST_FIX_REVIEW.md`, and
`docs/RELEASE_NOTES.md`, then the lead added emulator evidence and updated the final CI/emulator
references. Final local build/test/lint/APK findings plus external CI build + API 35 emulator
smoke evidence (run `49974988011`) are verified; physical-device runtime behavior remains
explicitly **unverified** (no KVM/device in sandbox).
