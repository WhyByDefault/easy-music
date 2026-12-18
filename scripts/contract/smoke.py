"""用正式服务（easymusic）与复杂契约夹具验证跨端客户端，并保留 P0 能力开关兼容回归。"""
from __future__ import annotations

import argparse
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
import importlib.util
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
from threading import Thread
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
FIXTURE_DIR = ROOT / "scripts/contract/fixtures"
FIXTURE_SPEC = FIXTURE_DIR / "complex_v1.json"
GENERATOR = ROOT / "scripts/contract/generate.py"


def load_p1_bootstrap():
    spec = importlib.util.spec_from_file_location(
        "p1_test_bootstrap", ROOT / "scripts/p1/test_bootstrap.py"
    )
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.EasyMusicProcess


EasyMusicProcess = load_p1_bootstrap()


def output(*args: str) -> str:
    return subprocess.check_output(args, text=True, timeout=30).strip()


def http_json(port: int, path: str, expected_status: int = 200, method: str = "GET"):
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", method=method)
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            status = resp.status
            body = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        status = exc.code
        body = json.loads(exc.read().decode("utf-8"))
    if status != expected_status:
        raise AssertionError(f"{method} {path} status={status}, expected={expected_status}")
    return body


@contextmanager
def android_client(serial: str, root: Path, src_dir: Path | None = None):
    if not re.fullmatch(r"emulator-\d+", serial):
        raise ValueError("请指定本机 Android 模拟器")
    jar = root / ("fixture.jar" if src_dir else "sample.jar")
    env = os.environ.copy()
    if src_dir is not None:
        env["KOTLIN_SRC_DIR"] = str(src_dir)
    subprocess.run(["sh", "scripts/contract/android.sh", str(jar)], env=env, check=True, timeout=120)
    adb = ["adb", "-s", serial]
    directory = output(*adb, "shell", "mktemp", "-d", "/data/local/tmp/contract.XXXXXX")
    if not re.fullmatch(r"/data/local/tmp/contract\.\w+", directory):
        raise RuntimeError("模拟器临时目录无效")
    target = directory + "/" + jar.name
    try:
        output(*adb, "push", str(jar), target)
        output(*adb, "shell", "chmod", "444", target)
        yield [*adb, "shell", "dalvikvm", "-cp", target, "SampleKt"]
    finally:
        output(*adb, "shell", "rm", "-f", target)
        output(*adb, "shell", "rmdir", directory)


@contextmanager
def replay(
    body,
    status: int = 200,
    headers: dict[str, str] | None = None,
    raw_bytes: bytes | None = None,
    expect_multipart: bool = False,
):
    extra_headers = headers if headers is not None else {
        "X-Request-Id": "server-id",
        "Cache-Control": "no-store",
        "Content-Type": "application/json",
    }

    class Handler(BaseHTTPRequestHandler):
        def _send(self, send_body: bool = True, override_status: int | None = None, override_body=None):
            code = override_status if override_status is not None else status
            self.send_response(code)
            for k, v in extra_headers.items():
                self.send_header(k, v)
            payload = b""
            if override_body is not None:
                payload = json.dumps(override_body).encode("utf-8")
            elif raw_bytes is not None:
                payload = raw_bytes
            elif body is not None:
                payload = json.dumps(body).encode("utf-8")
            if code != 204 and send_body:
                self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            if code != 204 and send_body and payload:
                self.wfile.write(payload)

        def do_GET(self):
            self._send(True)

        def do_HEAD(self):
            self._send(False)

        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0") or "0")
            req_body = self.rfile.read(length) if length > 0 else b""
            if expect_multipart:
                ct = self.headers.get("Content-Type", "")
                if not ct.startswith("multipart/form-data") or b"batchId" not in req_body or b"files" not in req_body:
                    self._send(
                        True,
                        override_status=400,
                        override_body={
                            "status": 400,
                            "code": "invalid_multipart",
                            "detail": "缺少合法的 multipart/form-data 请求体",
                            "requestId": "server-id",
                        },
                    )
                    return
            self._send(True)

        def do_DELETE(self):
            self._send(False)

        def log_message(self, format, *args):
            return

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()
        try:
            yield server.server_port
        finally:
            server.shutdown()
            thread.join()


