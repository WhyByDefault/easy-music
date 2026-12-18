from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import sqlite3
import tempfile
from threading import Event, Thread
import unittest
from unittest.mock import patch

from service import Service, request
from test_audio import stream
from test_scan import tone
from tool_gate import ToolGate


class Relay(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, data, code=200):
        body = data if isinstance(data, bytes) else json.dumps(data).encode()
        self.send_response(code)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        s = self.server
        if s.require_key and self.headers.get("Authorization") != "Bearer test-only":
            return self.reply({}, 401)
        b = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/v1/parse-playlist":
            return self.reply({"tracks": [{"title": t} for t in s.titles]})
        if self.path == "/v1/search":
            title = b["query"]
            s.searches.append(title)
            return self.reply({"candidates": [dict(songName=title, candidateKey=title,
                                                    candidateId=title + "-new")]})
        if self.path == "/v1/jobs":
            title = b["candidateId"][:-4]
            if s.expire:
                s.expire = False
                return self.reply({}, 410)
            s.created.append(title)
            s.jobs[b["jobId"]] = title
            if s.lose_receipt:
                s.lose_receipt = False
                self.close_connection = True
                return
            return self.reply(dict(jobId=b["jobId"], status="queued"), 202)
        self.reply({}, 404)

    def do_GET(self):
        s = self.server
        key = self.path.split("/")[-1]
        if key == "expired":
            s.lyrics_expired = False
            return self.reply({}, 410)
        if self.path.startswith("/v1/jobs/") and key in s.jobs:
            title = s.jobs[key]
            s.polled.append(key)
            if s.states:
                return self.reply(dict(status=s.states.pop(0), jobId=key))
            lyrics = "/v1/files/L" if "L" in s.audio else None
            return self.reply(dict(status="succeeded", songName=title, jobId=key,
                                   fileSizeBytes=len(s.audio[title]),
                                   lyricsDownloadUrl="/v1/files/expired" if s.lyrics_expired else lyrics,
                                   audioDownloadUrl="/v1/files/" + title))
        if self.path.startswith("/v1/files/"):
            s.downloading.set()
            if not s.resume.wait(2):
                return self.reply({}, 503)
            return self.reply(s.audio[key][:80] if s.cut else s.audio[key])
        self.reply({}, 404)


class RelayServer(ThreadingHTTPServer):
    def __init__(self):
        super().__init__(("127.0.0.1", 0), Relay)
        self.audio, self.jobs = {}, {}
        self.require_key = False
        self.searches, self.created, self.polled, self.states = [], [], [], []
        self.cut = self.expire = self.lyrics_expired = self.lose_receipt = False
        self.downloading, self.resume = Event(), Event()
        self.resume.set()


