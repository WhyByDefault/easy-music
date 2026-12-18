from concurrent.futures import ThreadPoolExecutor
from email.parser import BytesParser
from email.policy import default
import io
import json
import socket
import threading
import time
from contextlib import contextmanager
from hashlib import sha256
import http.client
from pathlib import Path
import tempfile
import unittest
import wave

from service import Service


def sample(path):
    # 48 kHz、双声道、16 位，固定 30 秒方波，完整传输明显大于本地套接字缓冲。
    with wave.open(str(path), "wb") as audio:
        audio.setparams((2, 2, 48000, 0, "NONE", ""))
        audio.writeframes((b"\x00\x10" * 100 + b"\x00\xf0" * 100) * 14400)
    return path.read_bytes()


@contextmanager
def stream(server, method="GET", track="1", member="demo", **headers):
    conn = http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)
    try:
        if member:
            headers["X-P0-Member"] = member
        conn.request(method, "/v1/audio/" + track, headers=headers)
        with conn.getresponse() as response:
            yield response
    finally:
        conn.close()


def check_multipart(test, server, data, mime):
    with stream(server, Range="bytes=0-21,100-180") as response:
        test.assertEqual(response.status, 206)
        body = response.read()
        test.assertEqual(int(response.getheader("Content-Length")), len(body))
        header = response.getheader("Content-Type")
        msg = BytesParser(policy=default).parsebytes(f"Content-Type: {header}\r\n\r\n".encode() + body)
        test.assertEqual(msg.get_content_type(), "multipart/byteranges")
        parts = list(msg.iter_parts())
        test.assertEqual(len(parts), 2)
        for part, (lo, hi) in zip(parts, [(0, 21), (100, 180)]):
            test.assertEqual(part["Content-Type"], mime)
            test.assertEqual(part["Content-Range"], f"bytes {lo}-{hi}/{len(data)}")
            test.assertEqual(part.get_payload(decode=True), data[lo:hi+1])


