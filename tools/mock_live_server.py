#!/usr/bin/env python3
"""Standalone local mock of the Gemini Live BidiGenerateContent WebSocket API.

For DroidDive Android demos, protocol experiments and Python smoke tests. It
speaks just enough of the raw Live API (lowerCamelCase JSON over WebSocket) to
exercise the real client: setup validation, setupComplete, serverContent audio
(24 kHz PCM16LE base64), transcriptions, toolCall/toolResponse, interruption,
goAway-free idle sessions and auth/config close codes.

Optional behaviour, all off by default:

    --resume-reject [--resume-reject-code 1008]  refuse every reconnect that carries a handle
    --goaway-after S [--goaway-time-left 10s]    send goAway after S seconds, then close 1011
    --drop-after S                               abort the TCP connection after S seconds (no close frame)
    --context-no-answer                          clientContent with turnComplete:false is kept, not answered

A client that sends ``sessionResumption`` gets ``sessionResumptionUpdate`` messages
(newHandle after setupComplete and after each turn, resumable false while a turn runs).
A reconnect with a handle the server issued is accepted unless that handle is in use by a
live connection, which is refused with 1008.

Requires Python 3.9+ and the ``websockets`` package (>= 12):

    python3 -m pip install websockets
    # or inside a venv: /tmp/opencode/ws-venv/bin/pip install websockets

Run:

    python3 tools/mock_live_server.py --host 0.0.0.0 --port 8080 --scenario smoke

The client connects to:

    ws://<host>:<port>/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=<non-empty>

No real API key is needed or stored. The ``key`` query parameter only has to be
non-empty; its value is never logged. Invalid/missing key closes with 1008.

This script is a development/test tool only and is not shipped in the APK.
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import json
import math
import signal
import struct
import sys
import time
from datetime import datetime, timezone
from functools import lru_cache
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import parse_qs, urlsplit

try:
    from websockets.asyncio.server import serve as _ws_serve  # websockets >= 13 (new asyncio API)
    _WS_API = "asyncio"
except Exception:  # pragma: no cover - exercised on websockets 12
    try:
        from websockets.server import serve as _ws_serve  # websockets 12 legacy API
        _WS_API = "legacy"
    except Exception:  # pragma: no cover
        _ws_serve = None  # type: ignore[assignment]
        _WS_API = "missing"

try:
    from websockets.exceptions import ConnectionClosed
except Exception:  # pragma: no cover
    class ConnectionClosed(Exception):  # type: ignore[no-redef]
        """Fallback when websockets is missing (main() reports the real error)."""


WS_PATH = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
MODEL_ID = "models/gemini-4-live"
OUTPUT_RATE = 24000
INPUT_RATE = 16000
SCENARIOS = ("tool_call", "smoke", "interrupt", "error_auth", "slow")
DEFAULT_SCENARIO = "tool_call"
TOOL_CALL_RESPONSE_TIMEOUT_S = 10.0
# Fake key printed in the usage URL only. Never a real credential.
DEMO_KEY = "test-api-key-not-real"

_SCENARIO = DEFAULT_SCENARIO
_VERBOSE = True

# Optional behaviour (see the module docstring). Defaults keep the original behaviour.
_RESUME_REJECT = False
_RESUME_REJECT_CODE = 1008
_GOAWAY_AFTER_S = 0.0
_GOAWAY_TIME_LEFT = "10s"
_DROP_AFTER_S = 0.0
_CONTEXT_NO_ANSWER = False
_HANDLE_COUNTER = 0
# handle -> True while a live connection holds it.
_HANDLES: Dict[str, bool] = {}


# --------------------------------------------------------------------------- #
# Logging
# --------------------------------------------------------------------------- #


def _now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def log_event(event: str, **fields: Any) -> None:
    """Print one concise JSON log line. Never pass secrets (keys, URLs with key)."""
    if not _VERBOSE:
        return
    record: Dict[str, Any] = {"ts": _now_iso(), "event": event}
    record.update(fields)
    try:
        print(json.dumps(record, separators=(",", ":"), ensure_ascii=False, default=str), flush=True)
    except BrokenPipeError:  # pragma: no cover
        pass


# --------------------------------------------------------------------------- #
# Audio helpers
# --------------------------------------------------------------------------- #


@lru_cache(maxsize=64)
def tone_pcm_b64(
    duration_s: float,
    freq: float = 440.0,
    rate: int = OUTPUT_RATE,
    amplitude: float = 0.2,
) -> str:
    """Base64 of a mono PCM16LE sine tone (default 24 kHz model audio)."""
    samples = max(1, int(round(rate * duration_s)))
    buf = bytearray(2 * samples)
    scale = amplitude * 32767.0
    two_pi_f = 2.0 * math.pi * freq
    for i in range(samples):
        value = int(scale * math.sin(two_pi_f * i / rate))
        struct.pack_into("<h", buf, 2 * i, value)
    return base64.b64encode(bytes(buf)).decode("ascii")


def audio_part(duration_s: float = 0.35, freq: float = 440.0) -> Dict[str, Any]:
    """A modelTurn.parts[] entry carrying 24 kHz PCM16LE inlineData."""
    return {
        "inlineData": {
            "mimeType": f"audio/pcm;rate={OUTPUT_RATE}",
            "data": tone_pcm_b64(float(duration_s), float(freq)),
        }
    }


def server_content(
    *,
    parts: Optional[List[Dict[str, Any]]] = None,
    output_transcription: Optional[str] = None,
    input_transcription: Optional[str] = None,
    turn_complete: Optional[bool] = None,
    interaction_status: Optional[str] = None,
    interrupted: Optional[bool] = None,
) -> Dict[str, Any]:
    content: Dict[str, Any] = {}
    if parts:
        content["modelTurn"] = {"parts": parts}
    if output_transcription is not None:
        content["outputTranscription"] = {"text": output_transcription}
    if input_transcription is not None:
        content["inputTranscription"] = {"text": input_transcription}
    if interrupted is not None:
        content["interrupted"] = interrupted
    if turn_complete is not None:
        content["turnComplete"] = turn_complete
    if interaction_status is not None:
        content["interactionStatus"] = interaction_status
    return {"serverContent": content}


async def send_json(ws: Any, payload: Dict[str, Any]) -> None:
    await ws.send(json.dumps(payload, separators=(",", ":"), ensure_ascii=False))


async def safe_close(ws: Any, code: int, reason: str) -> None:
    try:
        await ws.close(code=code, reason=reason)
    except Exception:
        try:
            await ws.close()
        except Exception:
            pass


def seconds_of(time_left: str) -> float:
    try:
        return max(0.0, float(str(time_left).rstrip("s")))
    except ValueError:
        return 10.0


def issue_handle() -> str:
    global _HANDLE_COUNTER
    _HANDLE_COUNTER += 1
    handle = f"mock-handle-{_HANDLE_COUNTER}"
    _HANDLES[handle] = False
    return handle


async def send_resumption(session: "Session", **fields: Any) -> None:
    """Sends sessionResumptionUpdate, only for a client that asked for resumption."""
    if not session.resumption:
        return
    try:
        await send_json(session.ws, {"sessionResumptionUpdate": fields})
    except ConnectionClosed:
        return
    log_event("resumptionUpdate", remote=session.remote, **fields)


async def issue_new_handle(session: "Session") -> None:
    """Gives this connection a new handle and tells the client; the old one is released."""
    if session.owned_handle is not None:
        _HANDLES[session.owned_handle] = False
    handle = issue_handle()
    _HANDLES[handle] = True
    session.owned_handle = handle
    await send_resumption(session, newHandle=handle, resumable=True)


async def goaway_script(session: "Session") -> None:
    await asyncio.sleep(_GOAWAY_AFTER_S)
    try:
        await send_json(session.ws, {"goAway": {"timeLeft": _GOAWAY_TIME_LEFT}})
    except ConnectionClosed:
        return
    log_event("goAway", remote=session.remote, timeLeft=_GOAWAY_TIME_LEFT)
    await asyncio.sleep(seconds_of(_GOAWAY_TIME_LEFT))
    log_event("goAwayExpired", remote=session.remote)
    await safe_close(session.ws, 1011, "goAway time left elapsed")


async def drop_script(session: "Session") -> None:
    await asyncio.sleep(_DROP_AFTER_S)
    log_event("connectionDropped", remote=session.remote, afterSeconds=_DROP_AFTER_S)
    transport = getattr(session.ws, "transport", None)
    if transport is not None:
        transport.abort()  # no close frame, like a lost network
    else:  # pragma: no cover - websockets without a transport attribute
        await safe_close(session.ws, 1006, "dropped")


def decode_b64_len(data: Any) -> int:
    """Best-effort decoded byte length of a base64 blob."""
    if not isinstance(data, str) or not data:
        return 0
    try:
        return len(base64.b64decode(data, validate=False))
    except Exception:
        # Not valid base64 - approximate without raising.
        return max(0, (len(data) * 3) // 4)


def extract_path(ws: Any, args: Tuple[Any, ...]) -> str:
    """Return the request path (including query) across websockets APIs."""
    request = getattr(ws, "request", None)
    if request is not None:
        path = getattr(request, "path", None)
        if isinstance(path, str):
            return path
    if args and isinstance(args[0], str):
        return args[0]
    path = getattr(ws, "path", "")
    return path if isinstance(path, str) else ""


def remote_str(ws: Any) -> str:
    addr = getattr(ws, "remote_address", None)
    if isinstance(addr, (tuple, list)) and addr:
        return ":".join(str(part) for part in addr)
    return str(addr) if addr is not None else "unknown"


def close_code_reason(exc: BaseException) -> Tuple[Optional[int], str]:
    """Extract close code/reason from ConnectionClosed across websockets versions."""
    rcvd = getattr(exc, "rcvd", None)
    code = getattr(rcvd, "code", None)
    reason = getattr(rcvd, "reason", None)
    if code is None:
        code = getattr(exc, "code", None)
    if reason is None:
        reason = getattr(exc, "reason", "")
    return code, str(reason or "")


# --------------------------------------------------------------------------- #
# Session
# --------------------------------------------------------------------------- #


class Session:
    def __init__(self, ws: Any, scenario: str, remote: str) -> None:
        self.ws = ws
        self.scenario = scenario
        self.remote = remote
        self.turn_active = False
        self.turn_task: Optional[asyncio.Task[Any]] = None
        self.turn_number = 0
        self.audio_bytes_total = 0
        self.audio_chunks_total = 0
        self.audio_chunks_this_turn = 0
        self.audio_bytes_this_turn = 0
        self.audio_auto_triggered = False
        self.video_frames = 0
        self.latest_video_bytes = 0
        self.text_inputs: List[str] = []
        self.tool_responses: List[Dict[str, Any]] = []
        self.tool_response_ids: set[str] = set()
        self.tool_expected_ids: set[str] = set()
        self.tool_wait_event: asyncio.Event = asyncio.Event()
        self.resumption = False
        self.owned_handle: Optional[str] = None
        self.timers: List[asyncio.Task[Any]] = []

    async def cleanup(self) -> None:
        for timer in self.timers:
            timer.cancel()
        self.timers = []
        if self.owned_handle is not None:
            _HANDLES[self.owned_handle] = False
            self.owned_handle = None
        task = self.turn_task
        if task is not None and not task.done():
            task.cancel()
            try:
                await task
            except (asyncio.CancelledError, Exception):
                pass
        self.turn_active = False


async def perform_setup(session: Session) -> bool:
    """Read and validate the first ``setup`` message; send setupComplete."""
    ws = session.ws
    try:
        raw = await asyncio.wait_for(ws.recv(), timeout=15.0)
    except asyncio.TimeoutError:
        log_event("setupError", remote=session.remote, reason="timeout waiting for setup")
        await safe_close(ws, 1007, "Setup timeout")
        return False
    except ConnectionClosed as exc:
        code, reason = close_code_reason(exc)
        log_event("setupError", remote=session.remote, reason="closed before setup", code=code, closeReason=reason)
        return False

    if isinstance(raw, (bytes, bytearray)):
        log_event("setupError", remote=session.remote, reason="binary setup frame")
        await safe_close(ws, 1007, "Setup must be a JSON text message")
        return False

    try:
        message = json.loads(raw)
    except Exception as exc:
        log_event("setupError", remote=session.remote, reason="invalid JSON", error=str(exc))
        await safe_close(ws, 1007, "Invalid JSON in setup")
        return False

    setup = message.get("setup") if isinstance(message, dict) else None
    if not isinstance(setup, dict):
        log_event("setupError", remote=session.remote, reason="first message is not setup")
        await safe_close(ws, 1007, "First message must be setup")
        return False

    model = setup.get("model")
    if model != MODEL_ID:
        reason_text = "Invalid setup: model must be models/gemini-4-live"
        log_event("setupError", remote=session.remote, reason="invalid model", model=model)
        await safe_close(ws, 1007, reason_text)
        return False

    generation = setup.get("generationConfig")
    modalities = generation.get("responseModalities") if isinstance(generation, dict) else None
    if not isinstance(modalities, list) or "AUDIO" not in modalities:
        reason_text = "Invalid setup: responseModalities must include AUDIO"
        log_event(
            "setupError",
            remote=session.remote,
            reason="missing AUDIO response modality",
            responseModalities=modalities,
        )
        await safe_close(ws, 1007, reason_text)
        return False

    # Summarise setup without ever touching key material.
    voice: Optional[str] = None
    speech = generation.get("speechConfig") if isinstance(generation, dict) else None
    if isinstance(speech, dict):
        voice_config = speech.get("voiceConfig")
        if isinstance(voice_config, dict):
            prebuilt = voice_config.get("prebuiltVoiceConfig")
            if isinstance(prebuilt, dict):
                voice = prebuilt.get("voiceName")
            if not voice:
                voice = voice_config.get("voice")

    thinking_level = "default"
    if isinstance(generation, dict):
        thinking = generation.get("thinkingConfig")
        if isinstance(thinking, dict) and thinking.get("thinkingLevel"):
            thinking_level = thinking.get("thinkingLevel")

    tool_names: List[str] = []
    tools = setup.get("tools")
    if isinstance(tools, list):
        for tool in tools:
            if not isinstance(tool, dict):
                continue
            declarations = tool.get("functionDeclarations")
            if isinstance(declarations, list):
                for decl in declarations:
                    if isinstance(decl, dict) and isinstance(decl.get("name"), str):
                        tool_names.append(decl["name"])

    system_instruction = setup.get("systemInstruction")
    has_system_instruction = bool(
        isinstance(system_instruction, dict) and system_instruction.get("parts")
    )

    log_event(
        "setup",
        remote=session.remote,
        model=model,
        voice=voice or "default",
        thinkingLevel=thinking_level,
        toolCount=len(tool_names),
        toolNames=tool_names,
        hasSystemInstruction=has_system_instruction,
        inputTranscription=bool(setup.get("inputAudioTranscription") is not None),
        outputTranscription=bool(setup.get("outputAudioTranscription") is not None),
        scenario=session.scenario,
    )

    if session.scenario == "error_auth":
        log_event("authError", remote=session.remote, code=1008, reason="Invalid API key")
        await safe_close(ws, 1008, "Invalid API key")
        return False

    resumption = setup.get("sessionResumption")
    session.resumption = isinstance(resumption, dict)
    handle = resumption.get("handle") if session.resumption else None
    if handle is not None:
        if _RESUME_REJECT:
            reason_text = "Session handle rejected"
        elif handle not in _HANDLES:
            reason_text = "Unknown session handle"
        elif _HANDLES[handle]:
            reason_text = "Session handle already in use"
        else:
            reason_text = None
        if reason_text is not None:
            log_event("resumeRejected", remote=session.remote, code=_RESUME_REJECT_CODE if _RESUME_REJECT else 1008, reason=reason_text)
            code = _RESUME_REJECT_CODE if _RESUME_REJECT else 1008
            await safe_close(ws, code, reason_text)
            return False
        _HANDLES[handle] = True
        session.owned_handle = handle
        log_event("resumed", remote=session.remote, handle=handle)

    await send_json(ws, {"setupComplete": {}})
    log_event("setupComplete", remote=session.remote, scenario=session.scenario)
    if session.resumption:
        await issue_new_handle(session)
    if _GOAWAY_AFTER_S > 0:
        session.timers.append(asyncio.create_task(goaway_script(session)))
    if _DROP_AFTER_S > 0:
        session.timers.append(asyncio.create_task(drop_script(session)))
    return True


def start_turn_if_idle(session: Session, source: str, prompt: Optional[str] = None) -> None:
    if session.scenario == "error_auth":
        return
    if session.turn_active:
        log_event("turnSkipped", turn=session.turn_number, source=source, reason="turn_active")
        return
    session.turn_active = True
    session.turn_number += 1
    session.audio_chunks_this_turn = 0
    session.audio_bytes_this_turn = 0
    session.tool_response_ids = set()
    session.tool_expected_ids = set()
    session.tool_wait_event = asyncio.Event()
    turn_no = session.turn_number
    log_event(
        "turnStart",
        turn=turn_no,
        source=source,
        scenario=session.scenario,
        prompt=prompt if prompt is not None else None,
    )
    task = asyncio.create_task(run_turn(session, turn_no, source, prompt))
    session.turn_task = task

    def _done_callback(done: "asyncio.Task[Any]") -> None:
        if done.cancelled():
            return
        exc = done.exception()
        if exc is not None:
            log_event("turnError", turn=turn_no, error=repr(exc))

    task.add_done_callback(_done_callback)


async def run_turn(session: Session, turn_no: int, source: str, prompt: Optional[str]) -> None:
    completed = False
    try:
        await send_resumption(session, resumable=False)
        if session.scenario == "smoke":
            await turn_smoke(session, turn_no)
        elif session.scenario == "tool_call":
            await turn_tool_call(session, turn_no)
        elif session.scenario == "interrupt":
            await turn_interrupt(session, turn_no)
        elif session.scenario == "slow":
            await turn_slow(session, turn_no)
        else:
            log_event("turnSkipped", turn=turn_no, reason="scenario has no turn script", scenario=session.scenario)
        completed = True
    except ConnectionClosed:
        log_event("turnAborted", turn=turn_no, reason="connection closed")
    except asyncio.CancelledError:
        raise
    except Exception as exc:  # keep the server alive on unexpected errors
        log_event("turnError", turn=turn_no, error=repr(exc))
    finally:
        session.turn_active = False
    if completed and session.resumption:
        await issue_new_handle(session)


# --------------------------------------------------------------------------- #
# Scenario turn scripts
# --------------------------------------------------------------------------- #


async def turn_smoke(session: Session, turn_no: int) -> None:
    await asyncio.sleep(0.05)
    text = "This is the DroidDive local mock server. I can see your screen."
    await send_json(
        session.ws,
        server_content(
            parts=[audio_part(0.35, 440.0)],
            output_transcription=text,
            turn_complete=True,
            interaction_status="IDLE",
        ),
    )
    log_event(
        "serverTurn",
        turn=turn_no,
        scenario="smoke",
        transcript=text,
        audioChunks=1,
        turnComplete=True,
        interactionStatus="IDLE",
    )


async def turn_tool_call(session: Session, turn_no: int) -> None:
    ws = session.ws
    await asyncio.sleep(0.05)
    first_text = "Let me highlight that for you."
    await send_json(
        ws,
        server_content(
            parts=[audio_part(0.35, 440.0)],
            output_transcription=first_text,
        ),
    )
    log_event(
        "serverContent",
        turn=turn_no,
        scenario="tool_call",
        transcript=first_text,
        audioChunks=1,
        turnComplete=False,
    )

    await asyncio.sleep(0.05)
    calls = [
        {
            "id": "call_1",
            "name": "draw_annotation",
            "args": {
                "kind": "BOX",
                "x": 350,
                "y": 300,
                "w": 300,
                "h": 160,
                "label": "Mock target",
            },
        },
        {"id": "call_2", "name": "get_ui_tree", "args": {"max_elements": 10}},
    ]
    session.tool_response_ids = set()
    session.tool_expected_ids = {"call_1", "call_2"}
    wait_event = asyncio.Event()
    session.tool_wait_event = wait_event
    await send_json(ws, {"toolCall": {"functionCalls": calls}})
    log_event(
        "toolCallSent",
        turn=turn_no,
        calls=[{"id": c["id"], "name": c["name"]} for c in calls],
        count=len(calls),
    )

    try:
        await asyncio.wait_for(wait_event.wait(), timeout=TOOL_CALL_RESPONSE_TIMEOUT_S)
    except asyncio.TimeoutError:
        log_event(
            "toolCallTimeout",
            turn=turn_no,
            status="timeout",
            expectedIds=sorted(session.tool_expected_ids),
            receivedIds=sorted(session.tool_response_ids),
            waitedSeconds=TOOL_CALL_RESPONSE_TIMEOUT_S,
        )
        return
    except asyncio.CancelledError:
        raise

    matched = [r for r in session.tool_responses if r.get("id") in session.tool_expected_ids]
    log_event(
        "toolCallResult",
        turn=turn_no,
        status="ok",
        ids=[r.get("id") for r in matched],
        names=[r.get("name") for r in matched],
        ok=[r.get("ok") for r in matched],
        messages=[r.get("message") for r in matched],
    )

    final_text = "Done. The highlight is on your screen."
    await send_json(
        ws,
        server_content(
            parts=[audio_part(0.35, 440.0)],
            output_transcription=final_text,
            turn_complete=True,
            interaction_status="IDLE",
        ),
    )
    log_event(
        "serverTurn",
        turn=turn_no,
        scenario="tool_call",
        transcript=final_text,
        audioChunks=1,
        turnComplete=True,
        interactionStatus="IDLE",
    )


async def turn_interrupt(session: Session, turn_no: int) -> None:
    ws = session.ws
    await asyncio.sleep(0.05)
    await send_json(
        ws,
        server_content(
            parts=[audio_part(0.12, 440.0)],
            output_transcription="Let me show ",
        ),
    )
    log_event("serverContent", turn=turn_no, scenario="interrupt", transcript="Let me show ", audioChunks=1, partial=True)
    await asyncio.sleep(0.2)
    await send_json(
        ws,
        server_content(
            parts=[audio_part(0.12, 660.0)],
            output_transcription="you the screen...",
        ),
    )
    log_event("serverContent", turn=turn_no, scenario="interrupt", transcript="you the screen...", audioChunks=1, partial=True)
    await asyncio.sleep(0.4)
    await send_json(
        ws,
        {
            "serverContent": {
                "interrupted": True,
                "turnComplete": True,
                "interactionStatus": "IDLE",
            }
        },
    )
    log_event(
        "serverTurn",
        turn=turn_no,
        scenario="interrupt",
        interrupted=True,
        turnComplete=True,
        interactionStatus="IDLE",
    )


async def turn_slow(session: Session, turn_no: int) -> None:
    ws = session.ws
    chunk_duration = 0.08
    chunk_count = 25  # 25 * 80 ms == ~2.0 s of paced audio
    interval = 0.08
    started = time.monotonic()
    for index in range(chunk_count):
        payload = server_content(
            parts=[audio_part(chunk_duration, 440.0 if index % 2 == 0 else 550.2)],
            output_transcription="Here is a slower response." if index == 0 else None,
        )
        await send_json(ws, payload)
        await asyncio.sleep(interval)
    await send_json(
        ws,
        server_content(turn_complete=True, interaction_status="IDLE"),
    )
    elapsed = round(time.monotonic() - started, 3)
    log_event(
        "serverTurn",
        turn=turn_no,
        scenario="slow",
        transcript="Here is a slower response.",
        audioChunks=chunk_count,
        turnComplete=True,
        interactionStatus="IDLE",
        elapsedSeconds=elapsed,
    )


# --------------------------------------------------------------------------- #
# Incoming message handling
# --------------------------------------------------------------------------- #


async def handle_client_message(session: Session, message: Dict[str, Any]) -> None:
    if "realtimeInput" in message and isinstance(message["realtimeInput"], dict):
        handle_realtime_input(session, message["realtimeInput"])
        return

    if "clientContent" in message and isinstance(message["clientContent"], dict):
        content = message["clientContent"]
        texts: List[str] = []
        turns = content.get("turns")
        if isinstance(turns, list):
            for turn in turns:
                if not isinstance(turn, dict):
                    continue
                parts = turn.get("parts")
                if isinstance(parts, list):
                    for part in parts:
                        if isinstance(part, dict) and isinstance(part.get("text"), str):
                            texts.append(part["text"])
        prompt = " ".join(texts)
        session.text_inputs.append(prompt)
        log_event("text", source="clientContent", text=prompt, length=len(prompt))
        if _CONTEXT_NO_ANSWER and content.get("turnComplete") is False:
            log_event("contextAccepted", remote=session.remote, length=len(prompt))
            return
        if prompt:
            start_turn_if_idle(session, "text", prompt)
        return

    if "toolResponse" in message:
        handle_tool_response(session, message["toolResponse"])
        return

    if "setup" in message:
        log_event("ignoredMessage", reason="duplicate setup", keys=list(message.keys()))
        return

    log_event("ignoredMessage", keys=list(message.keys()))


def handle_realtime_input(session: Session, realtime: Dict[str, Any]) -> None:
    if "audio" in realtime:
        blob = realtime.get("audio") if isinstance(realtime.get("audio"), dict) else {}
        data = blob.get("data")
        byte_count = decode_b64_len(data)
        session.audio_bytes_total += byte_count
        session.audio_chunks_total += 1
        session.audio_chunks_this_turn += 1
        session.audio_bytes_this_turn += byte_count
        log_event(
            "audio",
            bytes=byte_count,
            totalBytes=session.audio_bytes_total,
            chunks=session.audio_chunks_total,
            mimeType=blob.get("mimeType"),
        )
        # Audio-only demo trigger: first batch after >= 3 chunks, once per connection.
        if (
            not session.turn_active
            and not session.audio_auto_triggered
            and session.audio_chunks_this_turn >= 3
            and session.audio_bytes_total > 0
        ):
            session.audio_auto_triggered = True
            start_turn_if_idle(session, "audio")

    if "video" in realtime:
        blob = realtime.get("video") if isinstance(realtime.get("video"), dict) else {}
        data = blob.get("data")
        byte_count = decode_b64_len(data)
        session.video_frames += 1
        session.latest_video_bytes = byte_count
        log_event(
            "video",
            frames=session.video_frames,
            frameBytes=byte_count,
            latestVideoBytes=session.latest_video_bytes,
            mimeType=blob.get("mimeType"),
        )

    if "text" in realtime:
        text = realtime.get("text")
        prompt = text if isinstance(text, str) else ""
        session.text_inputs.append(prompt)
        log_event("text", source="realtimeInput.text", text=prompt, length=len(prompt))
        start_turn_if_idle(session, "text", prompt)

    if "audioStreamEnd" in realtime:
        log_event("audioStreamEnd", value=realtime.get("audioStreamEnd"), audioBytes=session.audio_bytes_total)

    if "activityStart" in realtime:
        log_event("activityStart")
    if "activityEnd" in realtime:
        log_event("activityEnd")


def handle_tool_response(session: Session, tool_response: Any) -> None:
    content = tool_response if isinstance(tool_response, dict) else {}
    responses = content.get("functionResponses")
    if not isinstance(responses, list):
        responses = []
    summary: List[Dict[str, Any]] = []
    ids: List[str] = []
    names: List[str] = []
    for item in responses:
        if not isinstance(item, dict):
            continue
        response_body = item.get("response")
        ok: Optional[bool] = None
        message_text: Optional[str] = None
        if isinstance(response_body, dict):
            if isinstance(response_body.get("ok"), bool):
                ok = response_body["ok"]
            if isinstance(response_body.get("message"), str):
                message_text = response_body["message"]
        entry = {
            "id": item.get("id"),
            "name": item.get("name"),
            "ok": ok,
            "message": message_text,
        }
        summary.append(entry)
        session.tool_responses.append(entry)
        if isinstance(item.get("id"), str):
            ids.append(item["id"])
            session.tool_response_ids.add(item["id"])
        if isinstance(item.get("name"), str):
            names.append(item["name"])

    log_event(
        "toolResponse",
        count=len(summary),
        ids=ids,
        names=names,
        ok=[entry["ok"] for entry in summary],
        messages=[entry["message"] for entry in summary],
        entries=summary,
    )

    if (
        session.tool_expected_ids
        and session.tool_expected_ids.issubset(session.tool_response_ids)
        and session.scenario == "tool_call"
    ):
        session.tool_wait_event.set()


async def receive_loop(session: Session) -> None:
    ws = session.ws
    close_code: Optional[int] = None
    close_reason = ""
    try:
        while True:
            try:
                raw = await ws.recv()
            except ConnectionClosed as exc:
                close_code, close_reason = close_code_reason(exc)
                break

            if isinstance(raw, (bytes, bytearray)):
                log_event("ignoredBinary", bytes=len(raw))
                continue

            try:
                message = json.loads(raw)
            except Exception:
                log_event("invalidJson", bytes=len(raw))
                continue

            if not isinstance(message, dict):
                log_event("ignoredMessage", reason="not a JSON object")
                continue

            await handle_client_message(session, message)
    finally:
        await session.cleanup()
        log_event(
            "summary",
            remote=session.remote,
            scenario=session.scenario,
            audioBytes=session.audio_bytes_total,
            audioChunks=session.audio_chunks_total,
            videoFrames=session.video_frames,
            latestVideoBytes=session.latest_video_bytes,
            textInputs=session.text_inputs[-10:],
            textInputCount=len(session.text_inputs),
            toolResponses=len(session.tool_responses),
            toolResponseIds=sorted(session.tool_response_ids),
            turns=session.turn_number,
            closeCode=close_code,
            closeReason=close_reason,
        )


# --------------------------------------------------------------------------- #
# Connection handler and server entry point
# --------------------------------------------------------------------------- #


async def connection_handler(ws: Any, *args: Any) -> None:
    scenario = _SCENARIO
    full_path = extract_path(ws, args)
    parsed = urlsplit(full_path or "")
    query = parse_qs(parsed.query, keep_blank_values=True)
    key_values = query.get("key", [])
    key_present = bool(key_values and key_values[0].strip())
    remote = remote_str(ws)

    # Log path only (never the query string, which carries the key).
    log_event(
        "connection",
        remote=remote,
        path=parsed.path,
        scenario=scenario,
        keyPresent=key_present,
        wsApi=_WS_API,
    )

    if parsed.path != WS_PATH:
        log_event("reject", remote=remote, reason="invalid path", path=parsed.path)
        await safe_close(ws, 1008, "Invalid path")
        return
    if not key_present:
        log_event("reject", remote=remote, reason="empty key")
        await safe_close(ws, 1008, "Invalid API key")
        return

    session = Session(ws, scenario, remote)
    try:
        ready = await perform_setup(session)
        if not ready:
            # Setup errors already sent a close frame; log the connection summary.
            log_event(
                "summary",
                remote=remote,
                scenario=scenario,
                audioBytes=session.audio_bytes_total,
                audioChunks=session.audio_chunks_total,
                videoFrames=session.video_frames,
                latestVideoBytes=session.latest_video_bytes,
                textInputs=[],
                textInputCount=0,
                toolResponses=0,
                toolResponseIds=[],
                turns=session.turn_number,
                closeCode=1008 if scenario == "error_auth" else None,
                closeReason="Invalid API key" if scenario == "error_auth" else "",
            )
            return
        await receive_loop(session)
    finally:
        await session.cleanup()


async def amain(args: argparse.Namespace) -> None:
    global _SCENARIO, _VERBOSE, _RESUME_REJECT, _RESUME_REJECT_CODE, _GOAWAY_AFTER_S
    global _GOAWAY_TIME_LEFT, _DROP_AFTER_S, _CONTEXT_NO_ANSWER
    _SCENARIO = args.scenario
    _VERBOSE = not args.quiet
    _RESUME_REJECT = args.resume_reject
    _RESUME_REJECT_CODE = args.resume_reject_code
    _GOAWAY_AFTER_S = args.goaway_after
    _GOAWAY_TIME_LEFT = args.goaway_time_left
    _DROP_AFTER_S = args.drop_after
    _CONTEXT_NO_ANSWER = args.context_no_answer
    _HANDLES.clear()

    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, stop_event.set)
        except (NotImplementedError, RuntimeError):  # pragma: no cover
            pass

    server = await _ws_serve(
        connection_handler,
        args.host,
        args.port,
        max_size=16 * 1024 * 1024,
        ping_interval=20,
        ping_timeout=20,
    )

    port = args.port
    sockets = getattr(server, "sockets", None)
    if sockets:
        try:
            port = sockets[0].getsockname()[1]
        except Exception:
            pass
    display_host = args.host
    if display_host in ("0.0.0.0", "::"):
        display_host = "127.0.0.1"
    url = f"ws://{display_host}:{port}{WS_PATH}?key={DEMO_KEY}"
    print(f"Mock Gemini Live server ready: {url}", flush=True)
    print(
        f"Scenario: {args.scenario} | bind: {args.host}:{port} | "
        f"Android emulator host: ws://10.0.2.2:{port}{WS_PATH}?key={DEMO_KEY}",
        flush=True,
    )
    print("Press Ctrl+C to stop.", flush=True)
    log_event("listening", host=args.host, port=port, scenario=args.scenario, path=WS_PATH, wsApi=_WS_API)

    try:
        await stop_event.wait()
    finally:
        log_event("shutdown", scenario=args.scenario)
        server.close()
        await server.wait_closed()


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Local mock of the Gemini Live BidiGenerateContent WebSocket API.",
    )
    parser.add_argument("--host", default="127.0.0.1", help="Bind host (use 0.0.0.0 to expose to emulator/device). Default 127.0.0.1.")
    parser.add_argument("--port", type=int, default=8080, help="Bind port. Default 8080.")
    parser.add_argument(
        "--scenario",
        choices=SCENARIOS,
        default=DEFAULT_SCENARIO,
        help=f"Server behaviour script. Default {DEFAULT_SCENARIO}.",
    )
    parser.add_argument("--quiet", action="store_true", help="Suppress JSON event logs (startup banner still prints).")
    parser.add_argument(
        "--resume-reject",
        action="store_true",
        help="Refuse every reconnect that carries a session handle.",
    )
    parser.add_argument(
        "--resume-reject-code",
        type=int,
        default=1008,
        help="Close code for a refused reconnect, before setupComplete. Default 1008.",
    )
    parser.add_argument(
        "--goaway-after",
        type=float,
        default=0.0,
        metavar="SECONDS",
        help="Send goAway this many seconds after setupComplete, then close 1011 when timeLeft is over. 0 = off.",
    )
    parser.add_argument("--goaway-time-left", default="10s", help="timeLeft sent in goAway. Default 10s.")
    parser.add_argument(
        "--drop-after",
        type=float,
        default=0.0,
        metavar="SECONDS",
        help="Abort the TCP connection this many seconds after setupComplete, without a close frame. 0 = off.",
    )
    parser.add_argument(
        "--context-no-answer",
        action="store_true",
        help="clientContent with turnComplete:false is recorded but does not start a turn.",
    )
    return parser


def main(argv: Optional[List[str]] = None) -> int:
    args = build_arg_parser().parse_args(argv)
    if _ws_serve is None:
        print(
            "error: the 'websockets' package is required. Install it with:\n"
            "  python3 -m pip install websockets\n"
            "or inside a venv: python3 -m venv .venv && .venv/bin/pip install websockets",
            file=sys.stderr,
        )
        return 2
    try:
        asyncio.run(amain(args))
    except KeyboardInterrupt:  # pragma: no cover
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
