# DroidDive — Privacy Policy

**Last updated:** 2026-12-17 · **Applies to:** DroidDive (`dev.droiddive.android`, preview `v0.1.0-alpha.3`, debug build `dev.droiddive.android.debug`)

This is a plain-language description of what the app does with your data. It describes the app's actual behaviour and design. Where a feature is planned or must be confirmed in a release build, we say so. DroidDive was formerly Skydive for Android; `v0.1.0-alpha.3` is a full rename with a **new Android package** (`dev.droiddive.android`, debug `dev.droiddive.android.debug`), preferences file (`droiddive_prefs`, stored as `droiddive_prefs.xml`), and Keystore alias (`droiddive_api_key_v1`). Because the package ID changed, alpha.3 installs as a **fresh app** and does not inherit API keys, settings, or transcripts from the earlier alpha.2 app. The rename and fresh install do not change what data the app processes or where it goes.

## The short version

- **DroidDive has no developer server and no analytics.** Nobody on the project receives your screen, audio, API key, or transcripts.
- **While you are live**, your microphone audio, screenshots of your screen, typed text, and screen-control results are sent **directly from your phone to Google's Gemini API** so the model can see, hear, answer, and act. That is how the app works.
- **Your Gemini API key** is stored on your phone, encrypted with Android Keystore, and never written to logs or backups.
- **Nothing is recorded or saved** by the app: no audio files, no screenshots, no transcript history on disk.
- **Google's terms govern the Gemini API**, including free-tier data use (which may include human review). Read the section ["Google's role and free-tier data use"](#4-googles-role-and-free-tier-data-use).

---

## 1. What the app processes, and where it goes

