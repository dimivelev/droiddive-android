# DroidDive — FAQ

Short, honest answers to the questions we get most. For setup steps see [`USER_GUIDE.md`](USER_GUIDE.md); for data handling see [`PRIVACY.md`](PRIVACY.md).

> **New in v0.1.0-alpha.3: the full rename to DroidDive.** The app was formerly Skydive for Android; its Android package (`dev.droiddive.android`; debug `dev.droiddive.android.debug`), repository (`github.com/dimivelev/droiddive-android`), release assets, and docs are now DroidDive. Because the package ID changed, **alpha.3 is a fresh install** — it does not update the old alpha.2 app and does not carry over its API key or settings. See [Q30](#30-why-is-it-called-droiddive) and [Q31](#31-updating-from-the-old-alpha2-app).

---

### 1. Is this OpenAI Skydive?

No. OpenAI's Skydive (December 2026) is a macOS feature inside ChatGPT. **DroidDive** is an independent, open-source Android app that recreates the core loop — see the screen, talk with you, annotate, and operate apps — using Google's Gemini 4 Live model and Android's own Accessibility and screen-capture APIs. It is not affiliated with, sponsored by, or endorsed by OpenAI or Google. The app was formerly named Skydive for Android as a nominative nod to OpenAI Skydive; v0.1.0-alpha.3 renames it **DroidDive** with its own package and identity. See [Q30](#30-why-is-it-called-droiddive).

### 2. Does it need a PC, root, ADB, or Shizuku?

No. Normal use needs only the phone and a Gemini API key. Everything runs on the phone: the foreground service, WebSocket client, screen capture, Accessibility actions, and overlays. (ADB is only one optional way to install the APK, and developers can use it for logs.)

### 3. Is it free?

The app is free and open source (Apache License 2.0). You pay Google for Gemini usage according to your API key's plan. Google's docs list a free tier for `gemini-4-live`; quotas, rate limits, and availability depend on your account and region. If you use a paid key, normal Gemini API pricing applies. The app has no accounts, subscriptions, ads, or in-app purchases.

### 4. Where does my data go?

Directly from your phone to Google's Gemini API (`generativelanguage.googleapis.com`) over an encrypted WebSocket. While a session is live, DroidDive sends microphone audio (live mic, or silent PCM while DroidDive is speaking so it can't trigger itself), downscaled screenshots (up to 1 frame per second; defaults 1280 px long side and JPEG quality 70), typed text, UI-tree text, and tool results to Gemini, and receives spoken audio, captions, and action requests. On Android 14+ with Accessibility enabled, screenshots are captured from app windows via Accessibility (excluding the DroidDive HUD and ink); on Android 8–13 or when that's unavailable, they come from MediaProjection screen sharing. DroidDive does not store screenshots or audio. There is **no developer server**, no analytics, and no developer-side storage. Your API key stays encrypted on the phone and is used only to authenticate to Google. Details: [`PRIVACY.md`](PRIVACY.md).

### 5. "Runs on the phone" — does that mean processing happens on-device?

No. "On-device" here means **no PC, Mac, or companion host is needed** — the app runs on your phone. Speech recognition, vision, reasoning, and voice generation all happen in Google's Gemini 4 Live model in the cloud. You need an internet connection and a Gemini API key.

### 6. Can it control any app?

Mostly, within limits. Through Android's AccessibilityService it can tap, long-press, swipe, scroll, type, press Back/Home, open apps, read the UI tree, and tap labeled controls in ordinary apps. Since alpha.2, plain `tap` and `long_press` also snap to the nearest visible control within about 28 dp (24 dp for long-press) and report the actual hit back to the model, so coordinate taps are much more forgiving. It **refuses** banking, payment, wallet, password-manager, system-settings, permission, and installer screens, and won't type into password fields or card numbers. Some apps also block screenshots (`FLAG_SECURE`), in which case DroidDive sees black and can't reliably help there. With **Strict safety** on (the default), frames from a blocklisted foreground app are not uploaded either.

### 7. Why does it refuse banking apps and system settings?

Those screens can move money or change security and permissions, where a misheard word or a stale screenshot could do real harm. The blocklist is enforced in the app's code — not just in the model's instructions — so neither a prompt-injection trick on a web page nor a spoken request can override it during a session. The agent can still *talk* you through those screens while you tap. The blocklist is a conservative guardrail, not a guarantee: it can't catch every sensitive app or web banking inside a browser, so stay attentive.

### 8. Why does it need Accessibility?

