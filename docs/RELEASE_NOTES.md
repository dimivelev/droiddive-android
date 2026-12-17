# DroidDive — v0.1.0-alpha.3 Release Notes

Release date: 2026-12-17
Build type: **debug-signed preview** (`applicationId dev.droiddive.android.debug`,
`versionCode 3`, `versionName 0.1.0-alpha.3-debug`)
License: Apache-2.0 · Independent open-source project (not affiliated with OpenAI or Google)

## Full rename to DroidDive

**v0.1.0-alpha.3 is the full-rename release: every part of the project is now DroidDive** — not
just the display name. The app was formerly *Skydive for Android* (alpha.1 and alpha.2); it was
renamed to DroidDive to have its own identity and avoid confusion with OpenAI's macOS Skydive.
All alpha.2 bug fixes (no HUD flicker, echo-safe manual Interrupt, accurate snapped taps) carry
forward unchanged.

> **Important — fresh install, not an in-place update:** because the Android applicationId
> changed from `dev.skydive.android.debug` to **`dev.droiddive.android.debug`**, alpha.3 is a
> **new app identity**. It does **not** update over alpha.2, does **not** replace it, and does
> **not** carry over your alpha.2 API key or settings. See [Fresh install / compatibility](#fresh-install--compatibility)
> below.

### Renamed across the entire project

| Surface | Old (alpha.1/alpha.2) | New (alpha.3) |
|---|---|---|
| Product / launcher / Accessibility label | Skydive | **DroidDive** |
| Repository | `dimivelev/skydive-android` | **`dimivelev/droiddive-android`** (old URLs redirect) |
| Release assets | `skydive-android-0.1.0-alpha.2-debug.apk` | **`droiddive-0.1.0-alpha.3-debug.apk`** / **`droiddive-debug.apk`** |
| Package / namespace / applicationId | `dev.skydive.android` / `.debug` | **`dev.droiddive.android`** / **`dev.droiddive.android.debug`** |
| MainActivity | `dev.skydive.android.MainActivity` | **`dev.droiddive.android.MainActivity`** |
| Source tree / root project | `app/src/main/java/dev/skydive/android/`, `skydive-android` | **`app/src/main/java/dev/droiddive/android/`**, **`DroidDive`** |
| App preferences file | `skydive_prefs` | **`droiddive_prefs`** |
| Keystore alias | `skydive_api_key_v1` | **`droiddive_api_key_v1`** |
| Theme/UI classes & style | `SkydiveTheme`, `SkydivePalette`, `SkydiveApp`, `Theme.Skydive`, `Skydive*ColorScheme`/`Typography`/`Shapes`/`PillShape` | **`DroidDiveTheme`**, **`DroidDivePalette`**, **`DroidDiveApp`**, **`Theme.DroidDive`**, **`DroidDive*`** equivalents |
| Resources | `skydive_*` colors / `ic_stat_skydive.xml` | **`droiddive_*`** colors / **`ic_stat_droiddive.xml`** (old icon removed) |
| Audio / capture / live tags | `SkydiveAudioOut`, `SkydiveCapture`, `skydive-audio-in/out`, `skydive-live-close` | **`DroidDiveAudioOut`**, **`DroidDiveCapture`**, **`droiddive-audio-in/out`**, **`droiddive-live-close`** |
| Notification channel | `skydive_live` (plus migration delete code for an older channel) | **`droiddive_live`** only; legacy-channel delete logic removed |
| Window titles | Skydive HUD / Skydive Ink | **DroidDive HUD / DroidDive Ink** (matching capturer own-window constants) |
| User-facing text | Skydive in strings, Home/UI, HUD, notification, system prompt, safety/controller messages | **DroidDive** everywhere (tests updated to match) |
| Tooling / mock server / fixtures | Skydive mock transcript/prompt text | **DroidDive** mock transcript/prompt text |
| Repository metadata | `skydive` topic/description | Updated description + **`droiddive`** topic |

Source, tooling, APK resources, and DEX contain **zero legacy `skydive` identifiers** (verified by
recursive source/tooling grep and APK/DEX/resource scans). Release artifact/distribution names use
DroidDive only; the repository description and topics were updated as well.

### New icon — “Dive Helmet Droid”

![DroidDive Dive Helmet Droid icon preview](brand/droiddive-icon-preview.png)

*Preview sheet: `docs/brand/droiddive-icon-preview.png`; standalone 512 px render:
`docs/brand/droiddive-icon-512.png`; full brand guide: `docs/brand/BRAND.md`.*

The new creative mark is a friendly **Dive Helmet Droid** taking a precise plunge: a rounded
off-white dive-helmet droid with a wide visor slot, two glowing cyan goggle lenses and goggle-strap
ear nubs, nested into a bold signal-orange plunge arrowhead whose swept tips frame the helmet and
whose point aims straight down — over deep-water sonar rings and rising bubbles (three colors, six
shapes, flat fills only). The visor slot is a true transparent `evenOdd` hole with opaque lenses
inset, so the foreground alpha used as Android's `<monochrome>` themed icon still reads clearly
(helmet ring, two eyes, plunge arrow).

- **Adaptive launcher icon:** `drawable/ic_launcher_foreground.xml` + `ic_launcher_background.xml`,
  wired by `mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml` with background,
  foreground and **`<monochrome>`** layers.
- **Notification status-bar icon:** flat white 24 dp silhouette
  `drawable/ic_stat_droiddive.xml` (old `ic_stat_skydive.xml` removed from source and APK).
- **Standalone in-app mark:** `drawable/ic_droiddive_mark.xml` used by `BrandMark` and the status
  orb, plus the DroidDive wordmark on Home/Settings/Onboarding.

## What carried forward from alpha.2

- **HUD never flickers:** Android 14+ uses `AccessibilityService.takeScreenshotOfWindow` on visible
  app windows composited into a full-display frame; DroidDive's HUD and ink are never hidden and
  are excluded from frames. On Android 8–13, or when that capability is unavailable/stale,
  MediaProjection fallback keeps the HUD visible (it may appear in frames; the model is told to
  ignore it) and hides only ink briefly (40 ms) when annotations/ripples exist. Blocked
  banking/payment/password/system-settings app windows are excluded from composited frames too
  (including split-screen when identifiable), and actions/UI-tree reads remain safety-denied.
- **No self-interruption; manual interrupt:** while DroidDive speaks, the mic uplink carries
  silent 16 kHz PCM (3,200 zero bytes per ~100 ms) until playback drains plus a 450 ms tail, with
  tuned server VAD (LOW/LOW, 80 ms prefix, 650 ms silence, `START_OF_ACTIVITY_INTERRUPTS`) and
  best-effort `AcousticEchoCanceler`/`NoiseSuppressor`. **To cut in, tap the mic/Interrupt button
  in the HUD or on Home** (cyan stop icon, “Tap mic to interrupt”): playback stops immediately, the
  rest of that reply is dropped, and after a 250 ms tail you can speak. When quiet, the same
  button mutes/unmutes. Voice barge-in (talking over the agent) is intentionally disabled.
- **Accurate snapped taps:** frames default to **1280 px long side / JPEG quality 70**
  (configurable 512–1280 / 40–85); `tap` and `long_press` snap to visible Accessibility controls
  within about **28 dp** (24 dp for long-press), click a target via `ACTION_CLICK` or gesture at
  its center, report `requested/actual` coordinates + `snapped`/`target`/`method`, and ripple at
  the actual hit only on successful tap/long-press. Capture, tap, gesture and UI-tree share one
  full-display geometry (including system bars); MediaProjection fallback resizes on rotation;
  prompt/tools prefer `tap_text` for labels and `get_ui_tree` node centers.
- **13 tool names and arguments unchanged**; existing safety guardrails (strict package blocklist,
  password/card protections, bounded calls, instant Stop) carry over.

## Fresh install / compatibility

**Because the package ID changed, alpha.3 is a fresh install with a new app identity.** This is
deliberate for the full rename, and has these consequences:

- **It does not update in place over alpha.2.** Android treats `dev.droiddive.android.debug`
  (DroidDive) and `dev.skydive.android.debug` (the old Skydive preview) as two different apps.
  Installing alpha.3 leaves the old alpha.2 app installed as a separate app; you can keep it
  side-by-side or uninstall it manually. Uninstalling the old alpha.2 app removes only its own data
  and does not affect DroidDive.
- **API key and settings do not carry over.** DroidDive uses a new preferences file
  (`droiddive_prefs`) and a new Keystore alias (`droiddive_api_key_v1`), so you must **re-enter your
  Gemini API key** in DroidDive Settings. Your old alpha.2 key/settings remain only in the old app
  until you uninstall it.
- **Permissions and Accessibility must be granted again.** Allow Microphone, Display over other
  apps, Notifications (Android 13+), and enable **DroidDive** under Accessibility. On Android 13+
  sideloads, if the Accessibility switch is greyed out, use **Settings → Apps → DroidDive → ⋮ →
  Allow restricted settings** first. A fresh install creates a fresh Accessibility binding and
  notification channel; the old alpha.2→alpha.3 “toggle Accessibility off/on after updating”
  advice does not apply because there is no in-place update.
- **Debug signing certificate is unchanged** (`SHA-256 8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0`,
  CN=`Android Debug`, v2) — but a different package ID cannot update the old app. As before, a
  debug-signed preview cannot be upgraded in place to a future release-signed build.
- **Notification channel:** DroidDive uses only the new **`droiddive_live`** channel (“DroidDive
  live session”, low importance, no sound/vibration). The legacy-channel deletion logic from
  earlier builds was removed as part of the full rename. Allow notifications (Android 13+) so the
  persistent Stop action stays in the shade.

## Requirements

- **Android 8.0+ (API 26+)**; **Android 14+ (API 34+) recommended** for flicker-free window capture
  and current foreground-service/screen-capture behavior.
- A **Google Gemini API key** with access to `gemini-4-live` (<https://aistudio.google.com/apikey>).
  Free-tier keys work for trial; prefer a dedicated project/key with quota limits and avoid
  sensitive accounts on free tier.
- Wi-Fi or mobile data while live. No PC, root, Shizuku, or developer account needed for normal use.

## Install from GitHub Release

1. Download **`droiddive-0.1.0-alpha.3-debug.apk`** from GitHub Releases:
   <https://github.com/dimivelev/droiddive-android/releases/download/v0.1.0-alpha.3/droiddive-0.1.0-alpha.3-debug.apk>
   (release tag `v0.1.0-alpha.3`; also mirrored as `droiddive-debug.apk`). Verify its SHA-256
   against `SHA256SUMS` below.
2. On the phone, open the downloaded APK. When Android asks, allow **Install unknown apps** for the
   app doing the install (browser or file manager): *Settings → Apps → Special app access →
   Install unknown apps*.
3. Install DroidDive as a fresh app. If you still have the old Skydive alpha.2 preview installed
   (`dev.skydive.android.debug`), it remains a separate app; keep it side-by-side for reference or
   uninstall it manually (`adb uninstall dev.skydive.android.debug` or app info → Uninstall).
4. Open **DroidDive** and complete the setup checklist from scratch:
   - **Gemini API key:** Settings → paste your key → Save (it starts with `AIza`, 20–200 chars, no
     spaces). It is encrypted with Android Keystore AES-256-GCM (`droiddive_api_key_v1`, prefs
     `droiddive_prefs`), masked in UI, never logged, and excluded from backup/device transfer.
   - **Microphone:** allow while using the app.
   - **Display over other apps:** allow for the HUD and ink overlay.
   - **Accessibility:** enable **DroidDive** under Downloaded apps / Installed services; the system
     disclosure states DroidDive can read screen controls, perform actions, and capture the app
     window (a screenshot, on Android 14+) only while a live session is active. Use **Allow
     restricted settings** on Android 13+ if the switch is greyed out.
   - **Notifications (Android 13+):** allow so the `droiddive_live` notification with Stop stays in
     the shade.
5. Tap **Go Live**, accept Android's per-session screen-capture prompt (**Entire screen → Start
   now**; Android 14+ can choose one app), then talk or type. Tap the HUD/Home mic button while
   DroidDive speaks to interrupt; **Stop** on the HUD, notification, or **End Session** on Home
   ends everything immediately.

Optional ADB install/launch:

```bash
adb install -r droiddive-0.1.0-alpha.3-debug.apk
adb shell am start -n dev.droiddive.android.debug/dev.droiddive.android.MainActivity
```

**Data disclosure:** while live, microphone audio (or silent PCM while DroidDive speaks),
downscaled screen frames (≤1 FPS; 1280/70 defaults), typed text, UI-tree summaries, and tool
results go directly from your phone to Google's Gemini API. On the **free tier**, Google may use
input/output to improve products and human reviewers may read/annotate it. There is no developer
server or analytics. See `docs/PRIVACY.md` and `docs/security/THREAT_MODEL.md`.

## Checksums and signing

Distribution files in `dist/` (only alpha.3 files):

- `droiddive-0.1.0-alpha.3-debug.apk` — **14,595,516 bytes** (~13.92 MiB)
- `droiddive-debug.apk` — byte-identical copy
- `SHA256SUMS` — checksums for both filenames (`sha256sum -c` verified; idempotent packaging)

- **SHA-256 (final canonical debug APK, 2026-12-17):**
  `378f851d132147e2e24fdfeebeb4372bc257b8cb67ee3564e345a6ec1fc0a525`

Signature: debug-signed with the standard Android debug certificate (APK Signature Scheme v2,
RSA 2048; v1/v3/v3.1/v3.2/v4 false); certificate DN `C=US, O=Android, CN=Android Debug`, SHA-256
`8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0`. Because it is a generic debug
key it is **not** a trusted release identity; verify the APK checksum. Build provenance: canonical
`app/build/outputs/apk/debug/app-debug.apk` (lead clean build on commit `4d57864`), packaged by
`tools/make_release.sh --verify`, which verifies the APK with `apksigner` and writes
`dist/SHA256SUMS`.

## Verification status

- **Lead verification on frozen commit `4d57864`:**
  - `./gradlew :app:testDebugUnitTest` → **257/257 tests PASS across 13 suites, 0
    failures/errors/skipped** (AgentToolExecutor 21, AgentTools 7, EchoGuard 20, CaptureGeometry
    31, SafetyPolicy 19, TapSnapper 21, UiTree 24, SettingsLogic 20, InkShape 23,
    LiveClientIntegration 5, LiveProtocol 29, ProtocolFixture 13, AgentRuntime 24). Tests assert
    the DroidDive prompt/safety/HUD copy.
  - `./gradlew clean :app:assembleDebug` → **BUILD SUCCESSFUL**; debug APK **14,595,516 bytes**,
    SHA-256
    `378f851d132147e2e24fdfeebeb4372bc257b8cb67ee3564e345a6ec1fc0a525`.
  - `./gradlew :app:lintDebug` → **0 errors / 70 warnings / 4 hints** (74 issues).
  - `tools/test_mock_client.py --all` → **ALL PASS 8/8** (mock transcript now DroidDive).
- **W19 independent read-only verification:** `aapt2 dump badging` confirms package
  `dev.droiddive.android.debug`, `versionCode=3`, `versionName=0.1.0-alpha.3-debug`,
  `application-label='DroidDive'` (all locales), launchable activity
  `dev.droiddive.android.MainActivity`, minSdk 26 / targetSdk 37 / compileSdk 37. `apksigner
  verify` passes v2 with the debug cert above. Dist files + `SHA256SUMS` match the canonical hash
  and packaging is idempotent. APK contains `ic_droiddive_mark.xml`, `ic_stat_droiddive.xml`,
  adaptive launcher foreground/background + `<monochrome>`; old `ic_stat_skydive` is absent;
  `canTakeScreenshot="true"` and the DroidDive screenshot disclosure are present; 15 DEX, 143 ZIP
  entries; source/tooling/APK/DEX/resource scans find **0 legacy `skydive` identifiers**, **0
  full-key-pattern `AIza` matches** (4 benign literals), no test or MockWebServer classes defined,
  and no keystores/env files in the repo.
- **Alpha.3 GitHub Actions CI + emulator smoke:** run **`50091708563`** (`workflow_dispatch`,
  commit **`4d57864`**) — **build job (tests/lint/APK) and Android 15 API 35 emulator smoke job
  both succeeded**. Job log: cold launch `am start -W` TotalTime **4448 ms**; relaunch after
  permissions TotalTime **2735 ms**; logcat `Displayed
  dev.droiddive.android.debug/dev.droiddive.android.MainActivity ... +2s735ms`; **0 `FATAL
  EXCEPTION`** lines; **0 legacy `dev.skydive.android.debug` lines**. Evidence is committed under
  `docs/evidence/alpha3/` (`emulator-home.png`, `emulator-ready.png`, `logcat-highlights.txt`).
  The emulator job covers **DroidDive launch/first-run UI only**; it does not exercise a live
  Gemini session, capture/audio/Accessibility actions, or side-by-side install/uninstall of old
  alpha.2.
- **Not yet verified:** physical-device run of alpha.3, real launcher rendering of the adaptive/
  themed/**monochrome** icon on OEM launchers, a live Gemini API-key session, real-device retest
  of the alpha.2 fixes (no flicker/echo/tap) carried forward, actual old-alpha.2 → new-alpha.3
  side-by-side install/uninstall behavior on a device, device logcat secret scan, and any
  release-signed build. Full retest checklist: `docs/QA_REPORT.md` alpha.3 addendum and
  `docs/quality/ALPHA3_RELEASE_QA.md`.

## Known limitations and residual risks

- **Fresh-install identity change:** alpha.3 does not update over alpha.2, does not carry over
  the API key or settings, and leaves old alpha.2 installed separately unless you uninstall it.
  This is the intended consequence of the full package rename (`dev.skydive.android.debug` →
  `dev.droiddive.android.debug`), not a bug.
- **Debug-signed preview only**; no in-place upgrade to a future release-signed build;
  AccessibilityService use is policy-restricted on Google Play, so this preview is for GitHub
  Releases/sideload testing.
- **No code-enforced confirmation gate yet:** the model is asked to confirm before irreversible
  actions, but there is no `ask_confirmation` tool or UI confirm card; do sends, deletes, payments,
  calls, and installs yourself.
- **Long-lived API key on device:** encrypted with Android Keystore (`droiddive_api_key_v1`);
  use a restricted key with quota limits and revoke in AI Studio if needed; production should use
  backend-minted ephemeral tokens. **Residual P1:** the key is still sent in the WebSocket URL
  query (`?key=`) in this alpha rather than an `x-goog-api-key` header.
- **Manual interrupt only:** voice barge-in is intentionally disabled while DroidDive speaks; tap
  the mic/Interrupt button (HUD or Home), including the notification mic action. Silent gated PCM
  keeps the session alive but may incur Gemini input-audio token charges; AEC/NS quality varies by
  phone; 450 ms echo tail / 250 ms manual tail may need tuning on slow-output devices.
- **Capture fallback and safety edge cases:** on Android 8–13 or when the screenshot capability is
  unavailable/stale, MediaProjection fallback includes the HUD in frames (captions/state may reach
  Gemini; model told to ignore) and hides ink 40 ms only when annotations/ripples exist. Secure
  windows (`FLAG_SECURE`) appear black or are skipped. Unknown window packages / null foreground
  packages bypass blocked-frame filtering (actions/UI tree still fail closed in controller). W27 P2
  residuals remain: screenshot error codes unclassified (one 5 s cooldown), >6-window selection can
  drop active/focused system UI, display bounds not rechecked mid-batch.
- **Snapping is heuristic:** 28 dp tap / 24 dp long-press (prompt/tool text says ~28 dp for both;
  tolerance clamps 24–96 px, reducing effective tolerance at very high density); dense/overlapping
  layouts can snap to the wrong nearby control — prefer asking by label. `tap_text` still ripples
  before confirming success (tap/long_press ripple only on success). Prompt is 468 words vs the
  420-word design target (test cap 480).
- **Tool cancellation / teardown edges:** server `toolCallCancellation` suppresses responses and
  checks cancelled ids but does not abort an already-running gesture; Stop/termination still joins
  audio/capture synchronously on the caller thread; no audio-focus handling.
- **1 FPS vision, no auto-reconnect, one session at a time:** the model sees ≤1 frame/sec; idle
  sessions close after ~120 s of silence; tap Go Live again.
- **Free-tier data use:** Google may use input/output to improve products and humans may review;
  avoid sensitive content on free-tier keys.
- **OEM battery/background restrictions** may stop sessions/overlays; set battery unrestricted,
  autostart, and background pop-ups as needed. Android 13+ sideload requires “Allow restricted
  settings” for Accessibility.
- **Reserved permissions:** `ACCESS_NETWORK_STATE`, `MODIFY_AUDIO_SETTINGS`, and `WAKE_LOCK` remain
  declared by lead decision for planned network-state UI, audio routing/focus, and wake-lock
  hardening — low-risk residuals, not blockers for this preview. The debug APK also includes the
  debug-only `androidx.compose.ui.tooling.PreviewActivity`.
- **Trademarks / attribution:** DroidDive is an independent open-source project, formerly
  *Skydive for Android*. The original name was a nominative nod to OpenAI's macOS **Skydive**
  (released December 2026); other open-source projects in this space (for example Freefall,
  open-skydive and spacedive) are part of the broader ecosystem context. DroidDive is not
  affiliated with, endorsed by, or sponsored by OpenAI or Google LLC. “Skydive”, “ChatGPT”,
  “Gemini”, “Google AI Studio”, and “Android” are trademarks of their respective owners. See
  `NOTICE`.

## Credits

Built by the 26-member DroidDive team (originally the Skydive for Android team) plus the alpha.2
bug-fix squad and alpha.3 full-rename contributors across build/CI, protocol, audio, capture,
Accessibility/system control, overlay/HUD, UI, settings, safety, agent tools/prompt, session/service,
QA, docs, brand/icon, and release engineering. Thanks to the real-device alpha.1 testers whose
reports drove the alpha.2 fixes carried into this release.

Powered by open-source software: Kotlin, Jetpack Compose / Material 3, AndroidX, OkHttp,
kotlinx.serialization, kotlinx.coroutines, and JUnit (with OkHttp MockWebServer for tests only).
Built on Google's Gemini Live API (`gemini-4-live`) and Android's Accessibility/MediaProjection
APIs. Inspired by the category of live screen-sharing agents pioneered by OpenAI's macOS Skydive;
no affiliation or endorsement.

## License

Licensed under the **Apache License, Version 2.0**. See [`LICENSE`](../LICENSE) and
[`NOTICE`](../NOTICE) for copyright, attribution, and trademark disclaimers.

Related docs: [`README.md`](../README.md) · [`docs/USER_GUIDE.md`](USER_GUIDE.md) ·
[`docs/FAQ.md`](FAQ.md) · [`docs/PRIVACY.md`](PRIVACY.md) ·
[`docs/QA_REPORT.md`](QA_REPORT.md) · [`docs/quality/ALPHA3_RELEASE_QA.md`](quality/ALPHA3_RELEASE_QA.md) ·
[`docs/brand/BRAND.md`](brand/BRAND.md) · [`docs/quality/POST_FIX_REVIEW.md`](quality/POST_FIX_REVIEW.md) ·
[`docs/security/THREAT_MODEL.md`](security/THREAT_MODEL.md) · [`docs/BUILD.md`](BUILD.md)
