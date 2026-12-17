# Audio & Echo Self-Interruption Fix — Design (alpha.2)

Status: implementation-ready · BF-ARCH-2 · 2026-12-17 · Sources: Live API, Android audio docs, repo.

## 1. Root causes

1. **Echo → VAD → `interrupted`.** No server-side AEC: speaker leak + VAD (`START_OF_ACTIVITY_INTERRUPTS`) is taken as barge-in, sends `interrupted: true`, `AgentSession` flushes mid-sentence. Lower sensitivity alone does not filter echo.
2. **Playback outlasting `turnComplete`.** Faster-than-real-time generation leaves seconds of 24 kHz PCM queued after `turnComplete`/`IDLE`. Releasing the mic re-exposes echo; next-turn audio can append behind stale audio.
3. **Missing AEC/mode.** No AEC/NS; `VOICE_COMMUNICATION` alone often needs `MODE_IN_COMMUNICATION`.
4. **Protocol/server gaps.** Interrupted turns send `interrupted > turnComplete` (no `generationComplete`); late chunks follow; `turnComplete` may be missing or `IN_PROGRESS` before output; early input can barge in; 10 s overflow drops oldest audio.

## 2. EchoGuard (`agent/EchoGuard.kt`, pure, Android-free)

Synchronized pure `agent/EchoGuard.kt`, no timers; injected `nowMs`, caller passes `hasPending`/`remainingMs`. Returns `GateDecision(state, sendSilence, dropServerAudio, agentAudioActive, flushBeforePlay)`. 100 ms session ticker calls `tick()` (mic callbacks stop when muted/stalled). Mic callback sends `ByteArray(3200)` (100 ms, 16 kHz mono PCM16 zeros) if `sendSilence`, else PCM. `interactionStatus=="IN_PROGRESS"` = active; `IDLE`/absent = idle.

| State | Behavior / transitions |
|---|---|
| `LISTENING` | Mic live, no drop. Accepted audio → `AGENT_AUDIO` (`turnComplete=false`, `lastServer=now`). Stray `interrupted`: stay, drop until `turnComplete`/1 s. |
| `AGENT_AUDIO` | Mic silent from first chunk before enqueueing. More audio updates `lastServer`, clears `turnComplete`; if prior `turnComplete=true` with audio pending, `flushBeforePlay=true`. `IN_PROGRESS`: stay (even drained). `IDLE`/absent: drained (`!hasPending && remainingMs<=0`) → `TAIL(now+450)`, else wait. `interrupted`: caller flushes → `TAIL(now+450)`, drop until `turnComplete`/1 s. Watchdogs: drained + no event 3 s → `TAIL`; `IN_PROGRESS` + no server activity 30 s → `TAIL` (`touch()` on toolCall/toolResponse). |
| `TAIL` | Mic silent 450 ms; begins only after **both** idle and drain. Expiry → `LISTENING`. Dropped audio ignored; other audio → `AGENT_AUDIO`. `IN_PROGRESS` → `AGENT_AUDIO`. |
| `MANUAL_INTERRUPT` | From `AGENT_AUDIO` only when audible (`hasPending || remainingMs>0`), unmuted: `audioOutput.interrupt()`, `manualTailUntil=now+250`, `agentAudioActive=false`; silence 250 ms, then **real mic** resumes so user speech triggers VAD. Drop audio until `turnComplete IDLE`, `interrupted`+1 s, or 3 s timeout; false immediately if already IDLE. →`LISTENING` when tail elapsed and drop false; accepted audio after drop cleared → `AGENT_AUDIO`. `IN_PROGRESS` keeps drop; second tap in tail = no-op. |

`stop()` clears timers/drop from every state. `agentAudioActive` drives interrupt UI/toggle, not `AgentPhase.SPEAKING` (flips early while audio drains).

**Silence, not `audioStreamEnd`.** Zero PCM keeps one VAD timeline, lets pre-gate speech decay via `silenceDurationMs`, avoids stream churn. `audioStreamEnd` means mic off, flushes cached audio, can prematurely finalize a user turn, and does **not** reset the 120 s inactivity timer. Real `realtimeInput.audio` messages (silence included) **do** reset it, keeping sessions alive gated/unmuted; mute still stops callbacks (1008 after 120 s, existing). Silence may bill input tokens but `TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO` excludes it from user context. Keep `audioStreamEnd` for mute only.

## 3. AudioOutput drain accounting

Under `lock`: `endDeadlineMs`, `queuedBytes`. `playPcm16` (running): `endDeadlineMs = max(now, endDeadlineMs) + ceil(bytes*1000/48000)` (48 B/ms; 4800 B = 100 ms). Overflow subtracts dropped duration (floor `now`). Reset deadline/queue on `start()`, `interrupt()`, `stop()`, worker `fail()`; generation guard prevents stale writes. `remainingPlaybackMs() = max(0, endDeadlineMs-now)`; `hasPendingAudio() = running && (queuedBytes>0 || remainingPlaybackMs()>0)`; both lock-protected. Do not use `isPlaying` (stays `PLAYING` across underruns).

Deadline estimation: route-independent, non-blocking, contract-compliant. `getPlaybackHeadPosition()` is unsigned 32-bit, resets on `flush()/stop()`, needs written-frame accounting, races with blocking writes; `getTimestamp()` is for infrequent polling, unavailable during warmup/route changes. Neither includes output latency; the 450 ms tail absorbs it (add margin only if device tests show early release).

