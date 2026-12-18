"""P1-03 / V04 端到端验证：唯一管理员初始化、双通道会话、CSRF、限流、默认拒绝与零明文泄密。"""

import concurrent.futures
import http.client
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import sqlite3
import stat
import subprocess
import tempfile
import threading
import unittest

from test_bootstrap import EasyMusicProcess, ROOT


def http_call(
    port: int,
    method: str,
    path: str,
    body=None,
    headers: dict[str, str] | None = None,
    cookies: dict[str, str] | None = None,
):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=15)
    try:
        req_headers = {"Host": f"127.0.0.1:{port}"}
        payload = None
        if body is not None:
            payload = json.dumps(body).encode("utf-8")
            req_headers["Content-Type"] = "application/json"
        if headers:
            req_headers.update(headers)
        if cookies:
            req_headers["Cookie"] = "; ".join(f"{k}={v}" for k, v in cookies.items())
        conn.request(method, path, body=payload, headers=req_headers)
        resp = conn.getresponse()
        raw_body = resp.read()
        resp_headers = resp.headers
        set_cookies = resp_headers.get_all("Set-Cookie") or []
        return resp.status, resp_headers, raw_body, set_cookies
    finally:
        conn.close()


def parse_set_cookies(set_cookies: list[str]) -> tuple[dict[str, str], dict[str, SimpleCookie]]:
    values: dict[str, str] = {}
    parsed_map: dict[str, SimpleCookie] = {}
    for line in set_cookies:
        c = SimpleCookie()
        c.load(line)
        for name, morsel in c.items():
            values[name] = morsel.value
            parsed_map[name] = c
    return values, parsed_map


