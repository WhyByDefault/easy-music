"""用同一服务验证两个客户端。仅新增字段场景回放扩展后的真实响应。"""
import argparse
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import re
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
def future_response(info):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({**info, "future": True}).encode())

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever)
        thread.start()
        try:
            yield server.server_port
        finally:
            server.shutdown()
            thread.join()


def verify(root, android=None):
    def expect(port, expected):
        clients = {"127.0.0.1": ["node", "--input-type=module", "-e",
                   'import { sample } from "./admin/contract/sample.ts"; '
                   'console.log(await sample(process.argv[1]))']}
        if android:
            clients["10.0.2.2"] = android
        for host, command in clients.items():
            actual = output(*command, f"http://{host}:{port}/v1/info")
            if actual != expected:
                raise AssertionError((host, actual, expected))
            print(host, actual, flush=True)

    data = root / "data"
    data.mkdir()
    with Service(data) as server:
        expect(server.port, "v1 p0 false false false")
        with future_response(server.call("GET", "info")) as port:
            expect(port, "v1 p0 false false false")
        offline = data.rename(root / "offline")
        expect(server.port, "503 not_ready")
        offline.rename(data)
        expect(server.port, "v1 p0 false false false")
    sample(data / "original.wav")
    with Service(data, 0, "-sample") as server:
        expect(server.port, "v1 p0 true false false")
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
