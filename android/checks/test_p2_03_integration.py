#!/usr/bin/env python3
"""P2-03 端到端真实双后台集成测试（Android 模拟器 dalvikvm）：
- 启动两套独立真实 EasyMusic 服务端（不同 DB、不同持久化 instanceId），分别初始化并创建个人账号；
- 所有 /v1/info、/v1/auth/login、/v1/auth/refresh、/v1/auth/me 100% 透传真实 Go 后端；
- 在 /v1/catalog/tracks 与 /v1/catalog/search 注入相同曲目 ID（same_track_001）不同标题，并支持慢响应与并发 401 续期合并断言；
- 将正式 Android 源码编译为 DEX 推入 Android 模拟器运行，验证双后台隔离、迟到响应丢弃、并发续期合并、同后台换号隔离与日志脱敏。
"""

import http.server
import json
import os
import shutil
import socket
import socketserver
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
BINARY = os.environ.get("EASYMUSIC_BINARY", os.path.join(ROOT, "server", "bin", "easymusic"))


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def find_android_sdk() -> str:
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env_key)
        if val and os.path.isfile(os.path.join(val, "platforms", "android-35", "android.jar")):
            return val
    for sdk in (
        os.path.expanduser("~/Library/Android/sdk"),
        os.path.expanduser("~/Android/Sdk"),
        os.path.expanduser("~/Android/sdk"),
    ):
        if os.path.isfile(os.path.join(sdk, "platforms", "android-35", "android.jar")):
            return sdk
    raise RuntimeError("未找到 Android SDK Platform 35")


def find_kotlin_lib() -> str:
    env_lib = os.environ.get("KOTLIN_LIB")
    if env_lib:
        return env_lib
    gradle_home = os.environ.get("GRADLE_USER_HOME", os.path.expanduser("~/.gradle"))
    dists = os.path.join(gradle_home, "wrapper", "dists", "gradle-8.11.1-bin")
    for entry in os.listdir(dists):
        candidate = os.path.join(dists, entry, "gradle-8.11.1", "lib")
        if os.path.isfile(os.path.join(candidate, "kotlin-compiler-embeddable-2.0.20.jar")):
            return candidate
    raise RuntimeError("未找到 Gradle 8.11.1 Kotlin 编译器库")


def find_d8(android_home: str) -> str:
    build_tools = os.path.join(android_home, "build-tools")
    for ver in sorted((v for v in os.listdir(build_tools) if v.startswith("35.")), reverse=True):
        candidate = os.path.join(build_tools, ver, "d8")
        if os.path.isfile(candidate):
            return candidate
    raise RuntimeError("未找到 d8")


def find_emulator_serial(adb_bin: str) -> str:
    preferred = os.environ.get("ANDROID_SERIAL")
    if preferred:
        return preferred
    out = subprocess.check_output([adb_bin, "devices"], text=True)
    for line in out.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device" and parts[0].startswith("emulator-"):
            return parts[0]
    raise RuntimeError("未找到在线的 Android 模拟器（emulator-*），请先启动模拟器或设置 ANDROID_SERIAL")


def build_dex(tmp_dir: str) -> str:
    android_home = find_android_sdk()
    platform_jar = os.path.join(android_home, "platforms", "android-35", "android.jar")
    d8_bin = find_d8(android_home)
    kotlin_lib = find_kotlin_lib()
    stdlib_jar = next(
        os.path.join(kotlin_lib, f)
        for f in sorted(os.listdir(kotlin_lib))
        if f.startswith("kotlin-stdlib-") and f.endswith(".jar")
    )

    jar_path = os.path.join(tmp_dir, "p2_03_check.jar")
    dex_dir = os.path.join(tmp_dir, "dex")
    os.makedirs(dex_dir, exist_ok=True)

    sources = [
        os.path.join(ROOT, "android/contract/Wire.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/server/ServerAddress.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/server/ServerCompatibility.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/server/ServerProber.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/security/CleartextPolicy.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/security/HttpConnectionFactory.kt"),
        os.path.join(ROOT, "android/app/src/release/kotlin/app/easymusic/android/security/VariantCleartextPolicy.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/security/SanitizedLogger.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/security/SimpleJson.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/security/AtomicFileIO.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/security/CredentialCipher.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/security/CredentialStore.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/partition/AccountPartition.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/session/AuthApiClient.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/session/SessionCoordinator.kt"),
        os.path.join(ROOT, "android/checks/MultiServerRuntimeCheck.kt"),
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


def http_json(url: str, method: str = "GET", payload=None, headers=None):
    hdrs = {"Accept": "application/json"}
    if headers:
        hdrs.update(headers)
    data = None
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        hdrs["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8")), dict(resp.headers)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            body = json.loads(raw)
        except Exception:
            body = raw
        return e.code, body, dict(e.headers)


