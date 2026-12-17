# Open Source & Distribution — DroidDive

Status: PM-5 proposal (2026-12-17), aligned with `docs/product/CEO_BRIEF.md`, `docs/team/CEO_REVIEW.md`, and `docs/product/PRD.md`. Owner: PM-5; build/release mechanics owned by W01 (CI) and W19 (release QA). Repo `dimivelev/droiddive-android`, package `dev.droiddive.android`. Related: `docs/product/GO_TO_MARKET.md`, `docs/GLOSSARY.md`, `docs/team/CHARTER.md`.

**Phase alignment:** the one-day Phase 0 Hackathon MVP ships a CI-built **debug APK** (vertical slice, no release signing/R8 yet). Signed release APK, Obtainium-friendly release workflow, Play internal testing, and release hygiene are **Beta (Phase 1)** gates; public Play 1.0 and F-Droid are **Phase 2/later**. "On-device" in our copy always means *runs on the phone*, never *processed locally*: audio and screen frames go to Google's Gemini API.

## 1. License
**Recommended: Apache License 2.0 (`Apache-2.0`).**
- Explicit patent grant and contributor terms — safest for an app that touches Android Accessibility, MediaProjection, and Google's Gemini API; standard in the Android/Kotlin ecosystem.
- Permissive: forks, commercial use, and F-Droid inclusion are allowed; requires `LICENSE`, `NOTICE`, and preservation of attribution.
- **MIT is an acceptable alternative** if maximizing copy-paste simplicity matters more; it was used by Freefall, Skydive-Mobile, and spacedive. Do not use GPL for the app if we want downstream reuse/Play distribution optionality; do not ship "source-available" custom terms.

Required repo files:
- `LICENSE` — full Apache-2.0 text.
- `NOTICE` — project copyright line; list third-party components (OkHttp, kotlinx.serialization, kotlinx.coroutines, Compose/AndroidX) per their licenses; Google/OpenAI trademarks are not licensed.
- SPDX header in source files: `// SPDX-License-Identifier: Apache-2.0`.
- `TRADEMARKS.md` (or README section): "DroidDive (unofficial)" is not affiliated with or endorsed by OpenAI or Google; "Skydive", "ChatGPT", "Gemini", "Google AI Studio", and Android are marks of their owners; app icon and artwork are original.
- No Google/OpenAI proprietary assets, fonts, or sample code without a compatible license.

## 2. Repository structure (outline; * = proposed addition, not yet created)
```
droiddive-android/
├── app/                          # single :app module (Kotlin, Compose + classic Views for overlays)
│   └── src/{main,test}/          # JVM JUnit4 tests for protocol, tools, prompt, safety
├── gradle/  gradlew  gradlew.bat  settings.gradle.kts  build.gradle.kts
├── tools/                        # verify.sh, build_apk.sh, make_release.sh, mock_live_server.py, fixtures/
├── docs/
│   ├── product/{CEO_BRIEF,PRD,GO_TO_MARKET}.md
│   ├── OPEN_SOURCE_AND_DISTRIBUTION.md  GLOSSARY.md
│   ├── USER_GUIDE.md  FAQ.md  PRIVACY.md  BUILD.md  RELEASE_NOTES.md
│   ├── architecture/OVERVIEW.md  brand/BRAND.md  security/SAFETY_RULES.md
│   ├── technical/  quality/  team/
├── .github/
│   ├── workflows/ci.yml  release.yml*
│   ├── ISSUE_TEMPLATE/{bug_report.yml,feature_request.yml,config.yml}*
│   ├── PULL_REQUEST_TEMPLATE.md*
│   └── dependabot.yml*
├── README.md  CHANGELOG.md*  CONTRIBUTING.md*  CODE_OF_CONDUCT.md*  SECURITY.md*
├── LICENSE*  NOTICE*  TRADEMARKS.md*
└── .gitignore  .editorconfig*
```

### README outline
1. **Hero:** logo, one-line pitch, 15s GIF/demo link, badges (CI, latest release, license, minSdk).
2. **What it does:** voice/text agent, sees screen (≤1 FPS JPEG), speaks/listens, ink overlay, HUD, Accessibility actions.
3. **Why it's different:** no PC, no root, no Shizuku; standalone Gemini 4 Live; click-through ink + HUD; safe by default.
4. **Requirements:** Android 8.0+ (API 26), Gemini API key (Google AI Studio), internet, Gemini 4 Live access.
5. **Install:** GitHub Releases APK (checksum; Phase 0 debug-signed preview, signed release in Beta), Obtainium, build from source; no Play/F-Droid in Phase 0.
6. **Setup:** five-permission onboarding (key, mic, accessibility, overlay, screen capture) and "Go Live".
7. **Safety & privacy:** blocklist, review-before-send/delete/payment, instant stop, what leaves the phone, key storage; link `docs/PRIVACY.md` and `SECURITY.md`.
8. **Screenshots / demo video / comparison table** (link `GO_TO_MARKET.md`).
9. **Docs, roadmap, contributing, license + disclaimer.** Links to `CHANGELOG.md`, `GLOSSARY.md`, Discussions.