class ClientRunner:
    """统一驱动 Node.js（127.0.0.1）与可选 Android 模拟器（10.0.2.2）客户端。"""

    def __init__(self, tag: str, node_cmd: list[str], android_cmd: list[str] | None = None):
        self.tag = tag
        self.clients: dict[str, list[str]] = {"127.0.0.1": node_cmd}
        if android_cmd:
            self.clients["10.0.2.2"] = android_cmd

    def _build_cmd(self, host: str, base_cmd: list[str], raw_args: list[str]) -> list[str]:
        encoded = [shlex.quote(a) for a in raw_args] if host == "10.0.2.2" else raw_args
        return [*base_cmd, *encoded]

    def expect_ok(self, port: int, path: str, expected: str, *, prefix_args: list[str] | None = None, suffix_args: list[str] | None = None) -> None:
        for host, base_cmd in self.clients.items():
            url = f"http://{host}:{port}{path}"
            raw_args = [*(prefix_args or []), url, *(suffix_args or [])]
            actual = output(*self._build_cmd(host, base_cmd, raw_args))
            if actual != expected:
                raise AssertionError((self.tag, host, path, actual, expected))
            print(self.tag, host, path, actual, flush=True)

    def expect_rejected(
        self,
        port: int,
        path: str,
        label: str,
        ts_marker: str,
        kt_marker: str,
        *,
        prefix_args: list[str] | None = None,
        suffix_args: list[str] | None = None,
    ) -> None:
        for host, base_cmd in self.clients.items():
            url = f"http://{host}:{port}{path}"
            raw_args = [*(prefix_args or []), url, *(suffix_args or [])]
            result = subprocess.run(self._build_cmd(host, base_cmd, raw_args), text=True, capture_output=True, timeout=30)
            marker = kt_marker if host == "10.0.2.2" else ts_marker
            if not result.returncode or result.stdout.strip() or marker not in result.stderr:
                raise AssertionError((self.tag, host, label, result.returncode, result.stdout, result.stderr))
            print(self.tag, host, "已拒绝", label, flush=True)


