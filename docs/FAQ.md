# Skydive for Android — FAQ

Short, honest answers to the questions we get most. For setup steps see [`USER_GUIDE.md`](USER_GUIDE.md); for data handling see [`PRIVACY.md`](PRIVACY.md).

---

### 1. Is this OpenAI Skydive?

No. OpenAI's Skydive (December 2026) is a macOS feature inside ChatGPT. **Skydive for Android** is an independent, open-source Android app that recreates the core loop — see the screen, talk with you, annotate, and operate apps — using Google's Gemini 4 Live model and Android's own Accessibility and screen-capture APIs. It is not affiliated with, sponsored by, or endorsed by OpenAI or Google. "Skydive" is used nominatively; we're ready to rename if needed.

### 2. Does it need a PC, root, ADB, or Shizuku?

No. Normal use needs only the phone and a Gemini API key. Everything runs on the phone: the foreground service, WebSocket client, screen capture, Accessibility actions, and overlays. (ADB is only one optional way to install the APK, and developers can use it for logs.)

### 3. Is it free?

The app is free and open source (Apache License 2.0). You pay Google for Gemini usage according to your API key's plan. Google's docs list a free tier for `gemini-4-live`; quotas, rate limits, and availability depend on your account and region. If you use a paid key, normal Gemini API pricing applies. The app has no accounts, subscriptions, ads, or in-app purchases.

### 4. Where does my data go?

Directly from your phone to Google's Gemini API (`generativelanguage.googleapis.com`) over an encrypted WebSocket. While a session is live, Skydive sends microphone audio, downscaled screenshots (up to 1 frame per second), typed text, UI-tree text, and tool results to Gemini, and receives spoken audio, captions, and action requests. There is **no developer server**, no analytics, and no developer-side storage. Your API key stays encrypted on the phone and is used only to authenticate to Google. Details: [`PRIVACY.md`](PRIVACY.md).

### 5. "Runs on the phone" — does that mean processing happens on-device?

No. "On-device" here means **no PC, Mac, or companion host is needed** — the app runs on your phone. Speech recognition, vision, reasoning, and voice generation all happen in Google's Gemini 4 Live model in the cloud. You need an internet connection and a Gemini API key.

### 6. Can it control any app?

Mostly, within limits. Through Android's AccessibilityService it can tap, swipe, scroll, type, press Back/Home, open apps, read the UI tree, and tap labeled controls in ordinary apps. It **refuses** banking, payment, wallet, system-settings, permission, and installer screens, and won't type into password fields. Some apps also block screenshots (`FLAG_SECURE`), in which case Skydive sees black and can't reliably help there.

### 7. Why does it refuse banking apps and system settings?

Those screens can move money or change security and permissions, where a misheard word or a stale screenshot could do real harm. The blocklist is enforced in the app's code — not just in the model's instructions — so neither a prompt-injection trick on a web page nor a spoken request can override it during a session. The agent can still *talk* you through those screens while you tap. The blocklist is a conservative guardrail, not a guarantee: it can't catch every sensitive app or web banking inside a browser, so stay attentive.

### 8. Why does it need Accessibility?

Android has no other supported way for an app to read the controls on screen and perform taps, swipes, and text entry in *other* apps. AccessibilityService is the same mechanism screen readers and switch-access tools use. Skydive uses it only while a live session is running, and you can turn it off in Settings at any time. Android shows a standard warning when you enable it — that's expected.

### 9. Why does it need overlay ("Display over other apps") permission?

The floating HUD pill (state, captions, mute, Stop) and the ink annotations (boxes, arrows, labels, tap ripples) must draw on top of whatever app you're using. Without the overlay permission, Android would only let Skydive draw inside its own window, so there would be no HUD over other apps and no annotations. The ink layer is click-through: it never intercepts your touches.

### 10. Can it see Netflix, banking apps, or other secure screens?

No. Apps that set Android's `FLAG_SECURE` flag (most banking and password-manager apps, and DRM video apps like Netflix) make screenshots come out black or blank. Skydive does not try to bypass this, and it won't act on those surfaces.

### 11. Does it work offline?

No. The model, speech recognition, and voice all run in Google's Gemini API, so you need an active internet connection for a live session. Settings and onboarding work offline, and the developer's unit tests run offline against a mock server, but the assistant itself does not.

### 12. Does it speak other languages?

Partly. The model is instructed to reply in the language you speak, so short conversation in other languages often works. However, the app's interface is English, there is no language picker in Settings yet, and the voice is conditioned on English (`en-US`) by default, so accent and pronunciation can be imperfect. Full multilingual UI and voice selection per language are on the roadmap.

### 13. How do I change the voice?

Open **Settings → Voice**. The app offers 16 Gemini Live prebuilt voices (default **Zephyr**, plus Puck, Charon, Kore, Fenrir, Aoede, Leda, Orus, and others). Save, then start a new session — voice configuration is sent when the session connects, so it doesn't change mid-session.

### 14. Can I use Gemini Live 1 (`gemini-live-1`) or another model?

