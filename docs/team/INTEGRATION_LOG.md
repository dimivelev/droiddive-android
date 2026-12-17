# Integration Log — Skydive Android

Chronological record of orchestration decisions, cross-team reconciliations, verification evidence.

## 2026-12-17 (all times UTC)

### 03:00–03:12 — Recon & environment
- Researched OpenAI Skydive (macOS launch Dec 14, 2026), open-source alternatives (Freefall,
  Skydive-Mobile, spacedive, open-skydive), and the Gemini 4 Live API docs on ai.google.dev.
- Confirmed `gemini-4-live` is GA, **BidiGenerateContent WebSocket only**; audio in 16 kHz PCM,
  audio out 24 kHz PCM, JPEG frames <= 1 FPS, function calling + `toolCallCancellation`, 120 s
  client-inactivity timeout.
- Sandbox: Debian 13, 4 cores, 6 GB RAM, no KVM. Installed JDK 21 (`openjdk-21-jdk-headless`),
  Android SDK at `/opt/android-sdk` (platform-tools, `platforms;android-37.1`,
  `build-tools;37.0.0`) via `redirector.gvt1.com` + Android CLI.
- `dl.google.com` returns 404 from this sandbox; Gradle repositories prefer
  `maven.aliyun.com/repository/google` and `/public` mirrors with `google()`/`mavenCentral()` fallbacks.
- Minimal Compose/Gradle scaffold built successfully (`BUILD SUCCESSFUL in 3m 17s`, AGP 9.5.3,
  Kotlin 2.5.0, Gradle 9.9.4, Compose BOM 2026.12.00).

### 03:12–03:18 — Team spun up
- 1 CEO, 5 PMs and 20 workers engaged (see `docs/team/ROSTER.md`). PM/CEO docs produced under
  `docs/product`, `docs/technical`, `docs/quality`, `docs/security`.
- GitHub repo created: <https://github.com/dimivelev/skydive-android> (public, Apache-2.0).
- Rolled out file ownership and contracts in `docs/team/WORKSTREAMS.md`; lead owns shared
  contracts `control/ScreenController.kt` and `runtime/AgentRuntime.kt` plus Gradle config.

### Cross-team reconciliations & addenda
- **Overlay pass-through (Android 12+):** PM-3 flagged `LayoutParams.alpha <= 0.8` requirement for
  non-touchable overlays; addendum sent to W09 (ink window alpha 0.79 + cutout mode ALWAYS).
- **AnnotationSink wiring:** W20 passes an adapter, and W09 was asked to make `OverlayController`
  implement `AnnotationSink` directly.
- **Accessibility helper names:** W07 added `performImeEnter()` and `isFocusedNodePassword()`;
  W08 reconciles against actual W07 signatures (`tap(Float,Float)`, etc.).
- **Icons:** `material-icons-core` lacks `Mic`, `MicOff`, `Stop`; W10 replaced them with custom
  `ImageVector`s in `HomeComponents.kt`.
- **Test dependency:** lead added `mockwebserver3-junit4:5.5.1` for a real WebSocket round-trip
  integration test (`LiveClientIntegrationTest.kt`).
- **Known doc deltas to reconcile before release:** PM-2's research spec lists 14 tools incl.
  `ask_confirmation`; shipped MVP catalog is 13 tools (confirmation stays voice-driven for now).
  UX docs mention 12 tool calls/turn; `SafetyPolicy` enforces 24 (strict) / 40 (relaxed).
  README draft says MIT; repository license is Apache-2.0.

### Verification evidence so far
- Mock Live server (`tools/mock_live_server.py`) + Python smoke client
  (`/tmp/opencode/ws-venv/bin/python tools/test_mock_client.py --all`): **8/8 PASS** —
  `tool_call`, `smoke`, `interrupt`, `error_auth`, `slow`, `empty-key`, `invalid-model`,
  `missing-audio-modality`. Outputs: tool call round-trip (2 calls, 2 audio chunks, IDLE),
  interrupt event, close codes 1008/1007.
- First partial Gradle compile (with W09/W14/W18 still in progress) reported errors only for the
  not-yet-landed `overlay` package, `AgentSession`, `R.drawable.ic_stat_skydive`, and two
  UI-file issues subsequently fixed by their owners (custom icons, dropdown import).

