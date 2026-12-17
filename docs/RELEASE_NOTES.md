# Skydive Android — v0.1.0-alpha.2 Release Notes

Release date: 2026-12-17
Build type: **debug-signed preview** (`applicationId dev.skydive.android.debug`,
`versionCode 2`, `versionName 0.1.0-alpha.2-debug`)
License: Apache-2.0 · Independent open-source project (not affiliated with OpenAI or Google)

> **Thank you for testing alpha.1 on a real phone.** Your reports about the flickering HUD pill,
> the agent cutting itself off, and inaccurate taps drove this bug-fix release. `v0.1.0-alpha.2`
> fixes those three issues in code and tests. **Alpha.2 has not yet been verified on a physical
> phone or against a live Gemini session** — the three fixes are "device-verify pending" (see
> Verification status and the retest checklist in `docs/QA_REPORT.md`).

## What's fixed in v0.1.0-alpha.2

### 1. HUD pill no longer flickers

- **Android 14+ (API 34+):** Skydive captures visible app windows through
  `AccessibilityService.takeScreenshotOfWindow` and composites them onto a full-display frame
  (`canTakeScreenshot="true"`). The HUD pill and ink overlay are **never hidden** and are excluded
  from the captured frame — no more once-per-second blanking.
- **Android 8–13, or when window capture is unavailable/stale/failed:** Skydive falls back to
  MediaProjection. The **HUD still stays visible and is never hidden**; it may appear in the
  fallback frame (the model is instructed to ignore it and never tap it). Only ink is briefly
  hidden (40 ms) while annotations or ripples are visible, then restored.
- **After updating on Android 14+:** if the HUD still flickers or Settings shows the capture
  note, open **Settings → Accessibility → Downloaded apps / Installed services → Skydive**, turn
  it **off and on once**, then start a new live session so Android refreshes the screenshot
  capability. Keep Accessibility enabled for flicker-free capture.
- **Safety hardening:** blocked banking/payment/password-manager/system-settings app windows are
  excluded from composited frames too (including split-screen panes, when the window package is
  identifiable), in addition to existing action/UI-tree denial and strict-safety frame skipping.
  The Android Accessibility disclosure now states that Skydive can capture the app window (a
  screenshot, on Android 14+) while a live session is active.

### 2. The agent no longer interrupts itself — interrupting is manual

- **Why it cut off:** the phone speaker's own voice leaked into the continuous microphone stream
  and triggered Gemini's voice detection, so the server thought you had barged in and sent
  `interrupted`. Playback also sometimes outlasted `turnComplete`.
- **Echo gate (half-duplex uplink):** from the first model audio chunk until playback is fully
  drained **plus a 450 ms echo tail** and the turn is idle, the microphone uplink is replaced
  with silent 16 kHz PCM chunks (3,200 zero bytes every ~100 ms). The session stays alive and the
  120 s inactivity timer resets, but live mic audio cannot trigger the agent's own interruption.
  A 100 ms ticker drives tails/watchdogs even if mic callbacks stall. Best-effort device
  `AcousticEchoCanceler` + `NoiseSuppressor` are enabled when available; no audio-mode/routing
  changes are made.
- **Tuned server VAD:** automatic activity detection uses `START_SENSITIVITY_LOW` /
  `END_SENSITIVITY_LOW`, `prefixPaddingMs: 80`, `silenceDurationMs: 650`, with
  `activityHandling: START_OF_ACTIVITY_INTERRUPTS` kept for genuine speech after the tail.
- **How to interrupt (manual barge-in):** while Skydive is speaking, tap the **mic button in the
  HUD or on Home** — it turns into a cyan stop icon labelled **Interrupt** with the hint
  **"Tap mic to interrupt"**. Playback stops immediately, the rest of that reply's audio is
  dropped, and after a brief **250 ms** speaker tail the real microphone resumes so you can speak
  your new request. A second tap during that tail does nothing. When Skydive is quiet, the same
  button mutes/unmutes (and sends `audioStreamEnd` on mute); the notification's Mute action
  toggles mute as before.
- **Voice barge-in is intentionally disabled:** talking over the agent while it speaks is not
  used for interruption in alpha.2; tap the mic/Interrupt button instead. This is the trade-off
  that prevents self-interruption on phones without reliable acoustic echo cancellation.

