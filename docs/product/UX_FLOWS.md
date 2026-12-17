# DroidDive — UX Flows & UI Copy

v1.0 · 2026-12-17 · Owner: PM-1 (Product & UX) · Companion to `PRD.md`
Scope: MVP (P0) flows. Audience: Android/Compose, overlay, and service engineers; QA; docs.

**Build phasing (per `CEO_BRIEF.md` and `PRD.md`):** this document specifies the full P0 target. For the single-day hackathon slice, long-press, hardware key events, URL deep links, extra ink shapes, and the confirmation card (6.2) are deferred. Until the confirmation card exists, every confirm-first tool call must be **refused, never executed**, with HUD copy "I can't do that yet." and a tool refusal result. P1/P2 items (transcript history, HUD preferences, extended OEM help) are called out where relevant.

## 0. Design principles

1. **One decision per screen.** No screen asks for more than one thing.
2. **Plain words, never platform jargon.** Say "show controls over other apps", not "overlay permission"; "let DroidDive tap and type for you", not "AccessibilityService"; "screen sharing", not "MediaProjection". It is acceptable to name the Android setting label the user must look for ("Display over other apps", "Accessibility", "Start now") because they will see those exact words in system UI.
3. **Explain, then hand off to Android.** Every permission has a short in-app rationale screen *before* the system dialog, plus a deep link and auto re-check when the user returns to the app.
4. **Progress is visible and resumable.** The five-step checklist is the single source of truth; leaving mid-step loses nothing.
5. **State is never a mystery.** The HUD always says what is happening in plain words ("Listening", "Thinking", "Speaking", "Connecting…", "Paused", "Muted").
6. **Stop is always one tap** (HUD red Stop, plus notification Stop) and takes effect immediately. Nothing asks "are you sure?" to stop.
7. **Trust before automation.** The agent's risky actions are previewed and confirmed; safe actions are shown with visible ink/ripples.
8. **Accessible by default.** ≥ 48 dp targets, 16 sp body text, content descriptions, 4.5:1 contrast, icon + text (never color alone). HUD captions ≥ 18 sp, scalable.

## 1. Screen map

| Screen | Type | Purpose |
|---|---|---|
| Welcome | Compose full screen (first launch only) | Value proposition + disclosure; "Get started" |
| Home | Compose full screen | Readiness checklist, big **Go Live**, example prompts, disclosure |
| API key | Compose | Paste + validate Gemini API key |
| Permission steps (Mic, Overlay, Accessibility, Notifications) | Compose | Rationale → system UI → auto-detect on resume |
| Ready | Compose | All five green; "Start my first session" |
| Settings | Compose | Masked key, replace/remove key, privacy, about |
| Live session | System apps + HUD overlay + ink overlay | Voice/text conversation, screen vision, actions, annotations, confirmation cards, "Type instead" sheet |
| Ended | Snackbar/banner on Home; notification removed | Reassure "Nothing was saved"; offer Go Live |

Navigation: Welcome is shown once. After that the app always opens on **Home**. Hardware/gesture Back from any onboarding sub-screen returns to Home; progress stays. Back from Home sends the app to background (never ends a live session).

## 2. First-run onboarding and permission flow

**Order:** Welcome → API key → Microphone → Display over other apps → Accessibility → Notifications → Ready → (Go Live → screen-capture consent).

API key is first because it can require leaving the app for a browser, and the user should discover that cost immediately. Screen capture is deliberately **not** in onboarding: it must be consented fresh every session, and onboarding should not look like it is asking for screen access on day one without context.

Each checklist step has states: `To do` → `In progress` → `Done` (✓) or `Needs attention`. Opening a step and returning triggers an immediate re-check (`onResume`); if the permission is granted, show a brief inline confirmation ("All set — you can see controls over other apps.") and advance to the next step.

### 2.1 Welcome (first launch only)

- **Title:** "Meet DroidDive"
- **Body:** "Talk to your phone like a helpful friend sitting next to you. DroidDive can see your screen, show you where to tap, and do it for you when you ask."
- Three icon bullets:
  - "Ask out loud — or type."
  - "I'll highlight, point, and tap for you."
  - "Stop anytime with one tap."
- **Disclosure box (always visible, not behind a link):** "While you're live, what's on your screen and what you say are sent to Google Gemini so DroidDive can help. Nothing is recorded or saved on your phone."
- **Primary:** "Get started" ("Takes about 2 minutes" as helper text)
- **Secondary:** "How DroidDive keeps you safe" (opens short static sheet: blocklist, confirmations, no recordings, Stop).

### 2.2 API key

- **Title:** "Connect to Gemini"
- **Body:** "DroidDive uses a Google Gemini API key to think and talk. It's free to start, and your key stays encrypted on this phone."
- **Numbered steps:**
  1. "Tap **Get my key** to open Google AI Studio."
  2. "Sign in and tap **Create API key**, then copy it."
  3. "Come back here and paste it below."
- **Buttons:** "Get my key" (opens browser to `aistudio.google.com/apikey`; app keeps state), "Paste" (reads clipboard only on tap; never on screen entry), **Primary** "Save and check".
- **Field:** label "API key", placeholder "Paste your key here", masked after entry; helper "Starts with AIza… Length is about 39 characters."
- **Privacy line:** "We never show your full key or write it to logs."

| Situation | Inline message | Actions |
|---|---|---|
| Empty field | "Paste your key first." | — |
| Bad format | "That doesn't look like a Gemini API key. It usually starts with AIza and is about 39 characters." | "Paste again" |
| Checking | "Checking your key…" (spinner, button disabled) | — |
| Valid | "Connected! Your key is saved securely." (green check) | "Continue" |
| Rejected (400/401/403) | "Google didn't accept this key. Copy it again from AI Studio and check for extra spaces." | "Get a new key", "Try again" |
| Offline/timeout | "Couldn't reach Google. Check your internet and try again." | "Try again" |
| Busy (429) | "Google is busy right now. Wait a minute and try again." | "Try again" |

