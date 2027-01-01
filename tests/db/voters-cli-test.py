"""Tests voters-cli/voters-cli.py's error messages against a stand-in API on localhost: a server error has the
request id, from the problem details, the X-Request-ID header or the one it sent, so a user can quote it, and a client
error hasn't, and each call sends a new request id. And that the token command prints the token, or fails without one.
Needs no database. Run by CI, see .github/workflows/ci.yaml
Usage: python3 tests/db/voters-cli-test.py
"""

import contextlib
import http.server
import io
import importlib.util
import json
import os
import threading
import unittest

ROOT_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
spec = importlib.util.spec_from_file_location("voters_cli", os.path.join(ROOT_DIR, "voters-cli", "voters-cli.py"))
cli = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cli)

# path: (status, body, X-Request-ID header)
RESPONSES = {
    "/api/citizens/1": (500, {"status": 500, "detail": "The database is unavailable", "requestId": "req-500"}, "hdr"),
    "/api/citizens/2": (503, None, "from-header"),
    "/api/citizens/3": (404, {"status": 404, "detail": "No such citizen", "requestId": "req-404"}, "hdr"),
    "/api/citizens/4": (200, {"id": 4}, None),
    "/api/citizens/5": (502, None, None),
}
# The X-Request-ID headers the stand-in received
SENT = []


class StandIn(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        SENT.append(self.headers.get("X-Request-ID"))
        status, body, request_id = RESPONSES[self.path]
        content = json.dumps(body).encode() if body is not None else b"not json"
        self.send_response(status)
        if request_id:
            self.send_header("X-Request-ID", request_id)
        self.send_header("Content-Type", "application/problem+json")
        self.send_header("Content-Length", str(len(content)))
        self.end_headers()
        self.wfile.write(content)

    def log_message(self, *args):
        pass


class ErrorMessagesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = http.server.HTTPServer(("127.0.0.1", 0), StandIn)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.client = cli.Client(f"http://127.0.0.1:{cls.server.server_port}", token="test-token")

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def error(self, path):
        with self.assertRaises(cli.ApiError) as raised:
            self.client.request("GET", path)
        return str(raised.exception)

    def test_server_error_has_the_problems_request_id(self):
        self.assertEqual(self.error("citizens/1"),
                         "500 Internal Server Error: The database is unavailable (request id req-500)")

    def test_server_error_without_problem_details_has_the_headers_request_id(self):
        self.assertIn("(request id from-header)", self.error("citizens/2"))

    def test_client_error_has_no_request_id(self):
        self.assertEqual(self.error("citizens/3"), "404 Not Found: No such citizen")

    def test_each_call_sends_a_new_request_id(self):
        SENT.clear()
        self.assertEqual(self.client.request("GET", "citizens/4"), {"id": 4})
        self.client.request("GET", "citizens/4")
        self.assertEqual(len(SENT), 2)
        for sent in SENT:
            self.assertRegex(sent, r"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
        self.assertNotEqual(SENT[0], SENT[1])

    def test_server_error_without_an_id_has_the_one_sent(self):
        SENT.clear()
        message = self.error("citizens/5")
        self.assertIn(f"(request id {SENT[0]})", message)


class TokenTest(unittest.TestCase):
    def run_cli(self, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = cli.main(list(argv))
        return code, out.getvalue(), err.getvalue()

    def test_prints_the_token(self):
        code, out, _ = self.run_cli("--url", "http://127.0.0.1:1", "--token", "abc.def", "token")
        self.assertEqual((code, out), (0, "abc.def\n"))

    def test_fails_when_not_signed_in(self):
        old = cli.TOKENS_FILE
        cli.TOKENS_FILE = os.path.join(os.path.dirname(__file__), "no-such-tokens.json")
        try:
            code, out, err = self.run_cli("--url", "http://127.0.0.1:1", "token")
        finally:
            cli.TOKENS_FILE = old
        self.assertEqual((code, out), (1, ""))
        self.assertIn("Not signed in", err)


if __name__ == "__main__":
    unittest.main()