def verify_formal_service(root: Path, android: list[str] | None = None) -> None:
    runner = ClientRunner(
        "formal",
        [
            "node",
            "--input-type=module",
            "-e",
            'import { sample } from "./admin/contract/sample.ts"; '
            'console.log(await sample(process.argv[1], process.argv[2]))',
        ],
        android,
    )

    data = root / "formal-data"
    data.mkdir()
    env = {
        "EASYMUSIC_DATA_DIR": str(data),
        "EASYMUSIC_LISTEN_HOST": "127.0.0.1",
        "EASYMUSIC_PORT": "0",
    }
    with EasyMusicProcess(env) as server:
        runner.expect_ok(server.port, "/v1/health", "ready=true", suffix_args=["GET"])
        runner.expect_ok(server.port, "/v1/info", "v1 0.1.0-dev false false false", suffix_args=["GET"])

        # 真实服务的 404 与 405 错误契约核对
        runner.expect_ok(server.port, "/v1/not-registered", "404 not_found", suffix_args=["GET"])
        runner.expect_ok(server.port, "/v1/info", "405 method_not_allowed", suffix_args=["POST"])

        # 缺失可选能力字段时按关闭处理
        info = http_json(server.port, "/v1/info", 200)
        minimal_info = {"apiVersion": info["apiVersion"], "version": info["version"], "audio": info["audio"]}
        with replay(minimal_info) as port:
            runner.expect_ok(port, "/v1/info", "v1 0.1.0-dev false false false", suffix_args=["GET"])

        # 旧读者忽略新增未知可选字段（标量、嵌套对象、数组）
        with replay({**info, "futureFlag": True, "futureObj": {"nested": [1, 2]}}) as port:
            runner.expect_ok(port, "/v1/info", "v1 0.1.0-dev false false false", suffix_args=["GET"])

        # 缺失必填字段、错误类型、非法可选字段、非对象根节点
        missing = info.copy()
        del missing["audio"]
        for label, body, kt_err in [
            ("缺少必填字段", missing, "JSONException"),
            ("必填类型错误", {**info, "audio": 1}, "ClassCastException"),
            ("非法可选字段", {**info, "transcode": None}, "ClassCastException"),
            ("非法导入开关", {**info, "relay": 1}, "ClassCastException"),
            ("非法数组根节点", ["not-object"], "JSONException"),
        ]:
            with replay(body) as port:
                runner.expect_rejected(port, "/v1/info", label, "契约不匹配", kt_err, suffix_args=["GET"])

        # 正式服务数据目录失联 -> 503 -> 恢复 -> 200
        offline = data.rename(root / "formal-offline")
        runner.expect_ok(server.port, "/v1/health", "503 not_ready ready=false", suffix_args=["GET"])
        runner.expect_ok(server.port, "/v1/info", "503 not_ready", suffix_args=["GET"])
        problem = http_json(server.port, "/v1/info", 503)

        # 带字段级 errors 的合法 Problem 被接受，非法 FieldError 项被拒绝
        with replay(
            {
                "status": 400,
                "code": "invalid_argument",
                "detail": "参数错误",
                "requestId": "server-id",
                "errors": [{"field": "limit", "code": "out_of_range", "detail": "单页最多 100 条"}],
            },
            status=400,
        ) as port:
            runner.expect_ok(port, "/v1/info", "400 invalid_argument errors=1", suffix_args=["GET"])

        with replay(
            {
                "status": 400,
                "code": "invalid_argument",
                "detail": "参数错误",
                "requestId": "server-id",
                "errors": [{"field": "limit", "code": "out_of_range"}],
            },
            status=400,
        ) as port:
            runner.expect_rejected(port, "/v1/info", "字段错误缺少必填属性", "契约不匹配", "JSONException", suffix_args=["GET"])

        # 错误状态码、空业务码、追踪号、响应头不一致负例
        for label, body, headers in [
            ("追踪号不一致", {**problem, "requestId": "different-id"}, None),
            ("状态码不一致", {**problem, "requestId": "server-id", "status": 500}, None),
            ("空业务错误码", {**problem, "requestId": "server-id", "code": ""}, None),
            ("缺少追踪响应头", {**problem, "requestId": "server-id"}, {"Cache-Control": "no-store", "Content-Type": "application/json"}),
            ("缺少防缓存响应头", {**problem, "requestId": "server-id"}, {"X-Request-Id": "server-id", "Content-Type": "application/json"}),
        ]:
            with replay(body, status=503, headers=headers) as port:
                runner.expect_rejected(port, "/v1/info", label, "错误响应不一致", "IllegalStateException", suffix_args=["GET"])

        offline.rename(data)
        runner.expect_ok(server.port, "/v1/health", "ready=true", suffix_args=["GET"])
        runner.expect_ok(server.port, "/v1/info", "v1 0.1.0-dev false false false", suffix_args=["GET"])


