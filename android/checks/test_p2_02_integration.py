#!/usr/bin/env python3
"""P2-02 端到端集成测试：在 Android 运行时（dalvikvm）执行正式 HttpServerProber + Wire.kt，
验证真实 EasyMusic 服务（含反向代理路径）、独立兼容后台、自签名证书错误、不可达与不兼容识别。
"""

import http.server
import json
import os
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def find_kotlin_lib() -> str:
    env_lib = os.environ.get("KOTLIN_LIB")
    if env_lib:
        return env_lib
    gradle_home = os.environ.get("GRADLE_USER_HOME", os.path.expanduser("~/.gradle"))
    dists = os.path.join(gradle_home, "wrapper", "dists", "gradle-8.11.1-bin")
    if os.path.isdir(dists):
        for entry in os.listdir(dists):
            candidate = os.path.join(dists, entry, "gradle-8.11.1", "lib")
            if os.path.isfile(os.path.join(candidate, "kotlin-compiler-embeddable-2.0.20.jar")):
                return candidate
    raise RuntimeError("未找到 Gradle 8.11.1 Kotlin 编译器库，请设置 KOTLIN_LIB")


def build_dex(tmp_dir: str) -> str:
    android_home = os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk"))
    platform_jar = os.path.join(android_home, "platforms", "android-35", "android.jar")
    d8_bin = os.path.join(android_home, "build-tools", "35.0.1", "d8")
    kotlin_lib = find_kotlin_lib()
    stdlib_jar = next(
        os.path.join(kotlin_lib, f)
        for f in sorted(os.listdir(kotlin_lib))
        if f.startswith("kotlin-stdlib-") and f.endswith(".jar")
    )

    jar_path = os.path.join(tmp_dir, "probe_check.jar")
    dex_dir = os.path.join(tmp_dir, "dex")
    os.makedirs(dex_dir, exist_ok=True)

    sources = [
        os.path.join(ROOT, "android/contract/Wire.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/server/ServerAddress.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/server/ServerCompatibility.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/server/ServerProber.kt"),
        os.path.join(ROOT, "android/checks/ServerProbeCheck.kt"),
    ]
    subprocess.run(
        [
            "java",
            "-cp",
            f"{kotlin_lib}/*",
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib",
            "-no-reflect",
            "-classpath",
            f"{platform_jar}:{stdlib_jar}",
            "-d",
            jar_path,
            *sources,
        ],
        check=True,
    )
    subprocess.run(
        [d8_bin, "--min-api", "26", "--lib", platform_jar, "--output", dex_dir, jar_path, stdlib_jar],
        check=True,
    )
    return os.path.join(dex_dir, "classes.dex")