### 03:40–04:06 — Integration, fixes, verification
- All 20 workers delivered; lead resolved compile issues: misplaced
  `AccelerateDecelerateInterpolator` import (HudOverlayView), three test-code bugs
  (`listOf(10,20,700L)` inferred `List<Long>`; wrong `execute(..., id=null)` call; deprecated
  `ByteString.encodeUtf8`), and `LiveClientIntegrationTest` caught a real protocol bug:
  `AgentToolCatalog.declarations()` was passed as raw function declarations; W04 added
  `normalizeTools()` so setup sends `tools: [{functionDeclarations: [...]}]` per the Live API.
- W16 static audit (`docs/quality/STATIC_AUDIT.md`) drove lead fixes:
  - `getUiTree()` now enforces `SafetyPolicy` (P0) and the controller fails closed in strict mode
    when it cannot determine the foreground package. Circle `w` treated as diameter per tool schema.
  - `OverlayController.withOverlaysHidden` now serializes with a mutex, hides/waits/restores on
    Main, and runs frame capture/JPEG on `Dispatchers.IO` (no main-thread encoding).
  - `AgentForegroundService.failStart` calls `AgentRuntime.endSession(error)` after teardown;
    `onTaskRemoved` ends a live session when the app is swiped from Recents.
  - `AgentSession` frame loop skips frame uploads while strict safety is on and the foreground
    package is in the `SafetyPolicy` blocklist.
  - `AudioInput.createRecord` annotated `@SuppressLint("MissingPermission")` → lint is now
    **0 errors, 61 warnings, 4 hints**.
- **JVM tests:** 10 suites, **184 tests, 184 passed, 0 failures/errors/skipped** (includes 5 real
  WebSocket round-trip tests against OkHttp MockWebServer3 and 13 fixture tests).
- **Local final build:** `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug` →
  `BUILD SUCCESSFUL`; debug APK `14,603,833` bytes, SHA-256
  `056711e526883c2277dc6dda15597a3a4c371999b666de59d78c4e4bc4505e43`, apksigner v2 verified
  (debug certificate `8de081ba…`).