Android has no other supported way for an app to read the controls on screen and perform taps, swipes, and text entry in *other* apps. AccessibilityService is the same mechanism screen readers and switch-access tools use. On Android 14+ it also powers flicker-free screen capture via `takeScreenshotOfWindow`, which keeps the DroidDive HUD and ink out of the frames sent to Gemini. DroidDive uses Accessibility only while a live session is running, and you can turn it off in Settings at any time (without it, tool actions stop working and capture falls back to MediaProjection with the HUD visible in frames). Android shows a standard warning when you enable it — that's expected.

### 9. Why does it need overlay ("Display over other apps") permission?

The floating HUD pill (state, captions, mute, Stop) and the ink annotations (boxes, arrows, labels, tap ripples) must draw on top of whatever app you're using. Without the overlay permission, Android would only let DroidDive draw inside its own window, so there would be no HUD over other apps and no annotations. The ink layer is click-through: it never intercepts your touches.

### 10. Can it see Netflix, banking apps, or other secure screens?

No. Apps that set Android's `FLAG_SECURE` flag (most banking and password-manager apps, and DRM video apps like Netflix) make screenshots come out black or blank. DroidDive does not try to bypass this, and it won't act on those surfaces.

### 11. Does it work offline?

No. The model, speech recognition, and voice all run in Google's Gemini API, so you need an active internet connection for a live session. Settings and onboarding work offline, and the developer's unit tests run offline against a mock server, but the assistant itself does not.

### 12. Does it speak other languages?

Partly. The model is instructed to reply in the language you speak, so short conversation in other languages often works. However, the app's interface is English, there is no language picker in Settings yet, and the voice is conditioned on English (`en-US`) by default, so accent and pronunciation can be imperfect. Full multilingual UI and voice selection per language are on the roadmap.

### 13. How do I change the voice?

Open **Settings** and tap **It speaks with the voice**. The app offers 16 Gemini Live prebuilt voices (default **Zephyr**, plus Puck, Charon, Kore, Fenrir, Aoede, Leda, Orus, and others). It is saved at once. Then start a new session — voice configuration is sent when the session connects, so it doesn't change mid-session.

### 14. Can I use Gemini Live 1 (`gemini-live-1`) or another model?

Not in this version. DroidDive targets `gemini-4-live` only and always sends `models/gemini-4-live` on the wire. Google's docs currently recommend `gemini-live-1` for new production voice agents, so a future version may support it, but the app's model setting is normalized back to `gemini-4-live` and the tool/setup protocol is built for it. There is no provider abstraction.

### 15. Does the HUD still flicker? Why did it flicker in alpha.1?

Not on Android 14+ with Accessibility enabled in alpha.2 or **v0.1.0-alpha.3**. In alpha.1 (the first preview), the app hid its HUD and ink for ~60 ms on every screenshot so they wouldn't appear in the MediaProjection frame — that caused the once-per-second blink. Since alpha.2, DroidDive instead uses `AccessibilityService.takeScreenshotOfWindow` on Android 14+ to capture each visible app window and composite them onto a full-display frame. The HUD and ink are **never hidden** and aren't in the captured frame, so the HUD stays rock-steady. On Android 8–13, or when the screenshot capability is unavailable or stale, DroidDive falls back to MediaProjection: the HUD still stays visible and **may appear in frames** (the model is told to ignore it), and only ink is briefly hidden when annotations or ripples are on screen. If the HUD ever flickers on Android 14+, confirm **DroidDive** is enabled in Settings → Accessibility → Downloaded apps and toggle it off and on once so Android refreshes its binding.

### 16. Why did my session end after a couple of minutes?

Two common reasons:

- **Idle timeout:** the Gemini Live API closes sessions after **120 seconds** with no input from the app ("Session closed due to client inactivity"). That normally happens only if you leave the **microphone muted** for two minutes (muting stops the audio stream) or mic capture stalls; while unmuted, mic audio — or silent PCM while DroidDive speaks — keeps the session alive. Type something or start a new session with **Start talking**.
- **OEM battery management:** Xiaomi, Samsung, Huawei, and others may kill background services. See the OEM table in [`USER_GUIDE.md`](USER_GUIDE.md#keep-the-session-alive-on-aggressive-oems).

### 17. What happens if my connection drops? Does it reconnect?

This preview runs **one session at a time** and does **not** automatically reconnect: if the network drops or the server closes the socket, the session ends, everything is released, and you tap **Start talking** again. Session resumption is supported by the API design notes but is not part of the hackathon slice.

### 18. Can the agent send messages, delete things, or pay for me?

Don't rely on it for that in this preview. Sending, posting, deleting, paying, calling, and installing are meant to be "confirm-first" actions: the system prompt tells the model to check with you before doing them. But the preview does **not** yet include a confirmation card or a code-enforced confirmation step, so nothing stops a model from acting on a misunderstood request inside an allowed app. Blocked screens (banking, payments, password managers, system settings, installers) are enforced in code; everything else irreversible should be done by you. The confirm-before-send card is planned before broader release.

### 19. Is my API key safe? How do I revoke it?

Your key is stored only on your phone, encrypted with an Android Keystore key (AES-256-GCM) and never written to logs or backups, and is sent only to Google over TLS. But this sideload MVP uses a long-lived key on the device, so a rooted or compromised phone can still abuse it while it's valid. Recommended: use a key restricted to the Generative Language API, in a separate Google Cloud project with quotas/budget alerts, and revoke/rotate it at <https://aistudio.google.com/apikey> if you uninstall the app or suspect misuse. Production apps should use short-lived ephemeral tokens from a backend instead.

### 20. What about the free tier and privacy?

Per Google's Gemini API Additional Terms, **unpaid/free-tier** input and output may be used by Google to improve its products, and human reviewers may read or annotate it. Your screen and microphone can capture sensitive content, so don't use a free-tier key on sensitive accounts, banking, health, or confidential work. Paid-tier keys have different data-use terms. See [`PRIVACY.md`](PRIVACY.md) and Google's terms at <https://ai.google.dev/gemini-api/terms>.

### 21. Why do I need "Allow restricted settings" on Android 13+?

Android 13 and newer block sideloaded apps (installed outside the Play Store) from enabling Accessibility unless you explicitly allow it. Go to **Settings → Apps → DroidDive → ⋮ → Allow restricted settings**, then return to Accessibility and switch DroidDive on. This is an Android security feature for APKs like ours, not an app error. (When installing DroidDive fresh, enable Accessibility for the new **DroidDive** entry.)

### 22. Are my conversations saved? Where are transcripts stored?

No. Captions and transcripts exist only in memory for the session and are not written to disk or uploaded anywhere except as part of the live Gemini conversation itself. They are cleared when the session ends (at the latest when the next session starts) and when the app restarts. The app has no chat history or export feature yet.

### 23. Can the agent approve its own actions or hide its controls from me?

The agent has no confirmation tool and no way to approve an action on your behalf — there is no confirmation card in this preview at all. The HUD and ink are ordinary overlays that the agent has no tools to hide or dismiss; the live notification also carries a Stop action. Whether other apps can draw over the HUD is controlled by Android, so use the notification or the app's **End Session** button if the pill is ever obscured.

### 24. Does it replace TalkBack or other accessibility tools?

No. DroidDive is not a screen reader and shouldn't be relied on as your only accessibility tool. It can read screens aloud and point at controls, which can help with low vision or motor-access needs, but its vision is limited to about 1 frame per second and it can make mistakes. Keep your system accessibility tools enabled.

### 25. Can I use DroidDive while on a phone call or around other people?

Technically it may keep running, but please don't without consent. The microphone captures nearby voices and your screen may show other people's messages or images. Recording-consent laws vary by place; you are responsible for informing bystanders. Don't use it on a call or on shared/sensitive screens.

### 26. How do I build it, test it, or contribute?

See the **Development** section of the [README](../README.md). You need JDK 17+ (CI uses JDK 21) and the Android SDK; `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` runs tests, lint, and builds the debug APK without any API key. Protocol tests use the mock Live server (`docs/technical/MOCK_SERVER.md`). Security issues should be reported privately via a GitHub security advisory, not a public issue.

### 27. How do I interrupt DroidDive? Why doesn't talking over it work anymore?

Since **v0.1.0-alpha.2** (and in alpha.3), interrupting is manual by design. In alpha.1 the agent's own voice through the speaker leaked back into the microphone and made Gemini's voice detection think you had cut in, so it kept stopping itself mid-sentence. Now, while DroidDive is speaking, the microphone uplink is replaced with silent PCM (the session stays alive, but no live mic audio reaches the model) and the phone's echo canceller/noise suppressor are enabled where available. The server's voice detection is also tuned lower/slower (LOW sensitivity, 80 ms prefix, 650 ms silence).

To cut in, press **Interrupt** on the floating bar or in the app while the agent is speaking. Playback stops immediately, the rest of that reply's audio is dropped, and after a 250 ms tail the real microphone resumes so you can speak. When the agent is quiet, the same button mutes or unmutes (the notification's Mute action does too). A second tap during that 250 ms tail does nothing; while muted, a tap unmutes (and another tap can then interrupt).

