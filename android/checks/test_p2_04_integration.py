#!/usr/bin/env python3
"""P2-04 端到端真实双后台集成测试（Android 模拟器 dalvikvm）：
- 启动两套独立真实 EasyMusic Go 服务（不同 DB、不同持久化 instanceId），并为 server_a 挂载带子路径 /music 的反代端口模拟同实例改址；
- 在 Android 15 模拟器（emulator-*）经 dalvikvm 运行真实客户端源码：
  1. 双后台独立登录与隔离存储；
  2. 改址核验（不同实例拒绝、明文新源重确认、同实例更新地址并重登恢复原数据）；
  3. 真实双设备会话列举、撤销他机（核验真实后端 401）、错误当前密码不毁会话、修改本人密码轮换凭据、撤销本机锁定；
  4. 真实退出登录（核验服务端会话吊销 + 本机锁定）、同后台换号隔离、重登原账号解锁恢复；
  5. 管理员角色授权边界、删除前多账号下载占用与待办统计、单账号精准移除、整后台删除（核验他后台与服务端资产完好）；
  6. 全量客户端与服务端日志零凭据/密码泄漏核验。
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

    jar_path = os.path.join(tmp_dir, "p2_04_check.jar")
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
        os.path.join(ROOT, "android/checks/AccountManagementRuntimeCheck.kt"),
    ]
    java_bin = shutil.which("java") or "java"
    cmd = [
        java_bin,
        "-cp",
        f"{kotlin_lib}/*",
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib",
        "-jvm-target",
        "17",
        "-classpath",
        f"{platform_jar}:{stdlib_jar}",
        "-d",
        jar_path,
    ] + sources
    subprocess.run(cmd, check=True)
    subprocess.run([d8_bin, "--min-api", "26", "--lib", platform_jar, "--output", dex_dir, jar_path, stdlib_jar], check=True)
    return os.path.join(dex_dir, "classes.dex")


def http_json(url: str, method: str = "GET", payload=None, headers=None):
    hdrs = {"Accept": "application/json"}
    data = None
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        hdrs["Content-Type"] = "application/json"
    if headers:
        hdrs.update(headers)
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else {}), dict(resp.headers)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            body = json.loads(raw) if raw else {}
        except Exception:
            body = {"raw": raw}
        return e.code, body, dict(e.headers)


class RealEasyMusicServer:
    def __init__(self, work_dir: str, name: str):
        self.name = name
        self.data_dir = os.path.join(work_dir, f"data_{name}")
        self.db_dir = os.path.join(work_dir, f"db_{name}")
        os.makedirs(self.data_dir, exist_ok=True)
        os.makedirs(self.db_dir, exist_ok=True)
        self.port = free_port()
        self.base_url = f"http://127.0.0.1:{self.port}"
        self.log_path = os.path.join(work_dir, f"{name}.log")
        self.proc = None
        self._log_file = None

    def start(self) -> str:
        env = os.environ.copy()
        env["EASYMUSIC_DATA_DIR"] = self.data_dir
        env["EASYMUSIC_DB_PATH"] = os.path.join(self.db_dir, "easymusic.db")
        env["EASYMUSIC_LISTEN_HOST"] = "127.0.0.1"
        env["EASYMUSIC_PORT"] = str(self.port)
        env["EASYMUSIC_COOKIE_SECURE"] = "never"
        self._log_file = open(self.log_path, "wb")
        self.proc = subprocess.Popen(
            [BINARY],
            env=env,
            stdout=self._log_file,
            stderr=subprocess.STDOUT,
        )
        deadline = time.time() + 15
        while time.time() < deadline:
            try:
                st, body, _ = http_json(f"{self.base_url}/v1/info")
                if st == 200 and body.get("instanceId"):
                    return body["instanceId"]
            except Exception:
                pass
            time.sleep(0.1)
        raise RuntimeError(f"服务端 {self.name} 启动超时: {self.read_logs()}")

    def bootstrap_and_create_members(self, admin_user: str, admin_pass: str, members: list):
        token_path = os.path.join(self.data_dir, "bootstrap.token")
        with open(token_path, "r", encoding="utf-8") as f:
            setup_token = f.read().strip()
        st, body, _ = http_json(
            f"{self.base_url}/v1/bootstrap/admin",
            method="POST",
            payload={
                "setupToken": setup_token,
                "username": admin_user,
                "password": admin_pass,
                "displayName": admin_user,
                "transport": "bearer",
                "deviceName": "SetupAdmin",
            },
        )
        assert st == 201, f"bootstrap 失败: {st} {body}"
        admin_token = body["accessToken"]
        for uname, pwd, dname in members:
            mst, mbody, _ = http_json(
                f"{self.base_url}/v1/admin/members",
                method="POST",
                payload={"username": uname, "password": pwd, "displayName": dname, "role": "member"},
                headers={"Authorization": f"Bearer {admin_token}"},
            )
            assert mst == 201, f"创建成员 {uname} 失败: {mst} {mbody}"

    def read_logs(self) -> str:
        if os.path.isfile(self.log_path):
            with open(self.log_path, "r", encoding="utf-8", errors="replace") as f:
                return f.read()
        return ""

    def stop(self):
        if self.proc and self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.proc.kill()
        if self._log_file:
            self._log_file.close()


class ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def start_subpath_reverse_proxy(upstream_base: str, prefix: str = "/music"):
    """透明反代到同一真实 Go 服务（剥离 /music 前缀），同时审计记录客户端从未请求 /v1/admin/*。"""
    audit = {"paths": [], "lock": threading.Lock()}

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            return

        def _forward(self):
            raw_path = self.path
            if raw_path.startswith(prefix + "/"):
                target_path = raw_path[len(prefix) :]
            elif raw_path == prefix:
                target_path = "/"
            else:
                self.send_response(404)
                self.end_headers()
                return
            with audit["lock"]:
                audit["paths"].append(f"{self.command} {target_path}")
            length = int(self.headers.get("Content-Length", "0"))
            body = self.rfile.read(length) if length > 0 else None
            hdrs = {}
            for k in ("Accept", "Content-Type", "Authorization"):
                if k in self.headers:
                    hdrs[k] = self.headers[k]
            req = urllib.request.Request(f"{upstream_base}{target_path}", data=body, headers=hdrs, method=self.command)
            try:
                with urllib.request.urlopen(req, timeout=10) as resp:
                    resp_body = resp.read()
                    self.send_response(resp.status)
                    for hk in ("Content-Type", "Cache-Control", "X-Request-Id"):
                        if hk in resp.headers:
                            self.send_header(hk, resp.headers[hk])
                    self.send_header("Content-Length", str(len(resp_body)))
                    self.end_headers()
                    if resp_body:
                        self.wfile.write(resp_body)
            except urllib.error.HTTPError as e:
                err_body = e.read()
                self.send_response(e.code)
                for hk in ("Content-Type", "Cache-Control", "X-Request-Id"):
                    if hk in e.headers:
                        self.send_header(hk, e.headers[hk])
                self.send_header("Content-Length", str(len(err_body)))
                self.end_headers()
                if err_body:
                    self.wfile.write(err_body)

        def do_GET(self):
            self._forward()

        def do_POST(self):
            self._forward()

        def do_DELETE(self):
            self._forward()

        def do_PATCH(self):
            self._forward()

    port = free_port()
    srv = ThreadedHTTPServer(("127.0.0.1", port), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, port, audit


def main():
    assert os.path.isfile(BINARY), f"请先构建服务端二进制: {BINARY}"
    android_home = find_android_sdk()
    adb_bin = os.path.join(android_home, "platform-tools", "adb")
    serial = find_emulator_serial(adb_bin)
    print(f"使用 Android 模拟器: {serial}")

    alice_old = "AliceOldPass!2026"
    alice_new = "AliceNewPass!2026"
    charlie_pass = "CharliePass!2026"
    bob_pass = "BetaBobPass!2026"
    admin_a_pass = "AdminPassA!2026"

    with tempfile.TemporaryDirectory(prefix="em-p2-04-") as tmp:
        dex_path = build_dex(tmp)
        srv_a = RealEasyMusicServer(tmp, "server_a")
        srv_b = RealEasyMusicServer(tmp, "server_b")
        proxy_a2 = None
        port_a2 = None
        reversed_ports = []
        try:
            id_a = srv_a.start()
            id_b = srv_b.start()
            assert id_a != id_b, f"独立实例 instanceId 冲突: {id_a}"
            print(f"真实双后台就绪: A={id_a} (:{srv_a.port}), B={id_b} (:{srv_b.port})")

            srv_a.bootstrap_and_create_members(
                "admin_a",
                admin_a_pass,
                [
                    ("alice", alice_old, "Alice"),
                    ("charlie", charlie_pass, "Charlie"),
                ],
            )
            srv_b.bootstrap_and_create_members(
                "admin_b",
                "AdminPassB!2026",
                [
                    ("bob", bob_pass, "Bob"),
                ],
            )

            # 同实例反代新地址（不同端口 + /music 子路径）
            proxy_a2, port_a2, proxy_audit = start_subpath_reverse_proxy(srv_a.base_url, "/music")

            # 预先为 Alice 登录第二设备与第三设备（分别用于测试撤销他机与改密撤销其他设备）
            st2, dev2, _ = http_json(
                f"{srv_a.base_url}/v1/auth/login",
                method="POST",
                payload={"username": "alice", "password": alice_old, "transport": "bearer", "deviceName": "OtherTablet"},
            )
            assert st2 == 200, f"第二设备登录失败: {st2} {dev2}"
            other_sess_id = dev2["session"]["id"]
            other_token = dev2["accessToken"]

            st3, dev3, _ = http_json(
                f"{srv_a.base_url}/v1/auth/login",
                method="POST",
                payload={"username": "alice", "password": alice_old, "transport": "bearer", "deviceName": "ThirdLaptop"},
            )
            assert st3 == 200, f"第三设备登录失败: {st3} {dev3}"
            third_token = dev3["accessToken"]

            for p in (srv_a.port, port_a2, srv_b.port):
                subprocess.run([adb_bin, "-s", serial, "reverse", f"tcp:{p}", f"tcp:{p}"], check=True)
                reversed_ports.append(p)

            remote_dir = "/data/local/tmp/em_p2_04_test"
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
                "AccountManagementRuntimeCheckKt",
                remote_store,
                f"http://127.0.0.1:{srv_a.port}",
                f"http://127.0.0.1:{port_a2}/music",
                f"http://127.0.0.1:{srv_b.port}",
                "alice",
                alice_old,
                alice_new,
                "charlie",
                charlie_pass,
                "bob",
                bob_pass,
                "admin_a",
                admin_a_pass,
                other_sess_id,
            ]
            res = subprocess.run(cmd, text=True, capture_output=True)
            print(res.stdout)
            if res.stderr:
                print(res.stderr, file=sys.stderr)
            assert res.returncode == 0, f"dalvikvm 集成校验失败 (rc={res.returncode})"
            assert "ALL_P2_04_RUNTIME_CHECKS_PASSED" in res.stdout

            # 回读验证真实 Go 服务端状态：
            # 1) 被撤销的第二设备与改密失效的第三设备均被 401 拒绝
            st_dev2, _, _ = http_json(f"{srv_a.base_url}/v1/auth/me", headers={"Authorization": f"Bearer {other_token}"})
            assert st_dev2 == 401, f"被撤销的第二设备必须返回 401，实际 {st_dev2}"
            st_dev3, _, _ = http_json(f"{srv_a.base_url}/v1/auth/me", headers={"Authorization": f"Bearer {third_token}"})
            assert st_dev3 == 401, f"改密后第三设备必须返回 401，实际 {st_dev3}"

            # 2) 客户端删除 server_a 后，服务端资产完全保持原状（可用 alice 新密码再次正常登录）
            st_recheck, body_recheck, _ = http_json(
                f"{srv_a.base_url}/v1/auth/login",
                method="POST",
                payload={"username": "alice", "password": alice_new, "transport": "bearer", "deviceName": "PostDeleteVerify"},
            )
            assert st_recheck == 200, f"客户端删除本地后台后服务端账号应完好可登: {st_recheck} {body_recheck}"

            # 3) 授权边界：反代审计记录中零 /v1/admin/* 请求
            assert all("/v1/admin" not in p for p in proxy_audit["paths"]), f"客户端越权调用了管理接口: {proxy_audit['paths']}"

            # 4) 真实服务端日志零明文密码/令牌泄漏
            srv_logs = srv_a.read_logs() + "\n" + srv_b.read_logs()
            for secret in (alice_old, alice_new, charlie_pass, bob_pass, admin_a_pass, other_token, third_token):
                assert secret not in srv_logs, "服务端日志泄露敏感凭据!"

            print("P2-04 真实双后台与模拟器全链路验收通过（授权边界、改址、撤销、改密、精准清理与脱敏全部核验）")
        finally:
            for p in reversed_ports:
                subprocess.run([adb_bin, "-s", serial, "reverse", "--remove", f"tcp:{p}"], check=False)
            subprocess.run([adb_bin, "-s", serial, "shell", "rm -rf /data/local/tmp/em_p2_04_test"], check=False)
            if proxy_a2:
                proxy_a2.shutdown()
            srv_a.stop()
            srv_b.stop()


if __name__ == "__main__":
    main()