## 3. How users get the APK
1. **GitHub Releases (primary):** `https://github.com/dimivelev/droiddive-android/releases`.
   - **Phase 0 (today):** CI-built, debug-signed preview APK (`v0.0.1-alpha.1`) attached as a pre-release with `SHA-256SUMS`, release notes, and source archives. Label it "hackathon preview / debug-signed". Warn users it cannot upgrade in place to a release-signed build (uninstall → install at Beta).
   - **Phase 1 Beta+:** signed universal release APK (`droiddive-android-vX.Y.Z.apk`) built by `release.yml`; verify with `apksigner verify --print-certs`; document certificate fingerprint and checksum steps in README. Debug builds remain for contributors only (different signature).
2. **Obtainium (recommended auto-update):** add `https://github.com/dimivelev/droiddive-android`; Obtainium tracks GitHub Releases APK assets directly, no account or store needed. Today users must opt in to pre-releases; after Beta's signed release they get in-place updates (one-time reinstall when switching from debug signature).
3. **Google Play (Beta internal testing → 1.0 public, per CEO roadmap):** requires Play App Bundle, Play signing, Data safety form, privacy policy URL, and policy review for AccessibilityService/computer-use apps (core-function disclosure, no misleading claims, permission prompts). Treat Play approval as uncertain until reviewed; do not block open-source distribution on it.
4. **F-Droid (later, after launch/1.0):** submit via RFP/merge request once repo is public and reproducible. Requirements: FOSS-only dependencies (no Google Play Services, no proprietary blobs), reproducible builds, fastlane metadata (title, descriptions, 6 screenshots, icon 512px, feature graphic), anti-feature disclosures (network access; likely "NonFreeNet" because Gemini Live is a proprietary network service). Users bring their own key; no Play billing.
5. **Build from source:** JDK 21, Android SDK platform 37.1 / build-tools 37.0.0; `./gradlew assembleDebug` or `tools/build_apk.sh` / `tools/verify.sh`; document the Maven mirror / `redirector.gvt1.com` note for restricted networks in `docs/BUILD.md`, setup steps in `docs/USER_GUIDE.md`, troubleshooting in `docs/FAQ.md`.

## 4. Security disclosure policy (`SECURITY.md`)
- **Contact:** private GitHub **Security Advisories** ("Report a vulnerability") on the repo; no public issues, no secrets in reports. Fallback email listed in `SECURITY.md` once a project address exists.
- **Scope:** app code, API-key storage/logging, overlay/accessibility abuse, blocklist bypass, tool-call/confirmation bypass, prompt-injection paths that bypass the blocklist, dependency and release-integrity issues.
- **Out of scope:** Google Gemini API/model behavior (report to Google), vulnerabilities requiring rooted devices/malicious OS, social engineering of users, self-XSS, outdated dependencies with no exploit path.
- **Process/SLA:** acknowledge within 72h; triage within 7 days; fix critical/high within 14 days, others per severity; coordinate disclosure up to 90 days; publish GitHub Security Advisory + CVE when warranted; credit reporters unless they opt out. Safe harbor for good-faith research that does not access others' data or disrupt service.
- **Release hygiene:** signed releases only; never ask users to disable Play Protect; document APK signature certificate fingerprint.

## 5. Contributing basics (`CONTRIBUTING.md`)
- Code of Conduct: Contributor Covenant 2.1. DCO sign-off (`git commit -s`); no CLA required.
- Workflow: fork → feature branch → PR to `main`; require green CI (`tools/verify.sh`: lint, `testDebugUnitTest`, `assembleDebug`), one review, and tests for protocol/tool parsing/prompt/safety changes. Conventional Commits (`feat:`, `fix:`, `docs:`, `chore:`).
- Style: Kotlin style per `.editorconfig`; Jetpack Compose for main UI, classic Views only for WindowManager overlays; manual `AppGraph` wiring (no Hilt/Koin). No new heavy dependencies without rationale (no WebRTC, Shizuku, Hilt/Koin); prefer platform APIs and small libraries; keep minSdk 26, targetSdk 37.
- Tests: plain JVM JUnit4 tests must pass offline; no real API keys or network calls in tests; fixtures for BidiGenerateContent setup, tool calls, interruption, blocklist.
- Issues: bug report (device, Android version, steps, logs with keys redacted), feature request (use case + safety impact). Labels: `good first issue`, `help wanted`, `safety`, `docs`, `needs-device`.
- Never post real API keys, screen contents, or personal data in issues/PRs/screenshots. Security issues go private.