def verify_complex_fixture(root: Path, android_serial: str | None = None) -> None:
    fixture_out = root / "fixture-gen"
    fixture_out.mkdir()
    targets = "ts,kt" if android_serial else "ts"
    subprocess.run(
        [
            sys.executable,
            str(GENERATOR),
            "--spec",
            str(FIXTURE_SPEC),
            "--baseline",
            str(FIXTURE_SPEC),
            "--out-dir",
            str(fixture_out),
            "--fixture-layout",
            "--targets",
            targets,
            "--write",
        ],
        check=True,
        timeout=15,
    )
    shutil.copy2(FIXTURE_DIR / "sample.ts", fixture_out / "sample.ts")
    if android_serial:
        shutil.copy2(FIXTURE_DIR / "Sample.kt", fixture_out / "Sample.kt")

    @contextmanager
    def maybe_android():
        if android_serial:
            with android_client(android_serial, root, src_dir=fixture_out) as client:
                yield client
        else:
            yield None

    with maybe_android() as android_cmd:
        sample_ts = (fixture_out / "sample.ts").resolve().as_uri()
        runner = ClientRunner(
            "fixture",
            [
                "node",
                "--input-type=module",
                "-e",
                f'import {{ runFixture }} from "{sample_ts}"; '
                'console.log(await runFixture(process.argv[1], process.argv[2], process.argv[3] ?? ""))',
            ],
            android_cmd,
        )

        # 1. 游标分页、嵌套对象、二维嵌套数组、ISO UTC 时间、旧读者忽略未知可选字段
        page1 = {
            "items": [
                {
                    "trackId": "trk_001",
                    "title": "冬夜回声",
                    "status": "active",
                    "durationMs": 245123,
                    "replayGainDb": -6.5,
                    "album": {"albumId": "alb_001", "title": "北风集", "discNumber": 2},
                    "artists": [{"artistId": "art_1", "name": "林深"}],
                    "tagGroups": [["民谣", "夜色"], ["国语"]],
                    "updatedAt": "2026-12-18T12:00:00Z",
                    "futureField": "ignored",
                }
            ],
            "limit": 20,
            "hasMore": True,
            "nextCursor": "cur_page2",
            "warnings": ["lyrics_warning"],
            "futurePageExt": {"v": 1},
        }
        with replay(page1) as port:
            runner.expect_ok(
                port,
                "/v1/fixture/tracks?limit=20",
                "count=1 first=trk_001 album=alb_001:2 tags=民谣+夜色/国语 next=cur_page2",
                prefix_args=["tracks"],
            )

        page2 = {
            "items": [
                {
                    "trackId": "trk_002",
                    "title": "海风",
                    "status": "manual",
                    "durationMs": 120000,
                    "artists": [],
                    "tagGroups": [["器乐"]],
                    "updatedAt": "2026-12-18T12:30:00.500Z",
                }
            ],
            "limit": 20,
            "hasMore": False,
        }
        with replay(page2) as port:
            runner.expect_ok(
                port,
                "/v1/fixture/tracks?cursor=cur_page2&limit=20",
                "count=1 first=trk_002 album=none tags=器乐 next=end",
                prefix_args=["tracks"],
            )

        # 夹具负例：非法枚举、非法二维嵌套数组元素、非 UTC 时间、非法日历日期
        for label, mutate, kt_err in [
            ("非法枚举", lambda p: p["items"][0].__setitem__("status", "deleted"), "IllegalArgumentException"),
            ("二维数组元素类型错误", lambda p: p["items"][0].__setitem__("tagGroups", [["民谣", 42]]), "ClassCastException"),
            ("非UTC时间格式", lambda p: p["items"][0].__setitem__("updatedAt", "2026-12-18 12:00:00+08:00"), "IllegalArgumentException"),
            ("非法日历日期", lambda p: p["items"][0].__setitem__("updatedAt", "2026-02-30T00:00:00Z"), "IllegalArgumentException"),
        ]:
            mutated = json.loads(json.dumps(page1))
            mutate(mutated)
            with replay(mutated) as port:
                runner.expect_rejected(port, "/v1/fixture/tracks", label, "契约不匹配", kt_err, prefix_args=["tracks"])

        # 2. 逐项批量上传反馈（验证真实 multipart/form-data 请求与混合单项 Problem）
        upload_resp = {
            "batchId": "bat_01",
            "items": [
                {"itemId": "i1", "status": "accepted", "trackId": "trk_001"},
                {"itemId": "i2", "status": "deduplicated", "trackId": "trk_001"},
                {
                    "itemId": "i3",
                    "status": "failed",
                    "error": {
                        "status": 400,
                        "code": "invalid_audio",
                        "detail": "音频头损坏",
                        "requestId": "server-id",
                        "errors": [{"field": "files[2]", "code": "corrupt", "detail": "无法探测"}],
                    },
                },
            ],
        }
        with replay(upload_resp, expect_multipart=True) as port:
            runner.expect_ok(
                port,
                "/v1/fixture/uploads",
                "bat_01 i1:accepted,i2:deduplicated,i3:failed:invalid_audio",
                prefix_args=["upload"],
            )

        # 3. 整批原子事件提交（200 成功、409 冲突与追踪号不一致负例）
        with replay({"accepted": 2, "deduplicated": 1}) as port:
            runner.expect_ok(port, "/v1/fixture/events", "accepted=2 deduplicated=1", prefix_args=["events"])

        conflict_body = {
            "status": 409,
            "code": "event_conflict",
            "detail": "同一事件标识载荷不一致，整批已回滚",
            "requestId": "server-id",
            "errors": [{"field": "events[0].eventId", "code": "conflict", "detail": "请重新拉取确认"}],
        }
        with replay(conflict_body, status=409) as port:
            runner.expect_ok(port, "/v1/fixture/events", "409 event_conflict errors=1", prefix_args=["events"])

        with replay({**conflict_body, "requestId": "mismatch"}, status=409) as port:
            runner.expect_rejected(
                port,
                "/v1/fixture/events",
                "冲突响应追踪号不一致",
                "错误响应不一致",
                "IllegalStateException",
                prefix_args=["events"],
            )

        # 4. 二进制音频响应与 HEAD/206/416/204 响应头
        audio_bytes = b"\x00\x01\x02\x03\x04\x05\x06\x07"
        audio_headers = {
            "X-Request-Id": "server-id",
            "Cache-Control": "no-store",
            "Content-Type": "audio/mp4",
            "Accept-Ranges": "bytes",
            "ETag": '"sha256-fixture"',
            "X-Quality": "128",
        }
        with replay(None, status=200, headers=audio_headers, raw_bytes=audio_bytes) as port:
            runner.expect_ok(
                port,
                "/v1/fixture/audio/trk_001?quality=128",
                'status=200 bytes=8 quality=128 etag="sha256-fixture"',
                prefix_args=["audio"],
            )
            runner.expect_ok(
                port,
                "/v1/fixture/audio/trk_001?quality=128",
                'status=200 bytes=0 quality=128 etag="sha256-fixture"',
                prefix_args=["audio"],
                suffix_args=["HEAD"],
            )

        partial_headers = {**audio_headers, "Content-Range": "bytes 0-3/8"}
        with replay(None, status=206, headers=partial_headers, raw_bytes=audio_bytes[:4]) as port:
            runner.expect_ok(
                port,
                "/v1/fixture/audio/trk_001?quality=128",
                'status=206 bytes=4 quality=128 etag="sha256-fixture" range=bytes 0-3/8',
                prefix_args=["audio"],
                suffix_args=["bytes=0-3"],
            )

        range_err_headers = {
            "X-Request-Id": "server-id",
            "Cache-Control": "no-store",
            "Content-Type": "application/json",
            "Content-Range": "bytes */8",
        }
        with replay(
            {"status": 416, "code": "invalid_range", "detail": "请求范围越界", "requestId": "server-id"},
            status=416,
            headers=range_err_headers,
        ) as port:
            runner.expect_ok(
                port,
                "/v1/fixture/audio/trk_001",
                "416 invalid_range range=bytes */8",
                prefix_args=["audio"],
                suffix_args=["bytes=99-100"],
            )

        with replay(None, status=204, headers={"X-Request-Id": "server-id", "Cache-Control": "no-store"}) as port:
            runner.expect_ok(port, "/v1/fixture/cache", "status=204 bytes=0", prefix_args=["cache"])


