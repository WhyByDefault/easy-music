"""P1-12 / V17、V18 端到端 HTTP 回归：内嵌管理后台静态托管、CSP、Cookie/CSRF 账号治理与权限隔离。"""

import json
from pathlib import Path
import re
import tempfile
import unittest

from test_auth import http_call, parse_set_cookies
from test_bootstrap import EasyMusicProcess


EXPECTED_CSP = (
    "default-src 'self'; script-src 'self'; style-src 'self'; "
    "img-src 'self' data: blob:; font-src 'self'; connect-src 'self'; "
    "frame-ancestors 'none'; base-uri 'self'; form-action 'self'"
)

PRIVATE_LISTENING_FIELDS = {
    "playHistory",
    "recentTracks",
    "listeningHistory",
    "events",
    "favorites",
    "playlists",
    "passwordHash",
    "password_hash",
}


class AdminUIEndToEndTest(unittest.TestCase):
    admin_pass = "AdminConsolePass!2026"
    member_pass = "MemberClientPass!2026"
    reset_pass = "ResetMemberPass!2026"
    changed_pass = "RotatedAdminPass!2026"

    def assert_admin_security_headers(self, headers):
        self.assertEqual(headers.get("Content-Security-Policy"), EXPECTED_CSP)
        self.assertEqual(headers.get("X-Content-Type-Options"), "nosniff")
        self.assertEqual(headers.get("X-Frame-Options"), "DENY")
        self.assertEqual(headers.get("Referrer-Policy"), "no-referrer")

    def test_v17_embedded_admin_static_serving_csp_and_offline_assets(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root, "data")
            data.mkdir()

            with EasyMusicProcess({"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_PORT": "0"}) as srv:
                port = srv.port

                # 根路径 / 保持 404，兼容既有正式服务契约
                st, _, raw, _ = http_call(port, "GET", "/")
                self.assertEqual(st, 404)
                self.assertEqual(json.loads(raw)["code"], "not_found")

                # /admin 重定向到 /admin/
                st, hdrs, _, _ = http_call(port, "GET", "/admin")
                self.assertIn(st, (307, 308))
                self.assertEqual(hdrs.get("Location"), "/admin/")
                self.assert_admin_security_headers(hdrs)
                self.assertEqual(hdrs.get("Cache-Control"), "no-store")

                # /admin/ 与受保护 SPA 子路径返回 HTML + 严格 CSP + no-store
                html_text = ""
                for path in ("/admin/", "/admin/setup", "/admin/login", "/admin/users", "/admin/audit", "/admin/account"):
                    st, hdrs, raw, _ = http_call(port, "GET", path)
                    self.assertEqual(st, 200, path)
                    self.assert_admin_security_headers(hdrs)
                    self.assertEqual(hdrs.get("Cache-Control"), "no-store")
                    self.assertTrue((hdrs.get("Content-Type") or "").startswith("text/html"))
                    decoded = raw.decode("utf-8")
                    self.assertIn('<div id="root"></div>', decoded)
                    if path == "/admin/":
                        html_text = decoded

                # 加载 index.html 引用的所有 /admin/assets/* 并验证离线零外链与无 P0 入口
                assets = re.findall(r'(?:src|href)="(/admin/assets/[^"]+)"', html_text)
                self.assertGreaterEqual(len(assets), 2)
                for asset_path in assets:
                    st, hdrs, raw, _ = http_call(port, "GET", asset_path)
                    self.assertEqual(st, 200, asset_path)
                    self.assertGreater(len(raw), 0)
                    self.assert_admin_security_headers(hdrs)
                    self.assertIn("immutable", hdrs.get("Cache-Control") or "")
                    text = raw.decode("utf-8", errors="ignore")
                    self.assertNotIn("fonts.googleapis.com", text)
                    self.assertNotIn("X-P0-Member", text)
                    self.assertNotIn("/v1/register", text)
                    self.assertNotIn("/v1/invite", text)

                # 不存在的静态资源返回 404 Problem JSON
                st, hdrs, raw, _ = http_call(port, "GET", "/admin/assets/missing-bundle.js")
                self.assertEqual(st, 404)
                self.assert_admin_security_headers(hdrs)
                self.assertEqual(json.loads(raw)["code"], "not_found")

                # 非 GET/HEAD 方法返回 405 + Allow: GET, HEAD
                st, hdrs, raw, _ = http_call(port, "POST", "/admin/", body={})
                self.assertEqual(st, 405)
                self.assertEqual(hdrs.get("Allow"), "GET, HEAD")
                self.assert_admin_security_headers(hdrs)
                self.assertEqual(json.loads(raw)["code"], "method_not_allowed")

    def test_v17_v18_cookie_bootstrap_csrf_member_governance_and_privacy_boundary(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root, "data")
            data.mkdir()

            with EasyMusicProcess({"EASYMUSIC_DATA_DIR": str(data), "EASYMUSIC_PORT": "0"}) as srv:
                port = srv.port
                origin = f"http://127.0.0.1:{port}"
                setup_token = (data / "bootstrap.token").read_text(encoding="utf-8").strip()

                # 1. 未初始化状态
                st, _, raw, _ = http_call(port, "GET", "/v1/bootstrap/status")
                self.assertEqual(st, 200)
                self.assertEqual(json.loads(raw), {"initialized": False})

                # 2. 通过浏览器同源 Cookie 通道完成首次初始化
                st, _, raw, set_cookies = http_call(
                    port,
                    "POST",
                    "/v1/bootstrap/admin",
                    body={
                        "setupToken": setup_token,
                        "username": "owner",
                        "displayName": "Family Owner",
                        "password": self.admin_pass,
                        "transport": "cookie",
                        "deviceName": "EasyMusic Web Admin",
                    },
                    headers={"Origin": origin, "Sec-Fetch-Site": "same-origin"},
                )
                self.assertEqual(st, 201, raw)
                boot_body = json.loads(raw)
                owner_id = boot_body["user"]["id"]
                csrf = boot_body["csrfToken"]
                admin_cookies, _ = parse_set_cookies(set_cookies)
                self.assertEqual(admin_cookies["em_csrf"], csrf)

                # 3. 跨站 Origin 或缺少 X-CSRF-Token 写受保护接口被拒绝 (403 csrf_rejected)
                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/admin/members",
                    body={"username": "eve", "password": self.member_pass, "role": "member"},
                    headers={"Origin": "https://evil.example", "X-CSRF-Token": csrf},
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 403)
                self.assertEqual(json.loads(raw)["code"], "csrf_rejected")

                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/admin/members",
                    body={"username": "eve", "password": self.member_pass, "role": "member"},
                    headers={"Origin": origin},
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 403)
                self.assertEqual(json.loads(raw)["code"], "csrf_rejected")

                # 4. 同源 + CSRF 创建普通成员与重复名冲突校验
                admin_write_headers = {
                    "Origin": origin,
                    "Sec-Fetch-Site": "same-origin",
                    "X-CSRF-Token": csrf,
                }
                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/admin/members",
                    body={
                        "username": "alice",
                        "displayName": "Alice",
                        "password": self.member_pass,
                        "role": "member",
                    },
                    headers=admin_write_headers,
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 201, raw)
                alice = json.loads(raw)

                st, _, raw, _ = http_call(
                    port,
                    "POST",
                    "/v1/admin/members",
                    body={"username": "ALICE", "password": self.member_pass, "role": "member"},
                    headers=admin_write_headers,
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 409)
                self.assertEqual(json.loads(raw)["code"], "username_conflict")

                # 5. 普通成员 Cookie 登录无法进入后台接口 (403 forbidden)
                st, _, raw, member_set_cookies = http_call(
                    port,
                    "POST",
                    "/v1/auth/login",
                    body={
                        "username": "alice",
                        "password": self.member_pass,
                        "transport": "cookie",
                        "deviceName": "Alice Phone",
                    },
                    headers={"Origin": origin, "Sec-Fetch-Site": "same-origin"},
                )
                self.assertEqual(st, 200, raw)
                member_login = json.loads(raw)
                member_session_id = member_login["session"]["id"]
                member_cookies, _ = parse_set_cookies(member_set_cookies)

                st, _, raw, _ = http_call(port, "GET", "/v1/auth/me", cookies=member_cookies)
                self.assertEqual(st, 200)
                self.assertEqual(json.loads(raw)["user"]["role"], "member")

                for admin_path in ("/v1/admin/status", "/v1/admin/members", "/v1/admin/audit"):
                    st, _, raw, _ = http_call(port, "GET", admin_path, cookies=member_cookies)
                    self.assertEqual(st, 403, admin_path)
                    self.assertEqual(json.loads(raw)["code"], "forbidden")

                # 6. 管理员成员列表仅含最小字段，绝无私密听歌字段
                st, _, raw, _ = http_call(port, "GET", "/v1/admin/members", cookies=admin_cookies)
                self.assertEqual(st, 200, raw)
                members = json.loads(raw)["items"]
                self.assertEqual(len(members), 2)
                for row in members:
                    self.assertTrue(set(row.keys()).issubset({"id", "username", "displayName", "role", "status", "lastLoginAt"}))
                    self.assertTrue(PRIVATE_LISTENING_FIELDS.isdisjoint(row.keys()))

                # 7. 查看并撤销成员设备，确认成员会话立即失效
                st, _, raw, _ = http_call(
                    port,
                    "GET",
                    f"/v1/admin/members/{alice['id']}/sessions",
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 200, raw)
                sessions = json.loads(raw)["items"]
                self.assertEqual([s["id"] for s in sessions], [member_session_id])

                st, _, _, _ = http_call(
                    port,
                    "DELETE",
                    f"/v1/admin/members/{alice['id']}/sessions/{member_session_id}",
                    headers={**admin_write_headers, "Content-Type": "application/json"},
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 204)

                st, _, _, _ = http_call(port, "GET", "/v1/auth/me", cookies=member_cookies)
                self.assertEqual(st, 401)

                # 8. 停用最后一位管理员被拒绝 (409 last_active_admin)
                st, _, raw, _ = http_call(
                    port,
                    "PATCH",
                    f"/v1/admin/members/{owner_id}/status",
                    body={"status": "disabled"},
                    headers=admin_write_headers,
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 409)
                self.assertEqual(json.loads(raw)["code"], "last_active_admin")

                # 9. 重置普通成员密码 + 启停成员
                st, _, _, _ = http_call(
                    port,
                    "POST",
                    f"/v1/admin/members/{alice['id']}/password",
                    body={"password": self.reset_pass},
                    headers=admin_write_headers,
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 204)

                st, _, _, _ = http_call(
                    port,
                    "PATCH",
                    f"/v1/admin/members/{alice['id']}/status",
                    body={"status": "disabled"},
                    headers=admin_write_headers,
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 204)

                st, _, _, _ = http_call(
                    port,
                    "PATCH",
                    f"/v1/admin/members/{alice['id']}/status",
                    body={"status": "active"},
                    headers=admin_write_headers,
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 204)

                # 10. 管理员本人改密轮换 Cookie/CSRF，并读取脱敏治理审计摘要，最后退出
                st, _, raw, rotated_set_cookies = http_call(
                    port,
                    "POST",
                    "/v1/auth/password",
                    body={"currentPassword": self.admin_pass, "newPassword": self.changed_pass},
                    headers=admin_write_headers,
                    cookies=admin_cookies,
                )
                self.assertEqual(st, 200, raw)
                rotated_csrf = json.loads(raw)["csrfToken"]
                rotated_cookies, _ = parse_set_cookies(rotated_set_cookies)

                st, _, raw, _ = http_call(port, "GET", "/v1/admin/audit", cookies=rotated_cookies)
                self.assertEqual(st, 200, raw)
                audit_items = json.loads(raw)["items"]
                self.assertGreaterEqual(len(audit_items), 5)
                for entry in audit_items:
                    self.assertEqual(set(entry.keys()), {"occurredAt", "action", "outcome", "code", "requestId"})

                st, _, _, _ = http_call(
                    port,
                    "POST",
                    "/v1/auth/logout",
                    headers={
                        "Origin": origin,
                        "Sec-Fetch-Site": "same-origin",
                        "Content-Type": "application/json",
                        "X-CSRF-Token": rotated_csrf,
                    },
                    cookies=rotated_cookies,
                )
                self.assertEqual(st, 204)

                st, _, _, _ = http_call(port, "GET", "/v1/auth/me", cookies=rotated_cookies)
                self.assertEqual(st, 401)


if __name__ == "__main__":
    unittest.main()
