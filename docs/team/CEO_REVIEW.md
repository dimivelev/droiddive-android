# CEO Review of Team Charter (v1)

**Date:** 2026-12-17 · **Verdict:** Direction is right; "MVP" scope is a 3–6 week product, not a one-day build. Ship a vertical slice today and rename the rest as Beta/1.0 backlog.

## What holds

- Wedge is real: OpenAI Skydive is macOS-only and ChatGPT-bound; no standalone, no-PC, Gemini 4 Live Android agent with native Accessibility + MediaProjection exists in the surveyed projects.
- Stack choices are appropriately boring: single `:app` module, manual `AppGraph`, OkHttp WebSocket, classic Views for WindowManager overlays, JVM tests.
- Safety and disclosure are treated as product requirements, not afterthoughts.

## Cuts required for a single-day build

| Charter item | Issue | Cut / change today |
|---|---|---|
| 5. Accessibility tools | 10 tools (long press, keys, globals, URLs, UI tree, tap text) is too broad to build, test and debug in one day | Ship tap (text/node/coords), swipe/scroll, type into focused field, Back/Home, open app. Defer long-press, key events, URL deep links. Use UI-tree reads internally as grounding, not as a separate model tool. |
| 6. Ink overlay | Five primitives plus labels and ripples | Ship tap ripple, box, arrow, label; drop circle/freehand styling and annotation history. |
| 8. Safe by default | A "strict blocklist" implies coverage we cannot verify in a day | Keep Keystore-encrypted key, no key logging, known banking/payment/Settings package blocklist, password-field no-type, tool-call caps, instant Stop, disclosure. Call these "conservative guardrails," never "strict security." |
| 9. Onboarding | Full guided permission flow is brittle across OEMs | In-app checklist with deep links to Settings; accept that Accessibility and projection consent cannot be automated; test on one Pixel-class device. |
| 10. Buildable OSS | Signed release APK needs a keystore and release hygiene; no KVM means no local emulator | Today: debug APK built in CI, JVM tests, README + architecture + known limitations. Defer release signing, R8, emulator smoke tests, Play policy paperwork. |

## Additional directives

- **Positioning language:** "on-device" must mean *runs on the phone*, not *processed locally*; audio and screen frames go to Gemini. Fix this everywhere before launch copy is written.
- **Emulator gap:** local emulator is impossible (no KVM). On-device verification is a required launch gate but cannot be proven inside this sandbox; the brief records it as an explicit gap for a human device check.
- **Coordination risk:** 26 agents across one live app invites merge conflicts. Freeze interfaces (`LiveClient`, `ToolExecutor`, `OverlayController`, `SafetyGuard`) and integrate a thin vertical slice before adding breadth.
- **Model path:** Keep Gemini 4 Live as the only path for the hackathon; do not build provider abstraction or thinking modes today. Default fast mode with synchronous tools.

## Bottom line

The charter is a sound 1.0 specification mislabeled as MVP. Execute the must-nail slice in `docs/product/CEO_BRIEF.md` today; everything cut is sequenced into Beta, 1.0 and beyond.
