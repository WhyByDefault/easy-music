import json
import tempfile
import unittest

from service import Service, wire


class Routes(unittest.TestCase):
    def test_api_errors(self):
        with tempfile.TemporaryDirectory() as root, tempfile.TemporaryFile(mode="w+") as log:
            with Service(root, 0, "-store", "new", stderr=log) as app:
                expected = []
                for method, path, status, code, allow in [
                    ("GET", "private-path?value=private-query", 404, "not_found", None),
                    ("HEAD", "unknown", 404, "not_found", None),
                    ("POST", "info", 405, "method_not_allowed", "GET, HEAD"),
                    ("HEAD", "snapshot", 405, "method_not_allowed", "POST"),
                    ("PATCH", "tracks", 405, "method_not_allowed", "GET, HEAD, POST"),
                    ("GET", "tracks/private-id", 405, "method_not_allowed", "DELETE, PUT"),
                    ("HEAD", "info", 200, None, None),
                ]:
                    with self.subTest(method=method, path=path):
                        actual, headers, body = wire(app.port, method, path)
                        self.assertEqual(actual, status)
                        self.assertEqual(headers["Allow"], allow)
                        self.assertEqual(headers["Content-Type"], "application/json")
                        self.assertEqual(headers["Cache-Control"], "no-store")
                        trace = headers["X-Request-Id"]
                        self.assertTrue(trace)
                        self.assertNotIn("private-", trace)
                        if code:
                            expected.append(dict(requestId=trace, status=status, code=code))
                        if method == "HEAD":
                            self.assertEqual(body, b"")
                        else:
                            self.assertNotIn(b"private-", body)
                            problem = json.loads(body)
                            self.assertTrue(problem.pop("detail"))
                            self.assertEqual(problem, expected[-1])
            log.seek(0)
            diagnostics = log.read()
            self.assertNotIn("private-", diagnostics)
            self.assertEqual([json.loads(line) for line in diagnostics.splitlines()], expected)
            self.assertEqual(len({row["requestId"] for row in expected}), len(expected))