- **GitHub CI:** commit `7111b21` run
  [49971419513](https://github.com/dimivelev/skydive-android/actions/runs/49971419513) —
  **success** (SDK install, 184 tests, lint, assembleDebug, artifact upload). First run failed
  because `android-actions/setup-android@v3` calls `sdkmanager tools` (removed from 2026 SDK);
  workflow now locates the runner's SDK and installs `platform-tools`, `platforms;android-37.1`,
  `build-tools;37.0.0`.
- **W19 release QA:** independent audit + `dist/` packaging + `docs/QA_REPORT.md`,
  `docs/quality/POST_FIX_REVIEW.md`, `docs/RELEASE_NOTES.md`; residual gaps documented
  (no real-device/real-key test, API key in documented `?key=` URL query, no confirm gate,
  in-flight tool cancellation, synchronous audio-stop joins, some P2 residuals).
- **Emulator smoke test (GitHub Actions, manual `workflow_dispatch`):** **PASSED** on run
  `49974988011` at commit `1ef30d2` — both build job and `instrumented-smoke` job succeeded.
  API 35 x86_64 Pixel 6 AVD: APK installed; cold launch displayed in `+1s669ms`; clean home
  screenshot (Skydive brand, Welcome card, "Ready when you are / gemini-4-live • voice Zephyr",
  "Before you go live — 1 of 5 ready"); zero `FATAL EXCEPTION` lines; after `pm grant RECORD_AUDIO`
  + `POST_NOTIFICATIONS`, `appops SYSTEM_ALERT_WINDOW allow` and enabling the accessibility service,
  relaunch displayed in `+1s724ms` with checklist showing **3 of 5 ready** and Microphone
  "Granted". Evidence committed under `docs/evidence/emulator-2026-12-17/`. Earlier run
  `49973603358` also passed; script now runs via `tools/emulator_smoke.sh` and dismisses the
  emulator launcher's "Quickstep isn't responding" ANR dialog before capture. Live Gemini/cloud,
  MediaProjection, Accessibility actions, audio and Keystore still require a real phone + API key.
- **Release:** GitHub Release
  [`v0.1.0-alpha.1`](https://github.com/dimivelev/skydive-android/releases/tag/v0.1.0-alpha.1)
  published with `skydive-android-0.1.0-alpha.1-debug.apk` (14,603,833 bytes, SHA-256
  `056711e5…505e43`) and `SHA256SUMS`; downloaded asset hash matches `dist/`.
- **Final docs sync:** README now embeds the emulator screenshots, direct release link, and links
  to QA evidence; QA report/release notes/post-fix review updated with emulator evidence and final
  CI run.

### 04:55–05:55 — Alpha.2 bugfix release (real-device feedback)

The user tested alpha.1 on a real phone and reported: HUD bar flickering, agent voice
self-interrupting, and inaccurate taps. Lead diagnosis + second squad:

- **Flicker root cause:** frame loop called `withOverlaysHidden` (HUD/ink `INVISIBLE` for 60 ms)
  every capture at 1 Hz.
  **Fix:** new `AccessibilityWindowCapturer` (API 34+ `takeScreenshotOfWindow`, composited
  full-display frame, own overlays excluded, HUD/ink never hidden) and MediaProjection fallback
  using new `OverlayController.withInkHiddenIfNeeded` (HUD never hidden; ink hidden only when
  present). `canTakeScreenshot="true"` added + disclosure text. Blocked app windows excluded from
  composited frames (including split-screen).
- **Self-interruption root cause:** continuous mic streaming while speaker played model audio →
  server VAD treated echo as barge-in → `interrupted` → playback flushed.
  **Fix:** `EchoGuard` state machine + 100 ms ticker; mic replaced by 3200-byte zero PCM from first
  model audio through playback drain + 450 ms tail; `AudioOutput` deadline drain tracking (with
  overflow subtraction); best-effort `AcousticEchoCanceler`/`NoiseSuppressor` in `AudioInput`;
  VAD tuned LOW/LOW, 80 ms prefix, 650 ms silence, `START_OF_ACTIVITY_INTERRUPTS`; manual barge-in
  via HUD/Home mic/interrupt control (250 ms silent tail, late response audio dropped until server
  resolves/3 s cap).
- **Tap accuracy root cause:** raw estimated visual coordinates with no control snapping; three
  geometry sources; 1024/60 frames; no fallback rotation resize.
  **Fix:** pure `TapSnapper` + `AgentAccessibilityService.smartTap` (containing control or within
  28dp/24dp, smallest/preferred target, `ACTION_CLICK` or center gesture, actual coords/target/
  method returned, ripple at actual hit only on success); unified full-display geometry incl.
  `UiTree.collect` dims; defaults 1280 px / JPEG 70; MediaProjection fallback recreates reader and
  resizes VirtualDisplay on geometry change; prompt/tool guidance (tap_text → get_ui_tree centers →
  raw tap; ignore HUD); HUD/Home interrupt affordances.
- **Squad:** BF-ARCH-1/2/3 + W21–W27 + re-engaged W04/W09/W10/W17/W19/PM-4 (26-agent roster
  extended in `docs/team/BUGFIX_SQUAD.md`). W27 audit found 2 P1s (AudioOutput overflow deadline,
  ScreenCaptureManager defaults/rotation), both fixed by lead; P2 interrupt-phase, ripple-on-fail,
  prompt wording, dead `frameRequested`, capturer NewApi lint fixed.
- **Verification:** 257 tests / 13 suites pass (adds EchoGuardTest 20, CaptureGeometryTest 31,
  TapSnapperTest 21, VAD/AgentTools additions); lint 0 errors / 70 warnings / 4 hints; debug APK
  clean-built 14,594,306 bytes SHA-256
  `a4b55a1ba17b69aec1917ac115ced59cf4dc2445d5e45c9df4d49ba209e616a7` (versionCode 2,
  versionName 0.1.0-alpha.2-debug, same debug cert as alpha.1); mock Live server 8/8; PM-4 gate:
  GO-WITH-CAVEATS (`docs/quality/ALPHA2_SECURITY_GATE.md`); W19 independent QA
  (`docs/quality/ALPHA2_RELEASE_QA.md`, `docs/QA_REPORT.md` alpha.2 addendum).
- **Alpha.2 CI/emulator:** final GitHub Actions run
  [49986972140](https://github.com/dimivelev/skydive-android/actions/runs/49986972140) at commit
  `9480854` (`workflow_dispatch`) — **build job and API 35 emulator smoke both success**. Emulator:
  cold launch `+2s526ms`, relaunch `+1s855ms`, zero `FATAL EXCEPTION` lines; clean screenshots and
  logcat highlights committed under `docs/evidence/alpha2/`.
- **Alpha.2 release:** GitHub Release `v0.1.0-alpha.2` with
  `skydive-android-0.1.0-alpha.2-debug.apk` (14,594,306 bytes, SHA-256
  `a4b55a1ba17b69aec1917ac115ced59cf4dc2445d5e45c9df4d49ba209e616a7`) and `SHA256SUMS`; same debug
  cert as alpha.1 (`8de081ba…`) so in-place update over the alpha.1 release is possible.