class P1AuthBootstrapTest(unittest.TestCase):
    def test_pure_go_binary_includes_argon2_without_cgo(self):
        result = subprocess.run(
            ["go", "list", "-deps", "./cmd/easymusic"],
            cwd=ROOT / "server",
            capture_output=True,
            text=True,
            timeout=15,
            check=True,
        )
        deps = set(result.stdout.splitlines())
        self.assertIn("golang.org/x/crypto/argon2", deps)
        self.assertNotIn("github.com/mattn/go-sqlite3", deps)

    def test_v04_concurrent_bootstrap_restart_sessions_csrf_rate_limit_and_zero_leaks(self):
        admin_pass = "DeployerAdminPass!2026"
        secrets_to_guard = [admin_pass, "url-secret-probe-999"]

        with tempfile.TemporaryDirectory() as root, tempfile.TemporaryFile(mode="w+") as log_file:
            data = Path(root, "data")
            data.mkdir()

            with EasyMusicProcess({"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_PORT": "0"}, stderr=log_file) as srv:
                port = srv.port
                origin = f"http://127.0.0.1:{port}"

                # 1. 空目录未初始化，且自动生成 0600 的 bootstrap.token
                st, hdrs, raw, _ = http_call(port, "GET", "/v1/bootstrap/status")
                self.assertEqual(st, 200)
                self.assertEqual(json.loads(raw), {"initialized": False})
                self.assertEqual(hdrs.get("Cache-Control"), "no-store")
                self.assertEqual(hdrs.get("X-Content-Type-Options"), "nosniff")
                self.assertEqual(hdrs.get("X-Frame-Options"), "DENY")
                self.assertEqual(hdrs.get("Referrer-Policy"), "no-referrer")
                self.assertTrue(hdrs.get("X-Request-Id"))

                token_path = data / "bootstrap.token"
                self.assertTrue(token_path.is_file())
                self.assertEqual(stat.S_IMODE(token_path.stat().st_mode), 0o600)
                setup_token = token_path.read_text(encoding="utf-8").strip()
                self.assertGreaterEqual(len(setup_token), 32)
                secrets_to_guard.append(setup_token)

                # 2. 未登录访问受保护、/v1/admin（无尾斜杠）与管理路径默认拒绝 401，忽略 X-P0-Member 与 URL query token
                for protected in (
                    "/v1/auth/me",
                    "/v1/admin",
                    "/v1/admin/status",
                    "/v1/admin/secret?token=url-secret-probe-999",
                ):
                    st, _, raw, _ = http_call(port, "GET", protected, headers={"X-P0-Member": "demo"})
                    self.assertEqual(st, 401, protected)
                    self.assertEqual(json.loads(raw)["code"], "unauthorized")

                # 3. 无注册和邀请通道
                for forbidden_route in ("/v1/register", "/v1/auth/register", "/v1/invite", "/v1/auth/invite"):
                    st, _, _, _ = http_call(port, "POST", forbidden_route, body={})
                    self.assertEqual(st, 404, forbidden_route)

                # 4. 错误初始化令牌被拒（403）
                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/bootstrap/admin",
                    body={
                        "setupToken": "wrong-bootstrap-token-0123456789abcdef",
                        "username": "owner",
                        "password": admin_pass,
                        "transport": "bearer",
                    },
                )
                self.assertEqual(st, 403)
                self.assertEqual(json.loads(raw)["code"], "invalid_bootstrap_token")

                # 5. 并发 4 个合法请求竞争建号（限流阈值 5 次以内），仅一个成功 201，其余 409
                barrier = threading.Barrier(4)

                def attempt_bootstrap(idx: int):
                    barrier.wait(timeout=10)
                    return http_call(
                        port,
                        "POST",
                        "/v1/bootstrap/admin",
                        body={
                            "setupToken": setup_token,
                            "username": "owner",
                            "password": admin_pass,
                            "displayName": "Family Admin",
                            "transport": "bearer",
                            "deviceName": f"Worker-{idx}",
                        },
                    )

                with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
                    results = list(pool.map(attempt_bootstrap, range(4)))

                statuses = [r[0] for r in results]
                self.assertEqual(statuses.count(201), 1, f"并发初始化状态分布异常: {statuses}")
                self.assertEqual(statuses.count(409), 3, f"并发冲突状态分布异常: {statuses}")

                winner_body = json.loads([r[2] for r in results if r[0] == 201][0])
                bearer_access = winner_body["accessToken"]
                bearer_refresh = winner_body["refreshToken"]
                secrets_to_guard.extend([bearer_access, bearer_refresh])

                # 6. 自动生成的 bootstrap.token 已清除，且状态已锁定为 initialized=true
                self.assertFalse(token_path.exists())
                st, _, raw, _ = http_call(port, "GET", "/v1/bootstrap/status")
                self.assertEqual(st, 200)
                self.assertEqual(json.loads(raw), {"initialized": True})

                # 7. Cookie 通道登录、跨站 CSRF 拦截、轮换续期与重放吊销
                st, _, raw, set_cookies = http_call(
                    port,
                    "POST",
                    "/v1/auth/login",
                    body={"username": "owner", "password": admin_pass, "transport": "cookie", "deviceName": "WebAdmin"},
                    headers={"Origin": origin},
                )
                self.assertEqual(st, 200, raw)
                login_body = json.loads(raw)
                self.assertNotIn("accessToken", login_body)
                self.assertNotIn("refreshToken", login_body)
                csrf_token = login_body["csrfToken"]
                cookie_vals, parsed_cookies = parse_set_cookies(set_cookies)
                self.assertIn("em_session", cookie_vals)
                self.assertIn("em_refresh", cookie_vals)
                self.assertTrue(parsed_cookies["em_session"]["em_session"]["httponly"])
                self.assertTrue(parsed_cookies["em_refresh"]["em_refresh"]["httponly"])
                secrets_to_guard.extend([cookie_vals["em_session"], cookie_vals["em_refresh"], csrf_token])

                # 跨站与缺少 CSRF 头被拒
                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/auth/refresh",
                    body={},
                    headers={"Origin": "https://evil.example", "X-CSRF-Token": csrf_token},
                    cookies=cookie_vals,
                )
                self.assertEqual(st, 403)
                self.assertEqual(json.loads(raw)["code"], "csrf_rejected")

                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/auth/logout",
                    headers={"Content-Type": "application/json", "Origin": origin},
                    cookies=cookie_vals,
                )
                self.assertEqual(st, 403)
                self.assertEqual(json.loads(raw)["code"], "csrf_rejected")

                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/auth/logout",
                    headers={"Content-Type": "application/json", "X-CSRF-Token": csrf_token},
                    cookies=cookie_vals,
                )
                self.assertEqual(st, 403)
                self.assertEqual(json.loads(raw)["code"], "csrf_rejected")

                # 正常同源 + CSRF 续期轮换
                st, _, raw, ref_set_cookies = http_call(
                    port,
                    "POST",
                    "/v1/auth/refresh",
                    body={},
                    headers={"Origin": origin, "Sec-Fetch-Site": "same-origin", "X-CSRF-Token": csrf_token},
                    cookies=cookie_vals,
                )
                self.assertEqual(st, 200, raw)
                ref_body = json.loads(raw)
                rotated_csrf = ref_body["csrfToken"]
                rotated_cookies, _ = parse_set_cookies(ref_set_cookies)
                secrets_to_guard.extend([rotated_cookies["em_session"], rotated_cookies["em_refresh"], rotated_csrf])

                # 重放已轮换旧 refresh cookie -> 触发整条设备会话链吊销
                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/auth/refresh",
                    body={},
                    headers={"Origin": origin, "X-CSRF-Token": csrf_token},
                    cookies=cookie_vals,
                )
                self.assertEqual(st, 401)
                self.assertEqual(json.loads(raw)["code"], "session_revoked")
                st, _, _, _ = http_call(port, "GET", "/v1/auth/me", cookies=rotated_cookies)
                self.assertEqual(st, 401)

                # 8. 再次 Cookie 登录并主动退出，验证退出后拒绝访问与续期
                st, _, raw, set_cookies2 = http_call(
                    port,
                    "POST",
                    "/v1/auth/login",
                    body={"username": "owner", "password": admin_pass, "transport": "cookie"},
                    headers={"Origin": origin},
                )
                self.assertEqual(st, 200)
                csrf2 = json.loads(raw)["csrfToken"]
                cookies2, _ = parse_set_cookies(set_cookies2)
                secrets_to_guard.extend([cookies2["em_session"], cookies2["em_refresh"], csrf2])

                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/auth/logout",
                    headers={"Content-Type": "application/json", "Origin": origin, "X-CSRF-Token": csrf2},
                    cookies=cookies2,
                )
                self.assertEqual(st, 204)
                self.assertEqual(raw, b"")

                st, _, _, _ = http_call(port, "GET", "/v1/auth/me", cookies=cookies2)
                self.assertEqual(st, 401)
                st, _, _, _ = http_call(
                    port,
                    "POST",
                    "/v1/auth/refresh",
                    body={},
                    headers={"Origin": origin, "X-CSRF-Token": csrf2},
                    cookies=cookies2,
                )
                self.assertEqual(st, 401)

                # 9. 登录失败限速（连续 5 次错密后第 6 次 429 + Retry-After，伪造 X-Forwarded-For 无效）
                for i in range(5):
                    st, _, raw, _ = http_call(
                        port,
                        "POST",
                        "/v1/auth/login",
                        body={"username": "owner", "password": f"WrongPass!{i:04d}", "transport": "bearer"},
                        headers={"X-Forwarded-For": f"203.0.113.{i + 1}"},
                    )
                    self.assertEqual(st, 401)
                    self.assertEqual(json.loads(raw)["code"], "invalid_credentials")

                st, hdrs, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/auth/login",
                    body={"username": "owner", "password": admin_pass, "transport": "bearer"},
                    headers={"X-Forwarded-For": "198.51.100.77"},
                )
                self.assertEqual(st, 429)
                self.assertEqual(json.loads(raw)["code"], "rate_limited")
                self.assertTrue(hdrs.get("Retry-After"))

            # 10. 重启服务：即便显式再次传入原 EASYMUSIC_BOOTSTRAP_TOKEN，初始化仍永久拒绝；
            #     且已退出的会话不可复用，未退出的 Bearer 会话重启后依然可用。
            with EasyMusicProcess(
                {
                    "EASYMUSIC_DATA_DIR": str(data),
                    "EASYMUSIC_PORT": "0",
                    "EASYMUSIC_BOOTSTRAP_TOKEN": setup_token,
                },
                stderr=log_file,
            ) as restarted:
                rport = restarted.port
                self.assertFalse((data / "bootstrap.token").exists())

                st, _, raw, _ = http_call(
                    rport,
                    "POST",
                    "/v1/bootstrap/admin",
                    body={
                        "setupToken": setup_token,
                        "username": "attacker",
                        "password": admin_pass,
                        "transport": "bearer",
                    },
                )
                self.assertEqual(st, 409)
                self.assertEqual(json.loads(raw)["code"], "already_initialized")

                # 重启前有效 Bearer 会话继续有效且可访问管理汇总
                auth_hdr = {"Authorization": f"Bearer {bearer_access}"}
                st, _, raw, _ = http_call(rport, "GET", "/v1/auth/me", headers=auth_hdr)
                self.assertEqual(st, 200, raw)
                self.assertEqual(json.loads(raw)["user"]["username"], "owner")

                st, _, raw, _ = http_call(rport, "GET", "/v1/admin/status", headers=auth_hdr)
                self.assertEqual(st, 200, raw)
                self.assertEqual(json.loads(raw), {"initialized": True, "activeUsers": 1, "activeAdmins": 1})

                # 重启后重放已退出的会话仍被拒
                st, _, _, _ = http_call(rport, "GET", "/v1/auth/me", cookies=cookies2)
                self.assertEqual(st, 401)
                st, _, _, _ = http_call(
                    rport,
                    "POST",
                    "/v1/auth/refresh",
                    body={},
                    headers={"Origin": f"http://127.0.0.1:{rport}", "X-CSRF-Token": csrf2},
                    cookies=cookies2,
                )
                self.assertEqual(st, 401)

            # 11. 核验 SQLite 完整性、Argon2id 存储与零明文泄密（数据库 + WAL + stderr 全量扫描）
            db_path = data / "easymusic.db"
            with sqlite3.connect(db_path) as conn:
                self.assertEqual(conn.execute("PRAGMA integrity_check").fetchone()[0], "ok")
                self.assertEqual(conn.execute("PRAGMA foreign_key_check").fetchall(), [])
                pw_hash = conn.execute("SELECT password_hash FROM users WHERE username = 'owner'").fetchone()[0]
                self.assertTrue(pw_hash.startswith("$argon2id$v=19$m=65536,t=3,p=1$"), pw_hash)

            raw_storage = db_path.read_bytes()
            wal_path = data / "easymusic.db-wal"
            if wal_path.exists():
                raw_storage += wal_path.read_bytes()
            for secret in secrets_to_guard:
                self.assertNotIn(secret.encode("utf-8"), raw_storage, "数据库文件或 WAL 泄露明文凭据")

            log_file.seek(0)
            diagnostics = log_file.read()
            lines = [line for line in diagnostics.splitlines() if line.strip()]
            self.assertGreater(len(lines), 10)
            for line in lines:
                parsed = json.loads(line)
                self.assertIn("time", parsed)
                self.assertIn("level", parsed)
                self.assertIn("msg", parsed)
            for forbidden in [root, *secrets_to_guard]:
                self.assertNotIn(forbidden, diagnostics, "stderr 结构化日志泄露路径或明文凭据")


if __name__ == "__main__":
    unittest.main()
