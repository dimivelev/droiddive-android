# v0.1.0-alpha.3 — DroidDive Full-Rename Release QA

Date: 2026-12-17 · Owner: W19 Release & Integration QA · Target: **`v0.1.0-alpha.3` debug preview**
(`dev.droiddive.android.debug`, `versionCode 3`, `versionName 0.1.0-alpha.3-debug`)
Detail: [`docs/QA_REPORT.md`](../QA_REPORT.md) alpha.3 addendum.

## Verdict

**Automated release QA: PASS** for the sideload debug preview. Full rename to DroidDive is complete
in source, tooling, APK resources/DEX; alpha.2 fixes carry forward; alpha.3 CI build + Android 15
emulator launch/UI smoke passed. **Fresh install required:** applicationId changed
(`dev.skydive.android.debug` → `dev.droiddive.android.debug`), so alpha.3 does **not** update over
alpha.2 or carry over key/settings. **Not verified:** physical device, live Gemini key, real
launcher themed/monochrome icon, real-device alpha.2-fix retest, old-alpha.2 coexist/uninstall on
device, release-signed build.

## Final artifact & dist

- **APK:** `app/build/outputs/apk/debug/app-debug.apk` = **14,595,516 bytes**; SHA-256
  **`378f851d132147e2e24fdfeebeb4372bc257b8cb67ee3564e345a6ec1fc0a525`**.
- **Dist:** `dist/droiddive-0.1.0-alpha.3-debug.apk`, `dist/droiddive-debug.apk`,
  `dist/SHA256SUMS` (both OK; `make_release.sh --verify` twice idempotent).
- **Identity:** package `dev.droiddive.android.debug`; code 3; `0.1.0-alpha.3-debug`; label
  **DroidDive**; launchable `dev.droiddive.android.MainActivity`; minSdk 26 / targetSdk 37;
  permissions/components same set as alpha.2 under the new package; `canTakeScreenshot="true"`;
  `allowBackup=false`; `usesCleartextTraffic=false`; debug-only `PreviewActivity`.
- **Signature:** v2 true (v1/v3/v3.1/v3.2/v4 false); CN=`Android Debug`, cert SHA-256
  `8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0` — same debug key, but package
  change means fresh install (no in-place update).
- **APK contents:** `ic_droiddive_mark.xml`, `ic_stat_droiddive.xml`, launcher foreground/background
  + adaptive `ic_launcher{,_round}.xml` with background/foreground/`<monochrome>`; old
  `ic_stat_skydive` absent; 15 DEX, 143 ZIP entries; `app_name`/`accessibility_service_label` =
  DroidDive and disclosure mentions Android 14+ app-window screenshot; channel `droiddive_live`
  only (`NotificationHelper.kt:163`), legacy delete logic removed; source/tools/APK resources/DEX
  have **0 `skydive` identifiers/strings**.
- **Secrets:** `AIza` full-key matches **0** in DEX/resources/source (4 benign literals); no test or
  MockWebServer classes; no keystores/env files.

## Verification evidence

- **Lead verification on frozen commit `4d57864`:** `:app:testDebugUnitTest` → **257/257 PASS, 13
  suites, 0 failures/errors/skipped**; `clean :app:assembleDebug` → BUILD SUCCESSFUL; `:app:lintDebug`
  → **0 errors / 70 warnings / 4 hints**; `tools/test_mock_client.py --all` → **ALL PASS 8/8**
  (mock transcript DroidDive).
- **W19 read-only verification:** badging/manifest xmltree confirm identity/SDKs/components;
  `apksigner` v2; `make_release.sh --verify` twice idempotent with matching checksums; icons,
  adaptive monochrome, `canTakeScreenshot`, disclosure and zero legacy-ID scans confirmed.
- **CI run `50091708563`** (`workflow_dispatch`, commit `4d57864`): build job (tests/lint/APK)
  **success** + Android 15 API 35 emulator smoke **success**. Job log: cold launch `am start -W`
  TotalTime **4448 ms**; relaunch after permissions TotalTime **2735 ms**; logcat
  `Displayed dev.droiddive.android.debug/dev.droiddive.android.MainActivity ... +2s735ms`; **0
  FATAL EXCEPTION**; **0 legacy `dev.skydive.android.debug` lines**. Evidence:
  `docs/evidence/alpha3/` (`emulator-home.png`, `emulator-ready.png`, `logcat-highlights.txt`);
  launch/first-run UI only — no live Gemini, capture/audio, Accessibility actions or coexist test.

## Rename completeness

