import json
import unittest
from unittest.mock import patch

import gate


class Gate(unittest.TestCase):
    @patch("gate.time.sleep")
    @patch("gate.run")
    def test_wait(self, run, sleep):
        def result(sha, status, conclusion):
            return json.dumps([dict(headSha=sha, status=status, conclusion=conclusion, url="CI")])

        run.side_effect = ["[]", result("old", "completed", "success"),
                           result("new", "in_progress", ""), result("new", "completed", "success")]
        gate.wait("new")
        self.assertEqual(sleep.call_count, 3)
        run.side_effect = [result("new", "completed", "failure")]
        with self.assertRaises(SystemExit):
            gate.wait("new")
