from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import tempfile
from threading import Thread
import unittest

from service import Service, request
from test_scan import tone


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
        b = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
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
            return self.reply(dict(status="succeeded", songName=title, jobId=key,
                                   fileSizeBytes=len(s.audio[title]),
                                   lyricsDownloadUrl="/v1/files/expired" if s.lyrics_expired else None,
                                   audioDownloadUrl="/v1/files/" + title))
        if self.path.startswith("/v1/files/"):
            return self.reply(s.audio[key][:80] if s.cut else s.audio[key])
        self.reply({}, 404)


class Imports(unittest.TestCase):
    def test_recovery(self):
        with tempfile.TemporaryDirectory() as root, ThreadingHTTPServer(("127.0.0.1", 0), Relay) as s:
            data = Path(root, "data")
            data.mkdir()
            music = Path(root, "music")
            tone(music / "local.wav")
            s.audio = {}
            for hz, title in enumerate(["A", "B", "C"], 550):
                path = Path(root, title + ".wav")
                tone(path, hz)
                s.audio[title] = path.read_bytes()
            s.audio["C"] = s.audio["A"]
            s.jobs, s.searches, s.created = {}, [], []
            s.cut = s.expire = s.lyrics_expired = False
            Thread(target=s.serve_forever, daemon=True).start()
            self.addCleanup(s.shutdown)
            args = ("-legacy", music, "-relay-port", str(s.server_port))

            def add(t, status=200, member="demo"):
                return request(app.port, "POST", "imports/add", dict(title=t, key=t, append=True),
                               status=status, member=member)

            with Service(data, 0, "-store", "new", *args) as app:
                token = app.call("POST", "legacy/preview")["token"]
                app.call("POST", "legacy/confirm", {"token": token})
                from concurrent.futures import ThreadPoolExecutor
                import time
                with ThreadPoolExecutor(1) as pool:
                    pending = pool.submit(add, "A")
                    deadline = time.monotonic() + 3
                    while not list(data.glob(".stage-*")) and time.monotonic() < deadline:
                        time.sleep(.001)
                    self.assertTrue(list(data.glob(".stage-*")))
                    stats = app.call("POST", "legacy/full")
                    self.assertEqual((stats["files"], stats["unsupported"]), (1, 0))
                    a = pending.result()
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