## 4. Manual barge-in (`toggleMute`)

If `agentAudioActive && !muted`: under audio lock, `onManualInterrupt`, `audioOutput.interrupt()`, keep `muted=false`, no `audioStreamEnd`, phase `LIVE`, publish, return `false`. Dropped audio never reaches `playPcm16`/`SPEAKING`. Edge cases: already-IDLE buffered turn resolves after 250 ms; muted-while-speaking unmutes (second tap interrupts); tap in `TAIL`/`LISTENING` or thinking/tool gap toggles mute; `IN_PROGRESS` keeps dropping until `IDLE`/timeout.

## 5. VAD config (`LiveProtocol.buildSetup`)

```json
"realtimeInputConfig": {
  "automaticActivityDetection": {
    "disabled": false,
    "startOfSpeechSensitivity": "START_SENSITIVITY_LOW",
    "endOfSpeechSensitivity": "END_SENSITIVITY_LOW",
    "prefixPaddingMs": 80,
    "silenceDurationMs": 650
  },
  "activityHandling": "START_OF_ACTIVITY_INTERRUPTS",
  "turnCoverage": "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO"
}
```

Keys lowerCamel, enums uppercase. `LOW` suppresses residual echo/noise/background speech; tradeoff: missed soft/fast speech, partly offset by 80 ms look-back (0 clips onsets). `650` sits in the documented 500–800 ms band, tolerating pauses/backchannels with ~0.65 s end latency; lower fragments speech, higher feels sluggish. Keep `START_OF_ACTIVITY_INTERRUPTS` so genuine speech after the 250 ms tail barges in; `NO_INTERRUPTION` blocks voice barge-in and manual interrupt cannot cancel server generation, so only emergency fallback.

## 6. AEC/NS (best effort)

`AudioInput(..., context: Context? = null)`: in `start()` after chosen `AudioRecord` starts (prefer `VOICE_COMMUNICATION`), create `AcousticEchoCanceler`/`NoiseSuppressor` separately in `runCatching`, check `isAvailable()`/null, enable, retain fields, release before `AudioRecord.release()` on `stop()`, `fail()`, thread-start failure. Never block/fail mic start; `MODIFY_AUDIO_SETTINGS` declared. Effects are vendor-dependent, often ineffective without communication mode; gate is primary. Do **not** change `AudioManager` mode/speakerphone/device: `setMode` mutates platform routing/volume/telephony, needs mode ownership, conflicts with calls/apps, auto-resets on Android 12+; `setSpeakerphoneOn` is deprecated; output uses `USAGE_ASSISTANCE_ACCESSIBILITY`, risking AEC-reference/routing regressions.

## 7. Tests & device verification

**EchoGuardTest (fake clock):** initial LISTENING; first/more audio gated; early IDLE + 2 s pending stays silent, tail starts at drain and exits +450 ms; `IN_PROGRESS` never opens gate; 3 s missing-`turnComplete` watchdog; `interrupted` drops late chunks through `turnComplete`/1 s; TAIL audio → `AGENT_AUDIO`; new-turn audio sets `flushBeforePlay`; manual interrupt 250 ms tail opens mic while dropping, resolves on IDLE/already-IDLE/`interrupted`+1 s/3 s timeout; `IN_PROGRESS` keeps drop; second-tap/tail/listening no interrupt; `stop()` from all states; 3200 zero bytes. **AudioOutput:** tracker math (4800 B=100 ms, overlap, overflow subtraction, clamp, reset on interrupt/stop/fail, not-running false); VAD JSON tests. **Device:** loud speaker >10 s response finishes with zero `interrupted`; post-`turnComplete` audio completes, mic resumes only after drain+450 ms; HUD/Home tap stops instantly with no stale audio (even completed turns) and new command works; quiet tap toggles mute; cough/noise during speech doesn't interrupt; soft speech detected; long gated turn avoids 120 s close; AEC/no-AEC start cleanly; headset/call routes unchanged.

## 8. Contract flaws / clarifications for BUGFIX_SQUAD.md

- `toggleMute` “agent audio active” must use `guard.agentAudioActive`, not `AgentPhase.SPEAKING` (flips `LIVE` early while audio drains), or interrupt UI/tap breaks in buffered tail; publish speaking state from EchoGuard.
- Gate exit “drained + 450 ms tail + turn idle” ambiguous: TAIL starts when **both** idle and drained; add missing-`turnComplete` watchdog and `interrupted` transition.
- Contract omits `dropServerAudio`: handler plays chunks before checking `event.interrupted`; late chunks after `interrupted` must stay dropped until `turnComplete`/settle; manual drop must resolve for already-IDLE turns and time out.
- Timeouts need 100 ms ticker; define second-tap and muted-while-speaking behavior.
- AudioOutput: overflow deadline correction, writer-in-flight, `fail()` reset; avoid `isPlaying`; injectable clock/pure tracker.
- VAD: contract omits `activityHandling` (`LiveProtocolTest` expects `START_OF_ACTIVITY_INTERRUPTS`); `LiveProtocol.kt` sends only `disabled:false`; LIVE_API_SPEC shows HIGH/20/500—align.