Back from browser resumes here automatically; if the clipboard contains an `AIza…` string, show an optional chip "Paste key from clipboard?" — tapping it fills the field. Never auto-fill.

### 2.3 Permission step pattern

Every permission step is a Compose screen with: icon, title, 1–3 sentence rationale, a "what you'll see next" line, a primary button that launches the system UI, and a "Not now" (or "Back") text button. The system dialog is never styled or faked. If the user declines or returns without enabling, the screen stays with a **recovery card** (see 2.4–2.7) and the checklist item reads `Needs attention`.

### 2.4 Microphone

- **Title:** "Let DroidDive hear you"
- **Body:** "DroidDive listens only while you're live, so you can just say what you need. When the session ends, the microphone turns off."
- **Next line:** "Android will ask to allow the microphone. Tap **While using the app**."
- **Primary:** "Continue" → system mic dialog.
- **Declined recovery:** "The microphone is off. DroidDive needs it to hear you — you can still type, but hands-free won't work." Buttons: "Try again" (re-request if allowed), "Open Settings" (app details → Permissions → Microphone).

### 2.5 Display over other apps (overlay)

- **Title:** "Show controls over other apps"
- **Body:** "While you're live, DroidDive shows its control pill and helpful drawings on top of whatever app you're using. You'll turn this on in the next screen: find **DroidDive** and switch on **Display over other apps** (some phones call it **Appear on top**)."
- **Primary:** "Open settings" → Android overlay access screen for DroidDive.
- **Auto-check on return:**
  - Granted: inline "All set — you can see controls over other apps." → next step.
  - Not granted: **Recovery card:** "It's still off. Look for **Display over other apps** or **Appear on top** and turn it on for DroidDive." Buttons: "Open settings again", "Where do I find it?" (OEM help sheet: Samsung: Settings → Apps → DroidDive → Appear on top; stock/Pixel: Settings → Apps → Special app access → Display over other apps; Xiaomi/Redmi: Settings → Apps → Manage apps → DroidDive → Display pop-up windows while running in background).

### 2.6 Accessibility ("tap and type for you")

- **Title:** "Let DroidDive tap and type for you"
- **Body:** "Android calls this **Accessibility**. It lets DroidDive read what's on screen and tap, scroll, and type for you when you ask — and only while you're live. DroidDive never uses it in the background."
- **Warning callout:** "Android will show a warning that DroidDive can view and control your screen. That's expected for this feature — you can switch it off in Settings anytime."
- **Steps card:**
  1. "Tap **Open settings**."
  2. "Find **DroidDive** under **Downloaded apps** (some phones say **Installed services** or **Installed apps**)."
  3. "Turn on **DroidDive** and confirm."
- **Primary:** "Open settings" → Android Accessibility settings.
- **Auto-check on return:**
  - Enabled: "All set — DroidDive can tap and type for you while you're live." → next step.
  - Not enabled: "DroidDive isn't switched on yet. On some phones it's under **Downloaded apps** or **Installed services**." Buttons: "Open settings again", "Open App info" (secondary).
  - **Restricted settings** (sideloaded APK on Android 13+ blocks the toggle with "Restricted setting"): "Android blocked this switch because DroidDive wasn't installed from the Play Store. Open **App info** → tap **⋮** → **Allow restricted settings**, then come back and turn on Accessibility." Buttons: "Open App info", "Open accessibility settings".

### 2.7 Notifications

- **Title:** "Keep Stop one swipe away"
- **Body:** "While you're live, a notification shows that DroidDive is listening and puts a **Stop** button in your notification shade."
- **Next line (Android 13+ only):** "Android will ask to allow notifications. Tap **Allow**."
- **Primary:** "Allow notifications" (runtime dialog on Android 13+; on older versions skip directly to Done).
- **Declined recovery:** "Notifications are off. Without them, Android won't show DroidDive's Stop button in your shade. Turn them on in Settings." Buttons: "Open settings", "Try again".

### 2.8 Ready

- **Title:** "You're all set!"
- **Body:** "Five quick checks done. Open any app, tap **Go Live**, and ask for help."
- Five-row summary with ✓ (Connect to Gemini · Microphone · Display over other apps · Tap and type · Notifications).
- **Next-up note:** "Next, Android will ask what to share. Choose **Entire screen** and tap **Start now**."
- **Primary:** "Start my first session" (runs the Go Live flow below directly). **Secondary:** "Back to home".
- Return visits to Home with things missing never show Ready; the checklist shows what remains.

## 3. Compose Home screen

### 3.1 Layout (top to bottom)

1. **Top app bar:** "DroidDive" (left), Settings gear icon (right, content description "Settings").
2. **Hero card:** headline, tagline, big primary button (56 dp tall), helper line under the button.
3. **Setup card** (hidden once all five are Done and the user has gone live at least once; a compact "Setup complete ✓" row remains in Settings): title, five checklist rows (icon, title, one-line reason, status chip, action button).
4. **"Try saying" card:** three example prompts as tappable chips. When idle, tapping a chip copies the prompt to the clipboard and shows the snackbar "Copied. Say it out loud or paste it once you're live." When a session is live, tapping a chip opens the "Type instead" sheet with the prompt prefilled.
5. **Safety disclosure** (small text, always visible on Home).
6. **Footer:** "DroidDive is open source · v1.0".

### 3.2 Exact Home copy

