# Skydive for Android

[![CI](https://github.com/dimivelev/skydive-android/actions/workflows/ci.yml/badge.svg)](https://github.com/dimivelev/skydive-android/actions/workflows/ci.yml)

**Talk or type to your phone: a Gemini 4 Live agent sees your screen, answers aloud, draws click-through annotations over your apps, and can tap, swipe, type, and open apps for you — no PC, no root, no Shizuku.**

`Android 8.0+ (API 26)` · `Kotlin + Jetpack Compose` · `Gemini 4 Live (gemini-4-live)` · `Apache-2.0`

> **Status:** hackathon preview (`0.1.0`, debug-signed). Independent open-source project — not affiliated with, sponsored by, or endorsed by OpenAI or Google. **"Runs on the phone" means the app runs on your phone, not that processing happens on it:** your mic audio and screen frames are sent to Google's Gemini API while you are live.

## Demo

A 45–55 second demo is scripted in [`docs/product/GO_TO_MARKET.md`](docs/product/GO_TO_MARKET.md); no recorded video is checked in yet. The storyboard:

| Time | On screen | What happens |
|---|---|---|
| 0–5 s | Home → tap **Go Live** | HUD pill appears on top of the phone's apps. |
| 5–15 s | An app with a confusing error or settings page | You ask: "What does this error mean? What should I tap?" |
| 15–25 s | Ink overlay | The agent answers aloud and draws a box and an arrow around the right control. |
| 25–38 s | Messages app | You say: "Open Messages and text Alex I'm running 10 minutes late." The agent opens the app and types the text. |
| 38–48 s | Draft not sent; HUD | You stay in control: sensitive actions need your explicit approval (or are refused in this preview). Tap **Stop**. |
| 48–55 s | End card | HUD and ink vanish; mic, screen capture, and notification stop. |

**Verified on an Android 15 emulator (GitHub Actions, API 35 Pixel 6 AVD):** the app launches
cleanly (1.67 s, zero `FATAL EXCEPTION` lines), renders the first-run home screen, and reacts to
permission grants (checklist advances from 1 of 5 to 3 of 5 ready after adb-grantable permissions).
The live cloud/capture/audio loop still needs a real phone + Gemini API key — see
[`docs/QA_REPORT.md`](docs/QA_REPORT.md#16-android-15-emulator-smoke-test-github-actions-run-49974988011).

| First launch (`1 of 5 ready`) | After adb-grantable permissions (`3 of 5 ready`) |
|---|---|
| ![Skydive first-run home screen on Android 15 emulator](docs/evidence/emulator-2026-12-17/emulator-home.png) | ![Skydive home screen after granting microphone and permissions](docs/evidence/emulator-2026-12-17/emulator-ready.png) |

## What it does

- **Live voice conversation with Gemini 4 Live** (`models/gemini-4-live` over the Live API WebSocket `BidiGenerateContent`): stream microphone audio in, hear the model answer out loud, and read live captions.
- **Sees your screen** through Android MediaProjection at up to **1 JPEG frame per second** (downscaled, default 1024 px long side, JPEG quality 60).
- **Speaks with barge-in:** start talking while the model is speaking and playback stops so it can answer your new question.
- **Operates the phone via Accessibility:** tap by coordinates or visible label, long-press, swipe/scroll, type into the focused field, press Back/Home/Recents/notification keys, open apps or `http(s)` URLs, and read the UI tree.
- **Draws click-through ink annotations** over other apps — boxes, circles, arrows, text labels, and tap ripples that never block your touches.
- **Draggable floating HUD** with live state, captions, mute/unmute, and a one-tap **Stop** button; a persistent notification keeps Stop one swipe away.
- **Typed input** when you can't talk out loud.
- **Conservative guardrails on by default:** encrypted API key, no key logging, a code-enforced blocklist for banking/payment/password-manager/system-settings/installer surfaces, no typing into password fields or card numbers, bounded tool calls, and instant Stop.

## How it works

```text
mic (16 kHz PCM)  +  screen (JPEG <= 1 FPS)  +  typed text
        │
        ▼  wss://generativelanguage.googleapis.com/.../BidiGenerateContent
  Gemini 4 Live  (models/gemini-4-live)
        │
        ├─ 24 kHz PCM audio + captions ─────► AudioTrack + HUD
        └─ tool calls ─► safety checks ─────► AccessibilityService / AppLauncher / ink overlay
```

A foreground service (`AgentForegroundService`) owns the session; the Compose UI, HUD, and notification all observe one process-wide `StateFlow` (`AgentRuntime`). See [`docs/architecture/OVERVIEW.md`](docs/architecture/OVERVIEW.md) for the component diagram, threading model, session state machine, tool-call loop, safety pipeline, and design decisions.

## Requirements

| Requirement | Detail |
|---|---|
| Phone | **Android 8.0+ (API 26+)**. **Android 14+ recommended** (current target behaviour, including foreground-service ordering for screen capture). |
| Gemini API key | Your own key from [Google AI Studio](https://aistudio.google.com/apikey) with access to `gemini-4-live`. Per Google's docs a free tier is available; quotas, regions, and data-use terms are set by Google. |
| Network | Wi-Fi or mobile data. The app talks only to `generativelanguage.googleapis.com` over TLS. |
| Size | Roughly 10–20 MB (the debug APK was ≈14 MB at the time of writing; a release build is smaller). |
| Not required | PC, Mac, root, ADB, Shizuku, or a developer account. |

## Get the APK

**1. GitHub Releases (recommended).** Download the latest APK from [github.com/dimivelev/skydive-android/releases](https://github.com/dimivelev/skydive-android/releases) — direct link for this preview: [`v0.1.0-alpha.1` APK](https://github.com/dimivelev/skydive-android/releases/download/v0.1.0-alpha.1/skydive-android-0.1.0-alpha.1-debug.apk). Hackathon builds are debug-signed previews: a debug build cannot be upgraded in place to a later release-signed build (uninstall first). Verify the published `SHA256SUMS` before installing (checksum and size are in [`docs/QA_REPORT.md`](docs/QA_REPORT.md) and [`docs/RELEASE_NOTES.md`](docs/RELEASE_NOTES.md)). If no release exists yet, use the CI artifact or build from source below.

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
   - **Accessibility** — enable **Skydive** under *Downloaded apps* / *Installed apps* / *Installed services*. **Android 13+ sideload tip:** if the switch is greyed out with a "Restricted setting" notice, open **App info → ⋮ → Allow restricted settings**, then come back and enable Accessibility.
   - **Notifications** (Android 13+) — optional but recommended, so the Stop button stays in your notification shade.
5. **Tap Go Live** on Home and accept Android's screen-capture prompt (**Entire screen → Start now**). The HUD pill appears on top of your apps.
6. **Talk or type.** Open any app and ask; or use the type-instead control to send a written message.

Full walkthrough and fixes: [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md).

## Try saying

- "What does this screen mean?"
- "Show me where to tap to turn off notifications for this group."
- "Read this message to me."
- "Open the Clock app and start a 5-minute timer."
- "Circle the button I should press next."
- "Summarize this page and tell me what to do next."

## Safety & privacy

- **What leaves your phone:** while you are live, microphone audio (16 kHz PCM), downscaled screen frames (JPEG, ≤1 FPS), typed text, UI-tree summaries, and tool results go directly from your phone to Google's Gemini API. There is **no developer server** and **no analytics**.
- **What stays on your phone:** the API key, encrypted at rest with Android Keystore (AES-256-GCM) and excluded from cloud backup and device transfer; app settings; in-memory captions/transcripts that are not written to storage.
- **Guardrails, not magic:** code-enforced blocklist for banking/payment/password-manager and system-settings/permission/installer surfaces (keep the **Strict safety** setting on), no typing into password fields or card numbers, bounded tool calls, and Stop always one tap away. Secure windows (`FLAG_SECURE`) capture as black. Prompt injection and an incomplete blocklist remain real limits — watch what the agent is doing, and don't use it for sensitive accounts. There is **no confirm-before-send card yet**: the model is asked to check with you before irreversible actions, but do sends, deletes, and payments yourself. Details: [`docs/security/SAFETY_RULES.md`](docs/security/SAFETY_RULES.md).
- **Google's terms apply:** on the Gemini API free tier, Google may use input and output (including your screen frames and audio) to improve its products, and human reviewers may read or annotate it. Use a paid-tier key or non-sensitive test content if that is not acceptable.
- **Stop:** HUD **Stop**, the notification's **Stop**, or **End Session** on Home closes the connection and releases mic, screen capture, overlays, and the foreground service.

Read [`docs/PRIVACY.md`](docs/PRIVACY.md) for the full plain-language policy and [`docs/security/THREAT_MODEL.md`](docs/security/THREAT_MODEL.md) for the threat model.

## Known limitations

- **Not yet verified on a physical device inside the build sandbox.** This build was compiled and unit-tested in an environment with no KVM and no real phone; audio routing, screen capture, Accessibility, overlays, and Keystore need a real-device pass. See `docs/QA_REPORT.md` when available.
- **Overlays briefly hide on each frame.** The HUD and ink are made invisible for a moment while a screenshot is taken, so they don't appear in the frame sent to Gemini. Expect a brief flicker at the capture rate.
- **1 FPS vision.** The model sees at most one screenshot per second, so fast animations and transient popups can be missed, and coordinates can be slightly stale.
- **One session at a time, no automatic reconnect.** If the connection drops or the server closes an idle session after 120 seconds, the session ends and you tap **Go Live** again.
- **Long-lived API key on the device.** This sideload MVP keeps your Gemini key encrypted on the phone and sends it directly to Google. Production apps should mint short-lived ephemeral tokens from a backend instead. Use a key restricted to the Generative Language API, with quota limits, and revoke it in AI Studio if needed.
- **Secure windows appear black.** Apps using `FLAG_SECURE` (banking, password managers, DRM video such as Netflix) produce blank frames and are not readable or operable.
- **OEM battery killers.** Xiaomi/HyperOS, Samsung, Huawei, and others may stop the session or block overlays in the background unless you allow autostart, unrestricted battery, and background pop-up windows.
- **Free-tier data use.** Gemini's free tier may use your content to improve Google's products (see above).
- **Guardrails are conservative, not a guarantee.** The blocklist can't cover every app (for example web banking inside a browser), and prompt injection via on-screen text is not a solved problem. The blocklist can be switched off by disabling **Strict safety** in Settings — leave it on.
- **No confirmation card yet.** The model is instructed to confirm before sending, deleting, paying, calling, or installing, but this preview does not yet enforce a separate confirm step in code or UI. Do those actions yourself.
- **Not affiliated with OpenAI or Google.** "Skydive", "ChatGPT", "Gemini", "Google AI Studio", and Android are trademarks of their owners.

## Development

```text
app/src/main/java/dev/skydive/android/
├── MainActivity.kt, ui/   Compose UI: Home, Settings, Onboarding, theme
├── service/               AgentForegroundService, AgentSession, NotificationHelper, ServiceContract
├── protocol/              LiveMessages, LiveProtocol, LiveClient (BidiGenerateContent over WebSocket)
├── audio/                 AudioInput (16 kHz PCM in), AudioOutput (24 kHz PCM out, barge-in flush)
├── capture/               ScreenCaptureManager (MediaProjection → JPEG)
├── control/               ScreenController, AndroidScreenController, AgentAccessibilityService,
│                          AppLauncher, UiTree, SafetyPolicy
├── agent/                 AgentToolCatalog, SystemPrompt, AgentToolExecutor
├── overlay/               OverlayController, HudOverlayView, InkOverlayView, InkShape
├── runtime/               AgentRuntime (StateFlow UI state)
└── data/                  AppSettings, SettingsStore, KeystoreCipher
app/src/test/java/dev/skydive/android/   JVM JUnit4 tests (protocol, tools, prompt, safety, settings, …)
docs/                                     product, technical, architecture, security, quality, team
tools/                                    mock_live_server.py, fixtures/, verify.sh, build_apk.sh (when present)
```

Common commands:

```bash
./gradlew :app:testDebugUnitTest     # JVM unit tests (no API key or network needed)
./gradlew :app:lintDebug             # Android lint
./gradlew :app:assembleDebug         # debug APK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Protocol tests can run against the mock Live server — see [`docs/technical/MOCK_SERVER.md`](docs/technical/MOCK_SERVER.md) and `tools/mock_live_server.py`.

| Document | What's inside |
|---|---|
| [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md) | Step-by-step setup, HUD, safety rules, troubleshooting table |
| [`docs/FAQ.md`](docs/FAQ.md) | Common questions (cost, privacy, Accessibility, models, languages) |
| [`docs/PRIVACY.md`](docs/PRIVACY.md) | What data goes where, and how to control it |
| [`docs/architecture/OVERVIEW.md`](docs/architecture/OVERVIEW.md) | Components, threading, state machine, tool loop, ADRs |
| [`docs/technical/LIVE_API_SPEC.md`](docs/technical/LIVE_API_SPEC.md) | Gemini 4 Live wire contract |
| [`docs/technical/ANDROID_PLATFORM_SPEC.md`](docs/technical/ANDROID_PLATFORM_SPEC.md) | Android capture, audio, overlay, FGS rules |
| [`docs/technical/AGENT_PROMPT_AND_TOOLS.md`](docs/technical/AGENT_PROMPT_AND_TOOLS.md) | System prompt, tool schemas, result envelopes |
| [`docs/quality/QA_PLAN.md`](docs/quality/QA_PLAN.md) | Automated and on-device verification plan |
| [`docs/security/THREAT_MODEL.md`](docs/security/THREAT_MODEL.md) | Assets, threats, mitigations, residual risks |
| [`docs/product/PRD.md`](docs/product/PRD.md) | Product requirements and UX flows |

## Credits & license

**Apache License 2.0** — see the [`LICENSE`](LICENSE) file.

Inspired by OpenAI's Skydive for macOS and the open-source Gemini Live and computer-use community, including Freefall, spacedive, and Skydive-Mobile. This is an independent project and is not affiliated with, sponsored by, or endorsed by OpenAI, Google, or those projects.