## 6. API key handling guidance
- **Bring your own key (BYOK):** user creates a key in Google AI Studio and pastes it in onboarding; validate it against the Live API, then store; billing/quota are between user and Google. Never ship, embed, or bundle a shared key; no project proxy/backend in Phase 0/Beta.
- **Storage:** encrypt at rest with Android Keystore-backed AES-GCM (`KeystoreCipher`); no plaintext in SharedPreferences/DataStore; exclude from cloud backup/device transfer (`backup_rules.xml`/`data_extraction_rules.xml`); show masked after entry; replace/clear ("Forget key") wipes it immediately.
- **No leaks:** never log the key, `x-goog-api-key` header, or credentialed WebSocket URL; redact auth/query fields in errors and crash paths; no analytics or third-party SDKs in MVP (opt-in crash telemetry only in Beta); never write keys to screenshots, transcripts, or exports.
- **Runtime:** key stays on phone; direct WSS connection to `generativelanguage.googleapis.com`; mic and screen frames stream to Google only while live (persistent FGS notification + HUD state; clear disclosure in onboarding). Apply conservative guardrails: blocklist for banking/payment/installer/system-Settings/permission surfaces, no typing into password fields, tool-call caps per turn and per minute, confirm before irreversible actions (send, pay, delete, uninstall, call), instant Stop. Do not describe these as "strict security".
- **Docs:** README and `docs/PRIVACY.md` explain what is sent, to whom (Google), retention (ephemeral in-memory media/transcripts in MVP; no recordings saved), and how to delete/revoke the key in AI Studio; advise API-key restrictions and budget alerts where available.

## 7. CI / release workflow outline
- **PR CI (`ci.yml`, Phase 0):** Ubuntu runner, JDK 21, Android SDK (platform 37.1, build-tools 37.0.0), Gradle cache. Steps: `./gradlew lint testDebugUnitTest assembleDebug` via `tools/verify.sh`; upload debug APK artifact (`dist/`); secret scan (gitleaks), dependency/license report; optional hook for instrumented/emulator smoke test on GitHub Actions (no local KVM today; emulator smoke tests deferred to Beta per CEO review). Pin third-party actions to full commit SHAs; `permissions: contents: read`.
- **Preview release (Phase 0):** on tag `v0.0.1-alpha.*`, attach CI-built debug APK + `SHA-256SUMS` + notes to a GitHub **pre-release**; mark clearly as debug-signed hackathon preview.
- **Signed release (`release.yml`, Beta gate):** on `v*` tag or manual `workflow_dispatch`: verify tag/versionCode; run tests; R8/minify; build signed release APK using keystore + passwords from GitHub Secrets in a protected `release` environment; `zipalign`/`apksigner verify`; generate `SHA-256SUMS` and SBOM/license list; create GitHub Release with Keep-a-Changelog notes, APK, checksums; mark `-alpha`/`-beta` as pre-release. `contents: write` only in the release job. Never commit the keystore; back it up offline. Optional Play internal-testing upload in Beta.
- **Post-release:** smoke-test the downloaded APK from the release page; verify Obtainium update check; verify F-Droid metadata once submitted.

## 8. Versioning
- SemVer `MAJOR.MINOR.PATCH`; tags `vX.Y.Z`; pre-releases `v0.0.1-alpha.1` (Phase 0 hackathon preview), `v0.2.0-beta.1` (Beta signed), `v1.0.0` (public 1.0).
- `versionCode` monotonically increasing integer (e.g., `major*10000 + minor*100 + patch`); `versionName` matches tag without the `v`.
- `CHANGELOG.md` follows Keep a Changelog (Added/Changed/Fixed/Security). Pin `models/gemini-4-live` and API version in one place (`AppSettings`/protocol); note model/API changes in changelog. Breaking changes to tool schemas or key storage require MINOR (or MAJOR after 1.0) plus migration notes; signature changes (debug → release) are called out in release notes.