class Audio(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name, "original.wav")
        self.original = sample(self.path)
        self.size = len(self.original)
        self.etag = '"' + sha256(self.original).hexdigest() + '"'
        self.server = Service(directory.name, 0, "-sample")
        self.server.__enter__()
        self.addCleanup(self.server.__exit__)

    def test_preview(self):
        conn = http.client.HTTPConnection("127.0.0.1", self.server.port, timeout=5)
        self.addCleanup(conn.close)
        conn.request("GET", "/")
        with conn.getresponse() as response:
            self.assertEqual(response.status, 200)
            self.assertEqual(response.headers.get_content_type(), "text/html")
            page = response.read().decode()
            self.assertIn("原音", page)
            self.assertIn("<audio", page)

    def check_pcm(self, data):
        with wave.open(io.BytesIO(data)) as audio:
            self.assertEqual(audio.getparams()[:5], (2, 2, 48000, 1440000, "NONE"))
            self.assertEqual(len(audio.readframes(1440000)), 5760000)

    def test_original_and_head(self):
        for method in ["HEAD", "GET"]:
            with stream(self.server, method) as response:
                self.assertEqual(response.status, 200)
                self.assertEqual(response.getheader("ETag"), self.etag)
                self.assertEqual(response.getheader("Content-Type"), "audio/wav")
                self.assertEqual(response.getheader("Accept-Ranges"), "bytes")
                self.assertEqual(int(response.getheader("Content-Length")), self.size)
                data = response.read()
                self.assertEqual(data, b"" if method == "HEAD" else self.original)
                if method == "GET":
                    self.check_pcm(data)

    def test_head_ignores_range(self):
        for span in ["0-3", f"{self.size}-"]:
            with stream(self.server, "HEAD", Range="bytes=" + span) as response:
                self.assertEqual(response.status, 200)
                self.assertEqual(int(response.getheader("Content-Length")), self.size)

    def test_head_wire(self):
        # HTTP 高层客户端会忽略 HEAD 正文，直接检查直到连接关闭的全部字节。
        with socket.create_connection(("127.0.0.1", self.server.port), timeout=5) as conn:
            conn.sendall(b"HEAD /v1/audio/1 HTTP/1.1\r\nHost: localhost\r\n"
                         b"X-P0-Member: demo\r\nConnection: close\r\n\r\n")
            with conn.makefile("rb") as raw:
                header, body = raw.read().split(b"\r\n\r\n", 1)
        self.assertTrue(header.startswith(b"HTTP/1.1 200 "))
        self.assertEqual(body, b"")

    def test_precondition(self):
        self.assert_denied(412, "precondition_failed", **{"If-Match": '"stale"'})

    def test_range(self):
        for span, lo, hi in [("7-45", 7, 45), ("128-", 128, self.size - 1),
                             ("-80", self.size - 80, self.size - 1)]:
            with stream(self.server, Range="bytes=" + span) as response:
                self.assertEqual(response.status, 206)
                self.assertEqual(response.getheader("Content-Type"), "audio/wav")
                self.assertEqual(response.getheader("Content-Range"), f"bytes {lo}-{hi}/{self.size}")
                self.assertEqual(int(response.getheader("Content-Length")), hi - lo + 1)
                self.assertEqual(response.read(), self.original[lo:hi+1])
        check_multipart(self, self.server, self.original, "audio/wav")

    def test_overlapping_ranges_exceed_size(self):
        with stream(self.server, Range="bytes=0-,0-0") as response:
            self.assertEqual(response.status, 200)
            self.assertIsNone(response.getheader("Content-Range"))
            self.assertEqual(response.getheader("Content-Type"), "audio/wav")
            self.assertEqual(response.read(), self.original)

    def assert_denied(self, status, code, **kwargs):
        with stream(self.server, **kwargs) as response:
            self.assertEqual(response.status, status)
            self.assertEqual(response.getheader("Content-Type"), "application/json")
            if status == 416:
                self.assertEqual(response.getheader("Content-Range"), f"bytes */{self.size}")
            body = response.read()
            self.assertNotIn(str(self.path.parent).encode(), body)
            error = json.loads(body)
            self.assertEqual(error["status"], status)
            self.assertEqual(error["code"], code)
            self.assertTrue(error["requestId"])
            self.assertEqual(error["requestId"], response.getheader("X-Request-Id"))

    def test_unsatisfiable(self):
        for span in [f"{self.size}-", "8-2", "-0", "-000", ",".join(["1-4"] * 9)]:
            with self.subTest(span=span):
                self.assert_denied(416, "invalid_range", Range="bytes=" + span)

    def test_visibility(self):
        self.assert_denied(401, "unauthorized", member=None)
        self.assert_denied(401, "unauthorized", member="unknown", track="2")
        self.assert_denied(404, "unknown_track", track="2")
        with stream(self.server, Range="bytes=0-3") as response:
            self.assertEqual(response.read(), b"RIFF")
        moved = self.path.rename(self.path.with_suffix(".away"))
        self.assert_denied(503, "unavailable")
        self.path.symlink_to(moved)
        self.assert_denied(503, "unavailable")
        self.path.unlink()
        moved.rename(self.path)
        self.path.with_name("delisted").touch()
        self.assert_denied(410, "delisted", Range="bytes=1-2")
        self.assert_denied(410, "delisted", **{"If-None-Match": self.etag})

    def test_resume(self):
        with stream(self.server) as response:
            prefix = response.read(123457)
            self.assertEqual(len(prefix), 123457)
            etag = response.getheader("ETag")
        print(f"original_bytes={self.size} interrupted_bytes={len(prefix)} etag={etag}")
        for identity in [etag, '"stale"']:
            with stream(self.server, Range=f"bytes={len(prefix)}-", **{"If-Range": identity}) as response:
                self.assertEqual(response.status, 206 if identity == etag else 200)
                target = self.path.with_suffix(".part")
                target.write_bytes(prefix)
                resume(response, target, identity, self.size)
                self.assertEqual(target.read_bytes(), self.original)
                self.check_pcm(target.read_bytes())

    def test_concurrent(self):
        barrier = threading.Barrier(6, timeout=10)

        def read(index):
            barrier.wait()
            start = time.perf_counter_ns()
            with stream(self.server) as response:
                first = response.read(1)
                elapsed = (time.perf_counter_ns() - start) / 1e6
                self.assertEqual(response.status, 200)
                if index == 0:
                    self.assertEqual(first, b"R")
                else:
                    self.assertEqual(sha256(first + response.read()).digest(), sha256(self.original).digest())
                return round(elapsed, 3)

        with ThreadPoolExecutor(6) as pool:
            print("ttfb_ms", list(pool.map(read, range(6))))


def resume(response, target, identity, size):
    """续传示例。收到 200 时丢弃旧片段，206 必须与已有片段相接。"""
    if response.status == 206:
        offset = target.stat().st_size
        if (response.getheader("ETag") != identity
                or response.getheader("Content-Range") != f"bytes {offset}-{size-1}/{size}"):
            raise ValueError("片段不匹配")
        mode = "ab"
    elif response.status == 200:
        size = int(response.getheader("Content-Length"))
        mode = "wb"
    else:
        raise ValueError("下载失败")
    with target.open(mode) as dest:
        while block := response.read(65536):
            dest.write(block)
    if target.stat().st_size != size:
        raise ValueError("下载不完整")