def verify_p0_compat(root: Path, android: list[str] | None = None) -> None:
    p0_bin = Path(os.environ.get("P0_BINARY", ROOT / "server/bin/p0"))
    if not p0_bin.is_file():
        return
    from service import Service
    from test_audio import sample as make_wav

    runner = ClientRunner(
        "p0",
        [
            "node",
            "--input-type=module",
            "-e",
            'import { sample } from "./admin/contract/sample.ts"; '
            'console.log(await sample(process.argv[1]))',
        ],
        android,
    )

    data = root / "p0-data"
    data.mkdir()
    make_wav(data / "original.wav")
    with Service(data, 0, "-sample") as server:
        runner.expect_ok(server.port, "/v1/info", "v1 p0 true false false")
        info = server.call("GET", "info")
    if shutil.which("ffmpeg") and shutil.which("ffprobe"):
        with Service(data, 0, "-sample", "-jobs", "1") as server:
            runner.expect_ok(server.port, "/v1/info", "v1 p0 true true false")
    else:
        print("未发现音频工具，P0 转码开启场景仅验证响应回放", flush=True)
        with replay({**info, "audio": True, "transcode": True}) as port:
            runner.expect_ok(port, "/v1/info", "v1 p0 true true false")
    store = root / "p0-store"
    store.mkdir()
    with Service(store, 0, "-store", "new", "-relay-port", "8090") as server:
        runner.expect_ok(server.port, "/v1/info", "v1 p0 false false true")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--android", metavar="SERIAL")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        if args.android:
            with android_client(args.android, root) as client:
                verify_formal_service(root, client)
                verify_p0_compat(root, client)
        else:
            verify_formal_service(root)
            verify_p0_compat(root)
        verify_complex_fixture(root, android_serial=args.android)