## 9. Star-worthy differentiators
- **Only standalone Android Skydive-style alternative found:** no PC, no Mac host, no root, no Shizuku, no WebRTC stack — just a phone and a Gemini API key.
- **Native Android agent surface:** AccessibilityService (tap/long-press/swipe/type/scroll/read tree/tap text/open apps) + MediaProjection + click-through ink overlay + draggable HUD.
- **Conservative guardrails:** blocklist (banking/payments/installer/system settings), password-field no-type rule, capped tool calls, confirm-before-irreversible, encrypted key, no key logging, instant stop — honest limitations, no "perfect security" claims.
- **Hackable and legible:** small Kotlin/Compose codebase, manual DI, plain JVM tests, documented contracts, CI, reproducible build instructions, then signed releases in Beta.
- **Demo-native:** 45s vertical video showing annotate → open app → type, with side-by-side comparison against desktop-only projects.
- **Fast follower in a hot topic:** `openai-droiddive` had 52 repos on 2026-12-17, nearly all desktop; own the "Android" slot and engage the awesome-list/community.

## 10. Roadmap (aligned with CEO Brief / PRD)
- **Phase 0 — Hackathon MVP (today, 2026-12-17):** vertical slice — setup → `setupComplete` → 16 kHz PCM mic → JPEG screen ≤1 FPS → 24 kHz playback → barge-in → `turnComplete`; basic actions (tap text/node/coords, swipe/scroll, type, Back/Home, open app); HUD + click-through ink (ripple/box/arrow/label) + Stop; Keystore key + conservative guardrails; CI-built debug APK (`v0.0.1-alpha.1`), JVM tests, README/setup/architecture/known limitations, 45s demo video. **Explicit gap:** no KVM in sandbox → on-device verification is a human launch gate.
- **Phase 1 — Beta (Jan–Feb 2027, `v0.2.0-beta.x`):** real-device matrix (Pixel + Samsung, Android 14–17); verified action loops (confirm effect via UI tree/screenshot); confirm-before-irreversible UI; hardened blocklist/exclusion list; release signing + R8 + Obtainium signed releases; Play internal testing; opt-in crash telemetry; latency/performance targets; more Charter tools (long press, keys, URLs) and ink shapes.
- **Phase 2 — 1.0 (Q1–Q2 2027, `v1.0.0`):** public Play release (subject to policy review); onboarding/accessibility compliance (TalkBack, large text); privacy controls (per-app pause, sensitive-screen auto-pause); localization/multilingual; PRD P1/P2 features (in-memory transcript/action log, Quick Settings tile, partial-screen sharing, per-app blocklist); security review; F-Droid submission where compatible.
- **Phase 3 — Beyond (2027+):** reusable task recipes/shareable packs, tool/plugin SDK, pre-upload redaction, additional Live models/providers without compromising the no-PC promise.
- **Non-goals for MVP:** root/Shizuku/ADB requirements, PC/Mac host dependency, iOS, bundled API keys, cloud proxy accounts, always-on wake word, unattended long-running tasks, payments/banking automation.

## 11. Launch risks (top)
1. **Accessibility + screen-capture trust:** users/mods may treat "reads screen and taps" as spyware; mitigate with explicit disclosures, conservative guardrails, inspectable source, demo video, and no unnecessary permissions.
2. **Unverified on real devices:** no local emulator/KVM; gates (FGS ordering, projection consent, OEM kills, live latency) may fail on hardware; require a human on-device smoke test before public launch claims.
3. **Gemini API availability/cost/model drift:** `gemini-4-live` quota, pricing, region access, or protocol changes can break the only backend; pin model ID, contract tests + mock server, plain-language errors, document BYO-key limits.
4. **Trademark/naming:** DroidDive has its own name and original icon, references Gemini, and includes a non-affiliation disclaimer; keep the OpenAI/Google trademark notice accurate.
5. **Safety incident on launch:** an agent sending/deleting/paying or a prompt-injection bypass would dominate HN; confirm-before-irreversible, blocklist, tool caps, instant Stop, and honest "conservative guardrails" wording must ship first.
6. **APK trust/signature transition:** debug-signed preview → release-signed Beta requires reinstall and could confuse Obtainium users; label clearly, publish checksums/fingerprint in Beta, protect release secrets, never ship leaked debug keys.
7. **Crowded fast-moving topic:** dozens of `openai-droiddive` repos and large desktop incumbents (Freefall ~19k stars on 2026-12-17) can drown the launch; lead with the unique Android/no-PC wedge, guide-first annotation story, and demo-first posts.