### 28. Why did a tap land on the wrong spot? What is tap snapping?

The model estimates normalized 0–1000 coordinates from the latest (up to one-second-old) screenshot, so a raw tap can miss a small icon by a few dozen pixels. Since alpha.2, `tap` and `long_press` don't just poke raw pixels: they ask Android's Accessibility windows for visible enabled clickable/editable/checkable (or long-clickable) controls, and if your target is inside one or within about 28 dp (24 dp for long-press) of one, DroidDive clicks the control through Accessibility or taps its center. The ripple appears where it actually landed, and the tool result reports `snapped`, `actual_x`, `actual_y`, `target`, and `method` so the model can see what was really hit. Taps far from any control are sent as raw gestures.

Snapping is still a heuristic: dense layouts, overlapping touch targets, or a screen that changed after the screenshot can send a tap to the wrong control. If that happens, ask by label ("tap Send") so DroidDive uses `tap_text`, or ask it to inspect the UI tree first. Frame defaults were also raised to 1280 px long side / JPEG quality 70, and frames are sent as soon as the 1 FPS budget allows after a tool call or typed message.

### 29. What changed between alpha.1 and alpha.2?

`v0.1.0-alpha.2` (`versionCode 2`) was a bugfix release focused on three issues reported from running alpha.1 on a real phone: (1) HUD flicker — fixed with Accessibility window capture on Android 14+ and a never-hide-the-HUD MediaProjection fallback; (2) self-interruption — fixed with a half-duplex echo gate, tuned voice detection, best-effort AEC/noise suppression, and manual mic-button interrupt; (3) tap accuracy — fixed with Accessibility target snapping, unified full-display geometry, 1280 px / JPEG 70 defaults, and fresher post-tool frames. The 13 tool names and their arguments are unchanged. The current release is **v0.1.0-alpha.3**, which keeps these fixes and performs the full rename to DroidDive (see [Q30](#30-why-is-it-called-droiddive)). See [`RELEASE_NOTES.md`](RELEASE_NOTES.md) for checksums and the full list.

### 30. Why is it called DroidDive?

DroidDive combines "Droid" (Android) and "Dive" (diving into your screen with a helpful agent), paired with the **Dive Helmet Droid** icon: a dive-helmet droid inside a signal-orange plunge arrowhead. Earlier previews (alpha.1 and alpha.2) were released as **Skydive for Android**, a nominative nod to OpenAI's macOS Skydive; **v0.1.0-alpha.3** is the full rename, with the Android package (`dev.droiddive.android`; debug `dev.droiddive.android.debug`), preferences (`droiddive_prefs`), Keystore alias (`droiddive_api_key_v1`), repository (`github.com/dimivelev/droiddive-android`), release assets (`droiddive-0.1.0-alpha.3-debug.apk`, `droiddive-debug.apk`, tag `v0.1.0-alpha.3`), and docs all DroidDive. Because the applicationId changed, alpha.3 is a **fresh install** and does not inherit alpha.2's key or settings — see [Q31](#31-updating-from-the-old-alpha2-app). OpenAI's Skydive is unrelated to this project and remains only an inspiration and credit.

### 31. Updating from the old alpha.2 app

The alpha.1 and alpha.2 previews were released under the Skydive name with a different Android package. **DroidDive v0.1.0-alpha.3 is a fresh install, not an in-place update:** its package is `dev.droiddive.android` (debug `dev.droiddive.android.debug`), with its own preferences (`droiddive_prefs`) and Keystore alias (`droiddive_api_key_v1`).

- Android treats DroidDive as a new app with the Dive Helmet Droid icon and the name **DroidDive**. You can keep the old alpha.2 app installed side-by-side or uninstall it manually; the old app keeps its own data until uninstalled, and DroidDive never reads it.
- You must **re-enter your Gemini API key** in DroidDive, redo the setup checklist, and **re-grant permissions**: microphone, overlay ("Display over other apps"), notifications, and Accessibility for **DroidDive** (on Android 13+, allow **Restricted settings** for the new app if the switch is greyed out).
- Download `droiddive-0.1.0-alpha.3-debug.apk` from the new repository's Releases page (`github.com/dimivelev/droiddive-android/releases`). On Android 14+, if the HUD flickers after first setup, toggle **DroidDive** Accessibility off and on once.
- The old alpha.2 APK remains a separate, unmaintained preview; alpha.3 supersedes it with the same runtime features plus the full rename and new icon.
