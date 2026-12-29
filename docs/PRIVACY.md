# DroidDive — Privacy Policy

**Last updated:** 2026-12-24 · **Applies to:** DroidDive (`dev.droiddive.android`, preview `v0.1.0-alpha.3`, debug build `dev.droiddive.android.debug`)

This is a plain-language description of what the app does with your data. It describes the app's actual behaviour and design. Where a feature is planned or must be confirmed in a release build, we say so. DroidDive was formerly Skydive for Android; `v0.1.0-alpha.3` is a full rename with a **new Android package** (`dev.droiddive.android`, debug `dev.droiddive.android.debug`), preferences file (`droiddive_prefs`, stored as `droiddive_prefs.xml`), and Keystore alias (`droiddive_api_key_v1`). Because the package ID changed, alpha.3 installs as a **fresh app** and does not inherit API keys, settings, or transcripts from the earlier alpha.2 app. The rename and fresh install do not change what data the app processes or where it goes.

## The short version

- **DroidDive has no developer server and no analytics.** Nobody on the project receives your screen, audio, API key, or transcripts.
- **While you are live without a task model** (normal mode), your microphone audio, screenshots of your screen, typed text, and screen-control results are sent **directly from your phone to Google's Gemini API** so the model can see, hear, answer, and act. **In task mode** (section 4b), Gemini gets audio, typed text, task events and results, but **no screen pictures and no list of on-screen controls**. Questions, approvals and task results can still quote what is on your screen, so Gemini can read that text.
- **While a task runs**, screenshots, the text and controls on your screen, and your task are sent to the **task model** you set up in Settings, which operates the phone. When voice starts a task, the voice model does not see the screen; section 4b lists what each party receives. Screen frames to Google pause until the task ends; your microphone audio continues. By default that is DeepSeek-V4.1-Flash at `opencode.ai`. Nothing goes there until you add a key and agree. See [section 4a](#4a-the-task-model).
- **Your API keys** (Gemini and task model) are stored on your phone, encrypted with Android Keystore, and never written to logs or backups.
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
| **Task data for the task model** (goal, your later instructions, your answers to its questions, action log, screenshots, on-screen text and controls, and the texts it collected by scrolling through a list, sent again with each later step of that task) | Your request and your screen, only while a task runs | The task model address in Settings, over HTTPS (default `opencode.ai`), with a random id for the task | Lets the task model choose the next action. DroidDive does not save it. The provider may pass it to other companies that run the model. |
| **Task model keys** | You paste them into Settings, one per address | Sent only to the address they were entered for | Encrypted like the Gemini key. If the address changes, the old key is not sent to the new one. |
| **App settings** (voice, thinking level, frame rate, frame long side, JPEG quality, custom instructions) | You set them in Settings | Stay on the phone (app-private preferences); custom instructions and chosen voice are sent to Gemini in the session setup | Remember your preferences between launches. Excluded from backup and device transfer. |

**Not collected at all:** contacts, location, SMS/call logs, photos, installed-app inventory beyond what Android's launcher query exposes for opening apps by name, advertising identifiers, device fingerprints, analytics or crash telemetry.

---

## 2. When data leaves your phone

Data is sent to the task model **only while a task runs** (section 4a). **Test it** in Settings sends a test picture and short test texts, never your screen, and only when you tap it. Data is sent to Google **only while a live session is running** — that is, after you tap **Start talking** and approve screen sharing, until you end the session (or the session ends due to error, idle timeout, screen lock, or revoked permissions).

While live:

- Audio and screen frames stream to Gemini while the session is active, except that no screen frames go to Gemini while a task runs. While DroidDive is speaking, the audio stream contains silence rather than live microphone sound; while muted, no microphone audio is streamed.
- Nothing is sent before the connection is fully set up, and nothing is sent after Stop.
- The live connection goes only to `generativelanguage.googleapis.com`, and task steps go only to your task model address. Both use TLS (system certificate authorities only). Redirects from the task model address are not followed. Debug builds also allow cleartext to the device itself and the emulator host, for developer testing.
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

## 4a. The task model

During a task a second model operates the phone. You choose its provider, address and model in Settings. After you add its key in Settings, DroidDive names the host and the model and asks for your agreement. If you have not agreed, it asks again when you type a task. It asks again if you change the address, the model or the extra options, or allow screenshots after agreeing with "Send no pictures" on.

- **What it receives at each step:** your task, your later instructions and answers to its questions, the actions so far, its own notes from earlier screens of the same task, the text and controls on the screen, and one screenshot. This can include messages, notifications and other people's data. With "Send no pictures" switched on, no screenshot is sent.
- **When it reads a long list,** such as comments, DroidDive scrolls down by itself and collects the texts, including parts you have not looked at yourself. The task model receives them with the next step and again with each later step of that task. Text fields, password fields and the keyboard are left out of this collection. It is kept only in memory, for that task.
- **Approvals in a notification:** some screens hide DroidDive's floating bar. There a notification asks for your approval and shows what will be sent, such as a name and a phone number. It disappears when you lock the phone, but other apps that you allowed to read notifications can read it.
- **OpenCode (default):** OpenCode passes requests to the company that runs the model. Its [privacy policy](https://opencode.ai/legal/privacy-policy) says prompts are not stored, except by hosted agents, which DroidDive does not use. The Go plan lists no training and 0 days of retention; its hosting country for this model is not named and may be outside the US and EU (read 2026-12-23).
- **DeepSeek direct:** its [privacy policy](https://cdn.deepseek.com/policies/en-US/deepseek-privacy-policy.html) says personal data is stored in China and used to improve models.
- **OpenRouter:** the preset asks for hosts that keep nothing, but "Safety Retention" hosts may still keep prompts unless your account is set to "ZDR only".
- **Custom address:** DroidDive knows nothing about how it handles your data.

DroidDive cannot see where a provider forwards your data. The provider's terms apply, not this document.

---

## 4b. Voice-started tasks

This section applies when a session runs in task mode (section 4a). In task mode the live voice model starts and follows tasks, and the task model does the phone work.

**What Google (Gemini Live API) receives:**

- **Microphone audio**, as in section 1. While DroidDive speaks, the uplink carries silence. While muted, no microphone sound is sent. If nothing has been sent for a minute, for example while muted, DroidDive sends a short chunk of silence to keep the session open. It contains no microphone sound.
- **Your typed text**, while voice is connected. Text sent to Google has any task-model key you saved in Settings replaced with `[removed]`. Your Gemini key and other secrets are not searched for and not removed.
- **Questions, approvals and do-it-yourself steps.** For each one, Google receives the prompt and the **app, target and content** from your screen. For example, that may be the name of a contact, or the text of a message that is about to be sent. The voice model is then told to ask it, or to say what the step is about.
- **Results of the seven voice tools**: whether the call succeeded, a short message, an error code, and whether an action may already have run.
- **Task status notes from the app**, for example that a task started, is still running, has paused, or that voice is back. These notes do not quote the screen. A note that starts a task can quote the goal.
- **The final result of a task**, written by the task model. This text **can quote what was on the screen**. The voice model is told to treat it as data, not as instructions.
- **Not sent:** screen pictures and the list of on-screen controls. The voice model gets no video. Screen capture still runs during the session, so that the task model can receive pictures, but those pictures go only to the task model.
- The status tool answers only with words the app wrote itself, never with the task's result or its question.

**What the task model receives** (only while a task runs, at each step):

- The **goal**, as the voice model wrote it from your words, plus any limits the app appends to it.
- **Your later instructions**, your answers to its questions, and the outcome of each confirmation card.
- The **action log**, the text and controls on the screen, and one screenshot per step. With "Send no pictures" on, no screenshot is sent.
- The **texts collected from a list** that DroidDive scrolled through for the task, such as comments: with the next step and again with each later step of that task (section 4a).

**What stays on the phone:**

- The detection of when you are speaking. Nothing from it is sent.
- Matching your spoken "yes" or "no" against a short list of words.
- The timers: the 60-second pause, the 10-minute stop, and the 60-second answer time for each card.
- Nothing from this mode is written to disk (section 3).

**Web addresses:** an address that the voice model wrote, in a goal, an update or an answer, opens only after a confirmation card. An address you said or typed counts as mentioned by you for the whole session, so it opens without a card. Google transcribes your speech, so an address may come out wrong, and then a card is shown.

**Fallback:** if the task model is not ready when the session starts, the session runs as in section 4, and Gemini receives the screen as before.

---

## 5. Safety features and their privacy limits

The app includes conservative guardrails:

- Code-enforced blocklist for banking, payment/wallet, crypto, password-manager/authenticator, system-settings, permission-controller, installer, and Play Store surfaces. It is controlled by the **It stays out of** setting (strict safety), which is on by default; turning it off disables the blocklist and card-number detection (not recommended).
- No reading or typing into password fields; password nodes are redacted from UI-tree data. Typing card-like numbers is refused in strict mode, and typed text is capped at 4,000 characters.
- Bounded tool calls per user turn (24 in strict mode; 40 with strict safety off).
- End session in the menu of the floating bar and in the app, and in the notification. Each ends the session, stops microphone and screen capture, and releases the overlays and network connection. (Stop always works, even if a guardrail fails.)
- **Confirmation card, enforced in code.** Both the live model and the task model must wait for your approval before a step that looks like it would send, publish, call, buy, delete, install, accept terms, give a permission or change an account. The same goes for Enter and buttons without a label in messaging and mail apps that DroidDive recognizes, and for opening a web address you did not mention, also when it is typed into a text field and submitted. This also applies with strict safety off. The task model can ask for more cards, but neither model can remove one.
- **How often it asks is your choice.** The line **It asks you first** in Settings has three levels. *Before important steps* (the default) asks before the steps above, but not for opening, reading or scrolling, for a reply box that is still empty, for an unlabelled button in a messaging app while no text is written, or for words inside a long comment. *Before every risky-looking step* asks in those cases too. *Never* shows no approval card at all, also not for an unknown web address; it needs a second yes. Every level keeps the blocked apps and leaves passwords and codes to you.
- For a tap, the card shows the app, the button and any text you or DroidDive already entered, as they are on your screen and not as the model describes them. For typing it shows the text that would then be in the field, and for a web page the address. Texts longer than 500 characters are cut. An approval covers that one action. If the app, the window, the button, the text around it or the text in an input field changes meanwhile, the action is not done. A changed picture is not noticed, and opening a web address has no such check. Without an answer within 60 seconds it is not done either.
- **Passwords and codes are yours to enter.** For password, PIN and code fields that DroidDive recognizes, it does not type; during a task it asks you to do that step yourself. If a question from the task model is recognized as asking for such a secret, you get that request instead of the question.
- A task ends after 30 steps or 3 minutes of work. **Stop task** cancels it directly, without asking a model. It cannot take back an action that was already sent to the phone.
- Both models are told to treat on-screen text as untrusted data.

**These are guardrails, not guarantees.** DroidDive recognizes risky steps and secret fields by word lists in some languages, by app names and by the labels apps give their buttons. It will miss icons without a useful label, other languages and unusual wording, and an app can label a button misleadingly. A tap at a place where DroidDive finds no control gets a card only in messaging and mail apps that DroidDive recognizes. In games and drawings DroidDive sees no buttons, so it may not notice that the picture changed before a tap. Private data can still leave the phone without a card inside a web search or in a form on a website. An address you did not mention can also be missed if it is written in an unusual form, if the button that opens it has an unusual or untranslated label, or if Android does not report which field is in use. Harmless buttons, such as "Order history", and file names that look like an address can get a card too. The blocklist cannot recognize every sensitive app or web banking inside a browser, and prompt injection through on-screen content is not a solved problem. The models can mishear or misread a request. Content already sent to Google or to the task model's provider cannot be "unsent" by stopping. Always supervise the agent, especially when the screen contains information you would not want read aloud, shown in captions, or sent to these companies.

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
| Stop all capture immediately | Tap the words on the floating bar, then **End session**. Or press **End session** in the notification or in the app. |
| Stop the microphone but keep looking at the screen | When DroidDive is quiet, press **Mute** on the floating bar or in the app (or the notification's **Mute** action). Live mic audio stops being sent; screen frames continue. While DroidDive is speaking, the first tap interrupts playback instead of muting — tap again once it is quiet to mute. |
| Prevent certain screens from being seen | Apps with `FLAG_SECURE` (banking, password managers, DRM video) automatically appear black. Do not open other sensitive content while live. |
| Delete your API key from the phone | Settings → **Gemini listens and talks** → **Remove this key**, or for the task model Settings → **A second AI does whole tasks** → **They are paid for with** → **Remove the saved key**. |
| Revoke the key for all uses | Delete/regenerate it at <https://aistudio.google.com/apikey>. |
| Remove all local app data | Uninstall DroidDive or clear its storage in Android Settings → Apps → DroidDive. The old alpha.2 app (if kept installed) has separate storage; uninstall it separately to remove its data. |
| Check what is stored | App-private preferences contain only your settings, connection test results, your task model agreement and the encrypted key payloads (`v1:<iv>:<ciphertext>`). No media or transcript files are created. Debug builds also keep a local timing log of steps (tool names, times and outcomes; no screen text, typed text or keys). |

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