| Element | Copy |
|---|---|
| App title | "DroidDive" |
| Tagline | "Ask out loud. I'll show you where to tap — and do it for you." |
| Primary button — setup incomplete | "Finish setup (2 left)" — count = unfinished items |
| Primary button — ready | "Go Live" |
| Helper under Go Live | "Uses your screen and mic until you tap Stop." |
| Helper under Finish setup | "Takes about 2 minutes." |
| Setup card title | "Get ready" / when complete: "You're all set" |
| Status chips | "Done" · "To do" · "Needs attention" |
| Row 1 title | "Connect to Gemini" |
| Row 1 detail | "Add your Google AI Studio key. It stays encrypted on this phone." · done: "Key saved securely" · problem: "Your key isn't working — tap to fix" |
| Row 1 actions | "Add key" / "Fix" / "Replace" |
| Row 2 title | "Let DroidDive listen" |
| Row 2 detail | "So you can talk to it. The mic is only on while you're live." |
| Row 2 actions | "Allow" / "Fix" |
| Row 3 title | "Show controls over other apps" |
| Row 3 detail | "Puts the control pill and drawings on top of any app while you're live." |
| Row 3 actions | "Allow" / "Fix" |
| Row 4 title | "Let DroidDive tap and type for you" |
| Row 4 detail | "Reads the screen and acts for you — only while you're live." |
| Row 4 actions | "Turn on" / "Fix" |
| Row 5 title | "Keep Stop in your notification shade" |
| Row 5 detail | "Shows a live notification with a Stop button." |
| Row 5 actions | "Allow" / "Fix" |
| Incomplete tap on primary | Scrolls to first unfinished row, focuses it, snackbar: "Almost there — finish ‘<item>’ first." |
| Try saying title | "Try saying" |
| Example 1 | "What does this screen mean?" |
| Example 2 | "Help me turn off notifications for this group." |
| Example 3 | "Read this message to me." |
| Disclosure | "While you're live, DroidDive sends what's on your screen and what you say to Google Gemini to answer you. Nothing is recorded or saved. Stop anytime with the red Stop button." |
| Returning mid-setup hint | Unfinished rows keep "To do"; first unfinished row shows a small "Next" tag. |

**Home visual notes:** Go Live is the only filled, high-emphasis button; Stop red (`#D32F2F` family) is reserved for live-session controls. Checklist rows collapse the detail line to one line with ellipsis when space is tight; full text is the accessibility label. Once setup is complete, the Hero card grows and a subtle "5 of 5 ready ✓" row appears under the button.

**Settings screen copy:** "Settings" · "Gemini API key": "••••••••••••1234" with buttons "Replace key", "Remove key" (confirm sheet: "Remove your key? You won't be able to go live until you add one again." / "Remove key" · "Keep key") · "Privacy & safety" (same disclosure + blocklist explanation: "DroidDive won't look at or act on banking, payment, password, installer, or system security screens. Some actions, like sending or deleting, always ask you first.") · "About" ("DroidDive v1.0 · Open source · Not affiliated with Google") · "Permissions" (five rows with current status and Fix buttons).

## 4. Go Live flow (from Home)

Precondition: all five checklist items Done. If not, Home intercepts as in 3.2.

1. **Tap Go Live.** Button shows inline spinner + "Getting ready…" (disabled).
2. **Mic safety net:** if `RECORD_AUDIO` was revoked since onboarding, show the 2.4 rationale + system dialog; if denied, abort with snackbar "DroidDive needs the microphone to hear you. Tap Fix beside 'Let DroidDive listen'." and return to Idle.
3. **Foreground service starts first** (Android 14+ requirement): notification appears with title "DroidDive is getting ready" / text "Starting your session…" / action "Stop". The HUD pill appears at the top center of the screen in state **Connecting** with sublabel "Starting session…" so the user sees something is happening before the system consent dialog.
4. **Pre-consent sheet (Compose, over Home):**
   - **Title:** "Share your screen with DroidDive"
   - **Body:** "Android will ask what to share. Choose **Entire screen**, then tap **Start now**. DroidDive only sees your screen while you're live, and never saves it."
   - **Buttons:** "Cancel" (text) · "Continue" (filled).
   - **Cancel:** stops the service, removes HUD/notification, returns to Home with the Go Live flow cancelled silently (no error).
5. **System screen-capture dialog** (Android 14+: choose "Entire screen" vs "A single app"; Android 15+ may show a screen-sharing chip in the status bar after approval). We never draw over or automate this dialog.
   - **User cancels/denies:** service stops, HUD + notification removed; Home shows a calm inline note under Go Live: "Screen sharing is needed so DroidDive can see what you're working on. Tap Go Live when you're ready." (no error styling).
   - **User approved:** HUD sublabel "Connecting to Gemini…" while the Live session sets up; audio and video are not sent until `setupComplete`.
   - If the user chose "A single app" (Android 14+), the session still works inside that app. First time this happens, show a one-time HUD caption: "Sharing one app only. To get help in any app, tap Stop and choose Entire screen."
   - **Capability gap note:** Android does not reliably report single-app vs entire-screen selection, so this hint is best-effort content-based, not a hard guarantee.
6. **Connection established:** HUD switches to **Listening**; notification updates to "DroidDive is live" with actions "Mute" and "Stop". First session only: a dismissible coach bubble beside the HUD says "I'm listening. Open any app and ask me for help." with button "Got it".
7. **Opening Home while live:** the session keeps running (HUD stays on top). The hero button becomes a red outlined **"Stop session"** with helper text "DroidDive is live. Use the control pill on top of your apps to talk, type, or stop." Tapping "Stop session" runs the normal Stop flow (5.5).