### 3. More accurate taps

- **Target snapping:** `tap` and `long_press` now locate visible, enabled Accessibility controls
  and snap to the nearest target — inside a control or within about **28 dp** (24 dp for
  long-press). A clickable target tries `ACTION_CLICK` first, otherwise a tap at the control's
  center; long-press uses a center gesture for the exact duration with an accessibility
  long-click fallback. Taps far from any control still go through as raw gestures.
- **Honest reporting:** tap/long-press results include `requested_x/y`, `actual_x/y`, `snapped`,
  `target` (label/class; password labels redacted) and `method`. The ink ripple is drawn at the
  **actual** hit point, and only on a successful tap/long-press. The agent is instructed to use
  `tap_text` for visible labels first, then `get_ui_tree` node centers, and to verify with a fresh
  frame/UI tree.
- **One full-display geometry:** tap, gesture, UI-tree (`UiTree` accepts controller display
  dimensions), ink, and window/MediaProjection capture all map through the same full-display
  rectangle (including system bars/cutouts; `WindowManager.currentWindowMetrics` with real-display
  fallback). `UiTree`/controller/service no longer disagree around insets, split-screen or rotation.
- **Fresher, sharper frames:** default capture is now **1280 px long side / JPEG quality 70**
  (previously 1024/60; still configurable 512–1280 px and quality 40–85). The MediaProjection
  fallback now resizes its VirtualDisplay/ImageReader when the display rotates or changes size;
  window capture is inherently rotation-aware because it reads current window bounds per frame.
  The 1 FPS frame loop schedules from the last successful send (100 ms poll / 250 ms retry) so
  post-tool frames go out as soon as the 1 FPS budget allows.
- **Tip:** ask by label ("tap Send") to use `tap_text`; snapping is a heuristic and dense or
  overlapping layouts can still pick a nearby control.

## What's included

| Feature | Summary |
|---|---|
| Model / protocol | `models/gemini-4-live` over `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`; VAD LOW/LOW, 80 ms prefix, 650 ms silence, `START_OF_ACTIVITY_INTERRUPTS` |
| Audio in / echo gate | 16 kHz mono PCM16 capture (~100 ms chunks); silent 3,200-byte PCM uplink while agent audio is audible/draining + 450 ms tail; manual 250 ms-tail Interrupt; best-effort AEC/NS |
| Audio out | 24 kHz mono PCM16 AudioTrack; drain-deadline accounting (10 s bounded queue, overflow subtracts dropped duration); barge-in flush |
| Screen input | API 34+ Accessibility window capture (`takeScreenshotOfWindow`) composited to full display, excluding own HUD/ink and blocked app windows; MediaProjection fallback (HUD remains visible, ink hides 40 ms only if visible); defaults 1280 px / JPEG 70, ≤1 FPS |
| Tools (13 — names/args unchanged) | `tap`, `long_press`, `swipe`, `scroll`, `type_text`, `press_key`, `open_app`, `open_url`, `wait`, `get_ui_tree`, `tap_text`, `draw_annotation`, `clear_annotations` |
| Tap accuracy | `TapSnapper` + `smartTap` 28 dp tap / 24 dp long-press snapping, actual hit/target/method payload, success-only ripple, unified full-display geometry |
| Overlay | Click-through ink + draggable HUD with state/captions, mic/Interrupt control, one-tap Stop; `withOverlaysHidden` retained only as unused legacy |
| Settings | Voice, thinking level, 1.0/0.5 FPS, JPEG quality 40–85 (default 70), frame long side 512–1280 (default 1280), proactive video, strict safety, custom instructions; Android 14+ capture/re-enable note |
| Build | Kotlin 2.5.0, Compose Material 3, minSdk 26, targetSdk/compileSdk 37 (`android-37.1`), AGP 9.5.3, Gradle 9.9.4 |

## Requirements

- **Android 8.0+ (API 26+)**; **Android 14+ (API 34+) recommended** for flicker-free window capture
  and current foreground-service/screen-capture behavior.
