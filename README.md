# DroidDive

[![CI](https://github.com/dimivelev/droiddive-android/actions/workflows/ci.yml/badge.svg)](https://github.com/dimivelev/droiddive-android/actions/workflows/ci.yml)

> **v0.1.0-alpha.3 — full rename to DroidDive.** The app was formerly Skydive for Android. This release renames the app, its Android package (`dev.droiddive.android`; debug `dev.droiddive.android.debug`), repository (`github.com/dimivelev/droiddive-android`), and release assets. Because the applicationId changed, **alpha.3 is a fresh install**: it does **not** update over the old alpha.2 app, and it does **not** carry over alpha.2's API key or settings. You can keep the old alpha.2 app installed side-by-side or uninstall it manually.

**Talk or type to your phone: a Gemini 4 Live agent sees your screen, answers aloud, draws click-through annotations over your apps, and can tap, swipe, type, and open apps for you — no PC, no root, no Shizuku.**

`Android 8.0+ (API 26)` · `Kotlin + Jetpack Compose` · `Gemini 4 Live (gemini-4-live)` · `Apache-2.0`

> **Status:** hackathon preview — **v0.1.0-alpha.3** (debug-signed, full-rename release). Independent open-source project — not affiliated with, sponsored by, or endorsed by OpenAI or Google. **"Runs on the phone" means the app runs on your phone, not that processing happens on it:** your mic audio and screen frames are sent to Google's Gemini API while you are live.

## Demo

A 45–55 second demo is scripted in [`docs/product/GO_TO_MARKET.md`](docs/product/GO_TO_MARKET.md); no recorded video is checked in yet. The storyboard:

| Time | On screen | What happens |
|---|---|---|
| 0–5 s | Start page → tap **Start talking** | The floating bar appears on top of the phone's apps. |
| 5–15 s | An app with a confusing error or settings page | You ask: "What does this error mean? What should I tap?" |
| 15–25 s | Ink overlay | The agent answers aloud and draws a box and an arrow around the right control. |
| 25–38 s | Messages app | You say: "Open Messages and text Alex I'm running 10 minutes late." The agent opens the app and types the text. |
| 38–48 s | Draft not sent; HUD | You stay in control: review the draft yourself, and press **End session** in the bar's menu or in the app when done. |
| 48–55 s | End card | HUD and ink vanish; mic, screen capture, and notification stop. |

**Emulator smoke check (Android 15, API 35):** GitHub Actions run [`50091708563`](https://github.com/dimivelev/droiddive-android/actions/runs/50091708563) at commit `4d57864` passed the build job and the Android 15 API 35 emulator smoke check for the alpha.3 DroidDive build — it launches and renders the first-run home screen. That check covers **launch and first-run UI only**; it does not exercise a live Gemini session, screen capture, audio, or Accessibility actions. **No physical-device run and no live-key session has been verified by the maintainers for alpha.3.** Timings and full evidence: [`docs/QA_REPORT.md`](docs/QA_REPORT.md) and [`docs/RELEASE_NOTES.md`](docs/RELEASE_NOTES.md).

| First launch (`1 of 5 ready`) | After adb-grantable permissions (`3 of 5 ready`) |
|---|---|
| ![DroidDive first-run home screen on Android 15 emulator](docs/evidence/alpha3/emulator-home.png) | ![DroidDive home screen after granting microphone and permissions](docs/evidence/alpha3/emulator-ready.png) |

*DroidDive on an Android 15 (API 35) emulator — alpha.3 launch/first-run UI smoke only.*

## What's new in v0.1.0-alpha.3

Alpha.3 is the **full DroidDive rename**, with the alpha.2 bug fixes carried forward:

- **Everything is DroidDive now.** App name, launcher label, Dive Helmet Droid icon, in-app brand mark, HUD and notification text, system prompt, Android package/namespace (`dev.droiddive.android`), preferences (`droiddive_prefs`), Keystore alias (`droiddive_api_key_v1`), repository (`dimivelev/droiddive-android`), release assets, and docs are DroidDive. The notification channel is `droiddive_live` ("DroidDive live session").
- **Fresh install, not an update.** The new applicationId (`dev.droiddive.android`; debug `dev.droiddive.android.debug`) gives DroidDive a separate app identity. It cannot install over the old alpha.2 app and does not inherit alpha.2's API key, settings, or permissions. Keep old alpha.2 installed side-by-side or uninstall it manually, then set up DroidDive fresh (key, microphone, overlay, notifications, Accessibility).
- **No HUD flicker on Android 14+ (from alpha.2).** With Accessibility enabled, DroidDive captures visible app windows through `AccessibilityService.takeScreenshotOfWindow` and composites them onto a full-display frame. The HUD and ink are never hidden and don't appear in frames. On Android 8–13, or when that capability is unavailable or stale, DroidDive falls back to MediaProjection: the HUD **stays visible** (it may appear in frames; the model is told to ignore it) and only ink is briefly hidden when annotations or ripples are on screen.
- **No self-interruption; interrupting is manual (from alpha.2).** While DroidDive is speaking, the microphone uplink carries silent PCM (and platform echo cancellation/noise suppression run where available), so speaker echo cannot trigger the server's voice detection. Server VAD is tuned lower/slower (LOW sensitivity, 80 ms prefix, 650 ms silence). **To cut in, tap the mic button in the HUD or on Home** — while DroidDive speaks it becomes **Interrupt** (cyan stop icon, "Tap mic to interrupt"): playback stops, the rest of that reply is dropped, and after a 250 ms tail you can speak. When DroidDive is quiet, the same button mutes or unmutes. Talking over the agent is intentionally not used for barge-in.
- **More accurate taps (from alpha.2).** Frame defaults are **1280 px long side / JPEG quality 70** (configurable). `tap` and `long_press` snap to the nearest visible clickable/editable/checkable Accessibility control within about 28 dp (24 dp for long-press), preferring an accessibility click or a tap at the control's center, and report the actual coordinates and target back to the model. A ripple is drawn at the actual hit point. All tap, UI-tree, gesture, and capture paths share one full-display geometry.

The 13 tool names and their arguments are unchanged. Alpha.3 is still a debug-signed preview; exact copy may differ slightly between builds.

## What it does

- **Live voice conversation with Gemini 4 Live** (`models/gemini-4-live` over the Live API WebSocket `BidiGenerateContent`): stream microphone audio in, hear the model answer out loud, and read live captions.
- **Sees your screen** at up to **1 JPEG frame per second** (defaults 1280 px long side, JPEG quality 70). On Android 14+ with Accessibility enabled, frames come from Accessibility window capture and exclude the HUD and ink; Android 8–13 or capability-missing devices fall back to MediaProjection screen capture (HUD stays visible and may appear in frames).
- **Talks without interrupting itself; you control the floor:** an echo gate sends silent PCM instead of live mic audio while DroidDive speaks, with tuned server VAD and best-effort AEC/noise suppression. Tap the **mic / Interrupt** button (HUD or Home; cyan stop icon) to stop playback, drop the rest of that reply, and speak after a brief 250 ms tail. When DroidDive is quiet, the same button mutes/unmutes.
- **Operates the phone via Accessibility:** tap by label (`tap_text`) or coordinates, long-press, swipe/scroll, type into the focused field, press Back/Home/Recents/notification keys, open apps or `http(s)` URLs, and read the UI tree. `tap`/`long_press` automatically snap to nearby controls and report what they actually hit.
- **Draws click-through ink annotations** over other apps — boxes, circles, arrows, text labels, and tap ripples that never block your touches.
- **Draggable floating HUD** with live state, captions, Mute/Interrupt, and **Stop task** while a task runs. Tap its words for the menu with **End session**; a persistent notification keeps **End session** one swipe away.
- **Typed input** when you can't talk out loud.
- **Conservative guardrails on by default:** encrypted API key, no key logging, a code-enforced blocklist for banking/payment/password-manager/system-settings/installer surfaces, no typing into password fields or card numbers, bounded tool calls, and instant Stop.

## How it works

```text
mic (16 kHz PCM; silent while DroidDive speaks)  +  screen (JPEG <= 1 FPS)  +  typed text
        │
        ▼  wss://generativelanguage.googleapis.com/.../BidiGenerateContent
  Gemini 4 Live  (models/gemini-4-live)
        │
        ├─ 24 kHz PCM audio + captions ─────► AudioTrack + HUD
        └─ tool calls ─► safety checks ─────► AccessibilityService / AppLauncher / ink overlay
```

A foreground service (`AgentForegroundService`) owns the session; the Compose UI, HUD, and notification all observe one process-wide `StateFlow` (`AgentRuntime`). Screen frames come from `AccessibilityWindowCapturer` (Android 14+, when available) or the `ScreenCaptureManager` MediaProjection fallback. The live notification uses channel `droiddive_live`. See [`docs/architecture/OVERVIEW.md`](docs/architecture/OVERVIEW.md) for the component diagram, threading model, session state machine, tool-call loop, echo gate, safety pipeline, and design decisions.

## Requirements

| Requirement | Detail |
|---|---|
| Phone | **Android 8.0+ (API 26+)**. **Android 14+ recommended** — flicker-free window capture and current foreground-service/capture behaviour. |
| Gemini API key | Your own key from [Google AI Studio](https://aistudio.google.com/apikey) with access to `gemini-4-live`. Per Google's docs a free tier is available; quotas, regions, and data-use terms are set by Google. |
| Network | Wi-Fi or mobile data. The app talks only to `generativelanguage.googleapis.com` over TLS. |
| Size | **14,595,516 bytes (≈14.6 MB)** for the alpha.3 debug APK; a release build is smaller. |
| Not required | PC, Mac, root, ADB, Shizuku, or a developer account. |

## Get the APK

**1. GitHub Releases (recommended).** Download the latest APK from [github.com/dimivelev/droiddive-android/releases](https://github.com/dimivelev/droiddive-android/releases) — direct link for this preview: [`v0.1.0-alpha.3` APK](https://github.com/dimivelev/droiddive-android/releases/download/v0.1.0-alpha.3/droiddive-0.1.0-alpha.3-debug.apk) (asset `droiddive-0.1.0-alpha.3-debug.apk`, also mirrored as `droiddive-debug.apk`, tag `v0.1.0-alpha.3`).

- **Verify the download:** alpha.3 debug APK is **14,595,516 bytes**, SHA-256 `378f851d132147e2e24fdfeebeb4372bc257b8cb67ee3564e345a6ec1fc0a525` (check against the release's `SHA256SUMS`; also recorded in [`docs/RELEASE_NOTES.md`](docs/RELEASE_NOTES.md)).
- **Installing alongside / replacing old alpha.2:** DroidDive has a new applicationId (`dev.droiddive.android.debug`), so it installs as a **separate app** — it does not update the old alpha.2 app in place. You can keep the old alpha.2 installed side-by-side or uninstall it manually. **Your old API key and settings are not carried over:** open DroidDive, paste your Gemini key again, and re-grant microphone, overlay, notifications, and Accessibility (on Android 13+ enable **DroidDive** under Downloaded apps, allowing restricted settings if prompted). The launcher now shows **DroidDive** with the Dive Helmet Droid icon.
- Hackathon builds are debug-signed previews: a debug build cannot be upgraded in place to a later release-signed build (uninstall first). If you are updating from an older DroidDive debug build signed with a different debug key and Android reports a **signature mismatch**, uninstall that older build first (that clears its saved key and settings).
- If no release asset is listed yet, use the CI artifact or build from source below.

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

The debug variant installs as `dev.droiddive.android.debug` with launcher label **DroidDive**, so it can coexist with a release install.

## 5-minute setup

1. **Get a Gemini API key.** Open <https://aistudio.google.com/apikey>, sign in, create a key, and copy it. A free-tier key works for trying the app; prefer a dedicated project with a quota cap, and avoid sensitive accounts on the free tier (see [Safety & privacy](#safety--privacy)).
2. **Install DroidDive** from Releases, the CI artifact, or `adb install -r ...` (above). Coming from the old alpha.2 app? DroidDive is a separate, fresh install — keep or uninstall old alpha.2 manually, and expect to enter your key and grant permissions again.
3. **Save your key.** DroidDive's first page takes you through the setup. Copy the key, come back and press **Paste**. You can change it later in **Settings**. It is encrypted with Android Keystore in DroidDive's own storage and never shown in full again.
4. **Grant the permissions** the setup asks for, one after the other:
   - **Microphone** — allow while using the app.
   - **Overlay ("Display over other apps" / "Appear on top")** — draws the HUD and ink over other apps.
   - **Accessibility** — enable **DroidDive** under *Downloaded apps* / *Installed apps* / *Installed services*. On Android 14+ this also enables flicker-free window capture (HUD kept out of frames). **Android 13+ sideload tip:** if the switch is greyed out with a "Restricted setting" notice, open **App info → ⋮ → Allow restricted settings**, then come back and enable Accessibility. *(If the HUD ever flickers on Android 14+, toggle DroidDive Accessibility off and on once and start a new session.)*
   - **Notifications** (Android 13+) — optional but recommended, so the Stop button stays in your notification shade.
5. **Press Start** and accept Android's screen-capture prompt (**Entire screen → Start now**). The prompt is shown every session (used for the MediaProjection fallback); the HUD pill appears on top of your apps.
6. **Talk or type.** Open any app and ask; or type in DroidDive. While DroidDive speaks, press **Interrupt** on the bar or in the app to cut in.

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

- **What leaves your phone:** while you are live, audio (live mic, or silent PCM while DroidDive speaks), downscaled screen frames (JPEG, ≤1 FPS, defaults 1280 px long side / quality 70), typed text, UI-tree summaries, and tool results go directly from your phone to Google's Gemini API. Frames come from Accessibility window capture on Android 14+ when available, otherwise from MediaProjection. There is **no developer server** and **no analytics**; DroidDive does not save frames or audio.
- **What stays on your phone:** the API key, encrypted at rest with Android Keystore (AES-256-GCM) and excluded from cloud backup and device transfer; app settings; in-memory captions/transcripts that are not written to storage. DroidDive stores its data only in its own app storage — the old alpha.2 app keeps its own data separately until you uninstall it.
- **Guardrails, not magic:** code-enforced blocklist for banking/payment/password-manager and system-settings/permission/installer surfaces (keep the **Strict safety** setting on), no typing into password fields or card numbers, bounded tool calls, and Stop always one tap away. With Strict safety on, frames from a blocklisted foreground app are not uploaded. Secure windows (`FLAG_SECURE`) capture as black. Prompt injection and an incomplete blocklist remain real limits — watch what the agent is doing, and don't use it for sensitive accounts. There is **no confirm-before-send card yet**: the model is asked to check with you before irreversible actions, but do sends, deletes, and payments yourself. Details: [`docs/security/SAFETY_RULES.md`](docs/security/SAFETY_RULES.md).
- **Google's terms apply:** on the Gemini API free tier, Google may use input and output (including your screen frames and audio) to improve its products, and human reviewers may read or annotate it. Use a paid-tier key or non-sensitive test content if that is not acceptable.
- **Stop:** **End session** in the menu of the floating bar (tap its words) or in the app, or in the notification, closes the connection and releases mic, screen capture, overlays, and the foreground service.

Read [`docs/PRIVACY.md`](docs/PRIVACY.md) for the full plain-language policy and [`docs/security/THREAT_MODEL.md`](docs/security/THREAT_MODEL.md) for the threat model.

## Known limitations

- **Not yet verified on a physical device or against a live Gemini session for alpha.3.** Automated evidence: **257 JVM tests across 13 suites** (protocol, settings, safety, echo gate, capture geometry, tap snapping, tool loop, protocol fixtures), lint/static checks, the debug build, and GitHub Actions run [`50091708563`](https://github.com/dimivelev/droiddive-android/actions/runs/50091708563) at commit `4d57864` (build + Android 15 API 35 emulator smoke). The emulator check covers **launch and first-run UI only**. The alpha.2 fixes (window capture and HUD exclusion, echo gate and manual interrupt, tap snapping) and the full rename still need a real-phone pass. See [`docs/QA_REPORT.md`](docs/QA_REPORT.md) for lint details, evidence, and the active on-device checklist.
- **Capture fallback changes what the model sees.** On Android 14+ with Accessibility enabled (and the screenshot capability granted), frames are composited from app windows and exclude the HUD and ink — nothing is hidden, so nothing flickers. On Android 8–13, or if that capability is unavailable/stale, DroidDive falls back to MediaProjection: the HUD stays visible and may appear in frames (the model is told to ignore it), and only ink is briefly hidden when annotations/ripples are on screen. If the HUD ever flickers on Android 14+, confirm Accessibility is enabled for **DroidDive** and toggle DroidDive off/on once in Android Settings → Accessibility to refresh the capability.
- **Manual interrupt, not voice barge-in.** While DroidDive speaks, the mic uplink carries silent PCM so speaker echo can't make the agent interrupt itself. You cannot cut in by talking over it — tap the mic/Interrupt button (HUD or Home). Device echo cancellation/noise suppression are best-effort and vary by phone; a brief 250 ms tail follows an interrupt.
- **Tap snapping is heuristic.** `tap`/`long_press` snap to the nearest visible clickable/editable/checkable (or long-clickable) control within ~28 dp (~24 dp for long-press) and report the actual coordinates/target; taps far from any control are sent raw. Dense or overlapping layouts can still snap to the wrong control — ask by label (`tap_text`) when possible.
- **1 FPS vision.** The model sees at most one screenshot per second (new frames are sent as early as the budget allows after tool calls or typed messages), so fast animations and transient popups can be missed, and coordinates can be slightly stale.
- **One session at a time, no automatic reconnect.** If the connection drops or the server closes an idle session after 120 seconds, the session ends and you tap **Start talking** again.
- **Long-lived API key on the device.** This sideload MVP keeps your Gemini key encrypted on the phone and sends it directly to Google. Production apps should mint short-lived ephemeral tokens from a backend instead. Use a key restricted to the Generative Language API, with quota limits, and revoke it in AI Studio if needed.
- **Secure windows appear black.** Apps using `FLAG_SECURE` (banking, password managers, DRM video such as Netflix) produce blank frames or are skipped and are not readable or operable.
- **OEM battery killers.** Xiaomi/HyperOS, Samsung, Huawei, and others may stop the session or block overlays in the background unless you allow autostart, unrestricted battery, and background pop-up windows.
- **Free-tier data use.** Gemini's free tier may use your content to improve Google's products (see above).
- **Guardrails are conservative, not a guarantee.** The blocklist can't cover every app (for example web banking inside a browser), and prompt injection via on-screen text is not a solved problem. The blocklist can be switched off by disabling **Strict safety** in Settings — leave it on.
- **No confirmation card yet.** The model is instructed to confirm before sending, deleting, paying, calling, or installing, but this preview does not yet enforce a separate confirm step in code or UI. Do those actions yourself.
- **Not affiliated with OpenAI or Google.** DroidDive is an independent project name; "Skydive" (OpenAI), "ChatGPT", "Gemini", "Google AI Studio", and Android are trademarks of their owners.

## Development

```text
app/src/main/
├── java/dev/droiddive/android/   Kotlin sources
│   ├── MainActivity.kt, ui/      Compose UI: Home, Settings, Onboarding, BrandMark, theme (DroidDiveApp/Theme)
│   ├── service/                  AgentForegroundService, AgentSession (orchestrator), NotificationHelper
│   │                             (notification channel droiddive_live)
│   ├── protocol/                 LiveMessages, LiveProtocol, LiveClient (BidiGenerateContent over WebSocket)
│   ├── audio/                    AudioInput (16 kHz PCM in, best-effort AEC/NS, thread droiddive-audio-in),
│   │                             AudioOutput (24 kHz out, drain tracking, thread droiddive-audio-out)
│   ├── capture/                  AccessibilityWindowCapturer + CaptureGeometry (API 34+ primary),
│   │                             ScreenCaptureManager (MediaProjection fallback)
│   ├── control/                  ScreenController, AndroidScreenController, TapSnapper, AgentAccessibilityService,
│   │                             AppLauncher, UiTree, SafetyPolicy
│   ├── agent/                    AgentToolCatalog, SystemPrompt, AgentToolExecutor, EchoGuard (echo-gate state)
│   ├── overlay/                  OverlayController, HudOverlayView, InkOverlayView, InkShape
│   ├── runtime/                  AgentRuntime (StateFlow UI state)
│   └── data/                     AppSettings (defaults 1280 px / JPEG 70), SettingsStore (droiddive_prefs), KeystoreCipher
└── res/                          DroidDive identity + theme resources
    ├── drawable/ic_droiddive_mark.xml      In-app DroidDive BrandMark (Dive Helmet Droid)
    ├── drawable/ic_stat_droiddive.xml      Flat notification status-bar icon
    ├── drawable/ic_launcher_foreground.xml, ic_launcher_background.xml   Adaptive launcher foreground/background
    ├── mipmap-anydpi-v26/ic_launcher.xml, ic_launcher_round.xml          Adaptive launcher icon (also monochrome)
    └── xml/accessibility_service_config.xml, network_security_config.xml, backup_rules.xml, data_extraction_rules.xml
app/src/test/java/dev/droiddive/android/   JVM JUnit4 tests (13 suites, 257 tests: protocol, tools, prompt,
                                           safety, settings, EchoGuard, TapSnapper, CaptureGeometry, runtime, ink, …)
docs/                                      product, technical, architecture, brand, security, quality, team
tools/                                     mock_live_server.py, fixtures/, verify.sh, build_apk.sh
```

Common commands:

```bash
./gradlew :app:testDebugUnitTest     # JVM unit tests (no API key or network needed)
./gradlew :app:lintDebug             # Android lint
./gradlew :app:assembleDebug         # debug APK
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Protocol tests can run against the mock Live server — see [`docs/technical/MOCK_SERVER.md`](docs/technical/MOCK_SERVER.md) and `tools/mock_live_server.py`. Design notes: alpha.2 fixes in [`docs/technical/CAPTURE_NO_FLICKER.md`](docs/technical/CAPTURE_NO_FLICKER.md), [`docs/technical/AUDIO_ECHO_FIX.md`](docs/technical/AUDIO_ECHO_FIX.md), [`docs/technical/TAP_ACCURACY_FIX.md`](docs/technical/TAP_ACCURACY_FIX.md); build details in [`docs/BUILD.md`](docs/BUILD.md).

| Document | What's inside |
|---|---|
| [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md) | Step-by-step setup, fresh install, HUD, interrupting, safety rules, troubleshooting table |
| [`docs/FAQ.md`](docs/FAQ.md) | Common questions (rename, old alpha.2, cost, privacy, Accessibility, flicker, interrupt, snapping, models) |
| [`docs/PRIVACY.md`](docs/PRIVACY.md) | What data goes where, and how to control it |
| [`docs/architecture/OVERVIEW.md`](docs/architecture/OVERVIEW.md) | Components, threading, state machine, echo gate, capture path, tap snapping, ADRs |
| [`docs/RELEASE_NOTES.md`](docs/RELEASE_NOTES.md) | Release notes, asset names, and checksums |
| [`docs/QA_REPORT.md`](docs/QA_REPORT.md) | Build, test, emulator smoke evidence and on-device checklist |
| [`docs/technical/LIVE_API_SPEC.md`](docs/technical/LIVE_API_SPEC.md) | Gemini 4 Live wire contract |
| [`docs/technical/ANDROID_PLATFORM_SPEC.md`](docs/technical/ANDROID_PLATFORM_SPEC.md) | Android capture, audio, overlay, FGS rules |
| [`docs/technical/AGENT_PROMPT_AND_TOOLS.md`](docs/technical/AGENT_PROMPT_AND_TOOLS.md) | System prompt, tool schemas, result envelopes |
| [`docs/quality/QA_PLAN.md`](docs/quality/QA_PLAN.md) | Automated and on-device verification plan |
| [`docs/security/THREAT_MODEL.md`](docs/security/THREAT_MODEL.md) | Assets, threats, mitigations, residual risks |
| [`docs/product/PRD.md`](docs/product/PRD.md) | Product requirements |

## Brand

DroidDive's alpha.3 identity replaces the old parachute mark with the **Dive Helmet Droid**: a friendly off-white dive-helmet droid with bright cyan goggle lenses and ear nubs, nested into a bold signal-orange plunge arrowhead over deep-water sonar rings and rising bubbles. It reads at 48 px, survives Android's monochrome themed-icon treatment (transparent visor cut-out), and is used across the adaptive launcher icon, the flat status-bar notification icon (`ic_stat_droiddive.xml`), and the in-app BrandMark (`ic_droiddive_mark.xml`).

![DroidDive icon — Dive Helmet Droid preview sheet](docs/brand/droiddive-icon-preview.png)

- Full icon preview sheet: [`docs/brand/droiddive-icon-preview.png`](docs/brand/droiddive-icon-preview.png) · 512 px icon: [`docs/brand/droiddive-icon-512.png`](docs/brand/droiddive-icon-512.png)
- Brand guide (concept, voice, palette, icon specs): [`docs/brand/BRAND.md`](docs/brand/BRAND.md)

## Credits & license

**Apache License 2.0** — see the [`LICENSE`](LICENSE) file.

The Sofia Sans fonts in the app are under the [SIL Open Font License 1.1](app/src/main/assets/licenses/SofiaSans-OFL.txt); see [`NOTICE`](NOTICE).

Inspired by OpenAI's Skydive for macOS and the open-source Gemini Live and computer-use community, including Freefall, spacedive, and Skydive-Mobile. DroidDive was formerly named Skydive for Android. This is an independent project and is not affiliated with, sponsored by, or endorsed by OpenAI, Google, or those projects.