Targets: HUD "Connecting" visible ≤ 300 ms after tapping Go Live (excluding time the user spends in system dialogs); Live ≤ 5 s after approval on a healthy network.

**Typical first-session path:** after "Listening", the user presses Home/Recents (HUD stays on top), opens any app, and starts talking. The HUD must remain above other apps and survive app switches.

## 5. Main live session: states, transitions, HUD

### 5.1 State machine

| State | Entered when | HUD pill text | Caption area | Microphone / video / audio | Exits to |
|---|---|---|---|---|---|
| **Connecting** | Go Live through `setupComplete` (incl. FGS start, consent, socket setup) | "Connecting…" + step sublabel ("Starting session…", "Connecting to Gemini…") | Hidden | Mic muted (no frames sent); video held; no playback | Listening (setupComplete) · Ended (fail/cancel/Stop) |
| **Listening** | `setupComplete`, agent turn ends, interruption handled, or resumed from Paused | "Listening" (gentle level dots when voice detected) | Shows "You: <last utterance>" for ~3 s, else hint "Ask me anything about what's on screen." on first session only | Mic streaming; video ≤ 1 FPS; silent | Thinking · Speaking · Muted · Paused · Ended |
| **Thinking** | User's turn ends (server detects end of speech, no model audio yet) or a tool is executing | "Thinking…" or action label, e.g. "Tapping 'Send'…" | Keeps last "You: …" line | Mic streaming (ready for barge-in); video streaming; no playback | Speaking (first audio) · Listening (`turnComplete` with no audio) · Ended |
| **Speaking** | First model audio chunk for a turn arrives | "Speaking" | Live agent caption, 2 lines, auto-scrolling upward, latest words visible | Playback 24 kHz; mic streaming for barge-in; video streaming | Listening (interrupted or `turnComplete` + playback drained) · Ended |
| **Muted** (badge on Listening/Speaking) | User taps the mic button (or notification "Mute") | Mic-off icon + "Muted" | "Muted — tap the mic to talk, or type." (shown 4 s, then collapses) | No mic frames sent; playback of any current utterance continues; video continues; app sends silent keep-alive so the session doesn't idle out | Previous state on unmute |
| **Paused** (Protected screen) | Foreground app/window matches blocklist, or capture unavailable for a protected surface | Shield icon + "Paused — protected screen" | "I don't look at or touch banking and security screens. Leave this screen to continue." | Mic frames stopped; playback flushed; video stopped; ink cleared; pending tool calls cancelled/refused | Listening on leaving protected screen (auto-resume) · Ended |
| **Asleep** (screen off/locked, automatic) | `ACTION_SCREEN_OFF` or keyguard showing | HUD not visible (system hides overlays on lock) | — | Mic frames stopped; video stopped; playback stopped; socket kept warm with low-rate keep-alive up to 2 min | Previous live state within 1 s of unlock |
| **Ended** | Stop tapped (HUD or notification), fatal error, capture stopped, overlay revoked, permission loss requiring end | HUD removed; ink cleared; notification removed | — | Everything stops ≤ 200 ms target (max 500 ms); FGS stops; session memory wiped | Idle (Home) |

**Transition rules**

- **Mic before `setupComplete`:** never send audio or video; the server requires setup first.
- **User starts speaking while Speaking:** the app must go quiet immediately. On local speech onset and/or server `interrupted`, flush AudioTrack within 150 ms (max 300 ms), drop remaining model audio, truncate the agent caption to what was actually heard, and switch the pill to "Listening". No "sorry to interrupt" is necessary; the agent just answers.
- **Captions:** while Speaking, show `outputTranscription` text; while Listening, show the last finalized `inputTranscription` line as "You: …" for ~3 s. Captions never block touch.
- **Turn end:** `turnComplete` with no audio → Listening. If audio is still draining, stay Speaking until playback ends.
- **Mute:** toggles only input. Unmute returns to Listening. Muting during Connecting is disabled. Typing still works while Muted.
- **Idle hints:** after ~75 s with no voice, typed input, or agent speech while Listening, caption shows "Still there? Tap the mic and say something, or type." The app keeps the connection alive with a minimal text ping before the 120 s server inactivity limit; if the server still closes the socket, follow the timeout error flow.
- **Screen switching:** HUD and ink remain above other apps. Entering a protected surface triggers Paused before any frame or tool call leaves the device.
- **Typing:** the HUD's keyboard button opens the "Type instead" bottom sheet (see 5.2); closing it collapses the keyboard back to the pill.

### 5.2 HUD anatomy and exact copy

The HUD is a classic-View overlay (`WindowManager`), draggable, snapping to the nearest screen edge horizontally, vertical position free, position remembered. It is the only always-visible chrome during a session; ink sits beneath it.

**Collapsed pill (default):** one horizontal rounded bar, max width ~92% of screen, height ≥ 48 dp, with:
1. **State indicator:** icon + text label. Listening = mic/level icon; Thinking = three dots; Speaking = speaker/wave; Muted = mic-off; Paused = shield; Connecting = spinner.
2. **Caption chip** (only when Speaking or showing "You: …" / hints / action feedback): stacked *above* the pill, max 2 lines, 18 sp minimum, dark translucent background, white text, rounded 16 dp. Tapping the caption opens the "Type instead" sheet with the last few caption lines shown above the text field. The caption never intercepts touches outside its own bounds.
3. **Action buttons** (each ≥ 48 dp visual + touch target, separated by 8 dp):
   - **Mic**: toggles mute. Icon-only with content description "Mute microphone" / "Unmute microphone"; when muted, shows a slash icon and a small "Muted" label.
   - **Type**: keyboard icon, content description "Type a message instead".
   - **Stop**: red filled rounded button with white square icon and text "Stop" (always visible, never collapsed into a menu), content description "Stop session".

