#!/usr/bin/env python3
"""P2-05 端到端真实双后台 + 真实音频播放集成测试（Android 15 模拟器 dalvikvm）：
- 在本地 Linux arm64 容器（easy-music-p0:v10-arm64，含真实 FFmpeg 7.1.1 / ffprobe）内用 FFmpeg 合成真实 FLAC 与低码率 M4A/AAC 音频，
  启动两套独立真实 Go EasyMusic 服务：
  * Server A（开启真实 FFmpeg 转码，EASYMUSIC_TRANSCODE_MAX_JOBS=2）：含 5 首 FLAC（中文/拼音/多词/艺人/专辑/流派/子目录）+ 1 首 96k M4A（兼容 AAC 直传）；
  * Server B（关闭转码，EASYMUSIC_TRANSCODE_MAX_JOBS=0）：含 2 首 FLAC；
- 在 Android 15 模拟器（echo_api35）经 app_process 运行真实客户端源码与真实 Android MediaPlayer：
  1. 艺人/专辑/流派/文件夹及子目录浏览；
  2. 多词检索（周杰伦 重庆）、拼音检索（chongqing）与 limit=1 完整分页无漏重；
  3. 真实曲库手工下架推进投影版本触发 400 stale_cursor，验证自动从第 1 页重读；
  4. 清空 Server A 搜索历史，验证 Server B 历史完好隔离；
  5. Server A 真实 FFmpeg 转码播放（AAC_128 -> X-Quality: aac_128）与兼容 AAC 零编码直传（X-Quality: original），真实 MediaPlayer 解码推进进度；
  6. Server B 关闭转码请求 AAC_64 触发真实 409 transcode_disabled，先拦截确认回退（含原音字节大小），取消不播，确认后真实播放 FLAC 原音；
  7. 切后台立即停播，客户端与服务端全量日志零凭据/密码/搜索词泄漏核验。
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
LAB_IMAGE = os.environ.get("LAB_IMAGE", "easy-music-p0:v10-arm64")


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

    jar_path = os.path.join(tmp_dir, "p2_05_check.jar")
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
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/catalog/CatalogModels.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/catalog/CatalogApiClient.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/catalog/CatalogBrowser.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/playback/AudioQuality.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/playback/AudioStreamApiClient.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/playback/PlaybackController.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/playback/PlaybackEventSampler.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/playback/PlaybackQueue.kt"),
        os.path.join(ROOT, "android/app/src/main/kotlin/app/easymusic/android/playback/PlaybackStreamInput.kt"),
        os.path.join(ROOT, "android/checks/AndroidMediaPlayerEngine.kt"),
        os.path.join(ROOT, "android/checks/PlaybackQualityCheck.kt"),
        os.path.join(ROOT, "android/checks/BrowsePlayRuntimeCheck.kt"),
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


def build_linux_server(out_path: str):
    env = os.environ.copy()
    env["GOOS"] = "linux"
    env["GOARCH"] = "arm64"
    env["CGO_ENABLED"] = "0"
    env["GOPROXY"] = "off"
    env["GOCACHE"] = os.path.join(ROOT, "tmp", "cache")
    env["GOMODCACHE"] = os.path.join(ROOT, "tmp", "modules")
    env["GOTOOLCHAIN"] = "local"
    go_bin = os.path.join(ROOT, "tmp", "tools", "go", "bin", "go")
    if not os.path.isfile(go_bin):
        go_bin = shutil.which("go") or "go"
    subprocess.run([go_bin, "-C", os.path.join(ROOT, "server"), "build", "-trimpath", "-o", out_path, "./cmd/easymusic"], env=env, check=True)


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
        with urllib.request.urlopen(req, timeout=15) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else {}), dict(resp.headers)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            body = json.loads(raw) if raw else {}
        except Exception:
            body = {"raw": raw}
        return e.code, body, dict(e.headers)


def generate_synthetic_libraries(work_dir: str):
    """使用容器内真实 FFmpeg 7.1.1 合成 Server A（FLAC + 低码率 M4A）与 Server B（FLAC）曲库。"""
    lib_a = os.path.join(work_dir, "lib_a")
    lib_b = os.path.join(work_dir, "lib_b")
    os.makedirs(os.path.join(lib_a, "Mandopop", "Jay"), exist_ok=True)
    os.makedirs(os.path.join(lib_a, "Mandopop", "JJ"), exist_ok=True)
    os.makedirs(os.path.join(lib_a, "Ambient"), exist_ok=True)
    os.makedirs(os.path.join(lib_b, "Classics"), exist_ok=True)

    script = r"""
