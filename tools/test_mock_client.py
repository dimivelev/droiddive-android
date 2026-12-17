#!/usr/bin/env python3
"""Asyncio smoke client for tools/mock_live_server.py.

Connects to a running mock server, sends the canonical ``setup`` fixture, sends a
typed prompt, and asserts the scenario's expected server behaviour:

    python3 tools/test_mock_client.py --scenario tool_call --port 8080
    python3 tools/test_mock_client.py --scenario smoke
    python3 tools/test_mock_client.py --scenario interrupt
    python3 tools/test_mock_client.py --scenario error_auth
    python3 tools/test_mock_client.py --scenario slow

The scenario must match the ``--scenario`` the server was started with.

Self-contained run (spawns a mock server per scenario on free local ports and
also checks invalid-key / invalid-setup handshake rejection):

    python3 tools/test_mock_client.py --all

Requires the ``websockets`` package (>= 12), same as the server.
Used by developers and CI; not shipped in the APK.
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import json
import socket
import sys
import time
import traceback
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

try:
    from websockets.asyncio.client import connect as ws_connect  # websockets >= 13
except Exception:  # pragma: no cover - websockets 12
    try:
        from websockets.client import connect as ws_connect  # type: ignore[no-redef]
    except Exception:  # pragma: no cover
        try:
            from websockets import connect as ws_connect  # type: ignore[no-redef]
        except Exception:
            ws_connect = None  # type: ignore[assignment]

try:
    from websockets.exceptions import ConnectionClosed
except Exception:  # pragma: no cover
    class ConnectionClosed(Exception):  # type: ignore[no-redef]
        pass

SCRIPT_DIR = Path(__file__).resolve().parent
FIXTURES_DIR = SCRIPT_DIR / "fixtures"
SERVER_SCRIPT = SCRIPT_DIR / "mock_live_server.py"
WS_PATH = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
MODEL_ID = "models/gemini-4-live"
# Fake, non-secret key (same placeholder the mock server prints).
TEST_KEY = "test-api-key-not-real"
SCENARIOS = ("tool_call", "smoke", "interrupt", "error_auth", "slow")
ALL_TIMEOUT = 12.0


# --------------------------------------------------------------------------- #
# Helpers
# --------------------------------------------------------------------------- #


def load_fixture(name: str) -> Any:
    with (FIXTURES_DIR / name).open("r", encoding="utf-8") as handle:
        return json.load(handle)


def build_url(host: str, port: int, key: Optional[str] = TEST_KEY) -> str:
    base = f"ws://{host}:{port}{WS_PATH}"
    if key is None:
        return base
    return f"{base}?key={key}"


def close_code_reason(exc: BaseException, ws: Any) -> Tuple[Optional[int], str]:
    rcvd = getattr(exc, "rcvd", None)
    code = getattr(rcvd, "code", None)
    reason = getattr(rcvd, "reason", None)
    if code is None:
        code = getattr(exc, "code", None)
    if reason is None:
        reason = getattr(exc, "reason", None)
    if code is None:
        code = getattr(ws, "close_code", None)
    if reason is None:
        reason = getattr(ws, "close_reason", "")
    return code, str(reason or "")


async def recv_json(ws: Any, timeout: float = 5.0) -> Dict[str, Any]:
    raw = await asyncio.wait_for(ws.recv(), timeout=timeout)
    if isinstance(raw, (bytes, bytearray)):
        raise AssertionError("expected a JSON text frame, got a binary frame")
    message = json.loads(raw)
    if not isinstance(message, dict):
        raise AssertionError(f"expected a JSON object, got {type(message).__name__}")
    return message


async def send_json(ws: Any, payload: Dict[str, Any]) -> None:
    await ws.send(json.dumps(payload, separators=(",", ":"), ensure_ascii=False))


def server_content_of(message: Dict[str, Any]) -> Dict[str, Any]:
    content = message.get("serverContent")
    return content if isinstance(content, dict) else {}


def audio_parts_of(message: Dict[str, Any]) -> List[Dict[str, Any]]:
    content = server_content_of(message)
    model_turn = content.get("modelTurn")
    if not isinstance(model_turn, dict):
        return []
    parts = model_turn.get("parts")
    if not isinstance(parts, list):
        return []
    result: List[Dict[str, Any]] = []
    for part in parts:
        if not isinstance(part, dict):
            continue
        inline = part.get("inlineData")
        if isinstance(inline, dict):
            result.append(inline)
    return result


class TurnCollector:
    """Accumulates serverContent fields and validates audio blobs as they arrive."""

    def __init__(self) -> None:
        self.messages = 0
        self.transcript_chunks: List[str] = []
        self.input_transcripts: List[str] = []
        self.audio_chunks = 0
        self.audio_bytes = 0
        self.audio_chunk_times: List[float] = []
        self.saw_tool_call = False
        self.saw_interrupted = False
        self.turn_complete = False
        self.interaction_statuses: List[Any] = []
        self.completed_before_interrupt = False

    @property
    def transcript(self) -> str:
        return "".join(self.transcript_chunks)

    def consume(self, message: Dict[str, Any]) -> None:
        self.messages += 1
        if "toolCall" in message:
            self.saw_tool_call = True
        content = server_content_of(message)
        if not content:
            return

        output = content.get("outputTranscription")
        if isinstance(output, dict) and isinstance(output.get("text"), str):
            self.transcript_chunks.append(output["text"])

        input_tr = content.get("inputTranscription")
        if isinstance(input_tr, dict) and isinstance(input_tr.get("text"), str):
            self.input_transcripts.append(input_tr["text"])

        for inline in audio_parts_of(message):
            mime = inline.get("mimeType")
            if mime != "audio/pcm;rate=24000":
                raise AssertionError(f"unexpected audio mimeType: {mime!r}")
            data = inline.get("data")
            if not isinstance(data, str) or not data:
                raise AssertionError("audio inlineData.data must be a non-empty base64 string")
            try:
                decoded = base64.b64decode(data, validate=True)
            except Exception as exc:
                raise AssertionError(f"audio inlineData.data is not valid base64: {exc}") from exc
            if not decoded:
                raise AssertionError("decoded audio chunk is empty")
            if len(decoded) % 2 != 0:
                raise AssertionError("decoded PCM16 audio has an odd byte count")
            self.audio_chunks += 1
            self.audio_bytes += len(decoded)
            self.audio_chunk_times.append(time.monotonic())

        if content.get("interrupted") is True:
            self.saw_interrupted = True
            if content.get("turnComplete") is True:
                self.completed_before_interrupt = True

        if "interactionStatus" in content:
            self.interaction_statuses.append(content.get("interactionStatus"))

        if content.get("turnComplete") is True:
            self.turn_complete = True


async def do_setup(ws: Any, setup_payload: Optional[Dict[str, Any]] = None) -> None:
    setup = setup_payload if setup_payload is not None else load_fixture("setup_request_minimal.json")
    await send_json(ws, setup)
    reply = await recv_json(ws, timeout=5.0)
    if reply != {"setupComplete": {}}:
        raise AssertionError(f"expected setupComplete, got {reply!r}")


# --------------------------------------------------------------------------- #
# Scenario tests
# --------------------------------------------------------------------------- #


async def test_tool_call(host: str, port: int) -> str:
    url = build_url(host, port)
    async with ws_connect(url, open_timeout=5, close_timeout=2, max_size=8 * 1024 * 1024) as ws:
        await do_setup(ws)
        await send_json(ws, load_fixture("client_text.json"))

        collector = TurnCollector()
        tool_call_ids: List[str] = []
        tool_call_names: List[str] = []
        response_sent = False
        deadline = time.monotonic() + ALL_TIMEOUT

        while time.monotonic() < deadline:
            msg = await recv_json(ws, timeout=ALL_TIMEOUT)
            collector.consume(msg)

            if "toolCall" in msg:
                calls = (msg.get("toolCall") or {}).get("functionCalls")
                if not isinstance(calls, list) or len(calls) != 2:
                    raise AssertionError(f"expected 2 functionCalls, got {calls!r}")
                tool_call_names = [c.get("name") for c in calls]
                tool_call_ids = [c.get("id") for c in calls]
                if tool_call_ids != ["call_1", "call_2"]:
                    raise AssertionError(f"unexpected tool call ids: {tool_call_ids!r}")
                if tool_call_names != ["draw_annotation", "get_ui_tree"]:
                    raise AssertionError(f"unexpected tool call names: {tool_call_names!r}")
                draw_args = calls[0].get("args") or {}
                if draw_args != {
                    "kind": "BOX",
                    "x": 350,
                    "y": 300,
                    "w": 300,
                    "h": 160,
                    "label": "Mock target",
                }:
                    raise AssertionError(f"unexpected draw_annotation args: {draw_args!r}")
                if (calls[1].get("args") or {}) != {"max_elements": 10}:
                    raise AssertionError(f"unexpected get_ui_tree args: {calls[1].get('args')!r}")
                if "Let me highlight that for you." not in collector.transcript:
                    raise AssertionError(f"missing pre-tool transcript, got {collector.transcript!r}")
                if collector.audio_chunks < 1:
                    raise AssertionError("expected audio before toolCall")
                if response_sent:
                    raise AssertionError("received duplicate toolCall")

                tool_response = load_fixture("client_tool_response.json")
                await send_json(ws, tool_response)
                response_sent = True
                continue

            if collector.turn_complete:
                break

        if not response_sent:
            raise AssertionError("never received toolCall to answer")
        if not collector.turn_complete:
            raise AssertionError("timed out waiting for final turnComplete")
        if collector.interaction_statuses[-1] != "IDLE":
            raise AssertionError(f"expected final interactionStatus IDLE, got {collector.interaction_statuses!r}")
        if not collector.transcript.endswith("Done. The highlight is on your screen."):
            raise AssertionError(f"unexpected final transcript: {collector.transcript!r}")
        if collector.audio_chunks < 2:
            raise AssertionError(f"expected audio before and after toolCall, got {collector.audio_chunks} chunks")
        return (
            f"tool_call ids={tool_call_ids} names={tool_call_names} "
            f"transcript={collector.transcript!r} audioChunks={collector.audio_chunks} "
            f"audioBytes={collector.audio_bytes} status={collector.interaction_statuses[-1]}"
        )


async def test_smoke(host: str, port: int) -> str:
    async with ws_connect(build_url(host, port), open_timeout=5, close_timeout=2, max_size=8 * 1024 * 1024) as ws:
        await do_setup(ws)
        await send_json(ws, load_fixture("client_text.json"))

        collector = TurnCollector()
        deadline = time.monotonic() + ALL_TIMEOUT
        while time.monotonic() < deadline:
            msg = await recv_json(ws, timeout=ALL_TIMEOUT)
            collector.consume(msg)
            if collector.turn_complete:
                break

        if not collector.turn_complete:
            raise AssertionError("timed out waiting for turnComplete")
        if collector.interaction_statuses[-1] != "IDLE":
            raise AssertionError(f"expected interactionStatus IDLE, got {collector.interaction_statuses!r}")
        if "local mock server" not in collector.transcript:
            raise AssertionError(f"unexpected transcript: {collector.transcript!r}")
        if collector.audio_chunks < 1 or collector.audio_bytes <= 0:
            raise AssertionError("expected non-empty audio response")
        if collector.saw_tool_call:
            raise AssertionError("smoke scenario must not send toolCall")
        return (
            f"smoke transcript={collector.transcript!r} audioChunks={collector.audio_chunks} "
            f"audioBytes={collector.audio_bytes} status={collector.interaction_statuses[-1]}"
        )


async def test_interrupt(host: str, port: int) -> str:
    async with ws_connect(build_url(host, port), open_timeout=5, close_timeout=2, max_size=8 * 1024 * 1024) as ws:
        await do_setup(ws)
        await send_json(ws, load_fixture("client_text.json"))

        collector = TurnCollector()
        deadline = time.monotonic() + ALL_TIMEOUT
        saw_terminal = False
        while time.monotonic() < deadline:
            msg = await recv_json(ws, timeout=ALL_TIMEOUT)
            collector.consume(msg)
            if collector.saw_interrupted:
                saw_terminal = True
                if collector.interaction_statuses[-1] != "IDLE":
                    raise AssertionError(
                        f"expected interactionStatus IDLE with interruption, got {collector.interaction_statuses!r}"
                    )
                break

        if not saw_terminal:
            raise AssertionError("timed out waiting for interrupted serverContent")
        if not collector.completed_before_interrupt:
            raise AssertionError("interrupted message should also carry turnComplete=true in this mock")
        if not collector.transcript:
            raise AssertionError("expected partial transcript before interruption")
        if collector.audio_chunks < 1:
            raise AssertionError("expected partial audio before interruption")
        return (
            f"interrupt partialTranscript={collector.transcript!r} audioChunks={collector.audio_chunks} "
            f"audioBytes={collector.audio_bytes} interrupted={collector.saw_interrupted} "
            f"turnComplete={collector.turn_complete} status={collector.interaction_statuses[-1]}"
        )


async def test_error_auth(host: str, port: int) -> str:
    code: Optional[int] = None
    reason = ""
    async with ws_connect(build_url(host, port), open_timeout=5, close_timeout=2, max_size=8 * 1024 * 1024) as ws:
        await send_json(ws, load_fixture("setup_request_minimal.json"))
        try:
            reply = await recv_json(ws, timeout=5.0)
            raise AssertionError(f"expected close 1008 after setup, got message {reply!r}")
        except ConnectionClosed as exc:
            code, reason = close_code_reason(exc, ws)
        if code is None:
            # Give the close handshake a moment to settle.
            await asyncio.sleep(0.05)
            code, reason = getattr(ws, "close_code", None), getattr(ws, "close_reason", "") or ""
    if code != 1008:
        raise AssertionError(f"expected close code 1008, got {code!r} (reason={reason!r})")
    if reason != "Invalid API key":
        raise AssertionError(f"expected close reason 'Invalid API key', got {reason!r}")
    return f"error_auth closeCode={code} reason={reason!r}"


async def test_slow(host: str, port: int) -> str:
    async with ws_connect(build_url(host, port), open_timeout=5, close_timeout=2, max_size=8 * 1024 * 1024) as ws:
        await do_setup(ws)
        await send_json(ws, load_fixture("client_text.json"))
        started = time.monotonic()

        collector = TurnCollector()
        deadline = started + ALL_TIMEOUT
        while time.monotonic() < deadline:
            msg = await recv_json(ws, timeout=ALL_TIMEOUT)
            collector.consume(msg)
            if collector.turn_complete:
                break
        elapsed = time.monotonic() - started

        if not collector.turn_complete:
            raise AssertionError("timed out waiting for slow turnComplete")
        if collector.interaction_statuses[-1] != "IDLE":
            raise AssertionError(f"expected interactionStatus IDLE, got {collector.interaction_statuses!r}")
        if collector.audio_chunks < 20:
            raise AssertionError(f"expected paced streaming (~25 chunks), got {collector.audio_chunks}")
        if collector.audio_bytes < 20 * 768:
            raise AssertionError(f"too few audio bytes streamed: {collector.audio_bytes}")
        if elapsed < 1.5:
            raise AssertionError(f"slow scenario finished too quickly ({elapsed:.2f}s); expected ~2s of 80ms chunks")
        if "slower response" not in collector.transcript:
            raise AssertionError(f"unexpected transcript: {collector.transcript!r}")
        return (
            f"slow chunks={collector.audio_chunks} audioBytes={collector.audio_bytes} "
            f"elapsed={elapsed:.2f}s transcript={collector.transcript!r} status={collector.interaction_statuses[-1]}"
        )


SCENARIO_TESTS = {
    "tool_call": test_tool_call,
    "smoke": test_smoke,
    "interrupt": test_interrupt,
    "error_auth": test_error_auth,
    "slow": test_slow,
}


# --------------------------------------------------------------------------- #
# Handshake validation checks (used by --all)
# --------------------------------------------------------------------------- #


async def expect_close(
    ws: Any,
    expected_code: int,
    reason_contains: str,
    label: str,
) -> str:
    code: Optional[int] = None
    reason = ""
    try:
        while True:
            raw = await asyncio.wait_for(ws.recv(), timeout=5.0)
            if raw is None:
                break
    except ConnectionClosed as exc:
        code, reason = close_code_reason(exc, ws)
    if code is None:
        await asyncio.sleep(0.05)
        code, reason = getattr(ws, "close_code", None), getattr(ws, "close_reason", "") or ""
    if code != expected_code:
        raise AssertionError(f"{label}: expected close {expected_code}, got {code!r} (reason={reason!r})")
    if reason_contains.lower() not in reason.lower():
        raise AssertionError(f"{label}: expected reason containing {reason_contains!r}, got {reason!r}")
    return f"{label} closeCode={code} reason={reason!r}"


async def test_empty_key_rejected(host: str, port: int) -> str:
    async with ws_connect(build_url(host, port, key=None), open_timeout=5, close_timeout=2) as ws:
        return await expect_close(ws, 1008, "Invalid API key", "empty-key")


async def test_invalid_model_rejected(host: str, port: int) -> str:
    setup = load_fixture("setup_request_minimal.json")
    setup["setup"]["model"] = "models/gemini-3-live"
    async with ws_connect(build_url(host, port), open_timeout=5, close_timeout=2) as ws:
        await send_json(ws, setup)
        return await expect_close(ws, 1007, "model", "invalid-model")


async def test_missing_audio_modality_rejected(host: str, port: int) -> str:
    setup = load_fixture("setup_request_minimal.json")
    setup["setup"]["generationConfig"]["responseModalities"] = ["TEXT"]
    async with ws_connect(build_url(host, port), open_timeout=5, close_timeout=2) as ws:
        await send_json(ws, setup)
        return await expect_close(ws, 1007, "AUDIO", "missing-audio-modality")


VALIDATION_TESTS = {
    "empty-key": test_empty_key_rejected,
    "invalid-model": test_invalid_model_rejected,
    "missing-audio-modality": test_missing_audio_modality_rejected,
}


# --------------------------------------------------------------------------- #
# Self-contained --all runner
# --------------------------------------------------------------------------- #


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


async def wait_for_server(proc: asyncio.subprocess.Process, host: str, port: int, timeout: float = 5.0) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if proc.returncode is not None:
            raise RuntimeError(f"mock server exited early with code {proc.returncode}")
        try:
            reader, writer = await asyncio.open_connection(host, port)
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass
            return
        except OSError:
            await asyncio.sleep(0.05)
    raise RuntimeError(f"mock server did not start listening on {host}:{port} within {timeout}s")


async def stop_server(proc: asyncio.subprocess.Process) -> None:
    if proc.returncode is not None:
        return
    proc.terminate()
    try:
        await asyncio.wait_for(proc.wait(), timeout=3.0)
    except asyncio.TimeoutError:
        proc.kill()
        await proc.wait()


async def run_all() -> int:
    failures: List[str] = []
    host = "127.0.0.1"

    plan: List[Tuple[str, str, Any]] = [(scenario, scenario, SCENARIO_TESTS[scenario]) for scenario in SCENARIOS]

    for server_scenario, test_name, test_fn in plan:
        port = free_port()
        proc = await asyncio.create_subprocess_exec(
            sys.executable,
            str(SERVER_SCRIPT),
            "--host",
            host,
            "--port",
            str(port),
            "--scenario",
            server_scenario,
            "--quiet",
            stdout=asyncio.subprocess.DEVNULL,
            stderr=asyncio.subprocess.DEVNULL,
        )
        try:
            await wait_for_server(proc, host, port)
            detail = await test_fn(host, port)
            print(f"PASS {test_name}: {detail}", flush=True)
        except Exception as exc:
            failures.append(test_name)
            print(f"FAIL {test_name}: {exc}", flush=True)
            traceback.print_exc()
        finally:
            await stop_server(proc)

    # Handshake validation checks against a smoke server instance.
    port = free_port()
    proc = await asyncio.create_subprocess_exec(
        sys.executable,
        str(SERVER_SCRIPT),
        "--host",
        host,
        "--port",
        str(port),
        "--scenario",
        "smoke",
        "--quiet",
        stdout=asyncio.subprocess.DEVNULL,
        stderr=asyncio.subprocess.DEVNULL,
    )
    try:
        await wait_for_server(proc, host, port)
        for name, test_fn in VALIDATION_TESTS.items():
            try:
                detail = await test_fn(host, port)
                print(f"PASS {name}: {detail}", flush=True)
            except Exception as exc:
                failures.append(name)
                print(f"FAIL {name}: {exc}", flush=True)
                traceback.print_exc()
    except Exception as exc:
        failures.append("validation-setup")
        print(f"FAIL validation-setup: {exc}", flush=True)
        traceback.print_exc()
    finally:
        await stop_server(proc)

    if failures:
        print(f"FAILED ({len(failures)}): {', '.join(failures)}", file=sys.stderr)
        return 1
    print("ALL PASS", flush=True)
    return 0


# --------------------------------------------------------------------------- #
# CLI
# --------------------------------------------------------------------------- #


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Smoke client for tools/mock_live_server.py")
    parser.add_argument("--host", default="127.0.0.1", help="Mock server host. Default 127.0.0.1.")
    parser.add_argument("--port", type=int, default=8080, help="Mock server port. Default 8080.")
    parser.add_argument(
        "--scenario",
        choices=SCENARIOS,
        default=None,
        help="Server scenario to verify (must match the server's --scenario).",
    )
    parser.add_argument(
        "--all",
        action="store_true",
        help="Spawn a local mock server per scenario on free ports, verify every scenario and handshake rejection.",
    )
    args = parser.parse_args(argv)

    if ws_connect is None:
        print(
            "error: the 'websockets' package is required. Install it with: python3 -m pip install websockets",
            file=sys.stderr,
        )
        return 2

    if args.all:
        return asyncio.run(run_all())

    scenario = args.scenario or "tool_call"
    test_fn = SCENARIO_TESTS[scenario]
    try:
        detail = asyncio.run(test_fn(args.host, args.port))
    except AssertionError as exc:
        print(f"FAIL {scenario}: {exc}", file=sys.stderr, flush=True)
        return 1
    except Exception as exc:
        print(f"FAIL {scenario}: {type(exc).__name__}: {exc}", file=sys.stderr, flush=True)
        traceback.print_exc()
        return 1
    print(f"PASS {scenario}: {detail}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
