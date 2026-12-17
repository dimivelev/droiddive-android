# Skydive Android — v0.1.0-alpha.1 Release Notes

Release date: 2026-12-17
Build type: **debug-signed preview** (`applicationId dev.skydive.android.debug`, APK versionName
`0.1.0-debug`, `versionCode 1`)
License: Apache-2.0 · Independent open-source project (not affiliated with OpenAI or Google)

> **Preview status:** this is an early alpha/hackathon preview for sideloading and hands-on testing.
> It is **debug-signed**, has no in-place upgrade path to a future release-signed build, and has
> known limitations listed below. Final local verification passed: 184/184 JVM tests, **0 lint
> errors** (61 warnings / 4 hints), mock Live server 8/8, final APK built and checksummed. GitHub
> Actions run `49974988011` (commit `1ef30d2`) passed both the build job and an **Android 15 (API 35)
> emulator smoke test**: the app launches cleanly (1.67 s), renders the onboarding home screen with
> zero `FATAL EXCEPTION` lines, and updates its checklist from 1 of 5 to 3 of 5 after adb-grantable
> permissions — screenshots in `docs/evidence/emulator-2026-12-17/`. **Physical-device testing and
> a live Gemini 4 Live cloud session are still pending** (see `docs/QA_REPORT.md` §6).

## Highlights

- **Standalone on-phone Gemini 4 Live agent** — no PC, root, ADB, or Shizuku required for normal
  use. Everything runs on the Android phone and connects directly to Google's Gemini Live API.
- **Live voice + screen + action loop** — talks and listens with continuous 16 kHz PCM mic input,
  24 kHz PCM audio replies, barge-in interruption, and live captions; sees the screen as JPEG
  frames at up to 1 FPS via MediaProjection; operates the phone through Accessibility.
- **Click-through ink overlay** — draws boxes, circles, arrows, labels, and tap ripples over other
  apps without intercepting touches.
- **Floating HUD + persistent Stop** — draggable pill with state, captions, mute/unmute, and Stop;
  notification actions provide a second Stop path.
- **Safety guardrails on by default** — API key encrypted at rest with Android Keystore
  AES-256-GCM, blocked banking/payment/password-manager/system-settings/permission/installer
  surfaces (actions and UI-tree reads are denied, and while Strict safety is on screen frames from
  a blocked foreground app are skipped), password-field and card-number protection, bounded tool
  calls, strict schema validation, and instant Stop. (Guardrails are not a guarantee — see Known
  limitations.)
- **Onboarding in the app** — API key, microphone, overlay, Accessibility, notifications,
  per-session screen-capture consent, then one-tap **Go Live**.

## What's included

| Feature | Summary |
|---|---|
| Model / protocol | `models/gemini-4-live` over `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` (BidiGenerateContent v1beta WebSocket) |
| Audio in | 16 kHz mono PCM16 microphone capture (~100 ms chunks), mute, released on stop |
| Audio out | 24 kHz mono PCM16 playback via AudioTrack, barge-in flush, queue bounded |
| Screen input | MediaProjection consent each session; downscaled JPEG (default max long side 1024, quality 60), capped at 1 FPS; `FLAG_SECURE` windows appear black |
| Tools (13) | `tap`, `long_press`, `swipe`, `scroll`, `type_text`, `press_key`, `open_app`, `open_url`, `wait`, `get_ui_tree`, `tap_text`, `draw_annotation`, `clear_annotations` |
| Overlay | Click-through ink view + interactive HUD overlay (`TYPE_APPLICATION_OVERLAY`, Android 12+ opacity compliant), hidden briefly during screenshot capture |
| Service | Foreground service with `mediaProjection|microphone` types, notification channel with mute/Stop/open actions, cleanup on task removal |
| Settings | Voice, thinking level, screen FPS, JPEG quality/frame size, proactive video, strict safety, custom instructions; API key stored only as Keystore ciphertext and excluded from backup/device transfer |
| Build | Kotlin 2.5.0, Jetpack Compose Material 3, minSdk 26, targetSdk/compileSdk 37 (`android-37.1`), AGP 9.5.3, Gradle 9.9.4 |