- A **Google Gemini API key** with access to `gemini-4-live` (<https://aistudio.google.com/apikey>).
  A free-tier key works for trial; prefer a dedicated project/key with quota limits, and do not
  use free-tier keys on sensitive accounts.
- Wi-Fi or mobile data while live. No PC, root, Shizuku, or developer account required for normal use.

## Install / update from GitHub Release

1. Download **`skydive-android-0.1.0-alpha.2-debug.apk`** from the GitHub Releases page (or
   `skydive-android-debug.apk`; byte-identical). Verify the SHA-256 against `SHA256SUMS` below.
2. **Updating from alpha.1:**
   - The alpha.2 release APK is signed with the **same standard Android debug certificate**
     (`SHA-256 8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0`) as the alpha.1
     release APK. You should be able to install it **over alpha.1 in place** (tap the APK or
     `adb install -r skydive-android-0.1.0-alpha.2-debug.apk`) and keep your encrypted key/settings.
   - If Android reports a **signature mismatch** (for example, you installed an alpha.1 CI artifact
     signed with a different runner debug key), uninstall the old Skydive first — this clears the
     stored key/settings — then install alpha.2 and re-enter your key.
   - The debug certificate is a generic debug key, not a release identity; a future release-signed
     build will still require uninstall/reinstall.
3. On the phone, allow **Install unknown apps** for the browser/file manager when prompted:
   *Settings → Apps → Special app access → Install unknown apps*.
4. **After updating on Android 14+:** if the HUD still flickers or Settings shows the capture
   note, toggle **Skydive** off and on once under *Settings → Accessibility → Downloaded apps →
   Skydive* so Android refreshes the screenshot capability.
5. Open Skydive and complete the in-app checklist (API key, Microphone, Display over other apps,
   Accessibility, Notifications).

**Android 13+ “Restricted settings” tip (Accessibility):** if the Accessibility switch is greyed
out for the sideloaded APK, open **Settings → Apps → Skydive → ⋮ → Allow restricted settings**,
then return to Accessibility and enable Skydive. The system disclosure now notes app-window
screenshot capture on Android 14+.

### First-run / permissions quick steps

1. **Connect to Gemini:** Settings → paste key (starts with `AIza`, 20–200 chars, no spaces) →
   Save. It is encrypted with Android Keystore AES-256-GCM, masked in UI, never logged, and
   excluded from backup/device transfer.
2. Grant **Microphone**, **Display over other apps**, **Accessibility**, and (Android 13+)
   **Notifications** (recommended, gives a persistent Stop action).
3. Tap **Go Live**, accept Android's screen-capture prompt (**Entire screen → Start now**; Android
   14+ can choose one app). Open any app and ask; or use the type-instead control.
4. While Skydive speaks, tap the **mic / Interrupt** button (HUD or Home) to cut in; tap **Stop**
   (HUD, notification, or **End Session** on Home) to end everything.

**Data disclosure:** while live, microphone audio (or silent PCM while Skydive speaks), downscaled
screen frames (≤1 FPS; 1280/70 defaults), typed text, UI-tree summaries, and tool results go
directly from your phone to Google's Gemini API. On the **free tier**, Google may use input/output
to improve products and human reviewers may read/annotate it. There is no developer server or
analytics. See `docs/PRIVACY.md`, `docs/security/THREAT_MODEL.md`.

## Checksums and signing

Distribution files in `dist/` (only alpha.2 files remain; alpha.1 is separately on GitHub Releases):

- `skydive-android-0.1.0-alpha.2-debug.apk` — **14,594,306 bytes** (~13.92 MiB)
- `skydive-android-debug.apk` — byte-identical copy
- `SHA256SUMS` — checksums for both filenames (`sha256sum -c` verified)

- **SHA-256 (final canonical debug APK, 2026-12-17):**
  `a4b55a1ba17b69aec1917ac115ced59cf4dc2445d5e45c9df4d49ba209e616a7`

Signature: debug-signed with the standard Android debug certificate (APK Signature Scheme v2,
RSA 2048; v1/v3 false); certificate SHA-256
`8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0`. Because the debug key is
generic, it is **not** a trusted release identity — verify the APK checksum. Build provenance:
canonical `app/build/outputs/apk/debug/app-debug.apk` (lead clean build), packaged by
`tools/make_release.sh` which verifies it with `apksigner` and writes `dist/SHA256SUMS`.

