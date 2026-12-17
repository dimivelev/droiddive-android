# Skydive Android — v0.1.0-alpha.2 Bugfix Squad (real-device feedback)

Date: 2026-12-17 (later session) · Status: active

The user ran `v0.1.0-alpha.1` on a real Android phone and reported:
1. **The floating agent bar (HUD) flickers.**
2. **The agent's voice gets interrupted by itself.**
3. **Clicking/tapping is very inaccurate.**

## Root-cause analysis (lead + squad)

### 1. HUD flickering
- **Cause:** `AgentSession.runFrameLoop()` calls `overlay.withOverlaysHidden { captureManager.captureFrame() }`
  once per second. `OverlayController.withOverlaysHidden` sets the HUD (and ink) views `View.INVISIBLE`
  for 60 ms on every capture so our overlay is not mirrored into the MediaProjection frame. That is a
  visible ~60 ms blanking of the HUD at 1 Hz.
- **Fix direction:**
  - **Android 14+ (API 34+):** capture the foreground app window(s) with
    `AccessibilityService.takeScreenshotOfWindow(windowId, executor, callback)` (requires
    `android:canTakeScreenshot="true"` in `accessibility_service_config.xml`). This API is explicitly
    designed to capture a target window without overlay windows on top of it. Compose all visible
    non-own windows onto a black full-display canvas using each `AccessibilityWindowInfo` bounds/layer,
    so normalized 0..1000 coordinates still match the full display and taps. **Never hide the HUD or
    ink** in this path. Rate limit is 333 ms **per window id** (AOSP
    `AbstractAccessibilityServiceConnection.takeScreenshotOfWindow`), so a 1 FPS batch of several
    windows is valid if windows are captured together.
  - **Fallback (API < 34, service not connected, screenshot capability not yet granted after update,
    or window capture failure):** use MediaProjection, but **never hide the HUD**. Only hide the ink
    overlay briefly, and only if it actually contains ink/ripples (`withInkHiddenIfNeeded`). Add a
    prompt line that the floating Skydive HUD pill may be visible in screenshots and must be ignored.
  - Result: the HUD bar never blinks on any Android version.

### 2. Agent voice interrupted by itself
- **Cause:** Continuous mic streaming while the model's voice plays through the phone speaker. The
  speaker output leaks back into the mic (especially with default media routing / absent or weak AEC),
  Gemini server VAD treats it as user speech, sends `serverContent.interrupted`, and `AgentSession`
  calls `AudioOutput.interrupt()`. The model also may be generating audio faster than real time, so
  playback lasts after `turnComplete`; assuming `turnComplete` means "stop gating" is insufficient.
- **Fix direction (defense in depth):**
  1. **Half-duplex echo gate in `AgentSession`:** from the first model audio chunk of a turn until
     playback fully drains **plus ~450 ms echo-tail cooldown** and the server turn is complete,
     replace outgoing mic PCM with **silent PCM chunks** (zero bytes, same 16 kHz/100 ms framing) so
     server VAD never hears the speaker and the 120 s inactivity timer stays reset. Real mic resumes
     as soon as the agent is quiet. This deterministically prevents self-interruption.
  2. **Playback-drain accounting in `AudioOutput`:** estimate when queued PCM will finish
     (24 kHz PCM16 = 48,000 bytes/s, deadline extended as chunks arrive, reset on interrupt/stop) and
     expose remaining playback ms + `hasPendingAudio`.
  3. **Manual barge-in instead of echo-prone voice barge-in:** while the agent is speaking, tapping
     the HUD/Home mic button interrupts playback and starts listening (it does not mute). When the
     agent is quiet, the same button toggles mute/unmute. HUD copy/hint + Home content descriptions
     must reflect this. Manual interrupt drops remaining audio of the interrupted response until the
     server sends `interrupted` / the turn ends, stops playback, and resumes the mic after a short
     ~250 ms speaker tail.
  4. **Server VAD tuning in `LiveProtocol.buildSetup`:** automatic activity detection enabled with
     `startOfSpeechSensitivity: "START_SENSITIVITY_LOW"`, `endOfSpeechSensitivity:
     "END_SENSITIVITY_LOW"`, `prefixPaddingMs: 80`, `silenceDurationMs: 650` (validated uppercase
     enum names; docs recommend 500–800 ms silence). This suppresses spurious background/echo triggers.
  5. **Device AEC/NS (best effort):** `AudioInput(context = ...)` enables platform
     `AcousticEchoCanceler` and `NoiseSuppressor` on the `AudioRecord` session when available.
     No audio-mode/speaker-routing changes (avoid regressions); the half-duplex gate is the primary fix.

