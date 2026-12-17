# v0.1.0-alpha.2 Release QA — Independent Verification & Checklist

Date: 2026-12-17 · Owner: W19 Release & Integration QA · Target: **`v0.1.0-alpha.2` debug preview**
(`dev.droiddive.android.debug`, `versionCode 2`, `versionName 0.1.0-alpha.2-debug`)
Companion detail: [`docs/QA_REPORT.md`](../QA_REPORT.md) §A2, [`docs/quality/POST_FIX_REVIEW.md`](POST_FIX_REVIEW.md),
[`docs/quality/ALPHA2_AUDIT.md`](ALPHA2_AUDIT.md), [`docs/quality/ALPHA2_SECURITY_GATE.md`](ALPHA2_SECURITY_GATE.md).

## Verdict

**Automated release QA: PASS for the sideload debug preview.** **Device verification, live-key
cloud verification, and the alpha.2 CI/emulator run remain PENDING** — do not claim them. PM-4's
gate verdict is **GO-WITH-CAVEATS for sideload-only alpha.2**, conditional on emulator smoke and
user on-device checks. Open P1/P2 residuals are listed in §5.

## 1. Final canonical artifact

| Item | Verified value |
|---|---|
| Local APK | `app/build/outputs/apk/debug/app-debug.apk` = **14,594,306 bytes** |
| SHA-256 | **`a4b55a1ba17b69aec1917ac115ced59cf4dc2445d5e45c9df4d49ba209e616a7`** |
| Distribution | `dist/skydive-android-0.1.0-alpha.2-debug.apk`, `dist/skydive-android-debug.apk` (identical copies), `dist/SHA256SUMS` (both OK); no alpha.1 files in `dist/` |
| Package / version | `dev.droiddive.android.debug` · code 2 · `0.1.0-alpha.2-debug` |
| SDKs | minSdk 26 / targetSdk 37 / compileSdk 37 (`android-37.1`, build-tools 37.0.0) |
| Signature | `apksigner verify` passes (v2 true; v1/v3 false); debug cert CN=`Android Debug`, SHA-256 `8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0` — **same cert as alpha.1 release APK** (in-place update from alpha.1 release should work; uninstall if upgrading from a differently signed CI artifact) |
| Debuggable / backup / cleartext | debuggable=true (debug preview); `allowBackup=false`; backup/data-extraction exclude `droiddive_prefs.xml`; `usesCleartextTraffic=false`; main config still whitelists loopback/emulator cleartext (residual) |
| Accessibility XML | `canTakeScreenshot="true"` confirmed in APK xmltree (`accessibility_service_config.xml:10`); canRetrieveWindowContent/canPerformGestures true |
| Accessibility disclosure | APK resource confirms description now states “can capture the app window (a screenshot, on Android 14+)…” (`strings.xml:8`) |
| DEX / secrets | 11 DEX, 138 entries; `AIza` literals 4 benign (prefix/error/redaction regex), **0 full-key-pattern matches** in DEX/resources/source; no test or `mockwebserver` classes defined; no `.jks`/keystore/`.env` files in repo |
| Permissions/components | Permission set unchanged from alpha.1, including lead-accepted reserved `ACCESS_NETWORK_STATE`/`MODIFY_AUDIO_SETTINGS`/`WAKE_LOCK`; no QUERY_ALL_PACKAGES/storage/location/etc. MainActivity exported launcher; AccessibilityService exported + `BIND_ACCESSIBILITY_SERVICE`; ForegroundService unexported `foregroundServiceType=0xa0`; debug-only `androidx.compose.ui.tooling.PreviewActivity`; AndroidX Startup/ProfileInstallReceiver |

## 2. Commands and outcomes

