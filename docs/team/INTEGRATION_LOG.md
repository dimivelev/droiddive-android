# Integration Log — Skydive Android

Chronological record of orchestration decisions, cross-team reconciliations, verification evidence.

## 2026-12-17 (all times UTC)

### 03:00–03:12 — Recon & environment
- Researched OpenAI Skydive (macOS launch Dec 14, 2026), open-source alternatives (Freefall,
  Skydive-Mobile, spacedive, open-skydive), and the Gemini 4 Live API docs on ai.google.dev.
- Confirmed `gemini-4-live` is GA, **BidiGenerateContent WebSocket only**; audio in 16 kHz PCM,
  audio out 24 kHz PCM, JPEG frames <= 1 FPS, function calling + `toolCallCancellation`, 120 s
  client-inactivity timeout.
- Sandbox: Debian 13, 4 cores, 6 GB RAM, no KVM. Installed JDK 21 (`openjdk-21-jdk-headless`),
  Android SDK at `/opt/android-sdk` (platform-tools, `platforms;android-37.1`,
  `build-tools;37.0.0`) via `redirector.gvt1.com` + Android CLI.
- `dl.google.com` returns 404 from this sandbox; Gradle repositories prefer
  `maven.aliyun.com/repository/google` and `/public` mirrors with `google()`/`mavenCentral()` fallbacks.
- Minimal Compose/Gradle scaffold built successfully (`BUILD SUCCESSFUL in 3m 17s`, AGP 9.5.3,
  Kotlin 2.5.0, Gradle 9.9.4, Compose BOM 2026.12.00).

### 03:12–03:18 — Team spun up
- 1 CEO, 5 PMs and 20 workers engaged (see `docs/team/ROSTER.md`). PM/CEO docs produced under
  `docs/product`, `docs/technical`, `docs/quality`, `docs/security`.
- GitHub repo created: <https://github.com/dimivelev/skydive-android> (public, Apache-2.0).
- Rolled out file ownership and contracts in `docs/team/WORKSTREAMS.md`; lead owns shared
  contracts `control/ScreenController.kt` and `runtime/AgentRuntime.kt` plus Gradle config.

### Cross-team reconciliations & addenda
- **Overlay pass-through (Android 12+):** PM-3 flagged `LayoutParams.alpha <= 0.8` requirement for
  non-touchable overlays; addendum sent to W09 (ink window alpha 0.79 + cutout mode ALWAYS).
- **AnnotationSink wiring:** W20 passes an adapter, and W09 was asked to make `OverlayController`
  implement `AnnotationSink` directly.
- **Accessibility helper names:** W07 added `performImeEnter()` and `isFocusedNodePassword()`;
  W08 reconciles against actual W07 signatures (`tap(Float,Float)`, etc.).
- **Icons:** `material-icons-core` lacks `Mic`, `MicOff`, `Stop`; W10 replaced them with custom
  `ImageVector`s in `HomeComponents.kt`.
- **Test dependency:** lead added `mockwebserver3-junit4:5.5.1` for a real WebSocket round-trip
  integration test (`LiveClientIntegrationTest.kt`).
- **Known doc deltas to reconcile before release:** PM-2's research spec lists 14 tools incl.
  `ask_confirmation`; shipped MVP catalog is 13 tools (confirmation stays voice-driven for now).
  UX docs mention 12 tool calls/turn; `SafetyPolicy` enforces 24 (strict) / 40 (relaxed).
  README draft says MIT; repository license is Apache-2.0.

### Verification evidence so far
- Mock Live server (`tools/mock_live_server.py`) + Python smoke client
  (`/tmp/opencode/ws-venv/bin/python tools/test_mock_client.py --all`): **8/8 PASS** —
  `tool_call`, `smoke`, `interrupt`, `error_auth`, `slow`, `empty-key`, `invalid-model`,
  `missing-audio-modality`. Outputs: tool call round-trip (2 calls, 2 audio chunks, IDLE),
  interrupt event, close codes 1008/1007.
- First partial Gradle compile (with W09/W14/W18 still in progress) reported errors only for the
  not-yet-landed `overlay` package, `AgentSession`, `R.drawable.ic_stat_skydive`, and two
  UI-file issues subsequently fixed by their owners (custom icons, dropdown import).