### 3. Tap accuracy
- **Causes:**
  - Model estimates 0..1000 coordinates from downscaled 1024 px JPEG frames; small icons/labels are
    routinely missed by tens of pixels.
  - `tap` executes raw gesture coordinates with no use of Accessibility node geometry; `tap_text`
    only helps when the model chooses it and when the label matches exactly.
  - `UiTree` normalizes with `Resources.getSystem().displayMetrics`, `AgentAccessibilityService`
    clamps gestures with service `resources.displayMetrics`, while `AndroidScreenController` maps
    with `WindowManager.currentWindowMetrics` — three geometry sources that can disagree around
    insets/rotation/multi-window.
  - `ScreenCaptureManager` virtual display is not resized on rotation (stale frame geometry).
  - Frames are captured inside `INVISIBLE` overlay windows and at quality 60/1024 px; small UI is
    blurry, and overlays hidden change pixels seen by the model.
- **Fix direction:**
  1. **Smart tap snapping in `AgentAccessibilityService` + `AndroidScreenController`:** for `tap` and
     `long_press`, query clickable/checkable/editable/long-clickable nodes in the active windows and
     snap to the smallest/best target containing the point, or within a small tolerance (~28 dp).
     Use `ACTION_CLICK` (or long-click/gesture as appropriate) at the node's real center; fall back
     to a raw gesture only when no target is near. Ripple uses the **actual** tapped point. Tool
     result reports `snapped`, `actual_x`, `actual_y`, `target` label/class, and method so the model
     knows what was really hit.
  2. **Unified display geometry:** all of `UiTree`, `AndroidScreenController`, `AgentAccessibilityService`
     use full-display pixels from `WindowManager.currentWindowMetrics.bounds` (API 30+) with
     real-display fallback. `UiTree.collect` accepts optional screen width/height and callers pass the
     controller's geometry.
  3. **Higher-fidelity frames:** default longest side **1280 px**, JPEG quality **70** (both still
     user-configurable). Window capture (fix 1) also removes the HUD/ink from the model's view.
  4. **Prompt + tool schema:** prefer `tap_text`; otherwise call `get_ui_tree` and tap node centers;
     raw image-coordinate taps are a last resort. Document that `tap` snaps to nearest control and
     reports actual coordinates; verify with a fresh frame/UI tree; never tap the Skydive HUD.
  5. **Fresher frames:** after tool responses/sendText, flag the frame loop to send the next allowed
     frame as early as the <=1 FPS budget permits. Keep rotation-safe geometry (window capture path is
     inherently rotation-safe; MediaProjection fallback should handle resize where feasible).

## File ownership (alpha.2)
- **W21 Capture Engineer** — `capture/AccessibilityWindowCapturer.kt`, `capture/CaptureGeometry.kt`,
  `res/xml/accessibility_service_config.xml` (add `android:canTakeScreenshot="true"`).
- **W22 Audio Engineer** — `audio/AudioInput.kt`, `audio/AudioOutput.kt`.
- **W23 Session Integrator** — `service/AgentSession.kt`, new pure `agent/EchoGuard.kt` (state logic).
- **W24 Tap Accuracy Engineer** — `control/AgentAccessibilityService.kt`, `control/UiTree.kt`,
  `control/AndroidScreenController.kt`, new `control/TapSnapper.kt`, `test/.../TapSnapperTest.kt`.