## Requirements

- **Android 8.0 or newer (API 26+).** **Android 14+ (API 34+) is recommended** — it is the tested
  design target for foreground-service ordering and screen-capture behavior.
- A **Google Gemini API key** with access to `gemini-4-live`, created at
  <https://aistudio.google.com/apikey>. A free-tier key works for trying the app; prefer a
  dedicated project with a quota cap, and do not use a free-tier key on sensitive screens/accounts.
- Wi-Fi or mobile data while live.
- No PC, root, Shizuku, or developer account needed for normal use.

## Install (sideload from GitHub Release)

1. Download **`skydive-android-0.1.0-alpha.1-debug.apk`** from the GitHub Releases page (or
   `skydive-android-debug.apk`; both are identical). Verify the SHA-256 checksum below against
   `SHA256SUMS` from the release.
2. On the phone, open the downloaded APK (Downloads/Files app). When Android asks, allow
   **Install unknown apps** for the app doing the install (browser or file manager):
   *Settings → Apps → Special app access → Install unknown apps*.
3. If an older debug build with a different signature is installed, uninstall **Skydive** first
   (this clears its stored key/settings). The debug preview installs as a separate package,
   `dev.skydive.android.debug`, and cannot be upgraded in place to a future release-signed build.
4. Open **Skydive** and complete the setup checklist below.
5. Optional ADB alternative:
   ```bash
   adb install -r skydive-android-0.1.0-alpha.1-debug.apk
   adb shell am start -n dev.skydive.android.debug/dev.skydive.android.MainActivity
   ```

### Android 13+ “Restricted settings” tip (Accessibility)

Sideloaded apps are blocked from enabling Accessibility until you allow it:

1. Open **Settings → Apps → Skydive** (or long-press the app icon → **App info**).
2. Tap the **⋮** menu (top right) → **Allow restricted settings** and confirm.
3. Go back to **Settings → Accessibility → Downloaded apps → Skydive** and turn it on.

You can switch Accessibility off at any time. Skydive only acts through it while a live session is
running.

## API key and permissions setup

1. **Connect to Gemini** — Open Skydive → **Settings** (or the Home checklist) → paste your Gemini
   API key → Save. The key must start with `AIza`, be 20–200 characters, and contain no spaces.
   It is encrypted with Android Keystore AES-256-GCM on the device, masked in the UI, never logged,
   and excluded from backup/device transfer. Never share your key or commit it anywhere.
2. **Microphone** — allow while using the app (needed for voice and for Go Live).
3. **Display over other apps** — allow so the HUD pill and ink annotations can appear over other
   apps (some phones call this *Appear on top*).
4. **Accessibility** — enable **Skydive** under Downloaded apps / Installed services (see the
   Restricted settings tip above if the switch is greyed out).
5. **Notifications** (Android 13+) — recommended, so the live notification with **Stop** stays in
   your shade. The HUD Stop still works without notifications.
6. **Go Live** — tap **Go Live** on Home and accept Android's screen-capture prompt each session
   (**Entire screen → Start now**; Android 14+ lets you pick a single app). The foreground
   notification appears before capture, then the HUD shows Connecting → Live.
7. **Talk or type** — open any app and ask; use the type control when you can't speak out loud.
   Tap **Stop** on the HUD or notification (or **End Session** on Home) to end immediately.

**Data disclosure:** while live, microphone audio, downscaled screen frames, typed text, UI-tree
summaries, and tool results are sent directly from your phone to Google's Gemini API. There is no
developer server and no analytics. On the Gemini API **free tier**, Google may use input/output to
improve products and human reviewers may read or annotate it. Use a paid-tier key or non-sensitive
test content if that is not acceptable. See `docs/PRIVACY.md` and `docs/security/THREAT_MODEL.md`.

## Checksums and signing

Distribution files in `dist/`:

- `skydive-android-0.1.0-alpha.1-debug.apk` — **14,603,833 bytes** (~13.93 MiB)
- `skydive-android-debug.apk` — identical copy
- `SHA256SUMS` — checksums for both filenames (regenerated for the final APK; `sha256sum -c` OK)

- **Final tested/release asset SHA-256 (2026-12-17):**
  `056711e526883c2277dc6dda15597a3a4c371999b666de59d78c4e4bc4505e43`

This is the final local artifact hash and matches both APKs listed in `dist/SHA256SUMS`. If the
asset is ever rebuilt, regenerate `dist/SHA256SUMS` and update this value.

Signature: debug-signed with the standard Android debug certificate (APK Signature Scheme v2,
RSA 2048); certificate SHA-256
`8de081ba8b7fe8122be5ff8479e4943d1402045f91629ac89cd17b57222953a0`. Because this is a generic
debug key, it is **not** a trusted release identity; verify the APK checksum instead. Build
provenance: `tools/make_release.sh` copies `app/build/outputs/apk/debug/app-debug.apk`, verifies
it with `apksigner`, and writes `dist/SHA256SUMS`.

## Verification status

- **Automated JVM tests:** 10 suites, **184/184 tests pass** (0 failures/errors/skipped), final
  `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` run green (also verified by
  W19's earlier fresh `--rerun-tasks` run with the same 184-test count).
- **GitHub Actions CI:** run `49971419513` at commit `7111b21` **succeeded** (build job); run
  `49974988011` at commit `1ef30d2` (`workflow_dispatch`) **succeeded** for both the build job (184
  tests, lint, `assembleDebug`, APK artifact) and the optional best-effort API 35 emulator smoke
  job (`tools/emulator_smoke.sh`): install, cold launch 1.67 s, clean home screen, zero
  `FATAL EXCEPTION` lines, adb-grantable permissions applied, relaunch 1.72 s, checklist 1→3 of 5
  ready. CI's APK is debug-signed on the runner with an ephemeral key and differs from the release
  asset hash above.
- **Mock Live server:** 8/8 client scenarios pass (`tools/test_mock_client.py --all`).
- **APK inspection:** package `dev.skydive.android.debug`, minSdk 26, targetSdk 37, v2 debug
  signature valid, `allowBackup=false`, `usesCleartextTraffic=false`, no real API keys/AIza-shaped
  secrets in DEX/resources, no `MockWebServer` classes defined.
- **Blocked-screen frame skip:** verified in source — `AgentSession.runFrameLoop` skips frame
  capture/upload while Strict safety is on and the foreground package matches the SafetyPolicy
  blocklist (`AgentSession.kt:503-509, 538-544`), in addition to existing action/UI-tree denial.
- **Lint:** `lintDebug` completes with **0 errors**, 61 warnings, 4 hints. The earlier
  `MissingPermission` finding is fixed with `@SuppressLint("MissingPermission")` on
  `AudioInput.createRecord` (`AudioInput.kt:224-227`) — see `docs/QA_REPORT.md` §1.3.
- **Reserved permissions:** `ACCESS_NETWORK_STATE`, `MODIFY_AUDIO_SETTINGS`, and `WAKE_LOCK` are
  declared and kept by lead decision for planned network-state UI, audio routing/focus, and
  wake-lock hardening — low-risk residual, not a blocker for this preview.
- **Not yet verified:** physical-device runtime (mic/speaker, MediaProjection, Accessibility
  gestures, overlay touch pass-through, live Keystore round-trip, FGS ordering, barge-in), a real
  Gemini 4 Live cloud session with a live API key, and a release-signed build. The Android 15
  emulator smoke test covers launch/UI/onboarding only. Use the checklist in `docs/QA_REPORT.md` §6.

## Known limitations

- **Debug-signed preview:** not suitable as a long-term install or Play Store submission; cannot be
  upgraded in place to a release-signed build. Google Play restricts AccessibilityService use, so
  v0.1 is intended for GitHub Releases/open-source sideloading.
- **No code-enforced confirmation card yet:** the model is instructed to ask before sending,
  deleting, paying, calling, or installing, but there is no separate confirm step in code or UI.
  Do those actions yourself.
- **Long-lived API key on the device:** encrypted with Android Keystore, but a rooted/compromised
  device can still use it on-device. Use a restricted key with quota limits, and revoke it in AI
  Studio if needed. Production apps should use short-lived ephemeral tokens from a backend.
- **API key currently travels in the WebSocket URL query** (`?key=`) in this alpha instead of an
  `x-goog-api-key` header — a known P1 residual tracked in `docs/quality/POST_FIX_REVIEW.md`.
- **Guardrails are not a guarantee:** the package blocklist covers many banking/payment/wallet,
  crypto, password-manager, Settings, permission-controller, installer, and Play Store apps, and
  while Strict safety is on frames from a blocked foreground app are skipped as well as actions and
  UI-tree reads. It is still heuristic — unknown/new apps and web banking inside a browser are not
  blocked. Prompt injection via on-screen text is an unsolved problem; keep Strict safety on and
  watch what the agent is doing.
- **Tool cancellation/stop edges:** server `toolCallCancellation` currently suppresses the response
  but does not abort an already-running gesture; Stop/teardown performs audio joins on the caller
  thread (see post-fix review). Tap **Stop** if anything unexpected is happening.
- **1 FPS vision, brief overlay flicker:** the model sees at most one screen frame per second, and
  HUD/ink briefly hide during capture so they are not sent to Gemini.
- **No automatic reconnect; one session at a time.** If the connection drops or the Live API closes
  an idle session after ~120 seconds, start a new session with **Go Live**.
- **Secure windows appear black:** `FLAG_SECURE` apps (banking, password managers, DRM video) are
  not readable or operable.
- **Free-tier data use:** Gemini's free tier may use content to improve Google's products and
  human reviewers may read it; do not use free-tier keys on sensitive data.
- **OEM battery restrictions:** Xiaomi/HyperOS, Samsung, Huawei, OnePlus/Oppo/Realme/Vivo and others
  may stop background sessions or block overlays unless autostart/battery-unrestricted/background
  pop-up permissions are granted. See `docs/USER_GUIDE.md` troubleshooting.
- **Accessibility sideload restrictions:** Android 13+ requires “Allow restricted settings” before
  the Accessibility switch can be enabled for a sideloaded APK.
- **Trademarks:** Skydive, ChatGPT, Gemini, Google AI Studio, and Android are trademarks of their
  respective owners. This project is independent and not affiliated with, endorsed by, or
  sponsored by OpenAI or Google LLC. See `NOTICE`.

## Credits

Built by the 26-member Skydive Android team (1 CEO, 5 project managers, and 20 worker agents
covering build/CI, manifest/resources, settings/key storage, Live protocol, audio, screen capture,
Accessibility, system control, overlay/ink, home UI, settings/onboarding UI, agent tools/prompt,
safety, session orchestration, protocol fixtures/mock server, QA automation/static audit, user and
developer docs, brand/theme, service/notification, and release/integration QA).

Powered by open-source software: Kotlin, Jetpack Compose / Material 3, AndroidX, OkHttp,
kotlinx.serialization, kotlinx.coroutines, and JUnit (with OkHttp MockWebServer for tests only).
Built on Google's Gemini Live API (`gemini-4-live`).

## License

Licensed under the **Apache License, Version 2.0**. See [`LICENSE`](../LICENSE) and
[`NOTICE`](../NOTICE) for copyright, attribution, and trademark disclaimers.

Related docs: [`README.md`](../README.md) · [`docs/USER_GUIDE.md`](USER_GUIDE.md) ·
[`docs/FAQ.md`](FAQ.md) · [`docs/PRIVACY.md`](PRIVACY.md) ·
[`docs/QA_REPORT.md`](QA_REPORT.md) · [`docs/quality/POST_FIX_REVIEW.md`](quality/POST_FIX_REVIEW.md) ·
[`docs/security/THREAT_MODEL.md`](security/THREAT_MODEL.md) · [`docs/BUILD.md`](BUILD.md)