Not in this version. Skydive targets `gemini-4-live` only and always sends `models/gemini-4-live` on the wire. Google's docs currently recommend `gemini-live-1` for new production voice agents, so a future version may support it, but the app's model setting is normalized back to `gemini-4-live` and the tool/setup protocol is built for it. There is no provider abstraction.

### 15. Why is the screen flickering briefly during a session?

Android includes overlay windows in screenshots. To keep the HUD and ink out of the frames sent to Gemini, Skydive hides its overlays for a moment while each screenshot is captured (up to once per second), then shows them again. The brief flicker is expected.

### 16. Why did my session end after a couple of minutes?

Two common reasons:

- **Idle timeout:** the Gemini Live API closes sessions after **120 seconds** with no client input ("Session closed due to client inactivity"). Tap **Go Live** to start again.
- **OEM battery management:** Xiaomi, Samsung, Huawei, and others may kill background services. See the OEM table in [`USER_GUIDE.md`](USER_GUIDE.md#keep-the-session-alive-on-aggressive-oems).

### 17. What happens if my connection drops? Does it reconnect?

This preview runs **one session at a time** and does **not** automatically reconnect: if the network drops or the server closes the socket, the session ends, everything is released, and you tap **Go Live** again. Session resumption is supported by the API design notes but is not part of the hackathon slice.

### 18. Can the agent send messages, delete things, or pay for me?

Don't rely on it for that in this preview. Sending, posting, deleting, paying, calling, and installing are meant to be "confirm-first" actions: the system prompt tells the model to check with you before doing them. But the preview does **not** yet include a confirmation card or a code-enforced confirmation step, so nothing stops a model from acting on a misunderstood request inside an allowed app. Blocked screens (banking, payments, password managers, system settings, installers) are enforced in code; everything else irreversible should be done by you. The confirm-before-send card is planned before broader release.

### 19. Is my API key safe? How do I revoke it?

Your key is stored only on your phone, encrypted with an Android Keystore key (AES-256-GCM) and never written to logs or backups, and is sent only to Google over TLS. But this sideload MVP uses a long-lived key on the device, so a rooted or compromised phone can still abuse it while it's valid. Recommended: use a key restricted to the Generative Language API, in a separate Google Cloud project with quotas/budget alerts, and revoke/rotate it at <https://aistudio.google.com/apikey> if you uninstall the app or suspect misuse. Production apps should use short-lived ephemeral tokens from a backend instead.

### 20. What about the free tier and privacy?

Per Google's Gemini API Additional Terms, **unpaid/free-tier** input and output may be used by Google to improve its products, and human reviewers may read or annotate it. Your screen and microphone can capture sensitive content, so don't use a free-tier key on sensitive accounts, banking, health, or confidential work. Paid-tier keys have different data-use terms. See [`PRIVACY.md`](PRIVACY.md) and Google's terms at <https://ai.google.dev/gemini-api/terms>.

### 21. Why do I need "Allow restricted settings" on Android 13+?

Android 13 and newer block sideloaded apps (installed outside the Play Store) from enabling Accessibility unless you explicitly allow it. Go to **Settings → Apps → Skydive → ⋮ → Allow restricted settings**, then return to Accessibility and switch Skydive on. This is an Android security feature for APKs like ours, not an app error.

### 22. Are my conversations saved? Where are transcripts stored?

No. Captions and transcripts exist only in memory for the session and are not written to disk or uploaded anywhere except as part of the live Gemini conversation itself. They are cleared when the session ends (at the latest when the next session starts) and when the app restarts. The app has no chat history or export feature yet.

### 23. Can the agent approve its own actions or hide its controls from me?

The agent has no confirmation tool and no way to approve an action on your behalf — there is no confirmation card in this preview at all. The HUD and ink are ordinary overlays that the agent has no tools to hide or dismiss; the live notification also carries a Stop action. Whether other apps can draw over the HUD is controlled by Android, so use the notification or the app's **End Session** button if the pill is ever obscured.

### 24. Does it replace TalkBack or other accessibility tools?

No. Skydive is not a screen reader and shouldn't be relied on as your only accessibility tool. It can read screens aloud and point at controls, which can help with low vision or motor-access needs, but its vision is limited to about 1 frame per second and it can make mistakes. Keep your system accessibility tools enabled.

### 25. Can I use Skydive while on a phone call or around other people?

Technically it may keep running, but please don't without consent. The microphone captures nearby voices and your screen may show other people's messages or images. Recording-consent laws vary by place; you are responsible for informing bystanders. Don't use it on a call or on shared/sensitive screens.

### 26. How do I build it, test it, or contribute?

See the **Development** section of the [README](../README.md). You need JDK 17+ (CI uses JDK 21) and the Android SDK; `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` runs tests, lint, and builds the debug APK without any API key. Protocol tests use the mock Live server (`docs/technical/MOCK_SERVER.md`). Security issues should be reported privately via a GitHub security advisory, not a public issue.