| Check | Command | Result |
|---|---|---|
| Clean build (lead) | `./gradlew clean :app:assembleDebug --no-daemon -Dorg.gradle.jvmargs=-Xmx2g --max-workers=2` | `BUILD SUCCESSFUL` — canonical APK above |
| Tests (W19 fresh rerun, frozen tree) | `./gradlew :app:testDebugUnitTest --rerun-tasks --no-daemon -Dorg.gradle.jvmargs=-Xmx2g --max-workers=2 --console=plain` | `BUILD SUCCESSFUL in 58s`, exit 0; XML `05:45:18Z–05:45:20Z`: **257/257 PASS, 0 failures/errors/skipped, 13 suites** |
| Assemble (W19) | `./gradlew :app:assembleDebug --no-daemon -Dorg.gradle.jvmargs=-Xmx2g --max-workers=2 --console=plain` | `BUILD SUCCESSFUL in 10s`, exit 0; APK hash unchanged (`a4b55a1b…`) |
| Lint (W19) | `./gradlew :app:lintDebug --no-daemon -Dorg.gradle.jvmargs=-Xmx2g --max-workers=2 --console=plain` | `BUILD SUCCESSFUL in 8s`, exit 0; **0 errors / 70 warnings / 4 hints** (74 issues) |
| Mock Live server | `/tmp/opencode/ws-venv/bin/python tools/test_mock_client.py --all` | `ALL PASS` 8/8, exit 0 |
| Dist package | `tools/make_release.sh` twice | `apksigner` verified; both APKs hash `a4b55a1b…`; `sha256sum -c` OK; idempotent |
| CI / emulator | GitHub Actions alpha.2 | **PENDING release lead after push** — not run/claimed. Earlier alpha.1 evidence archived in QA_REPORT |

## 3. Test suite breakdown (257 tests, 13 suites — all pass)

| Suite | Tests | Suite | Tests |
|---|---:|---|---:|
| AgentToolExecutorTest | 21 | TapSnapperTest (new) | 21 |
| AgentToolsTest | 7 | UiTreeTest | 24 |
| EchoGuardTest (new) | 20 | SettingsLogicTest | 20 |
| CaptureGeometryTest (new) | 31 | InkShapeTest | 23 |
| SafetyPolicyTest | 19 | LiveClientIntegrationTest | 5 |
| LiveProtocolTest | 29 (was 28) | ProtocolFixtureTest | 13 |
| AgentRuntimeTest | 24 | **Total** | **257** |

Coverage gap: no direct JVM tests for `AccessibilityWindowCapturer`, `AgentSession` capture/echo
wiring/fallback, `AudioOutput` drain/overflow tracker, `OverlayController.withInkHiddenIfNeeded`,
or `ScreenCaptureManager` rotation resize. These are static/device-verify only.

## 4. Bugfix verification (code + tests; no device run)

