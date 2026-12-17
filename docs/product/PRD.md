# Skydive Android — Product Requirements Document (PRD)

v1.0 · 2026-12-17 · Owner: PM-1 (Product & UX) · Status: MVP baseline
Sources: `docs/team/CHARTER.md`; `CEO_BRIEF.md`; ai.google.dev Live API docs; developer.android.com docs (2026-12-17).

## 1. Vision and problem

When people get stuck in an Android app, nothing on the phone can *see* the screen, *talk* them through it, *point* at the right control, and *do it* on request. Existing computer-use agents need a PC, root, or Shizuku. **Skydive** makes any Android 8.0+ phone a standalone, open-source, voice-first screen agent powered by Gemini 4 Live (`models/gemini-4-live`, Live API WebSocket).

**Goal:** a first-time non-technical user goes from install to a useful live session in under 3 minutes without external docs, always knows what the agent is doing, and can stop it in one tap.

## 2. Personas

- **Maya, 34 — Everyday navigator.** Comfortable with chat and shopping, lost in settings and forms. Needs plain-language "what do I tap next" help. Success: the agent explains, highlights, and taps through with her.
- **Sam, 41 — Hands-busy multitasker.** Phone propped up while cooking or moving. Needs spoken answers and interruption without touching the screen. Success: conversational latency and reliable barge-in.
- **Rosa, 62 — Low-vision / motor-access user.** Struggles with small text and dense UIs. Needs the screen read, clearly marked, and operated. Success: clear callouts, read-aloud captions, fewer taps.

## 3. Jobs to be done

1. When stuck on a screen, help me understand it and show or perform the next step so I finish without asking a person.
2. When my hands are busy, let me ask out loud about what is on screen and interrupt the answer.
3. When an app is hard to read or tap, read it, highlight it, and act for me.
4. When the agent acts, show me what it is doing and let me stop instantly.
5. When setting up, make the API key and Android permissions feel plain, safe, and reversible.

## 4. MVP features and priorities

**P0 (required for release)**

|ID|Feature|Summary|
|---|---|---|
|P0-1|Guided onboarding|Readiness checklist (API key, mic, overlay, accessibility, notifications) with one-tap fix.|
|P0-2|Secure API key|Paste, validate live, encrypt at rest, never log, replace/remove.|
|P0-3|One-tap Go Live|Checks readiness, mic, foreground service, per-session capture consent, connects.|
|P0-4|Live voice|16 kHz PCM in, 24 kHz out, barge-in, live captions.|
|P0-5|Live screen vision|JPEG frames ≤ 1 FPS, adaptive throttling, paused on protected/blank screens.|
|P0-6|Floating HUD|Draggable pill: state, captions, mute, Stop; always visible during session.|
|P0-7|Text fallback|"Type instead" sheet.|
|P0-8|Ink annotations|Click-through boxes, circles, arrows, labels, ripples; auto-fade, cleared on Stop.|
|P0-9|Accessibility actions|Tap, long press, swipe, scroll, type, keys/global actions, open app/URL, read UI tree, tap text.|
|P0-10|Safety guardrails|Blocklist, confirm irreversible actions, bounded tool calls, instant stop, disclosures.|
|P0-11|Error recovery|Plain-language states for key, network, permission, consent, timeout failures.|

**P1:** in-memory transcript (cleared on Stop); HUD caption size, opacity, side preference; headset/Bluetooth guidance; starter prompts; TalkBack and large-text polish.

**P2:** multilingual UI/voice; wake word; Quick Settings tile; partial-screen sharing; transcript copy; per-app blocklist.

**Phasing (`CEO_BRIEF.md`):** the hackathon slice ships onboarding, key, Go Live, voice, vision, HUD, ink, core actions (tap/swipe/scroll/type/back/home/open app), and guardrails. Beta adds long-press, key events, URL deep links, extra ink shapes, and confirm cards; until then, confirm-first actions are refused.

## 5. Functional requirements

- **FR-1 Onboarding:** Home lists readiness items (API key, microphone, overlay, accessibility, notifications) as Done / Action needed with a one-tap fix; progress survives restarts.
- **FR-2 API key:** Paste, verify against the Live API, encrypt with Android Keystore, exclude from backups/logs/crash reports, and show only masked afterward.
- **FR-3 Start:** Go Live re-verifies readiness, requests missing permissions, starts the foreground service, gets fresh screen-capture consent each session, connects, and shows the HUD. Missing required items block start with the reason.
- **FR-4 Media:** 16 kHz PCM mic in, JPEG frames ≤ 1 FPS, 24 kHz PCM audio out; barge-in flushes playback within 300 ms.
- **FR-5 HUD:** Shows state, is draggable, offers Mute/Unmute and Stop, stays visible until the session ends; Stop is also in the notification.
- **FR-6 Tools:** Declared tools only, validated arguments, returned results, cancellation honored, every action shown visually.
- **FR-7 Ink:** Click-through, high-contrast, bounded count and label length, cleared on Stop, never over protected surfaces.
- **FR-8 Safety:** Refuse blocked surfaces, mask password fields, confirm before irreversible actions, cap tool calls per turn and per minute, Stop halts capture/audio/ink/tools instantly.
- **FR-9 Ephemeral data:** Audio, frames, and transcripts exist only in session memory; never saved or logged.
- **FR-10 Typed input:** Typed messages join the same conversation as voice.

