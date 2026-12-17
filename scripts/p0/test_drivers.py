"""从同一 HTTP 入口验证候选驱动，恢复只发生在全新目录。"""
from pathlib import Path
import random
import shutil
import subprocess
import tempfile
import unittest

from service import BINARY, Service, request

SEED = 20261218


def tracks(count=1000):
    rng = random.Random(SEED)
    return [{"id": i, "title": f"冬夜 {rng.randrange(1000000)} song{i}"}
            for i in range(1, count + 1)]


def read_all(server, term=""):
    items = []
    while True:
        page = server.call("GET", f"tracks?limit=100&offset={len(items)}&term={term}")["items"]
        if not page:
            return items
        if len(page) > 100 or len(items) >= 1000:
            raise AssertionError("分页越界或重复返回")
        items.extend(page)


class Drivers(unittest.TestCase):
    def test_new_refuses_existing_snapshot(self):
        with tempfile.TemporaryDirectory() as root:
            old = Path(root, "snapshot.db")
            old.write_bytes(b"existing")
            result = subprocess.run([BINARY, "-data", root, "-store", "new", "-port", "0"],
                                    timeout=3, capture_output=True)
            self.assertEqual(result.returncode, 1)
            self.assertEqual(old.read_bytes(), b"existing")
            self.assertFalse(Path(root, "p0.db").exists())

    def test_rejections(self):
        with tempfile.TemporaryDirectory() as root, Service(root, 0, "-store", "new") as server:
            request(server.port, "GET", "tracks", status=401, member=None)
            request(server.port, "GET", "tracks", status=401, member="guest")
            for path in ["tracks?limit=101", "tracks?offset=-1", "tracks?limit=1&limit=2"]:
                server.call("GET", path, status=400)
            server.call("POST", "tracks", [{"id": 1, "title": " "}], 400)
            server.call("DELETE", "tracks/1", status=404)
            self.assertEqual(read_all(server), [])

    def test_snapshot_and_atomic_crud(self):
        expected = tracks()
        with tempfile.TemporaryDirectory() as source, tempfile.TemporaryDirectory() as target:
            with Service(source, 0, "-store", "new") as server:
                self.assertEqual(server.call("POST", "tracks", expected), {"written": 1000})
                self.assertEqual(read_all(server), expected)
                self.assertEqual(read_all(server, "song1"), [expected[0]])
                server.call("POST", "tracks", [{"id": 1001, "title": "rollback"}, expected[0]], 409)
                self.assertEqual(read_all(server, "rollback"), [])
                expected[0]["title"] = "晴天 rain"
                self.assertEqual(server.call("PUT", "tracks/1", {"title": "晴天 rain"}), expected[0])
                self.assertEqual(server.call("DELETE", "tracks/2"), {"deleted": True})
                expected.pop(1)
                self.check_catalog(server, expected)
                self.assertEqual(server.call("POST", "snapshot"), {"saved": True})
                server.call("POST", "snapshot", status=409)
                server.call("DELETE", "tracks/1")
                self.assertEqual(read_all(server, "rain"), [])
                shutil.copyfile(Path(source, "snapshot.db"), Path(target, "p0.db"))
            with Service(target, 0, "-store", "open") as restored:
                self.check_catalog(restored, expected)

    def check_catalog(self, server, expected):
        self.assertEqual(read_all(server), expected)
        for term in ["song1", "song2", "rollback"]:
            self.assertEqual(read_all(server, term), [])
        self.assertEqual(read_all(server, "rain"), [expected[0]])
        info = server.call("GET", "storage")
        self.assertTrue(info["engine"])
        self.assertEqual(info["journal"], "wal")
        self.assertEqual(info["synchronous"], 2)
        self.assertEqual(info["busyMs"], 5000)
        self.assertEqual(info["integrity"], "ok")