| Bug / hardening | Verified evidence |
|---|---|
| **HUD flicker** | `AgentSession.kt:709-794`: no `withOverlaysHidden` call (only legacy definition in `OverlayController.kt:323`); primary `AccessibilityWindowCapturer` (API 34+, capability check `72-83`, own/blocked window exclusion `61,337-343,391-408`, layer order `858-865`, required windows `262-291`, per-id ≥350 ms throttle `443-476,836`, timeout `835`, composite `172-211`, buffer cleanup `564-666,777-789`) → frames exclude HUD/ink without hiding anything. Fallback `AgentSession.kt:788` → `OverlayController.withInkHiddenIfNeeded` (`391-423`): hides only ink when `hasVisibleContent()` (`403`), 40 ms settle, restores on `NonCancellable + Main.immediate`; HUD never touched. |
| **Blocked-screen frames** | New capturer predicate excludes blocked-package app windows (`Capturer.kt:61,337-343`; `windowPackageName` `410-420`) wired from `AgentSession.kt:160-166` (`strictSafety && pkg != null && safetyPolicy.isBlockedPackage(pkg)`), covering split-screen blocked panes; plus existing strict-safety frame skip `AgentSession.kt:722` / `810-816`, action/UI-tree denial, and updated Accessibility disclosure (`strings.xml:8`, in APK). |
| **Echo / self-interruption** | `EchoGuard.kt` pure state machine (450 ms tail, 250 ms manual tail, 3 s/30 s watchdogs, 1 s/3 s drops, 3,200-byte silence; `421-442`) with 20 tests; mic callback sends `SILENT_CHUNK` when gated (`AgentSession.kt:169-195`), 100 ms ticker (`649-667`), interrupted/drop handling (`425-475,499-507`), `turnComplete`/IN_PROGRESS (`510-537`), `applyGateDecision` downgrades drained IN_PROGRESS SPEAKING→THINKING (`685-693`), manual `toggleMute` interrupt (`263-306`); `AudioOutput` drain/overflow fix (`97-120,158-185`, overflow subtracts dropped duration `167-181`); `AudioInput` best-effort AEC/NS (`288-368`); VAD LOW/LOW 80/650/START_OF_ACTIVITY_INTERRUPTS (`LiveProtocol.kt:128-143`, `LiveProtocolTest` 29). |
| **Tap accuracy** | `TapSnapper.kt` pure chooser (28 dp near tolerance `46`, containing smallest-area/preference/tie-break `49-180`, 21 tests); `AgentAccessibilityService.smartTap` (`186-390`: ACTION_CLICK `click_node` → center gesture `gesture_center`; long-press duration gesture → `long_click_node` fallback; raw `gesture_raw`; actual coords/target/method; `[password]` redaction `727-731`); controller `tap`/`longPress` (`AndroidScreenController.kt:120-210`, success-only ripple `137-138/184-185`, payload `726-738`); unified full-display geometry (`CaptureGeometry`, `UiTree.collect` optional dims `134-146`, controller/service/Capturer/ScreenCaptureManager); defaults 1280/70 (`AppSettings.kt:48,52`, `Capturer.kt:90`, `ScreenCaptureManager.kt:579-584`); fallback rotation resize (`ScreenCaptureManager.kt:291-343`); prompt/tools updated (`SystemPrompt.kt:20-29,44-46`, `AgentTools.kt:47-48,80-81`; 13 tools/args unchanged). |

W27 audit P1 fixes all verified: overflow deadline, fallback defaults/rotation, interrupt UI
THINKING, success-only tap/long-press ripples, prompt wording, dead `frameRequested` removed
(0 occurrences; scheduling via `lastFrameSentAt`/retry at `AgentSession.kt:709-758`), capturer
NewApi lint resolved (0 errors; 4 `UseRequiresApi` warnings remain).

## 5. Residuals / release notes for decision

**Open W27 P2 residuals:** screenshot `errorCode` never classified (`Capturer.kt:520-524,829`;
one 5 s cooldown `AgentSession.kt:783`); >6 window selection can drop active/focused system UI
(`Capturer.kt:422-436`); mid-batch rotation bounds not rechecked (`Capturer.kt:126,172-211`);
`tapText` ripples before success (`AndroidScreenController.kt:567-569`); prompt 468 words > 420
design target (test cap 480); long-press uses 24 dp while tool/prompt text says 28 dp; tolerance
clamped 24–96 px (`705-717`); no JVM tests for Android-dependent paths.

**Alpha.1 P1 carryovers (not introduced here, not waived):** API key still in WebSocket URL query
`?key=` (`LiveProtocol.kt:49`, `LiveClient.kt:116`); no `ask_confirmation`/code confirmation gate
(`AgentTools.kt:18-34`, `SystemPrompt.kt:55-58`); in-flight tool cancellation does not abort a
running `executor.execute` (`AgentSession.kt:543-552,578-612,600`); synchronous audio/capture
joins in `terminate()` (`AgentSession.kt:835-886`); FGS unconditional microphone type
(`AgentForegroundService.kt:309-315`, `InlinedApi:312`, manifest text-only comment `22`);
loopback cleartext whitelist in main `network_security_config.xml:10-16`; null foreground package
frame-skip fails open (`AgentSession.kt:810-816`) and unknown-root windows bypass the new filter;
no audio focus. Reserved permissions (`ACCESS_NETWORK_STATE`, `MODIFY_AUDIO_SETTINGS`,
`WAKE_LOCK`) are lead-accepted low-risk; debug-only `PreviewActivity`; release build/signing not
inspected.