**Pill labels and captions (exact strings):**

| Key | Copy |
|---|---|
| `hud.connecting` | "Connecting…" |
| `hud.connecting.starting` | "Starting session…" |
| `hud.connecting.socket` | "Connecting to Gemini…" |
| `hud.listening` | "Listening" |
| `hud.thinking` | "Thinking…" |
| `hud.speaking` | "Speaking" |
| `hud.muted` | "Muted" |
| `hud.muted.caption` | "Muted — tap the mic to talk, or type." |
| `hud.paused` | "Paused — protected screen" |
| `hud.paused.caption` | "I don't look at or touch banking and security screens. Leave this screen to continue." |
| `hud.listening.hint` | "Ask me anything about what's on screen." (first session only) |
| `hud.idle.prompt` | "Still there? Tap the mic and say something, or type." |
| `hud.paused.mic_unavailable` | "Microphone unavailable. Tap Type to keep going, or Stop." |
| `hud.thinking.looking` | "Looking at the screen…" (only if observation lasts > 500 ms) |
| `hud.action.tap` | "Tapping ‘<target>’…" (generic: "Tapping…") |
| `hud.action.long_press` | "Pressing and holding ‘<target>’…" |
| `hud.action.type` | "Typing into ‘<field>’…" (never echoes password text) |
| `hud.action.scroll` | "Scrolling…" |
| `hud.action.swipe` | "Swiping…" |
| `hud.action.open_app` | "Opening <app>…" |
| `hud.action.open_url` | "Opening <site>…" |
| `hud.action.global` | "Going back…" / "Going to the home screen…" / "Opening recent apps…" |
| `hud.confirm.waiting` | "Waiting for your OK" |
| `hud.confirm.timeout` | "Not sent — I didn't get a yes." (verb matches action: "Not deleted…", "Not called…") |
| `hud.tool.failed` | "That didn't work — trying another way." (once) then "That didn't work. Ask me to try again." |
| `hud.tool.blocked` | "I can't do that on this screen." |
| `hud.tool.not_yet` | "I can't do that yet." (hackathon-slice fallback when confirm cards are not available) |
| `hud.tool.limit` | "Let's take a short pause — lots of steps at once." |
| `hud.coach` | "I'm listening. Open any app and ask me for help." + button "Got it" |
| `hud.single_app` | "Sharing one app only. To get help in any app, tap Stop and choose Entire screen." |
| `hud.speaking.caption_prefix` | none (agent words shown verbatim; max 2 lines) |
| `hud.listening.you_prefix` | "You: " |
| `caption.action.tap` content desc | "DroidDive tapped <target>" |
| `caption.ink` content desc | None — ink is decorative and excluded from accessibility focus. |

Caption behavior: when the agent's reply is long, captions show the live tail; the full transcript (P1) is a sheet opened by tapping the caption, not required for MVP.

**Ink and HUD touch rules:** the ink window is always `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` (pure click-through). The HUD window is focusable only while the "Type instead" sheet or a confirmation card is open; it never covers the full screen except for a dimmed confirmation scrim that has an explicit Cancel. Typing sheet is a Compose bottom sheet or IME-friendly overlay panel; while it is open the user can still see the app underneath above/behind it when possible.

### 5.3 "Type instead" sheet

- Title: "Type instead" · close (X, content description "Close typing")
- Text field placeholder: "Ask DroidDive anything…" (autofocus, send button becomes enabled when non-empty)
- Send button: label "Send", content description "Send message". After send, the sheet closes back to the pill and the keyboard hides so the app underneath is visible; pill state → Thinking. Blank input does nothing (Send disabled).
- Helper while Muted: "You're muted. Typed messages still work." (mic stays muted)
- Back closes the sheet without ending the session.

### 5.4 Notification copy (foreground service)

| Session state | Title | Text | Actions |
|---|---|---|---|
| Preparing | "DroidDive is getting ready" | "Starting your session…" | "Stop" |
| Live (Listening / Thinking / Speaking) | "DroidDive is live" | "Listening" / "Thinking" / "Speaking" (mirrors pill) | "Mute", "Stop" |
| Muted | "DroidDive is live" | "Muted — tap the mic in the pill to talk" | "Unmute", "Stop" |
| Paused (protected screen) | "DroidDive is paused" | "Protected screen — not looking or touching" | "Stop" |
| Stopped by system | "DroidDive stopped" | "Your session ended because its controls were hidden." (tap opens Home) | — (removed on swipe) |

Channel name: "Live session" · description: "Shows when DroidDive is listening and lets you stop it." Ongoing, low importance (no sound/vibration), visible on lock screen without content.

### 5.5 Ending a session

Stop (HUD red button, notification action, or fatal error) → HUD and ink disappear immediately, playback flushes, mic/capture close, FGS stops, notification is removed. If Home is opened within ~10 s, show a non-modal snackbar "Session ended. Nothing was saved." with no action; the Home screen is already back in Idle with **Go Live**. If the user is inside another app, nothing pops up — the pill simply vanishes and the app they were using remains in front.

## 6. Tool-action feedback

Every tool call has an observable consequence on screen, even before the action completes. There is no silent automation.

