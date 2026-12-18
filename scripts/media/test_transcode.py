from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import http.client
import json
from pathlib import Path
import subprocess
import tempfile
import threading
import time
import unittest

from service import Service, wire
from test_audio import check_multipart, stream, sample
from tool_gate import ToolGate


class Transcode(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.data = Path(temp.name)
        self.original = sample(self.data / "original.wav")
        self.calls = self.data / "calls"
        self.calls.touch()
        self.tool = self.data / "encode"
        self.tool.write_text("""#!/bin/sh
cd "$(dirname "$0")"
if test -f fail; then exit 1; fi
echo $$ >> calls
exec ffmpeg "$@"
""")
        self.tool.chmod(0o700)

    def start(self, *args):
        return Service(self.data, 0, "-sample", "-ffmpeg", self.tool, "-jobs", "1", *args)

    def play(self, quality, status=200, actual=None):
        with stream(self.server, track=f"1?quality={quality}") as r:
            self.assertEqual(r.status, status)
            if status == 200:
                self.assertEqual(r.getheader("X-Quality"), actual or str(quality))
                self.assertEqual(r.getheader("Content-Type"),
                                 "audio/wav" if quality == "original" else "audio/mp4")
            body = r.read()
            if status != 200:
                self.assertIsNone(r.getheader("X-Quality"))
                error = json.loads(body)
                self.assertEqual(error["requestId"], r.getheader("X-Request-Id"))
                self.assertEqual(error["code"], {400: "invalid_quality", 409: "transcode_disabled",
                                                 503: "transcode_failed", 410: "delisted"}[status])
            return body

    def probe(self, data, rate):
        path = self.data / "result"
        path.write_bytes(data)
        audio = json.loads(subprocess.check_output(["ffprobe", "-v", "error", "-show_streams",
                                                    "-of", "json", path]))["streams"][0]
        self.assertEqual(audio["codec_name"], "aac" if rate else "pcm_s16le")
        self.assertAlmostEqual(float(audio["duration"]), 30, delta=0.1)
        if rate:
            self.assertAlmostEqual(int(audio["bit_rate"]), rate * 1000, delta=rate * 200)
        subprocess.run(["ffmpeg", "-v", "error", "-xerror", "-i", path, "-f", "null", "-"], check=True)

    def test_profiles(self):
        with self.start() as self.server:
            self.assertIs(self.server.call("GET", "info")["transcode"], True)
            self.probe(self.play("original"), None)
            for q in (64, 128, 256):
                self.probe(self.play(q), q)
            self.play(200, 400)
            self.assertEqual(len(self.calls.read_text().splitlines()), 3)

    def count(self):
        return len(self.calls.read_text().splitlines())

    def clear(self, member="demo", status=204):
        actual, headers, body = wire(self.server.port, "DELETE", "audio-cache", member)
        self.assertEqual(actual, status)
        self.assertTrue(headers["X-Request-Id"])
        self.assertEqual(headers["Cache-Control"], "no-store")
        if status == 204:
            self.assertEqual(body, b"")

    def test_sharing(self):
        import socket
        probe = self.data / "probe"
        probe.write_text("""#!/bin/sh
echo $$ >> "$(dirname "$0")/probes"
exec ffprobe "$@"
""")
        probe.chmod(0o700)
        with self.start("-ffprobe", probe) as self.server, ThreadPoolExecutor(6) as pool:
            gate = threading.Barrier(6, timeout=5)
            encoding = threading.Event()

            def read(i):
                gate.wait()
                start = time.monotonic()
                if i == 0:
                    with socket.create_connection(("127.0.0.1", self.server.port)) as s:
                        s.sendall(b"GET /v1/audio/1?quality=128 HTTP/1.1\r\nHost: localhost\r\nX-P0-Member: demo\r\n\r\n")
                        self.assertTrue(encoding.wait(5))
                    return None
                with stream(self.server, track="1?quality=128") as r:
                    first = r.read(1)
                    elapsed = time.monotonic() - start
                    self.assertEqual(r.status, 200)
                    return first + r.read(), round(elapsed * 1000, 2)

            futures = [pool.submit(read, i) for i in range(6)]
            peak = [0, 0, 0]
            probes = self.data / "probes"
            while not all(f.done() for f in futures):
                encoders = self.calls.read_text().splitlines()
                if encoders:
                    encoding.set()
                # 排除启动时对源文件的探测，仅采样冷缓存请求中的产物校验。
                pids = [self.server.process.pid, *encoders[:1], *probes.read_text().splitlines()[1:2]]
                for i, pid in enumerate(pids):
                    try:
                        for line in Path(f"/proc/{pid}/status").read_text().splitlines():
                            if line.startswith("VmHWM:"):
                                peak[i] = max(peak[i], int(line.split()[1]))
                    except OSError:
                        pass
                time.sleep(.005)
            results = [f.result() for f in futures if f.result()]
            self.assertEqual(len(results), 5)
            self.clear("peer", 401)
            replay = self.play(128)
            with stream(self.server, "HEAD", "1?quality=128") as r:
                self.assertEqual(int(r.getheader("Content-Length")), len(replay))
                etag = r.getheader("ETag")
                self.assertEqual(r.read(), b"")
            with stream(self.server, track="1?quality=128", Range="bytes=100-", **{"If-Range": etag}) as r:
                self.assertEqual(r.status, 206)
                self.assertEqual(r.read(), replay[100:])
            self.assertTrue(all(data == replay for data, _ in results))
            self.assertEqual(self.count(), 1)
            self.assertEqual(len(probes.read_text().splitlines()), 2)
            print("Go/FFmpeg/ffprobe KiB", peak, "首字节 ms", [t for _, t in results])
            with stream(self.server, track="1?quality=128") as r:
                first = r.read(1)
                self.clear()
                (self.data / "delisted").touch()
                self.play(128, 410)
                self.assertEqual(first + r.read(), replay)
            (self.data / "delisted").unlink()
            self.play(128)
            self.assertEqual(self.count(), 2)
            (self.data / "delisted").touch()
            self.play(128, 410)

    def test_cache(self):
        with self.start("-cache-bytes", "1340000") as self.server:
            for q in (64, 128, 64, 256, 64):
                self.play(q)
            self.assertEqual(self.count(), 3)
            self.play(128)
            self.assertEqual(self.count(), 4)
        with self.start("-cache-bytes", "1") as self.server:
            (self.data / "fail").touch()
            before = set(self.data.iterdir())
            self.play(64, 503)
            self.assertEqual(set(self.data.iterdir()), before)
            self.assertFalse(list(self.data.glob("aac-*")))
            (self.data / "fail").unlink()
            self.assertEqual(self.play(64), self.play(64))
            self.assertEqual(self.count(), 6)

    def test_disabled_and_compatible(self):
        with Service(self.data, 0, "-sample") as self.server:
            self.play(128, 409)
            self.assertEqual(self.play("original"), self.original)
        path = self.data / "original.m4a"
        subprocess.run(["ffmpeg", "-v", "error", "-i", self.data / "original.wav",
                        "-b:a", "64k", "-movflags", "+faststart", path], check=True)
        with self.start("-aac") as self.server:
            self.assertEqual(self.play(128, actual="original"), path.read_bytes())
            self.assertEqual(self.count(), 0)

    def test_aac_same_profile(self):
        path = self.data / "original.m4a"
        for q in (64, 128, 256):
            subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", self.data / "original.wav",
                            "-b:a", f"{q}k", "-movflags", "+faststart", path], check=True)
            data = path.read_bytes()
            for jobs in ("0", "1"):
                with self.subTest(q=q, jobs=jobs), self.start("-aac", "-jobs", jobs) as self.server:
                    before = self.count()
                    self.assertEqual(self.play(q, actual="original"), data)
                    with stream(self.server, "HEAD", Range="bytes=0-3") as r:
                        self.assertEqual(r.status, 200)
                        self.assertEqual(r.getheader("Content-Type"), "audio/mp4")
                        self.assertEqual(int(r.getheader("Content-Length")), len(data))
                        self.assertEqual(r.read(), b"")
                    with stream(self.server, Range="bytes=0-3") as r:
                        self.assertEqual(r.status, 206)
                        self.assertEqual(r.getheader("Content-Type"), "audio/mp4")
                        self.assertEqual(r.read(), data[:4])
                    check_multipart(self, self.server, data, "audio/mp4")
                    self.assertEqual(self.count(), before)

    def test_aac_thresholds(self):
        # 仅替换源文件的探测码率，产物仍由真实 ffprobe 验证。
        path = self.data / "original.m4a"
        subprocess.run(["ffmpeg", "-v", "error", "-i", self.data / "original.wav",
                        "-b:a", "288k", path], check=True)
        data = path.read_bytes()
        metadata = json.loads(subprocess.check_output([
            "ffprobe", "-v", "error", "-show_entries", "stream=codec_name,duration,bit_rate",
            "-of", "json", path]))
        probe = self.data / "probe"
        probe.write_text("""#!/bin/sh
for path do :; done
case "$path" in
    */original.m4a) cat "$path.json" ;;
    *) exec ffprobe "$@" ;;
esac
""")
        probe.chmod(0o700)
        for q, target, upper in [(64, 64000, 64640), (128, 128000, 129280), (256, 256000, 258560)]:
            for rate in (target - 1, target, target + 1, upper, upper + 1, target + 10000):
                metadata["streams"][0]["bit_rate"] = str(rate)
                path.with_suffix(".m4a.json").write_text(json.dumps(metadata))
                for jobs in ("0", "1"):
                    before = self.count()
                    with self.subTest(rate=rate, jobs=jobs), self.start(
                            "-aac", "-ffprobe", probe, "-jobs", jobs) as self.server:
                        if rate <= upper:
                            self.assertEqual(self.play(q, actual="original"), data)
                        elif jobs == "0":
                            self.play(q, 409)
                        else:
                            product = self.play(q)
                            self.assertNotEqual(product, data)
                            self.probe(product, q)
                        self.assertEqual(self.count() - before, int(rate > upper and jobs == "1"))

    def gated_encoder(self):
        gate = ToolGate(self.data)
        self.tool.write_text(self.tool.read_text().replace("exec ffmpeg", "exec ./gated-ffmpeg"))
        return gate

    def test_clear_during_encoding(self):
        gate = self.gated_encoder()
        with self.start() as self.server, ThreadPoolExecutor(1) as pool, \
                closing(http.client.HTTPConnection("127.0.0.1", self.server.port, timeout=10)) as conn:
            with gate.pause() as wait:
                first = pool.submit(self.play, 64)
                wait()
                self.assertEqual(self.count(), 1)
                conn.request("GET", "/v1/audio/1?quality=128", headers={"X-P0-Member": "demo"})
                self.assertFalse(first.done())
                self.clear()
                self.assertEqual(self.count(), 1)
            with conn.getresponse() as response:
                self.assertEqual(response.status, 200)
                self.assertEqual(response.getheader("X-Quality"), "128")
                self.assertEqual(response.getheader("Content-Type"), "audio/mp4")
                self.assertTrue(response.read())
            self.assertEqual(first.result(), self.play(64))
            self.assertEqual(self.count(), 3)

    def test_partial_output(self):
        wrapper = self.tool.read_text()
        self.tool.write_text(wrapper.replace('exec ffmpeg "$@"', '''ffmpeg "$@" || exit 1
for path do :; done
truncate -s 64000 "$path"'''))
        with self.start() as self.server:
            self.play(128, 503)
            self.tool.write_text(wrapper)
            self.probe(self.play(128), 128)

    def test_six_complete(self):
        with self.start() as self.server, ThreadPoolExecutor(6) as pool:
            gate = threading.Barrier(6)

            def cold(_):
                gate.wait()
                return self.play(128)

            results = list(pool.map(cold, range(6)))
            self.assertEqual(len(set(results)), 1)
            self.assertEqual(self.count(), 1)
            subprocess.run(["ffmpeg", "-v", "error", "-i", "pipe:0", "-c", "copy",
                            self.data / "original.m4a"], input=results[0], check=True)
        with self.start("-aac") as self.server:
            self.probe(self.play(64), 64)

    def test_delist_during_encoding(self):
        gate = self.gated_encoder()
        with self.start() as self.server, ThreadPoolExecutor(1) as pool:
            with gate.pause() as wait:
                pending = pool.submit(self.play, 256, 410)
                wait()
                self.assertEqual(self.count(), 1)
                (self.data / "delisted").touch()
                self.play(256, 410)
            pending.result()