- **W25 Prompt & Tools Engineer** — `agent/AgentTools.kt`, `agent/SystemPrompt.kt`,
  `test/.../AgentToolsTest.kt` / `AgentToolExecutorTest.kt` as needed.
- **W26 Settings & Defaults Engineer** — `data/AppSettings.kt`, `test/.../SettingsLogicTest.kt`,
  `ui/SettingsScreen.kt` copy/hints only.
- **W04 Protocol (re-engaged)** — `protocol/LiveProtocol.kt`, `test/.../LiveProtocolTest.kt` (VAD).
- **W09 Overlay (re-engaged)** — `overlay/OverlayController.kt` (`withInkHiddenIfNeeded`),
  `overlay/HudOverlayView.kt` (speaking interrupt hint; mic styling).
- **W10 Home UI (re-engaged)** — `ui/HomeComponents.kt` (interrupt label/icon while speaking; hints).
- **W27 Regression QA (new)** — tests for `EchoGuard`, `CaptureGeometry`, `TapSnapper`, etc.;
  verification support; no production edits unless assigned.
- **W19 Release QA (re-engaged)** — final build/lint/test evidence, `dist/`,
  `docs/QA_REPORT.md` addendum, `docs/RELEASE_NOTES.md` for `v0.1.0-alpha.2`.
- **Lead** — bump `versionCode 2` / `versionName 0.1.0-alpha.2`, integrate, build, test, CI,
  Release, README/docs updates.

## Contracts

### AccessibilityWindowCapturer (W21)
```kotlin
class AccessibilityWindowCapturer(
    private val context: Context,
    private val serviceProvider: () -> AccessibilityService? = { AgentAccessibilityService.instance() },
) {
    fun isAvailable(): Boolean
    suspend fun captureFrame(maxLongSide: Int = 1280, jpegQuality: Int = 70): CapturedFrame?
}
object CaptureGeometry {
    fun scaledSize(fullWidth: Int, fullHeight: Int, maxLongSide: Int): Pair<Int, Int>
    fun windowDestRect(winLeft: Int, winTop: Int, winRight: Int, winBottom: Int, outWidth: Int, outHeight: Int, fullWidth: Int, fullHeight: Int): IntArray // [l,t,r,b]
}
```
Use existing `data class CapturedFrame(jpeg, width, height)` from `capture/ScreenCaptureManager.kt`.
API 34+ (`Build.VERSION_CODES.UPSIDE_DOWN_CAKE`); `takeScreenshotOfWindow`; capability check/graceful
null. Skip own package windows, accessibility/magnification overlays, split divider/window control.
Include app, input-method and system windows; sort by layer ascending. At least one active app window
must succeed or return null. Composite on black full-display aspect canvas, JPEG quality clamped 40..85.

### AudioInput / AudioOutput (W22)
- `AudioInput(onChunk, onError = {}, context: Context? = null)` (new last optional param). On start:
  enable `AcousticEchoCanceler` + `NoiseSuppressor` for `record.audioSessionId` when available; release
  on stop/read error. Keep existing behavior/API.
- `AudioOutput`: keep `start()`, `playPcm16(ByteArray)`, `interrupt()`, `stop()`, `isPlaying`.
  Add:
  - `fun remainingPlaybackMs(): Long` — estimated ms of queued/playing audio (>= 0), account for
    24 kHz mono PCM16 = 48,000 bytes/sec; extends deadline on each `playPcm16`; resets on interrupt/stop.
  - `fun hasPendingAudio(): Boolean` — true if any queued bytes or remainingPlaybackMs() > 0.
  Thread-safe; no behavioral regression to writer/flush/barge-in.

