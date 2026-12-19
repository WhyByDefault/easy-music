"""P1-05 正式管理员接口验收，数据目录及音频样本均隔离。"""

import hashlib
import json
import os
from pathlib import Path
import tempfile
import time
import unittest

from test_auth import http_call, parse_set_cookies
from test_bootstrap import EasyMusicProcess


class CatalogFixture(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.data = self.root / "data"
        self.data.mkdir()
        self.allowed = self.root / "music"
        self.allowed.mkdir()
        self.env = {
            "EASYMUSIC_DATA_DIR": str(self.data), "EASYMUSIC_PORT": "0",
            "EASYMUSIC_ALLOWED_SOURCE_ROOTS": str(self.allowed),
        }
        self.log = self.enterContext(tempfile.TemporaryFile(mode="w+"))
        self.token = None

    def start(self):
        server = self.enterContext(EasyMusicProcess(self.env, stderr=self.log))
        self.port = server.port
        if not self.token:
            result = self.call("POST", "/v1/bootstrap/admin", 201, {
                "setupToken": (self.data / "bootstrap.token").read_text().strip(),
                "username": "owner", "password": "isolated-test-password!", "transport": "bearer",
            })
            self.token = result["accessToken"]
        return server

    def call(self, method, path, expected, body=None, *, token=None, binary=False):
        token = token if token is not None else self.token
        headers = {"Authorization": "Bearer " + token} if token else {}
        status, headers, raw, _ = http_call(self.port, method, path, body, headers)
        self.assertEqual(status, expected, (method, path, raw if status >= 400 else ""))
        self.assertEqual(headers["Cache-Control"], "no-store")
        if status >= 400:
            self.assertNotIn(str(self.root).encode(), raw)
            self.assertEqual(json.loads(raw)["requestId"], headers["X-Request-Id"])
        return raw if binary else json.loads(raw)

    def catalog(self, method, path, expected, body=None, **kwargs):
        return self.call(method, "/v1/admin/catalog" + path, expected, body, **kwargs)

    def register(self, directory):
        return self.catalog("POST", "/sources", 202, {"path": str(directory)})

    def scan(self, source, mode="incremental"):
        return self.catalog("POST", f"/sources/{source}/scans", 202, {"mode": mode})

    def wait(self, job, states=("completed", "failed", "canceled")):
        for _ in range(300):
            result = self.catalog("GET", f"/scans/{job['id']}", 200)
            if result["state"] in states:
                return result
            time.sleep(0.02)
        self.fail(f"扫描任务未进入预期状态 {states}")

    def require_media(self):
        import shutil
        self.ffmpeg = shutil.which("ffmpeg")
        self.ffprobe = shutil.which("ffprobe")
        if not self.ffmpeg or not self.ffprobe:
            self.skipTest("合成媒体验收需要 ffmpeg 与 ffprobe")

    def encode(self, target, codec, frequency=440, extra=()):
        import subprocess
        subprocess.run([
            self.ffmpeg, "-v", "error", "-f", "lavfi", "-i",
            f"sine=frequency={frequency}:duration=0.3", *extra, "-c:a", codec, str(target),
        ], check=True, timeout=10)

    def tracks(self):
        return self.catalog("GET", "/tracks?limit=100", 200)["items"]


class CatalogTest(CatalogFixture):
    def test_registration_rejects_escape_and_protects_admin_boundary(self):
        self.start()
        directory = self.allowed / "one"
        directory.mkdir()
        alias = self.allowed / "alias"
        alias.symlink_to(self.data, target_is_directory=True)
        self.catalog("GET", "/sources", 401, token="")
        self.call("POST", "/v1/admin/members", 201, {
            "username": "member", "password": "isolated-test-password!", "role": "member",
        })
        member = self.call("POST", "/v1/auth/login", 200, {
            "username": "member", "password": "isolated-test-password!", "transport": "bearer",
        })
        self.catalog("POST", "/sources", 403, {"path": str(directory)}, token=member["accessToken"])
        for directory_path in (self.data, alias, self.allowed / ".." / "data"):
            self.catalog("POST", "/sources", 400, {"path": str(directory_path)})
        self.catalog("POST", "/sources", 400, {"path": str(directory), "probe": None})
        job = self.register(directory)
        self.catalog("POST", "/sources", 409, {"path": str(directory)})
        self.assertEqual(self.catalog("GET", "/sources", 200)["items"], [
            {"id": job["sourceId"], "latestScanId": job["id"]},
        ])

    def test_explicit_legacy_management_root_is_excluded(self):
        legacy = self.allowed / ".easymusic" / "imports"
        legacy.mkdir(parents=True)
        self.env["EASYMUSIC_ALLOWED_SOURCE_ROOTS"] = str(legacy)
        self.start()
        self.catalog("POST", "/sources", 400, {"path": str(legacy)})

    def test_formats_fingerprints_metadata_and_incremental(self):
        import base64
        import shutil
        import subprocess

        self.require_media()
        one, two = self.allowed / "one", self.allowed / "two"
        one.mkdir()
        two.mkdir()
        # 用一个极小的 PNG 作为合成专辑图，分别验证内嵌与配套优先级。
        cover = self.root / "image.png"
        cover.write_bytes(base64.b64decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGMQMgkDAAD4AJ3MaiF4AAAAAElFTkSuQmCC"
        ))
        album = one / "duet.flac"
        self.encode(album, "flac", extra=[
            "-i", str(cover), "-map", "0:a", "-map", "1:v", "-c:v", "copy",
            "-disposition:v", "attached_pic", "-metadata", "title=双人曲",
            "-metadata", "artist=甲;乙", "-metadata", "album_artist=乐队",
            "-metadata", "album=现场", "-metadata", "disc=2/3", "-metadata", "track=7/10",
            "-metadata", "genre=Jazz", "-metadata", "lyrics=内嵌歌词",
        ])
        self.encode(two / album.name, "flac", frequency=660)
        self.encode(one / "lossless.m4a", "alac")
        nested = one / "album"
        nested.mkdir()
        self.encode(nested / "compressed.aac", "aac")
        self.encode(two / "compressed.mp3", "libmp3lame")
        shutil.copyfile(album, two / "copy.flac")
        lrc = one / "duet.LrC"
        lyrics = "[00:00.01]<00:00.01>你好<00:00.08>世界\n[00:00.01]Hello world"
        lrc.write_text(lyrics, encoding="utf-8")

        original = {f: hashlib.sha256(f.read_bytes()).hexdigest()
                    for f in (*one.rglob("*"), *two.rglob("*")) if f.is_file()}
        server = self.start()
        first = self.wait(self.register(one))
        second = self.wait(self.register(two))
        self.assertEqual((first["state"], first["files"], first["parsed"], first["unique"]), ("completed", 3, 3, 3), first)
        self.assertEqual((second["state"], second["files"], second["unique"]), ("completed", 3, 3), second)
        items = self.tracks()
        self.assertEqual(len(items), 5)
        track = next(t for t in items if t["copies"] == 2)
        track_id = track["id"]
        meta = track["metadata"]
        self.assertEqual(meta, {
            "title": {"value": "双人曲", "source": "embedded"},
            "artists": {"value": ["甲", "乙"], "source": "embedded"},
            "album": {"value": "现场", "source": "embedded"},
            "albumArtists": {"value": ["乐队"], "source": "embedded"},
            "disc": {"value": 2, "source": "embedded"},
            "track": {"value": 7, "source": "embedded"},
            "genre": {"value": "Jazz", "source": "embedded"},
            "lyrics": {"value": lyrics, "source": "sidecar", "lines": [
                {"atMs": 10, "text": "你好世界", "words": [
                    {"atMs": 10, "text": "你好"}, {"atMs": 80, "text": "世界"},
                ]},
                {"atMs": 10, "text": "Hello world"},
            ]},
            "cover": {"value": hashlib.sha256(cover.read_bytes()).hexdigest(), "source": "embedded"},
        })
        covers = "/covers/" + meta["cover"]["value"]
        self.assertEqual(self.catalog("GET", covers, 200, binary=True), cover.read_bytes())
        copies = self.catalog("GET", f"/tracks/{track_id}/copies?limit=1", 200)
        following = self.catalog("GET", f"/tracks/{track_id}/copies?cursor={copies['nextCursor']}", 200)
        self.assertEqual({c["sourceId"] for c in copies["items"] + following["items"]}, {first["sourceId"], second["sourceId"]})
        all_files = {f: hashlib.sha256(f.read_bytes()).hexdigest() for f in original}
        self.assertEqual(all_files, original)

        updated_lyrics = "\ufeff[00:00.01]更新歌词\n"
        lrc.write_text(updated_lyrics, encoding="utf-8")
        shutil.copyfile(cover, album.with_suffix(".PNG"))
        after = self.wait(self.scan(first["sourceId"]))
        self.assertEqual(after["parsed"], 0)
        meta = next(t for t in self.tracks() if t["id"] == track_id)["metadata"]
        self.assertEqual(meta["lyrics"], {
            "source": "sidecar", "value": updated_lyrics, "lines": [{"atMs": 10, "text": "更新歌词"}],
        })
        self.assertEqual(meta["cover"]["source"], "sidecar")
        for invalid in ("损坏的 LRC", 100 * "[00:00.01]" + 3000 * "字"):
            lrc.write_text(invalid, encoding="utf-8")
            after = self.wait(self.scan(first["sourceId"]))
            self.assertEqual((after["state"], after["parsed"], after["lyricsWarnings"]), ("completed", 0, 1))
            self.assertIn("lyrics_warning", {f["code"] for f in after["findings"]})
            self.assertEqual(next(t for t in self.tracks() if t["id"] == track_id)["metadata"]["lyrics"],
                             {"value": "内嵌歌词", "source": "embedded"})
        lrc.unlink()
        album.with_suffix(".PNG").unlink()
        after = self.wait(self.scan(first["sourceId"]))
        self.assertEqual((after["parsed"], after["lyricsWarnings"]), (0, 0))

        moved = one / "moved.flac"
        subprocess.run([self.ffmpeg, "-v", "error", "-i", str(album), "-map", "0", "-c", "copy",
                        "-metadata", "title=改名", str(moved)], check=True, timeout=10)
        album.unlink()
        self.wait(self.scan(first["sourceId"]))
        self.assertEqual(next(t for t in self.tracks() if t["id"] == track_id)["copies"], 2)
        # 同路径换曲后旧 ID 只保留第二来源的真实副本。
        moved.unlink()
        self.encode(moved, "flac", frequency=880)
        self.wait(self.scan(first["sourceId"]))
        after = self.tracks()
        self.assertEqual(next(t for t in after if t["id"] == track_id)["copies"], 1)
        self.assertEqual(len(after), 6)
        def copy_snapshot():
            return {t["id"]: self.catalog("GET", f"/tracks/{t['id']}/copies", 200)["items"] for t in after}

        incremental_copies = copy_snapshot()
        self.assertEqual(self.wait(self.scan(first["sourceId"], "full"))["parsed"], 3)
        self.assertEqual(self.tracks(), after)
        self.assertEqual(copy_snapshot(), incremental_copies)
        server.process.terminate()
        self.assertEqual(server.process.wait(10), 0)
        self.start()
        self.assertEqual(self.tracks(), after)
        self.assertEqual(self.catalog("GET", covers, 200, binary=True), cover.read_bytes())

    def test_bad_audio_does_not_remove_missing_and_restart_preserves_results(self):
        self.require_media()
        source = self.allowed / "library"
        source.mkdir()
        good = source / "good.flac"
        self.encode(good, "flac")
        original_server = self.start()
        first = self.wait(self.register(source))
        self.assertEqual(first["state"], "completed", first)
        original = self.tracks()[0]
        good.unlink()
        bad = source / "private-invalid.flac"
        bad.write_bytes(b"invalid")
        for n in range(101):
            (source / f"extra-{n:03d}.txt").write_text("unsupported", encoding="utf-8")
        self.encode(source / "new.flac", "flac", frequency=550)
        failed = self.wait(self.scan(first["sourceId"]))
        self.assertEqual((failed["state"], failed["reason"], failed["errors"]), ("failed", "file_errors", 1))
        self.assertIn("audio_error", {f["code"] for f in failed["findings"]})
        self.assertNotIn(bad.name, json.dumps(failed))
        self.assertEqual(failed["unsupported"], 101)
        findings = self.catalog("GET", f"/scans/{failed['id']}/findings?limit=100", 200)
        self.assertEqual(len(findings["items"]), 100)
        rest = self.catalog("GET", f"/scans/{failed['id']}/findings?cursor={findings['nextCursor']}", 200)
        self.assertEqual([item["code"] for item in rest["items"]], ["unsupported", "audio_error"])
        self.assertNotIn(bad.name, json.dumps(rest))
        self.assertIn(original, self.tracks())
        self.assertEqual(len(self.tracks()), 2)
        bad.unlink()
        original_server.process.terminate()
        self.assertEqual(original_server.process.wait(10), 0)
        self.start()
        self.assertIn(original, self.tracks())
        self.assertEqual(self.catalog("GET", f"/scans/{failed['id']}", 200), failed)
        recovered = self.wait(self.scan(first["sourceId"]))
        self.assertEqual((recovered["state"], recovered["parsed"]), ("completed", 0))
        self.assertNotIn(original, self.tracks())

    def test_probe_and_empty_mount_keep_last_copy(self):
        self.require_media()
        source = self.allowed / "library"
        source.mkdir()
        marker = source / ".volume-id"
        marker.write_text("synthetic-volume", encoding="utf-8")
        original = source / "track.flac"
        self.encode(original, "flac")
        self.start()
        first = self.wait(self.catalog("POST", "/sources", 202, {
            "path": str(source), "probe": marker.name,
        }))
        self.assertEqual(first["state"], "completed", first)
        before = self.tracks()
        marker.write_text("changed-volume", encoding="utf-8")
        lost = self.wait(self.scan(first["sourceId"]))
        self.assertEqual((lost["state"], lost["reason"]), ("failed", "source_unavailable"))
        self.assertEqual(self.tracks(), before)
        marker.write_text("synthetic-volume", encoding="utf-8")
        outside = self.root / "private-escape.flac"
        original.rename(outside)
        (source / "escape.flac").symlink_to(outside)
        rejected = self.wait(self.scan(first["sourceId"]))
        self.assertEqual((rejected["files"], rejected["parsed"], rejected["errors"]), (0, 0, 1))
        self.assertEqual(rejected["findings"][0]["code"], "symlink")
        self.assertNotIn(str(outside), json.dumps(rejected))
        (source / "escape.flac").unlink()
        empty = self.wait(self.scan(first["sourceId"]))
        self.assertEqual((empty["state"], empty["reason"]), ("failed", "empty_source"))
        self.assertEqual(self.tracks(), before)

    def test_empty_confirmation_exposes_impact_and_rejects_stale_scan(self):
        self.require_media()
        source = self.allowed / "library"
        source.mkdir()
        original = source / "track.flac"
        self.encode(original, "flac")
        self.start()
        first = self.wait(self.register(source))
        sid = first["sourceId"]
        before = self.tracks()[0]
        copies = f"/tracks/{before['id']}/copies"
        original.rename(self.root / original.name)

        empty = self.wait(self.scan(sid, "full"))
        self.assertEqual(empty["reason"], "empty_source")
        self.assertEqual(empty["emptyImpact"]["copies"], 1)
        self.assertEqual(empty["emptyImpact"]["tracks"], 1)
        self.assertEqual(empty["emptyImpact"]["tracksWithoutOtherCopies"], 1)
        self.assertEqual(len(self.catalog("GET", copies, 200)["items"]), 1)
        status = self.catalog("GET", f"/tracks/{before['id']}/availability", 200)
        self.assertEqual((status["status"], status["copies"]), ("unavailable", 1))
        self.assertEqual(self.catalog("GET", "/sources", 200)["items"][0]["status"], "suspected_empty")
        confirm = f"/scans/{empty['id']}/confirm-empty"
        self.catalog("POST", confirm, 401, token="")
        self.call("POST", "/v1/admin/members", 201, {
            "username": "member", "password": "isolated-test-password!", "role": "member",
        })
        member = self.call("POST", "/v1/auth/login", 200, {
            "username": "member", "password": "isolated-test-password!", "transport": "bearer",
        })["accessToken"]
        self.catalog("POST", confirm, 403, token=member)
        (self.root / original.name).rename(original)
        self.assertEqual(self.catalog("POST", confirm, 409)["code"], "stale_empty_confirmation")
        self.assertEqual(len(self.catalog("GET", copies, 200)["items"]), 1)

        original.rename(self.root / original.name)
        fresh = self.wait(self.scan(sid, "full"))
        self.catalog("POST", confirm, 409)
        path = f"/v1/admin/catalog/scans/{fresh['id']}/confirm-empty"
        origin = f"http://127.0.0.1:{self.port}"
        status, _, raw, set_cookies = http_call(self.port, "POST", "/v1/auth/login", {
            "username": "owner", "password": "isolated-test-password!", "transport": "cookie",
        }, {"Origin": origin})
        self.assertEqual(status, 200)
        csrf = json.loads(raw)["csrfToken"]
        cookies, _ = parse_set_cookies(set_cookies)
        headers = {"Origin": origin, "Content-Type": "application/json"}
        status, _, _, _ = http_call(self.port, "POST", path, headers=headers, cookies=cookies)
        self.assertEqual(status, 403)
        self.assertEqual(len(self.catalog("GET", copies, 200)["items"]), 1)
        status, _, raw, _ = http_call(
            self.port, "POST", path, headers={**headers, "X-CSRF-Token": csrf}, cookies=cookies)
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(raw)["state"], "completed")
        self.assertEqual(self.catalog("GET", copies, 200)["items"], [])
        (self.root / original.name).rename(original)
        self.assertEqual(self.wait(self.scan(sid, "full"))["state"], "completed")
        self.assertEqual(self.tracks(), [before])

    def test_empty_confirmation_rejects_changed_affected_tracks_with_same_counts(self):
        import shutil

        self.require_media()
        source, alternate = self.allowed / "library", self.allowed / "alternate"
        source.mkdir()
        alternate.mkdir()
        first, second = source / "first.flac", source / "second.flac"
        self.encode(first, "flac")
        self.encode(second, "flac", 620)
        other = alternate / "copy.flac"
        shutil.copyfile(first, other)
        self.start()
        primary = self.wait(self.register(source))
        backup = self.wait(self.register(alternate))
        first.rename(self.root / first.name)
        second.rename(self.root / second.name)
        preview = self.wait(self.scan(primary["sourceId"], "full"))
        impact = preview["emptyImpact"]
        self.assertEqual((impact["copies"], impact["tracks"], impact["tracksWithoutOtherCopies"]), (2, 2, 1))

        # 数量相同，但另源保护的已从第一首换成第二首。
        shutil.copyfile(self.root / second.name, other)
        self.assertEqual(self.wait(self.scan(backup["sourceId"], "full"))["state"], "completed")
        path = f"/scans/{preview['id']}/confirm-empty"
        self.assertEqual(self.catalog("POST", path, 409)["code"], "stale_empty_confirmation")
        self.assertEqual(sorted(track["copies"] for track in self.tracks()), [1, 2])

    def test_manual_and_missing_availability_survive_rescan_and_restart(self):
        import shutil

        self.require_media()
        one, two = self.allowed / "one", self.allowed / "two"
        one.mkdir()
        two.mkdir()
        original, duplicate = one / "track.flac", two / "duplicate.flac"
        self.encode(original, "flac")
        shutil.copyfile(original, duplicate)
        self.encode(one / "sentinel.flac", "flac", 620)
        self.encode(two / "sentinel.flac", "flac", 830)
        service = self.start()
        first, second = self.wait(self.register(one)), self.wait(self.register(two))
        track = next(track for track in self.tracks() if track["copies"] == 2)
        resource = f"/tracks/{track['id']}"

        # 来源换成另一根目录时只降低可用性，保留该来源的副本关联。
        parked = self.allowed / "parked"
        one.rename(parked)
        one.mkdir()
        lost = self.wait(self.scan(first["sourceId"], "full"))
        self.assertEqual(lost["reason"], "source_unavailable")
        self.assertEqual(self.catalog("GET", resource + "/availability", 200)["status"], "active")
        sources = {item["id"]: item for item in self.catalog("GET", "/sources", 200)["items"]}
        self.assertEqual(sources[first["sourceId"]]["status"], "degraded")
        one.rmdir()
        parked.rename(one)
        original.rename(self.root / original.name)
        self.wait(self.scan(first["sourceId"], "full"))
        available = self.catalog("GET", resource + "/availability", 200)
        self.assertEqual((available["status"], available["copies"]), ("active", 1))

        self.call("POST", "/v1/admin/members", 201, {
            "username": "member", "password": "isolated-test-password!", "role": "member",
        })
        member = self.call("POST", "/v1/auth/login", 200, {
            "username": "member", "password": "isolated-test-password!", "transport": "bearer",
        })["accessToken"]
        for action in ("delist", "restore"):
            self.catalog("POST", resource + "/" + action, 403, token=member)
            self.catalog("POST", resource + "/" + action, 401, token="")
        delisted = self.catalog("POST", resource + "/delist", 200)
        self.assertEqual(delisted["status"], "manual")
        self.assertTrue(delisted["delistedAt"].endswith("Z"))
        self.assertEqual(self.catalog("POST", resource + "/delist", 200), delisted)
        self.assertEqual(self.wait(self.scan(second["sourceId"], "full"))["state"], "completed")
        service.process.terminate()
        self.assertEqual(service.process.wait(10), 0)
        self.start()
        self.assertEqual(self.catalog("GET", resource + "/availability", 200), delisted)

        duplicate.unlink()
        self.assertEqual(self.catalog("POST", resource + "/restore", 409)["code"], "no_available_copy")
        self.wait(self.scan(second["sourceId"], "full"))
        manual = self.catalog("GET", resource + "/availability", 200)
        self.assertEqual((manual["status"], manual["copies"]), ("manual", 0))
        self.catalog("POST", resource + "/restore", 409)
        (self.root / original.name).rename(original)
        self.wait(self.scan(first["sourceId"], "full"))
        restored = self.catalog("POST", resource + "/restore", 200)
        self.assertEqual((restored["id"], restored["status"]), (track["id"], "active"))
        self.assertEqual(restored["delistedAt"], delisted["delistedAt"])
        self.assertGreater(restored["restoredAt"], restored["delistedAt"])

        original.rename(self.root / original.name)
        self.assertEqual(self.catalog("POST", resource + "/restore", 409)["code"], "no_available_copy")
        self.wait(self.scan(first["sourceId"], "full"))
        missing = self.catalog("GET", resource + "/availability", 200)
        self.assertEqual((missing["status"], missing["copies"]), ("missing", 0))
        (self.root / original.name).rename(original)
        self.wait(self.scan(first["sourceId"], "full"))
        self.assertEqual(self.catalog("GET", resource + "/availability", 200), restored)

    def test_cancel_concurrent_scan_and_recover_running_job(self):
        import sys

        self.require_media()
        gate = self.root / "pause-audio"
        entered = self.root / "entered-audio"
        tool = self.root / "controlled-ffprobe"
        tool.write_text(
            f"#!{sys.executable}\nimport os, pathlib, sys, time\n"
            f"gate = pathlib.Path({str(gate)!r})\n"
            f"if gate.exists() and gate.read_text() == str(os.fstat(0).st_ino):\n"
            f"    pathlib.Path({str(entered)!r}).touch()\n"
            f"    while pathlib.Path({str(gate)!r}).exists(): time.sleep(0.02)\n"
            f"os.execv({self.ffprobe!r}, [{self.ffprobe!r}, *sys.argv[1:]])\n",
            encoding="utf-8",
        )
        tool.chmod(0o700)
        self.env["EASYMUSIC_FFPROBE_PATH"] = str(tool)
        source = self.allowed / "library"
        source.mkdir()
        old = source / "good.flac"
        self.encode(old, "flac")
        server = self.start()
        initial = self.wait(self.register(source))
        self.assertEqual(initial["state"], "completed", initial)
        before = self.tracks()
        old.unlink()
        changed = source / "changed.flac"
        self.encode(changed, "flac", frequency=830)

        def block():
            gate.write_text(str(changed.stat().st_ino), encoding="utf-8")
            job = self.scan(initial["sourceId"])
            self.wait(job, ("running",))
            for _ in range(250):
                if entered.exists():
                    return job
                time.sleep(0.02)
            self.fail("探测进程未进入等待")

        active = block()
        self.catalog("POST", f"/sources/{initial['sourceId']}/scans", 409, {"mode": "full"})
        self.catalog("POST", f"/scans/{active['id']}/cancel", 202)
        self.assertEqual(self.wait(active)["state"], "canceled")
        self.assertEqual(self.tracks(), before)

        # 遍历开始后修改根目录，扫描过程发现输入不再一致。
        entered.unlink()
        active = block()
        (source / "arrived").mkdir()
        gate.unlink()
        incomplete = self.wait(active)
        self.assertEqual((incomplete["state"], incomplete["reason"]), ("failed", "scan_incomplete"))
        self.assertEqual(self.tracks(), before)

        entered.unlink()
        active = block()
        server.process.kill()
        server.process.wait(10)
        server = self.start()
        recovered = self.wait(active)
        self.assertEqual((recovered["state"], recovered["reason"]), ("failed", "interrupted"))
        self.assertEqual(self.tracks(), before)
        gate.unlink()
        self.assertEqual(self.wait(self.scan(initial["sourceId"]))["state"], "completed")
        self.assertNotEqual(self.tracks(), before)

        # 先持久化一批候选，再在下一首的探测期间杀死服务。
        import shutil
        checkpointed = self.tracks()
        for n in range(16):
            shutil.copyfile(changed, source / f"batch-{n:02d}.flac")
        entered.unlink()
        gate.write_text(str(changed.stat().st_ino), encoding="utf-8")
        active = self.scan(initial["sourceId"], "full")
        for _ in range(300):
            progress = self.catalog("GET", f"/scans/{active['id']}", 200)
            if entered.exists() and progress.get("checkpoint"):
                break
            time.sleep(0.02)
        else:
            self.fail("运行中任务没有持久化检查点")
        self.assertEqual(progress["state"], "running")
        self.assertIn(progress["parsed"], range(1, 17))
        self.assertEqual(self.tracks(), checkpointed)
        server.process.kill()
        server.process.wait(10)
        gate.unlink()
        self.start()
        resumed = self.wait(active)
        self.assertEqual((resumed["state"], resumed["files"], resumed["parsed"], resumed["duplicates"]),
                         ("completed", 17, 17, 16), resumed)
        self.assertEqual(self.tracks()[0]["copies"], 17)

        # 在全扫发布之前提交手工下架，发布结束后仍须保留裁决。
        resource = f"/tracks/{self.tracks()[0]['id']}"
        entered.unlink()
        gate.write_text(str(changed.stat().st_ino), encoding="utf-8")
        active = self.scan(initial["sourceId"], "full")
        for _ in range(250):
            if entered.exists():
                break
            time.sleep(0.02)
        else:
            self.fail("全扫未进入等待")
        delisted = self.catalog("POST", resource + "/delist", 200)
        gate.unlink()
        self.assertEqual(self.wait(active)["state"], "completed")
        self.assertEqual(self.catalog("GET", resource + "/availability", 200), delisted)
