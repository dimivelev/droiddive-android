# Go-to-Market — Skydive Android

## One-line pitch
**OpenAI Skydive for Android — no PC, no root: talk or type, and a Gemini 4 Live agent sees your screen, answers aloud, draws on it, and operates your apps.**

## Target communities
1. **GitHub topics** — `openai-skydive`, `skydive`, `android`, `gemini-live`, `computer-use`, `accessibility-service`, `voice-assistant`. The topic had 52 repos on 2026-12-17, nearly all desktop; ours is the standalone Android entry.
2. **Hacker News** — Show HN: "Open-source Skydive for Android (no PC, Gemini 4 Live, BYO key)". Post 8–10am ET Tue–Thu; founder in comments; expect Accessibility/screen-capture scrutiny.
3. **r/Android** — demo-first post; follow self-promotion rules. Lead with no-root/no-PC, open source, direct APK.
4. **Gemini developers** — Google AI Developers Forum, Gemini API Discord, AI Studio community; angle: BidiGenerateContent + function-calling Android reference.
5. **Secondary** — r/GeminiAI; r/LocalLLaMA only where allowed and framed honestly (cloud API, BYO key, not local); Android Police/Android Authority/9to5Google tips; X/Bluesky/Mastodon; awesome-list PRs.

## Launch checklist (open-source Android app)
- [ ] Tag `v0.0.1-alpha.1`; CI-built debug APK + SHA-256SUMS on Releases (signed release APK is a Beta gate; warn debug→release needs reinstall).
- [ ] No secrets in repo/APK; documented reproducible build; green CI (lint, unit tests, assembleDebug); `main` protected.
- [ ] LICENSE (Apache-2.0), NOTICE/trademark, README (pitch, GIF, screenshots, install, permissions, safety, comparison), SECURITY/CONTRIBUTING/CODE_OF_CONDUCT/PRIVACY/CHANGELOG.
- [ ] Issue/PR templates, good-first-issue labels, Discussions on.
- [ ] Repo description, topics, social preview, pinned release.
- [ ] Device QA: Android 8/11/14/15/16+ (Pixel + OEM); Accessibility, overlay, MediaProjection, FGS ordering, mic, battery.
- [ ] Safety disclosures (app/README): frames/mic go to Google, blocklist limits, no correctness guarantee, review sends/deletes/payments.
- [ ] Demo video, GIF, 6 screenshots, press kit ready.
- [ ] Obtainium install verified; F-Droid submission filed post-launch.
- [ ] Launch posts drafted; 48h issue/security rota.
- [ ] Rollback: yank release or hotfix within 24h on key leak, launch crash, safety bypass.

## Demo storyboard (45–55s; 16:9 master + 9:16 cut)
| Time | Visual | Audio / captions |
|---|---|---|
| 0–5s | Home screen, tap icon, HUD pill appears | "Skydive on Android. No PC. No root." |
| 5–15s | Open email/settings with confusing error | User: "What does this error mean? What should I tap?" |
| 15–25s | Agent replies; ink circles button + arrow | Agent: "Tap Advanced, then Clear cache." Caption: "Sees screen, answers, draws" |
| 25–38s | "Open Messages and text Alex I'm running 10 minutes late." Agent opens app, types | Caption: "Operates apps via Accessibility" |
| 38–48s | Draft typed, not sent; HUD review cue; user says "Stop" | "You stay in control. Nothing sends without review." |
| 48–55s | End card: repo URL, Apache-2.0, BYO Gemini key | "Free and open source." |

Captions mandatory; no real personal data or keys on screen.

## Comparison
| | **Skydive Android** | **Freefall** | **Skydive-Mobile** | **spacedive** | **OpenAI Skydive** |
|---|---|---|---|---|---|
| Platform | Android 8+, standalone | Desktop + Android client | Android companion + macOS host | macOS | macOS 26+ in ChatGPT |
| Model | Gemini 4 Live, BYO key | Any model / Skydive | Mac's Skydive | Gemini 4 Live, BYO key | GPT-6.1 Terra |
| Screen | MediaProjection + UI tree | OS capture + accessibility | Remote Mac stream | Screenshots + macOS AX | Desktop video |
| Acts via | AccessibilityService | Host automation | Mac host | macOS Accessibility | Own cursor |
| Ink + HUD | Click-through ink, HUD | Desktop hints | No | No | Annotations |
| License | Apache-2.0 (proposed) | MIT | MIT | MIT | Proprietary |
| Cost | Free app + API usage | Free app; model costs | Free | Free + API usage | Pro/Business Premium |

Sources: GitHub (2026-12-17); openai.com/index/meet-skydive (2026-12-14). Re-verify before posting.

## Naming and legal
- Working name: **"Skydive Android (unofficial)"**. **Not affiliated with, sponsored by, or endorsed by OpenAI, Google, or the Freefall/Skydive-Mobile/spacedive projects.**
- "Skydive"/"ChatGPT" are OpenAI marks; "Gemini", "Google AI Studio", Android are Google marks. Use nominatively only; no OpenAI/Google logos or trade dress; original icon only.
- Disclaimer in README, About screen, release notes, every launch post; keep a rename fallback.
- Gemini API use follows Google's terms; BYO key; disclose frames/audio go to Google; never bundle keys or claim endorsement.

## Asset list
- **Brand:** adaptive icon, wordmark, palette, 1280×640 social preview.
- **Store/README:** 6 screenshots (onboarding, live HUD, ink annotation, settings, key setup, safety block), 15s GIF, 1024×500 feature graphic.
- **Video/copy:** 45–55s 16:9 master, 9:16 cut, SRT captions, thumbnail; one-liner, 100-word blurb, Show HN + r/Android drafts, Gemini forum post, press FAQ, release notes.
- **Release:** APK (signed in Beta), SHA-256SUMS, SBOM/license list, Obtainium/ADB install guide, docs/PRIVACY.md.