### AgentSession (W23)
- Constructor/API unchanged. Pass `context` to `AudioInput`.
- Use `AccessibilityWindowCapturer` first; fallback `overlay.withInkHiddenIfNeeded { captureManager.captureFrame() }`.
  Track/cool down window-capture failures (e.g., 5 s) and fall back seamlessly. NEVER call
  `overlay.withOverlaysHidden` in the frame loop.
- Echo gate: send silent PCM (`ByteArray(3200)`) chunks on mic callback while agent audio is active
  (from first audio chunk until playback drained + 450 ms tail + turn idle). Handle barge-in events,
  `interrupted`, `turnComplete`/`interactionStatus`, and a watchdog. Use `AudioOutput.remainingPlaybackMs()/hasPendingAudio()`.
- Manual interrupt in `toggleMute()` when agent audio is active/unmuted: stop playback, drop the rest
  of that response's audio until `interrupted`/turn end, silent tail ~250 ms, phase LIVE, return false.
  Otherwise existing mute toggle. Keep `sendText`, stop, tool loop, frame counter, state publishing.
- Frame loop: use new capture path; on tool responses/sendText set `frameRequested = true`; enforce
  spacing >= interval (<=1 FPS) using `SystemClock.elapsedRealtime()`; send earliest allowed frame.
- Pure echo-gate state helper in `agent/EchoGuard.kt` for unit tests (design it cleanly).

### Tap accuracy (W24/W25/W26)
- W24: `TapSnapper` pure geometry + `AgentAccessibilityService.smartTap(...)` (click node / gesture at
  node center), `AndroidScreenController.tap/longPress` use it, results include actual coords/target;
  unify geometry; `UiTree.collect(..., screenWidth: Int = 0, screenHeight: Int = 0)` optional params.
- W25: prompt/tool guidance updates; keep 13 tool names and arg names unchanged (no breaking model
  contract); update tests that assert prompt/tool descriptions.
- W26: `DEFAULT_FRAME_LONG_SIDE = 1280`, `DEFAULT_JPEG_QUALITY = 70` (+ tests/UI copy). Keep allowed
  ranges unchanged (long side 512..1280, quality 40..85). Update Settings copy to mention Android 14+
  flicker-free capture / re-enable Accessibility after updating if needed.

## Success criteria
- HUD never hidden/blinked in the frame loop on any API level (code + review evidence; API 34+ window
  capture primary, fallback keeps HUD visible in frames).
- No mic audio reaches Gemini while agent audio is playing/draining/tail (echo gate); VAD config
  verified by tests; manual interrupt path tested by unit tests/state machine.
- Tap path snaps to accessible node centers when near, reports actual hit, unified geometry; new
  frames 1280/70 defaults; prompt/tool guidance updated.
- All JVM tests green (184 existing + new), lint 0 errors, debug APK built, emulator smoke green,
  GitHub CI green, release `v0.1.0-alpha.2` + docs published.

## Squad roster (alpha.2)