class RealEasyMusicServer:
    def __init__(self, workdir: str, name: str):
        self.name = name
        self.data_dir = os.path.join(workdir, name, "data")
        self.db_dir = os.path.join(workdir, name, "db")
        os.makedirs(self.data_dir, exist_ok=True)
        os.makedirs(self.db_dir, exist_ok=True)
        self.port = free_port()
        self.base_url = f"http://127.0.0.1:{self.port}"
        self.proc = None

    def start(self):
        env = os.environ.copy()
        env.update(
            {
                "EASYMUSIC_LISTEN_HOST": "127.0.0.1",
                "EASYMUSIC_PORT": str(self.port),
                "EASYMUSIC_DATA_DIR": self.data_dir,
                "EASYMUSIC_DB_PATH": os.path.join(self.db_dir, "easymusic.db"),
            }
        )
        self.proc = subprocess.Popen(
            [BINARY],
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        deadline = time.time() + 15
        while time.time() < deadline:
            try:
                status, body, _ = http_json(f"{self.base_url}/v1/info")
                if status == 200 and body.get("instanceId"):
                    return body["instanceId"]
            except Exception:
                time.sleep(0.15)
        raise RuntimeError(f"EasyMusic {self.name} 启动超时")

    def bootstrap_and_create_members(self, admin_user: str, admin_pass: str, members: list):
        token_path = os.path.join(self.data_dir, "bootstrap.token")
        with open(token_path, "r", encoding="utf-8") as f:
            setup_token = f.read().strip()
        status, body, _ = http_json(
            f"{self.base_url}/v1/bootstrap/admin",
            method="POST",
            payload={
                "setupToken": setup_token,
                "username": admin_user,
                "password": admin_pass,
                "displayName": admin_user,
                "transport": "bearer",
            },
        )
        assert status == 201, f"bootstrap failed: {status} {body}"
        admin_token = body["accessToken"]
        for uname, upass, dname in members:
            st, mb, _ = http_json(
                f"{self.base_url}/v1/admin/members",
                method="POST",
                headers={"Authorization": f"Bearer {admin_token}"},
                payload={
                    "username": uname,
                    "password": upass,
                    "displayName": dname,
                    "role": "member",
                },
            )
            assert st == 201, f"create member {uname} failed: {st} {mb}"

    def stop(self):
        if self.proc and self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.proc.kill()


class ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True


def start_catalog_overlay_proxy(upstream_base: str, track_title: str, artist_name: str):
    """透传真实 EasyMusic 认证与服务信息，并在认证通过后返回可控同 ID 曲目与慢/过期测试钩子。"""
    state = {
        "refresh_count": 0,
        "expired_tokens": set(),
        "lock": threading.Lock(),
    }

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            pass

        def _forward_upstream(self):
            length = int(self.headers.get("Content-Length", "0"))
            body = self.rfile.read(length) if length > 0 else None
            if self.path == "/v1/auth/refresh":
                with state["lock"]:
                    state["refresh_count"] += 1
            fwd_headers = {}
            for k in ("Content-Type", "Accept", "Authorization"):
                if k in self.headers:
                    fwd_headers[k] = self.headers[k]
            req = urllib.request.Request(
                f"{upstream_base}{self.path}",
                data=body,
                headers=fwd_headers,
                method=self.command,
            )
            try:
                with urllib.request.urlopen(req, timeout=10) as resp:
                    resp_body = resp.read()
                    self.send_response(resp.status)
                    for hk in ("Content-Type", "Cache-Control", "X-Request-Id"):
                        if hk in resp.headers:
                            self.send_header(hk, resp.headers[hk])
                    self.send_header("Content-Length", str(len(resp_body)))
                    self.end_headers()
                    self.wfile.write(resp_body)
            except urllib.error.HTTPError as e:
                err_body = e.read()
                self.send_response(e.code)
                for hk in ("Content-Type", "Cache-Control", "X-Request-Id"):
                    if hk in e.headers:
                        self.send_header(hk, e.headers[hk])
                self.send_header("Content-Length", str(len(err_body)))
                self.end_headers()
                self.wfile.write(err_body)

        def _verify_auth(self):
            auth_header = self.headers.get("Authorization", "")
            if not auth_header.startswith("Bearer "):
                return 401, None
            st, _, _ = http_json(f"{upstream_base}/v1/auth/me", headers={"Authorization": auth_header})
            return st, auth_header[len("Bearer ") :]

        def _write_json(self, code: int, obj: dict):
            raw = json.dumps(obj).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Request-Id", "proxy-req-1")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_POST(self):
            self._forward_upstream()

        def do_GET(self):
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path in ("/v1/catalog/tracks", "/v1/catalog/search"):
                st, token = self._verify_auth()
                if st != 200 or not token:
                    self._write_json(401, {"status": 401, "code": "unauthorized", "detail": "未认证", "requestId": "proxy-401"})
                    return
                qs = urllib.parse.parse_qs(parsed.query)
                q = qs.get("q", [""])[0]
                if q == "SLOW_QUERY":
                    time.sleep(1.2)
                if q == "FORCE_EXPIRE_ONCE":
                    with state["lock"]:
                        if len(state["expired_tokens"]) == 0:
                            state["expired_tokens"].add(token)
                        if token in state["expired_tokens"]:
                            self._write_json(
                                401,
                                {"status": 401, "code": "token_expired", "detail": "访问令牌已过期", "requestId": "proxy-exp"},
                            )
                            return
                track = {
                    "id": "same_track_001",
                    "copies": 1,
                    "status": "active",
                    "metadata": {
                        "title": {"value": track_title, "source": "embedded"},
                        "artists": {"value": [artist_name], "source": "embedded"},
                    },
                }
                if parsed.path == "/v1/catalog/tracks":
                    self._write_json(200, {"items": [track], "total": 1})
                else:
                    self._write_json(200, {"items": [track], "truncated": False})
                return
            self._forward_upstream()

    port = free_port()
    srv = ThreadedHTTPServer(("127.0.0.1", port), Handler)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    return srv, port, state


def main():
    assert os.path.isfile(BINARY), f"请先构建服务端二进制: {BINARY}"
    android_home = find_android_sdk()
    adb_bin = os.path.join(android_home, "platform-tools", "adb")
    serial = find_emulator_serial(adb_bin)
    print(f"使用 Android 模拟器: {serial}")

    with tempfile.TemporaryDirectory(prefix="em-p2-03-") as tmp:
        dex_path = build_dex(tmp)
        srv_a = RealEasyMusicServer(tmp, "server_a")
        srv_b = RealEasyMusicServer(tmp, "server_b")
        proxy_a = proxy_b = None
        port_a = port_b = None
        try:
            id_a = srv_a.start()
            id_b = srv_b.start()
            assert id_a != id_b, f"两套独立服务 instanceId 冲突: {id_a}"
            print(f"真实双后台就绪: A={id_a}, B={id_b}")

            srv_a.bootstrap_and_create_members(
                "admin_a",
                "AdminPassA!2026",
                [
                    ("alice", "AlphaPass!2026", "Alice"),
                    ("charlie", "CharliePass!2026", "Charlie"),
                ],
            )
            srv_b.bootstrap_and_create_members(
                "admin_b",
                "AdminPassB!2026",
                [
                    ("bob", "BetaPass!2026", "Bob"),
                ],
            )

            proxy_a, port_a, state_a = start_catalog_overlay_proxy(srv_a.base_url, "Alpha-Server-Song", "Alpha-Artist")
            proxy_b, port_b, _ = start_catalog_overlay_proxy(srv_b.base_url, "Beta-Server-Song", "Beta-Artist")

            subprocess.run([adb_bin, "-s", serial, "reverse", f"tcp:{port_a}", f"tcp:{port_a}"], check=True)
            subprocess.run([adb_bin, "-s", serial, "reverse", f"tcp:{port_b}", f"tcp:{port_b}"], check=True)

            remote_dir = "/data/local/tmp/em_p2_03_test"
            remote_dex = f"{remote_dir}/classes.dex"
            remote_store = f"{remote_dir}/store"
            subprocess.run([adb_bin, "-s", serial, "shell", f"rm -rf {remote_dir} && mkdir -p {remote_store}"], check=True)
            subprocess.run([adb_bin, "-s", serial, "push", dex_path, remote_dex], check=True)

            cmd = [
                adb_bin,
                "-s",
                serial,
                "shell",
                "dalvikvm",
                "-cp",
                remote_dex,
                "MultiServerRuntimeCheckKt",
                remote_store,
                f"http://127.0.0.1:{port_a}",
                f"http://127.0.0.1:{port_b}",
                "alice",
                "AlphaPass!2026",
                "bob",
                "BetaPass!2026",
                "charlie",
                "CharliePass!2026",
            ]
            res = subprocess.run(cmd, text=True, capture_output=True)
            print(res.stdout)
            if res.stderr:
                print(res.stderr, file=sys.stderr)
            assert res.returncode == 0, f"dalvikvm 集成校验失败 (rc={res.returncode})"
            assert "ALL_P2_03_RUNTIME_CHECKS_PASSED" in res.stdout
            assert state_a["refresh_count"] == 1, f"并发 401 续期应仅发 1 次真实 refresh，实际={state_a['refresh_count']}"
            print(f"真实后端并发续期合并验证通过: refresh_count={state_a['refresh_count']}")
        finally:
            if port_a:
                subprocess.run([adb_bin, "-s", serial, "reverse", "--remove", f"tcp:{port_a}"], check=False)
            if port_b:
                subprocess.run([adb_bin, "-s", serial, "reverse", "--remove", f"tcp:{port_b}"], check=False)
            subprocess.run([adb_bin, "-s", serial, "shell", "rm -rf /data/local/tmp/em_p2_03_test"], check=False)
            if proxy_a:
                proxy_a.shutdown()
            if proxy_b:
                proxy_b.shutdown()
            srv_a.stop()
            srv_b.stop()


if __name__ == "__main__":
    main()