Renamed everywhere: UI/strings/HUD/notification/prompt/safety copy and tests; package/namespace/
applicationId `dev.droiddive.android` (debug `.debug`); MainActivity `dev.droiddive.android.MainActivity`;
source tree `app/src/main/java/dev/droiddive/android/`; rootProject `DroidDive`; repo
`dimivelev/droiddive-android` (old URLs redirect; description/topics include `droiddive`); release
assets `droiddive-…`; prefs `droiddive_prefs`; Keystore alias `droiddive_api_key_v1`; classes
`DroidDiveTheme`/`DroidDivePalette`/`DroidDiveApp`/`Theme.DroidDive`/`DroidDive*`; resources
`droiddive_*`; `droiddive-audio-in/out`, `DroidDiveAudioOut`, `DroidDiveCapture`,
`droiddive-live-close`; window titles `DroidDive HUD`/`DroidDive Ink`; channel `droiddive_live`
only; mock server/fixtures DroidDive. Archived alpha.1/alpha.2 reports retain former Skydive
names/packages/hashes as historical record with a clarifying note.

## Fresh-install compatibility

New applicationId means alpha.3 is a **fresh install with new identity** and does **not** update
over alpha.2 (`dev.skydive.android.debug`). Old alpha.2 remains a separate app side-by-side or is
uninstalled manually; removing it does not affect DroidDive. API key/settings do **not** carry
over (new `droiddive_prefs`, `droiddive_api_key_v1`): re-enter key, re-grant Mic/Overlay/
Notifications/Accessibility (Android 13+ may require “Allow restricted settings”). Fresh install
creates its own Accessibility binding and notification channel; the old alpha.2→alpha.3 “toggle
Accessibility off/on after updating” advice is obsolete. Unchanged debug cert does not enable
in-place update across package IDs.

**Device test plan (pending):** install alpha.3 beside alpha.2 — confirm two distinct apps/packages
(`dev.droiddive.android.debug` + old `dev.skydive.android.debug`) and empty DroidDive key/settings;
uninstall old alpha.2 manually and verify DroidDive data remains; check DroidDive Accessibility
entry/label, `droiddive_live` channel only, key re-entry and permissions.

## Not verified / residuals

- **Not verified:** physical-device alpha.3; real launcher adaptive/themed/monochrome icon; live
  Gemini API-key session; real-device retest of alpha.2 fixes (no HUD flicker, echo-safe long
  answer/manual Interrupt, tap snapping); actual old-alpha.2 side-by-side install/uninstall on
  device; device logcat secret scan; release-signed build.
- **Prior residuals:** API key in `?key=` query (P1); no confirmation gate (P1); in-flight tool
  cancellation not aborting gesture (P1); synchronous terminate joins (P1); FGS unconditional mic
  type (P1); loopback cleartext whitelist; null/unknown foreground-package/window filter caveats;
  W27 P2 capturer failure classification, >6-window selection, mid-batch rotation, prompt 468
  words, `tapText` ripple before success, tolerance clamp; reserved permissions low-risk;
  debug-only signing/PreviewActivity.
- **Alpha.2 caveats carried forward:** fallback (<API 34/stale capability) includes HUD in frames
  and hides ink 40 ms only when visible; voice barge-in intentionally disabled (manual Interrupt,
  250 ms manual tail, 450 ms echo tail); silent gated PCM may bill input tokens; AEC/NS
  vendor-dependent.

## Checklist

| Gate | Status |
|---|---|
| Frozen-tree tests 257/13 | **PASS** |
| assembleDebug + canonical APK hash/size | **PASS** (`378f851d…`, 14,595,516 bytes) |
| Lint 0 errors | **PASS** (0/70/4) |
| Label DroidDive, package `dev.droiddive.android.debug`, code 3, SDK 26/37 | **PASS** |
| New icon resources + adaptive monochrome; old stat icon absent | **PASS** |
| `canTakeScreenshot=true`, DroidDive disclosure | **PASS** |
| Channel `droiddive_live` only; no legacy delete logic/skydive IDs | **PASS** |
| Secrets/test classes clean; Mock Live 8/8 DroidDive | **PASS** |
| CI run `50091708563` build + Android 15 emulator smoke | **PASS** (launch/UI only) |
| Dist alpha.3 only + checksums + signature + idempotency | **PASS** |
| Physical device / live key / old-alpha.2 coexist-uninstall / device retest | **PENDING USER/DEVICE** |

**Decision:** publish **sideload debug preview** `v0.1.0-alpha.3` with the fresh-install warning
prominent. Do not claim physical-device, live-cloud, or in-place-update verification.