set -eu
make_flac() {
    out="$1"; freq="$2"; title="$3"; artist="$4"; album="$5"; genre="$6"; track="$7"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=${freq}:sample_rate=44100:duration=4" \
        -ac 2 -c:a flac \
        -metadata title="$title" \
        -metadata artist="$artist" \
        -metadata album="$album" \
        -metadata album_artist="$artist" \
        -metadata genre="$genre" \
        -metadata disc="1" \
        -metadata track="$track" \
        "$out"
}
make_aac_96() {
    out="$1"; freq="$2"; title="$3"; artist="$4"; album="$5"; genre="$6"
    ffmpeg -v error -y -f lavfi -i "sine=frequency=${freq}:sample_rate=44100:duration=4" \
        -ac 2 -c:a aac -b:a 96k -movflags +faststart \
        -metadata title="$title" \
        -metadata artist="$artist" \
        -metadata album="$album" \
        -metadata album_artist="$artist" \
        -metadata genre="$genre" \
        "$out"
}
make_flac "/work/lib_a/Mandopop/Jay/01_sunny_cq.flac" 440 "晴天 重庆" "周杰伦" "叶惠美" "流行" "1"
make_flac "/work/lib_a/Mandopop/Jay/02_nocturne_cq.flac" 494 "夜曲 重庆" "周杰伦" "十一月的萧邦" "流行" "2"
make_flac "/work/lib_a/Mandopop/Jay/03_qilixiang.flac" 523 "七里香" "周杰伦" "七里香" "流行" "3"
make_flac "/work/lib_a/Mandopop/JJ/04_mountain_night.flac" 587 "山城夜色" "林俊杰" "江南" "华语" "1"
make_flac "/work/lib_a/Mandopop/JJ/05_delist_target.flac" 659 "江畔微风" "林俊杰" "江南" "华语" "2"
make_aac_96 "/work/lib_a/Ambient/06_light_aac.m4a" 330 "轻音乐 AAC" "独立艺人" "午后单曲" "轻音乐"