| Tool category | Tools | Visible feedback | Copy (HUD) | When executed |
|---|---|---|---|---|
| Observe | read UI tree, take screen snapshot | None if < 500 ms; otherwise subtle state label | "Looking at the screen…" | Immediately |
| Point | tap, tap by text | Target outline via UI-tree bounds for 300 ms (if bounds known) + tap ripple at the point | "Tapping ‘<target>’…" / "Tapping…" | Immediately for safe targets |
| Gesture | long press, swipe, scroll | Ripple + swipe trail / directional arrow along gesture | "Pressing and holding…", "Swiping…", "Scrolling…" | Immediately for safe targets |
| Input | type text, press key | Field highlight box around the focused input; typed text is never echoed in the HUD | "Typing into ‘<field>’…" | Immediately, except secure/blocked fields |
| Navigate | open app, open URL, global actions (back, home, recents, notifications) | Ripple on the triggering area or brief HUD-only feedback; no ink while a protected/system screen will open | "Opening <app>…", "Opening <site>…", "Going back…" | After guard checks. Web links (`http`/`https`) open immediately with the domain shown in the HUD; links that leave the browser/app (`tel:`, `sms:`, `market:`, `intent:`, app deep links that spend money or place calls) are confirm-first. |
| Annotate | draw box/circle/arrow/label/ripple | Ink appears directly (section 7) | None (pill keeps Listening/Thinking/Speaking, or "Showing you where…") | Immediately |
| Confirm-first | send message/email, place order/pay, delete, uninstall, call, submit a form that commits/spends, change account/password/security setting | Confirmation card (6.2); no ink/action until confirmed | "Waiting for your OK" | Only after user confirms |

### 6.1 Action pipeline (what the user experiences)

1. **Guard check (local, ≤ 50 ms, invisible):** is the surface protected? Is the tool allowed? Are arguments valid? Is this action confirm-first? Exceeding limits?
2. **Immediate visual ack (≤ 400 ms target):** ripple/outline/ink or label as above, and HUD action copy replaces the idle state text. The agent's speech usually overlaps and explains what it's doing.
3. **Execute once** and return the result (`toolResponse`) to Gemini, including failures. Actions are idempotent per tool-call id: a repeated call id never double-taps.
4. **HUD returns** to Thinking (briefly) then Speaking/Listening. The action label never stays longer than ~4 s without progress.

**Limits (design target):** at most **12 tool calls per user turn** and **40 per minute** (counting both executed and refused calls), at most **1 UI-mutating action in flight at a time**, and a 10 s timeout per action. When a limit is hit: no action is performed, HUD shows `hud.tool.limit`, and the tool response tells the model to pause and ask the user to continue. New user input resets the per-turn counter; the per-minute counter resets on a rolling window.

> **Implementation note (MVP):** `SafetyPolicy` enforces **24 tool calls per user turn** in strict
> mode (40 when strict safety is off) and resets the counter on new user speech/text. There is no
> separate per-minute window or HUD confirmation card in the preview; the other concurrency/timeout
> rules above remain design targets.

**Cancellation:** if Gemini sends `toolCallCancellation`, any not-yet-executed action is dropped, queued ink is removed, and the HUD label returns to Listening/Thinking. Already-executed actions are never "un-done" silently; the tool response reports their actual result so the agent can tell the user.

### 6.2 Confirmation card (confirm-first actions)

- **Placement:** anchored directly above/attached to the HUD on a dimmed scrim that covers only the lower portion of the screen where possible; never a full-screen takeover of the underlying app if avoidable. The agent's own overlay UI (card, HUD, typing sheet) is excluded from accessibility action targets, so the agent can never tap its own Confirm button.
- **Structure:** icon + title · body showing exactly what will happen (recipient + full message text up to 4 lines; merchant + amount; item name; contact/number) · reassurance line · two buttons: **Cancel** (outlined, left) and the action verb (filled, right). Default accessibility focus is on the title; neither button is auto-focused or auto-activated. Buttons are ≥ 48 dp.
- **Titles:** "Send this message?" · "Send this email?" · "Post this comment?" · "Delete this?" · "Uninstall <app>?" · "Call <name/number>?" · "Pay <amount> to <merchant>?" · "Place this order?" · "Submit this form?"
- **Primary button labels:** "Send" · "Post" · "Delete" · "Uninstall" · "Call" · "Pay <amount>" · "Place order" · "Submit" (never a generic "OK").
- **Body examples:** "To Alex Rivera: ‘Running late, be there at 6.’" + "DroidDive will tap Send for you." · "Delete ‘Draft 3’? This can't be undone." · "Pay $24.50 to Corner Cafe." · "DroidDive won't tap Send until you say so."
- **Voice path:** while the card is open, the agent asks a short yes/no question (e.g., "Should I send it?"). User speech "yes", "send it", "do it" confirms; "no", "cancel", "stop", "don't" declines. A declined card closes immediately; the agent answers "Okay, I didn't send it." Confirmation is accepted only while the card is open; confirmations are never inferred from earlier conversation ("send it" said before the card appeared does not auto-confirm).
- **Typing path:** "Type instead" remains available with the card open; typed "yes"/"no" counts as the answer; any other typed text is treated first as an answer if it clearly confirms/declines, otherwise the card stays open and the message is queued after the card resolves.
- **Timeout:** 30 s with no answer → auto-decline, card closes, HUD caption "Not sent — I didn't get a yes." (matching verb), tool response `user_declined`, session continues Listening.
- **New tool calls while a card is open** are not executed; they are held or returned as "waiting for user confirmation".
- **Rule:** confirmation is always required for these action classes, even if the user's original request already said "send it." One extra tap is the price of never sending the wrong message.
- **Hackathon slice fallback (no card yet):** refuse the call, HUD shows "I can't do that yet.", and the tool response tells the model the action is unavailable without confirmation; the agent may still explain how the user can do it themselves.

**Blocked actions** (surface blocklist, secure fields) never show a confirmation card; they show HUD "I can't do that on this screen." and return a refusal result so the agent can explain: "This looks like a banking screen, so I'll stay hands-off. I can still talk you through it."

## 7. Annotation UX (ink overlay)