| Data | Where it comes from | Where it goes | What DroidDive does with it |
|---|---|---|---|
| **Microphone audio** (raw PCM, 16 kHz mono) | Your phone's microphone, only while a session is live and not muted | Streamed directly to Google's Gemini Live API (`generativelanguage.googleapis.com`) over an encrypted WebSocket | Sent continuously while DroidDive is quiet so the model can hear you. **While DroidDive is speaking,** the uplink carries silent PCM (all-zero audio) instead of live microphone audio, so the speaker's voice cannot make the agent interrupt itself — your live microphone sound is not sent during that time. While muted, live microphone audio is not streamed. Not recorded, not written to storage, not sent anywhere else. Platform echo cancellation and noise suppression may be enabled on the microphone as best-effort device features. |
| **Screen content** (downscaled JPEG frames, at most 1 per second; defaults: long side 1280 px, JPEG quality 70; configurable 512–1280 px and quality 40–85) | Only while live and after you approve screen sharing for that session. **Android 14+ with Accessibility enabled:** captured from visible app windows through `AccessibilityService.takeScreenshotOfWindow` and composited onto a full-display frame (DroidDive's own HUD and ink windows are excluded). **Android 8–13, or when that capability is unavailable or fails:** captured with Android MediaProjection from the screen-sharing consent you grant each session. | Streamed directly to Google's Gemini Live API | Lets the model see what you're looking at. **DroidDive does not save frames** to disk or anywhere else. Apps marked secure (`FLAG_SECURE`) appear black or are skipped by window capture. On the MediaProjection fallback the DroidDive HUD stays visible and may appear in the captured frame (the model is told to ignore it), and ink is briefly hidden only while annotations or ripples are on screen. With **Strict safety** on, frames are not uploaded while a blocklisted app is in the foreground. |
| **Text you type** (typed messages, and text entered into fields at your request) | The app's text box and the Accessibility service when performing a typing action | Typed messages go to Google Gemini; typed field text is sent to the phone's active app | Lets you ask questions without speaking and lets the agent fill fields for you. Not logged. Password fields are refused. |
| **UI-tree summaries** (on-screen text, labels, control types, bounds) | Android AccessibilityService, only while live | Sent to Google Gemini as tool results or context when the agent reads the screen | Helps the model locate controls accurately. Password fields are redacted. Not saved. |
| **Tool results and annotations** | Generated on the phone during the session | Tool results go to Google Gemini; annotations are drawn locally | Feedback so the model knows whether an action worked. Not saved. |
| **Model audio and captions/transcripts** | Google Gemini Live API | Played through the speaker/headset and shown in the HUD; transcripts held in **memory only** in the app process | Lets you hear and read the answer. Cleared when the session ends (at the latest when the next session starts) and when the app restarts. Never written to disk. |
| **Gemini API key** | You paste it into Settings | Used only to authenticate DroidDive's connection to Google's Gemini API | Encrypted at rest with an Android Keystore key (AES-256-GCM); excluded from backup and device transfer; never logged, never shown in full, never included in prompts. |
| **App settings** (voice, thinking level, frame rate, frame long side, JPEG quality, custom instructions) | You set them in Settings | Stay on the phone (app-private preferences); custom instructions and chosen voice are sent to Gemini in the session setup | Remember your preferences between launches. Excluded from backup and device transfer. |

**Not collected at all:** contacts, location, SMS/call logs, photos, installed-app inventory beyond what Android's launcher query exposes for opening apps by name, advertising identifiers, device fingerprints, analytics or crash telemetry.

---

## 2. When data leaves your phone

Data is sent to Google **only while a live session is running** — that is, after you tap **Go Live** and approve screen sharing, until you tap **Stop** (or the session ends due to error, idle timeout, screen lock, or revoked permissions).

While live:

- Audio and screen frames stream to Gemini while the session is active. While DroidDive is speaking, the audio stream contains silence rather than live microphone sound; while muted, no microphone audio is streamed.
- Nothing is sent before the connection is fully set up, and nothing is sent after Stop.
- The connection goes **only** to `generativelanguage.googleapis.com` over TLS (system certificate authorities only; cleartext HTTP is disabled for all internet hosts; localhost is allowed only for developer testing).
- There is no developer-operated backend, proxy, relay, or cloud sync. The project does not run a server that receives your data.

---

## 3. What stays on your phone

- **Fresh install (alpha.3):** DroidDive has its own Android package (`dev.droiddive.android`; debug `dev.droiddive.android.debug`) and its own app-private storage. It does not read, import, or migrate data from the earlier alpha.2 app (a separate app with a different package, preferences file, and Keystore alias). You re-enter your Gemini API key in DroidDive; the old app's data stays in that app's storage until you uninstall it.
- **API key:** encrypted using a non-exportable Android Keystore key (AES-256-GCM, fresh IV per write; internal alias `droiddive_api_key_v1`) and stored as ciphertext in the app's private preferences. If the Keystore key is invalidated (for example after a lock-screen credential change), the app cannot decrypt the old value and asks you to paste your key again.
- **Backups excluded:** `android:allowBackup="false"`, and backup/data-extraction rules explicitly exclude the app's preferences file (`droiddive_prefs.xml`) from cloud backup and device-to-device transfer.
- **Settings:** stored in the same app-private preferences file.
- **Transcripts and captions:** held only in the app's memory for the current session. They are cleared when a session ends (at the latest when the next session starts) and when the app restarts. There is no history screen, export, or database.
- **No recordings or screenshots:** the app never writes microphone audio, model audio, or screen frames (from Accessibility window capture or MediaProjection) to files, and nothing is kept on any developer server.
- **No analytics, ads, or crash-reporting SDKs:** the app bundles no third-party tracking, advertising, or telemetry libraries.
- **No clipboard reading:** the app does not read your clipboard in the background. Pasting your key is an explicit action you take.

---

## 4. Google's role and free-tier data use

DroidDive is a client for Google's Gemini API. When the app sends audio, screen frames, text, and tool results to Gemini, **Google processes that data under its own terms and privacy policy** — not under this document. We do not control what Google does with it.

In particular, per Google's [Gemini API Additional Terms](https://ai.google.dev/gemini-api/terms) (accessed 2026-12-17):

- **Unpaid / free tier:** Google may use submitted content (including your screen frames, microphone audio, typed text, system instructions, and the model's outputs) to provide, improve, and develop Google's products and machine-learning technologies. **Human reviewers may read, annotate, and process it.** Google warns not to submit sensitive, confidential, or personal information to unpaid services.
- **Paid tier:** content is not used to improve Google's products and is processed under a Data Processing Addendum, with limited logging for abuse detection. Regional rules apply (for example, the EEA, Switzerland, and the UK require Paid Services).
- Google's terms also state the API is for developers building for professional or business purposes, for users 18 and older, and in available regions.

**What this means for you:** screen capture and a live microphone pick up far more than you might intend — messages, photos, notifications, health or financial details, other people's voices. On a free-tier key, do not use DroidDive on sensitive accounts or confidential content. A paid-tier key has stricter data-use terms. You are responsible for complying with Google's terms and with the laws where you live (including recording-consent laws for bystanders).

---

## 5. Safety features and their privacy limits

The app includes conservative guardrails:

- Code-enforced blocklist for banking, payment/wallet, crypto, password-manager/authenticator, system-settings, permission-controller, installer, and Play Store surfaces. It is controlled by the **Strict safety** setting, which is on by default; turning it off disables the blocklist and card-number detection (not recommended).
- No reading or typing into password fields; password nodes are redacted from UI-tree data. Typing card-like numbers is refused in strict mode, and typed text is capped at 4,000 characters.
- Bounded tool calls per user turn (24 in strict mode; 40 with strict safety off).
- One-tap Stop in the HUD and notification; Stop ends the session, stops microphone and screen capture, and releases the overlays and network connection. (Stop always works, even if a guardrail fails.)
- The app's system prompt tells the model to treat on-screen text as untrusted data, never to reveal secrets, and to ask you before sending, deleting, paying, calling, or installing. **This preview has no confirmation card or code-enforced confirmation step for those actions** — treat irreversible actions as your responsibility and do them yourself. The confirm-before-send card is planned before broader release.

**These are guardrails, not guarantees.** The blocklist cannot recognize every sensitive app or web banking inside a browser, and prompt injection through on-screen content is not a solved problem. The model can still mishear or misread a request, and without a confirmation card in this preview it could act on an allowed app. Content already sent to Google cannot be "unsent" by stopping. Always supervise the agent, especially when the screen contains information you would not want read aloud, shown in captions, or sent to Google.

---

## 6. API key responsibilities and production guidance

This preview uses **your own long-lived Gemini API key** stored on the device (BYOK). That keeps the project free of servers, but it has known limits:

- The key never leaves your phone except to authenticate to Google, and it is encrypted at rest. However, anyone with an unlocked, rooted, or compromised phone that runs the app could use the key while it is valid.
- **Recommendations:** create a key in a dedicated Google Cloud project, restrict it to the Generative Language API, set quotas and billing alerts, and never share it or post it in screenshots, issues, or logs.
- **Revoking access:** delete or regenerate the key at <https://aistudio.google.com/apikey>. You can also remove it in the app's Settings, which deletes the stored ciphertext. Uninstalling the app removes its local data.
- **Production direction:** a consumer release should not ship long-lived API keys on devices. The intended production design uses short-lived **ephemeral tokens** minted by a backend that authenticates and rate-limits users, so a lost device exposes at most one short-lived session. This is documented in [`security/THREAT_MODEL.md`](security/THREAT_MODEL.md).

---

## 7. Other people, bystanders, and phone calls

The microphone can pick up anyone near you, and the screen may show other people's messages, photos, or personal data. You are responsible for having the right to share that content and for informing people nearby. Recording and wiretap laws differ by jurisdiction. Do not use DroidDive during phone calls, in medical or financial settings, or on someone else's device without their consent.

---

## 8. Your controls

| To… | Do this |
|---|---|
| Stop all capture immediately | Tap **Stop** in the HUD or notification (or **End Session** in the app). |
| Stop the microphone but keep looking at the screen | When DroidDive is quiet, tap the mic button in the HUD/Home (or the notification's **Mute** action). Live mic audio stops being sent; screen frames continue. While DroidDive is speaking, the first tap interrupts playback instead of muting — tap again once it is quiet to mute. |
| Prevent certain screens from being seen | Apps with `FLAG_SECURE` (banking, password managers, DRM video) automatically appear black. Do not open other sensitive content while live. |
| Delete your API key from the phone | Settings → Remove key. |
| Revoke the key for all uses | Delete/regenerate it at <https://aistudio.google.com/apikey>. |
| Remove all local app data | Uninstall DroidDive or clear its storage in Android Settings → Apps → DroidDive. The old alpha.2 app (if kept installed) has separate storage; uninstall it separately to remove its data. |
| Check what is stored | App-private preferences contain only your settings and the encrypted key payload (`v1:<iv>:<ciphertext>`). No media or transcript files are created. |

---

## 9. Children

DroidDive is not directed at children. Google's Gemini API terms require users to be 18 or older, and the app is intended for developers and adult Android users.

---

## 10. Changes to this policy

This policy will be updated when app behaviour changes — for example when ephemeral-token support, transcript export, or opt-in telemetry is added. The "Last updated" date at the top will change with it. Significant changes will be noted in release notes.

---

## 11. Contact and security disclosures

- **Security vulnerabilities:** please report them privately by opening a **GitHub security advisory** on the project repository (`Security → Report a vulnerability`). Do not open a public issue and do not include API keys, screenshots of personal data, or other secrets. A dedicated security contact will be listed here once the public repository and project address are finalized.
- **Privacy questions and non-sensitive bugs:** open an issue on the project's GitHub repository (a placeholder until the repository is published by the maintainers). Never paste your API key or personal screen content into an issue.
- **Google's handling of Gemini data:** governed by Google's terms; contact Google for requests about data Google holds.