| ID | Role | Session | Deliverable |
|----|------|---------|-------------|
| BF-ARCH-1 | Capture & Overlay Architect | `ses_d7da513e0ffeUrlckKHepuMhyJ` | `docs/technical/CAPTURE_NO_FLICKER.md` |
| BF-ARCH-2 | Audio & Echo Architect | `ses_d7da513dfffe4i096QWjdZivaA` | `docs/technical/AUDIO_ECHO_FIX.md` |
| BF-ARCH-3 | Tap Accuracy Architect | `ses_d7da513d7ffdwKP1OLj63xIAd1` | `docs/technical/TAP_ACCURACY_FIX.md` |
| W21 | Capture Engineer | `ses_d7da391aeffdLTdrrH8wz1JkeS` | `capture/AccessibilityWindowCapturer.kt`, `CaptureGeometry.kt`, `accessibility_service_config.xml` |
| W22 | Audio Engineer | `ses_d7da391aeffcnivIwzL03g2i1J` | `audio/AudioInput.kt` (AEC/NS), `audio/AudioOutput.kt` (drain accounting) |
| W23 | Session Integrator | `ses_d7da39193ffdMVi6BIdJW3G4SS` | `service/AgentSession.kt`, `agent/EchoGuard.kt` |
| W24 | Tap Accuracy Engineer | `ses_d7da39168ffe0TcWPsE2CkbYMg` | `control/TapSnapper.kt`, `AgentAccessibilityService.kt`, `UiTree.kt`, `AndroidScreenController.kt`, `TapSnapperTest.kt` |
| W25 | Prompt & Tools Engineer | `ses_d7da39166ffeE6f2PWhnPUuZXE` | `agent/AgentTools.kt`, `agent/SystemPrompt.kt`, tests |
| W26 | Settings & Defaults Engineer | `ses_d7da39164ffed5o7BnlD97Gm0x` | `data/AppSettings.kt` (1280/70), `SettingsScreen.kt`, tests |
| W27 | Regression QA & Audit | `ses_d7d93d789ffePoX3Jz0yQqlbcj` | `EchoGuardTest.kt`, `CaptureGeometryTest.kt`, `docs/quality/ALPHA2_AUDIT.md` |
| W04 | Protocol (re-engaged) | `ses_d7dfde213ffd2xavItFCNwh1dI` | VAD config in `LiveProtocol.kt` + tests |
| W09 | Overlay (re-engaged) | `ses_d7dfde1ebffeBho0oZtfjYn1CB` | `withInkHiddenIfNeeded`, HUD interrupt hint/anti-flicker render |
| W10 | Home UI (re-engaged) | `ses_d7dfde1e9ffewXQo3R0F4kNK5j` | Interrupt button state/copy + privacy note |
| W17 | Docs (re-engaged) | `ses_d7df9dfbbffeP1khHA9AgBWPK5` | README/USER_GUIDE/FAQ/PRIVACY/OVERVIEW alpha.2 sync |
| W19 | Release QA (re-engaged) | `ses_d7de16e74ffemY0HC82k0QZfxs` | alpha.2 dist/APK, QA report addendum, release notes |
| PM-4 | Security/Release Gate (re-engaged) | `ses_d7e03b508ffeuEjvOtY3Bv12YL` | `docs/quality/ALPHA2_SECURITY_GATE.md` |

Lead fixes beyond worker output: `AudioOutput` overflow deadline subtraction, `ScreenCaptureManager`
defaults 1280/70 + fallback rotation resize, `AgentSession` interrupt UI -> THINKING when drained,
ripples only on successful tap/long-press, prompt full-display/HUD-fallback/long_press wording,
capturer `NewApi` lint fix, dead `frameRequested` cleanup.

## Outcome (2026-12-17)

- HUD is never made invisible by the frame loop on any API level; API 34+ captures app/IME/system
  windows with overlay exclusion and composites them to full-display frames.
- Mic uplink is silent PCM while agent audio is audible/draining/tailing; manual Interrupt control
  on HUD/Home; VAD LOW/LOW 80/650.
- Taps snap to accessible controls (28dp / 24dp long-press), report actual target/coords, ripple at
  actual point; unified full-display geometry; 1280/70 defaults; rotation-resized fallback.
- Verified: 257 JVM tests / 13 suites pass; lint 0 errors (70 warnings, 4 hints); clean-built
  debug APK 14,594,306 bytes SHA-256
  `a4b55a1ba17b69aec1917ac115ced59cf4dc2445d5e45c9df4d49ba209e616a7`; W27 audit P1s fixed; PM-4
  gate verdict GO-WITH-CAVEATS; alpha.2 CI/emulator/release evidence in `docs/QA_REPORT.md`,
  `docs/quality/ALPHA2_RELEASE_QA.md`, `docs/quality/ALPHA2_SECURITY_GATE.md`. Physical-device/
  live-key verification of alpha.2 remains for the user's real phone.
