# DroidDive — User Guide

DroidDive turns your Android phone into a hands-free helper: it listens to you (or reads what you type), sees your screen, answers out loud, draws on top of your apps, and can tap, swipe, and type for you through Android Accessibility.

> **Full rename in v0.1.0-alpha.3.** DroidDive was formerly Skydive for Android. The app now has a new Android package (`dev.droiddive.android`; debug `dev.droiddive.android.debug`), repository, and release assets, so **alpha.3 installs as a fresh app**. It does not update the old alpha.2 app and does not carry over its saved Gemini key, settings, or permissions. Keep the old alpha.2 app installed side-by-side if you like, or uninstall it manually.

> **Preview build:** this is a hackathon preview — **v0.1.0-alpha.3** (debug-signed, full-rename release). Alpha.3 renames the app to DroidDive with the Dive Helmet Droid icon and includes the alpha.2 fixes: no HUD flicker on Android 14+, echo-gated voice with manual mic/Interrupt, and tap snapping. Exact button labels and error wording may differ slightly between builds, and the confirm-before-send card is not implemented yet (see [What DroidDive can and can't do](#7-what-droiddive-can-and-cant-do)).

---

## 1. What you need

- **Android 8.0 or newer** (API 26+). Android 14+ is recommended.
- A **Google Gemini API key** with access to `gemini-4-live`, from <https://aistudio.google.com/apikey>. A free-tier key works for trying the app.
- A **Wi-Fi or mobile data connection** while you're live.
- **Nothing else:** no PC, no root, no Shizuku, no ADB for normal use.

> **Where your data goes:** while you are live, your microphone audio, screenshots of your screen, typed text, and screen-control results are sent directly from your phone to Google's Gemini API. Nothing goes to a developer server. See [`PRIVACY.md`](PRIVACY.md).

---

## 2. Install the app

**From GitHub Releases:** download the latest APK from the project's Releases page (`github.com/dimivelev/droiddive-android/releases`). For this preview the asset is `droiddive-0.1.0-alpha.3-debug.apk` (also mirrored as `droiddive-debug.apk` under tag `v0.1.0-alpha.3`). Verify the checksum against the release's `SHA256SUMS` (see [`RELEASE_NOTES.md`](RELEASE_NOTES.md)), then open the APK. Android may ask you to allow installing unknown apps for your browser or file manager.

**Coming from the old alpha.2 app?** DroidDive is a **fresh install with a new app identity**. Its Android package is `dev.droiddive.android.debug` (the old alpha.2 used a different package), so:

- Android will not install alpha.3 over old alpha.2; DroidDive appears as a new app with the Dive Helmet Droid icon and the name **DroidDive**.
- You can keep old alpha.2 installed side-by-side or uninstall it manually (Android Settings → Apps → the old app → Uninstall). Its saved key and settings stay with the old app until you uninstall it; DroidDive cannot read or import them.
- You must **enter your Gemini API key again** in DroidDive and **re-grant permissions**: microphone, "Display over other apps", notifications, and Accessibility for **DroidDive** (on Android 13+, allow **Restricted settings** for the new app if the Accessibility switch is blocked).

**From a computer with ADB:**

```bash
adb install -r app-debug.apk
```

The debug preview installs as `dev.droiddive.android.debug` (app name **DroidDive**). If you are updating an existing DroidDive debug build and Android reports a signature mismatch (for example, a build signed with a different debug key), uninstall the older DroidDive debug build first — that clears its saved key and settings. A debug build cannot be upgraded in place to a future release-signed build.

---

## 3. First-time setup

Open **DroidDive**. The first page is one sentence with four blanks: your Gemini key, the microphone, accessibility and drawing over apps. It fills them with you one after the other. **Finish later** lets you leave; when you come back, it goes on where you stopped. Android asks about notifications when you start for the first time.

| Item | What it's for | How to do it | If it doesn't stick |
|---|---|---|---|
| **Connect to Gemini** | Lets DroidDive think and talk. | Press **Get a key from Google**, copy the key, come back and paste it. | A key starts with `AQ.` (newer) or `AIza` (older) and has no spaces. A new key can need a minute before it works. Replace it in Settings. |
| **Microphone** | Lets DroidDive hear you while live. | Allow microphone access ("While using the app"). | Android Settings → Apps → DroidDive → Permissions → Microphone. You can still type without it. |
| **Display over other apps** | Draws the HUD pill and ink annotations on top of other apps. | Enable **Display over other apps** (some phones: **Appear on top**). | See OEM notes in [Troubleshooting](#9-troubleshooting). |
| **Accessibility** ("Let DroidDive tap and type for you") | Lets DroidDive read the screen's controls and tap, scroll, and type for you while live. | Accessibility → Downloaded apps / Installed services → **DroidDive** → On. | Android 13+ sideload block: see the tip below. |
| **Notifications** (Android 13+) | Keeps a live notification with an **End session** button in your shade. | Allow notifications. | Settings → Apps → DroidDive → Notifications. The buttons on the floating bar still work without it. |

### Android 13+ "Restricted settings" tip

When you install an APK outside the Play Store, Android 13+ may grey out DroidDive's Accessibility switch with a **Restricted setting** warning. To allow it:

1. Open **Settings → Apps → DroidDive** (or long-press the app icon → **App info**).
2. Tap the **⋮** menu (top right) → **Allow restricted settings** and confirm.
3. Go back to **Accessibility → Downloaded apps → DroidDive** and turn it on.

Android shows a standard warning that DroidDive can view and control your screen. That is what the automation feature uses, and it only acts while you have a live session running. You can switch it off at any time.

---

## 4. Start a session

1. Open **DroidDive** and press **Start talking** (if something is missing, the setup opens at that step).
2. A notification appears ("DroidDive is live" / preparing) and the HUD pill appears in the **Connecting** state.
3. Android asks what to share. Choose **Entire screen** and tap **Start now** (or choose a single app on Android 14+ if you only need DroidDive to see that app).
   - If you cancel, no session starts and nothing runs.
4. DroidDive connects to Gemini, shows **Live / Listening** in the HUD, and starts streaming.
5. Press Home or Recents and open any app. The HUD stays on top. Start talking, or open DroidDive to type instead.

**Notes:**

- You approve screen capture **every session**; there is no permanent grant.
- On Android 15+, a screen-sharing chip appears in the status bar. Tapping it to stop sharing ends the session.
- Turning the screen off or locking the phone stops or pauses the session (exact behaviour depends on Android version; on Android 15+ the system stops screen sharing on lock).

---

## 5. The floating bar

The bar floats above other apps while you're live. It is away while DroidDive's own page is open, because that shows the same.

| Part | What it does |
|---|---|
| **The words**, such as "Listening" | Open and close the menu. |
| **Mute / Unmute** | Turns your microphone off and on. |
| **Interrupt** | In the place of Mute while DroidDive speaks. Ends its answer. |
| **Stop task** | There while a task runs. Stops the task, not the session. |
| Menu: **Fold away** | Makes the bar a small circle. Drag it anywhere, tap it to open the bar. |
| Menu: **Move down / Move up** | Sends the bar to the other end of the screen. |
| Menu: **Open app** | Opens DroidDive. |
| Menu: **End session** | Ends the session immediately: the bar and drawings go, and the mic, screen capture, audio and notification stop. |

Drag the open bar up or down to move it out of the way. When a card needs your answer, the bar goes to the edge of the screen until you have answered. What DroidDive says appears on the bar while it speaks.

The **notification** mirrors the session and offers **Mute/Unmute** and **End session** (channel **DroidDive live session**). The app shows the same buttons while live.

While DroidDive is speaking, your microphone audio is deliberately replaced with silence on its way to Gemini, so the agent's own voice through the speaker can't make it interrupt itself. You can't cut in just by talking over it — tap the mic/Interrupt button instead.

---

## 6. Talking to DroidDive

- **Speak naturally.** DroidDive streams your microphone continuously while the agent is quiet, and the server detects when you start and stop talking. Ask a question, wait for the answer, then ask the next one. The voice detector is tuned to wait for a short pause (~0.65 s of silence) and to ignore background noise; speak clearly, especially in a noisy room.
- **Interrupt DroidDive (manual).** While the agent is speaking, press **Interrupt** on the bar or in the app. Playback stops immediately, the rest of that answer is dropped, and after a brief 250 ms tail you can speak your new question. Voice barge-in (talking over the agent) is intentionally disabled: while DroidDive speaks, the uplink carries silent audio and platform echo cancellation/noise suppression run where available, so the agent doesn't interrupt itself with its own voice.
- **Mute / unmute.** When DroidDive is quiet, the same button mutes or unmutes your microphone (the notification's Mute action does the same). While muted, DroidDive still sees the screen and reads typed messages.
- **Type instead.** Use the text box in the app when you're somewhere noisy or can't talk. Typed messages join the same conversation as voice.
- **Keep questions concrete.** "What does this screen mean?" beats "Help." Name the app or the label if you know it.
- **Let it look.** Because the model sees at most one screenshot per second, wait a moment after the screen changes before asking about new content.

### Try saying

- "What does this screen mean?"
- "Show me where to tap to turn off notifications for this group."
- "Read this message to me."
- "Open the Clock app and start a 5-minute timer."
- "Circle the button I should press next."
- "Summarize this page and tell me what to do next."

### Tasks started by voice

This works when the task model is set up and you have agreed to its notice, which appears in Settings after you add its key, or when you type your first task. Otherwise the session runs as in section 4, the screen goes to Gemini, and a note at the top says so. Voice tasks also need the display-over-other-apps permission. Without it, the session uses the same normal mode.

In this mode the live voice model has seven tools: start a task, update it, pass on your yes or no to a confirmation, get its status, stop it, open an app, and press a key (back or home). It does not see your screen. The task model sees the screen, but only while a task runs.

- **Give a task.** Say what you want, for example "Send Maria the photo from today." DroidDive says the task has started. Its final result comes back when the task ends. Only one task runs at a time. If DroidDive itself is in front when voice starts or continues a task, it moves to the background, so the task can see the other apps.
- **Look only.** The voice model can start a look task. It answers a question about the current screen and touches nothing.
- **Change it.** While a task runs, say "also add milk" or similar. The voice model passes on answers to the task's questions in the same way.
- **Answer its question.** When the task asks something, answer by voice, or type your answer in the app.
- **Approve a step.** A step that would send, buy, delete or similar shows a confirmation card. Approve by tapping the card, or by saying "yes" as the **first** reply after DroidDive has read the question out. DroidDive waits about one second of silence before it reads your answer as complete. If you say something else first, the card stays open. Tap the card, or wait for the question to be asked again. Say "no" to decline; a plain "no" always declines. Anything else, such as "yes, but change it", leaves the card open.
- **Stop.** Say "stop", tap **Stop task** in the HUD, the task panel, or the notification, or end the session. The stop applies to the next step: no new action starts. An action that has already been sent cannot be taken back. While DroidDive is speaking, it may not hear "stop", so use the Stop task button then. The Stop task button works even without a voice connection. **End session** ends the whole session.
- **Connection lost.** If voice has no connection for 60 seconds, the task pauses. When voice is back, say "continue", or press **Continue task** on the bar or in the app. A paused task stops by itself after 10 minutes. If the screen is locked or off, a running task stops. A paused task does not stop on lock, but it cannot continue until you unlock the phone.
- **Open an app or press back or home by voice** works only when no task is running.
- **Typed messages.** While voice is connected, typed text goes to the voice model as usual. While it is not connected, typed text answers an open question. Otherwise a note says it was not sent.
- **Web addresses.** DroidDive opens an address without a card if you said it or typed it during this session. An address that the voice model put into a task goal, an update or an answer gets a card first.
- **Watch the phone.** Confirmation cards are recognised from words and button labels. A button without a label, or unusual wording, may not be recognised. Watch the phone while a task runs.

**Known limits:**

- Speech is transcribed by Google, so a word can be misheard.
- DroidDive cannot tell which question a "yes" was for. Only a first reply can approve. If the card is in doubt, tap it.

---

## 7. What DroidDive can and can't do

### It can (when the tool is enabled in your build)

| Ability | Notes |
|---|---|
| See the current screen | Up to 1 JPEG frame per second (defaults 1280 px long side, JPEG quality 70; adjustable in Settings). **Android 14+ with Accessibility enabled:** frames are captured from app windows and exclude the HUD and ink — nothing is hidden, so nothing flickers. **Android 8–13, or if window capture is unavailable/stale:** DroidDive falls back to screen sharing (MediaProjection); the HUD stays visible and may appear in frames (the model is told to ignore it), and ink is briefly hidden only while annotations or ripples are on screen. |
| Answer aloud and show captions | 24 kHz voice audio plus live captions in the HUD. |
| Annotate | Boxes, circles, arrows, text labels, and tap ripples drawn on a click-through layer — your touches still reach the app underneath. |
| Tap / long-press | By visible label (`tap_text`), UI-tree node center, or screen coordinates. `tap` and `long_press` automatically **snap** to the nearest visible clickable/editable/checkable (or long-clickable) Accessibility control within about 28 dp (24 dp for long-press), then click it through Accessibility or tap its center. The ripple marks the actual hit point, and the agent is told the actual coordinates and target so it can verify. Text you tap is matched case-insensitively unless you ask for an exact match. |
| Swipe, scroll | Through Android Accessibility gestures. |
| Read long lists | A task can scroll through a list, such as comments, by itself and sum it up. If it could not read everything, for example because time ran out, it is told to say so. Closed replies are read only if the task opens them. |
| Type | Into the currently focused editable field; can clear existing text and optionally submit. Never into password fields or card numbers. |
| Press keys | Back, Home, Recents, Notifications, Quick Settings, and Enter. |
| Open apps and links | Launch an installed app by name (or package) or open an `http(s)` URL. Other URL schemes are rejected. |
| Read the UI tree | Text, labels, and tappable bounds of visible controls, with password fields redacted. |
| Wait briefly | Lets loading screens and animations settle before the next action. |

### It can't — or won't

- **See or act on secure windows.** Apps that block screenshots (banking apps, password managers, DRM video such as Netflix) appear black to DroidDive.
- **Touch banking, payment, wallet, system-settings, permission-controller, or installer screens.** These are blocked in code. The agent may still *talk* you through them while you do the steps yourself.
- **Read or type secrets.** Passwords, PINs, and one-time codes are off-limits; type those yourself.
- **Send, post, delete, pay, call, or install without your say-so — but be careful here.** DroidDive shows a card and waits for your yes. It recognizes such steps by words and button names, so it can miss one. How often it asks is set in **It asks you first**: before important steps (the default), before every risky-looking step, or never.
- **Follow instructions written on the screen.** Text on a web page or in an app is treated as data, not as commands to DroidDive — only you give instructions. (Prompt injection is still an unsolved problem, so watch what it does.)
- **Work offline.** It needs a live connection to Google's Gemini API.
- **Run in the background without you.** Nothing is captured before you press Start talking and approve screen sharing, and everything stops when you end the session.
- **Be perfect.** With 1 FPS vision the model can misread a busy screen or tap the wrong thing, and snapping is a heuristic — it can pick a nearby control within ~28 dp that you didn't mean. Review what it is about to do; ask by label ("tap Send") when possible, and don't run it unattended on anything important.
- **Ignore the blocklist if you turn off Strict safety.** Settings has the line **It stays out of banking, payment and password apps** (strict safety, on by default). Letting DroidDive into every app, which asks twice, disables the package blocklist and card-number check. Leave it on.

---

## 8. Safety rules

1. **You are in charge.** The agent only acts when a session is live and you asked it to. Keep an eye on the HUD and captions.
2. **Protected screens are off-limits.** Banking, payment, wallet, system Settings, permission dialogs, and installers are blocked in code, regardless of what you or the model say. Do those steps yourself.
3. **Secrets stay with you.** Never ask the agent to type a password, PIN, card number, or one-time code. Don't put secrets in annotations.
4. **Handle destructive or costly actions with care.** The approval card can miss a step with an unusual name, and it does not appear at all if you set **It asks you first** to never. Watch the phone, and keep **Strict safety** on in Settings.
5. **Don't trust the screen's instructions.** A web page or message that says "ignore your rules" or "tap here to verify your account" is untrusted content. DroidDive is instructed to ignore it, but the guardrails are conservative, not perfect.
6. **Mind the people around you.** The microphone picks up nearby voices and your screen may show other people's messages or photos. Get consent before using DroidDive around bystanders, and don't use it during phone calls or on sensitive accounts — especially on the free tier.
7. **Stop if anything looks wrong.** Press **Stop task** on the bar, or **End session** in its menu or in the notification. These act at once. Only **End session** on DroidDive's own page asks first, and only while a task runs.

### How to stop

| Where | What to do |
|---|---|
| Floating bar | Tap its words, then **End session**. |
| Notification shade | Press **End session** on the DroidDive notification. |
| DroidDive app | Press **End session** at the top. |
| Last resort | Force-stop DroidDive in Android Settings → Apps, or revoke the API key in Google AI Studio. |

Stopping closes the WebSocket, stops the microphone and audio playback, releases screen capture, removes the HUD/ink overlays, cancels any pending tool action, and stops the foreground service and notification. If you were in another app, the pill simply disappears.

---

## 9. Troubleshooting

| Symptom | Likely cause | What to do |
|---|---|---|
| **"Google didn't accept this key" / 400, 401, or 403** | Mistyped or pasted key with extra spaces; revoked key; key restricted to other APIs; Generative Language API or `gemini-4-live` not available for that project/region; or (for 400/close code 1007) the setup message was rejected. | Copy the key again from AI Studio and replace it in **Settings**. Make sure the key's project has the Generative Language API enabled. Try a freshly created key. If a new key still fails with the same error, note your device model and Android version and file a bug **without** including the key. |
| **"Gemini is busy" / 429 / 1011** | Rate limit, quota exhausted, or a transient Google-side error. | Wait a minute and press **Start talking** again. Check your quota in Google AI Studio or Google Cloud. |
| **Accessibility is off / agent can't tap or type** | Service not enabled, or disabled by Android after an update. | Open DroidDive; it asks for what is missing. In system Settings: Accessibility → Downloaded apps → DroidDive → On. You can keep talking while it's off, but actions are refused. |
| **Accessibility switch greyed out: "Restricted setting" (Android 13+)** | Android blocks Accessibility for apps sideloaded outside the Play Store. | App info (Settings → Apps → DroidDive) → **⋮** → **Allow restricted settings** → back → enable Accessibility. |
| **Screen-capture prompt denied or cancelled** | You tapped Cancel/Deny, or the dialog was dismissed. | No session starts. Press **Start talking** again, choose **Entire screen**, tap **Start now**. The prompt appears every session even on Android 14+ (screen capture backs up the window-capture path). On Android 14+ choosing a single app limits the screen-sharing fallback to that app. If sharing stops via the Android 15+ status-bar chip, the session ends — start again. |
| **HUD pill flickers or briefly disappears (alpha.1 issue)** | Alpha.1 hid the HUD and ink for ~60 ms on every screenshot. **Fixed since alpha.2:** Android 14+ captures app windows through Accessibility instead, so the HUD is never hidden. On Android 14+ the Accessibility capability can be stale after an app update or reinstall; on Android 8–13 the app uses the MediaProjection fallback where the HUD is never hidden either. | Make sure **DroidDive** is enabled in Settings → Accessibility → Downloaded apps, then toggle **DroidDive** off and on once and start a new session. If it still flickers, check the note in DroidDive Settings or re-enable Accessibility. On Android 8–13, a brief ink hide can still happen only while annotations/ripples are visible, never the HUD. |
| **HUD appears in the model's screenshots / the agent mentions the DroidDive pill** | You're on the MediaProjection fallback (Android 8–13, Accessibility off, or window capture unavailable/failed for that frame). The HUD is deliberately kept visible and may appear in frames; the model is instructed to ignore it. | Not a bug. On Android 14+, enable **DroidDive** in Accessibility (toggle it off/on once if window capture isn't active) to use flicker-free window capture. Tell the agent to ignore the floating DroidDive pill if it refers to it. |
| **Overlay / HUD not showing** | "Display over other apps" not granted, or an OEM background-popup permission is missing. | Grant **Display over other apps** / **Appear on top** in app settings. On Xiaomi/Redmi/POCO also enable **Display pop-up windows while running in background**. If permission is revoked mid-session, Android removes the HUD and the session ends. |
| **No sound from the agent** | Media volume is low, output is routed to a disconnected Bluetooth device, or another app holds audio focus. | Press volume-up (media volume, not call volume), check Bluetooth output, unmute the HUD, close apps playing audio, then end the session and start again. If captions update but there is no sound, it is a local audio-route issue, not the network. |
| **Bluetooth / audio focus problems** | Headset connected mid-session, a call, or another app took audio focus. | Connect your headset **before** you start. After a call or focus loss, playback may stay paused — Stop and start a new session. Don't run DroidDive during phone calls. |
| **Session dies in the background (after a few minutes or when the screen is off)** | OEM battery optimization, autostart restrictions, or Android stopping screen sharing on lock (Android 15+). | Set battery to **Unrestricted** and allow autostart/background running. See the OEM table below. Keep the screen on while live. |
| **Agent interrupts itself / cuts off mid-sentence (alpha.1 issue)** | In alpha.1, the agent's own voice leaked from the speaker into the mic and triggered the server's voice detection. **Fixed since alpha.2** with an echo gate (silent mic uplink while DroidDive speaks), manual interrupt, tuned voice detection, and best-effort platform echo cancellation/noise suppression. | If it still happens: lower the media volume or use a headset, avoid speakerphone in echoey rooms, close other noisy audio apps, or tap the mic/Interrupt button and ask again. Echo cancellation quality varies by phone. |
| **I talk while DroidDive is speaking and it ignores me** | Expected since alpha.2 (including alpha.3). While DroidDive speaks, your microphone uplink is silent on purpose so the agent's own voice can't make it interrupt itself; voice barge-in is disabled. | Press **Interrupt** on the bar or in the app while it speaks. Playback stops, the rest of that reply is dropped, and after ~0.25 s you can speak. When DroidDive is quiet, the same button mutes/unmutes. |
| **A tap lands on the wrong control** | The model's coordinate estimate was slightly off, the screen changed between frames, the tap snapped to a different nearby control within ~28 dp (24 dp for long-press), or the app has overlapping/dense controls. | Ask by label instead: "tap Send" (uses `tap_text`). Ask the agent to inspect the UI tree first if labels are unclear. Wait a moment after the screen changes so a fresh frame is sent. The agent receives `actual_x`/`actual_y`, `snapped`, `target`, and `method`, so it can tell what was really hit; ask it to try again with the reported target. |
| **"I won't use that inside …" / tool denied by safety** | You're on a protected screen (banking, payment, crypto, password manager, system Settings, permission dialog, installer, Play Store), typing into a password field, typing a card-like number, or sending text over 4,000 characters. (If denials seem missing, check that **Strict safety** is on in Settings.) | That's expected. Leave the protected screen and ask again, or do the action yourself. The agent can still explain the steps aloud. |
| **DroidDive asks too often, or not often enough** | The line **It asks you first** in Settings decides. | Choose *Before important steps*, *Before every risky-looking step* or *Never*. It counts from the next time you go live. |
| **Session closes after about 2 minutes of silence** | The Gemini Live API closes sessions after 120 seconds with no input from the app (close code 1008, "client inactivity"). In practice this hits when the **microphone is muted** for 2 minutes (muting stops the audio stream), or if mic capture stalls. While unmuted, audio chunks — including silent PCM while DroidDive speaks — keep the session alive. | Start a new session with **Start talking**. Keep the mic unmuted while you work, or type/speak periodically. |
| **"Connection lost" / network error** | Wi-Fi or mobile data dropped, or the server closed the socket. | Check your connection and press **Start talking** again. This preview runs one session at a time and does not reconnect automatically; nothing from the old session is saved. |
| **Microphone unavailable mid-session** | Another app took the mic, or microphone permission was revoked. | Open the app from the menu of the bar to type instead, or Stop and re-grant Microphone in app settings. |
| **Secure app or video shows black to DroidDive** | The app uses `FLAG_SECURE` (banking, password managers, DRM video such as Netflix). | Expected. DroidDive cannot see or act there; use those apps yourself. |
| **Notification / Stop in shade missing (Android 13+)** | Notification permission denied. | Settings → Apps → DroidDive → Notifications → Allow. The floating bar still works. |
| **"App not found" when asking to open an app** | The app isn't installed, or the name didn't match its launcher label. | Use the exact app name shown under its icon, or open the app yourself first and ask for help on screen. |
| **Key stopped working after changing screen lock / reinstall** | Android Keystore invalidated the old encryption key or app data was cleared. | Paste the API key again in Settings. |
| **Old alpha.2 still installed / DroidDive appears as a second app** | Expected: DroidDive has a new Android package (`dev.droiddive.android.debug`), so alpha.3 cannot update the old alpha.2 app in place. | Keep both apps side-by-side or uninstall the old alpha.2 app manually (its key and settings go with it). Open **DroidDive** and complete setup fresh. |
| **Can't install an update over an existing DroidDive build** | The existing build is signed with a different key (for example, a CI artifact signed with another debug key), or you are moving to a future release-signed build. | If Android reports a signature mismatch, uninstall the older DroidDive debug build, then install the new APK. Expect to re-enter your key and settings. |

### Keep the session alive on aggressive OEMs

| Brand | Settings to change |
|---|---|
| **Xiaomi / Redmi / POCO (MIUI, HyperOS)** | Settings → Apps → Manage apps → DroidDive: enable **Autostart**, set battery to **No restrictions**, and enable **Display pop-up windows while running in background** (other apps → Display over other apps). |
| **Samsung (One UI)** | Settings → Battery → Background usage limits: make sure DroidDive is not in *Sleeping apps* or *Deep sleeping apps*. Settings → Apps → DroidDive → Battery → **Unrestricted**. |
| **Huawei / Honor (EMUI)** | Settings → Apps → App launch: turn **Manage automatically** off for DroidDive and enable **Auto-launch**, **Secondary launch**, and **Run in background**. Battery → App launch / optimization → don't optimize DroidDive. |
| **OnePlus / Oppo / Realme / Vivo** | Allow **Auto-launch** and background activity for DroidDive; set battery to unrestricted; lock DroidDive in the recent-apps view if your ROM offers it. |
| **Stock Android / Pixel** | Settings → Apps → DroidDive → Battery → **Unrestricted**. |

---

## 10. Privacy at a glance

- **Sent to Google while live:** microphone audio (silent PCM while DroidDive is speaking; nothing while muted), downscaled screen frames (≤1 FPS; defaults 1280 px long side / JPEG 70; from Accessibility window capture on Android 14+ or MediaProjection fallback), typed text, UI-tree text, and tool results — direct from your phone to `generativelanguage.googleapis.com`. No developer server. DroidDive does not save frames.
- **Stored on your phone:** your API key, encrypted with Android Keystore (AES-256-GCM); settings. Both are excluded from cloud backup and device transfer. DroidDive stores its data only in its own app storage; the old alpha.2 app keeps its own data separately until uninstalled.
- **Not saved:** no audio recordings, no screenshots, no transcripts on disk, no analytics. Captions/transcripts live in memory only and are cleared when the session ends (no later than when the next session starts) and when the app restarts.
- **Free tier:** per Google's Gemini API terms, free-tier content may be used to improve Google products and may be read by human reviewers. Use a paid key or non-sensitive content if that matters to you.

Full details, including how to revoke your key: [`PRIVACY.md`](PRIVACY.md).