**New alpha.2 caveats:** voice barge-in intentionally disabled (manual Interrupt with 250 ms tail;
450 ms echo tail; silent gated PCM may bill input tokens; AEC/NS vendor-dependent); fallback
(<API 34/stale capability) includes HUD in frames and hides ink 40 ms when visible; window capture
needs API 34+ and possibly Accessibility toggle off/on after update.

**Docs consistency scan (W17/lead-owned; not edited by W19):** W17 docs correctly describe alpha.2
behavior (no stale 1024/60 or voice-barge-in claims), but flag:
- **Resolved by lead after this pass:** `OVERVIEW.md` no longer references removed
  `frameRequested`, uses actual method names (`click_node`/`long_click_node`), and reports the
  passed alpha.2 CI/emulator run; `README.md` links the alpha.2 QA addendum, cites ≈14.6 MB, and
  reports emulator scope accurately (alpha.2 run `49986972140`, screenshots in
  `docs/evidence/alpha2/`); `docs/quality/ALPHA2_SECURITY_GATE.md` carries a post-review hardening
  note for the disclosure and blocked-pane fixes (`strings.xml:8` + `Capturer.kt`);
  `docs/team/BUGFIX_SQUAD.md` outcome cites the final `a4b55a1b…` / 14,594,306 APK;
- **Historical note (pre-resolution):** `docs/quality/ALPHA2_SECURITY_GATE.md:21,23` pre-late-fix
  items (description/disclosure and split-screen blocked pane) were resolved by `strings.xml:8` +
  `Capturer.kt:337-343`;
- **Historical note (pre-resolution):** `docs/team/BUGFIX_SQUAD.md` outcome still cites a superseded pre-freeze hash/size and
  references alpha.2 CI/emulator evidence not yet produced.

## 6. Independent release QA checklist

| Gate | Status | Evidence |
|---|---|---|
| Unit tests 257/13 green on frozen tree | **PASS** | fresh `--rerun-tasks`, XML `05:45Z` |
| Debug assemble + canonical APK hash | **PASS** | 14,594,306 bytes, `a4b55a1b…`, lead clean build + W19 same hash |
| Lint 0 errors | **PASS** | 0 errors / 70 warnings / 4 hints |
| dist alpha.2 only + SHA256SUMS + signature | **PASS** | script twice, `sha256sum -c`, `apksigner` v2, cert `8de081ba…` |
| APK manifest/permissions/components/canTakeScreenshot/disclosure | **PASS (low-risk residuals)** | `aapt2`, `apkanalyzer`, `apksigner` |
| Secrets/test classes scan | **PASS** | 0 full-key regex hits; no test/mock classes in DEX; no keystores |
| Mock Live 8/8 | **PASS** | local protocol mock only |
| Alpha.2 GitHub Actions CI + emulator smoke | **PENDING release lead** | not run/claimed; no device tests |
| Physical-device alpha.2 retest of 3 fixes | **PENDING USER** | checklist `docs/QA_REPORT.md` §A2.9 |
| Live Gemini 4 Live session with real key | **PENDING USER** | no live key used |
| Release build/signing | **NOT VERIFIED** | debug only |

**Final:** use `docs/QA_REPORT.md` §A2.9 for the focused on-device retest (HUD/ink no-flicker on
API 34+, fallback HUD-visible/ink-only hide, >10 s speaker answer with no self-interruption, manual
mic/Interrupt tap, slow speech after tail, snapping/rotation/tap_text checks, split-screen blocked
window). Do not promote to beta/Play Store until disclosure, screenshot/blocklist edge cases,
confirmation gate, query-string key handling, and device/CI evidence are closed.
