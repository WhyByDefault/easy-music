"""用同一服务验证两个客户端。通过回环回放扩展字段及异常响应。"""
import argparse
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from threading import Thread

from service import Service
from test_audio import sample


def output(*args):
    return subprocess.check_output(args, text=True, timeout=30).strip()


@contextmanager
def android_client(serial, root):
    if not re.fullmatch(r"emulator-\d+", serial):
        raise ValueError("请指定本机 Android 模拟器")
    jar = root / "sample.jar"
    subprocess.run(["sh", "scripts/contract/android.sh", jar], check=True, timeout=120)
    adb = ["adb", "-s", serial]
    directory = output(*adb, "shell", "mktemp", "-d", "/data/local/tmp/info.XXXXXX")
    if not re.fullmatch(r"/data/local/tmp/info\.\w+", directory):
        raise RuntimeError("模拟器临时目录无效")
    target = directory + "/sample.jar"
    try:
        output(*adb, "push", jar, target)
        output(*adb, "shell", "chmod", "444", target)
        yield [*adb, "shell", "dalvikvm", "-cp", target, "SampleKt"]
    finally:
        output(*adb, "shell", "rm", "-f", target)
        output(*adb, "shell", "rmdir", directory)


@contextmanager
def replay(body, status=200):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(status)
            self.send_header("X-Request-Id", "server-id")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps(body).encode())

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever, kwargs={"poll_interval": .05})
        thread.start()
        try:
            yield server.server_port
        finally:
            server.shutdown()
            thread.join()


def verify(root, android=None):
    def expect(port, expected, rejected=None):
        clients = {"127.0.0.1": ["node", "--input-type=module", "-e",
                   'import { sample } from "./admin/contract/sample.ts"; '
                   'console.log(await sample(process.argv[1]))']}
        if android:
            clients["10.0.2.2"] = android
        for host, command in clients.items():
            url = f"http://{host}:{port}/v1/info"
            if rejected:
                result = subprocess.run([*command, url], text=True, capture_output=True, timeout=30)
                # 端口不可达、进程异常退出等不能算作契约校验通过。
                marker = rejected[1] if host == "10.0.2.2" else rejected[0]
                if not result.returncode or result.stdout.strip() or marker not in result.stderr:
                    raise AssertionError((host, expected, result.returncode, "未按预期拒绝响应"))
                print(host, "已拒绝", expected, flush=True)
                continue
            actual = output(*command, url)
            if actual != expected:
                raise AssertionError((host, actual, expected))
            print(host, actual, flush=True)

    data = root / "data"
    data.mkdir()
    with Service(data) as server:
        expect(server.port, "v1 p0 false false false")
        info = server.call("GET", "info")
        with replay({**info, "future": True}) as port:
            expect(port, "v1 p0 false false false")
        missing = info.copy()
        del missing["audio"]
        for label, body, reason in [
            ("缺少必填字段", missing, "JSONException"),
            ("必填类型错误", {**info, "audio": 1}, "ClassCastException"),
            ("非法可选字段", {**info, "transcode": None}, "ClassCastException"),
            ("非法导入开关", {**info, "relay": 1}, "ClassCastException"),
        ]:
            with replay(body) as port:
                expect(port, label, ("契约不匹配", reason))
        offline = data.rename(root / "offline")
        expect(server.port, "503 not_ready")
        problem = server.call("GET", "info", status=503)
        with replay({**problem, "requestId": "different-id"}, 503) as port:
            expect(port, "追踪号不一致", ("错误响应不一致", "IllegalStateException"))
        with replay({**problem, "requestId": "server-id", "status": 500}, 503) as port:
            expect(port, "状态码不一致", ("错误响应不一致", "IllegalStateException"))
        offline.rename(data)
        expect(server.port, "v1 p0 false false false")
    sample(data / "original.wav")
    with Service(data, 0, "-sample") as server:
        expect(server.port, "v1 p0 true false false")
    if shutil.which("ffmpeg") and shutil.which("ffprobe"):
        with Service(data, 0, "-sample", "-jobs", "1") as server:
            expect(server.port, "v1 p0 true true false")
    else:
        print("未发现音频工具，转码开启场景仅验证响应回放", flush=True)
        with replay({**info, "audio": True, "transcode": True}) as port:
            expect(port, "v1 p0 true true false")
    store = root / "store"
    store.mkdir()
    with Service(store, 0, "-store", "new", "-relay-port", "8090") as server:
        expect(server.port, "v1 p0 false false true")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--android", metavar="SERIAL")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        if args.android:
            with android_client(args.android, root) as client:
                verify(root, client)
        else:
            verify(root)
