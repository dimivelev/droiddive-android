# Skydive for Android

[![CI](https://github.com/dimivelev/skydive-android/actions/workflows/ci.yml/badge.svg)](https://github.com/dimivelev/skydive-android/actions/workflows/ci.yml)

**Talk or type to your phone: a Gemini 4 Live agent sees your screen, answers aloud, draws click-through annotations over your apps, and can tap, swipe, type, and open apps for you — no PC, no root, no Shizuku.**

`Android 8.0+ (API 26)` · `Kotlin + Jetpack Compose` · `Gemini 4 Live (gemini-4-live)` · `Apache-2.0`

> **Status:** hackathon preview — **v0.1.0-alpha.2** (debug-signed, bugfix release). Independent open-source project — not affiliated with, sponsored by, or endorsed by OpenAI or Google. **"Runs on the phone" means the app runs on your phone, not that processing happens on it:** your mic audio and screen frames are sent to Google's Gemini API while you are live.

## Demo

A 45–55 second demo is scripted in [`docs/product/GO_TO_MARKET.md`](docs/product/GO_TO_MARKET.md); no recorded video is checked in yet. The storyboard:

| Time | On screen | What happens |
|---|---|---|
| 0–5 s | Home → tap **Go Live** | HUD pill appears on top of the phone's apps. |
| 5–15 s | An app with a confusing error or settings page | You ask: "What does this error mean? What should I tap?" |
| 15–25 s | Ink overlay | The agent answers aloud and draws a box and an arrow around the right control. |
| 25–38 s | Messages app | You say: "Open Messages and text Alex I'm running 10 minutes late." The agent opens the app and types the text. |
| 38–48 s | Draft not sent; HUD | You stay in control: review the draft yourself, and tap **Stop** (or **End Session** on Home) when done. |
| 48–55 s | End card | HUD and ink vanish; mic, screen capture, and notification stop. |

**Verified on an Android 15 emulator (GitHub Actions, API 35 Pixel 6 AVD):** the app launches
cleanly (1.67 s, zero `FATAL EXCEPTION` lines), renders the first-run home screen, and reacts to
permission grants (checklist advances from 1 of 5 to 3 of 5 ready after adb-grantable permissions).
That smoke test covers **launch and first-run UI only**. The live cloud/capture/audio loop, and the
alpha.2 fixes below, have **not** been verified on a physical device or against a live Gemini
session by the maintainers — that still needs a real phone + Gemini API key. See
[`docs/QA_REPORT.md`](docs/QA_REPORT.md) for the alpha.2 QA addendum and archived alpha.1 report.

| First launch (`1 of 5 ready`) | After adb-grantable permissions (`3 of 5 ready`) |
|---|---|
| ![Skydive first-run home screen on Android 15 emulator](docs/evidence/emulator-2026-12-17/emulator-home.png) | ![Skydive home screen after granting microphone and permissions](docs/evidence/emulator-2026-12-17/emulator-ready.png) |

*Emulator screenshots from the alpha.1 launch/UI smoke test (illustrative; the first-run screen is unchanged in alpha.2).*

## What's new in v0.1.0-alpha.2

Alpha.2 fixes the three issues reported from running alpha.1 on a real phone:

- **No more HUD flicker (Android 14+).** On Android 14+ with Accessibility enabled, Skydive now captures the visible app windows through `AccessibilityService.takeScreenshotOfWindow` and composites them onto a full-display frame. The HUD and ink are never hidden and do not appear in frames. On Android 8–13, or when that capability is unavailable or stale, Skydive falls back to MediaProjection: the HUD **stays visible** (it may appear in frames; the model is told to ignore it) and only ink is briefly hidden when annotations or ripples are on screen. **After updating on Android 14+**, if the HUD still flickers or Settings shows the capture note, toggle Accessibility off and on once so Skydive refreshes its screenshot capability.
- **The agent no longer interrupts itself; interrupting is manual.** While Skydive is speaking, the microphone uplink is replaced with silent PCM (and platform echo cancellation/noise suppression are enabled where available), so speaker echo cannot trigger the server's voice detection. Server VAD is tuned lower/slower (LOW sensitivity, 80 ms prefix, 650 ms silence). **To cut in, tap the mic button in the HUD or on Home** — while Skydive speaks it becomes **Interrupt** (cyan stop icon, "Tap mic to interrupt"): playback stops, the rest of that reply is dropped, and after a 250 ms tail you can speak. When Skydive is quiet, the same button mutes or unmutes. Talking over the agent is intentionally not used for barge-in.
- **More accurate taps.** Frame defaults are now **1280 px long side / JPEG quality 70** (still configurable). `tap` and `long_press` snap to the nearest visible clickable/editable/checkable Accessibility control within about 28 dp (24 dp for long-press), preferring an accessibility click or a tap at the control's center, and report the actual coordinates and target back to the model. A ripple is drawn at the actual hit point. All tap, UI-tree, gesture, and capture paths share one full-display geometry.

## What it does

- **Live voice conversation with Gemini 4 Live** (`models/gemini-4-live` over the Live API WebSocket `BidiGenerateContent`): stream microphone audio in, hear the model answer out loud, and read live captions.
- **Sees your screen** at up to **1 JPEG frame per second** (defaults 1280 px long side, JPEG quality 70). On Android 14+ with Accessibility enabled, frames come from Accessibility window capture and exclude the HUD and ink; Android 8–13 or capability-missing devices fall back to MediaProjection screen capture (HUD stays visible and may appear in frames).
- **Talks without interrupting itself; you control the floor:** an echo gate sends silent PCM instead of live mic audio while Skydive speaks, with tuned server VAD and best-effort AEC/noise suppression. Tap the **mic / Interrupt** button (HUD or Home; cyan stop icon) to stop playback, drop the rest of that reply, and speak after a brief 250 ms tail. When Skydive is quiet, the same button mutes/unmutes.
- **Operates the phone via Accessibility:** tap by label (`tap_text`) or coordinates, long-press, swipe/scroll, type into the focused field, press Back/Home/Recents/notification keys, open apps or `http(s)` URLs, and read the UI tree. `tap`/`long_press` automatically snap to nearby controls and report what they actually hit.
- **Draws click-through ink annotations** over other apps — boxes, circles, arrows, text labels, and tap ripples that never block your touches.
- **Draggable floating HUD** with live state, captions, mic/Interrupt, and a one-tap **Stop** button; a persistent notification keeps Stop one swipe away.
- **Typed input** when you can't talk out loud.
- **Conservative guardrails on by default:** encrypted API key, no key logging, a code-enforced blocklist for banking/payment/password-manager/system-settings/installer surfaces, no typing into password fields or card numbers, bounded tool calls, and instant Stop.

## How it works

```text
mic (16 kHz PCM; silent while Skydive speaks)  +  screen (JPEG <= 1 FPS)  +  typed text
        │
        ▼  wss://generativelanguage.googleapis.com/.../BidiGenerateContent
  Gemini 4 Live  (models/gemini-4-live)
        │
        ├─ 24 kHz PCM audio + captions ─────► AudioTrack + HUD
        └─ tool calls ─► safety checks ─────► AccessibilityService / AppLauncher / ink overlay
```

A foreground service (`AgentForegroundService`) owns the session; the Compose UI, HUD, and notification all observe one process-wide `StateFlow` (`AgentRuntime`). Screen frames come from `AccessibilityWindowCapturer` (Android 14+, when available) or the `ScreenCaptureManager` MediaProjection fallback. See [`docs/architecture/OVERVIEW.md`](docs/architecture/OVERVIEW.md) for the component diagram, threading model, session state machine, tool-call loop, echo gate, safety pipeline, and design decisions.

## Requirements

| Requirement | Detail |
|---|---|
| Phone | **Android 8.0+ (API 26+)**. **Android 14+ recommended** — flicker-free window capture and current foreground-service/capture behaviour. |
| Gemini API key | Your own key from [Google AI Studio](https://aistudio.google.com/apikey) with access to `gemini-4-live`. Per Google's docs a free tier is available; quotas, regions, and data-use terms are set by Google. |
| Network | Wi-Fi or mobile data. The app talks only to `generativelanguage.googleapis.com` over TLS. |
| Size | Roughly 10–20 MB (the alpha.2 debug APK is ≈14.6 MB; a release build is smaller). |
| Not required | PC, Mac, root, ADB, Shizuku, or a developer account. |

## Get the APK

**1. GitHub Releases (recommended).** Download the latest APK from [github.com/dimivelev/skydive-android/releases](https://github.com/dimivelev/skydive-android/releases) — direct link for this preview: [`v0.1.0-alpha.2` APK](https://github.com/dimivelev/skydive-android/releases/download/v0.1.0-alpha.2/skydive-android-0.1.0-alpha.2-debug.apk). Hackathon builds are debug-signed previews: a debug build cannot be upgraded in place to a later release-signed build (uninstall first). Verify the published `SHA256SUMS` before installing — release notes and checksums are linked from the release page and [`docs/RELEASE_NOTES.md`](docs/RELEASE_NOTES.md). If no release exists yet, use the CI artifact or build from source below.

**2. CI artifact.** The GitHub Actions workflow builds the debug APK and uploads it as an artifact on the repository's **Actions** tab.

**3. Build from source.** You need JDK 17 or newer (CI uses JDK 21) and the Android SDK with platform `android-37.1` and build-tools `37.0.0`.

```bash
JAVA_HOME=/path/to/jdk \
ANDROID_HOME=/path/to/android-sdk \
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Install it with:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug variant installs as `dev.skydive.android.debug`, so it can coexist with a release install.

## 5-minute setup

1. **Get a Gemini API key.** Open <https://aistudio.google.com/apikey>, sign in, create a key, and copy it. A free-tier key works for trying the app; prefer a dedicated project with a quota cap, and avoid sensitive accounts on the free tier (see [Safety & privacy](#safety--privacy)).
2. **Install the app** from Releases, the CI artifact, or `adb install -r ...` (above).
3. **Save your key.** Open **Settings** in the app (or follow the setup checklist), paste the key, and save. It is encrypted with Android Keystore and never shown in full again.
4. **Grant the permissions** the checklist links to:
   - **Microphone** — allow while using the app.
   - **Overlay ("Display over other apps" / "Appear on top")** — draws the HUD and ink over other apps.
   - **Accessibility** — enable **Skydive** under *Downloaded apps* / *Installed apps* / *Installed services*. On Android 14+ this also enables flicker-free window capture (HUD kept out of frames). **Android 13+ sideload tip:** if the switch is greyed out with a "Restricted setting" notice, open **App info → ⋮ → Allow restricted settings**, then come back and enable Accessibility. **After updating the app on Android 14+**, toggle Accessibility off and on once if the HUD still flickers or Settings shows the capture note.
   - **Notifications** (Android 13+) — optional but recommended, so the Stop button stays in your notification shade.
5. **Tap Go Live** on Home and accept Android's screen-capture prompt (**Entire screen → Start now**). The prompt is still shown every session (used for the MediaProjection fallback); the HUD pill appears on top of your apps.
6. **Talk or type.** Open any app and ask; or use the type-instead control to send a written message. While Skydive speaks, tap the mic/Interrupt button (HUD or Home) to cut in.

Full walkthrough and fixes: [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md).

## Try saying

- "What does this screen mean?"
- "Show me where to tap to turn off notifications for this group."
- "Tap the Save button in this form." *(uses label-based tapping and snapping)*
- "Read this message to me."
- "Open the Clock app and start a 5-minute timer."
- "Circle the button I should press next."
- "Summarize this page and tell me what to do next."

## Safety & privacy

- **What leaves your phone:** while you are live, audio (live mic, or silent PCM while Skydive speaks), downscaled screen frames (JPEG, ≤1 FPS, defaults 1280 px long side / quality 70), typed text, UI-tree summaries, and tool results go directly from your phone to Google's Gemini API. Frames come from Accessibility window capture on Android 14+ when available, otherwise from MediaProjection. There is **no developer server** and **no analytics**; Skydive does not save frames or audio.
- **What stays on your phone:** the API key, encrypted at rest with Android Keystore (AES-256-GCM) and excluded from cloud backup and device transfer; app settings; in-memory captions/transcripts that are not written to storage.
- **Guardrails, not magic:** code-enforced blocklist for banking/payment/password-manager and system-settings/permission/installer surfaces (keep the **Strict safety** setting on), no typing into password fields or card numbers, bounded tool calls, and Stop always one tap away. With Strict safety on, frames from a blocklisted foreground app are not uploaded. Secure windows (`FLAG_SECURE`) capture as black. Prompt injection and an incomplete blocklist remain real limits — watch what the agent is doing, and don't use it for sensitive accounts. There is **no confirm-before-send card yet**: the model is asked to check with you before irreversible actions, but do sends, deletes, and payments yourself. Details: [`docs/security/SAFETY_RULES.md`](docs/security/SAFETY_RULES.md).
- **Google's terms apply:** on the Gemini API free tier, Google may use input and output (including your screen frames and audio) to improve its products, and human reviewers may read or annotate it. Use a paid-tier key or non-sensitive test content if that is not acceptable.
- **Stop:** HUD **Stop**, the notification's **Stop**, or **End Session** on Home closes the connection and releases mic, screen capture, overlays, and the foreground service.

Read [`docs/PRIVACY.md`](docs/PRIVACY.md) for the full plain-language policy and [`docs/security/THREAT_MODEL.md`](docs/security/THREAT_MODEL.md) for the threat model.

## Known limitations

- **Not yet verified on a physical device or against a live Gemini session for alpha.2.** Automated checks cover 257 JVM tests (protocol, echo gate, capture geometry, tap snapping, safety, settings), lint (0 errors), and the debug build; alpha.2 GitHub Actions run [`49986972140`](https://github.com/dimivelev/skydive-android/actions/runs/49986972140) passed both the build job and the Android 15 emulator smoke test (clean launch/relaunch, first-run UI, 0 fatal exceptions; screenshots in [`docs/evidence/alpha2/`](docs/evidence/alpha2/)). Emulator coverage is launch/first-run UI only; live audio, screen capture, snapping, overlays, and Keystore still need a real-phone pass. See [`docs/QA_REPORT.md`](docs/QA_REPORT.md) for the alpha.2 QA addendum, archived alpha.1 report, and on-device checklist.
- **Capture fallback changes what the model sees.** On Android 14+ with Accessibility enabled (and the screenshot capability granted), frames are composited from app windows and exclude the HUD and ink — nothing is hidden, so nothing flickers. On Android 8–13, or if that capability is unavailable/stale, Skydive falls back to MediaProjection: the HUD stays visible and may appear in frames (the model is told to ignore it), and only ink is briefly hidden when annotations/ripples are on screen. If the HUD still flickers on Android 14+ after updating, toggle Accessibility off/on once to refresh the capability.
- **Manual interrupt, not voice barge-in.** While Skydive speaks, the mic uplink carries silent PCM so speaker echo can't make the agent interrupt itself. You cannot cut in by talking over it — tap the mic/Interrupt button (HUD or Home). Device echo cancellation/noise suppression are best-effort and vary by phone; a brief 250 ms tail follows an interrupt.
- **Tap snapping is heuristic.** `tap`/`long_press` snap to the nearest visible clickable/editable/checkable (or long-clickable) control within ~28 dp (~24 dp for long-press) and report the actual coordinates/target; taps far from any control are sent raw. Dense or overlapping layouts can still snap to the wrong control — ask by label (`tap_text`) when possible.
- **1 FPS vision.** The model sees at most one screenshot per second (new frames are sent as early as the budget allows after tool calls or typed messages), so fast animations and transient popups can be missed, and coordinates can be slightly stale.
- **One session at a time, no automatic reconnect.** If the connection drops or the server closes an idle session after 120 seconds, the session ends and you tap **Go Live** again.
- **Long-lived API key on the device.** This sideload MVP keeps your Gemini key encrypted on the phone and sends it directly to Google. Production apps should mint short-lived ephemeral tokens from a backend instead. Use a key restricted to the Generative Language API, with quota limits, and revoke it in AI Studio if needed.
- **Secure windows appear black.** Apps using `FLAG_SECURE` (banking, password managers, DRM video such as Netflix) produce blank frames or are skipped and are not readable or operable.
- **OEM battery killers.** Xiaomi/HyperOS, Samsung, Huawei, and others may stop the session or block overlays in the background unless you allow autostart, unrestricted battery, and background pop-up windows.
- **Free-tier data use.** Gemini's free tier may use your content to improve Google's products (see above).
- **Guardrails are conservative, not a guarantee.** The blocklist can't cover every app (for example web banking inside a browser), and prompt injection via on-screen text is not a solved problem. The blocklist can be switched off by disabling **Strict safety** in Settings — leave it on.
- **No confirmation card yet.** The model is instructed to confirm before sending, deleting, paying, calling, or installing, but this preview does not yet enforce a separate confirm step in code or UI. Do those actions yourself.
- **Not affiliated with OpenAI or Google.** "Skydive", "ChatGPT", "Gemini", "Google AI Studio", and Android are trademarks of their owners.

## Development

```text
app/src/main/java/dev/skydive/android/
├── MainActivity.kt, ui/   Compose UI: Home, Settings, Onboarding, theme
├── service/               AgentForegroundService, AgentSession (orchestrator), NotificationHelper
├── protocol/              LiveMessages, LiveProtocol, LiveClient (BidiGenerateContent over WebSocket)
├── audio/                 AudioInput (16 kHz PCM in, best-effort AEC/NS), AudioOutput (24 kHz out, drain tracking)
├── capture/               AccessibilityWindowCapturer + CaptureGeometry (API 34+ primary),
│                          ScreenCaptureManager (MediaProjection fallback)
├── control/               ScreenController, AndroidScreenController, TapSnapper, AgentAccessibilityService,
│                          AppLauncher, UiTree, SafetyPolicy
├── agent/                 AgentToolCatalog, SystemPrompt, AgentToolExecutor, EchoGuard (echo-gate state)
├── overlay/               OverlayController, HudOverlayView, InkOverlayView, InkShape
├── runtime/               AgentRuntime (StateFlow UI state)
└── data/                  AppSettings (defaults 1280 px / JPEG 70), SettingsStore, KeystoreCipher
app/src/test/java/dev/skydive/android/   JVM JUnit4 tests (protocol, tools, prompt, safety, settings,
                                         EchoGuard, TapSnapper, CaptureGeometry, runtime, ink, …)
docs/                                     product, technical, architecture, security, quality, team
tools/                                    mock_live_server.py, fixtures/, verify.sh, build_apk.sh, emulator_smoke.sh
```

Common commands:

```bash
./gradlew :app:testDebugUnitTest     # JVM unit tests (no API key or network needed)
./gradlew :app:lintDebug             # Android lint
./gradlew :app:assembleDebug         # debug APK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Protocol tests can run against the mock Live server — see [`docs/technical/MOCK_SERVER.md`](docs/technical/MOCK_SERVER.md) and `tools/mock_live_server.py`. Design notes for the alpha.2 fixes: [`docs/technical/CAPTURE_NO_FLICKER.md`](docs/technical/CAPTURE_NO_FLICKER.md), [`docs/technical/AUDIO_ECHO_FIX.md`](docs/technical/AUDIO_ECHO_FIX.md), [`docs/technical/TAP_ACCURACY_FIX.md`](docs/technical/TAP_ACCURACY_FIX.md).

| Document | What's inside |
|---|---|
| [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md) | Step-by-step setup, HUD, interrupting, safety rules, troubleshooting table |
| [`docs/FAQ.md`](docs/FAQ.md) | Common questions (cost, privacy, Accessibility, flicker, interrupt, snapping, models) |
| [`docs/PRIVACY.md`](docs/PRIVACY.md) | What data goes where, and how to control it |
| [`docs/architecture/OVERVIEW.md`](docs/architecture/OVERVIEW.md) | Components, threading, state machine, echo gate, capture path, tap snapping, ADRs |
| [`docs/RELEASE_NOTES.md`](docs/RELEASE_NOTES.md) | Release notes and checksums |
| [`docs/QA_REPORT.md`](docs/QA_REPORT.md) | Build, test, emulator smoke evidence and on-device checklist |
| [`docs/technical/LIVE_API_SPEC.md`](docs/technical/LIVE_API_SPEC.md) | Gemini 4 Live wire contract |
| [`docs/technical/ANDROID_PLATFORM_SPEC.md`](docs/technical/ANDROID_PLATFORM_SPEC.md) | Android capture, audio, overlay, FGS rules |
| [`docs/technical/AGENT_PROMPT_AND_TOOLS.md`](docs/technical/AGENT_PROMPT_AND_TOOLS.md) | System prompt, tool schemas, result envelopes |
| [`docs/quality/QA_PLAN.md`](docs/quality/QA_PLAN.md) | Automated and on-device verification plan |
| [`docs/security/THREAT_MODEL.md`](docs/security/THREAT_MODEL.md) | Assets, threats, mitigations, residual risks |
| [`docs/product/PRD.md`](docs/product/PRD.md) | Product requirements |

## Credits & license

**Apache License 2.0** — see the [`LICENSE`](LICENSE) file.

Inspired by OpenAI's Skydive for macOS and the open-source Gemini Live and computer-use community, including Freefall, spacedive, and Skydive-Mobile. This is an independent project and is not affiliated with, sponsored by, or endorsed by OpenAI, Google, or those projects.
