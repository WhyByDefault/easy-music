"""P1-09 / V13 正式原音 HTTP 验收，使用临时曲库及合成媒体。"""

from email import policy
from email.parser import BytesParser
from hashlib import sha256
import http.client
import json
import os
from pathlib import Path
import shlex
import shutil
import socket
import statistics
import subprocess
import tempfile
import time
import unittest

from test_auth import http_call, parse_set_cookies
from test_bootstrap import EasyMusicProcess


class OriginalAudioTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.data = self.root / "data"
        self.music = self.root / "music"
        self.data.mkdir()
        self.music.mkdir()
        self.env = {"EASYMUSIC_DATA_DIR": str(self.data), "EASYMUSIC_PORT": "0",
                    "EASYMUSIC_ALLOWED_SOURCE_ROOTS": str(self.music)}

    def start(self):
        self.log = self.enterContext(tempfile.TemporaryFile(mode="w+"))
        server = self.enterContext(EasyMusicProcess(self.env, stderr=self.log))
        self.port = server.port
        status, _, data, _ = http_call(self.port, "POST", "/v1/bootstrap/admin", {
            "setupToken": (self.data / "bootstrap.token").read_text().strip(),
            "username": "owner", "password": "isolated-audio-password!", "transport": "bearer",
        })
        self.assertEqual(status, 201)
        self.owner = json.loads(data)["accessToken"]

    def audio(self, expected, track="0" * 64, *, method="GET", token=None, headers=None, cookies=None, quality=""):
        request = dict(headers or {})
        if token:
            request["Authorization"] = f"Bearer {token}"
        path = f"/v1/audio/{track}{quality}"
        if method == "HEAD":
            request.update({"Host": f"127.0.0.1:{self.port}", "Connection": "close"})
            if cookies:
                request["Cookie"] = "; ".join(f"{key}={val}" for key, val in cookies.items())
            # 直接读取 TCP 响应，避免 HTTP 客户端替服务端丢弃误发的正文。
            raw = f"HEAD {path} HTTP/1.1\r\n" + "".join(f"{key}: {val}\r\n" for key, val in request.items())
            with socket.create_connection(("127.0.0.1", self.port), timeout=10) as conn:
                conn.sendall((raw + "\r\n").encode())
                with conn.makefile("rb") as wire:
                    status = int(wire.readline().split()[1])
                    reply = http.client.parse_headers(wire)
                    data = wire.read()
        else:
            status, reply, data, _ = http_call(self.port, method, path, headers=request, cookies=cookies)
        self.assertEqual(status, expected, (method, data if status >= 400 else reply))
        self.assertTrue(reply["X-Request-Id"])
        self.assertEqual(reply["Cache-Control"], "no-store")
        if method == "HEAD" or status == 304:
            self.assertEqual(data, b"")
        if method != "HEAD" and status >= 400:
            error = json.loads(data)
            self.assertEqual(error["status"], status)
            self.assertEqual(error["requestId"], reply["X-Request-Id"])
            self.assertNotIn(str(self.root).encode(), data)
        return reply, data

    def test_official_endpoint_checks_account_before_track(self):
        self.start()
        for method in ("GET", "HEAD"):
            self.audio(401, method=method, headers={"X-P0-Member": "demo", "Range": "bytes=0-1"})
            self.audio(404, method=method, token=self.owner)
        status, _, body, _ = http_call(self.port, "GET", "/v1/info")
        self.assertEqual(status, 200)
        self.assertTrue(json.loads(body)["audio"])

    def catalog(self, method, endpoint, expected, body=None):
        return self.call(method, "/v1/admin/catalog" + endpoint, expected, body)

    def call(self, method, path, expected, body=None):
        status, _, raw, _ = http_call(self.port, method, path, body, {"Authorization": f"Bearer {self.owner}"})
        self.assertEqual(status, expected, (path, raw))
        return json.loads(raw) if raw else None

    def setup_media_tools(self):
        self.ffmpeg = shutil.which("ffmpeg")
        ffprobe = shutil.which("ffprobe")
        if not self.ffmpeg or not ffprobe:
            self.skipTest("合成媒体验收需要 ffmpeg 与 ffprobe")
        self.tool_log = self.root / "media-tools.log"
        for tool, exe in (("ffmpeg", self.ffmpeg), ("ffprobe", ffprobe)):
            wrapper = self.root / tool
            wrapper.write_text(f"#!/bin/sh\nprintf x >> {shlex.quote(str(self.tool_log))}\n"
                               f"exec {shlex.quote(exe)} \"$@\"\n")
            wrapper.chmod(0o700)
            self.env["EASYMUSIC_" + tool.upper() + "_PATH"] = str(wrapper)

    def media(self, *args):
        subprocess.run([self.ffmpeg, "-v", "error", "-xerror", "-nostdin", *map(str, args)],
                       check=True, timeout=30)

    def tone(self, path, tone, codec, *args):
        path.parent.mkdir(parents=True, exist_ok=True)
        self.media("-f", "lavfi", "-i", f"sine=frequency={tone}:duration=0.5", "-c:a", codec, *args, path)

    def decode(self, name, media):
        target = self.root / name
        target.write_bytes(media)
        self.media("-i", target, "-map", "0:a:0", "-f", "null", "-")

    def register(self, root):
        return self.catalog("POST", "/sources", 202, {"path": str(root)})

    def wait(self, job, state="completed", reason=None):
        for _ in range(900):
            result = self.catalog("GET", f"/scans/{job['id']}", 200)
            if result["state"] in ("completed", "failed", "canceled"):
                self.assertEqual(result["state"], state, result)
                if reason:
                    self.assertEqual(result["reason"], reason)
                return
            time.sleep(0.025)
        self.fail(f"扫描未完成，预期终态 {state}")

    def scan(self, src, state="completed", reason=None):
        self.wait(self.catalog("POST", f"/sources/{src}/scans", 202, {"mode": "full"}), state, reason)

    def tracks(self):
        return self.catalog("GET", "/tracks", 200)["items"]

    def member(self):
        self.member_info = self.call("POST", "/v1/admin/members", 201, {
            "username": "listener", "password": "isolated-audio-password!", "role": "member",
        })
        return self.login("listener")[0]["accessToken"]

    def login(self, username, transport="bearer"):
        status, _, data, cookies = http_call(self.port, "POST", "/v1/auth/login", {
            "username": username, "password": "isolated-audio-password!", "transport": transport,
        })
        self.assertEqual(status, 200, data)
        return json.loads(data), parse_set_cookies(cookies)[0]

    def assert_media(self, status, headers, data, mime, digest, length, expected):
        self.assertEqual(headers["Content-Type"], mime)
        self.assertEqual(headers["Content-Length"], str(length))
        self.assertEqual(headers["X-Quality"], "original")
        self.assertEqual(headers["Accept-Ranges"], "bytes")
        self.assertEqual(headers["ETag"], f'"{digest}"')
        self.assertEqual(data, expected, status)

    def test_member_ranges_exact_bytes_and_conditions(self):
        self.setup_media_tools()
        paths = [(self.music / "long.flac", "audio/flac"), (self.music / "short.mp3", "audio/mpeg")]
        for i, (path, _) in enumerate(paths):
            self.tone(path, 330 + i * 110, ["flac", "libmp3lame"][i])
        self.start()
        member = self.member()
        self.wait(self.register(self.music))
        tool_calls = self.tool_log.stat().st_size
        tracks = {track["metadata"]["title"]["value"]: track["id"] for track in self.tracks()}
        self.assertEqual(set(tracks), {path.stem for path, _ in paths})
        for path, mime in paths:
            track = tracks[path.stem]
            original = path.read_bytes()
            digest = sha256(original).hexdigest()
            length = len(original)
            etag = f'"{digest}"'

            def read(code, *, method="GET", **headers):
                return self.audio(code, track, method=method, token=member, headers=headers)

            reply, data = read(200)
            self.assert_media(200, reply, data, mime, digest, length, original)
            self.decode("complete" + path.suffix, data)

            reply, data = read(200, method="HEAD", Range="bytes=10-19")
            self.assert_media(200, reply, data, mime, digest, length, b"")
            self.assertIsNone(reply.get("Content-Range"))

            cases = (
                ("bytes=10-19", 10, 20),
                ("bytes=40-", 40, length),
                ("bytes=-17", length - 17, length),
                (f"bytes={length-8}-{length+5}", length - 8, length),
                (f"bytes={length+7}-,10-19", 10, 20),
            )
            for request, start, end in cases:
                reply, data = read(206, Range=request, **{"If-Range": etag})
                self.assert_media(206, reply, data, mime, digest, end - start, original[start:end])
                self.assertEqual(reply["Content-Range"], f"bytes {start}-{end - 1}/{length}")

            for windows in (((2, 5), (12, 20)), ((2, 5), (3, 7)), tuple((i * 2, i * 2 + 1) for i in range(8))):
                request = "bytes=" + ",".join(f"{start}-{end - 1}" for start, end in windows)
                reply, data = read(206, Range=request)
                self.assertTrue(reply["Content-Type"].startswith("multipart/byteranges; boundary="))
                self.assertIsNone(reply.get("Content-Range"))
                self.assert_media(206, reply, data, reply["Content-Type"], digest, len(data), data)
                entity = BytesParser(policy=policy.default).parsebytes(
                    b"Content-Type: " + reply["Content-Type"].encode() + b"\r\n\r\n" + data)
                parts = list(entity.iter_parts())
                self.assertEqual(len(parts), len(windows))
                for part, (start, end) in zip(parts, windows):
                    self.assertEqual(part.get_content_type(), mime)
                    self.assertEqual(part["Content-Range"], f"bytes {start}-{end - 1}/{length}")
                    self.assertEqual(part.get_payload(decode=True), original[start:end])

            reply, data = read(200, Range="bytes=0-,0-0")
            self.assert_media(200, reply, data, mime, digest, length, original)
            for bad in (f"bytes={length}-", "bytes=-0", "bytes=3-1", "bytes=0-0," * 8 + "0-0",
                        "bytes=1-2,", "bytes=", "items=0-1"):
                reply, data = read(416, Range=bad)
                self.assertEqual(reply["Content-Range"], f"bytes */{length}")
                self.assertEqual(reply["Content-Type"], "application/json")
                self.assertEqual(json.loads(data)["code"], "invalid_range")

            for value in (etag, "*", f"W/{etag}, {etag}"):
                reply, data = read(206, Range="bytes=10-14", **{"If-Match": value})
                self.assertEqual(data, original[10:15])
            for value in ('"unrelated"', "W/" + etag):
                _, data = read(412, Range="bytes=0-1", **{"If-Match": value})
                self.assertEqual(json.loads(data)["code"], "precondition_failed")
                read(412, method="HEAD", **{"If-Match": value})
            for value in (etag, "*", "W/" + etag):
                for method in ("GET", "HEAD"):
                    reply, _ = read(304, method=method, Range="bytes=0-1", **{"If-None-Match": value})
                    self.assertEqual(reply["ETag"], etag)
                    self.assertNotIn("Content-Range", reply)
            for value in ('"unrelated"', "W/" + etag, "Sun, 06 Nov 1994 08:49:37 GMT", f'{etag}, "unrelated"'):
                reply, data = read(200, Range="bytes=0-1", **{"If-Range": value})
                self.assert_media(200, reply, data, mime, digest, length, original)
            for bad in ("bytes=3-1", "bytes=0-0," * 8 + "0-0"):
                reply, data = read(200, Range=bad, **{"If-Range": '"stale"'})
                self.assert_media(200, reply, data, mime, digest, length, original)
                self.assertIsNone(reply.get("Content-Range"))
                reply, data = read(416, Range=bad, **{"If-Range": etag})
                self.assertEqual(reply["Content-Range"], f"bytes */{length}")
                self.assertEqual(json.loads(data)["code"], "invalid_range")
                _, data = read(412, Range=bad, **{"If-Range": '"stale"', "If-Match": '"different"'})
                self.assertEqual(json.loads(data)["code"], "precondition_failed")
            reply, data = read(200, **{"If-Range": '"stale"', "If-Modified-Since": "Sun, 06 Nov 2094 08:49:37 GMT"})
            self.assert_media(200, reply, data, mime, digest, length, original)

        self.assertEqual(self.tool_log.stat().st_size, tool_calls, "原音请求启动了媒体工具")

    def test_copy_swap_and_same_size_edit_require_safe_resume(self):
        self.setup_media_tools()
        mp4 = self.music / "one" / "one.m4a"
        other = self.music / "two" / "two.alac"
        self.tone(mp4, 440, "alac", "-metadata", "title=original")
        other.parent.mkdir()
        self.media("-i", mp4, "-map", "0:a:0", "-c", "copy", "-f", "mp4", "-brand", "mp42",
                   "-movflags", "+faststart", "-metadata", "title=replacement", other)
        same_mtime = 1_600_000_000
        os.utime(mp4, (same_mtime, same_mtime))
        os.utime(other, (same_mtime, same_mtime))
        self.start()
        member = self.member()
        first = self.register(mp4.parent)
        self.wait(first)
        track = self.tracks()[0]["id"]
        initial = mp4.read_bytes()
        etag = f'"{sha256(initial).hexdigest()}"'
        reply, prefix = self.audio(206, track, token=member, headers={"Range": "bytes=0-79"})
        self.assertEqual(reply["ETag"], etag)
        self.assertEqual(prefix, initial[:80])
        self.wait(self.register(other.parent))
        tracks = self.tracks()
        self.assertEqual([item["id"] for item in tracks], [track])
        copies = self.catalog("GET", f"/tracks/{track}/copies", 200)["items"]
        self.assertEqual(len(copies), 2)

        offline = mp4.parent.rename(self.music / "offline")
        tools = self.tool_log.stat().st_size
        reply, data = self.audio(200, track, token=member, headers={"Range": "bytes=80-", "If-Range": etag})
        replacement = other.read_bytes()
        changed = sha256(replacement).hexdigest()
        self.assertEqual(initial[8:12], b"M4A ")
        self.assertEqual(replacement[8:12], b"mp42")
        self.assert_media(200, reply, data, "audio/mp4", changed, len(replacement), replacement)
        self.assertNotEqual(etag, reply["ETag"])
        self.decode("overwritten.m4a", data)
        _, rejected = self.audio(412, track, token=member, headers={"Range": "bytes=80-", "If-Match": etag})
        self.assertEqual(json.loads(rejected)["code"], "precondition_failed")
        _, tail = self.audio(206, track, token=member, headers={"Range": "bytes=80-", "If-Range": reply["ETag"]})
        self.assertEqual(replacement[:80] + tail, replacement)
        self.decode("resumed.m4a", replacement[:80] + tail)
        self.assertEqual(self.tool_log.stat().st_size, tools)

        # 保留 inode、大小与 mtime 的改写也要比对实际容器字节。
        with other.open("r+b") as f:
            f.seek(100)
            f.write(bytes([replacement[100] ^ 1]))
        os.utime(other, (same_mtime, same_mtime))
        _, rejected = self.audio(503, track, token=member)
        self.assertEqual(json.loads(rejected)["code"], "audio_unavailable")
        other.write_bytes(replacement)
        os.utime(other, (same_mtime, same_mtime))
        offline.rename(mp4.parent)

    def test_member_and_cookie_audition_share_availability(self):
        self.setup_media_tools()
        source = self.music / "mounted"
        audio = source / "main.flac"
        self.tone(audio, 550, "flac")
        self.tone(source / "keeps-source-nonempty.flac", 771, "flac")
        self.start()
        member = self.member()
        _, cookies = self.login("owner", "cookie")
        first = self.register(source)
        self.wait(first)
        track = next(item["id"] for item in self.tracks() if item["metadata"]["title"]["value"] == "main")
        raw = audio.read_bytes()
        digest = sha256(raw).hexdigest()

        def check(code, business_code=None):
            for actor in ({"token": member}, {"cookies": cookies}):
                reply, data = self.audio(code, track, headers={"Range": "bytes=0-11"}, **actor)
                if code == 206:
                    self.assert_media(code, reply, data, "audio/flac", digest, 12, raw[:12])
                else:
                    self.assertEqual(json.loads(data)["code"], business_code)
                self.audio(code if code != 206 else 200, track, method="HEAD", **actor)

        check(206)
        _, data = self.audio(404, token=member)
        self.assertEqual(json.loads(data)["code"], "unknown_track")
        info = self.member_info
        self.call("PATCH", f"/v1/admin/members/{info['id']}/status", 204, {"status": "disabled"})
        self.audio(401, track, token=member)
        self.call("PATCH", f"/v1/admin/members/{info['id']}/status", 204, {"status": "active"})
        self.audio(401, track, token=member)
        member = self.login("listener")[0]["accessToken"]

        offline = source.rename(self.music / "offline")
        check(503, "audio_unavailable")
        self.scan(first["sourceId"], "failed", "source_unavailable")
        check(503, "audio_unavailable")
        offline.rename(source)
        self.scan(first["sourceId"])
        check(206)

        audio.unlink()
        check(503, "audio_unavailable")
        self.scan(first["sourceId"])
        check(404, "track_missing")
        audio.write_bytes(raw)
        self.scan(first["sourceId"])
        check(206)

        uri = f"/tracks/{track}"
        self.catalog("POST", uri + "/delist", 200)
        check(410, "track_delisted")
        self.scan(first["sourceId"])
        check(410, "track_delisted")
        self.catalog("POST", uri + "/restore", 200)
        check(206)

        _, data = self.audio(400, track, token=member, quality="?quality=unknown")
        self.assertEqual(json.loads(data)["code"], "invalid_quality")
        self.log.seek(0)
        logs = self.log.read()
        for private in (str(self.root), member, self.owner, "isolated-audio-password!"):
            self.assertNotIn(private, logs)
        self.assertIn('"code":"track_delisted"', logs)

    def test_changed_file_after_range_headers_logs_interrupted_stream(self):
        self.setup_media_tools()
        original = self.music / "interrupted.flac"
        self.media("-f", "lavfi", "-i", "anoisesrc=amplitude=0.9:sample_rate=48000:duration=80:seed=27",
                   "-ac", "2", "-c:a", "flac", "-sample_fmt", "s32", original)
        source = original.read_bytes()
        self.assertGreater(len(source), 8 << 20)
        self.start()
        member = self.member()
        self.wait(self.register(self.music))
        track = self.tracks()[0]["id"]
        digest = sha256(source).hexdigest()
        request = {"Range": "bytes=1-", "If-Range": f'"{digest}"'}
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        self.addCleanup(conn.close)
        conn.connect()
        conn.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 64 << 10)
        conn.request("GET", f"/v1/audio/{track}", headers={**request, "Authorization": f"Bearer {member}"})
        response = conn.getresponse()
        self.assertEqual(response.status, 206)
        self.assertEqual(response.headers["Content-Length"], str(len(source) - 1))
        request_id = response.headers["X-Request-Id"]
        self.assertTrue(request_id)
        self.assertEqual(response.read(4096), source[1:4097])
        # 限小接收缓冲区，在响应仍写入时改变正在交付的文件版本。
        with original.open("r+b") as changed:
            changed.write(b"\x00")
        with self.assertRaises(http.client.IncompleteRead) as failure:
            response.read()
        self.assertLess(len(failure.exception.partial), len(source) - 4097)
        conn.close()

        reply, failure_body = self.audio(503, track, token=member)
        self.assertEqual(json.loads(failure_body)["code"], "audio_unavailable")
        with original.open("r+b") as changed:
            changed.write(source[:1])
        resumed, retry_body = self.audio(206, track, token=member, headers=request)
        self.assert_media(206, resumed, retry_body, "audio/flac", digest, len(source) - 1, source[1:])
        # 响应体读取完成与服务端写入请求日志之间仍有调度窗口。
        expected_ids = {request_id, reply["X-Request-Id"], resumed["X-Request-Id"]}
        deadline = time.monotonic() + 5
        while True:
            logs = os.pread(self.log.fileno(), os.fstat(self.log.fileno()).st_size, 0)
            events = {entry["requestId"]: entry for line in logs.splitlines() if (entry := json.loads(line)).get("requestId")}
            if expected_ids <= events.keys() or time.monotonic() >= deadline:
                break
            time.sleep(0.01)
        self.assertTrue(expected_ids <= events.keys(), "请求完成日志未在期限内写入")
        self.assertEqual(events[request_id]["status"], 206)
        self.assertEqual(events[request_id].get("code"), "audio_stream_interrupted")
        self.assertEqual(events[reply["X-Request-Id"]]["code"], "audio_unavailable")
        self.assertIsNone(events[resumed["X-Request-Id"]].get("code"))

    def test_throttled_original_keeps_streaming_past_global_deadline(self):
        self.setup_media_tools()
        original = self.music / "slow.flac"
        self.media("-f", "lavfi", "-i", "anoisesrc=amplitude=0.9:sample_rate=48000:duration=150:seed=27",
                   "-ac", "2", "-c:a", "flac", "-sample_fmt", "s32", original)
        self.start()
        member = self.member()
        self.wait(self.register(self.music))
        track = self.tracks()[0]["id"]
        length = original.stat().st_size
        self.assertGreater(length, 18 * (1 << 20))
        with original.open("rb") as f:
            expected = sha256()
            while chunk := f.read(1 << 20):
                expected.update(chunk)
            digest = expected.hexdigest()
        start = time.monotonic()
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        self.addCleanup(conn.close)
        conn.connect()
        conn.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 64 << 10)
        conn.request("GET", f"/v1/audio/{track}", headers={"Authorization": f"Bearer {member}"})
        response = conn.getresponse()
        self.assertEqual(response.status, 200)
        self.assertEqual(int(response.headers["Content-Length"]), length)
        self.assertEqual(response.headers["ETag"], f'"{digest}"')
        received, actual = 0, sha256()
        while received < length:
            elapsed = received / length * 36
            time.sleep(max(0, start + elapsed - time.monotonic()))
            chunk = response.read(1 << 20)
            self.assertTrue(chunk, "原音提前结束")
            actual.update(chunk)
            received += len(chunk)
        self.assertGreater(time.monotonic() - start, 30)
        self.assertEqual(actual.hexdigest(), digest)
        delays = []
        for _ in range(7):
            begin = time.monotonic()
            _, data = self.audio(206, track, token=member, headers={"Range": "bytes=0-1"})
            self.assertEqual(data, b"fL")
            delays.append((time.monotonic() - begin) * 1000)
        print(f"v13 slow_length={length} slow_seconds={time.monotonic()-start:.2f} "
              f"range_two_bytes_ms={[round(ms, 2) for ms in delays]} "
              f"range_two_bytes_median_ms={statistics.median(delays):.2f}")
