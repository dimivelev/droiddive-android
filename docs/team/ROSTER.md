# Skydive Android — Team Roster

**26 subagents** were spun up under one orchestrating lead: **1 CEO, 5 Project Managers, 20 Workers**.
All work is in `/root/skydive-android`. Every teammate owned a non-overlapping slice of the repo.

| ID | Role | Deliverables | Session | Status |
|----|------|--------------|---------|--------|
| CEO | Chief Executive | `docs/product/CEO_BRIEF.md`, `docs/team/CEO_REVIEW.md`, `docs/product/RESEARCH_REPORT.md` | `ses_d7e03b524ffecMuwHeYv3eQgri` | Done |
| PM-1 | Product & UX | `docs/product/PRD.md`, `docs/product/UX_FLOWS.md` | `ses_d7e03b523ffeFKxEJtVRDVLC40` | Done |
| PM-2 | Live API & Agent | `docs/technical/LIVE_API_SPEC.md`, `AGENT_PROMPT_AND_TOOLS.md` | `ses_d7e03b51bffd6oCby85qU0T0S0` | Done |
| PM-3 | Android Platform & Media | `docs/technical/ANDROID_PLATFORM_SPEC.md` | `ses_d7e03b50affesNFU8pOq2mwGUL` | Done |
| PM-4 | Quality, Security & Release | `docs/quality/QA_PLAN.md`, `docs/security/THREAT_MODEL.md` | `ses_d7e03b508ffeuEjvOtY3Bv12YL` | Done |
| PM-5 | Open Source, Docs & GTM | `docs/product/GO_TO_MARKET.md`, `docs/OPEN_SOURCE_AND_DISTRIBUTION.md`, `docs/GLOSSARY.md` | `ses_d7e03b506ffeB6XlbLoZtcS5nx` | Done |
| W01 | Build & CI Engineer | `.github/workflows/ci.yml`, `tools/verify.sh`, `tools/build_apk.sh`, `docs/BUILD.md` | `ses_d7df9548dffeLfdI1abbaNEQpY` | Done |
| W02 | Manifest & Resources Engineer | `AndroidManifest.xml`, themes/colors/strings, XML security/backup rules | `ses_d7dfde21fffe0U9vSzfa2qWOhh` | Done |
| W03 | Settings & Key Storage Engineer | `data/AppSettings.kt`, `KeystoreCipher.kt`, `SettingsStore.kt`, `SettingsLogicTest.kt` | `ses_d7dfde21effeOn2lQU2hIYgf1a` | Done |
| W04 | Live Protocol Engineer | `protocol/LiveMessages.kt`, `LiveProtocol.kt`, `LiveClient.kt`, `LiveProtocolTest.kt` | `ses_d7dfde213ffd2xavItFCNwh1dI` | Done |
| W05 | Audio Engineer | `audio/AudioInput.kt`, `audio/AudioOutput.kt` | `ses_d7dfde202ffd2sJ1s411cBFGRa` | Done |
| W06 | Screen Capture Engineer | `capture/ScreenCaptureManager.kt` | `ses_d7dfde1efffeEyV0t4SCq2Il2b` | Done |
| W07 | Accessibility Engineer | `control/AgentAccessibilityService.kt`, `UiTree.kt`, `res/xml/accessibility_service_config.xml` | `ses_d7dfde1edffeRlo1Ffc06QVHHA` | Done |
| W08 | System Control Engineer | `control/AndroidScreenController.kt`, `AppLauncher.kt` | `ses_d7dfde1ecffey1jvV30dPcOZoQ` | Done |
| W09 | Overlay & Ink Engineer | `overlay/InkShape.kt`, `InkGeometry.kt`, `InkOverlayView.kt`, `HudOverlayView.kt`, `OverlayController.kt`, `InkShapeTest.kt` | `ses_d7dfde1ebffeBho0oZtfjYn1CB` | Done |
| W10 | Home UI Engineer | `MainActivity.kt`, `ui/SkydiveApp.kt`, `HomeScreen.kt`, `HomeComponents.kt` | `ses_d7dfde1e9ffewXQo3R0F4kNK5j` | Done |
| W11 | Settings & Onboarding UI Engineer | `ui/SettingsScreen.kt`, `ui/Onboarding.kt` | `ses_d7df9dfe0ffeZ3TtlyhWuZwMak` | Done |
| W12 | Agent Tools & Prompt Engineer | `agent/AgentTools.kt`, `SystemPrompt.kt`, `AgentToolExecutor.kt`, 28 tests | `ses_d7df9dfdfffe9y9PsDi78X5Nxy` | Done |
| W13 | Safety Engineer | `control/SafetyPolicy.kt`, `SafetyPolicyTest.kt`, `docs/security/SAFETY_RULES.md` | `ses_d7df9dfd8ffddRxZz1HQ638PKM` | Done |
| W14 | Live Session Orchestrator | `service/AgentSession.kt` | `ses_d7df9dfc8ffdUFeIXulrfctZCV` | Done |
| W15 | Protocol Fixtures & Mock Server Engineer | `tools/mock_live_server.py`, `tools/test_mock_client.py`, 14 fixtures, `ProtocolFixtureTest.kt`, `docs/technical/MOCK_SERVER.md` | `ses_d7df9dfbdffewk0gBz49oWlHPY` | Done |
| W16 | QA Automation & Static Audit Engineer | `AgentRuntimeTest.kt`, `UiTreeTest.kt`, `docs/quality/STATIC_AUDIT.md` | `ses_d7df9dfbcffeE9YtyBx383tnfk` | Done |
| W17 | User & Developer Docs Engineer | `README.md`, `docs/USER_GUIDE.md`, `docs/FAQ.md`, `docs/PRIVACY.md`, `docs/architecture/OVERVIEW.md` | `ses_d7df9dfbbffeP1khHA9AgBWPK5` | Done |
| W18 | Brand & Visual Designer | `ui/theme/Theme.kt`, adaptive launcher + notification icons, `docs/brand/BRAND.md` | `ses_d7df9dfbaffe2GRHm65Jwh5lcA` | Done |
| W20 | Service & Notification Engineer | `service/AgentForegroundService.kt`, `NotificationHelper.kt` | `ses_d7df9dfb9ffeZEqhfbztRenWdj` | Done |
| W19 | Release & Integration QA Engineer | `dist/` APK + checksums, `docs/QA_REPORT.md`, `docs/RELEASE_NOTES.md`, `tools/make_release.sh`, `docs/quality/POST_FIX_REVIEW.md` | `ses_d7de16e74ffemY0HC82k0QZfxs` | Done |

## Lead / Orchestrator
- Owns shared contracts (`control/ScreenController.kt`, `runtime/AgentRuntime.kt`, Gradle config),
  merges worker output, resolves compile/integration issues, runs tests/builds, publishes the
  GitHub repo/CI/Release APK, and reports evidence.

## Review loop
- W16 static audit → lead applied P0/P1 fixes → W19 independent post-fix review/QA packaging.
- PM-4 + CEO review QA evidence and MVP gates after integration.

## Alpha.2 bugfix squad (real-device feedback)
After the user tested `v0.1.0-alpha.1` on a real phone (HUD flicker, agent voice
self-interrupting, inaccurate taps), a second squad of **3 architects + 8 new workers**
(W21–W27, BF-ARCH-1..3) plus re-engaged **W04, W09, W10, W17, W19, PM-4** and the lead fixed all
three issues. See [`docs/team/BUGFIX_SQUAD.md`](BUGFIX_SQUAD.md) for the roster, root causes,
contracts, and verification evidence.