**Visual language**

- **Palette:** ink accent cyan `#00E5FF` with a 1 px dark navy halo for contrast on light backgrounds; secondary accent amber `#FFC400`; tap ripples white core with accent ring. Labels: dark `#12161C` pill at 92% opacity, white text, accent left border. Never rely on color alone: every box on an interactive target is paired with a label or the agent's speech; tap ripples have a motion ring.
- **Strokes:** 3 dp lines, rounded caps/joins; box/circle fills at 12% alpha; arrows with a filled head pointed at the target edge, not covering it; label text ≥ 14 sp (16 sp preferred), max 32 characters, auto-wrapped to 2 lines max.
- **Placement:** shapes clamp to the visible app area, respecting status/navigation bar and cutout insets; labels offset above/below the shape and kept inside screen bounds; never place a label over the target's own text when space allows otherwise.

| Annotation | Trigger | Looks like | Lifetime |
|---|---|---|---|
| Box | Highlight control, region, or text | Rounded rect around bounds + optional label | Until next user turn, or 12 s, whichever first |
| Circle | Draw attention to an icon/spot | Ellipse around point/bounds + optional label | Same as box |
| Arrow | Point from label/caption to a target | Line + arrowhead from anchor to target | Same as box |
| Label | Short instruction ("Tap here", "Turn this on") | Pill with text, anchored near a shape or point | Same as box |
| Tap ripple | Any tap action | Expanding 2-ring ripple at the tap coordinates, 500 ms | ~500 ms |
| Swipe/scroll trail | Swipe/scroll gestures | Short tapered arrow/trail in gesture direction | ~600 ms |

**Rules**

- **Click-through, always.** Ink never intercepts touches, never shows an accessibility focus, never blocks the user from using the app underneath.
- **Stacking:** HUD is above ink; ink is above app content; max 8 live shapes (oldest dropped or merged when exceeded). A new annotation with the same id replaces the old one.
- **Clearing:** all ink clears on (a) a new user turn beginning (so the screen is clean for the next question), (b) the agent calling clear, (c) TTL expiry, (d) Stop or any session end, (e) entering a protected screen, (f) screen off/lock. Fade-out 200 ms (skip animation when battery saver is on).
- **Fade-in:** 150 ms scale/fade; no bouncing or looping motion that could distract from the app.
- **Protected surfaces:** ink is removed *before* a protected screen becomes visible; the ink window must not render over banking/payment/system permission screens even transiently.
- **Accuracy:** boxes prefer real UI-tree bounds from Accessibility over model-estimated pixel coordinates. If bounds are unknown, use the model's normalized coordinates × current displayed capture size and clamp.
- **No ink from the model directly without a tool:** annotations are only drawn via validated tool calls with type, coordinates, optional label, optional id. Label text is length-limited and plain text only (no markup, no URLs).
- **Copy shown in labels:** short imperatives such as "Tap here", "Turn this on", "Your account menu", "Type your name here". The agent should not write paragraph labels; if the explanation is longer it belongs in speech/captions.

## 8. Error and recovery states

The rule: say what happened, why (in plain words), and the one next action. Never show raw error codes, stack traces, "WebSocket", or "handshake".

| # | Situation | Where | Copy | Actions | Ends up |
|---|---|---|---|---|---|
| 1 | Offline at Go Live | Home (inline under Go Live) / HUD if connecting | "No internet connection. Connect to Wi-Fi or mobile data, then try again." | "Try again" | Idle |
| 2 | Gemini unreachable at connect (timeout 10 s) | HUD Connecting → Home banner | "Couldn't reach Gemini. Check your connection and try again." | "Try again" · "Close" | Idle |
| 3 | Socket drops mid-session | HUD | "Connection lost. Reconnecting…" (auto-retry twice, ~1 s then 2 s) → if still failing: "Lost connection. Your session ended. Nothing was saved." | "Try again" (on Home banner) | Ended → Idle |
| 4 | Key rejected (401/403) live or at start | HUD (3 s) then session ends; Home banner | Live: "Your API key isn't working. Update it in DroidDive." Home: "Update your Gemini key to go live." | Home: "Fix key" → 2.2 prefilled flow | Ended → Home |
| 5 | Rate limited / quota (429) | HUD | "Gemini is busy right now. Trying again in a moment…" (one automatic retry after ~3 s) → "Gemini is busy. Wait a minute, then tap Go Live again." | "OK" | Ended |
| 6 | Server/model error / unexpected close | HUD, then Home banner | "Something went wrong on Gemini's side. Tap Go Live to try again. Nothing was saved." | "OK" | Ended |
| 7 | Quiet for too long (75 s hint; 120 s server idle close) | HUD caption; on close, Home banner | Hint: "Still there? Tap the mic and say something, or type." Close: "The session timed out after a quiet spell. Tap Go Live to start again." | "OK" | Hint keeps session; close → Ended |
| 8 | Mic error mid-session (device busy, revoked) | HUD caption | "Microphone unavailable. Tap Type to keep going, or Stop." If permission revoked: "Mic turned off. Turn it back on in Settings to talk again." | "Settings" · "Type" · Stop always present | Session continues text-only, Muted badge; or Ended if session cannot continue |
| 9 | Screen sharing stopped by user/system (status-bar chip, Android 15+) | Notification (if user is in another app) + Home banner; HUD disappears | "Screen sharing stopped, so I ended the session. Nothing was saved." | — | Ended immediately |
| 10 | Accessibility turned off mid-session | HUD caption + Home banner after end | "Accessibility is off, so I can't tap or type for you. Turn it back on to let me act." | "Open settings" · "Keep talking" | Session continues voice-only (tool calls refused with "Accessibility is off"); resumes when re-enabled and user returns |
| 11 | Overlay permission revoked mid-session | System removes HUD; notification + Home banner | Notification: "DroidDive stopped" / "Your session ended because its controls were hidden. Tap to reopen." Home: "Turn on 'Display over other apps' to keep your controls visible while live." | "Fix" (deep link to 2.5) | Ended immediately |
| 12 | Capture consent denied or cancelled | Home | "Screen sharing is needed so DroidDive can see what you're working on. Tap Go Live when you're ready." | none (user retries Go Live) | Idle |
| 13 | Protected screen (banking, payment, installer, permission, security settings, password manager) | HUD | "Paused — protected screen" / "I don't look at or touch banking and security screens. Leave this screen to continue." | Stop (always) | Paused → auto-resume Listening on leaving screen |
| 14 | Agent action refused by guard (blocked surface, secure field) | HUD + agent speech | "I can't do that on this screen." (agent explains) | — | Session continues |
| 15 | Agent action fails in the UI (element gone, timeout 10 s) | HUD + agent speech | "That didn't work — trying another way." Once retried: "That didn't work. Ask me to try again." | — | Thinking → Speaking/Listening |
| 16 | Confirmation unanswered for 30 s | HUD caption | "Not sent — I didn't get a yes." (verb matches: "Not deleted…", "Not called…") | — | Card closes; Listening |
| 17 | Tool-call limit reached | HUD + agent speech | "Let's take a short pause — lots of steps at once." | — | Paused actions for 30 s; agent asks user to say "continue" |
| 18 | Screen turns off / phone locked | Silent | No copy on screen; session auto-pauses | Unlock resumes | Asleep → previous state ≤ 1 s after unlock |
| 19 | Fatal first-run permission loss at Go Live | Home inline | "DroidDive needs the microphone to hear you. Tap Fix beside 'Let DroidDive listen'." | "Fix" | Idle |

