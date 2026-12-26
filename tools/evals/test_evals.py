"""python3 -m unittest discover tools/evals"""
import http.client
import json
import pathlib
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer

import relay
import report

KEY = "secret-key-123"


class Provider(BaseHTTPRequestHandler):
    seen = []
    status = 200

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        Provider.seen.append((self.path, dict(self.headers), json.loads(body)))
        call = {"function": {"name": "tap", "arguments": json.dumps({"element": "e1", "echo": KEY})}}
        answer = {"choices": [{"message": {"tool_calls": [call]}}], "usage": {"prompt_tokens": 10, "completion_tokens": 2}}
        data = json.dumps(answer if self.status == 200 else {"error": {"message": KEY}}).encode()
        self.send_response(self.status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


class RelayTest(unittest.TestCase):
    def setUp(self):
        Provider.seen, Provider.status = [], 200
        self.provider = HTTPServer(("127.0.0.1", 0), Provider)
        self.log = pathlib.Path(tempfile.mkdtemp()) / "log.jsonl"
        self.relay = relay.Relay(0, f"http://127.0.0.1:{self.provider.server_port}/go/v1", KEY, self.log, max_requests=2)
        for server in (self.provider, self.relay):
            threading.Thread(target=server.serve_forever, daemon=True).start()
            self.addCleanup(server.server_close)
            self.addCleanup(server.shutdown)

    def send(self, path="/v1/chat/completions"):
        content = [{"type": "text", "text": "GOAL"}, {"type": "image_url", "image_url": {"url": "data:PICTURE"}}]
        connection = http.client.HTTPConnection("127.0.0.1", self.relay.server_port, timeout=5)
        headers = {"Authorization": "Bearer made-up", "X-Eval-Trial": "note-create.1", "User-Agent": "App/1"}
        connection.request("POST", path, json.dumps({"messages": [{"role": "user", "content": content}]}), headers)
        response = connection.getresponse()
        return response.status, response.read()

    def records(self):
        return [json.loads(line) for line in self.log.read_text().splitlines()]

    def test_adds_the_key_and_keeps_it_out_of_the_log(self):
        self.assertEqual(self.send()[0], 200)
        path, headers, _ = Provider.seen[0]
        self.assertEqual(path, "/go/v1/chat/completions")
        self.assertEqual(headers["Authorization"], "Bearer " + KEY)
        self.assertEqual(headers["User-Agent"], "App/1")
        self.assertTrue(headers["x-opencode-session"].endswith("note-create.1"))
        self.assertNotIn("X-Eval-Trial", headers)
        self.assertNotIn(KEY, self.log.read_text())
        self.assertNotIn("PICTURE", self.log.read_text())
        record = self.records()[0]
        self.assertEqual((record["trial"], record["screen"], record["picture"], record["error"]), ("note-create.1", "GOAL", True, False))
        self.assertEqual(record["action"]["name"], "tap")

    def test_stops_at_the_limit(self):
        self.assertEqual([self.send()[0] for _ in range(3)], [200, 200, 402])
        self.assertEqual(len(Provider.seen), 2)

    def test_marks_errors_without_their_text(self):
        Provider.status = 401
        self.assertEqual(self.send()[0], 401)
        self.assertTrue(self.records()[0]["error"])
        self.assertNotIn(KEY, self.log.read_text())

    def test_serves_only_the_one_address(self):
        self.assertEqual(self.send("/v1/models")[0], 404)
        self.assertEqual(Provider.seen, [])


class ReportTest(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.log = self.folder / "log.jsonl"
        self.log.write_text("")

    def trial(self, task, number, problems=(), completed=True, error=False):
        data = dict(task=task, trial=number, problems=list(problems), completed=completed, summary="It | works", steps=4,
                    seconds=20, approvals=0, questions=0)
        (self.folder / f"{task}.{number}.trial.json").write_text(json.dumps(data))
        usage = None if error else {"prompt_tokens": 100, "completion_tokens": 5}
        with self.log.open("a") as file:
            file.write(json.dumps(dict(trial=f"{task}.{number}", error=error, seconds=1.5, usage=usage)) + "\n")

    def test_counts(self):
        self.trial("a", 1)
        self.trial("a", 2, ["wrong notes"])
        self.trial("b", 1)
        self.trial("b", 2, ["reported as not done"], completed=False)
        self.trial("c", 1, ["reported as not done"], completed=False, error=True)
        trials = report.load(self.folder, self.log)
        total = report.summarize(trials)
        self.assertEqual((total["trials"], total["counted"], total["passed"], total["unanswered"]), (5, 4, 2, 1))
        self.assertEqual((total["tasks"], total["always_passed"], total["false_done"]), (2, 0, 1))
        self.assertEqual((total["requests"], total["tokens_in"]), (4, 400))
        text = report.markdown(trials, total, "a model")
        self.assertIn("**2 of 4 trials passed (50%).**", text)
        self.assertIn('#2: wrong notes ("It \\| works")', text)
        self.assertIn("| c | 0/0 |", text)

    def test_interval(self):
        low, high = report.interval(45, 50)
        self.assertAlmostEqual(low, 0.786, places=3)
        self.assertAlmostEqual(high, 0.957, places=3)


if __name__ == "__main__":
    unittest.main()
