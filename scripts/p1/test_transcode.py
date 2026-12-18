"""P1-10 / V14 与 V15 正式并发 AAC 转码与磁盘 LRU 缓存端到端验收。"""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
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
import stat
import subprocess
import tempfile
import threading
import time
import unittest

from test_auth import http_call, parse_set_cookies
from test_bootstrap import EasyMusicProcess


class TranscodeAudioTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.data = self.root / "data"
        self.music = self.root / "music"
        self.data.mkdir()
        self.music.mkdir()
        self.base_env = {
            "EASYMUSIC_DATA_DIR": str(self.data),
            "EASYMUSIC_PORT": "0",
            "EASYMUSIC_ALLOWED_SOURCE_ROOTS": str(self.music),
            "EASYMUSIC_BOOTSTRAP_TOKEN": "secret-bootstrap-token-for-isolation-check",
        }
        self.server = None
        self.log = None

    def start(self, extra_env=None, *, bootstrap=True):
        self.stop()
        env = dict(self.base_env)
        if extra_env:
            env.update(extra_env)
        self.log = self.enterContext(tempfile.TemporaryFile(mode="w+"))
        self.server = EasyMusicProcess(env, stderr=self.log)
        self.server.__enter__()
        self.port = self.server.port
        if bootstrap:
            status, _, data, _ = http_call(
                self.port,
                "POST",
                "/v1/bootstrap/admin",
                {
                    "setupToken": self.base_env["EASYMUSIC_BOOTSTRAP_TOKEN"],
                    "username": "owner",
                    "password": "isolated-transcode-password!",
                    "transport": "bearer",
                },
            )
            self.assertEqual(status, 201, data)
            self.owner = json.loads(data)["accessToken"]

    def stop(self):
        if self.server is not None:
            self.server.__exit__(None, None, None)
            self.server = None

    def tearDown(self):
        self.stop()

    def call(self, method, path, expected, body=None, *, token=None, headers=None, cookies=None):
        req_headers = dict(headers or {})
        if token is not None:
            req_headers["Authorization"] = f"Bearer {token}"
        elif cookies is None:
            req_headers["Authorization"] = f"Bearer {self.owner}"
        status, reply, raw, set_cookies = http_call(
            self.port, method, path, body, req_headers, cookies=cookies
        )
        self.assertEqual(status, expected, (method, path, raw))
        self.assertTrue(reply["X-Request-Id"])
        self.assertEqual(reply["Cache-Control"], "no-store")
        return (json.loads(raw) if raw else None), reply, set_cookies

    def catalog(self, method, endpoint, expected, body=None):
        return self.call(method, "/v1/admin/catalog" + endpoint, expected, body)[0]

    def login(self, username, transport="bearer"):
        status, _, data, cookies = http_call(
            self.port,
            "POST",
            "/v1/auth/login",
            {
                "username": username,
                "password": "isolated-transcode-password!",
                "transport": transport,
            },
        )
        self.assertEqual(status, 200, data)
        return json.loads(data), parse_set_cookies(cookies)[0]

    def create_member(self, username="listener"):
        info, _, _ = self.call(
            "POST",
            "/v1/admin/members",
            201,
            {
                "username": username,
                "password": "isolated-transcode-password!",
                "role": "member",
            },
        )
        session, _ = self.login(username)
        return info, session["accessToken"]

    def audio(
        self,
        expected,
        track,
        *,
        method="GET",
        token=None,
        headers=None,
        cookies=None,
        quality="",
    ):
        request = dict(headers or {})
        if token:
            request["Authorization"] = f"Bearer {token}"
        path = f"/v1/audio/{track}{quality}"
        if method == "HEAD":
            request.update({"Host": f"127.0.0.1:{self.port}", "Connection": "close"})
            if cookies:
                request["Cookie"] = "; ".join(f"{k}={v}" for k, v in cookies.items())
            raw = f"HEAD {path} HTTP/1.1\r\n" + "".join(f"{k}: {v}\r\n" for k, v in request.items())
            with socket.create_connection(("127.0.0.1", self.port), timeout=30) as conn:
                conn.sendall((raw + "\r\n").encode())
                with conn.makefile("rb") as wire:
                    status = int(wire.readline().split()[1])
                    reply = http.client.parse_headers(wire)
                    data = wire.read()
        else:
            status, reply, data, _ = http_call(self.port, method, path, headers=request, cookies=cookies)
        self.assertEqual(status, expected, (method, path, data if status >= 400 else reply))
        self.assertTrue(reply["X-Request-Id"])
        self.assertEqual(reply["Cache-Control"], "no-store")
        if method == "HEAD" or status == 304:
            self.assertEqual(data, b"")
        if method != "HEAD" and status >= 400:
            err = json.loads(data)
            self.assertEqual(err["status"], status)
            self.assertEqual(err["requestId"], reply["X-Request-Id"])
            self.assertNotIn(str(self.root).encode(), data)
        return reply, data

    def setup_media_tools(self):
        self.ffmpeg = shutil.which("ffmpeg")
        self.ffprobe = shutil.which("ffprobe")
        if not self.ffmpeg or not self.ffprobe:
            self.skipTest("合成媒体转码验收需要 ffmpeg 与 ffprobe")

        self.encode_calls = self.root / "encode-calls.log"
        self.encode_calls.write_text("", encoding="utf-8")
        self.env_leak = self.root / "env-leak.log"
        self.args_log = self.root / "encode-args.log"
        self.mode_file = self.root / "ffmpeg-mode"
        self.gate_dir = self.root / "gate"
        self.gate_dir.mkdir(exist_ok=True)
        self.probe_override = self.root / "probe-override.json"

        # 包装 ffmpeg：仅对最终 AAC 转码（-c:a aac）计数、检查环境隔离与可选故障/暂停门控。
        self.ffmpeg_wrapper = self.root / "wrap-ffmpeg"
        self.ffmpeg_wrapper.write_text(
            f"""#!/bin/sh
set -eu
is_aac=0
for arg in "$@"; do
    if [ "$arg" = "aac" ]; then
        is_aac=1
    fi
done
if [ "$is_aac" -eq 1 ]; then
    if env | grep -q "^EASYMUSIC_"; then
        env >> {shlex.quote(str(self.env_leak))}
    fi
    printf '%s\\n' "$@" > {shlex.quote(str(self.args_log))}
    printf '%s\\n' "$$" >> {shlex.quote(str(self.encode_calls))}
    if mv {shlex.quote(str(self.gate_dir / "armed"))} {shlex.quote(str(self.gate_dir / "entered"))} 2>/dev/null; then
        n=0
        while [ ! -f {shlex.quote(str(self.gate_dir / "release"))} ]; do
            n=$((n+1))
            [ "$n" -lt 800 ] || exit 1
            sleep 0.02
        done
    fi
    if [ -f {shlex.quote(str(self.mode_file))} ]; then
        mode=$(cat {shlex.quote(str(self.mode_file))})
        if [ "$mode" = "fail" ]; then
            exit 1
        fi
        if [ "$mode" = "truncate" ]; then
            {shlex.quote(self.ffmpeg)} "$@" || exit 1
            for out do :; done
            truncate -s 2048 "$out"
            exit 0
        fi
    fi
fi
exec {shlex.quote(self.ffmpeg)} "$@"
""",
            encoding="utf-8",
        )
        self.ffmpeg_wrapper.chmod(0o700)

        # 包装 ffprobe：当测试启用 probe-override.json 且探测 /dev/fd/3 时替换源流码率以精确测试 1% 边界。
        self.ffprobe_wrapper = self.root / "wrap-ffprobe"
        self.ffprobe_wrapper.write_text(
            f"""#!/bin/sh
set -eu
last=""
for arg do last="$arg"; done
if [ "$last" = "/dev/fd/3" ] && [ -f {shlex.quote(str(self.probe_override))} ]; then
    cat {shlex.quote(str(self.probe_override))}
    exit 0
fi
exec {shlex.quote(self.ffprobe)} "$@"
""",
            encoding="utf-8",
        )
        self.ffprobe_wrapper.chmod(0o700)

        self.base_env["EASYMUSIC_FFMPEG_PATH"] = str(self.ffmpeg_wrapper)
        self.base_env["EASYMUSIC_FFPROBE_PATH"] = str(self.ffprobe_wrapper)

    def encode_count(self):
        text = self.encode_calls.read_text(encoding="utf-8")
        return len([line for line in text.splitlines() if line.strip()])

    def media(self, *args):
        subprocess.run(
            [self.ffmpeg, "-v", "error", "-xerror", "-nostdin", *map(str, args)],
            check=True,
            timeout=30,
        )

    def synth_tone(self, path: Path, freq: int, codec: str, duration: float = 3.0, extra=()):
        path.parent.mkdir(parents=True, exist_ok=True)
        self.media(
            "-f",
            "lavfi",
            "-i",
            f"sine=frequency={freq}:sample_rate=44100:duration={duration}",
            "-ac",
            "2",
            "-c:a",
            codec,
            *extra,
            path,
        )

    def probe_and_decode_aac(self, data: bytes, target_kbps: int, expected_duration: float):
        target = self.root / f"check-{target_kbps}-{time.monotonic_ns()}.m4a"
        target.write_bytes(data)
        raw = subprocess.check_output(
            [
                self.ffprobe,
                "-v",
                "error",
                "-select_streams",
                "a:0",
                "-show_entries",
                "stream=codec_name,bit_rate,duration,nb_frames,nb_read_packets",
                "-count_packets",
                "-of",
                "json",
                str(target),
            ],
            timeout=20,
        )
        streams = json.loads(raw)["streams"]
        self.assertEqual(len(streams), 1)
        st = streams[0]
        self.assertEqual(st["codec_name"], "aac")
        self.assertAlmostEqual(float(st["duration"]), expected_duration, delta=0.15)
        self.assertEqual(st["nb_frames"], st["nb_read_packets"])
        self.assertGreater(int(st["nb_frames"]), 0)
        bit_rate = int(st["bit_rate"])
        self.assertGreater(bit_rate, 0)
        self.assertLessEqual(bit_rate, int(target_kbps * 1000 * 1.4))
        self.media("-i", target, "-map", "0:a:0", "-f", "null", "-")

    def register_and_wait(self, root: Path):
        job = self.catalog("POST", "/sources", 202, {"path": str(root)})
        self.wait_scan(job)
        return job

    def wait_scan(self, job, state="completed", reason=None):
        for _ in range(900):
            res = self.catalog("GET", f"/scans/{job['id']}", 200)
            if res["state"] in ("completed", "failed", "canceled"):
                self.assertEqual(res["state"], state, res)
                if reason:
                    self.assertEqual(res["reason"], reason)
                return
            time.sleep(0.025)
        self.fail(f"扫描超时未达到终态 {state}")

    def scan(self, source_id, state="completed", reason=None):
        job = self.catalog("POST", f"/sources/{source_id}/scans", 202, {"mode": "full"})
        self.wait_scan(job, state=state, reason=reason)

    def tracks_by_title(self):
        return {t["metadata"]["title"]["value"]: t["id"] for t in self.catalog("GET", "/tracks", 200)["items"]}

    def arm_gate(self):
        for name in ("armed", "entered", "release"):
            p = self.gate_dir / name
            if p.exists():
                p.unlink()
        (self.gate_dir / "armed").touch()

    def wait_gate_entered(self, timeout=10.0):
        deadline = time.monotonic() + timeout
        while not (self.gate_dir / "entered").exists():
            if time.monotonic() >= deadline:
                self.fail("等待进入受控 ffmpeg 门控超时")
            time.sleep(0.02)

    def release_gate(self):
        (self.gate_dir / "release").touch()

    def test_admin_transcode_permissions_and_cookie_csrf(self):
        # 1. 默认配置：转码关闭，/v1/info transcode=false
        self.start()
        _, member = self.create_member("alice")
        status, _, info_raw, _ = http_call(self.port, "GET", "/v1/info")
        self.assertEqual(status, 200)
        self.assertIs(json.loads(info_raw)["transcode"], False)

        # 未登录 401、普通成员 403
        for method, path in (("GET", "/v1/admin/transcode"), ("DELETE", "/v1/admin/transcode/cache")):
            st, _, _, _ = http_call(self.port, method, path)
            self.assertEqual(st, 401)
            self.call(method, path, 403, token=member)

        admin_status, _, _ = self.call("GET", "/v1/admin/transcode", 200)
        self.assertIs(admin_status["enabled"], False)
        self.assertEqual(admin_status["effectiveMaxJobs"], 0)
        self.assertEqual(admin_status["cacheEntryCount"], 0)
        self.assertEqual(admin_status["cacheUsedBytes"], 0)
        self.assertIn("派生", admin_status["cleanupScope"])
        self.assertEqual(admin_status["supportedQualities"], ["original", "aac_256", "aac_128", "aac_64"])

        # Cookie 通道删除缓存：同源、Content-Type 与 CSRF 校验
        owner_session, owner_cookies = self.login("owner", transport="cookie")
        origin = f"http://127.0.0.1:{self.port}"
        valid_headers = {
            "Origin": origin,
            "Content-Type": "application/json",
            "X-CSRF-Token": owner_session["csrfToken"],
        }
        # 缺 Origin/Referer -> 403
        self.call(
            "DELETE",
            "/v1/admin/transcode/cache",
            403,
            cookies=owner_cookies,
            headers={"Content-Type": "application/json", "X-CSRF-Token": owner_session["csrfToken"]},
        )
        # 跨站 Origin -> 403
        self.call(
            "DELETE",
            "/v1/admin/transcode/cache",
            403,
            cookies=owner_cookies,
            headers={**valid_headers, "Origin": "https://evil.invalid"},
        )
        # 缺 Content-Type -> 400
        self.call(
            "DELETE",
            "/v1/admin/transcode/cache",
            400,
            cookies=owner_cookies,
            headers={"Origin": origin, "X-CSRF-Token": owner_session["csrfToken"]},
        )
        # 错 CSRF -> 403
        self.call(
            "DELETE",
            "/v1/admin/transcode/cache",
            403,
            cookies=owner_cookies,
            headers={**valid_headers, "X-CSRF-Token": "wrong-csrf"},
        )
        # 合法 Cookie 写请求 -> 204
        self.call("DELETE", "/v1/admin/transcode/cache", 204, cookies=owner_cookies, headers=valid_headers)

        # 2. 开启转码并配置大于 CPU 配额的并发上限（在 GOMAXPROCS=2 环境下有效并发受配额约束）
        self.start(
            {"EASYMUSIC_TRANSCODE_ENABLED": "true", "EASYMUSIC_TRANSCODE_MAX_JOBS": "6"},
            bootstrap=False,
        )
        status, _, info_raw, _ = http_call(self.port, "GET", "/v1/info")
        self.assertEqual(status, 200)
        self.assertIs(json.loads(info_raw)["transcode"], True)
        admin_status, _, _ = self.call("GET", "/v1/admin/transcode", 200)
        self.assertIs(admin_status["enabled"], True)
        self.assertEqual(admin_status["configuredMaxJobs"], 6)
        self.assertGreaterEqual(admin_status["effectiveMaxJobs"], 1)
        self.assertLessEqual(admin_status["effectiveMaxJobs"], 6)

    def test_v14_profiles_compatible_passthrough_boundary_disabled_and_ranges(self):
        self.setup_media_tools()
        flac = self.music / "master.flac"
        m4a = self.music / "compat.m4a"
        self.synth_tone(flac, 440, "flac", duration=3.0)
        self.synth_tone(m4a, 520, "aac", duration=3.0, extra=("-b:a", "128k", "-movflags", "+faststart"))

        self.start({"EASYMUSIC_TRANSCODE_ENABLED": "true", "EASYMUSIC_TRANSCODE_MAX_JOBS": "2"})
        _, member = self.create_member()
        self.register_and_wait(self.music)
        tracks = self.tracks_by_title()
        flac_id = tracks["master"]
        m4a_id = tracks["compat"]
        m4a_bytes = m4a.read_bytes()

        # 非法 quality -> 400 invalid_quality
        for bad in ("?quality=", "?quality=128", "?quality=aac_192", "?quality=aac_64&quality=aac_128"):
            _, err_raw = self.audio(400, flac_id, token=member, quality=bad)
            self.assertEqual(json.loads(err_raw)["code"], "invalid_quality")

        # 三档转码产物校验 + Range/HEAD/ETag/If-Match/If-None-Match/If-Range
        for q, kbps in (("aac_64", 64), ("aac_128", 128), ("aac_256", 256)):
            reply, data = self.audio(200, flac_id, token=member, quality=f"?quality={q}")
            self.assertEqual(reply["X-Quality"], q)
            self.assertEqual(reply["Content-Type"], "audio/mp4")
            self.assertEqual(reply["Accept-Ranges"], "bytes")
            digest = sha256(data).hexdigest()
            etag = f'"{digest}"'
            self.assertEqual(reply["ETag"], etag)
            self.assertEqual(int(reply["Content-Length"]), len(data))
            self.probe_and_decode_aac(data, kbps, 3.0)

            if q == "aac_128":
                head_reply, _ = self.audio(
                    200, flac_id, method="HEAD", token=member, quality="?quality=aac_128", headers={"Range": "bytes=0-15"}
                )
                self.assertEqual(head_reply["ETag"], etag)
                self.assertEqual(head_reply["X-Quality"], "aac_128")
                self.assertEqual(int(head_reply["Content-Length"]), len(data))

                r206, part = self.audio(
                    206,
                    flac_id,
                    token=member,
                    quality="?quality=aac_128",
                    headers={"Range": "bytes=16-63", "If-Range": etag},
                )
                self.assertEqual(part, data[16:64])
                self.assertEqual(r206["Content-Range"], f"bytes 16-63/{len(data)}")
                self.assertEqual(r206["X-Quality"], "aac_128")

                # 多段 Range
                mp_reply, mp_data = self.audio(
                    206,
                    flac_id,
                    token=member,
                    quality="?quality=aac_128",
                    headers={"Range": "bytes=0-15,100-119"},
                )
                self.assertTrue(mp_reply["Content-Type"].startswith("multipart/byteranges; boundary="))
                entity = BytesParser(policy=policy.default).parsebytes(
                    b"Content-Type: " + mp_reply["Content-Type"].encode() + b"\r\n\r\n" + mp_data
                )
                parts = list(entity.iter_parts())
                self.assertEqual([p.get_payload(decode=True) for p in parts], [data[:16], data[100:120]])

                # 416 / 412 / 304 / stale If-Range -> 200
                r416, b416 = self.audio(
                    416, flac_id, token=member, quality="?quality=aac_128", headers={"Range": f"bytes={len(data)}-"}
                )
                self.assertEqual(r416["Content-Range"], f"bytes */{len(data)}")
                self.assertEqual(json.loads(b416)["code"], "invalid_range")

                self.audio(412, flac_id, token=member, quality="?quality=aac_128", headers={"If-Match": '"wrong"'})
                self.audio(304, flac_id, token=member, quality="?quality=aac_128", headers={"If-None-Match": etag})
                r200, full = self.audio(
                    200,
                    flac_id,
                    token=member,
                    quality="?quality=aac_128",
                    headers={"Range": "bytes=0-15", "If-Range": '"stale"'},
                )
                self.assertEqual(full, data)
                self.assertEqual(r200["ETag"], etag)

        self.assertEqual(self.encode_count(), 3)
        # 核实 ffmpeg 参数安全隔离（-protocol_whitelist file、/dev/fd/3、不泄露 EASYMUSIC_*）
        self.assertFalse(self.env_leak.exists(), "ffmpeg 继承了 EASYMUSIC_* 环境变量")
        args_text = self.args_log.read_text(encoding="utf-8")
        self.assertIn("-protocol_whitelist\nfile\n", args_text)
        self.assertIn("/dev/fd/3\n", args_text)

        # 兼容 AAC 1% 整数边界（分别测试转码开启与转码关闭）
        for enabled in ("false", "true"):
            self.start(
                {"EASYMUSIC_TRANSCODE_ENABLED": enabled, "EASYMUSIC_TRANSCODE_MAX_JOBS": "2"},
                bootstrap=False,
            )
            self.call("DELETE", "/v1/admin/transcode/cache", 204)
            # 非兼容源在转码关闭时应拒绝 409 transcode_disabled，原音仍可 200
            if enabled == "false":
                self.audio(200, flac_id, token=member, quality="?quality=original")
                _, disabled_raw = self.audio(409, flac_id, token=member, quality="?quality=aac_128")
                self.assertEqual(json.loads(disabled_raw)["code"], "transcode_disabled")

            for q, upper in (("aac_64", 64640), ("aac_128", 129280), ("aac_256", 258560)):
                for rate in (upper, upper + 1):
                    self.probe_override.write_text(
                        json.dumps({"streams": [{"codec_name": "aac", "bit_rate": str(rate), "duration": "3.0"}]}),
                        encoding="utf-8",
                    )
                    before = self.encode_count()
                    if rate <= upper:
                        reply, body = self.audio(200, m4a_id, token=member, quality=f"?quality={q}")
                        self.assertEqual(reply["X-Quality"], "original")
                        self.assertEqual(body, m4a_bytes)
                        self.assertEqual(self.encode_count(), before)
                    elif enabled == "false":
                        _, err_raw = self.audio(409, m4a_id, token=member, quality=f"?quality={q}")
                        self.assertEqual(json.loads(err_raw)["code"], "transcode_disabled")
                        self.assertEqual(self.encode_count(), before)
                    else:
                        reply, body = self.audio(200, m4a_id, token=member, quality=f"?quality={q}")
                        self.assertEqual(reply["X-Quality"], q)
                        self.assertEqual(self.encode_count(), before + 1)
                        self.probe_and_decode_aac(body, int(q.split("_")[1]), 3.0)
        if self.probe_override.exists():
            self.probe_override.unlink()

    def test_v14_six_cold_sharing_cancel_one_cross_track_and_queue_cancel(self):
        self.setup_media_tools()
        self.synth_tone(self.music / "track_a.flac", 330, "flac", duration=4.0)
        self.synth_tone(self.music / "track_b.flac", 660, "flac", duration=4.0)
        self.start({"EASYMUSIC_TRANSCODE_ENABLED": "true", "EASYMUSIC_TRANSCODE_MAX_JOBS": "1"})
        _, member = self.create_member()
        self.register_and_wait(self.music)
        tracks = self.tracks_by_title()
        track_a, track_b = tracks["track_a"], tracks["track_b"]

        # 1. 同曲同档 6 路冷请求并发，取消 1 路，其余 5 路一致且仅编码 1 次
        self.arm_gate()
        barrier = threading.Barrier(6, timeout=10)

        def fetch(idx):
            barrier.wait()
            if idx == 0:
                with socket.create_connection(("127.0.0.1", self.port), timeout=10) as conn:
                    conn.sendall(
                        f"GET /v1/audio/{track_a}?quality=aac_128 HTTP/1.1\r\n"
                        f"Host: 127.0.0.1:{self.port}\r\n"
                        f"Authorization: Bearer {member}\r\n\r\n".encode()
                    )
                    self.wait_gate_entered()
                    # 等其余 5 路都登记进等待后再取消第 0 路
                    deadline = time.monotonic() + 5
                    while time.monotonic() < deadline:
                        if self.call("GET", "/v1/admin/transcode", 200)[0]["waitingRequests"] >= 6:
                            break
                        time.sleep(0.02)
                return None
            reply, body = self.audio(200, track_a, token=member, quality="?quality=aac_128")
            self.assertEqual(reply["X-Quality"], "aac_128")
            return body

        with ThreadPoolExecutor(6) as pool:
            futures = [pool.submit(fetch, i) for i in range(6)]
            self.wait_gate_entered()
            # 等第 0 路断开并把 waitingRequests 降至 5 后再放行
            deadline = time.monotonic() + 5
            while time.monotonic() < deadline:
                if self.call("GET", "/v1/admin/transcode", 200)[0]["waitingRequests"] == 5:
                    break
                time.sleep(0.02)
            self.release_gate()
            bodies = [f.result() for f in futures if f.result() is not None]

        self.assertEqual(len(bodies), 5)
        self.assertEqual(len(set(bodies)), 1)
        self.assertEqual(self.encode_count(), 1)
        self.probe_and_decode_aac(bodies[0], 128, 4.0)

        # 2. 跨曲独立 + 并发上限 1 排队等待与等待取消立即释放
        self.arm_gate()
        with ThreadPoolExecutor(2) as pool:
            fut_a64 = pool.submit(self.audio, 200, track_a, token=member, quality="?quality=aac_64")
            self.wait_gate_entered()

            # 发起第二首曲目（排队等待唯一槽位），随后断开连接取消等待
            with socket.create_connection(("127.0.0.1", self.port), timeout=10) as waiter_sock:
                waiter_sock.sendall(
                    f"GET /v1/audio/{track_b}?quality=aac_128 HTTP/1.1\r\n"
                    f"Host: 127.0.0.1:{self.port}\r\n"
                    f"Authorization: Bearer {member}\r\n\r\n".encode()
                )
                deadline = time.monotonic() + 5
                while time.monotonic() < deadline:
                    st = self.call("GET", "/v1/admin/transcode", 200)[0]
                    if st["activeJobs"] == 1 and st["waitingRequests"] >= 2:
                        break
                    time.sleep(0.02)
                self.assertEqual(st["activeJobs"], 1)
                self.assertGreaterEqual(st["waitingRequests"], 2)

            # 连接关闭后等待者应立即释放
            deadline = time.monotonic() + 5
            while time.monotonic() < deadline:
                st = self.call("GET", "/v1/admin/transcode", 200)[0]
                if st["waitingRequests"] == 1:
                    break
                time.sleep(0.02)
            self.assertEqual(st["waitingRequests"], 1)

            self.release_gate()
            reply_a64, body_a64 = fut_a64.result()
            self.assertEqual(reply_a64["X-Quality"], "aac_64")
            self.probe_and_decode_aac(body_a64, 64, 4.0)

        # track_b 此前已取消不应被编码，现在正常请求应独立编码
        self.assertEqual(self.encode_count(), 2)
        reply_b, body_b = self.audio(200, track_b, token=member, quality="?quality=aac_128")
        self.assertEqual(reply_b["X-Quality"], "aac_128")
        self.assertNotEqual(body_b, bodies[0])
        self.assertEqual(self.encode_count(), 3)

    def test_v14_failure_isolation_corrupt_truncated_delist_and_auth_revoke_during_wait(self):
        self.setup_media_tools()
        self.synth_tone(self.music / "fault.flac", 440, "flac", duration=3.0)
        self.start({"EASYMUSIC_TRANSCODE_ENABLED": "true", "EASYMUSIC_TRANSCODE_MAX_JOBS": "1"})
        _, member = self.create_member()
        self.register_and_wait(self.music)
        track = self.tracks_by_title()["fault"]
        tmp_dir = self.data / "cache" / "transcode" / ".tmp"

        # 1. 工具失败 -> 503，无缓存无残片
        self.mode_file.write_text("fail", encoding="utf-8")
        _, raw = self.audio(503, track, token=member, quality="?quality=aac_128")
        self.assertEqual(json.loads(raw)["code"], "transcode_failed")
        self.assertEqual(self.call("GET", "/v1/admin/transcode", 200)[0]["cacheEntryCount"], 0)
        self.assertEqual(list(tmp_dir.iterdir()), [])

        # 2. 截断产物 -> ffprobe 包数/时长校验拦截 -> 503，无缓存无残片
        self.mode_file.write_text("truncate", encoding="utf-8")
        _, raw = self.audio(503, track, token=member, quality="?quality=aac_128")
        self.assertEqual(json.loads(raw)["code"], "transcode_failed")
        self.assertEqual(self.call("GET", "/v1/admin/transcode", 200)[0]["cacheEntryCount"], 0)
        self.assertEqual(list(tmp_dir.iterdir()), [])

        # 3. 恢复后重试成功
        self.mode_file.unlink()
        reply, body = self.audio(200, track, token=member, quality="?quality=aac_128")
        self.assertEqual(reply["X-Quality"], "aac_128")
        self.probe_and_decode_aac(body, 128, 3.0)

        # 4. 等待期间手工下架 -> 交付前复核返回 410 track_delisted
        self.arm_gate()
        with ThreadPoolExecutor(1) as pool:
            fut = pool.submit(self.audio, 410, track, token=member, quality="?quality=aac_256")
            self.wait_gate_entered()
            self.catalog("POST", f"/tracks/{track}/delist", 200)
            self.release_gate()
            _, delist_body = fut.result()
            self.assertEqual(json.loads(delist_body)["code"], "track_delisted")

        self.catalog("POST", f"/tracks/{track}/restore", 200)

        # 5. 等待期间当前设备退出 -> 交付前复核返回 401
        self.arm_gate()
        with ThreadPoolExecutor(1) as pool:
            fut = pool.submit(self.audio, 401, track, token=member, quality="?quality=aac_64")
            self.wait_gate_entered()
            self.call("POST", "/v1/auth/logout", 204, token=member)
            self.release_gate()
            fut.result()

    def test_v15_disk_cache_restart_tamper_lru_oversized_clear_and_availability(self):
        self.setup_media_tools()
        source = self.music / "mounted"
        audio = source / "cached.flac"
        self.synth_tone(audio, 440, "flac", duration=4.0)
        self.synth_tone(source / "anchor.flac", 550, "flac", duration=1.0)
        source_sha_before = sha256(audio.read_bytes()).hexdigest()

        self.start({"EASYMUSIC_TRANSCODE_ENABLED": "true", "EASYMUSIC_TRANSCODE_MAX_JOBS": "2"})
        _, member = self.create_member()
        src_job = self.register_and_wait(source)
        track = self.tracks_by_title()["cached"]
        cache_dir = self.data / "cache" / "transcode"

        # 1. 生成三档并检查目录权限 0700、文件权限 0600
        sizes = {}
        bodies = {}
        for q in ("aac_64", "aac_128", "aac_256"):
            _, data = self.audio(200, track, token=member, quality=f"?quality={q}")
            sizes[q] = len(data)
            bodies[q] = data
        self.assertEqual(self.encode_count(), 3)
        self.assertEqual(stat.S_IMODE(cache_dir.stat().st_mode), 0o700)
        for item in cache_dir.iterdir():
            if item.is_file():
                self.assertEqual(stat.S_IMODE(item.stat().st_mode), 0o600)

        # 2. 重启服务：直接验证复用磁盘缓存（0 次新编码）
        self.start(
            {"EASYMUSIC_TRANSCODE_ENABLED": "true", "EASYMUSIC_TRANSCODE_MAX_JOBS": "2"},
            bootstrap=False,
        )
        st = self.call("GET", "/v1/admin/transcode", 200)[0]
        self.assertEqual(st["cacheEntryCount"], 3)
        self.assertEqual(st["cacheUsedBytes"], sum(sizes.values()))
        _, reused = self.audio(200, track, token=member, quality="?quality=aac_128")
        self.assertEqual(reused, bodies["aac_128"])
        self.assertEqual(self.encode_count(), 3)

        # 3. 截断磁盘 .m4a 与篡改元数据参数签名 -> 不误命中并自动清理重建
        m4a_files = sorted(cache_dir.glob("*.m4a"))
        self.assertEqual(len(m4a_files), 3)
        # 截断任意一个 .m4a
        os.truncate(m4a_files[0], 32)
        # 篡改另一个条目的 profileVersion
        meta_tampered = m4a_files[1].with_suffix(".json")
        meta_obj = json.loads(meta_tampered.read_text(encoding="utf-8"))
        meta_obj["profileVersion"] = "v0:obsolete"
        meta_tampered.write_text(json.dumps(meta_obj), encoding="utf-8")

        self.start(
            {"EASYMUSIC_TRANSCODE_ENABLED": "true", "EASYMUSIC_TRANSCODE_MAX_JOBS": "2"},
            bootstrap=False,
        )
        # 重启恢复应自动清理那 2 个无效条目，仅保留 1 个完整条目
        st = self.call("GET", "/v1/admin/transcode", 200)[0]
        self.assertEqual(st["cacheEntryCount"], 1)
        for q in ("aac_64", "aac_128", "aac_256"):
            _, data = self.audio(200, track, token=member, quality=f"?quality={q}")
            self.probe_and_decode_aac(data, int(q.split("_")[1]), 4.0)
        self.assertEqual(self.encode_count(), 5)

        # 4. LRU 容量回收：设定上限刚好容下 aac_64 + aac_256，容不下三档总和
        lru_limit = sizes["aac_64"] + sizes["aac_256"] + 1024
        self.assertLess(lru_limit, sum(sizes.values()))
        self.start(
            {
                "EASYMUSIC_TRANSCODE_ENABLED": "true",
                "EASYMUSIC_TRANSCODE_MAX_JOBS": "1",
                "EASYMUSIC_TRANSCODE_CACHE_MAX_BYTES": str(lru_limit),
            },
            bootstrap=False,
        )
        self.call("DELETE", "/v1/admin/transcode/cache", 204)
        before = self.encode_count()
        self.audio(200, track, token=member, quality="?quality=aac_64")
        time.sleep(0.02)
        self.audio(200, track, token=member, quality="?quality=aac_128")
        time.sleep(0.02)
        self.audio(200, track, token=member, quality="?quality=aac_64")  # 刷新 aac_64 为最近使用
        time.sleep(0.02)
        self.audio(200, track, token=member, quality="?quality=aac_256")  # 淘汰最久未用的 aac_128
        self.audio(200, track, token=member, quality="?quality=aac_64")  # 应命中缓存
        self.assertEqual(self.encode_count(), before + 3)
        self.audio(200, track, token=member, quality="?quality=aac_128")  # 已被淘汰，须重新编码
        self.assertEqual(self.encode_count(), before + 4)

        # 5. 超大单项（上限 100 字节）：允许交付但不留存缓存
        self.start(
            {
                "EASYMUSIC_TRANSCODE_ENABLED": "true",
                "EASYMUSIC_TRANSCODE_MAX_JOBS": "1",
                "EASYMUSIC_TRANSCODE_CACHE_MAX_BYTES": "100",
            },
            bootstrap=False,
        )
        _, oversized = self.audio(200, track, token=member, quality="?quality=aac_64")
        self.probe_and_decode_aac(oversized, 64, 4.0)
        st = self.call("GET", "/v1/admin/transcode", 200)[0]
        self.assertEqual(st["cacheEntryCount"], 0)
        self.assertEqual(st["cacheUsedBytes"], 0)
        self.assertEqual(list(cache_dir.glob("*.m4a")), [])

        # 6. 清空缓存时在读保护 + 清空前在途旧产物不回填 + 只读源文件不变
        self.start(
            {"EASYMUSIC_TRANSCODE_ENABLED": "true", "EASYMUSIC_TRANSCODE_MAX_JOBS": "2"},
            bootstrap=False,
        )
        _, cached64 = self.audio(200, track, token=member, quality="?quality=aac_64")

        with closing(http.client.HTTPConnection("127.0.0.1", self.port, timeout=15)) as conn:
            conn.connect()
            conn.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
            conn.request("GET", f"/v1/audio/{track}?quality=aac_64", headers={"Authorization": f"Bearer {member}"})
            resp = conn.getresponse()
            self.assertEqual(resp.status, 200)
            first_byte = resp.read(1)
            self.assertEqual(len(first_byte), 1)

            # 启动一个在途的 aac_256 任务并在其执行期间清空缓存
            self.arm_gate()
            with ThreadPoolExecutor(1) as pool:
                inflight_fut = pool.submit(self.audio, 200, track, token=member, quality="?quality=aac_256")
                self.wait_gate_entered()
                self.call("DELETE", "/v1/admin/transcode/cache", 204)
                self.release_gate()
                _, inflight_data = inflight_fut.result()
                self.probe_and_decode_aac(inflight_data, 256, 4.0)

            # 清空前已打开的读取继续无损完成
            rest_bytes = resp.read()
            self.assertEqual(first_byte + rest_bytes, cached64)

        # 清空前启动的在途任务完成后绝不可回填磁盘缓存
        st = self.call("GET", "/v1/admin/transcode", 200)[0]
        self.assertEqual(st["cacheEntryCount"], 0)
        self.assertEqual(st["cacheUsedBytes"], 0)
        self.assertEqual(sha256(audio.read_bytes()).hexdigest(), source_sha_before)

        # 7. 缓存命中后的下架、缺失、失联与设备退出均拒播且无旧音频泄露
        self.audio(200, track, token=member, quality="?quality=aac_128")
        self.assertEqual(self.call("GET", "/v1/admin/transcode", 200)[0]["cacheEntryCount"], 1)

        # 下架 -> 410
        self.catalog("POST", f"/tracks/{track}/delist", 200)
        _, raw410 = self.audio(410, track, token=member, quality="?quality=aac_128")
        self.assertEqual(json.loads(raw410)["code"], "track_delisted")
        self.catalog("POST", f"/tracks/{track}/restore", 200)

        # 暂时失联 -> 503
        offline = source.rename(self.music / "offline")
        _, raw503 = self.audio(503, track, token=member, quality="?quality=aac_128")
        self.assertEqual(json.loads(raw503)["code"], "audio_unavailable")
        offline.rename(source)

        # 确认缺失 -> 404 track_missing
        raw_audio = audio.read_bytes()
        audio.unlink()
        self.scan(src_job["sourceId"])
        _, raw404 = self.audio(404, track, token=member, quality="?quality=aac_128")
        self.assertEqual(json.loads(raw404)["code"], "track_missing")
        audio.write_bytes(raw_audio)
        self.scan(src_job["sourceId"])
        self.audio(200, track, token=member, quality="?quality=aac_128")

        # 当前设备退出 -> 401
        self.call("POST", "/v1/auth/logout", 204, token=member)
        self.audio(401, track, token=member, quality="?quality=aac_128")

        # 诊断日志脱敏校验
        self.log.seek(0)
        logs = self.log.read()
        for secret in (str(self.root), member, self.owner, "isolated-transcode-password!", self.base_env["EASYMUSIC_BOOTSTRAP_TOKEN"]):
            self.assertNotIn(secret, logs)


if __name__ == "__main__":
    unittest.main()