make_flac "/work/lib_b/Classics/01_starlight.flac" 392 "星辰大海" "黄霄云" "星辰" "流行" "1"
make_flac "/work/lib_b/Classics/02_moonlight.flac" 466 "月光奏鸣" "陈奕迅" "月光" "粤语" "2"
"""
    subprocess.run(
        [
            "docker", "run", "--rm", "--pull", "never", "--network", "none",
            "--platform", "linux/arm64",
            "-v", f"{work_dir}:/work",
            "--entrypoint", "sh",
            LAB_IMAGE, "-c", script,
        ],
        check=True,
    )


class DockerEasyMusicServer:
    def __init__(self, work_dir: str, binary_path: str, name: str, library_dir: str, transcode_jobs: int):
        self.name = name
        self.port = free_port()
        self.base_url = f"http://127.0.0.1:{self.port}"
        self.data_dir = os.path.join(work_dir, f"data_{name}")
        self.library_dir = library_dir
        self.binary_path = binary_path
        self.transcode_jobs = transcode_jobs
        self.container_name = f"em-p205-{name}-{self.port}"
        os.makedirs(self.data_dir, exist_ok=True)
        self.admin_token = None

    def start(self) -> str:
        cmd = [
            "docker", "run", "-d", "--rm", "--pull", "never",
            "--name", self.container_name,
            "--platform", "linux/arm64",
            "-p", f"127.0.0.1:{self.port}:{self.port}",
            "-v", f"{self.binary_path}:/usr/local/bin/easymusic:ro",
            "-v", f"{self.data_dir}:/data",
            "-v", f"{self.library_dir}:/music:ro",
            "-e", "EASYMUSIC_DATA_DIR=/data",
            "-e", "EASYMUSIC_LISTEN_HOST=0.0.0.0",
            "-e", f"EASYMUSIC_PORT={self.port}",
            "-e", "EASYMUSIC_COOKIE_SECURE=never",
            "-e", "EASYMUSIC_ALLOWED_SOURCE_ROOTS=/music",
            "-e", f"EASYMUSIC_TRANSCODE_ENABLED={'true' if self.transcode_jobs > 0 else 'false'}",
            "-e", f"EASYMUSIC_TRANSCODE_MAX_JOBS={self.transcode_jobs}",
            "--entrypoint", "/usr/local/bin/easymusic",
            LAB_IMAGE,
        ]
        subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL)
        deadline = time.time() + 15
        while time.time() < deadline:
            try:
                st, body, _ = http_json(f"{self.base_url}/v1/info")
                if st == 200 and body.get("instanceId"):
                    return body["instanceId"]
            except Exception:
                pass
            time.sleep(0.15)
        raise RuntimeError(f"容器服务端 {self.name} 启动超时: {self.read_logs()}")

    def bootstrap_and_scan(self, admin_user: str, admin_pass: str, member_user: str, member_pass: str, member_display: str):
        token_path = os.path.join(self.data_dir, "bootstrap.token")
        deadline = time.time() + 10
        while not os.path.isfile(token_path) and time.time() < deadline:
            time.sleep(0.1)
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
        self.admin_token = body["accessToken"]
        auth_hdr = {"Authorization": f"Bearer {self.admin_token}"}

        mst, mbody, _ = http_json(
            f"{self.base_url}/v1/admin/members",
            method="POST",
            payload={"username": member_user, "password": member_pass, "displayName": member_display, "role": "member"},
            headers=auth_hdr,
        )
        assert mst == 201, f"创建成员失败: {mst} {mbody}"

        sst, sbody, _ = http_json(
            f"{self.base_url}/v1/admin/catalog/sources",
            method="POST",
            payload={"path": "/music"},
            headers=auth_hdr,
        )
        assert sst == 202, f"登记曲库来源失败: {sst} {sbody}"
        scan_id = sbody["id"]
        deadline = time.time() + 30
        while time.time() < deadline:
            gst, gbody, _ = http_json(f"{self.base_url}/v1/admin/catalog/scans/{scan_id}", headers=auth_hdr)
            assert gst == 200, f"查询扫描状态失败: {gst} {gbody}"
            if gbody.get("state") == "completed":
                assert gbody.get("errors", 0) == 0, f"扫描有错误: {gbody}"
                return gbody
            if gbody.get("state") in ("failed", "canceled"):
                raise RuntimeError(f"扫描异常结束: {gbody}")
            time.sleep(0.15)
        raise RuntimeError(f"扫描超时: {self.name}")

    def delist_track_by_title(self, title_substring: str) -> str:
        auth_hdr = {"Authorization": f"Bearer {self.admin_token}"}
        st, page, _ = http_json(f"{self.base_url}/v1/catalog/tracks?limit=50", headers=auth_hdr)
        assert st == 200, f"读取曲目失败: {st} {page}"
        target = next(t for t in page["items"] if title_substring in t["metadata"]["title"]["value"])
        dst, dbody, _ = http_json(
            f"{self.base_url}/v1/admin/catalog/tracks/{target['id']}/delist",
            method="POST",
            payload=None,
            headers=auth_hdr,
        )
        assert dst == 200, f"下架曲目失败: {dst} {dbody}"
        return target["id"]

    def read_logs(self) -> str:
        res = subprocess.run(["docker", "logs", self.container_name], text=True, capture_output=True)
        return (res.stdout or "") + "\n" + (res.stderr or "")

    def stop(self):
        subprocess.run(["docker", "rm", "-f", self.container_name], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


class ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def start_mutation_trigger(srv_a: DockerEasyMusicServer):
    """为模拟器 dalvikvm 提供一次性触发器：在翻页中途下架「江畔微风」以真实推进曲库投影 revision，制造真实 400 stale_cursor。"""
    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            return

        def do_POST(self):
            if self.path == "/mutate":
                delisted_id = srv_a.delist_track_by_title("江畔微风")
                body = json.dumps({"delistedId": delisted_id}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            else:
                self.send_response(404)
                self.end_headers()

    port = free_port()
    srv = ThreadedHTTPServer(("127.0.0.1", port), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, port


def main():
    android_home = find_android_sdk()
    adb_bin = os.path.join(android_home, "platform-tools", "adb")
    serial = find_emulator_serial(adb_bin)
    print(f"使用 Android 模拟器: {serial}")

    alice_pass = "AliceP205Pass!2026"
    bob_pass = "BobP205Pass!2026"
    admin_a_pass = "AdminAP205Pass!2026"
    admin_b_pass = "AdminBP205Pass!2026"

    with tempfile.TemporaryDirectory(prefix="em-p2-05-") as tmp:
        print("1) 编译 Linux arm64 正式服务端与 Android dex...")
        linux_bin = os.path.join(tmp, "easymusic-linux-arm64")
        build_linux_server(linux_bin)
        dex_path = build_dex(tmp)

        print("2) 使用 FFmpeg 合成真实 FLAC 与 96k M4A/AAC 曲库...")
        generate_synthetic_libraries(tmp)

        srv_a = DockerEasyMusicServer(tmp, linux_bin, "srv_a", os.path.join(tmp, "lib_a"), transcode_jobs=2)
        srv_b = DockerEasyMusicServer(tmp, linux_bin, "srv_b", os.path.join(tmp, "lib_b"), transcode_jobs=0)
        trigger_srv = None
        reversed_ports = []
        try:
            id_a = srv_a.start()
            id_b = srv_b.start()
            assert id_a != id_b
            scan_a = srv_a.bootstrap_and_scan("admin_a", admin_a_pass, "alice", alice_pass, "Alice")
            scan_b = srv_b.bootstrap_and_scan("admin_b", admin_b_pass, "bob", bob_pass, "Bob")
            print(f"3) 真实双后台就绪: A={id_a[:12]} (transcode=on, tracks={scan_a['unique']}), B={id_b[:12]} (transcode=off, tracks={scan_b['unique']})")

            trigger_srv, trigger_port = start_mutation_trigger(srv_a)

            for p in (srv_a.port, srv_b.port, trigger_port):
                subprocess.run([adb_bin, "-s", serial, "reverse", f"tcp:{p}", f"tcp:{p}"], check=True)
                reversed_ports.append(p)

            remote_dir = "/data/local/tmp/em_p2_05_test"
            remote_dex = f"{remote_dir}/classes.dex"
            remote_store = f"{remote_dir}/store"
            subprocess.run([adb_bin, "-s", serial, "shell", f"rm -rf {remote_dir} && mkdir -p {remote_store}"], check=True)
            subprocess.run([adb_bin, "-s", serial, "push", dex_path, remote_dex], check=True)

            print("4) 在 Android 15 模拟器经 app_process 执行 BrowsePlayRuntimeCheck（含真实 MediaPlayer 解码播放）...")
            cmd = [
                adb_bin, "-s", serial, "shell",
                f"CLASSPATH={remote_dex}", "app_process", "/system/bin",
                "BrowsePlayRuntimeCheckKt",
                remote_store,
                f"http://127.0.0.1:{srv_a.port}",
                f"http://127.0.0.1:{srv_b.port}",
                f"http://127.0.0.1:{trigger_port}/mutate",
                "alice", alice_pass,
                "bob", bob_pass,
            ]
            res = subprocess.run(cmd, text=True, capture_output=True, timeout=90)
            print(res.stdout)
            if res.stderr:
                print(res.stderr, file=sys.stderr)
            assert res.returncode == 0, f"app_process 集成校验失败 (rc={res.returncode})"
            assert "ALL_P2_05_RUNTIME_CHECKS_PASSED" in res.stdout

            # 核对真实服务端日志零明文密码与搜索词泄漏
            logs = srv_a.read_logs() + "\n" + srv_b.read_logs()
            for secret in (alice_pass, bob_pass, admin_a_pass, admin_b_pass, "周杰伦", "chongqing"):
                assert secret not in logs, f"服务端日志泄露敏感词或密码: {secret}"

            print("P2-05 真实双后台与 Android 15 模拟器全链路验收通过（多词/拼音分页、真实过期游标重读、历史隔离、真实转码/直传/超预算回退确认播放）")
        finally:
            for p in reversed_ports:
                subprocess.run([adb_bin, "-s", serial, "reverse", "--remove", f"tcp:{p}"], check=False)
            subprocess.run([adb_bin, "-s", serial, "shell", "rm -rf /data/local/tmp/em_p2_05_test"], check=False)
            if trigger_srv:
                trigger_srv.shutdown()
            srv_a.stop()
            srv_b.stop()


if __name__ == "__main__":
    main()