## Verification status

- **Automated JVM tests:** **257/257 tests pass** across **13 suites** (0 failures/errors/skipped;
  fresh W19 `--rerun-tasks` run after the final clean build). New coverage: `EchoGuardTest` (20),
  `CaptureGeometryTest` (31), `TapSnapperTest` (21); `LiveProtocolTest` 29 (VAD). No JVM tests
  directly exercise Android-dependent `AccessibilityWindowCapturer`/`AgentSession` wiring/
  `AudioOutput` tracker/`ScreenCaptureManager` rotation — those remain static/device-verify.
- **Lint:** **0 errors / 70 warnings / 4 hints** (`:app:lintDebug`).
- **Build & APK inspection:** debug APK assembles; size/hash above; `aapt2` confirms package
  `dev.skydive.android.debug`, versionCode 2 / versionName `0.1.0-alpha.2-debug`, minSdk 26,
  targetSdk 37, `canTakeScreenshot="true"`, and the updated Accessibility disclosure string in
  APK resources; `apksigner` verifies v2; DEX scan shows 0 full-key-pattern hits, no test or
  MockWebServer classes.
- **Mock Live server:** 8/8 client scenarios pass (`tools/test_mock_client.py --all`); this is
  local framing/mock evidence, not a live Gemini call.
- **PM-4 release gate:** `docs/quality/ALPHA2_SECURITY_GATE.md` verdict is **GO-WITH-CAVEATS for
  sideload-only alpha.2**, conditional on emulator smoke and real-device checks.
- **Alpha.2 GitHub Actions CI and emulator smoke:** **PASSED** — run `49986972140` at commit
  `9480854` (workflow_dispatch): build job green (257 tests, lint, `assembleDebug`, APK artifact)
  and Android 15 API 35 emulator smoke green (install, cold launch 2.53 s, clean home screen,
  adb-grantable permissions applied, relaunch 1.86 s, **0 `FATAL EXCEPTION`** lines; evidence in
  `docs/evidence/alpha2/`). Emulator coverage is launch/first-run UI only — no live Gemini
  session.
- **Not yet verified for alpha.2:** physical-device behavior of all three fixes (API 34+ HUD/ink
  exclusion and capability refresh, loud-speaker >10 s answers with no self-interruption,
  manual Interrupt latency/tails, tap snapping on real layouts/rotation/keyboard/split-screen),
  the Android 15 emulator smoke job for alpha.2, a live Gemini 4 Live session with a real API key,
  device Keystore/FGS ordering, and any release-signed build. Full retest checklist:
  `docs/QA_REPORT.md` §A2.9.

## Known limitations and residual risks

- **Debug-signed preview only** (`dev.skydive.android.debug`); no in-place upgrade to a future
  release-signed build; AccessibilityService use is policy-restricted on Google Play, so this
  preview is for GitHub Releases/sideload testing.
- **No code-enforced confirmation gate yet:** the model is instructed to ask before irreversible
  actions, but there is no `ask_confirmation` tool or UI confirm card; do sends, deletes, payments,
  calls, and installs yourself.
- **Long-lived API key on device:** encrypted with Android Keystore, but on a rooted/compromised
  device it can still be used on-device. Use a restricted key with quota limits and revoke in AI
  Studio if needed; production apps should use backend-minted ephemeral tokens. **Residual P1:**
  the key is still sent in the WebSocket URL query (`?key=`) in this alpha rather than an
  `x-goog-api-key` header.
- **Manual interrupt only:** voice barge-in (talking over the agent) is intentionally disabled
  while Skydive speaks; tap the mic/Interrupt button. Silent gated PCM keeps the session alive but
  may still incur Gemini input-audio token charges; AEC/NS quality varies by phone; 450 ms echo
  tail / 250 ms manual tail may need tuning on slow-output devices.
