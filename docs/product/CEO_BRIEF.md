# CEO Brief — Skydive Android

**Date:** 2026-12-17 · **Owner:** CEO · **Status:** Hackathon MVP directive

## Vision & positioning

**Vision:** Every Android phone gets a live, voice-first agent that sees the screen, explains and annotates, and acts — with no PC, no root, no Shizuku.

**Positioning:** OpenAI's Skydive (macOS, Dec 14, 2026) proved the see → talk → annotate → act loop on desktop, but it is Mac-only and locked to ChatGPT. Skydive Android is the open-source, phone-native equivalent: Gemini 4 Live over the Live API, `AccessibilityService` + `MediaProjection`, bring-your-own API key, and an annotation-first overlay useful even when the user does not want the agent to act.

**Honest framing:** "Runs on the phone" ≠ "processed on device." Live audio and screen frames go to the Gemini API. Say so in README and onboarding.

## Target user & wedge

- **Primary (now):** Android power users, developers, and accessibility/hands-busy users willing to supply a Gemini API key to get a working phone agent today.
- **Wedge:** no-PC / no-root / no-Shizuku; open source and inspectable; guide-first annotations ("show me where") earn trust before "do it for me."
- **Not now:** mainstream non-technical users, enterprise/MDM, iOS, other models or providers.

## MVP must nail vs explicitly defer (today)

A single-day build ships a **vertical slice**, not all 10 charter points. **Must nail:**

1. **Live loop:** setup → `setupComplete` → 16 kHz PCM mic → JPEG screen ≤1 FPS → 24 kHz playback → barge-in stops audio → `turnComplete`; 120 s inactivity handled.
2. **Act:** tap (text/node/coords), swipe/scroll, type into focused field, Back/Home, open app; every tool call gets a response; bounded tool rate.
3. **See & control:** HUD with state/captions/mute/stop; click-through ink overlay; Stop kills session, mic, projection, overlay immediately.
4. **Safety baseline:** user API key encrypted with Keystore, never logged; package blocklist (banking/payment/system Settings) + no-type rule on password fields; hard tool-call caps; plain-language disclosure.
5. **Shippable:** reproducible debug APK, README + 5-minute setup, JVM tests (protocol, tool parsing, safety), CI build.

**Cut today (move to Beta):** long-press and hardware key events; open-URL deep links; freehand ink, extra shape styling, annotation history; "strict" security claims (keep conservative guardrails only); transcript export/history; emulator smoke tests; release signing/R8; Play policy and data-safety paperwork; multi-OEM support.

**Charter verdict:** all 10 items are the right 1.0 bar, but items 5, 6, 8 and 10 are written as finished-product scope. Cut as above; details in `docs/team/CEO_REVIEW.md`.

## Top 5 risks & mitigations

1. **Live API protocol drift** (setup ordering, PCM/JPEG mime, tool schema, timeout, barge-in). → One `LiveClient` built from primary docs; fixture-based contract tests; real-key smoke test in hour one; visible error states; skip thinking modes and speculative features.
2. **Android permissions & OEM fragility** (Android 14+ FGS ordering, projection consent, Accessibility, overlay flags, OEM kills). → Start FGS before `getMediaProjection`; explicit state machine; setup checklist; Pixel/Android 14–17 first; device matrix in Beta.
3. **Unsafe action or data leak** (wrong tap in a finance app, wrong-field typing, key leak). → Blocklist + password-field rule + call caps + instant Stop + Keystore + no key logs; no security promises we cannot keep; user-visible refusal messages.
4. **Latency & stale-screen errors** (1 FPS vision, hallucinated targets, slow tool loop). → Fresh JPEG + UI-tree summary in every tool response; anchor-task latency test; strict 3-try cap; measure action success.
5. **One-day integration & build limits** (no KVM/emulator, Maven mirrors, 20 workers). → Freeze interfaces early (`LiveClient`, `ToolExecutor`, `OverlayController`, `SafetyGuard`); integrate a vertical slice before breadth; CI-built APK; JVM tests; state the on-device verification gap explicitly.

## Roadmap

- **Phase 0 — Hackathon MVP (today, Dec 17):** must-nail slice; debug APK; 3 anchor-task demo; CI, tests, README, known limitations.
- **Phase 1 — Beta (Jan–Feb 2027):** real-device matrix (Pixel + Samsung, Android 14–17); verified action loops (confirm effect via UI tree/screenshot); confirm-before-irreversible; hardened blocklist and exclusion list; release signing; Play internal testing; opt-in crash telemetry; latency targets.
- **Phase 2 — 1.0 (Q1–Q2 2027):** public Play release; onboarding and accessibility policy compliance; privacy controls (per-app pause, sensitive-screen auto-pause); error recovery; localization; performance and battery; security review; contributor docs.
- **Phase 3 — Beyond (2027+):** reusable task recipes and shareable packs, tool/plugin SDK, pre-upload redaction, additional Live models and providers.

## Launch / definition of done (MVP)

- **Build gate:** clean clone passes `./gradlew testDebugUnitTest assembleDebug`; CI publishes the APK.
- **Device gate (Android 14+ phone, real key):** onboarding completes; "what's on my screen?" answered aloud; "draw an arrow to X" renders; tap/scroll/type work in an unblocked test app; barge-in interrupts within 300 ms; Stop ends session, audio, mic and overlay with no residual notification.
- **Safety gate:** key encrypted and absent from logs; blocklisted-app refusal shown; call cap enforced.
- **Docs gate:** README, setup, demo script, architecture, known limitations, third-party-data disclosure.

## Success measures

**North Star:** verified tasks completed per active session.

- **Activation:** % of installs finishing onboarding and a first Live session; time to first model audio and first tool call.
- **Reliability:** tap-by-text success ≥90% (Beta target), anchor-suite pass rate, recovery after failed action.
- **Latency:** voice round-trip p50 ≤1.5 s / p90 ≤3 s; barge-in stop <300 ms.
- **Trust:** abort rate, blocked-action count, zero critical unsafe incidents; crash-free sessions ≥99%.
- **Community:** external contributors, merged PRs, release downloads — not stars.
- **Today's bar:** 3/3 anchor tasks verified on device, zero key leaks, CI green.
