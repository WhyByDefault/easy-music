"""P1-01 端到端验证：正式 easymusic 入口启动、配置优先级、脱敏诊断、库保护与强杀恢复。"""

import hashlib
import http.client
import json
import os
from pathlib import Path
import selectors
import socket
import sqlite3
import subprocess
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[2]
BINARY = Path(os.environ.get("EASYMUSIC_BINARY", ROOT / "server/bin/easymusic")).resolve()


def sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def clean_env(extra: dict[str, str]) -> dict[str, str]:
    env = {k: v for k, v in os.environ.items() if not k.startswith("EASYMUSIC_")}
    env.update(extra)
    return env


def wire_request(port: int, method: str, path: str):
    """通过原始 TCP 读取响应，避免客户端自动忽略 HEAD 非法正文。"""
    msg = (
        f"{method} {path} HTTP/1.1\r\n"
        "Host: localhost\r\n"
        "Authorization: Bearer private-token-999\r\n"
        "Cookie: session=private-cookie-999\r\n"
        "X-Request-Id: client-forged-trace-999\r\n"
        "X-P0-Member: demo\r\n"
        "Connection: close\r\n\r\n"
    )
    with socket.create_connection(("127.0.0.1", port), timeout=5) as conn:
        conn.sendall(msg.encode())
        with conn.makefile("rb") as raw:
            status = int(raw.readline().split()[1])
            headers = http.client.parse_headers(raw)
            return status, headers, raw.read()


class EasyMusicProcess:
    def __init__(self, env: dict[str, str], args=(), stderr=None):
        self.env = clean_env(env)
        self.args = list(args)
        self.stderr = stderr if stderr is not None else subprocess.PIPE
        self.process = None
        self.host = None
        self.port = None
        self.start_ms = 0.0

    def __enter__(self):
        start = time.monotonic_ns()
        self.process = subprocess.Popen(
            [str(BINARY), *self.args],
            env=self.env,
            stdout=subprocess.PIPE,
            stderr=self.stderr,
            text=True,
        )
        try:
            with selectors.DefaultSelector() as sel:
                sel.register(self.process.stdout, selectors.EVENT_READ)
                if not sel.select(15):
                    raise TimeoutError("easymusic 启动超时")
            line = self.process.stdout.readline().strip()
            if not line:
                err = self.process.stderr.read() if self.stderr == subprocess.PIPE else ""
                raise AssertionError(f"easymusic 未输出监听地址: {err}")
            self.host, port_text = line.rsplit(":", 1)
            self.port = int(port_text)
            status, headers, body = wire_request(self.port, "GET", "/v1/health")
            if status != 200 or json.loads(body) != {"ready": True}:
                raise AssertionError(f"首次健康检查未就绪: {status} {body}")
            if headers.get("Cache-Control") != "no-store" or not headers.get("X-Request-Id"):
                raise AssertionError("健康检查缺少防缓存或追踪头")
            self.start_ms = (time.monotonic_ns() - start) / 1e6
            return self
        except BaseException:
            self.process.kill()
            self.process.wait()
            self.process.stdout.close()
            if self.stderr == subprocess.PIPE and self.process.stderr:
                self.process.stderr.close()
            raise

    def __exit__(self, *exc):
        try:
            if self.process.poll() is None:
                self.process.terminate()
                if self.process.wait(10) != 0:
                    raise AssertionError(f"easymusic 优雅退出码非 0: {self.process.returncode}")
        finally:
            if self.process.poll() is None:
                self.process.kill()
                self.process.wait()
            if self.process.stdout:
                self.process.stdout.close()
            if self.stderr == subprocess.PIPE and self.process.stderr:
                self.process.stderr.close()


