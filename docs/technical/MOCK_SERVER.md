# Skydive Android — Local Mock Gemini Live Server & Protocol Fixtures

Status: development/test tooling (W15) · Verified: 2026-12-17 · Protocol source:
[`LIVE_API_SPEC.md`](LIVE_API_SPEC.md)

Files described here:

| Path | Purpose |
|---|---|
| `tools/mock_live_server.py` | Standalone local WebSocket mock of Gemini Live `BidiGenerateContent` |
| `tools/test_mock_client.py` | Asyncio smoke client + self-contained `--all` scenario runner |
| `tools/fixtures/*.json` | Canonical lowerCamelCase Live API message fixtures (14 files, all valid JSON) |
| `app/src/test/java/dev/skydive/android/protocol/ProtocolFixtureTest.kt` | JUnit4 contract tests: fixtures ↔ `LiveProtocol` parser/builders |
| `docs/technical/MOCK_SERVER.md` | This document |

The mock is **not** shipped in the APK. It never contacts Google and needs no real API key.

---

## 1. Requirements and install

- Python 3.9+ (tested with CPython 3.12).
- [`websockets`](https://pypi.org/project/websockets/) **>= 12**:

```bash
python3 -m pip install websockets
# or inside a virtualenv:
python3 -m venv .venv && .venv/bin/pip install websockets
```

The server and smoke client handle both the modern asyncio API (`websockets.asyncio.*`,
websockets >= 13) and the websockets 12 legacy API. Verified locally with **websockets 17.4** and
**websockets 12.0**. In this sandbox a ready virtualenv can be created with `uv`:

```bash
uv venv /tmp/opencode/ws-venv
uv pip install --python /tmp/opencode/ws-venv/bin/python websockets
/tmp/opencode/ws-venv/bin/python tools/mock_live_server.py --scenario smoke
```

---

## 2. Running the mock server

```bash
python3 tools/mock_live_server.py --host 0.0.0.0 --port 8080 --scenario smoke
```

| Flag | Default | Notes |
|---|---|---|
| `--host` | `127.0.0.1` | Bind address. Use `0.0.0.0` for emulator/device access. |
| `--port` | `8080` | TCP port. `0` picks a free port (printed in the banner). |
| `--scenario` | `tool_call` | One of `tool_call`, `smoke`, `interrupt`, `error_auth`, `slow`. |
| `--quiet` | off | Suppresses JSON event logs (startup banner still prints). |

On startup it prints the ready URL, an Android-emulator URL, and one JSON `listening` line.
`Ctrl+C` or `SIGTERM` stops the server cleanly (closes active sockets, logs `shutdown`, exit 0).

### Endpoint and hosts

```
ws://<host>:<port>/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=<non-empty>
```

| Client location | Base URL |
|---|---|
| Desktop / JVM tests on the same machine | `ws://127.0.0.1:8080/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=test-api-key-not-real` |
| Android **emulator** reaching the host machine | `ws://10.0.2.2:8080/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=test-api-key-not-real` |
| Physical Android device on the same LAN | `ws://<host-lan-ip>:8080/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=test-api-key-not-real` (bind `0.0.0.0`; allow port in host firewall) |

Path/query rules:

- The path must match exactly
  `/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`.
- `key` must be present and non-blank. The **value is never logged or validated**; any
  placeholder works (for example `test-api-key-not-real`). Missing/blank `key` closes the
  WebSocket with **1008** `Invalid API key`; any other path closes with **1008** `Invalid path`.
- The mock speaks plain `ws://` only. Production `LiveClient` uses `wss://` with the official
  host and release network security config forbids cleartext, so pointing an Android build at
  this mock requires a debug/test-only host override (never ship that override or weaken the
  release allowlist). Use the official `LiveProtocol` message shapes in the app either way.

---

## 3. Wire behaviour (all scenarios)

### Handshake / setup validation

1. The first client frame must be a **text** JSON object with a `setup` object:
   `{"setup": {...}}`.
2. `setup.model` must equal `"models/gemini-4-live"`.
3. `setup.generationConfig.responseModalities` must be an array containing `"AUDIO"`.
4. Invalid setup closes with **1007** and a descriptive reason:
   - `Invalid setup: model must be models/gemini-4-live`
   - `Invalid setup: responseModalities must include AUDIO`
   - `First message must be setup`
   - `Invalid JSON in setup`
   - `Setup must be a JSON text message`
   - `Setup timeout` (15 s with no first frame)
5. Valid setup is summarised as one `setup` log line — `model`, `voice`, `thinkingLevel`,
   `toolCount` (+ `toolNames`), `hasSystemInstruction` — then the server replies
   `{"setupComplete":{}}` (except `error_auth`). The query-string key is never logged.

### Incoming messages after setup

| Client message | Mock behaviour |
|---|---|
| `realtimeInput.audio` (`Blob {data, mimeType}`) | Base64-decodes to count bytes; logs `audio` with `bytes`, `totalBytes`, `chunks`. Accumulates total/current-turn counters. When idle, the **first audio batch reaching >= 3 chunks** triggers a turn (one audio auto-trigger per connection, so continuous mic streaming does not loop responses). |
| `realtimeInput.text` (string) | Logged as `text`; treated as user prompt and starts a turn when idle. New text while a turn is active is logged and skipped (`turnSkipped`). A fresh turn is allowed after the previous turn completes. |
| `realtimeInput.video` (`Blob {data, mimeType}`) | Counts frames, decodes base64 for byte length, stores latest frame size (`latestVideoBytes`), logs `video` with `frames`, `frameBytes`, `latestVideoBytes`. Never triggers a turn by itself. |
| `realtimeInput.audioStreamEnd` | Logged (`audioStreamEnd`) with cumulative audio bytes; no reply and no trigger. |
| `toolResponse.functionResponses[]` | Logs `toolResponse` summary (`count`, `ids`, `names`, `ok`, `messages`, `entries`). In `tool_call`, once responses containing **both** `call_1` and `call_2` ids have been seen (in one message or across messages), the pending turn resumes. |
| `clientContent` with text parts | Text parts logged as `text` and treated as a user prompt like `realtimeInput.text`. |
| Unknown / binary / malformed frames | Not fatal: logged (`ignoredMessage`, `ignoredBinary`, `invalidJson`) and ignored. |

Turns are serialized: only one response turn is active at a time; while a turn is active,
additional triggers are logged as `turnSkipped` and do not interleave.

---

## 4. Scenarios

| Scenario | Trigger | Server behaviour |
|---|---|---|
| `tool_call` *(default)* | Text input, or first >= 3 audio chunks | Sends `serverContent` with `outputTranscription: "Let me highlight that for you."` and a 0.35 s 440 Hz 24 kHz PCM16LE `modelTurn.parts[].inlineData` (`audio/pcm;rate=24000`). ~50 ms later sends `toolCall.functionCalls` with two calls: `call_1` `draw_annotation` `{kind:"BOX",x:350,y:300,w:300,h:160,label:"Mock target"}` and `call_2` `get_ui_tree` `{max_elements:10}`. Waits up to **10 s** for a `toolResponse` containing both ids. On success logs `toolCallResult` (ids/names/ok/messages) and sends a final `serverContent` with `outputTranscription: "Done. The highlight is on your screen."`, another 0.35 s audio chunk, `turnComplete: true`, `interactionStatus: "IDLE"`. On timeout logs `toolCallTimeout` with expected/received ids and ends the turn. |
| `smoke` | Text input, or first >= 3 audio chunks | No tool call. Sends one `serverContent` with transcript `"This is the Skydive local mock server. I can see your screen."`, one 0.35 s audio chunk, `turnComplete: true`, `interactionStatus: "IDLE"`. |
| `interrupt` | Text input, or first >= 3 audio chunks | Streams two partial `serverContent` updates (~0.2 s apart): transcripts `"Let me show "` + `"you the screen..."` and 0.12 s audio chunks (440 Hz, then 660 Hz). Waits **0.4 s**, then sends `{"serverContent":{"interrupted":true,"turnComplete":true,"interactionStatus":"IDLE"}}` (barge-in test; no `generationComplete`). |
| `error_auth` | Valid `setup` received | Logs the setup summary, then closes **1008** with reason `"Invalid API key"` **without** sending `setupComplete`. |
| `slow` | Text input, or first >= 3 audio chunks | Streams 25 audio chunks of 0.08 s each **every 80 ms (~2 s total)**; the first carries `outputTranscription: "Here is a slower response."`. Then sends `serverContent` with `turnComplete: true`, `interactionStatus: "IDLE"`. Use for Testing `AudioTrack` pacing, cancellation and turn timing. |

Audio is synthesized deterministically with `math.sin` + `struct` as mono PCM16LE and base64
encoded. All server audio uses `mimeType: "audio/pcm;rate=24000"`.

---

## 5. JSON log lines

Every event is one compact JSON object on stdout (`ts` + `event` + fields). No API keys,
query strings, audio payloads or video bytes are logged.

| Event | Key fields |
|---|---|
| `listening` / `shutdown` | `host`, `port`, `scenario`, `path`, `wsApi` |
| `connection` / `reject` | `remote`, `path` (no query), `scenario`, `keyPresent`, reason |
| `setup` | `model`, `voice`, `thinkingLevel`, `toolCount`, `toolNames`, `hasSystemInstruction`, transcription booleans |
| `setupError` / `authError` | reason/fields, `code`, `reason` |
| `setupComplete` | `remote`, `scenario` |
| `audio` | `bytes`, `totalBytes`, `chunks`, `mimeType` |
| `video` | `frames`, `frameBytes`, `latestVideoBytes`, `mimeType` |
| `text` | `source` (`realtimeInput.text` or `clientContent`), `text`, `length` |
| `audioStreamEnd` | `value`, `audioBytes` |
| `toolResponse` | `count`, `ids`, `names`, `ok`, `messages`, `entries` |
| `turnStart` / `turnSkipped` / `turnError` / `turnAborted` | `turn`, `source`/`reason`, `scenario`, `prompt` |
| `serverContent` / `serverTurn` | `turn`, `transcript`, `audioChunks`, `turnComplete`, `interactionStatus`, `partial`/`interrupted` |
| `toolCallSent` / `toolCallResult` / `toolCallTimeout` | `turn`, `calls` or `status`/`ids`/`names`/`ok`/`messages` or `expectedIds`/`receivedIds`/`waitedSeconds` |
| `summary` | `audioBytes`, `audioChunks`, `videoFrames`, `latestVideoBytes`, `textInputs` (last 10), `textInputCount`, `toolResponses`, `toolResponseIds`, `turns`, `closeCode`, `closeReason` |

Example (trimmed from a local run):

```json
{"ts":"2026-12-17T03:33:02.278Z","event":"setup","model":"models/gemini-4-live","voice":"Kore","thinkingLevel":"HIGH","toolCount":2,"toolNames":["draw_annotation","get_ui_tree"],"hasSystemInstruction":true}
{"ts":"2026-12-17T03:33:02.279Z","event":"video","frames":1,"frameBytes":6,"latestVideoBytes":6,"mimeType":"image/jpeg"}
{"ts":"2026-12-17T03:33:02.279Z","event":"audio","bytes":320,"totalBytes":320,"chunks":1}
{"ts":"2026-12-17T03:33:02.444Z","event":"summary","audioBytes":960,"audioChunks":3,"videoFrames":2,"latestVideoBytes":6,"textInputs":[],"textInputCount":0,"toolResponses":1,"toolResponseIds":["extra_1"],"turns":1,"closeCode":1000,"closeReason":""}
```

---

## 6. Smoke client and verification

`tools/test_mock_client.py` loads fixtures from `tools/fixtures/` (`setup_request_minimal.json`,
`client_text.json`, `client_tool_response.json`) and asserts the scenario end-to-end.

Against an already-running server (the client `--scenario` must match the server's):

```bash
python3 tools/test_mock_client.py --host 127.0.0.1 --port 8080 --scenario tool_call
# other values: smoke | interrupt | error_auth | slow
```

Self-contained run — spawns a mock server per scenario on free ephemeral ports, verifies all
five scenarios, then checks handshake rejection (empty key -> 1008, wrong model -> 1007,
non-AUDIO modalities -> 1007). Prints one `PASS` line per check and `ALL PASS`:

```bash
python3 tools/test_mock_client.py --all
```

What each scenario check asserts:

- `tool_call`: setupComplete -> text -> serverContent transcript/audio -> `toolCall` with
  `call_1`/`call_2`, names and exact args -> sends `client_tool_response.json` -> final
  `turnComplete` with `interactionStatus == IDLE`, final transcript, audio before and after.
- `smoke`: setupComplete -> text -> transcript + non-empty audio -> `turnComplete` + `IDLE`,
  no `toolCall`.
- `interrupt`: partial transcript + audio arrive, then `interrupted: true` with
  `turnComplete: true` and `interactionStatus: IDLE`.
- `error_auth`: after setup, the socket closes with code `1008`, reason `Invalid API key`.
- `slow`: >= 20 paced chunks, non-empty audio, elapsed >= 1.5 s, transcript, final
  `turnComplete` + `IDLE`.
- `--all` negative checks: empty key -> 1008; wrong model -> 1007 reason contains `model`;
  `responseModalities: ["TEXT"]` -> 1007 reason contains `AUDIO`.

Additional checks:

```bash
# All fixtures parse as JSON
python3 -c "import glob,json; [json.load(open(p)) for p in glob.glob('tools/fixtures/*.json')]; print(len(glob.glob('tools/fixtures/*.json')), 'ok')"

# JVM contract tests (run by the build/QA owner; workers do not run Gradle)
./gradlew :app:testDebugUnitTest --tests "dev.skydive.android.protocol.ProtocolFixtureTest"
```

### Verified results (2026-12-17)

- `tools/test_mock_client.py --all` with websockets **17.4** (`/tmp/opencode/ws-venv`):
  `PASS tool_call`, `PASS smoke`, `PASS interrupt`, `PASS error_auth`, `PASS slow`,
  `PASS empty-key`, `PASS invalid-model`, `PASS missing-audio-modality`, `ALL PASS`.
- `tools/test_mock_client.py --all` with websockets **12.0** (`/tmp/opencode/ws12-venv`):
  same 8 PASS lines, `ALL PASS`.
- Manual CLI run (`--host 0.0.0.0 --port 8091 --scenario smoke`): sent high-thinking setup +
  2 video frames + 3 audio chunks + `audioStreamEnd`; audio-only trigger produced response;
  `toolResponse` logged; `SIGTERM` produced `shutdown` and exit code 0. Log contained
  `setup` (`toolCount:2`, `hasSystemInstruction:true`), `video` `frames:2`, `audio`
  `totalBytes:960`, `summary` with `closeCode:1000`.
- Tool-call timeout path: client sent setup + text, received `serverContent` and `toolCall`,
  sent no `toolResponse`; server logged `toolCallTimeout` with
  `expectedIds:["call_1","call_2"]`, `receivedIds:[]`, `waitedSeconds:10.0`.

---

## 7. Debugging by hand (wscat / websocat)

Start the mock with the scenario you want (e.g. `--scenario smoke` or `--scenario tool_call`),
then connect interactively. The `key` only needs to be non-empty:

```bash
# Node.js wscat
npx wscat -c 'ws://127.0.0.1:8080/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=test-api-key-not-real'

# websocat (https://github.com/vi/websocat)
websocat 'ws://127.0.0.1:8080/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=test-api-key-not-real'
```

From the repo root, print compact one-line payloads to paste:

```bash
jq -c . tools/fixtures/setup_request_minimal.json
jq -c . tools/fixtures/setup_request_high_thinking.json
jq -c . tools/fixtures/client_text.json
jq -c . tools/fixtures/client_tool_response.json
```

Suggested manual flow:

1. Start server `--scenario tool_call`.
2. Paste the `setup` line; expect `{"setupComplete":{}}`.
3. Paste `{"realtimeInput":{"text":"Highlight the mock target"}}`.
4. Expect `serverContent` (transcript + audio base64) and `toolCall` (two calls).
5. Paste `client_tool_response.json`; expect final `serverContent` with
   `turnComplete: true`, `interactionStatus: "IDLE"`.
6. Watch the server terminal for JSON `setup`, `text`, `toolResponse`, `toolCallResult` and
   `summary` lines. For `interrupt`, paste `client_text.json` and watch for partial chunks
   followed ~0.4 s later by `interrupted: true`. For `error_auth`, paste setup and observe
   close 1008 `Invalid API key`.

To test audio-only triggering manually, send three `realtimeInput.audio` messages (each
`{"realtimeInput":{"audio":{"data":"<base64 PCM16 16 kHz>","mimeType":"audio/pcm;rate=16000"}}}`)
without sending text; the first batch of >= 3 chunks starts one turn.

---

## 8. Canonical fixtures (`tools/fixtures/`)

All files are valid JSON using exact Live API **lowerCamelCase** field names (`models/gemini-4-live`,
`generationConfig`, `responseModalities`, `inputTranscription`, `newHandle`, …). No
`thinkingBudget`, `enableAffectiveDialog` or `scheduling` appears (the high-thinking setup uses
`NON_BLOCKING` tools and omits `scheduling`).

| File | Direction | Contents / key fields |
|---|---|---|
| `setup_request_minimal.json` | C→S | `setup`: `model: "models/gemini-4-live"`, `generationConfig.responseModalities: ["AUDIO"]`. |
| `setup_request_high_thinking.json` | C→S | Full canonical setup: `thinkingConfig {thinkingLevel:"HIGH", includeThoughts:true}`, Kore voice, `systemInstruction.parts[].text`, two `NON_BLOCKING` function declarations (`draw_annotation`, `get_ui_tree`) with uppercase-schema parameters, `inputAudioTranscription:{}`, `outputAudioTranscription:{}`, `realtimeInputConfig` (auto VAD sensitivities/prefix/silence, `START_OF_ACTIVITY_INTERRUPTS`, `TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO`), `proactivity {proactiveAudio:true, proactiveVideo:false}`, `sessionResumption:{}`, `contextWindowCompression.slidingWindow:{}`. |
| `server_setup_complete.json` | S→C | `{"setupComplete":{}}`. |
| `server_audio_transcript.json` | S→C | One combined `serverContent`: `modelTurn.parts[0].inlineData` (`audio/pcm;rate=24000`, 0.05 s 440 Hz tone = 2400 decoded bytes), `inputTranscription.text: "Open the clock app."`, `outputTranscription.text: "Sure, opening it now."`, `turnComplete:true`, `interactionStatus:"IDLE"`. |
| `server_interrupted.json` | S→C | `serverContent {interrupted:true, turnComplete:true, interactionStatus:"IDLE"}` (barge-in; no `generationComplete`). |
| `server_tool_call.json` | S→C | `toolCall.functionCalls`: `call_1` `draw_annotation` args `{kind:"BOX",x:350,y:300,w:300,h:160,label:"Mock target"}`, `call_2` `get_ui_tree` args `{max_elements:10}`. |
| `client_tool_response.json` | C→S | `toolResponse.functionResponses`: matching `call_1`/`draw_annotation` and `call_2`/`get_ui_tree` with `response.ok: true` and `message` fields (no `scheduling`). |
| `server_goaway.json` | S→C | `{"goAway":{"timeLeft":"50s"}}`. |
| `server_session_resumption.json` | S→C | `{"sessionResumptionUpdate":{"newHandle":"mock-handle-001","resumable":true}}`. |
| `server_usage.json` | S→C | `{"usageMetadata":{"totalTokenCount":1234}}`. |
| `client_audio.json` | C→S | `realtimeInput.audio`: base64 of 0.1 s PCM16LE 16 kHz 440 Hz tone (3200 bytes), `mimeType: "audio/pcm;rate=16000"`. |
| `client_video.json` | C→S | `realtimeInput.video`: base64 1×1 JPEG (magic `FF D8 FF`, 160 bytes), `mimeType: "image/jpeg"`. |
| `client_text.json` | C→S | `{"realtimeInput":{"text":"What is on my screen?"}}`. |
| `server_partial_noise.json` | S→C (edge) | Deliberately noisy but valid JSON: `serverContent` with a 2-byte partial audio chunk (`"AAA="`), a non-audio `image/png` inlineData part, a text part, empty `outputTranscription`, `interactionStatus:"IN_PROGRESS"`, plus unknown keys `unknownField` and `unknownTopLevel`. Contract: unknowns ignored, only decodable `audio/pcm` kept, text part surfaces as `modelText`, empty transcript becomes `null`, no crash. |

### Fixture ↔ `LiveProtocol` contract (W04)

`ProtocolFixtureTest.kt` is pure JVM JUnit4 (no Android APIs). It resolves the fixture directory
robustly by checking `File("tools/fixtures")`, `File("../tools/fixtures")` and
`File("../../tools/fixtures")` (Gradle `:app` tests run with the module dir as CWD), and uses
`Assume.assumeTrue(fixturesDir.isDirectory)` only to skip gracefully if fixtures are truly absent.

The tests pin W04's actual API from `protocol/LiveProtocol.kt` / `LiveMessages.kt`:

- `LiveProtocol.parseServerMessage(raw): List<ServerEvent>`:
  - `ServerEvent.SetupComplete` (object)
  - `ServerEvent.ServerContent(audioChunks: List<ByteArray>, inputTranscript: String?, outputTranscript: String?, turnComplete: Boolean, interrupted: Boolean, generationComplete: Boolean, interactionStatus: String?, modelText: String?)`
  - `ServerEvent.ToolCall(calls: List<ToolCallItem>)` with `ToolCallItem(id: String?, name: String, args: JsonObject)`
  - `ServerEvent.ToolCallCancellation(ids)`, `ServerEvent.GoAway(timeLeft)`,
    `ServerEvent.SessionResumptionUpdate(newHandle, resumable)`,
    `ServerEvent.UsageMetadata(totalPromptTokens, totalResponseTokens, totalTokenCount)`,
    `ServerEvent.Unknown(keys)`
- `LiveProtocol.buildSetup(settings, tools, systemPrompt, sessionResumptionHandle)`,
  `audioInputMessage(pcm)`, `videoInputMessage(jpeg)`, `textInputMessage(text)`,
  `audioStreamEndMessage()`, `toolResponseMessage(responses)`, `endpoint(apiKey, baseUrl)`.

Tests assert every server fixture's event type/fields, exact tool call ids/names/args, decoded
audio bytes, noise tolerance, canonical fixture shape (model, `AUDIO` modality, HIGH thinking,
NON_BLOCKING tools, no forbidden fields), and that client builders reproduce the client
fixtures exactly (`audio`, `video`, `text`, `toolResponse`, `audioStreamEnd`) and setup builder
fields for MINIMAL/default and HIGH/proactive/resumption configurations.

---

## 9. Limitations and caveats

- **Mock, not Gemini.** No real model reasoning, VAD, thinking modes, grounding, voice
  synthesis or network/TLS. Audio is a deterministic sine tone; transcripts are canned.
- **Plain `ws://` only.** No authentication, TLS, HTTP upgrade error simulation (401/403/429/500)
  or headers/`x-goog-api-key`. Any non-empty `key` is accepted (except `error_auth`, which
  closes 1008 after setup). Never use a real key with the mock.
- **No lifecycle edge cases.** The mock does not implement the 120 s inactivity timeout,
  `goAway`-before-disconnect negotiation, session resumption handle tracking, context-window
  compression, `toolCallCancellation` emission, or `voiceActivity` events. Those are covered by
  JSON fixtures and unit tests (`LiveProtocolTest`/`ProtocolFixtureTest`) rather than the mock.
- **Simplified turn triggering.** One turn at a time; the audio-only trigger is one-shot per
  connection after >= 3 chunks (roughly 0.3 s of typical 100 ms mic chunks) and does not wait
  for 1.5 s of speech or run real VAD. Text inputs start a new turn whenever idle. Setup is
  validated only for `model` and `AUDIO` response modality; tool declarations, thinking rules
  and forbidden fields are enforced by fixtures/unit tests, not rejected by the mock.
- **Tool args are illustrative.** The `draw_annotation` mock args use the fixture shape
  `{kind, x, y, w, h, label}` and `get_ui_tree` uses `{max_elements}` as specified for the mock
  and fixtures. `AGENT_PROMPT_AND_TOOLS.md` (W12) documents the executor schema as
  `{type, x, y, width, height, text}` / `{max_nodes, interactive_only}` — expect the real client
  tool executor to answer errors or normalisation for these mock calls unless/until the schemas
  are reconciled. Wire protocol fixtures remain canonical; only mock tool payloads should be
  adapted for on-device tool-executor demos.
- **Android host override.** `LiveClient` targets the official `wss://` endpoint; using this
  mock from an emulator/device requires a debug/test-only endpoint override. Do not add
  cleartext allowances or host overrides to release builds (see `docs/quality/QA_PLAN.md` §3.2
  and `docs/security/THREAT_MODEL.md`).
- **Tool timeout is fixed at 10 s** (`TOOL_CALL_RESPONSE_TIMEOUT_S` in
  `tools/mock_live_server.py`) and not configurable via CLI. On timeout the turn ends without
  a final follow-up audio/transcript; a later `toolResponse` is only logged.