def make_handler(real_port: int, recorded_headers: list):
    class ProxyAndCompatHandler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            pass

        def do_GET(self):
            recorded_headers.append((self.path, dict(self.headers)))
            if self.path.startswith("/real-proxy/"):
                upstream_path = self.path[len("/real-proxy"):]
                req = urllib.request.Request(f"http://127.0.0.1:{real_port}{upstream_path}")
                with urllib.request.urlopen(req, timeout=5) as resp:
                    body = resp.read()
                    self.send_response(resp.status)
                    for k, v in resp.headers.items():
                        if k.lower() in ("content-type", "x-request-id", "cache-control"):
                            self.send_header(k, v)
                    self.end_headers()
                    self.wfile.write(body)
                return

            if self.path == "/compat-minimal/v1/info":
                payload = json.dumps(
                    {
                        "apiVersion": "v1",
                        "version": "compat-1.2.3",
                        "audio": True,
                        "extraFutureField": {"nested": [1, 2]},
                    }
                ).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("X-Request-Id", "compat-req-1")
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(payload)
                return

            if self.path == "/incompat-version/v1/info":
                payload = json.dumps({"apiVersion": "v2", "version": "2.0.0", "audio": True}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(payload)
                return

            if self.path == "/incompat-no-audio/v1/info":
                payload = json.dumps({"apiVersion": "v1", "version": "0.1.0", "audio": False}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(payload)
                return

            if self.path == "/incompat-html/v1/info":
                self.send_response(200)
                self.send_header("Content-Type", "text/html")
                self.end_headers()
                self.wfile.write(b"<html><body>Not EasyMusic</body></html>")
                return

            if self.path == "/incompat-redirect/v1/info":
                self.send_response(302)
                self.send_header("Location", "http://127.0.0.1/other")
                self.end_headers()
                return

            if self.path == "/not-ready/v1/info":
                payload = json.dumps(
                    {
                        "status": 503,
                        "code": "not_ready",
                        "detail": "数据目录暂不可用",
                        "requestId": "req-503",
                    }
                ).encode()
                self.send_response(503)
                self.send_header("Content-Type", "application/json")
                self.send_header("X-Request-Id", "req-503")
                self.end_headers()
                self.wfile.write(payload)
                return

            self.send_response(404)
            self.end_headers()

    return ProxyAndCompatHandler


def start_real_server(tmp_dir: str, port: int) -> subprocess.Popen:
    binary = os.path.join(ROOT, "server", "bin", "easymusic")
    if not os.path.isfile(binary):
        raise RuntimeError(f"缺少已构建的正式服务二进制: {binary}")
    data_dir = os.path.join(tmp_dir, "data")
    os.makedirs(data_dir, exist_ok=True)
    env = os.environ.copy()
    env["EASYMUSIC_DATA_DIR"] = data_dir
    env["EASYMUSIC_PORT"] = str(port)
    proc = subprocess.Popen(
        [binary],
        env=env,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.PIPE,
    )
    deadline = time.time() + 10.0
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/v1/health", timeout=1) as resp:
                if resp.status == 200:
                    return proc
        except Exception:
            time.sleep(0.1)
    proc.terminate()
    raise RuntimeError("真实 EasyMusic 服务未在超时内就绪")


def start_self_signed_tls(tmp_dir: str, port: int) -> http.server.ThreadingHTTPServer:
    cert = os.path.join(tmp_dir, "cert.pem")
    key = os.path.join(tmp_dir, "key.pem")
    subprocess.run(
        [
            "openssl",
            "req",
            "-x509",
            "-newkey",
            "rsa:2048",
            "-keyout",
            key,
            "-out",
            cert,
            "-days",
            "1",
            "-nodes",
            "-subj",
            "/CN=127.0.0.1",
        ],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )

    class OkHandler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            pass

        def do_GET(self):
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b'{"apiVersion":"v1","version":"tls-self","audio":true}')

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", port), OkHandler)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(certfile=cert, keyfile=key)
    srv.socket = ctx.wrap_socket(srv.socket, server_side=True)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


def run_dalvik(serial: str, remote_dex: str, url: str, expected: str) -> str:
    res = subprocess.run(
        [
            "adb",
            "-s",
            serial,
            "shell",
            "dalvikvm",
            "-cp",
            remote_dex,
            "ServerProbeCheckKt",
            url,
            expected,
        ],
        capture_output=True,
        text=True,
        check=False,
    )
    if res.returncode != 0:
        raise AssertionError(
            f"探测断言失败 url={url} expected={expected}\nstdout={res.stdout}\nstderr={res.stderr}"
        )
    return res.stdout.strip()


def main():
    if len(sys.argv) != 2:
        print("用法: test_p2_02_integration.py <adb-serial>", file=sys.stderr)
        sys.exit(2)
    serial = sys.argv[1]
    tmp_dir = tempfile.mkdtemp(prefix="easymusic-p2-02-")
    real_port = free_port()
    proxy_port = free_port()
    tls_port = free_port()
    unused_port = free_port()
    remote_dex = "/data/local/tmp/easymusic-p2-02-check.dex"
    recorded_headers = []
    real_proc = None
    proxy_srv = None
    tls_srv = None

    try:
        dex_path = build_dex(tmp_dir)
        real_proc = start_real_server(tmp_dir, real_port)

        proxy_srv = http.server.ThreadingHTTPServer(
            ("127.0.0.1", proxy_port), make_handler(real_port, recorded_headers)
        )
        threading.Thread(target=proxy_srv.serve_forever, daemon=True).start()
        tls_srv = start_self_signed_tls(tmp_dir, tls_port)

        for p in (real_port, proxy_port, tls_port):
            subprocess.run(["adb", "-s", serial, "reverse", f"tcp:{p}", f"tcp:{p}"], check=True)
        subprocess.run(["adb", "-s", serial, "push", dex_path, remote_dex], check=True, stdout=subprocess.DEVNULL)

        cases = [
            (f"http://127.0.0.1:{real_port}", "compatible"),
            (f"http://127.0.0.1:{proxy_port}/real-proxy/", "compatible"),
            (f"http://127.0.0.1:{proxy_port}/compat-minimal", "compatible"),
            (f"https://127.0.0.1:{tls_port}", "certificate_error"),
            (f"http://127.0.0.1:{unused_port}", "unreachable"),
            (f"http://127.0.0.1:{proxy_port}/not-ready", "unreachable"),
            (f"http://127.0.0.1:{proxy_port}/incompat-version", "incompatible"),
            (f"http://127.0.0.1:{proxy_port}/incompat-no-audio", "incompatible"),
            (f"http://127.0.0.1:{proxy_port}/incompat-html", "incompatible"),
            (f"http://127.0.0.1:{proxy_port}/incompat-redirect", "incompatible"),
            ("not-a-valid-url", "invalid_address"),
        ]
        for url, expected in cases:
            out = run_dalvik(serial, remote_dex, url, expected)
            print(f"[PASS] {expected:18s} {url} -> {out}")

        # 核对匿名探测未发送任何 Authorization 或 Cookie 头
        for path, hdrs in recorded_headers:
            lower = {k.lower() for k in hdrs}
            assert "authorization" not in lower, f"匿名探测不应携带 Authorization: {path}"
            assert "cookie" not in lower, f"匿名探测不应携带 Cookie: {path}"
        print(f"所有 {len(cases)} 项端到端探测场景及匿名请求头校验通过")
    finally:
        subprocess.run(["adb", "-s", serial, "shell", "rm", "-f", remote_dex], check=False)
        for p in (real_port, proxy_port, tls_port):
            subprocess.run(["adb", "-s", serial, "reverse", "--remove", f"tcp:{p}"], check=False)
        if proxy_srv:
            proxy_srv.shutdown()
            proxy_srv.server_close()
        if tls_srv:
            tls_srv.shutdown()
            tls_srv.server_close()
        if real_proc:
            real_proc.terminate()
            real_proc.wait(timeout=5)
        shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    main()
