from pathlib import Path
import tempfile
import unittest

from service import Service, request
from test_audio import sample


class Info(unittest.TestCase):
    def test_info(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root, "data")
            data.mkdir()
            with Service(data) as server:
                info = request(server.port, "GET", "info", member=None)
                self.assertEqual(info["apiVersion"], "v1")
                self.assertEqual(info["version"], "p0")
                self.assertIs(info["audio"], False)
                self.assertNotIn("transcode", info)
                self.assertNotIn("relay", info)
                offline = data.rename(data.with_name("offline"))
                self.assertEqual(server.call("GET", "info", status=503)["code"], "not_ready")
                offline.rename(data)
                self.assertEqual(request(server.port, "GET", "info", member=None), info)
            sample(data / "original.wav")
            with Service(data, 0, "-sample") as server:
                info = server.call("GET", "info")
                self.assertIs(info["audio"], True)
                self.assertIs(info["transcode"], False)