**Reconnect policy (case 3):** during the 2 automatic retries, mic and video are not sent, ink clears, and HUD shows the reconnecting label with a spinner. A retry never replays old audio; it reconnects, waits for `setupComplete`, then resumes Listening and tells the agent via a text turn that the screen may have changed. After two failures, end the session cleanly.

**Non-goals for error UX:** no modal dialogs that cover the app for recoverable voice-session errors (HUD captions and notification-first feedback preferred); no retry loops without user-visible state; no blaming the user.

## 9. Accessibility and copy checklist

- Every icon-only control (Settings gear, close, mic, type) has a content description; Stop has visible text in addition to its icon.
- Session state changes are announced to TalkBack at most once per state change and never interrupt the user mid-typing ("DroidDive: Speaking", "DroidDive: Listening"). Captions are not a live region by default (to avoid reading every word twice while the agent speaks); they are readable via focus.
- Ink is decorative and excluded from accessibility; its meaning must always also exist in agent speech (e.g., "I've put a box around Settings at the top right").
- Buttons and chips have text labels, not color-only states; "Done" carries a check icon and word.
- Copy rules: second person, contractions, ≤ 16 words per sentence where possible, no "just", "simply", "oops", no exclamation marks in errors, sentence case for buttons, action verbs on buttons ("Save and check", not "Submit").
- Numbers and targets quoted here (1 FPS, latencies, 12 calls/turn, 40/minute, 30 s confirm timeout, 75 s idle hint, 120 s server idle, 8 ink shapes, 32-char labels, 30 s tool limit pause) are the product baseline from `PRD.md`; implementation constants should match or be stricter.

## 10. Platform assumptions, verification notes, and risks

- **Permission intents (verify against targetSdk 37):** overlay via `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` with `package:dev.droiddive.android`; accessibility via `Settings.ACTION_ACCESSIBILITY_SETTINGS` (or `ACTION_ACCESSIBILITY_DETAILS_SETTINGS` when available); notifications via `Settings.ACTION_APP_NOTIFICATION_SETTINGS`; app details via `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`; mic runtime permission `RECORD_AUDIO` first.
- **Android 14+ ordering:** start the `mediaProjection`-typed foreground service before requesting/using MediaProjection; the pre-consent sheet and notification wording ("getting ready") are designed around that. Android 14+ also lets users share a single app; Android 15+ adds a status-bar screen-sharing chip. Flow 4 and error #9 cover both, with single-app detection treated as best-effort only.
- **Restricted settings:** sideloaded APK installs (the primary distribution for an open-source app) can hit "Restricted setting" on Accessibility on Android 13+; the 2.6 recovery card is required, and docs should show the same steps with screenshots.
- **OEM variance:** Samsung, Xiaomi, and others rename "Display over other apps" and place Accessibility under different menus; the help sheet in 2.5/2.6 is a mitigation. QA should test at least Pixel + Samsung + Xiaomi if devices are available.
- **Overlay vs. secure windows:** Android blocks overlays over some secure/system windows; the "Paused" state and the always-available Stop button are the user-facing contract when that happens.
- **Voice confirmation ambiguity:** short yes/no words can be misrecognized inside noisy audio. Mitigation: the card stays open until a clear answer, typed confirmation always works, and silence auto-declines. If transcripts show false positives in testing, narrow accepted phrases to explicit verbs ("yes, send", "confirm send").
- **Barge-in timing:** the 150 ms silence target depends on local speech-onset detection in addition to the server `interrupted` event; the UX (pill flips to Listening and audio stops immediately) must not wait on round-trip latency.
- **P1 hooks:** transcript sheet (opened from a "History" link in the "Type instead" sheet), full "what I did" action log, HUD size/opacity/side preferences, and a "What can DroidDive do?" walkthrough on Home are designed to slot into the existing surfaces without changing these flows.