## 6. Non-functional requirements

**Latency (Wi-Fi/5G, 2024 mid-range phone):** Go Live → HUD "Connecting" ≤ 300 ms (max 800 ms); end of speech → first audio ≤ 1.5 s (max 2.5 s); barge-in → silence ≤ 150 ms (max 300 ms); Stop → capture/audio/tools halted ≤ 200 ms (max 500 ms); tool call → first visible action ≤ 400 ms (max 1.5 s); install → live session ≤ 2 min (max 3 min).

**Battery and performance:** ≤ 15% per 30-minute session on a 5,000 mAh phone; static screens drop to ≤ 0.2 FPS and pause when the screen is off; one foreground service, wake lock only while live; resources released ≤ 2 s after Stop; no ANRs; memory < 150 MB.

**Privacy:** Key encrypted at rest; no analytics or third-party SDKs; media goes only to the Gemini Live endpoint over TLS; no recordings or screenshots saved; notification and Quick Settings content never captured.

**Safety:** Default-deny on blocked surfaces; permission and consent dialogs never auto-accepted; Stop always reachable; first-run disclosure states that screen content and audio are sent to Google for processing.

**Accessibility:** ≥ 48 dp targets, content descriptions, scalable text, 4.5:1 contrast; state via icon and label, not color alone; HUD usable with TalkBack.

**Reliability:** Deterministic, recoverable state machine; dropped socket shows Retry within 2 s; permission revocation mid-session ends gracefully, no crash.

## 7. Out of scope (MVP)

PC/Mac or web companion; iOS; root, Shizuku, ADB; other models; always-on listening/wake word; unattended long-running tasks; offline mode; payments or banking credentials; auto-accepting system dialogs; sending or deleting without confirmation; accounts, cloud sync, billing; transcript cloud storage; plugins.

## 8. Acceptance criteria for P0

|ID|Criterion|
|---|---|
|AC-1|Fresh install: all five checklist items reach Done; key survives restart encrypted; no PC or docs needed.|
|AC-2|Ready + Go Live with mic and capture approved: Connecting ≤ 800 ms, Live ≤ 5 s on a healthy network.|
|AC-3|User interrupts agent speech: playback stops ≤ 300 ms; agent answers the new utterance.|
|AC-4|Agent taps a control: ripple/box marks it, action runs once, result appears in conversation.|
|AC-5|Stop in any live state: HUD, ink, mic, capture, socket, and tools end ≤ 500 ms; no frames sent after.|
|AC-6|Blocked banking, payment, installer, or permission screen: frame not sent, action refused, HUD shows protected-screen notice.|
|AC-7|Send, delete, or pay requested: nothing happens until user confirms; Cancel changes nothing.|
|AC-8|Airplane mode, invalid key, or dropped socket: plain-language message with Retry/Fix, safe return to Idle.|
|AC-9|Capture consent denied: no session, no HUD; Home explains why with Try Again.|
|AC-10|Typed message in "Type instead": agent responds as it would to speech.|

## 9. Sample end-to-end user stories

**A — Maya mutes a noisy group.** Maya installs Skydive, pastes her API key, and taps Fix on each checklist item until all five are green. She opens her chat app, taps **Go Live**, and approves mic and "Start now" screen sharing; the HUD appears. She asks, "How do I mute this group?" The agent answers aloud, outlines the group header, and points to the menu. She says, "Yes, do it." It opens the menu, highlights Mute, taps it with a ripple, and confirms. She taps HUD Stop; ink vanishes and capture ends.

**B — Sam cooks hands-free.** Sam starts a session, returns to a recipe app, and leaves the HUD at the screen edge. He asks, "What temperature and how long?" The agent reads the card aloud. He interrupts: "In Celsius?" Playback stops instantly and the agent converts. Done, he taps HUD Stop.

**C — Rosa sends an email.** In her mail app, Rosa goes live and asks the agent to read the unread message and reply "Running late, be there at 6." It reads aloud with large HUD captions, boxes Reply, and types the draft. A confirmation card asks, "Send this reply to Alex?" Rosa says "Send" or taps Confirm; the agent taps Send and announces completion.