class ImportRecovery(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.data, self.music = self.root / "data", self.root / "music"
        self.data.mkdir()
        tone(self.music / "keeper.wav")
        self.relay = RelayServer()
        self.addCleanup(self.relay.server_close)
        for hz, title in enumerate(("A", "B"), 550):
            path = self.root / (title + ".wav")
            tone(path, hz)
            self.relay.audio[title] = path.read_bytes()
        Thread(target=self.relay.serve_forever, kwargs={"poll_interval": .05}, daemon=True).start()
        self.addCleanup(self.relay.shutdown)

    def service(self, mode="new", *args):
        return Service(self.data, 0, "-store", mode, "-legacy", self.music,
                       "-relay-port", str(self.relay.server_port), *args)

    def add(self, app, title="A", member="demo", status=200, append=True):
        return request(app.port, "POST", "imports/add", dict(title=title, key=title, append=append),
                       status=status, member=member)

    def test_configured_media_tools(self):
        self.relay.require_key = True
        source = self.root / "samples"
        tone(source / "original.wav")
        calls = self.root / "calls"
        calls.touch()
        tool = self.root / "audio-tool"
        tool.write_text("""#!/bin/sh
if test -n "$AUDIORELAY_API_KEY"; then exit 1; fi
echo run >> "$(dirname "$0")/calls"
exec ffmpeg "$@"
""")
        tool.chmod(0o700)
        with patch.dict(os.environ, AUDIORELAY_API_KEY="test-only"), self.service(
                "new", "-sample", "-source", source, "-ffmpeg", tool, "-jobs", "1") as app:
            preview = app.call("POST", "legacy/preview")
            self.assertEqual(preview["unique"], 1)
            self.assertEqual(len(calls.read_text().splitlines()), 1)
            self.add(app)
            self.assertEqual(len(calls.read_text().splitlines()), 2)
            with stream(app, track="1?quality=64") as response:
                self.assertEqual(response.status, 200)
                self.assertTrue(response.read())
            self.assertEqual(len(calls.read_text().splitlines()), 3)

    def test_diagnostics(self):
        self.relay.require_key = self.relay.lose_receipt = True
        with tempfile.TemporaryFile(mode="w+") as log, patch.dict(os.environ, AUDIORELAY_API_KEY="test-only"):
            with Service(self.data, 0, "-store", "new", "-legacy", self.music,
                         "-relay-port", str(self.relay.server_port), stderr=log) as app:
                invalid = app.call("POST", "imports/add", {"key": "private-body"}, 400)
                failed = self.add(app, "private-candidate", status=502)
                self.assertEqual(self.relay.created, ["private-candidate"])
                self.music.rename(self.root / "offline")
                storage = app.call("POST", "legacy/preview", status=503)
            log.seek(0)
            diagnostics = log.read()
            for value in ("private-body", "private-candidate", "test-only", str(self.root)):
                self.assertNotIn(value, diagnostics + str([invalid, failed, storage]))
            self.assertEqual([json.loads(line) for line in diagnostics.splitlines()], [
                dict(requestId=invalid["requestId"], status=400, code="invalid"),
                dict(requestId=failed["requestId"], status=502, code="transfer_failed"),
                dict(requestId=storage["requestId"], status=503, code="storage"),
            ])

    def test_preview_validation(self):
        with self.service() as app:
            for titles in ([], ["A"] * 51, [" "], ["x" * 201]):
                with self.subTest(count=len(titles)):
                    self.relay.titles = titles
                    remote = app.call("POST", "imports/preview", dict(input="list"), 502)
                    local = app.call("POST", "imports/preview", dict(titles=titles), 400)
                    self.assertEqual((remote["code"], local["code"]), ("transfer_failed", "invalid"))

    def test_concurrent_reuse_without_append(self):
        with self.service() as app, ThreadPoolExecutor(2) as pool:
            results = list(pool.map(lambda m: self.add(app, member=m, append=False), ("demo", "peer")))
            self.assertEqual(results[0]["id"], results[1]["id"])
            self.assertEqual([x["member"] for x in results], ["demo", "peer"])
        # 无追加时接口没有任务列表，停服后只读核对持久化的发起者。
        with closing(sqlite3.connect((self.data / "p0.db").as_uri() + "?mode=ro", uri=True)) as db:
            self.assertEqual(db.execute("SELECT member,track FROM import_tasks ORDER BY member").fetchall(),
                             [(m, results[0]["id"]) for m in ("demo", "peer")])
        with self.service("open") as app:
            for m in ("demo", "peer"):
                self.assertEqual(request(app.port, "GET", "imports/playlist", member=m)["items"], [])
                self.assertEqual(self.add(app, member=m)["id"], results[0]["id"])
        self.assertEqual(self.relay.created, ["A"])

    def test_restore_missing_file(self):
        with self.service() as app:
            a = self.add(app)
            self.add(app, member="peer")
            b = self.add(app, "B")
        target = self.data / (a["id"] + ".audio")
        target.rename(self.root / "offline")
        with self.service("open") as app:
            preview = app.call("POST", "imports/preview", dict(titles=["A", "B"]))
            self.assertEqual([x["matched"] for x in preview["items"]], [False, True])
            self.assertEqual(app.call("GET", "imports/playlist?limit=1")["items"],
                             [dict(id=b["id"], title="B")])
            app.call("POST", "imports/add", {"title": "A"}, 502)
            original = self.relay.audio["A"]
            self.relay.audio["A"] = self.relay.audio["B"]
            self.add(app, member="peer", status=502)
            self.assertFalse(target.exists())
            self.relay.audio["A"] = original
            self.assertEqual(self.add(app, member="peer")["id"], a["id"])
            self.assertEqual(target.read_bytes(), original)
            self.assertEqual(self.relay.created, ["A", "B"])
            self.assertEqual([x["id"] for x in app.call("GET", "imports/playlist")["items"]],
                             [a["id"], b["id"]])
            target.rename(self.root / "offline2")
            self.relay.states = ["expired"]
            self.add(app, status=409)
            self.assertEqual(self.add(app, member="peer")["id"], a["id"])
            self.assertEqual(self.relay.created, ["A", "B", "A"])
            app.call("POST", f"legacy/tracks/{a['id']}/delist")
            target.rename(self.root / "offline3")
            self.add(app, member="peer", status=410)
            self.assertFalse(target.exists())

    def test_lyrics_fill_only_when_empty(self):
        with self.service() as app:
            a = self.add(app)
            self.assertEqual(a["lyrics"], "")
            for title, line in (("C", b"first"), ("D", b"second")):
                self.relay.audio[title] = self.relay.audio["A"]
                self.relay.audio["L"] = line
                result = self.add(app, title)
                self.assertEqual((result["id"], result["lyrics"]), (a["id"], "first"))
            self.assertEqual(len(app.call("GET", "imports/playlist")["items"]), 1)
        with self.service("open") as app:
            self.assertEqual(self.add(app)["lyrics"], "first")

    def test_local_copy_survives_missing_import(self):
        local = self.music / "local.wav"
        local.write_bytes(self.relay.audio["A"])
        local.with_suffix(".lrc").write_text("本地")
        with self.service() as app:
            token = app.call("POST", "legacy/preview")["token"]
            app.call("POST", "legacy/confirm", {"token": token})
            item = self.add(app)
            self.assertEqual(item["lyrics"], "本地")

            def check(copies, lyrics):
                tracks = app.call("GET", "legacy/tracks")["items"]
                self.assertIn(dict(id=item["id"], status="active", copies=copies, lyrics=lyrics), tracks)

            check(2, "本地")
            (self.data / (item["id"] + ".audio")).rename(self.root / "offline")
            check(1, "本地")
            self.assertEqual(app.call("POST", "imports/add", dict(title="A"))["id"], item["id"])
            local.unlink()
            app.call("POST", "legacy/incremental")
            check(0, "")
            app.call("POST", "imports/add", dict(title="A"), 502)
            app.call("POST", "legacy/full")
            self.assertIn(dict(id=item["id"], status="missing", copies=0, lyrics=""),
                          app.call("GET", "legacy/tracks")["items"])
            self.assertEqual(self.add(app)["lyrics"], "")
            check(1, "")

    def test_poll_and_recover_receipt(self):
        self.relay.lose_receipt = True
        with self.service() as app:
            self.add(app, status=502)
        self.relay.states = ["queued", "running"]
        with self.service("open") as app:
            a = self.add(app)
            self.assertEqual(self.relay.polled, list(self.relay.jobs) * 3)
            self.relay.states = ["failed"]
            self.add(app, "B", status=409)
            self.relay.cut = True
            self.add(app, "B", status=502)
            # 上游重启丢失任务，重试须使用原任务标识重新查询候选。
            job = self.relay.polled[-1]
            self.relay.jobs.clear()
            self.relay.cut = False
            b = self.add(app, "B")
            self.assertEqual(list(self.relay.jobs), [job])
            self.assertEqual(self.relay.created, ["A", "B", "B", "B"])
            self.assertEqual([x["id"] for x in app.call("GET", "imports/playlist")["items"]],
                             [a["id"], b["id"]])

    def test_running_timeout_then_resume(self):
        self.relay.states = ["running"] * 100
        with self.service() as app:
            self.assertEqual(self.add(app, status=502)["code"], "transfer_failed")
            self.assertTrue(self.relay.states)
            self.assertEqual(app.call("GET", "imports/playlist")["items"], [])
            self.relay.states.clear()
            item = self.add(app)
            self.assertEqual(self.relay.created, ["A"])
            self.assertEqual(app.call("GET", "imports/playlist")["items"],
                             [dict(id=item["id"], title="A")])

    def test_peer_after_lost_receipt(self):
        self.relay.lose_receipt = True
        with self.service() as app:
            self.add(app, status=502)
        with self.service("open") as app:
            peer = self.add(app, member="peer")
            self.assertEqual(self.add(app)["id"], peer["id"])
            self.assertEqual(self.relay.created, ["A"])
            for member in ("demo", "peer"):
                items = request(app.port, "GET", "imports/playlist", member=member)["items"]
                self.assertEqual(items, [dict(id=peer["id"], title="A")])

    def test_delist_before_append(self):
        with self.service() as app, ThreadPoolExecutor(1) as pool:
            a = self.add(app, append=False)
            self.relay.audio["C"] = self.relay.audio["A"]
            self.relay.downloading.clear()
            self.relay.resume.clear()
            pending = pool.submit(self.add, app, "C", "peer", 410)
            try:
                self.assertTrue(self.relay.downloading.wait(2))
                app.call("POST", f"legacy/tracks/{a['id']}/delist")
            finally:
                self.relay.resume.set()
            self.assertEqual(pending.result()["code"], "delisted")
            self.assertEqual(request(app.port, "GET", "imports/playlist", member="peer")["items"], [])


class Imports(unittest.TestCase):
    def test_recovery(self):
        with tempfile.TemporaryDirectory() as root, RelayServer() as s:
            data = Path(root, "data")
            data.mkdir()
            music = Path(root, "music")
            tone(music / "local.wav")
            for hz, title in enumerate(["A", "B", "C"], 550):
                path = Path(root, title + ".wav")
                tone(path, hz)
                s.audio[title] = path.read_bytes()
            s.audio["C"] = s.audio["A"]
            Thread(target=s.serve_forever, daemon=True).start()
            self.addCleanup(s.shutdown)
            gate = ToolGate(Path(root))
            args = ("-legacy", music, "-relay-port", str(s.server_port), "-ffmpeg", gate.tool)

            def add(t, status=200, member="demo"):
                return request(app.port, "POST", "imports/add", dict(title=t, key=t, append=True),
                               status=status, member=member)

            with Service(data, 0, "-store", "new", *args) as app:
                token = app.call("POST", "legacy/preview")["token"]
                app.call("POST", "legacy/confirm", {"token": token})
                with ThreadPoolExecutor(1) as pool:
                    with gate.pause() as wait:
                        pending = pool.submit(add, "A")
                        wait()
                        self.assertEqual(len(list(data.glob(".stage-*"))), 1)
                        stats = app.call("POST", "legacy/full")
                        self.assertEqual((stats["files"], stats["unsupported"]), (1, 0))
                    a = pending.result()
                    self.assertFalse(list(data.glob(".stage-*")))
                s.expire = True
                add("B", 409)
                s.cut = True
                add("B", 502)
                self.assertEqual(s.searches, ["A", "B", "B"])
                self.assertEqual(len(app.call("GET", "imports/playlist")["items"]), 1)
                self.assertEqual(app.call("POST", "legacy/full")["files"], 1)
            s.cut = False
            with Service(data, 0, "-store", "open", *args) as app:
                b = add("B")
                self.assertEqual(add("B"), b)
                self.assertEqual(s.created, ["A", "B"])
                items = app.call("GET", "imports/playlist")["items"]
                self.assertEqual([x["id"] for x in items], [a["id"], b["id"]])
                app.call("POST", f"legacy/tracks/{a['id']}/delist")
                app.call("POST", "imports/add", {"title": "A"}, 410)
                s.lyrics_expired = True
                add("C", 409, "peer")
                add("C", 410, "peer")
                self.assertEqual(add("B", member="peer")["id"], b["id"])
                self.assertEqual(s.created.count("B"), 1)
                self.assertEqual(len(list(data.glob("*.audio"))), 2)
                self.assertFalse(list(data.glob(".stage-*")))
                self.assertEqual(app.call("POST", "legacy/full")["files"], 1)
                self.assertEqual(len(app.call("GET", "imports/playlist")["items"]), 1)
            with Service(data, 0, "-store", "open") as app:
                before = list(s.searches)
                add("B", 409)
                self.assertEqual(app.call("POST", "imports/preview", {"titles": ["B"]})["items"],
                                 [{"title": "B", "matched": True}])
                self.assertEqual(before, s.searches)

    def test_local_only(self):
        with tempfile.TemporaryDirectory() as root:
            music, data = Path(root, "music"), Path(root, "data")
            data.mkdir()
            tone(music / "Wind.wav")
            with Service(data, 0, "-store", "new", "-legacy", music) as app:
                token = app.call("POST", "legacy/preview")["token"]
                app.call("POST", "legacy/confirm", {"token": token})
                preview = app.call("POST", "imports/preview", {"titles": ["Wind"]})
                self.assertTrue(preview["items"][0]["matched"])
                app.call("POST", "imports/add", {"title": "Wind", "append": True})
                self.assertEqual(app.call("GET", "imports/playlist")["items"][0]["title"], "Wind")
