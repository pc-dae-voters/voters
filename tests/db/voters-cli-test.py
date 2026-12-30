"""Tests voters-cli/voters-cli.py's error messages against a stand-in API on localhost: a server error has the
request id, from the problem details or the X-Request-ID header, so a user can quote it, and a client error hasn't.
Needs no database. Run by CI, see .github/workflows/ci.yaml
Usage: python3 tests/db/voters-cli-test.py
"""

import http.server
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
}


class StandIn(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        status, body, request_id = RESPONSES[self.path]
        content = json.dumps(body).encode() if body is not None else b"not json"
        self.send_response(status)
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


if __name__ == "__main__":
    unittest.main()
