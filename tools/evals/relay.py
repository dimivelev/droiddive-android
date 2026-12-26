#!/usr/bin/env python3
"""Passes the app's requests in an emulator on to the task model's provider, and adds the key.

The app gets the address http://10.0.2.2:PORT/v1 and a made-up key. The real key stays in this
process (environment variable EVAL_API_KEY): not in the emulator, its log or the test reports.
Every request becomes one line in the log file, without headers and pictures. After --max-requests
all others are refused, so that a mistake cannot use up the plan.
"""
import argparse
import http.client
import json
import os
import re
import ssl
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

MAX_BODY = 20_000_000
TIMEOUT_S = 30


def last_message(body):
    content = body["messages"][-1]["content"]
    if isinstance(content, str):
        return content, False
    text = "\n".join(part["text"] for part in content if part.get("type") == "text")
    return text, any(part.get("type") == "image_url" for part in content)


def tool_call(answer):
    try:
        function = answer["choices"][0]["message"]["tool_calls"][0]["function"]
        return {"name": function["name"], "arguments": function["arguments"]}
    except (KeyError, IndexError, TypeError):
        return None


class Relay(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, port, upstream, key, log, max_requests):
        super().__init__(("127.0.0.1", port), Handler)
        self.upstream = urlsplit(upstream.rstrip("/"))
        self.key = key
        self.log = log
        self.max_requests = max_requests
        self.count = 0
        self.lock = threading.Lock()

    def admit(self):
        with self.lock:
            self.count += 1
            return self.count <= self.max_requests

    def record(self, **fields):
        line = json.dumps(fields, ensure_ascii=False).replace(self.key, "[removed]")
        with self.lock, open(self.log, "a", encoding="utf-8") as file:
            file.write(line + "\n")

    def connect(self):
        host, port = self.upstream.hostname, self.upstream.port
        if self.upstream.scheme == "https":
            return http.client.HTTPSConnection(host, port, timeout=TIMEOUT_S, context=ssl.create_default_context())
        return http.client.HTTPConnection(host, port, timeout=TIMEOUT_S)


class Handler(BaseHTTPRequestHandler):
    server: Relay

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        if self.path != "/v1/chat/completions" or not 0 < length <= MAX_BODY:
            return self.reply(404, b"{}")
        raw = self.rfile.read(length)
        trial = re.sub(r"[^A-Za-z0-9.-]", "", self.headers.get("X-Eval-Trial") or "unknown")
        body = json.loads(raw)
        text, picture = last_message(body)
        start = time.monotonic()
        status, answer, retry_after = self.ask(raw, trial)
        try:
            parsed = json.loads(answer)
        except ValueError:
            parsed = {}
        if not isinstance(parsed, dict):
            parsed = {}
        self.server.record(
            trial=trial,
            status=status,
            seconds=round(time.monotonic() - start, 2),
            # A provider's error text can repeat the request, so only the fact is kept.
            error=status != 200 or bool(parsed.get("error")),
            usage=parsed.get("usage"),
            picture=picture,
            screen=text,
            action=tool_call(parsed),
        )
        self.reply(status, answer, retry_after)

    def ask(self, raw, trial):
        if not self.server.admit():
            # The app ends the task at once on this status, and does not try again.
            return 402, b'{"error":{"message":"The request limit of this eval run is reached"}}', None
        connection = self.server.connect()
        try:
            connection.request(
                "POST",
                self.server.upstream.path + "/chat/completions",
                raw,
                {
                    "Authorization": "Bearer " + self.server.key,
                    "Content-Type": "application/json",
                    "Accept": "application/json",
                    "User-Agent": self.headers.get("User-Agent") or "eval-relay",
                    # The app sends its session here when it talks to OpenCode directly.
                    "x-opencode-session": f"eval-{os.environ.get('GITHUB_RUN_ID', 'local')}-{trial}",
                },
            )
            response = connection.getresponse()
            return response.status, response.read(), response.getheader("Retry-After")
        except (OSError, http.client.HTTPException):
            return 504, b'{"error":{"message":"The provider did not answer"}}', None
        finally:
            connection.close()

    def reply(self, status, body, retry_after=None):
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            if retry_after:
                self.send_header("Retry-After", retry_after)
            self.end_headers()
            self.wfile.write(body)
        except OSError:
            pass  # The app stopped waiting.

    def log_message(self, *args):
        pass


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--upstream", default="https://opencode.ai/inference/go/openai/v1")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--log", default="eval-requests.jsonl")
    parser.add_argument("--max-requests", type=int, default=1500)
    options = parser.parse_args()
    key = os.environ.pop("EVAL_API_KEY", "").strip()
    if not key:
        sys.exit("Set EVAL_API_KEY to the provider's key")
    open(options.log, "w", encoding="utf-8").close()
    relay = Relay(options.port, options.upstream, key, options.log, options.max_requests)
    print(f"Listening on 127.0.0.1:{options.port}", flush=True)
    relay.serve_forever()


if __name__ == "__main__":
    main()
