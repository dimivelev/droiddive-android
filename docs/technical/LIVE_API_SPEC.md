# DroidDive — Gemini 4 Live API Spec (BidiGenerateContent, raw WebSocket)

Status: implementation-ready · Owner: PM-2 (Live API & Agent) · Verified: 2026-12-17 against ai.google.dev
Sources: [/docs/live](https://ai.google.dev/gemini-api/docs/live) · [/docs/models/gemini-4-live](https://ai.google.dev/gemini-api/docs/models/gemini-4-live) · [/docs/live-api/capabilities](https://ai.google.dev/gemini-api/docs/live-api/capabilities) · [/docs/live-api/tools](https://ai.google.dev/gemini-api/docs/live-api/tools) · [/docs/live-api/thinking](https://ai.google.dev/gemini-api/docs/live-api/thinking) · [/docs/live-api/session-management](https://ai.google.dev/gemini-api/docs/live-api/session-management) · [/docs/live-api/get-started-websocket](https://ai.google.dev/gemini-api/docs/live-api/get-started-websocket) · [/api/live](https://ai.google.dev/api/live) · [/api/generate-content](https://ai.google.dev/api/generate-content)

## 1. Endpoint, model, authentication

| Item | Value |
|---|---|
| WebSocket endpoint (API key) | `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=YOUR_API_KEY` |
| WebSocket endpoint (ephemeral token) | `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained?access_token={token}` |
| Model resource name | `models/gemini-4-live` (required exact format in `setup.model`) |
| Transport | `BidiGenerateContent` over WebSocket only for `gemini-4-live` (GA; Free and Paid tiers) |
| Audio in | Raw PCM, 16-bit little-endian, mono, 16 kHz → `Blob.mimeType: "audio/pcm;rate=16000"` |
| Audio out | Raw PCM, 16-bit little-endian, mono, 24 kHz → `mimeType: "audio/pcm;rate=24000"` |
| Video in | JPEG still frames ≤ 1 FPS → `Blob.mimeType: "image/jpeg"` |
| Response modality | `["AUDIO"]` only (native audio model; use `outputAudioTranscription` for text) |

- **Wire casing:** raw WebSocket JSON uses **lowerCamelCase protobuf field names** (`generationConfig`, `responseModalities`, `thinkingConfig`, `inputTranscription`, …). Python SDK examples use snake_case; do **not** copy snake_case onto the wire.
- **Key handling:** build the URL with the decrypted key only at connect time; never log the URL, query string, or headers. Official docs recommend ephemeral tokens for client-to-server apps; DroidDive MVP uses the user's own key directly per charter, so redaction is mandatory.
- **Enums on the wire:** send uppercase enum names (`AUDIO`, `MINIMAL`, `LOW`, `MEDIUM`, `HIGH`, `BLOCKING`, `NON_BLOCKING`, `IN_PROGRESS`, `IDLE`, `START_SENSITIVITY_HIGH`, …). Lowercase values in SDK snippets are converted by the SDK.
- **Connection sequence:** open WS → send **one** `setup` as the first message → wait for `{"setupComplete": {}}` → send input. Never send audio/video/text/toolResponse before `setupComplete`.

## 2. Setup message (`BidiGenerateContentSetup`)

Complete canonical setup for the DroidDive MVP (fast mode, transcriptions, resumption, compression, blocking phone tools):

```json
{
  "setup": {
    "model": "models/gemini-4-live",
    "generationConfig": {
      "responseModalities": ["AUDIO"],
      "speechConfig": {
        "voiceConfig": {
          "prebuiltVoiceConfig": { "voiceName": "Kore" }
        },
        "languageCode": "en-US"
      },
      "thinkingConfig": {
        "thinkingLevel": "MINIMAL"
      }
    },
    "systemInstruction": {
      "parts": [{ "text": "You are DroidDive, a phone-operating voice assistant." }]
    },
    "tools": [
      {
        "functionDeclarations": [
          {
            "name": "tap",
            "description": "Tap the screen at normalized coordinates (0-1000).",
            "behavior": "BLOCKING",
            "parameters": {
              "type": "OBJECT",
              "properties": {
                "x": { "type": "INTEGER", "minimum": 0, "maximum": 1000 },
                "y": { "type": "INTEGER", "minimum": 0, "maximum": 1000 }
              },
              "required": ["x", "y"]
            }
          }
        ]
      }
    ],
    "inputAudioTranscription": {},
    "outputAudioTranscription": {},
    "realtimeInputConfig": {
      "automaticActivityDetection": {
        "disabled": false,
        "startOfSpeechSensitivity": "START_SENSITIVITY_HIGH",
        "endOfSpeechSensitivity": "END_SENSITIVITY_HIGH",
        "prefixPaddingMs": 20,
        "silenceDurationMs": 500
      },
      "activityHandling": "START_OF_ACTIVITY_INTERRUPTS",
      "turnCoverage": "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO"
    },
    "proactivity": {
      "proactiveAudio": true,
      "proactiveVideo": false
    },
    "sessionResumption": {},
    "contextWindowCompression": {
      "slidingWindow": {}
    }
  }
}
```

Field notes (exact JSON names and placement):

| Field | Value / rules |
|---|---|
| `setup.model` | `"models/gemini-4-live"`. Must include `models/` prefix. |
| `setup.generationConfig.responseModalities` | `["AUDIO"]`. `gemini-4-live` supports only `AUDIO` response modality; text output is via `outputTranscription`. |
| `setup.generationConfig.speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName` | Prebuilt voice name, e.g. `"Kore"` or `"Puck"`. 2,000+ preset voices via `GET /v1beta/voices?type=prebuilt`; designed voices unsupported. Also accepts `speechConfig.voiceConfig.voice` (prebuilt name, replicated `voice_...`, or stateless `voicekey_...`). |
| `setup.generationConfig.speechConfig.languageCode` | Optional BCP-47 locale (e.g. `"en-US"`, `"en-GB"`, `"bg-BG"`). If omitted, prebuilt voices default to `en-US` conditioning. Default voice when omitted is `Zephyr`. |
| `setup.generationConfig.thinkingConfig.thinkingLevel` | Omit (or send `"MINIMAL"`) for fast default mode; `"LOW"`, `"MEDIUM"`, or `"HIGH"` for background reasoning. `thinkingBudget`, `"XHIGH"`, and `enableAffectiveDialog` are rejected/unsupported. `includeThoughts: true` is supported on `gemini-4-live` for thought summaries (thinking modes). **Lives inside `generationConfig` on the wire.** |
| `setup.systemInstruction` | `Content` object with text parts only: `{"parts":[{"text":"…"}]}`. Each part becomes a separate paragraph. |
| `setup.tools` | Array of `Tool` objects. Custom functions: `{"functionDeclarations":[FunctionDeclaration…]}`. Google Search: `{"googleSearch":{}}`. Both may coexist in the array. |
| `FunctionDeclaration.behavior` | `"BLOCKING"` (wait for `toolResponse` before continuing; allowed only in omitted/`MINIMAL` thinking) or `"NON_BLOCKING"` (default for `gemini-4-live`; required for `LOW`/`MEDIUM`/`HIGH`). |
| `FunctionDeclaration.parameters` | OpenAPI-subset `Schema` with **uppercase** types (`OBJECT`, `STRING`, `INTEGER`, `NUMBER`, `BOOLEAN`, `ARRAY`), `properties`, `required`, `enum`, `items`, `minimum`, `maximum`, `description`. Mutually exclusive with `parametersJsonSchema` (lowercase JSON Schema). Pick one per declaration. |
| `setup.inputAudioTranscription` | `{}` enables user transcriptions (`AudioTranscriptionConfig`; optional `languageCodes`, `customVocabulary`, etc.). **Top-level in setup**, not inside `generationConfig`. |
| `setup.outputAudioTranscription` | `{}` enables model transcriptions. **Top-level in setup**. |
| `setup.realtimeInputConfig.automaticActivityDetection` | Defaults: enabled; `disabled: false`. `prefixPaddingMs` (default look-back; 20 ms example), `silenceDurationMs` (server default ~800 ms; docs recommend 500–800 ms; avoid 100–200 ms because it fragments speech). `startOfSpeechSensitivity` / `endOfSpeechSensitivity`: `START_SENSITIVITY_HIGH|LOW`, `END_SENSITIVITY_HIGH|LOW`. |
| `setup.realtimeInputConfig.activityHandling` | `START_OF_ACTIVITY_INTERRUPTS` (default; barge-in) or `NO_INTERRUPTION`. |
| `setup.realtimeInputConfig.turnCoverage` | Default for `gemini-4-live`: `TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO`. Alternatives: `TURN_INCLUDES_ONLY_ACTIVITY`, `TURN_INCLUDES_ALL_INPUT`. |
| `setup.proactivity.proactiveAudio` | Permanently enabled on `gemini-4-live`; `proactiveAudio: false` returns an error. Omit or set `true`. |
| `setup.proactivity.proactiveVideo` | Off by default. Opt-in `true` requires `proactiveAudio: true` and default (or `TURN_INCLUDES_ALL_INPUT`) `turnCoverage`; triggers generation per received image and significantly increases token cost. MVP: `false`/omitted. |
| `setup.sessionResumption` | `{}` on first connect to receive `sessionResumptionUpdate`; on reconnect `{"handle":"<last newHandle>"}`. |
| `setup.contextWindowCompression.slidingWindow` | `{}` enables sliding-window compression to extend session lifetime; optional `targetTokens` (string) with `triggerTokens` (string, int64). |
| `setup.labels` | Optional Cloud labels map, e.g. `{"safety_identifier":"user_session_123"}`. |

### 2.1 Thinking mode matrix (`gemini-4-live`)

| Behavior | Omitted / `MINIMAL` (fast default) | `LOW` / `MEDIUM` / `HIGH` (background reasoning) |
|---|---|---|
| Latency | Lowest time-to-first-audio | Higher; model speaks intermediate updates/fillers while reasoning |
| Tool `behavior` | `BLOCKING` and `NON_BLOCKING` both allowed | **Only `NON_BLOCKING`**; `BLOCKING` declarations invalid/rejected |
| `FunctionResponse.scheduling` | Supported: `SILENT`, `WHEN_IDLE` (default), `INTERRUPT` | **Not supported** — omit `scheduling` (returns an error) |
| Turn completion | `turnComplete: true` closes the turn and returns to idle | `turnComplete: true` fires on **each spoken utterance**; track `interactionStatus` (`IN_PROGRESS` vs `IDLE`) and wait for `IDLE` for full completion |
| Thought summaries | N/A | Optional via `thinkingConfig.includeThoughts: true` |
| Recommended for DroidDive | **MVP default**: deterministic sequential UI actions via `BLOCKING` tools | Opt-in for complex multi-step planning; rewrite all tools to `NON_BLOCKING` and handle `interactionStatus` |

## 3. Client → server messages

All messages are JSON objects with exactly one top-level field (`setup`, `clientContent`, `realtimeInput`, `toolResponse`; optional mid-session `contextUpdate`).

### 3.1 Realtime audio (continuous microphone stream)

```json
{
  "realtimeInput": {
    "audio": {
      "data": "UklGRiQAAABXQVZF…",
      "mimeType": "audio/pcm;rate=16000"
    }
  }
}
```

Raw 16-bit LE mono PCM at 16 kHz, base64-encoded. Stream continuously after `setupComplete`; no per-message turn marker (automatic VAD segments speech).

### 3.2 Realtime video (screen frames)

```json
{
  "realtimeInput": {
    "video": {
      "data": "/9j/4AAQSkZJRgABAQ…",
      "mimeType": "image/jpeg"
    }
  }
}
```

JPEG bytes, base64-encoded; maximum **1 frame per second** overall. Send only while capture is active and the model needs visual context.

### 3.3 Realtime text and stream control

```json
{ "realtimeInput": { "text": "What is on my screen?" } }
```

```json
{ "realtimeInput": { "audioStreamEnd": true } }
```

- `realtimeInput.text` is a string; treated as a concurrent realtime stream (ordering relative to audio/video is not guaranteed).
- `audioStreamEnd: true` is sent only when automatic VAD is enabled and the mic stream pauses/mutes, to flush cached audio. It does **not** reset the 120 s inactivity timer.
- Manual VAD only (when `automaticActivityDetection.disabled: true`): wrap speech with `{"realtimeInput":{"activityStart":{}}}` and `{"realtimeInput":{"activityEnd":{}}}`. Requires client-side end-of-speech silence ≥ 500 ms; no pre-speech buffer is added by the server. Do not send these when automatic VAD is on.

### 3.4 Client content (explicit text turn / history)

```json
{
  "clientContent": {
    "turns": [
      { "role": "user", "parts": [{ "text": "Open Settings and check Wi-Fi" }] }
    ],
    "turnComplete": true
  }
}
```

- `turns` uses `Content {role, parts:[{text}]}` with explicit roles (`user` or `model` supported on `gemini-4-live`).
- `turnComplete: true` starts generation from accumulated content and **interrupts any current model generation**; `false` appends without triggering generation.
- Prefer `realtimeInput.text` for low-latency typed prompts; use `clientContent` when deterministic ordering or role-tagged history is needed. Mixing both has no ordering guarantee.

### 3.5 Tool response

```json
{
  "toolResponse": {
    "functionResponses": [
      {
        "id": "call_001",
        "name": "tap",
        "response": { "ok": true, "screen_changed": true }
      }
    ]
  }
}
```

Multi-call `toolCall` and its single matching `toolResponse` (illustrative `NON_BLOCKING` + `scheduling: "INTERRUPT"` — valid only in omitted/`MINIMAL` thinking; omit `scheduling` for MVP `BLOCKING` tools):

```json
{
  "toolCall": {
    "functionCalls": [
      { "id": "call_002", "name": "tap", "args": { "x": 500, "y": 900 } },
      { "id": "call_003", "name": "get_ui_tree", "args": { "max_nodes": 40 } }
    ]
  }
}
```

```json
{
  "toolResponse": {
    "functionResponses": [
      { "id": "call_002", "name": "tap", "response": { "ok": true, "screen_changed": true }, "scheduling": "INTERRUPT" },
      { "id": "call_003", "name": "get_ui_tree", "response": { "ok": true, "nodes": [] }, "scheduling": "INTERRUPT" }
    ]
  }
}
```

- `functionResponses[]` fields: `id` (must match `functionCall.id`), `name` (must match `functionCall.name`), `response` (JSON object; put result fields directly or under `result`; on failure include an `error` key), optional `scheduling` (`SILENT|WHEN_IDLE|INTERRUPT`; only for `NON_BLOCKING` calls in omitted/`MINIMAL` thinking; default `WHEN_IDLE`), optional `willContinue` (generator-style `NON_BLOCKING` continuation).
- **Send exactly one `toolResponse` message per `toolCall` message**, with one entry per `functionCall` in that message and matching `id`/`name`, exactly once. Never drop or duplicate an id.
- `response` is passed to the model verbatim; keep it small and structured (see `AGENT_PROMPT_AND_TOOLS.md`).

### 3.6 Mid-session context update (optional, not MVP)

Documented for `gemini-live-1` and `gemini-4-live` in the session-management guide (the older API-reference page says config is immutable — reconnect for config changes):

```json
{
  "contextUpdate": {
    "systemInstruction": { "parts": [{ "text": "Updated instruction." }] },
    "tools": {
      "tools": [
        { "functionDeclarations": [ { "name": "tap", "description": "Tap." } ] }
      ]
    }
  }
}
```

Only provided fields update; `tools.tools: []` clears tools. Do not rely on this for MVP; reconnect to change voice, thinking, transcription, or proactivity config.

## 4. Server → client messages

Every server message includes at most one union field (`setupComplete`, `serverContent`, `toolCall`, `toolCallCancellation`, `goAway`, `sessionResumptionUpdate`) plus optional top-level `usageMetadata`. A single message can carry multiple content parts; process all parts.

### 4.1 Setup acknowledgement

```json
{ "setupComplete": {} }
```

### 4.2 Audio, transcriptions, turn signals

```json
{
  "serverContent": {
    "modelTurn": {
      "parts": [
        {
          "inlineData": {
            "mimeType": "audio/pcm;rate=24000",
            "data": "…base64 PCM16LE 24 kHz…"
          }
        }
      ]
    }
  }
}
```

```json
{
  "serverContent": {
    "outputTranscription": { "text": "Sure, opening it now." }
  }
}
```

```json
{
  "serverContent": {
    "inputTranscription": { "text": "Open the clock app." }
  }
}
```

```json
{
  "serverContent": {
    "turnComplete": true,
    "interactionStatus": "IDLE"
  }
}
```

Relevant `serverContent` fields:

| Field | Meaning / client action |
|---|---|
| `modelTurn.parts[].inlineData` | Playable model audio (24 kHz PCM16LE base64, `mimeType: "audio/pcm;rate=24000"`). Iterate all parts; there may be multiple parts per message. |
| `inputTranscription.text` | User speech transcription; arrives independently with no ordering guarantee vs other events. Append chunks for captions; reset at turn boundary. |
| `interimInputTranscription.text` | Optional low-latency interim user transcription (frequent updates). |
| `outputTranscription.text` | Model speech transcription; streamed; last chunk arrives before `generationComplete` or `interrupted`, which precede `turnComplete`. |
| `generationComplete` | Model finished generating audio for this segment. Absent on interrupted turns. |
| `turnComplete` | Turn/utterance ended. In thinking modes fires per spoken utterance; pair with `interactionStatus`. |
| `interactionStatus` | `IN_PROGRESS` (still processing / background reasoning, expect more output) or `IDLE` (all work done; safe to mark session listening). Always sent alongside `turnComplete`. |
| `interrupted` | `true` when client input/barge-in interrupted model generation. Stop playback immediately, flush queued audio, drop late chunks for that turn. |
| `waitingForInput` | Model is waiting for more user input. Optional UI hint. |
| `groundingMetadata` | Present if Google Search grounding is enabled. |

### 4.3 Tool call and cancellation

```json
{
  "toolCall": {
    "functionCalls": [
      { "id": "call_001", "name": "tap", "args": { "x": 512, "y": 874 } }
    ]
  }
}
```

```json
{
  "toolCallCancellation": {
    "ids": ["call_001"]
  }
}
```

- `functionCalls[]`: `{id, name, args}`. Execute asynchronously in the app, then reply with `toolResponse`.
- `toolCallCancellation` is a **top-level** server message (not inside `serverContent`): abort pending work for those ids. Do not send `toolResponse` for cancelled ids; if a side effect already happened, report it to the user and only undo via safe/idempotent means (e.g. `clear_annotations`), never by blind re-execution.

### 4.4 Session lifecycle and metadata

```json
{ "sessionResumptionUpdate": { "newHandle": "…", "resumable": true } }
```

```json
{ "goAway": { "timeLeft": "50s" } }
```

```json
{ "usageMetadata": { "totalTokenCount": 1234 } }
```

```json
{ "voiceActivity": { "type": "ACTIVITY_END", "audioOffset": "3.2s" } }
```

- Persist `newHandle` only when `resumable: true` and `newHandle` is non-empty. Resumption is unavailable while the model is generating or executing function calls (`resumable: false`, empty handle); resuming in that state can lose data.
- On `goAway`, stop starting new work and reconnect/resume before `timeLeft` expires.
- `usageMetadata` is top-level and may accompany any server message.

## 5. Tool calling rules and gotchas

1. **Wait for `setupComplete`** before any input message, including audio chunks, video frames, text, or `toolResponse`.
2. **BLOCKING vs NON_BLOCKING by thinking level:** `BLOCKING` is valid only when `thinkingLevel` is omitted or `MINIMAL`. With `LOW`/`MEDIUM`/`HIGH`, every declaration must use `"behavior": "NON_BLOCKING"`; `BLOCKING` is rejected. Default for `gemini-4-live` when `behavior` is omitted is `NON_BLOCKING`.
3. **No scheduling in `LOW`/`MEDIUM`/`HIGH`:** omit `scheduling` from `FunctionResponse`; sending `SILENT`/`WHEN_IDLE`/`INTERRUPT` in thinking modes errors. In omitted/`MINIMAL`, `scheduling` is valid for `NON_BLOCKING` calls (`WHEN_IDLE` default; `INTERRUPT` wakes the model immediately).
4. **One `toolResponse` per `toolCall`:** include one `functionResponse` per `functionCall`, same `id` and `name`, once. Multiple calls in one `toolCall` are answered together in one `toolResponse`.
5. **No automatic tool execution on the server:** the Live API never executes functions; the client must always reply (unless cancelled) or the model waits/stalls.
6. **Tools while speaking:** `toolCall` can arrive with or between audio/transcript messages. Keep `AudioTrack` playback and tool execution independent; on `interrupted: true`, flush audio but only cancel tools on `toolCallCancellation`.
7. **Input transcription/transcript ordering:** input transcription is independent of model output; don't gate playback or state transitions on it.
8. **No pre-setup warm-up:** the 120 s inactivity clock starts at setup; do not open sockets before mic/screen permissions are ready.
9. **`modelTurn` parts can be batched:** one server event may contain several parts; iterate them all. Native audio output has no `TEXT` modality — read text from `outputTranscription`.
10. **`systemInstruction` is a `Content` object** (`{"parts":[{"text":…}]}`), not a bare string, on raw WebSocket JSON.
11. **No `thinkingBudget` / `XHIGH` / `enableAffectiveDialog`** on `gemini-4-live`; setting them causes setup rejection (close 1007 / 400).

## 6. Interruption, turn completion, and state machine

- **Fast mode (omitted/`MINIMAL`):** stream user audio → model audio/transcript → `turnComplete: true` → idle/listening. If user speaks during playback, server VAD interrupts: expect `serverContent.interrupted: true` → (stop/flush audio) → `turnComplete: true`. There is no `generationComplete` on interrupted turns.
- **Thinking modes (`LOW`/`MEDIUM`/`HIGH`):** the model may speak filler ("Checking now…"), then `turnComplete: true` with `interactionStatus: "IN_PROGRESS"` while background reasoning/tool work continues. `toolCall` arrives while the multi-step turn stays active. After `toolResponse`, final speech ends with `turnComplete: true` + `interactionStatus: "IDLE"`. **UI "idle/listening" requires `interactionStatus == "IDLE"`**; use `turnComplete` alone only in fast mode or as a fallback when `interactionStatus` is absent.
- **Tool cancellation:** `toolCallCancellation.ids` may arrive when a server turn is interrupted. Cancel matching jobs and remove them from the pending map.
- **Audio playback:** server generation is faster than real time; buffer and play 24 kHz PCM via `AudioTrack`. On `interrupted: true`, flush the AudioTrack and drop queued chunks until the next model turn; clear the output caption in progress. On `turnComplete`+`IDLE`, mark listening.
- **Client stop:** close socket with code `1000` (or `1000` after draining); stop AudioTrack, mic capture, and screen capture; there is no server-side "cancel turn" message other than closing/interrupting via input.

## 7. WebSocket close codes and errors

The Live API maps HTTP/gRPC errors to RFC 6455 close codes:

| Close code | Name | Mapped HTTP/gRPC | Common causes / client action |
|---|---|---|---|
| `1000` | Normal Closure | `200 OK`, `499 CANCELLED` | Normal client close or clean server finish. No retry unless user restarts. |
| `1006` | Abnormal Closure | Transport disconnect (no close frame) | Network drop, proxy timeout, abrupt TCP close. Reconnect with backoff and resume handle if available. |
| `1007` | Invalid Frame Payload Data | `400 INVALID_ARGUMENT`, `400 FAILED_PRECONDITION` | Malformed JSON, unsupported setup parameter (e.g. `BLOCKING` in thinking mode, bad voice/locale, `proactiveAudio: false`), wrong model name. Fix config; do not retry unchanged. |
| `1008` | Policy Violation | `401`, `403`, `404`, `409 ABORTED`, `409 ALREADY_EXISTS`, `412`, `501` | Invalid/expired key, unsupported model/region, duplicate session using the same resumption handle (`ALREADY_EXISTS`), unheeded `GoAway`, **120 s inactivity timeout** (`"Session closed due to client inactivity."`, `409 ABORTED`, no `GoAway`). Auth/config errors: stop and show error. Inactivity: reconnect only on new user input. Handle conflict: close old socket before resuming. |
| `1011` | Internal Error | `429 RESOURCE_EXHAUSTED`, `500 INTERNAL`, `503 UNAVAILABLE`, `504 DEADLINE_EXCEEDED` | Quota/rate limit, transient server error, max session duration, unheeded `GoAway`. Backoff + resume. |

**120-second client inactivity timeout:** no post-setup client messages (or active model output after client input) for 120 s → server closes with `1008` and no `GoAway`. WebSocket Ping/Pong frames do **not** reset the timer. Send `audioStreamEnd` does not reset it either. When muted/paused for long periods: close cleanly (`1000`) and reconnect when input resumes (or stream silence at normal audio token billing). Never pre-open an idle socket.

## 8. Reconnection, session resumption, and lifetime

- **Setup:** include `"sessionResumption": {}` on every new connection so the server emits `sessionResumptionUpdate`. Store the latest `newHandle` when `resumable: true`; on reconnect send `"sessionResumption": {"handle": "<latest>"}` with the rest of setup unchanged (model cannot change; config changes only via a fresh session).
- **Handle lifetime:** resumption handles are valid for 2 hours after the last session's termination on `gemini-4-live`. Duplicate use of the same handle on two live sockets → `1008` (`409 ALREADY_EXISTS`); ensure the old socket is closed before opening the resumed one.
- **`GoAway`:** server sends `{"goAway":{"timeLeft":"…"}}` before planned disconnects (approaching connection/session limit or maintenance). Open the replacement socket with the latest handle before expiry, then close the old socket `1000`. If `GoAway` is unheeded past its deadline on `gemini-4-live`, the server closes with `1011` (`504 DEADLINE_EXCEEDED`).
- **Without compression:** audio-only sessions are limited to 15 minutes; audio+video sessions to 2 minutes. With `contextWindowCompression.slidingWindow` sessions can be extended without a hard session-duration cutoff. A single WebSocket connection on `gemini-4-live` lasts ~60 minutes with `GoAway` around ~57 minutes (one API-reference page says ~10 minutes for "general conversational" sessions — treat `GoAway`/close codes as authoritative and always enable resumption).
- **Reconnect policy:** on `1006`/`1011` use exponential backoff with jitter (e.g. 1 s, 2 s, 4 s, 8 s, capped 30 s; cap attempts ~5) and resume with latest handle; on `1008` inspect close reason: auth/config → no retry; inactivity → wait for user input; `goAway` → reconnect immediately once. On `1007` fix setup payload first. Never auto-reconnect after explicit user Stop.
- **Context window:** 128k tokens effective for native-audio Live sessions (model page lists 131,072 input / 65,536 output token limits). Enable compression for long sessions; token usage arrives in `usageMetadata`.

## 9. Canonical message table

| Direction | Top-level key | Exact wire shape (key fields) | When / notes |
|---|---|---|---|
| C→S | `setup` | `{"setup":{"model":"models/gemini-4-live","generationConfig":{…},"systemInstruction":{"parts":[{"text":…}]},"tools":[…],"inputAudioTranscription":{},"outputAudioTranscription":{},"realtimeInputConfig":{…},"proactivity":{…},"sessionResumption":{…},"contextWindowCompression":{…}}}` | First and only first message; wait for `setupComplete` |
| C→S | `realtimeInput` | `{"realtimeInput":{"audio":{"data":"<b64>","mimeType":"audio/pcm;rate=16000"}}}` | Continuous mic PCM16LE 16 kHz mono |
| C→S | `realtimeInput` | `{"realtimeInput":{"video":{"data":"<b64>","mimeType":"image/jpeg"}}}` | JPEG frames ≤ 1 FPS |
| C→S | `realtimeInput` | `{"realtimeInput":{"text":"…"}}` | Typed/streamed text |
| C→S | `realtimeInput` | `{"realtimeInput":{"audioStreamEnd":true}}` | Mic muted/paused, auto-VAD only; does not reset inactivity |
| C→S | `realtimeInput` | `{"realtimeInput":{"activityStart":{}}}` / `{"realtimeInput":{"activityEnd":{}}}` | Only when `automaticActivityDetection.disabled: true` |
| C→S | `clientContent` | `{"clientContent":{"turns":[{"role":"user","parts":[{"text":"…"}]}],"turnComplete":true}}` | Explicit text turn/history; interrupts current generation |
| C→S | `toolResponse` | `{"toolResponse":{"functionResponses":[{"id":"…","name":"…","response":{…},"scheduling":"INTERRUPT"?}]}}` | One per `toolCall`; `scheduling` only for NON_BLOCKING in MINIMAL/omitted thinking |
| C→S | `contextUpdate` | `{"contextUpdate":{"systemInstruction":{…},"tools":{"tools":[…]}}}` | Optional mid-session update; not MVP |
| S→C | `setupComplete` | `{"setupComplete":{}}` | Setup accepted; start streaming input |
| S→C | `serverContent` | `{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"…"}}]}}}` | Model audio chunks (24 kHz PCM16LE base64) |
| S→C | `serverContent` | `{"serverContent":{"outputTranscription":{"text":"…"}}}` | Model transcript chunks |
| S→C | `serverContent` | `{"serverContent":{"inputTranscription":{"text":"…"}}}` | User transcript; `interimInputTranscription` optional |
| S→C | `serverContent` | `{"serverContent":{"interrupted":true}}` | Barge-in: flush audio queue immediately |
| S→C | `serverContent` | `{"serverContent":{"generationComplete":true}}` | Generation finished (absent if interrupted) |
| S→C | `serverContent` | `{"serverContent":{"turnComplete":true,"interactionStatus":"IDLE"\|"IN_PROGRESS"}}` | Wait for `IDLE` in thinking modes |
| S→C | `toolCall` | `{"toolCall":{"functionCalls":[{"id":"…","name":"…","args":{…}}]}}` | Execute client-side; answer with one `toolResponse` |
| S→C | `toolCallCancellation` | `{"toolCallCancellation":{"ids":["…"]}}` | Abort pending calls; no response for cancelled ids |
| S→C | `sessionResumptionUpdate` | `{"sessionResumptionUpdate":{"newHandle":"…","resumable":true\|false}}` | Store `newHandle` when resumable |
| S→C | `goAway` | `{"goAway":{"timeLeft":"50s"}}` | Reconnect/resume before deadline |
| S→C | `usageMetadata` | `{"usageMetadata":{"totalTokenCount":123}}` | May accompany any server message |
| S→C | `voiceActivity` | `{"voiceActivity":{"type":"ACTIVITY_START"\|"ACTIVITY_END","audioOffset":"…"}}` | Optional VAD signal |

## 10. Documentation discrepancies and gotchas found (2026-12-17)

1. **No `interruption` field:** only `serverContent.interrupted: true` exists in `BidiGenerateContent`. The charter's "or `interruption`" is not a wire field (that concept belongs to the separate Live Interactions API, which `gemini-4-live` does not use).
2. **Cancellation is top-level `toolCallCancellation.ids`:** the VAD prose on the capabilities page says the server sends a `BidiGenerateContentServerContent` message with canceled IDs, but the `BidiGenerateContentServerMessage` schema defines top-level `toolCallCancellation: {ids: string[]}`. Implement the schema, not the prose.
3. **`SessionResumptionUpdate` field is `newHandle`, not `token`:** `SessionResumptionConfig.handle` docs mention "SessionResumptionUpdate.token" values, but the actual property is `newHandle` (plus `resumable`).
4. **Thinking config placement and casing:** SDK snippets show top-level `thinkingConfig` and lowercase `'low'`; raw WebSocket JSON places it at `setup.generationConfig.thinkingConfig.thinkingLevel` with uppercase enum values (`MINIMAL|LOW|MEDIUM|HIGH`). `thinkingBudget` and `XHIGH` are not supported on `gemini-4-live`.
5. **Model recommendation:** current docs recommend `gemini-live-1` for new production voice agents and describe `gemini-4-live` as still GA for existing `BidiGenerateContent` integrations with no announced shutdown date. Charter mandates `gemini-4-live`; protocol above is current for it, but keep the model ID behind one config constant for a future migration.
6. **Session lifetime numbers differ by page:** session-management says ~60 min connection lifetime on `gemini-4-live` with `GoAway` ~57 min; the starting-a-live-session API page says ~10 min for general conversational sessions. Handle `GoAway` and close codes dynamically; do not hardcode a duration.
7. **Config updates:** one API-reference page says configuration cannot be updated while connected, while session-management documents `contextUpdate` for `systemInstruction`/`tools` on `gemini-4-live`. Treat `contextUpdate` as optional; reconnect for any other config change.
8. **`systemInstruction` type:** the API-reference example shows a string, but the schema requires `Content`; use `{"parts":[{"text":"…"}]}` as in the raw WebSocket guide.
9. **`proactiveAudio`:** permanently enabled on `gemini-4-live`; sending `false` errors. Only `proactiveVideo` is opt-in (and costly).
10. **Inactivity timer ignores Ping/Pong and `audioStreamEnd`:** real input or active model output is required; plan clean close/reconnect on pauses.
