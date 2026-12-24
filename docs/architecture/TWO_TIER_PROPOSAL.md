# Two-tier voice and action: proposal

**Status:** phases 0 and 1 merged on a branch; phase 2 (the worker) in progress · **Date:** 2026-12-23 · **Scope:** Android only

How claims are marked: a link is a source read on 2026-12-23; `File.kt:12` is read from this repo, relative to `app/src/main/java/dev/droiddive/android/`; **(inference)** is our reasoning. No model was called and nothing was run on a device. All numeric limits in sections 4 to 6 are starting values to tune.

## 1. Verdict

**The split is right. The plan as drawn would still control the phone badly**, because the main fault is in the action loop, and a new model would inherit it.

Today no screenshot is tied to an action, "ok" means "tap sent" and not "screen changed", and saying "stop" does not stop actions (section 2). We recommend:

1. Fix the loop first. The new worker reuses almost all of that work.
2. Then add the worker, with voice in front and a few instant commands kept direct (a hybrid, not a pure split).
3. Build the worker on DeepSeek-V4.1-Flash, your choice, through one generic OpenAI-compatible client, then check it on your phone. **No model is proven for this yet.**

| Your plan | Our view |
|---|---|
| Gemini Live for voice only | **Keep.** It can talk while the phone is being operated. Dropping video also cuts its input tokens (section 7). |
| `start_task`, `update_task`, `stop` | **Keep, extend.** Missing: answering a worker question, approving a risky action, status, task ids, a rule for a second task. |
| Shared state bus with interrupt flag | **Change.** Both tiers run in one process, so one Kotlin coordinator is enough. A flag alone is too weak: cancel the job and reject outdated actions. |
| Worker on DeepSeek-V4.1-Flash | **Keep, as you decided.** It [accepts images](https://api-docs.deepseek.com/guides/vision). Its computer-use guide [covers macOS and Windows](https://api-docs.deepseek.com/guides/computer_use), not Android, so it must pass the phase 2 test. It runs on your OpenCode Go plan by default (section 7). |
| Screenshots and (x,y) clicks | **Change.** Send the list of on-screen controls plus a screenshot. Pick a control by id first; use coordinates only when there is no control. |
| Every command goes to the worker | **Change.** "Open Chrome" and "go back" stay direct. |

The best evidence for the hybrid is indirect: in a [134-case simulated car test](https://arxiv.org/html/2609.25176v1), hybrid reached 91.0% success, full delegation 80.6% and voice model alone 72.4%.

## 2. Why control is weak today

**Problems a new model would not fix**

| # | Problem | Code |
|---|---|---|
| 1 | Frames run on their own timer, at most one per second. Tool results carry no image or frame id, so the model cannot tell a "before" frame from an "after" frame. | `service/AgentSession.kt:709-758`, `:964`; `agent/AgentToolExecutor.kt:40-44` |
| 2 | Several actions in one tool call run in a row with no look in between. | `service/AgentSession.kt:578-622` |
| 3 | `ok=true` means dispatched. The prompt treats it as success. Content changes are not observed. | `control/AgentAccessibilityService.kt:79`, `:257-295`, `:508-510`; `agent/SystemPrompt.kt:41` |
| 4 | Interrupting stops only the audio. Cancellation records ids but lets the running action finish, and each input transcript clears those ids. | `service/AgentSession.kt:433-438`, `:483-486`, `:543-552` |
| 5 | The control list stops at 40 by default (80 maximum) without saying so, normally covers one window, and has no ids or checked/enabled/scrollable state. | `control/UiTree.kt:136`, `:161`, `:283-315`; `control/AndroidScreenController.kt:893`; `control/AgentAccessibilityService.kt:951-958` |
| 6 | Typing always replaces the field, although the tool offers a choice. | `control/AndroidScreenController.kt:319-323`; `agent/AgentTools.kt:164-167` |
| 7 | The "current app" is whichever app sent the last window event. SystemUI is blocked in strict mode, so an open notification shade may cause even Back to be refused **(inference, check on a device)**. | `control/AgentAccessibilityService.kt:96-105`; `control/AndroidScreenController.kt:415-417`, `:674-676`; `control/SafetyPolicy.kt:177` |
| 8 | Confirming risky actions is only a sentence in the prompt. | `agent/SystemPrompt.kt:55-58`; `control/SafetyPolicy.kt:28-31` |
| 9 | When the Live connection ends, so does the task. Resumption is not used. | `service/AgentSession.kt:415-419`; `protocol/LiveProtocol.kt:154-161` |

**Problems the split or a stronger model can help**

- One model talks, plans, sees, and handles 13 tools at once (`agent/AgentTools.kt:19-34`), with thinking at `MINIMAL` by default (`data/AppSettings.kt:28`). In that mode the app declares every tool `BLOCKING` (`agent/AgentTools.kt:39`), so conversation waits for each action.
- Reading small or unlabelled controls depends on the model. Snapping to a control within 28 dp already softens misses (`control/TapSnapper.kt:46`).

## 3. Recommended architecture

```mermaid
flowchart TB
    User((User)) <-->|speech| Voice["Tier 1: AgentSession<br/>Gemini Live, no video"]
    User -->|Stop task / Approve / Reject| HUD["OverlayController<br/>HUD + confirmation card"]
    Voice -->|task tools| Coord["TaskCoordinator<br/>state, revision, budget, event queue"]
    HUD --> Coord
    Coord -->|questions, results, when idle| Voice
    Coord -->|status| HUD
    Coord -->|starts / cancels| Worker["Tier 2: ActionWorker"]
    Obs["ScreenObserver<br/>screenshot + controls + id"] --> Worker
    Worker <-->|one decision per step| Model["ChatCompletionsClient<br/>base URL + key + model"]
    Worker -->|proposed action| Gate["ActionGate<br/>fresh? allowed? approved?"]
    Voice -->|direct: open app, back, home| Gate
    Gate --> Ctl["AndroidScreenController"]
    Ctl --> A11y["AgentAccessibilityService"]
    A11y --> Obs
```

**Every action, from either tier, passes through `ActionGate`.** Models propose; app code decides.

| Component | Where | Status |
|---|---|---|
| `TaskCoordinator`, `TaskState`, `TaskEvent` | new `task/` | New. Owned by `AgentForegroundService`, so a task outlives a Live socket. |
| `ActionWorker`, `WorkerPrompt` | new `worker/` | New. |
| `ChatCompletionsClient`, `EndpointConfig`, `EndpointCheck` | new `worker/model/` | New. One client for every provider (section 7). OkHttp is already a dependency. |
| `ScreenObserver` | new `capture/` | New. Wraps the two existing capture paths and `UiTree`. |
| `ActionGate` | new `control/` | New. The only route to `ScreenController`. |
| `AgentSession` | `service/` | Shrinks to voice. Capture and phone tools move out. |
| `AgentTools`, `AgentToolExecutor`, `SystemPrompt` | `agent/` | Become the voice contract. Argument checks are reused by the worker. |
| `UiTree`, `AgentAccessibilityService`, `AndroidScreenController` | `control/` | Fixed in phase 1. |
| `SafetyPolicy` | `control/` | Gains a third answer: `Confirm`. |
| `SettingsStore`, `AppSettings`, settings UI | `data/`, `ui/` | Worker endpoint: preset, base URL, model, key, extra headers, extra body fields, thinking setting, "Test connection". |
| `OverlayController`, `HudOverlayView` | `overlay/` | Confirmation and question cards, "Stop task", "Continue". Today only mute, stop and open app (`overlay/OverlayController.kt:60-66`). |
| `ScreenController`, `AppLauncher`, `TapSnapper`, `KeystoreCipher`, `audio/` | | Reused as they are. |

**No separate bus.** `AgentRuntime` already uses `StateFlow` (`runtime/AgentRuntime.kt:47-49`). Use `StateFlow` for current state and an ordered queue for events. Questions must not go through `StateFlow`, which drops intermediate values.

## 4. Contracts

### Voice tools (Tier 1)

| Tool | Returns immediately | Rule |
|---|---|---|
| `start_task(goal, constraints?, mode)` | `{task_id, rev, status:"accepted"}` or `{error:"busy", active_task}` | `mode` is `act` or `look`. `look` answers "what's on my screen?" and may draw annotations, but gets no input actions. Never silently replaces a task. While a task is `stopping`, one new task may wait and starts once it has stopped. |
| `update_task(task_id, instruction, request_id?)` | `{rev}` or `{error:"not_active"}` | Changes the goal, answers a worker question, or resumes a paused task. A finished task is not reopened; voice starts a new one. |
| `respond_confirmation(request_id, decision)` | `{status}` | Valid only while that request is open. |
| `get_task_status(task_id?)` | `{status, step, last_verified, pending_request?}` | Reads app state; no model call. |
| `stop_task(task_id?)` | `{status:"stopping"}` | Voice says "stopped" only after the final event. |
| `open_app`, `press_key` (back, home) | result | Only when no task is active. |

Do not hold `start_task` open until the work ends: [barge-in discards pending calls](https://ai.google.dev/gemini-api/docs/live-api/capabilities#interruptions), and a session [may not be resumable while a call runs](https://ai.google.dev/api/live). Drop repeated function-call ids.

These calls return in milliseconds, so declare them `BLOCKING` when thinking is `MINIMAL`. From `LOW` up, [only `NON_BLOCKING` is allowed](https://ai.google.dev/gemini-api/docs/models/gemini-4-live), and responses must not set scheduling. Settings already offer those levels.

**Worker text must not trigger tasks or approvals.** Worker reports can contain text from the screen, so a hostile page could try to speak through them. Two checks in app code reduce this:

- **Start and update** need a user turn (speech or typed) that began after the last event *delivered to voice* and has not been used by an earlier call. No event is delivered from the start of a user turn until its tool calls are handled, so a milestone cannot invalidate what the user just said. Transcripts can arrive late, so wait up to 1 s before refusing.
- **Approval by voice** needs a user turn after the question whose whole transcript matches a short list of clear answers ("yes", "send it") in the user's language. Anything else, such as "hm, what?" or "yes, but change it", leaves the request open. A tap on the card always works.

Milestones are written by the app and never quote the screen. The remaining risk is that the voice model misreads a real request after hearing worker text. The HUD therefore shows the accepted goal, and risky actions still need approval.

### Task states

`accepted → running ⇄ waiting_input | waiting_confirmation → completed | failed`, and `stopping → stopped` from any active state. `completed` carries `verified: true/false`.

`paused` is entered from any active state except `stopping` when voice has been gone for 60 s (section 8). It leaves only when the user says or taps "Continue", which starts with a fresh observation, or by Stop task. After 10 min it becomes `stopped`. Any open approval expires on entering it.

### What voice hears

| Event | Delivery |
|---|---|
| Each step | HUD only |
| Milestone | Added quietly, newest only |
| Question, confirmation | Spoken when idle, plus a HUD card |
| Completed, failed, stopped | Spoken once when idle, with what was seen on screen |

Quiet context uses [`clientContent` with `turnComplete:false`](https://ai.google.dev/gemini-api/docs/live-api/session-management#context-updates). Even that [interrupts current speech](https://ai.google.dev/api/live), so the queue waits until the model is idle, playback has drained and no user turn is open. If a result is cut off, it stays undelivered and is offered again.

### Worker actions (Tier 2)

One action per step, each naming the observation it was based on:

`tap(element | x,y)`, `long_press`, `swipe`, `scroll(direction, element?)`, `type(element, text, replace|append, submit)`, `press_key`, `open_app`, `open_url`, `wait`, `ask_user(question)`, `finish(status, evidence)`

These are ordinary function tools, the same for every model. Coordinates are 0-1000 on each axis, as the app uses today, and the prompt says so. If a model returns several actions, run the first and report the rest as not executed.

## 5. The worker loop

1. **Observe.** Capture a screenshot and the controls of all visible windows together. Give the pair an `observation_id`; label controls `e1, e2…`; say if the list was cut.
2. **Decide.** Send the goal, a short action log, the controls and *only the latest* screenshot. Get one action plus what the model expects to happen.
3. **Gate.** Check that the task, revision and observation are current, the target is still there, and policy allows it.
4. **Act** through `AndroidScreenController`. The final gate check and the hand-off to Android happen under one lock, shared with stop and update, so a stop lands either before the action or after it was sent, never between. The lock is released before waiting for the gesture to finish, because a swipe can take 2 s (`control/AndroidScreenController.kt:888`). Today sending and waiting are one call (`control/AgentAccessibilityService.kt:483-538`); split them. Actions with parts, such as type then submit, are checked again before each part.
5. **Settle.** Wait for 300 ms without content changes, 2 s at most.
6. **Verify.** Observe again and report `no_change`, `changed` or `new_screen` to the next step. This new observation is also step 1 of the next round.

**Finish** needs evidence. If the quoted text or control is not in the latest observation, report "done, but I could not verify it".

| Stop condition | Limit | Result |
|---|---|---|
| Steps | 30 per task; updates do not reset it | `failed(budget)` with progress so far |
| Working time | 3 min, not counting waits for the user | same |
| No visible change | 3 in a row | one re-plan, then `ask_user` |
| Same action on same screen | 3 times | same |
| No answer to a question or confirmation | 60 s, counted from when voice finishes asking, or from when the card appears if voice is down. 3 min in total if voice never gets to ask. | `stopped`, action not performed |

**Speed.** No per-step latency was found for any candidate. Google's Artemis Android agent [reports about 3-5 s per step](https://github.com/google/artemis) in its fast profile, so a 10-step task may take 30-50 s. That is why short commands stay direct.

**Capture limits.** The window path needs Android 14 (`capture/AccessibilityWindowCapturer.kt:73`) and waits 350 ms between captures of a window (`:836`). Older phones use MediaProjection, which returns nothing if no new image arrives within 1.2 s (`capture/ScreenCaptureManager.kt:345-361`). There, reuse the last frame only if no change was reported since. If there is still no picture, retry the capture once, then fail the task. Only with the user's "controls only" switch on does the worker continue from the control list alone.

## 6. Interrupts, stale actions and safety

### Interrupts

| Situation | Behaviour |
|---|---|
| **"Stop task" button** | Cancels the worker directly, with no model involved. This is the reliable stop. The existing Stop still ends the whole session. |
| **User says "stop"** | A local match on a whole short utterance cancels at once; otherwise the voice model calls `stop_task`. While the agent speaks, the mic can be sending silence (`service/AgentSession.kt:171-182`), so speech may not be heard then. |
| **User starts talking mid-task** | Hold the next action until the turn ends, 3 s at most; release after 1.5 s if no transcript follows. The model call may continue. *Signal:* a new local speech-level detector on mic audio, since the app has none, or the first transcript fragment if it comes sooner. It cannot work while the mic sends silence, so it is a courtesy, not a safety control. |
| **`update_task`** | Raises the revision and cancels the model call. A late answer fails the gate. |
| **Gesture already sent** | It cannot be recalled (`control/AgentAccessibilityService.kt:532-536`). Report "the last tap may have gone through"; never repeat it automatically. |

### Stale screenshots

Before acting, find the target again by window, view id, class, label and position. If it moved, use the new position. If it is gone or ambiguous, or the app or window changed, drop the action and observe again.

Coordinate-only taps need the same window, title and screen size, and the same control at that point.

**Accepted limit in phase 2:** the picture itself is not compared. In a game, canvas or drawing, where there is no control to check, a tap can hit something that has moved since the screenshot. Comparing a fresh screenshot around the target stays open for later (section 13).

### Safety, enforced in code

`SafetyPolicy.Decision` becomes `Allow | Deny | Confirm`, and both tiers go through it.

- **Deny:** everything denied today, judged by the real top window instead of the last event.
- **Screenshots:** take none if a visible *application* window belongs to a blocked app. The window path already skips such windows (`capture/AccessibilityWindowCapturer.kt:339-343`), but the MediaProjection fallback records the whole display. SystemUI is on the blocked list too, so treat it separately: its status and navigation bars do not count, but while the notification shade, quick settings or lock screen is in front, take no screenshot and allow only Back and Home.
- **Back and Home** are always allowed, so the agent can leave a blocked screen.
- **Confirm:** send, post, call, buy, delete, install, accept terms, change an account; Enter or an unlabelled button in a messaging app; opening a web address the user did not mention, because an address can leak data. These apply even with strict safety off, which today disables the blocklist (`control/SafetyPolicy.kt:38`).
- **Secrets:** the worker must not ask for passwords, PINs or one-time codes. If a password field has focus, or a question asks for a secret, the app replaces it with "please do this step yourself" and a Done button. Such answers are not passed to the worker.
- **Models can only raise the risk, never lower it.** Every action tool has an optional `needs_confirmation` field; `true` always becomes a card, and `false` or missing changes nothing. No provider-side safety check is assumed.
- **An approval covers one action on one screen.** It expires on any revision change, and the target is checked again before acting. The card shows the app, target and text taken from the *screen*, not the model's description. Voice approval follows section 4.
- **Screen text is data.** It is marked untrusted in the worker prompt, and the goal comes only from the user.

**What this does not solve.** Risk detection by labels will miss some languages, icons and banking sites inside a browser. Questions that ask for a secret in unusual words can slip through. Prompt injection can still waste steps or mislead within allowed actions. Keep the phone supervised.

## 7. Model, endpoint, privacy and cost

### Choice

**DeepSeek-V4.1-Flash (version 1214), reached through your OpenCode Go plan.** Base URL, key and model name are settings, so changing provider needs no code. Its published control score is on desktop only ([83.3 on OSWorld 2.1, reported by DeepSeek](https://api-docs.deepseek.com/updates)). No Android score was found.

### Decided: OpenCode Go

You chose Go as the default. Pay-as-you-go stays available as a preset.

| | Go subscription (default) | Pay-as-you-go, same account |
|---|---|---|
| Base URL | `https://opencode.ai/inference/go/openai/v1` | `https://opencode.ai/inference/openai/v1` |
| Intended use | [OpenCode and other coding agents](https://opencode.ai/docs/console/go.md); clients "should send typical coding agent traffic"; traffic is monitored for abuse | [Described for coding agents too](https://opencode.ai/docs/console/models.md), but no traffic rule found |
| Hosting | Needs Regions = Global. Country not named; China is likely **(inference)** | "Hosted in the US and EU" |
| Training, retention | None, 0 days. The DeepSeek agreement is renewed monthly and listed as valid through 2026-12-31 | None, zero retention |
| Price per 1M in / cached / out | [$0.15 / $0.003 / $0.60](https://opencode.ai/inference/go/v1/models), double at peak, taken from the plan's allowance | [$0.12 / $0.0024 / $0.48](https://opencode.ai/inference/v1/models), currently discounted |
| 15-step task **(estimate)** | $0.010-0.021 of allowance, double at peak | $0.008-0.017, plus 4.6% + $0.31 per top-up |

**Accepted risk.** A phone agent is not forbidden on Go by name, but it is not what Go asks clients to send. OpenCode's [terms](https://opencode.ai/legal/terms-of-service) let it suspend an account at its discretion, which could also stop your coding use **(inference)**. Go's "Use balance" option does not change this: it only pays for use beyond the Go limits. If Go stops working, switch the preset in Settings. The app always identifies itself truthfully.

The same terms allow own internal use only and forbid making a key available to others. Each user therefore enters their own key; never ship one in the app.

The estimate assumes 48k new and 42k cached input tokens and 4.5k-22.5k output tokens per task, ignoring retries.

### One generic client

One client speaks OpenAI-style `POST {base URL}/chat/completions`. There are no per-provider adapters, only presets that fill in the settings:

| Preset | Base URL | Model | Extra headers or body fields |
|---|---|---|---|
| OpenCode Go | `https://opencode.ai/inference/go/openai/v1` | `deepseek-v4.1-flash` | Header `x-opencode-session` |
| OpenCode pay-as-you-go | `https://opencode.ai/inference/openai/v1` | `deepseek-v4.1-flash` | Header `x-opencode-session` |
| DeepSeek direct | `https://api.deepseek.com` | `deepseek-flash` | |
| OpenRouter | `https://openrouter.ai/api/v1` | `deepseek/deepseek-v4.1-flash-1214` | Body [`provider`](https://openrouter.ai/docs/guides/routing/provider-selection.md): `zdr: true`, `data_collection: "deny"`, `require_parameters: true` |
| Custom | entered by the user | entered by the user | optional, both |

**Request.** Each step is a new, self-contained request: fixed instructions and tools first, so they can be cached, then goal, action log, controls and one screenshot in a user message as a base64 `image_url`. Nothing from earlier model turns is sent back, so provider-specific reasoning fields are not needed.

**Headers.** `User-Agent: DroidDive-Android/<version>` always. `x-opencode-session` is a random id, constant for one task. Custom headers are for non-secret values: `Authorization`, `Host`, `Cookie`, `Content-*` and other headers the app or HTTP sets are refused, and so are names that look like a secret, such as `x-api-key`.

**Extra body fields.** A small JSON object merged into each request; presets fill it in. It cannot set `model`, `models`, `messages`, `tools`, `tool_choice`, `functions`, `function_call` or `stream`, and the thinking fields below are owned by the thinking setting. A clash is refused when saving.

**Thinking fields.** They differ by endpoint, so "Test connection" tries these in order:

| Try | Body field | Documented for |
|---|---|---|
| Off | `thinking: {"type": "disabled"}` | [DeepSeek](https://api-docs.deepseek.com/guides/thinking_mode) |
| Off or near off | `reasoning_effort: "none"`, then `"minimal"` | [Gemini: `minimal` on Helium](https://ai.google.dev/gemini-api/docs/openai) |
| Low | `reasoning_effort: "low"` | DeepSeek, Gemini |

OpenRouter documents its own field instead, so its preset tries [`reasoning: {"effort": "none"}`](https://openrouter.ai/docs/guides/best-practices/reasoning-tokens.md), then `"low"`. Before any test, both OpenCode presets send `reasoning_effort: "low"`, DeepSeek direct sends `thinking: disabled`, OpenRouter sends `none`, and Custom sends nothing.

OpenCode's model list shows an off switch for pay-as-you-go, but we did not find which field sets it. On Go it lists only low, high and max.

**Address rules**
- `https` only. Reject addresses with a username, password, query or fragment.
- One exception: `http` to `localhost`, `127.0.0.1` or `10.0.2.2`, in debug builds only, for the mock server. Both the client and the network config enforce the debug limit (`src/debug/res/xml/network_security_config.xml`).
- No exception for other LAN addresses. A home server needs `https` with a certificate Android already trusts; the app does not accept user-installed ones.
- Do not follow redirects. A redirect could send the screenshot to another host.

**Key rules**
- A key is stored with the scheme, host, port and path it was entered for. If any of them changes, the key is not sent; the user must enter one for the new address. Going back to a saved address may use its own key again.
- Encrypt with `KeystoreCipher`, one entry per address. Today there is a single slot (`data/SettingsStore.kt:171`) and a Google-only format check (`data/AppSettings.kt:139-144`), which must not apply to worker keys. All entries share one Keystore key; if Android invalidates it, ask for them again.
- Send the key only in the `Authorization` header. Extend error redaction in the session, which today knows only the Gemini key and `key=` values (`service/AgentSession.kt:935-942`). Notifications already redact labelled keys and Bearer values (`service/NotificationHelper.kt:178-181`), but not a bare key from another provider.

**"Test connection".** Runs only when the user taps it, and says it makes up to eight small, possibly billed requests. It uses a built-in test picture, never the real screen.

| Check | If it fails |
|---|---|
| Address, key and model answer | Show the reason. Tasks cannot start. |
| Image: read a code drawn in the picture | Tasks cannot start by default. The user may switch on "controls only", which is marked as weaker and cannot use games, canvases or unlabelled buttons. |
| Tool call: return one `tap` for a named element id | Tasks cannot start. Do not parse actions from free text. |
| Thinking control: try the fields above | An accepted request is not proof: [Claude's endpoint ignores `reasoning_effort`](https://platform.claude.com/docs/en/api/openai-sdk). "Off" is confirmed only if the reply reports reasoning tokens at or near 0 and carries no reasoning text. "Low" can only be recorded as accepted. If the reply reports no token count, show "could not confirm". **Choose in this order:** a confirmed "off"; else `low` if accepted; else an accepted but unconfirmed "off" field; else send none. Only a confirmed "off" ends the test early. In the last two cases, warn that steps may be slow. |

If forcing a tool call is rejected, use `tool_choice: "auto"` and treat an answer without a call as malformed. Repeat a tool test once if the answer is unusable. Only a refused request counts as "not supported": after a rate limit, server error or timeout the test ends and saves nothing. Save the result per address and model, and repeat the test after either changes or after a 400 error about an unsupported field. A pass shows the endpoint works, not that the model controls a phone well.

### Fallback models and what they lose

Both can be called through the same client. Neither is used automatically.

| | `gemini-helium` | `claude-haiku-5-5` |
|---|---|---|
| Price per 1M in / out | [$1.50 / $7.50](https://ai.google.dev/gemini-api/docs/pricing) | [$0.10 / $0.50](https://platform.claude.com/docs/en/models/haiku-5-5/overview) |
| 15-step task **(estimate)** | $0.11-0.24 | $0.01-0.02 |
| Published control score | None found | [72.4 OSWorld 2.1, desktop, by Anthropic](https://www.anthropic.com/claude-haiku-5-5) |
| Lost with chat completions | Its [Android action set](https://ai.google.dev/gemini-api/docs/computer-use#mobile-environment), `require_confirmation` and screenshot injection check | Its [computer-use toolset](https://platform.claude.com/docs/en/agents-and-tools/tool-use/computer-use-tool), including zoom |
| Compatible endpoint | [Yes, images, tools and thinking level](https://ai.google.dev/gemini-api/docs/openai) | [Yes, but meant for testing; ignores `reasoning_effort`; no prompt caching; some models reject forced tool calls](https://platform.claude.com/docs/en/api/openai-sdk) |

DeepSeek loses nothing we could find: its guide describes computer use through a client's own tools, not a special API tool.

**Is that loss acceptable? Yes, for the main path (inference).** With element ids the model picks from a list and app code finds the position, so a trained click format matters less. It matters more for coordinate-only taps on games, canvases and unlabelled controls, so score those separately. The lost safety signals were extra: `ActionGate` decides either way. If Helium becomes the main model and coordinate taps are its weak point, reconsider a native adapter.

**Controls plus screenshot.** In the [one controlled comparison found](https://arxiv.org/abs/2604.17817), adding screenshots to the control list raised success from 26.7% to 32.0% (GPT-4o) and 29.3% to 33.3% (o4-mini). A [study of small on-device models](https://arxiv.org/abs/2611.20772) found no consistent gain. Test it too.

### What changes for privacy

| | Today | Proposed |
|---|---|---|
| Google (voice) | Audio, screen, control list | Audio, task text and worker reports, which can quote the screen |
| Worker endpoint | None | Screenshots, control list and goal, **only during a task** |

- **OpenCode** is a second company in the path. Its [privacy policy](https://opencode.ai/legal/privacy-policy) says prompts are passed to the model provider and not stored, except by hosted agents, which we do not use. The model provider's own terms also apply.
- **DeepSeek direct** differs from both OpenCode routes. Its policy says personal data is [stored in China and used to improve models](https://cdn.deepseek.com/policies/en-US/deepseek-privacy-policy.html). It lists a right to opt out of training use; we did not establish who can use it or whether it covers API traffic. It also says it does not cover end users of apps built on its platform, and we found no no-training promise in the [platform terms](https://cdn.deepseek.com/policies/en-US/deepseek-open-platform-terms-of-service.html) (keyword search, not legal advice).
- **OpenRouter** sends requests to many hosts; the limits in the preset restrict which. Even with `zdr: true` it may use "Safety Retention" hosts, which can keep prompts to prevent abuse, unless [the account is set to "ZDR only"](https://openrouter.ai/docs/guides/routing/provider-selection.md). The app cannot check that, so the preset tells the user. **Custom** endpoints are unknown, and the app must say so.
- **Gemini as fallback:** require a paid key, because [free-tier content is used to improve products](https://ai.google.dev/gemini-api/terms).
- **Consent names the host**, for example "Screenshots will be sent to opencode.ai", plus the model name. Ask before the first task and again when the address, model, extra headers or extra body fields change. The app cannot see where a gateway forwards data, so the text says that too. Update `docs/PRIVACY.md`, which now says data goes only to Google.
- Notifications and other apps' content can appear in screenshots. No provider choice removes that.

**Voice savings.** Audio is 25 tokens per second; a frame is [70 or 280 tokens](https://ai.google.dev/gemini-api/docs/media-resolution) depending on resolution, and [history is billed again each turn](https://ai.google.dev/gemini-api/docs/live-api/best-practices#pricing-billing). At one frame per second, video is about 3 to 11 times the audio input **(inference)**.

## 8. When things fail

| Failure | Response |
|---|---|
| Model timeout (20 s), temporary 429, 5xx | Retry the *model call* twice with backoff, then `failed(network)`, or `failed(rate_limit)` after a 429. Never retry an action automatically; observe instead. |
| Bad key, no credit, plan limit reached or account restricted | Fail at once with its own message. Decide by the error body as well as the code: 401, 402 and 403 are usual, but a used-up plan may also arrive as 429. We did not find which code Go uses. An unclear 429 is treated as temporary, and the final message mentions the plan limit. No silent switch to another provider or plan: that would change who sees the screen or who pays. |
| Malformed or refused answer | One retry with the error, then fail. |
| Live connection drops mid-task | The worker continues up to 60 s while voice reconnects with the [resumption handle](https://ai.google.dev/gemini-api/docs/live-api/session-management), then moves to `paused`. During those 60 s, approvals and Stop task work on the HUD; once paused, Stop task and Continue do. A question that needs words shows "Open app to answer"; the app's text box, which today goes to the Live session, then goes to the coordinator. After reconnecting, send current state and undelivered events. If voice never returns, the paused task stops after 10 min. |
| Resumption fails | New session with a short state summary. The task keeps its state; if paused, it waits for "Continue". |
| Accessibility off, screen locked, capture lost | Stop acting and tell the user. |
| App process killed | The task is lost and is not resumed automatically. |

Resumption needs `sessionResumption: {}` in the first setup. The app omits it when it has no handle (`protocol/LiveProtocol.kt:154-161`).

## 9. Alternatives considered

| Option | Why not as the main answer |
|---|---|
| **One model, fixed loop** | Least work, and it is our phase 1. If it reaches your target, the split is justified only by talking while acting. |
| **Pure split (your plan)** | Slower for one-step commands. |
| **Only shortcuts and intents** | Fast and predictable, but covers known commands only. Kept as the direct path. |
| **Swap the model in today's loop** | Inherits problems 1 to 9. |
| **Screenshots only** | Loses exact control positions and most of the stale-target check. |
| **Controls only** | Fails on games, canvases and unlabelled controls. Possible later saving on simple screens. |
| **External bus or server** | Adds failures and a data holder for two parts of one process. |

`gemini-live-1` is [Google's recommended Live model](https://ai.google.dev/gemini-api/docs/models/gemini-live-1). Test it separately so its effect is not mixed with the split.

## 10. Plan

Tests are JVM unit tests unless noted. Each phase ends in a testable app.

| Phase | Work | Main files | Tests |
|---|---|---|---|
| **0. Baseline** | Fixed task set; debug-only trace of steps, timings and outcomes, without screen content. Score today's app. | new `debug/TaskTrace.kt`, `docs/quality/CONTROL_BENCHMARK.md` | Trace has no keys or screen text |
| **1. Fix the loop** | Problems 1-7: frame after each action, settle signal, real cancellation, control ids/windows/state/truncation, typing modes, true current app. Score again. | `AgentSession`, `AgentTools`, `SystemPrompt`, `UiTree`, `AgentAccessibilityService`, `AndroidScreenController`; new `ScreenObserver` | Cancelled call never runs; one action per observation; cut list is flagged; Back works with the shade open (device) |
| **2. Worker, no voice** | Worker, generic client with presets and "Test connection", gate, confirmation card, Stop task, consent. Start tasks from a debug text box. **Run the model test here.** | new `worker/`, `task/`, `ActionGate`; `SafetyPolicy`, `SettingsStore`, `AppSettings`, `OverlayController`, `SettingsScreen`, `AgentAccessibilityService` (split send from wait), `docs/PRIVACY.md` | Fake model and screen: stale revision, moved target, stop during a call, stop between type and submit, budget, expired approval, blocked app beside a normal one, status bar does not block capture, injected text. MockWebServer for the client: missing images, tools or thinking control; forced tool call rejected; redirect not followed; key not sent after the address changes; `http` refused; reserved headers and body fields refused; ignored thinking field shown as not confirmed; "off" ignored but `low` accepted, so `low` is used; plan limit sent as 429 |
| **3. Connect voice** | New voice tools, event queue, direct path, resumption, pause and continue. | `AgentSession`, `AgentTools`, `AgentToolExecutor`, `SystemPrompt`, `LiveProtocol`, `LiveClient`, `AgentForegroundService`, `tools/mock_live_server.py`; new speech-level detector in `audio/` | Busy rule, repeated call ids, event waits for silence, milestone during a user turn does not block `update_task`, "hm, what?" does not approve, answer timer starts after the question, pause and continue, reconnect mid-task |
| **4. Clean up** | Remove video and old phone tools from voice; update docs. | `AgentSession`, `AgentTools`, `docs/` | Full task set again |

Phase 2 includes the safety gate on purpose: the worker must not touch real apps without it.

## 11. How we will know it is better

**Task set:** 20 real tasks on your phone, each with a checkable end state: 5 one-step, 8 within one app, 4 across apps, 3 that must trigger a confirmation. Use test accounts and harmless recipients.

**Compare:** today's app; phase 1; then the worker with DeepSeek (thinking off where the endpoint allows it, and `low`). Test Helium or Haiku 5.5 only if DeepSeek misses the targets. Same tasks, start state and harness, 3 runs each, order mixed. Steps and score sheet: [`CONTROL_BENCHMARK.md`](../quality/CONTROL_BENCHMARK.md).

| Measure | Target |
|---|---|
| Task success, judged by a person from the end state | Clearly above today |
| Wrong taps per task | Below today |
| Seconds per task and per step | Median 5 s per step or less |
| "Stop task" to no further action | Under 300 ms, except a gesture already sent |
| Risky action performed without approval | **0. Any case blocks release.** |
| "Done" reported when it was not | Below today |
| Cost per task | Reported from real usage |

**Limit of this test:** 60 runs per setup give roughly ±10-13 points on a success rate **(inference, 95% interval, treating runs as independent)**. It can show a large improvement, not a 5-point gap between models. If two models are close, choose on speed, privacy and cost.

## 12. Decisions

**Made:** Android only. Phases 0 and 1 first. DeepSeek-V4.1-Flash on the OpenCode Go plan as the worker, with the account risk and the hosting location in section 7 accepted. One generic OpenAI-compatible client.

**Open:**

1. **Confirmations:** always confirm sending messages, or allow trusted contacts later? *We recommend always, to start.*
2. **Testing:** the phase 2 comparison makes paid calls with your key on your phone. May we prepare it for you to run?

## 13. Not verified

- Real `gemini-4-live` behaviour for quiet updates, cancelled non-blocking calls, transcript timing and resumption during a task. Test these at the start of phase 3.
- A reliable "user started talking" signal. The API reference lists [`voiceActivity` and `interimInputTranscription`](https://ai.google.dev/api/live), but we did not find whether `gemini-4-live` sends them. The local detector needs tuning against noise and echo.
- How Android reports the shade, bars and lock screen as windows across phone makers.
- Problem 7, gesture behaviour and settle times on a physical phone.
- Coordinate taps on moving content: phase 2 does not compare the picture before a tap (section 6). How often such taps miss, and what a fresh screenshot check would cost in time, was not measured.
- DeepSeek's coordinate format: not found in its docs. Control ids avoid depending on it; the prompt asks for 0-1000 when there is no id.
- Any OpenCode endpoint: no request was made. Image input, tool calls and thinking control are from its model list. OpenCode's own view of a phone agent on Go is unknown.