class P1BootstrapTest(unittest.TestCase):
    def assert_fails_sanitized(self, root: str, expected_code: str, env: dict[str, str], args=()):
        result = subprocess.run(
            [str(BINARY), *args],
            env=clean_env(env),
            capture_output=True,
            text=True,
            timeout=10,
        )
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertEqual(result.stdout, "")
        lines = [line for line in result.stderr.splitlines() if line.strip()]
        self.assertTrue(lines, "失败启动应输出结构化 JSON 诊断")
        parsed = [json.loads(line) for line in lines]
        self.assertEqual(parsed[-1]["msg"], "startup.failed")
        self.assertEqual(parsed[-1]["code"], expected_code)
        for forbidden in (root, "private-secret-999", "private-token-999"):
            self.assertNotIn(forbidden, result.stderr)

    def test_pure_go_dependencies_exclude_cgo_and_p0(self):
        result = subprocess.run(
            ["go", "list", "-deps", "./cmd/easymusic"],
            cwd=ROOT / "server",
            capture_output=True,
            text=True,
            timeout=15,
            check=True,
        )
        deps = set(result.stdout.splitlines())
        self.assertIn("modernc.org/sqlite", deps)
        for forbidden in (
            "github.com/mattn/go-sqlite3",
            "github.com/yongchangsong/easy-music/server/cmd/p0",
            "github.com/yongchangsong/easy-music/server/internal/catalog",
            "github.com/yongchangsong/easy-music/server/internal/httpapi",
        ):
            self.assertNotIn(forbidden, deps)

    def test_module_graph_excludes_prototype_driver(self):
        modules = subprocess.check_output(
            ["go", "list", "-m", "all"], cwd=ROOT / "server", text=True, timeout=15,
        )
        self.assertNotIn("github.com/mattn/go-sqlite3", {line.split()[0] for line in modules.splitlines()})

    def test_empty_dir_readiness_routes_restart_and_redacted_logs(self):
        with tempfile.TemporaryDirectory() as root, tempfile.TemporaryFile(mode="w+") as log_file:
            data = Path(root, "data")
            data.mkdir()

            # 首次从空目录启动
            with EasyMusicProcess({"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_PORT": "0"}, stderr=log_file) as srv:
                bound_port = srv.port
                print(f"p1_first_ready port={bound_port} ready_ms={srv.start_ms:.3f}")

                # 核对 /v1/info 契约与能力开关
                status, headers, body = wire_request(bound_port, "GET", "/v1/info")
                self.assertEqual(status, 200)
                self.assertEqual(headers.get("Cache-Control"), "no-store")
                trace = headers.get("X-Request-Id")
                self.assertTrue(trace)
                self.assertNotEqual(trace, "client-forged-trace-999")
                info = json.loads(body)
                self.assertEqual(info["apiVersion"], "v1")
                self.assertTrue(info["version"])
                self.assertNotEqual(info["version"], "p0")
                self.assertIs(info["audio"], True)
                self.assertIs(info["transcode"], False)
                self.assertIs(info["relay"], False)

                # HEAD 响应无正文
                for path in ("/v1/health", "/v1/info"):
                    st, hdrs, raw_body = wire_request(bound_port, "HEAD", path)
                    self.assertEqual(st, 200)
                    self.assertEqual(raw_body, b"")
                    self.assertEqual(hdrs.get("Cache-Control"), "no-store")
                    self.assertTrue(hdrs.get("X-Request-Id"))

                # 200 -> 503 -> 200
                offline = data.rename(Path(root, "offline"))
                for path, is_health in (("/v1/health", True), ("/v1/info", False)):
                    st, hdrs, raw_body = wire_request(bound_port, "GET", path)
                    self.assertEqual(st, 503)
                    self.assertEqual(hdrs.get("Cache-Control"), "no-store")
                    prob = json.loads(raw_body)
                    self.assertEqual(prob["status"], 503)
                    self.assertEqual(prob["code"], "not_ready")
                    self.assertEqual(prob["requestId"], hdrs.get("X-Request-Id"))
                    self.assertNotIn(root, raw_body.decode())
                    if is_health:
                        self.assertIs(prob["ready"], False)
                offline.rename(data)
                for path in ("/v1/health", "/v1/info"):
                    st, _, _ = wire_request(bound_port, "GET", path)
                    self.assertEqual(st, 200)

                # 正式音频入口必须拒绝模拟身份，HEAD 拒绝时同样无正文
                for method in ("GET", "HEAD"):
                    st, hdrs, raw_body = wire_request(bound_port, method, "/v1/audio/1")
                    self.assertEqual(st, 401)
                    self.assertEqual(hdrs.get("Cache-Control"), "no-store")
                    if method == "HEAD":
                        self.assertEqual(raw_body, b"")

                # 排除仅属于 P0 的实验路由，检查 404 与 405 + Allow
                for exp_path in (
                    "/",
                    "/v1/tracks",
                    "/v1/events",
                    "/v1/storage",
                    "/v1/snapshot",
                    "/v1/legacy/preview",
                    "/v1/imports/preview",
                    "/v1/audio-cache",
                    "/v1/private-path?token=private-secret-999",
                ):
                    st, hdrs, raw_body = wire_request(bound_port, "GET", exp_path)
                    self.assertEqual(st, 404, exp_path)
                    prob = json.loads(raw_body)
                    self.assertEqual(prob["code"], "not_found")
                    self.assertEqual(prob["requestId"], hdrs.get("X-Request-Id"))

                st, hdrs, raw_body = wire_request(bound_port, "POST", "/v1/info")
                self.assertEqual(st, 405)
                self.assertEqual(hdrs.get("Allow"), "GET, HEAD")
                self.assertEqual(json.loads(raw_body)["code"], "method_not_allowed")

                st, hdrs, raw_body = wire_request(bound_port, "HEAD", "/v1/unknown-path")
                self.assertEqual(st, 404)
                self.assertEqual(raw_body, b"")

            # 验证数据库落盘参数并写入持久化设置，确认重启不重建
            db_path = data / "easymusic.db"
            self.assertTrue(db_path.is_file())
            with sqlite3.connect(db_path) as conn:
                self.assertEqual(conn.execute("PRAGMA application_id").fetchone()[0], 1162691650)
                self.assertEqual(conn.execute("PRAGMA user_version").fetchone()[0], 10)
                self.assertEqual(conn.execute("PRAGMA integrity_check").fetchone()[0], "ok")
                conn.execute(
                    "INSERT INTO platform_settings (key, value, updated_at) VALUES (?, ?, ?)",
                    ("scan.max_concurrency", "5", "2026-12-18T00:00:00Z"),
                )
                conn.commit()

            # 立即在相同端口和数据目录重启，核验端口已释放且数据保留
            with EasyMusicProcess(
                {"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_PORT": str(bound_port)},
                stderr=log_file,
            ) as restarted:
                print(f"p1_restart_ready port={restarted.port} ready_ms={restarted.start_ms:.3f}")
                self.assertEqual(restarted.port, bound_port)

            with sqlite3.connect(db_path) as conn:
                row = conn.execute(
                    "SELECT value FROM platform_settings WHERE key = ?", ("scan.max_concurrency",)
                ).fetchone()
                self.assertEqual(row, ("5",))

            # 校验全部 stderr 结构化日志均为合法 JSON 且绝无虚构路径或凭据泄漏
            log_file.seek(0)
            diagnostics = log_file.read()
            lines = [line for line in diagnostics.splitlines() if line.strip()]
            self.assertGreater(len(lines), 5)
            for line in lines:
                parsed = json.loads(line)
                self.assertIn("time", parsed)
                self.assertIn("level", parsed)
                self.assertIn("msg", parsed)
            for forbidden in (
                root,
                "private-token-999",
                "private-cookie-999",
                "client-forged-trace-999",
                "private-secret-999",
                "private-path",
            ):
                self.assertNotIn(forbidden, diagnostics)

    def test_config_conflicts_failures_and_example_config(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root, "data")
            child = data / "nested"
            child.mkdir(parents=True)
            alias = Path(root, "alias")
            alias.symlink_to(child)
            music = Path(root, "music")
            music.mkdir()
            backup = Path(root, "backup")
            backup.mkdir()

            # 占用端口冲突：配置文件指向已占用端口，但环境变量覆盖为 0 时应成功启动
            with EasyMusicProcess({"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_PORT": "0"}) as occupied:
                other_data = Path(root, "other")
                other_data.mkdir()

                # 端口占用安全失败
                self.assert_fails_sanitized(
                    root,
                    "listen_failed",
                    {"EASYMUSIC_DATA_DIR": str(other_data), "EASYMUSIC_PORT": str(occupied.port)},
                )

                # 配置文件端口被环境变量覆盖（env > file）
                cfg_path = Path(root, "conflict.json")
                cfg_path.write_text(
                    json.dumps(
                        {
                            "listenHost": "127.0.0.1",
                            "port": occupied.port,
                            "dataDir": str(other_data),
                            "allowedSourceRoots": [str(music)],
                            "backupDir": str(backup),
                        }
                    ),
                    encoding="utf-8",
                )
                with EasyMusicProcess({"EASYMUSIC_PORT": "0"}, args=["-config", str(cfg_path)]) as overridden:
                    self.assertNotEqual(overridden.port, occupied.port)

            # 各类非法配置与边界失败均保持空目录干净
            empty = Path(root, "empty")
            empty.mkdir()
            self.assert_fails_sanitized(root, "missing_data_dir", {})
            self.assert_fails_sanitized(root, "unknown_config", {"EASYMUSIC_DATA_DIR": str(empty)}, args=["-sample"])
            self.assert_fails_sanitized(
                root,
                "unknown_config",
                {"EASYMUSIC_DATA_DIR": str(empty), "EASYMUSIC_BAD_KEY": "private-secret-999"},
            )
            self.assert_fails_sanitized(
                root,
                "invalid_port",
                {"EASYMUSIC_DATA_DIR": str(empty), "EASYMUSIC_PORT": "private-secret-999"},
            )
            self.assert_fails_sanitized(
                root,
                "path_overlap",
                {"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_ALLOWED_SOURCE_ROOTS": str(alias)},
            )
            self.assert_fails_sanitized(
                root,
                "path_overlap",
                {"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_BACKUP_DIR": str(child)},
            )
            self.assert_fails_sanitized(
                root,
                "invalid_audio_tool",
                {"EASYMUSIC_DATA_DIR": str(empty), "EASYMUSIC_FFMPEG_PATH": str(Path(root, "private-secret-999"))},
            )
            self.assertEqual(list(empty.iterdir()), [])

            if os.geteuid() != 0:
                ro = Path(root, "readonly")
                ro.mkdir()
                ro.chmod(0o500)
                try:
                    self.assert_fails_sanitized(root, "data_dir_unwritable", {"EASYMUSIC_DATA_DIR": str(ro)})
                finally:
                    ro.chmod(0o700)

            # 验证仓库内双语部署示例 deploy/config.example.json 仅替换目录与端口即可直接启动
            example_path = ROOT / "deploy/config.example.json"
            self.assertTrue(example_path.is_file(), "缺少 deploy/config.example.json")
            example = json.loads(example_path.read_text(encoding="utf-8"))
            ex_data = Path(root, "ex-data")
            ex_data.mkdir()
            ex_music = Path(root, "ex-music")
            ex_music.mkdir()
            ex_backup = Path(root, "ex-backup")
            ex_backup.mkdir()
            example["port"] = 0
            example["dataDir"] = str(ex_data)
            example["dbPath"] = str(ex_data / "easymusic.db")
            example["allowedSourceRoots"] = [str(ex_music)]
            example["backupDir"] = str(ex_backup)
            test_cfg = Path(root, "example-run.json")
            test_cfg.write_text(json.dumps(example), encoding="utf-8")
            with EasyMusicProcess({}, args=["-config", str(test_cfg)]) as srv:
                st, _, _ = wire_request(srv.port, "GET", "/v1/health")
                self.assertEqual(st, 200)

    def test_rejects_p0_and_higher_version_dbs_unchanged(self):
        with tempfile.TemporaryDirectory() as root:
            for name, app_id, user_ver, want_code in (
                ("p0", 1162694704, 5, "store_p0_unsupported"),
                ("future", 1162691650, 99, "store_version_too_new"),
            ):
                with self.subTest(name=name):
                    d = Path(root, name)
                    d.mkdir()
                    db = d / "easymusic.db"
                    with sqlite3.connect(db) as conn:
                        conn.execute("CREATE TABLE stub (id INTEGER PRIMARY KEY)")
                        conn.execute(f"PRAGMA application_id = {app_id}")
                        conn.execute(f"PRAGMA user_version = {user_ver}")
                        conn.commit()
                    before = sha256_file(db)
                    self.assert_fails_sanitized(
                        root,
                        want_code,
                        {"EASYMUSIC_DATA_DIR": str(d), "EASYMUSIC_PORT": "0"},
                    )
                    self.assertEqual(sha256_file(db), before)
                    self.assertFalse((d / "easymusic.db-wal").exists())
                    self.assertFalse((d / "easymusic.db-shm").exists())

    def test_sigkill_restart_integrity(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root, "data")
            data.mkdir()
            with EasyMusicProcess({"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_PORT": "0"}) as srv:
                srv.process.kill()
                srv.process.wait(5)

            with EasyMusicProcess({"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_PORT": "0"}) as restarted:
                st, _, body = wire_request(restarted.port, "GET", "/v1/health")
                self.assertEqual(st, 200)
                self.assertEqual(json.loads(body), {"ready": True})

            with sqlite3.connect(data / "easymusic.db") as conn:
                self.assertEqual(conn.execute("PRAGMA integrity_check").fetchone()[0], "ok")
                self.assertEqual(conn.execute("PRAGMA foreign_key_check").fetchall(), [])


if __name__ == "__main__":
    unittest.main()
