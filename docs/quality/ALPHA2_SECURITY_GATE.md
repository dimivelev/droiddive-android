# v0.1.0-alpha.2 Release-Gate Review (Security & Quality)

Date: 2026-12-17 · PM-4 · Scope: HUD flicker, self-interruption, tap accuracy, safety/privacy regressions. Basis: static source review (no Gradle/git/gh; no device or live key). Lead evidence: 257 tests/13 suites pass, lint 0 errors, APK builds.

> **Post-review hardening applied by lead (after this review):** (1) `accessibility_service_description`
> in `res/values/strings.xml` now explicitly discloses app-window screenshot capture on Android 14+;
> (2) `AccessibilityWindowCapturer` now accepts an `isBlockedPackage` predicate and `AgentSession`
> wires `SafetyPolicy` into it, so blocked-package app windows (including a blocked pane in
> split-screen) are omitted from composited frames; (3) `frameRequested` was removed and
> `EchoGuard`/tap-ripple residuals were tightened. The two related caveats above are therefore
> addressed in source; physical-device/OEM verification and the unchanged alpha.1 residuals
> (no confirm card, query-string API key, etc.) remain as stated.

## Verdict per bug

**1. HUD flicker — Root cause addressed; device verification needed.**
`AgentSession` no longer calls `withOverlaysHidden`; API 34+ composites per-window screenshots excluding own HUD/ink (`AccessibilityWindowCapturer`); fallback `withInkHiddenIfNeeded` hides only ink when visible, never the HUD. Prompt warns the HUD may appear in fallback frames and must be ignored.
Residuals: ink still blinks 40 ms in fallback; with >6 windows selection favors IME/apps over active system UI; screenshot error codes are unclassified (secure/no-access share a 5 s cooldown); mid-batch rotation bounds are not rechecked; `withOverlaysHidden` remains unused legacy. Verify HUD/ink on API 34+ and <34, including after app update (capability may require Accessibility re-enable).

**2. Self-interruption — Root cause addressed; device verification needed.**
`EchoGuard` sends 100 ms silent PCM chunks from first model audio until playback drains plus 450 ms tail; drain accounting corrects queue overflow; `interrupted`/`turnComplete`/manual paths and VAD LOW/80 ms/650 ms are wired; manual HUD tap interrupts and drops stale audio. AEC/NS is best-effort.
Residuals: true voice barge-in while the agent speaks is blocked (must tap; 250 ms tail); silent PCM keeps the session alive but may incur audio-input tokens/data (~2.6 MB/min gated) — context exclusion is not guaranteed billing exclusion; AEC is vendor-dependent; interrupt UI follows `AgentPhase.SPEAKING` vs `toggleMute()`’s `agentAudioActive` (≤100 ms ticker race); manual drop times out at 3 s. Verify loud-speaker long answers, post-`turnComplete` audio, manual interrupt, headset/call routes.

**3. Tap accuracy — Root cause addressed; device verification needed.**
Snapping (`TapSnapper`/`smartTap`) targets node centers and reports actual hit/target/method; unified full-display geometry, 1280 px/quality 70 defaults, fallback rotation resize, and prompt/tool guidance (`tap_text`/node centers) are present. Own/blocked packages and password labels are excluded.
Residuals: 28 dp snap may hit a neighbouring control (smallest containing node wins); weak trees fall back to raw coordinates; long-press uses 24 dp and tolerance clamps 24–96 px (density distortion); `tap_text` ripples before success confirmation; `frameRequested` is not consumed, so post-tool frames can wait an interval; mid-capture rotation/split-screen edge cases persist. Verify small icons/labels, keyboard, lists, split-screen, rotation, failed taps.

## Safety and privacy implications

- **`canTakeScreenshot="true"`** broadens AccessibilityService capability, but `accessibility_service_description` still mentions only reading text/controls and tapping — not screenshots. Update disclosure. F-Droid/sideload is acceptable; Google Play’s AccessibilityService policy may reject non-accessibility use.
- **Own-window filtering** excludes DroidDive package/root and HUD/ink titles; third-party overlays and system windows (shade, IME) are composited and may be uploaded. DroidDive’s own activity falls back to MediaProjection.
- **Blocked-package frames** are still skipped in `runFrameLoop`, but via cached `foregroundPackage`, failing open on null. In split-screen, a blocked app pane may be captured while another app is foreground; frame suppression is weaker than fail-closed actions.
- **Fallback HUD in frames:** HUD captions/state can reach Gemini; prompt says ignore it, yet private previews/captions remain exposed.
- **Silent PCM gating / manual drop / AEC-NS:** no new permissions (`MODIFY_AUDIO_SETTINGS` existed). Gated silence may bill input audio tokens; manual interrupt drops server audio up to 3 s while real mic resumes after 250 ms; AEC/NS reliability varies by device.
- **Unchanged residuals, no regression:** no `ask_confirmation` or code-enforced confirm card (prompt-only send/delete/pay/call/install); API key still in the WebSocket URL query (`?key=`), redacted in logs/errors but exposed in URLs/proxies; prompt still allows reading secrets “unless the user explicitly asks”; cancellation of already-dispatched gestures remains best-effort. These block beta/broader release, not necessarily this sideload alpha.

## Release decision

**GO-WITH-CAVEATS** for **sideload-only alpha.2**, conditional on emulator smoke and user device checks. (Lead follow-up: alpha.2 CI run `49986972140` passed build + Android 15 emulator launch/UI smoke; physical-device checks remain.) Static review and lead tests/lint/build support the fixes, but no physical-device/live-API verification exists here: all three are “fixed pending device confirmation.” Do not promote to beta/Play until disclosure text, screenshot/blocklist edge cases, confirm card, and query-string key handling are fixed.

## Top 5 things to check on device

1. Long >10 s loud-speaker answers: zero self-interruption, full tail plays after `turnComplete`, mic resumes only after quiet; soft speech still detected.
2. Tap HUD mic during speech: audio stops instantly, no stale audio, new command works; quiet tap toggles mute.
3. API 34+ HUD never blinks and frames exclude HUD/ink; API <34 fallback keeps HUD visible (ink blinks only when present); after app update, re-enable Accessibility if capture is not flicker-free.
4. Tap small icons/keyboard keys/split-screen/rotated screens; reported target/actual hit matches; banking/settings screen (including split-screen) is neither acted on nor uploaded.
5. Stop from HUD/notification: mic indicator, capture, overlays, service and WebSocket end; background/lock/rotation behave; HUD captions do not leak into API 34+ frames.

**File:** `/root/droiddive-android/docs/quality/ALPHA2_SECURITY_GATE.md` · **Verdict: GO-WITH-CAVEATS (sideload alpha.2 only)**