- **Capture fallback limitations:** on Android 8–13 or when the Accessibility screenshot capability
  is unavailable/stale, MediaProjection fallback includes the visible HUD pill in frames (captions/
  state may reach Gemini; the model is told to ignore it) and briefly hides ink (40 ms) only when
  annotations/ripples are present. On Android 14+ stale capability requires toggling Accessibility
  off/on after an app update. Secure windows (`FLAG_SECURE`) appear black or are skipped. Unknown
  window packages/null foreground packages bypass blocked-frame filtering (actions/UI tree still
  fail closed in the controller).
- **Snapping is heuristic:** 28 dp tap / 24 dp long-press (prompt/tool wording says ~28 dp for
  both; tolerance clamps 24–96 px, which can shrink effective tolerance on very high-density
  screens). Dense/overlapping layouts can snap to the wrong nearby control — prefer asking by
  label. `tap_text` currently ripples before confirming success (tap/long_press only ripple on
  success). Tool text/prompt is 468 words (over the 420-word design target; test cap 480).
- **Tool cancellation / teardown edges:** server `toolCallCancellation` suppresses responses and
  checks cancelled ids but does not abort an already-running gesture; Stop/termination still joins
  audio/capture synchronously on the caller thread; no audio-focus handling. Tap Stop if anything
  unexpected happens.
- **Capture edge cases (W27 P2 residuals):** screenshot error codes are not classified (all
  window-capture failures share a 5 s fallback cooldown); with >6 windows the selection can drop
  an active/focused system window; display bounds are read before the capture batch without a
  mid-batch re-check.
- **1 FPS vision, no auto-reconnect, one session at a time:** the model sees ≤1 frame/sec; an idle
  session closes after ~120 s of silence; start again with Go Live.
- **Free-tier data use:** Google may use input/output to improve products and humans may review;
  avoid sensitive content on free-tier keys.
- **OEM battery/background restrictions** may stop sessions/overlays; set battery unrestricted,
  autostart, and background pop-ups as needed. Android 13+ sideload requires “Allow restricted
  settings” for Accessibility.
- **Reserved permissions:** `ACCESS_NETWORK_STATE`, `MODIFY_AUDIO_SETTINGS`, and `WAKE_LOCK` are
  declared and kept by lead decision for planned network-state UI, audio routing/focus, and
  wake-lock hardening — documented low-risk residual, not a blocker for this preview. The debug
  APK also includes the debug-only `androidx.compose.ui.tooling.PreviewActivity`.
- **Companion audit:** see `docs/QA_REPORT.md` (alpha.2 addendum), `docs/quality/ALPHA2_RELEASE_QA.md`,
  `docs/quality/POST_FIX_REVIEW.md`, `docs/quality/ALPHA2_SECURITY_GATE.md`, and
  `docs/quality/ALPHA2_AUDIT.md`.

## Credits

Built by the 26-member Skydive Android team plus the alpha.2 bug-fix squad (capture/overlay,
audio/echo, tap accuracy, prompt/tools, settings/defaults, regression QA, protocol, overlay/HUD/Home
UI, docs, security/release gate, and release QA).

Powered by open-source software: Kotlin, Jetpack Compose / Material 3, AndroidX, OkHttp,
kotlinx.serialization, kotlinx.coroutines, and JUnit (with OkHttp MockWebServer for tests only).
Built on Google's Gemini Live API (`gemini-4-live`) and the Android Accessibility/MediaProjection
APIs. Not affiliated with, endorsed by, or sponsored by OpenAI or Google LLC. See `NOTICE`.

## License

Licensed under the **Apache License, Version 2.0**. See [`LICENSE`](../LICENSE) and
[`NOTICE`](../NOTICE) for copyright, attribution, and trademark disclaimers.

Related docs: [`README.md`](../README.md) · [`docs/USER_GUIDE.md`](USER_GUIDE.md) ·
[`docs/FAQ.md`](FAQ.md) · [`docs/PRIVACY.md`](PRIVACY.md) ·
[`docs/QA_REPORT.md`](QA_REPORT.md) · [`docs/quality/ALPHA2_RELEASE_QA.md`](quality/ALPHA2_RELEASE_QA.md) ·
[`docs/quality/POST_FIX_REVIEW.md`](quality/POST_FIX_REVIEW.md) ·
[`docs/security/THREAT_MODEL.md`](security/THREAT_MODEL.md) · [`docs/BUILD.md`](BUILD.md)
