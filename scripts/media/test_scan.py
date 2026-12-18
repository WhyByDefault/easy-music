from hashlib import sha256
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from service import Service, request
from tool_gate import ToolGate


def tone(path, hz=440):
    path.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
                    f"sine=frequency={hz}:duration=1", str(path)], check=True)


def manifest(root):
    return {p.relative_to(root): sha256(p.read_bytes()).hexdigest()
            for p in root.rglob("*") if p.is_file()}


class Scan(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name, "music")
        self.data = Path(temp.name, "data")
        self.data.mkdir()
        self.source = self.root / ".easymusic/uploads/song.flac"
        tone(self.source)
        self.copy = self.root / ".easymusic/imports/song.flac"
        self.copy.parent.mkdir()
        shutil.copyfile(self.source, self.copy)
        self.gate = ToolGate(self.data.parent)
        self.server = self.start("new")
        self.addCleanup(lambda: self.server.__exit__())

    def start(self, mode):
        return Service(self.data, 0, "-store", mode, "-legacy", self.root,
                       "-ffmpeg", self.gate.tool).__enter__()

    def scan(self, action, data=None, status=200):
        before = manifest(self.root)
        try:
            return self.server.call("POST", "legacy/" + action, data, status)
        finally:
            self.assertEqual(manifest(self.root), before)

    def tracks(self):
        return self.server.call("GET", "legacy/tracks")["items"]

    def test_preview(self):
        for skip in ["staging", "external-staging", "covers", "unknown"]:
            tone(self.root / ".easymusic" / skip / "skip.mp3")
        (self.root / "bad.flac").write_bytes(b"bad")
        (self.root / "link.flac").symlink_to(self.source)
        (self.root / "unknown.xyz").touch()
        request(self.server.port, "POST", "legacy/preview", member="peer", status=401)
        result = self.scan("preview")
        for key, value in dict(files=3, unique=1, errors=1, duplicates=1, unsupported=1).items():
            self.assertEqual(result[key], value)
        self.assertIn("下架", result["warning"])
        self.assertEqual(self.tracks(), [])

    def confirm(self):
        self.scan("confirm", {"token": "unseen"}, 409)
        token = self.scan("preview")["token"]
        self.assertTrue(token)
        return self.scan("confirm", {"token": token})

    def test_reserved_directories_and_bound_preview(self):
        for name in ("covers", "staging", "external-staging"):
            for parent in (self.root, self.root / ".easymusic", self.root / "Artist"):
                tone(parent / name / "song.wav")
        self.assertEqual(self.confirm()["files"], 5)
        for restart in (False, True):
            if restart:
                self.server.__exit__()
                self.server = self.start("open")
            preview = self.scan("preview")
            self.assertEqual(preview["files"], 5)
            self.assertFalse(preview["token"])
            self.scan("confirm", {"token": preview["token"]}, 409)

    def test_incremental_titles_and_copies(self):
        self.copy.unlink()
        tone(self.root / "keeper.wav", 600)
        self.source.with_suffix(".lrc").write_text("z")
        self.confirm()
        item = self.server.call("POST", "imports/add", {"title": "song", "append": True})
        path = self.source
        for title in ("second", "third", "song"):
            old = path.stem
            path = path.rename(self.root / (title + ".flac"))
            path.with_suffix(".lrc").write_text("a")
            self.scan("incremental")
            self.assertIn(dict(id=item["id"], copies=1, lyrics="a", status="active"), self.tracks())
            result = self.server.call("POST", "imports/preview", {"titles": [old, title, old]})
            self.assertEqual([v["matched"] for v in result["items"]], [False, True, False])
            self.server.call("POST", "imports/add", {"title": old}, 409)
            current = self.server.call("POST", "imports/add", {"title": title, "append": True})
            self.assertEqual((current["id"], current["lyrics"]), (item["id"], "a"))
        path.unlink()
        self.scan("incremental")
        self.assertIn(dict(id=item["id"], copies=0, lyrics="", status="active"), self.tracks())
        self.assertEqual(self.server.call("GET", "imports/playlist")["items"], [])
        self.server.call("POST", "imports/add", {"title": "song"}, 409)
        tone(path)
        self.scan("incremental")
        self.assertEqual(self.server.call("GET", "imports/playlist")["items"],
                         [dict(id=item["id"], title="song")])

    def test_title_ambiguity_uses_distinct_visible_tracks(self):
        self.confirm()
        item = self.server.call("POST", "imports/add", {"title": "song"})
        other = self.root / "Artist/song.wav"
        tone(other, 740)
        self.scan("incremental")
        preview = self.server.call("POST", "imports/preview", {"titles": ["song"]})
        self.assertFalse(preview["items"][0]["matched"])
        self.server.call("POST", "imports/add", {"title": "song"}, 409)
        other.rename(other.with_name("other.wav"))
        self.scan("incremental")
        self.assertEqual(self.server.call("POST", "imports/add", {"title": "song"}), item)
        self.scan("tracks/" + item["id"] + "/delist")
        self.server.call("POST", "imports/add", {"title": "song"}, 410)

    def test_identity(self):
        stale = self.scan("preview")["token"]
        tone(self.root / "other.mp3")
        self.scan("confirm", {"token": stale}, 409)
        self.assertEqual(self.tracks(), [])
        self.assertEqual(self.confirm()["parsed"], 3)
        tracks = self.tracks()
        self.assertEqual(len(tracks), 2)
        track = next(t for t in tracks if t["copies"] == 2)
        self.assertEqual(self.scan("incremental")["parsed"], 0)
        moved = self.root / "moved.flac"
        self.copy.rename(moved)
        self.source.unlink()
        subprocess.run(["ffmpeg", "-v", "error", "-i", str(moved), "-c", "copy",
                        "-metadata", "title=新名字", str(self.source)], check=True)
        moved.with_suffix(".lrc").write_text("第一句")
        self.scan("full")
        moved.with_suffix(".lrc").write_text("第二句")
        self.assertEqual(self.scan("incremental")["parsed"], 0)
        self.assertIn(dict(track, lyrics="第二句"), self.tracks())

    def test_interruption_and_recovery(self):
        self.confirm()
        initial = self.tracks()
        offline = self.root.rename(self.root.with_name("offline"))
        self.scan("full", status=503)
        self.root.mkdir()
        self.scan("full", status=503)
        self.root.rmdir()
        offline.rename(self.root)
        self.copy.unlink()
        self.source.write_bytes(b"broken")
        self.scan("full", status=503)
        self.assertEqual(initial, self.tracks())
        tone(self.root / "keeper.wav", 600)
        self.source.unlink()
        self.scan("incremental")
        # 增量仅更新可见副本数，完整扫描前仍保留上架状态和身份。
        self.assertEqual(initial[0]["status"], "active")
        self.assertIn(dict(initial[0], copies=0), self.tracks())
        self.scan("full")
        self.assertIn(dict(initial[0], copies=0, status="missing"), self.tracks())
        tone(self.source)
        self.scan("full")
        restored = dict(initial[0], copies=1)
        self.assertIn(restored, self.tracks())
        self.scan("tracks/" + restored["id"] + "/delist")
        self.server.__exit__()
        self.server = self.start("open")
        self.scan("full")
        self.assertIn(dict(restored, status="manual"), self.tracks())

    def test_cancel(self):
        from concurrent.futures import ThreadPoolExecutor
        self.confirm()
        initial = self.tracks()
        self.copy.unlink()
        for i in range(20):
            shutil.copyfile(self.source, self.root / f"{i}.flac")
        with ThreadPoolExecutor(1) as pool:
            with self.gate.pause() as wait:
                pending = pool.submit(self.scan, "full", status=503)
                wait()
                self.scan("cancel")
            pending.result()
        self.assertEqual(initial, self.tracks())

    def test_replacement_requires_full(self):
        self.confirm()
        self.copy.unlink()
        self.scan("full")
        initial = self.tracks()
        self.source.unlink()
        tone(self.source, 500)
        self.scan("incremental", status=409)
        self.assertEqual(initial, self.tracks())
        self.scan("full")
        self.assertIn(dict(initial[0], copies=0, status="missing"), self.tracks())

    def test_source_and_lyrics(self):
        self.source.with_suffix(".lrc").write_text("z")
        self.confirm()
        self.source.rename(self.root / "new.flac")
        (self.root / "new.lrc").write_text("a")
        self.scan("incremental")
        self.assertEqual(self.tracks()[0]["lyrics"], "a")
        self.assertEqual(self.tracks()[0]["copies"], 2)
        initial = self.tracks()
        self.root.rename(self.root.with_name("old"))
        tone(self.root / "replacement.wav")
        self.scan("full", status=409)
        self.assertEqual(self.tracks(), initial)
        self.scan("tracks/invalid/delist", status=400)

    def test_source_isolation(self):
        from service import BINARY
        alias = self.data / "alias"
        child = self.root / "nested"
        child.mkdir()
        alias.symlink_to(child)
        result = subprocess.run([BINARY, "-data", alias, "-legacy", self.root, "-store", "new"],
                                capture_output=True, timeout=3)
        self.assertEqual(result.returncode, 1)
        self.assertEqual(list(child.iterdir()), [])
