"""P1-04 / V05、V06 正式服务 HTTP 验收。"""

import concurrent.futures
from contextlib import ExitStack
import json
from pathlib import Path
import tempfile
import threading
import unittest

from test_auth import http_call, parse_set_cookies
from test_bootstrap import EasyMusicProcess


class MemberGovernanceTest(unittest.TestCase):
    password = "isolated-test-password!"
    new_password = "changed-test-password!"

    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.env = {"EASYMUSIC_DATA_DIR": str(root), "EASYMUSIC_PORT": "0"}
        self.log = self.enterContext(tempfile.TemporaryFile(mode="w+"))
        self.processes = self.enterContext(ExitStack())
        self.server = self.processes.enter_context(EasyMusicProcess(self.env, stderr=self.log))
        self.owner = self.call("POST", "/v1/bootstrap/admin", 201, body={
            "setupToken": (root / "bootstrap.token").read_text().strip(),
            "username": "owner", "password": self.password, "transport": "bearer",
        })[0]

    def call(self, method, path, expected, *, session=None, body=None, headers=None, cookies=None, port=None):
        headers = dict(headers or {})
        if session:
            headers["Authorization"] = "Bearer " + session["accessToken"]
        status, response_headers, raw, set_cookies = http_call(
            port or self.server.port, method, path, body, headers, cookies)
        self.assertIn(status, expected if isinstance(expected, tuple) else (expected,), (method, path))
        self.assertEqual(response_headers["Cache-Control"], "no-store")
        trace = response_headers["X-Request-Id"]
        self.assertTrue(trace)
        result = json.loads(raw) if raw else None
        if status >= 400:
            self.assertEqual(result["requestId"], trace)
            self.assertEqual(result["status"], status)
        return result, trace, set_cookies

    def create(self, username, role="member"):
        return self.call("POST", "/v1/admin/members", 201, session=self.owner, body={
            "username": username, "password": self.password, "role": role,
        })[:2]

    def login(self, username, password=None, expected=200, device="Test device"):
        return self.call("POST", "/v1/auth/login", expected, body={
            "username": username, "password": password or self.password,
            "transport": "bearer", "deviceName": device,
        })[0]

    def test_v05_create_page_conflict_and_admin_boundary(self):
        alice, trace = self.create(" Alice ")
        bob, _ = self.create("bob")
        self.assertEqual(alice, {
            "id": alice["id"], "username": "alice", "displayName": "alice",
            "role": "member", "status": "active",
        })
        self.assertEqual("username_conflict", self.call(
            "POST", "/v1/admin/members", 409, session=self.owner, body={
                "username": "ALICE", "password": self.password, "role": "member",
            })[0]["code"])
        path = "/v1/admin/members?limit=1"
        members = []
        while path and len(members) < 4:
            page, _, _ = self.call("GET", path, 200, session=self.owner)
            self.assertEqual(len(page["items"]), 1)
            members.extend(page["items"])
            cursor = page.get("nextCursor")
            path = "/v1/admin/members?limit=1&cursor=" + cursor if cursor else None
        self.assertEqual([row["id"] for row in members], sorted([
            alice["id"], bob["id"], self.owner["user"]["id"],
        ]))
        self.call("GET", "/v1/admin/members?limit=101", 400, session=self.owner)
        self.call("GET", "/v1/admin/members", 401)
        member = self.login("alice")
        after_login = self.call("GET", "/v1/admin/members", 200, session=self.owner)[0]["items"]
        by_name = {row["username"]: row for row in after_login}
        self.assertEqual(by_name, {
            "alice": {**alice, "lastLoginAt": member["user"]["lastLoginAt"]},
            "bob": bob,
            "owner": self.owner["user"],
        })
        for method, path, body in (
            ("GET", "/v1/admin/members", None),
            ("POST", "/v1/admin/members", {}),
            ("PATCH", f"/v1/admin/members/{bob['id']}/status", {"status": "disabled"}),
            ("POST", f"/v1/admin/members/{bob['id']}/password", {"password": self.new_password}),
            ("GET", f"/v1/admin/members/{bob['id']}/sessions", None),
            ("DELETE", f"/v1/admin/members/{bob['id']}/sessions/{member['session']['id']}", None),
            ("GET", "/v1/admin/audit", None),
        ):
            self.call(method, path, 403, session=member, body=body)
        audit = self.call("GET", "/v1/admin/audit", 200, session=self.owner)[0]["items"]
        entry = next(item for item in audit if item["requestId"] == trace)
        self.assertEqual(set(entry), {"action", "occurredAt", "outcome", "code", "requestId"})
        self.assertEqual((entry["action"], entry["outcome"]), ("member.create", "success"))
        first = self.call("GET", "/v1/admin/audit?limit=1", 200, session=self.owner)[0]
        remaining = self.call("GET", "/v1/admin/audit?cursor=" + first["nextCursor"], 200,
                              session=self.owner)[0]
        self.assertEqual(first["items"] + remaining["items"], audit)

    def refresh(self, session, expected=200, port=None):
        return self.call("POST", "/v1/auth/refresh", expected, port=port,
                         body={"refreshToken": session["refreshToken"]})[0]

    def assert_revoked(self, session, port=None):
        self.call("GET", "/v1/auth/me", 401, session=session, port=port)
        self.refresh(session, 401, port)

    def test_v05_disable_enable_reset_and_last_admin(self):
        alice, _ = self.create("alice")
        self.create("other", "admin")
        other_session = self.login("other")
        first = self.login("alice")
        second = self.login("alice")
        base = f"/v1/admin/members/{alice['id']}"
        self.call("PATCH", base + "/status", 204, session=self.owner, body={"status": "disabled"})
        self.assert_revoked(first)
        self.assert_revoked(second)
        self.login("alice", expected=401)
        self.call("PATCH", base + "/status", 204, session=self.owner, body={"status": "active"})
        self.assert_revoked(first)
        before_reset = self.login("alice")
        second_before_reset = self.login("alice")
        self.call("POST", base + "/password", 204, session=self.owner, body={"password": self.new_password})
        self.assert_revoked(before_reset)
        self.assert_revoked(second_before_reset)
        self.login("alice", expected=401)
        self.login("alice", self.new_password)

        barrier = threading.Barrier(2)

        def disable_self(session):
            barrier.wait(timeout=5)
            return self.call("PATCH", f"/v1/admin/members/{session['user']['id']}/status",
                             (204, 409), session=session, body={"status": "disabled"})[0]

        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(disable_self, (self.owner, other_session)))
        self.assertEqual([item and item["code"] for item in results].count("last_active_admin"), 1)
        self.assertEqual(results.count(None), 1)
        winner = self.owner if results[0] else other_session
        loser = other_session if results[0] else self.owner
        self.call("GET", "/v1/admin/status", 200, session=winner)
        self.assert_revoked(loser)

    def test_v06_scoped_device_revocation_refresh_race_and_restart(self):
        alice, _ = self.create("alice")
        bob, _ = self.create("bob")
        phone = self.login("alice", device="Phone")
        tablet = self.login("alice", device="Tablet")
        other = self.login("bob", device="Other")
        tablet_path = f"/v1/auth/sessions/{tablet['session']['id']}"
        admin_path = f"/v1/admin/members/{alice['id']}/sessions"
        devices = self.call("GET", "/v1/auth/sessions", 200, session=phone)[0]["items"]
        self.assertEqual({row["deviceName"] for row in devices}, {"Phone", "Tablet"})
        for row in devices:
            self.assertEqual(set(row), {"id", "deviceName", "transport", "accessExpiresAt",
                                        "refreshExpiresAt", "absoluteExpiresAt"})
        page = self.call("GET", admin_path + "?limit=1", 200, session=self.owner)[0]
        tail = self.call("GET", admin_path + "?limit=1&cursor=" + page["nextCursor"], 200,
                         session=self.owner)[0]
        self.assertEqual(page["items"] + tail["items"], devices)
        self.assertNotIn("nextCursor", tail)
        self.call("DELETE", tablet_path, 404, session=other)
        self.call("DELETE", f"/v1/admin/members/{bob['id']}/sessions/{tablet['session']['id']}",
                  404, session=self.owner)
        self.call("GET", "/v1/auth/me", 200, session=tablet)
        tablet = self.refresh(tablet)

        barrier = threading.Barrier(2)

        def revoke():
            barrier.wait(timeout=5)
            self.call("DELETE", tablet_path, 204, session=phone)

        def renew():
            barrier.wait(timeout=5)
            return self.refresh(tablet, (200, 401))

        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            revoke_task = pool.submit(revoke)
            renew_task = pool.submit(renew)
            revoke_task.result()
            rotated = renew_task.result()
        self.assert_revoked(tablet)
        if "accessToken" in rotated:
            self.assert_revoked(rotated)
        self.call("GET", "/v1/auth/me", 200, session=phone)
        self.call("GET", "/v1/auth/me", 200, session=other)

        self.call("DELETE", admin_path + "/" + phone["session"]["id"], 204, session=self.owner)
        self.assert_revoked(phone)
        self.assertEqual(self.call("GET", admin_path, 200, session=self.owner)[0], {"items": []})
        self.call("POST", "/v1/auth/logout", 204, session=other)

        self.processes.close()
        with EasyMusicProcess(self.env, stderr=self.log) as restarted:
            for session in (tablet, phone, other):
                self.assert_revoked(session, restarted.port)
            if "accessToken" in rotated:
                self.assert_revoked(rotated, restarted.port)
            self.assertEqual(self.call("GET", admin_path, 200, session=self.owner,
                                       port=restarted.port)[0], {"items": []})
        self.log.seek(0)
        diagnostic = self.log.read()
        for value in (self.password, phone["accessToken"], tablet["refreshToken"], other["accessToken"]):
            self.assertNotIn(value, diagnostic)

    def test_v06_bearer_password_change_rotates_current_device_only(self):
        self.create("alice")
        original_phone = self.login("alice", device="Phone")
        phone = self.refresh(original_phone)
        tablet = self.login("alice", device="Tablet")
        self.call("POST", "/v1/auth/password", 401, session=phone, body={
            "currentPassword": "incorrect-password", "newPassword": self.new_password,
        })
        self.call("GET", "/v1/auth/me", 200, session=tablet)
        changed = self.call("POST", "/v1/auth/password", 200, session=phone, body={
            "currentPassword": self.password, "newPassword": self.new_password,
        })[0]
        for old in (original_phone, phone, tablet):
            self.assert_revoked(old)
        self.assertEqual(changed["session"]["id"], phone["session"]["id"])
        self.assertEqual(changed["session"]["deviceName"], "Phone")
        self.assertEqual(changed["session"]["absoluteExpiresAt"], phone["session"]["absoluteExpiresAt"])
        self.assertEqual(self.call("GET", "/v1/auth/sessions", 200, session=changed)[0],
                         {"items": [changed["session"]]})
        self.processes.close()
        self.server = self.processes.enter_context(EasyMusicProcess(self.env, stderr=self.log))
        for old in (original_phone, phone, tablet):
            self.assert_revoked(old)
        self.call("GET", "/v1/auth/me", 200, session=changed)
        changed = self.refresh(changed)
        self.login("alice", expected=401)
        self.login("alice", self.new_password)
        previous_id = phone["session"]["id"]
        member_id = phone["user"]["id"]
        self.call("DELETE", f"/v1/admin/members/{member_id}/sessions/{previous_id}", 204, session=self.owner)
        self.assert_revoked(changed)

    def test_v06_cookie_password_change_requires_csrf_and_rotates_cookies(self):
        self.create("alice")
        origin = f"http://127.0.0.1:{self.server.port}"
        result, _, set_cookies = self.call("POST", "/v1/auth/login", 200, body={
            "username": "alice", "password": self.password, "deviceName": "Browser",
        }, headers={"Origin": origin})
        cookies, _ = parse_set_cookies(set_cookies)
        payload = {"currentPassword": self.password, "newPassword": self.new_password}
        self.call("POST", "/v1/auth/password", 403, body=payload, cookies=cookies,
                  headers={"Origin": origin})
        changed, _, set_cookies = self.call("POST", "/v1/auth/password", 200, body=payload,
                                            cookies=cookies, headers={
                                                "Origin": origin, "X-CSRF-Token": result["csrfToken"],
                                            })
        replacement, _ = parse_set_cookies(set_cookies)
        self.assertEqual(set(replacement), set(cookies))
        for name in cookies:
            self.assertNotEqual(replacement[name], cookies[name])
        self.assertNotIn("accessToken", changed)
        self.assertNotIn("refreshToken", changed)
        self.call("GET", "/v1/auth/me", 401, cookies=cookies)
        self.call("GET", "/v1/auth/me", 200, cookies=replacement)
        path = f"/v1/auth/sessions/{changed['session']['id']}"
        headers = {"Origin": origin, "Content-Type": "application/json", "X-CSRF-Token": changed["csrfToken"]}
        self.call("DELETE", path, 403, cookies=replacement, headers={**headers, "Origin": "https://example.invalid"})
        _, _, clear = self.call("DELETE", path, 204, cookies=replacement, headers=headers)
        cleared, _ = parse_set_cookies(clear)
        self.assertEqual(cleared, {name: "" for name in replacement})
        self.call("GET", "/v1/auth/me", 401, cookies=replacement)

    def test_v06_password_change_limit_is_shared_by_member_devices(self):
        self.create("alice")
        phone = self.login("alice", device="Phone")
        tablet = self.login("alice", device="Tablet")
        path = "/v1/auth/password"
        payload = {"currentPassword": "incorrect-password", "newPassword": self.new_password}
        for session in (phone, tablet, phone, tablet, phone):
            result, _, _ = self.call("POST", path, 401, session=session, body=payload)
            self.assertEqual(result["code"], "invalid_credentials")
        status, headers, raw, _ = http_call(self.server.port, "POST", path, payload,
                                          {"Authorization": "Bearer " + tablet["accessToken"]})
        self.assertEqual(status, 429)
        self.assertEqual(json.loads(raw)["code"], "rate_limited")
        self.assertGreater(int(headers["Retry-After"]), 0)
        self.call("POST", path, 401, session=self.owner, body=payload)

    def test_v05_admin_self_governance_clears_cookie_credentials(self):
        self.create("backup", "admin")
        origin = f"http://127.0.0.1:{self.server.port}"
        base = f"/v1/admin/members/{self.owner['user']['id']}"
        cases = (
            ("POST", base + "/password", self.password, {"password": self.new_password}),
            ("PATCH", base + "/status", self.new_password, {"status": "disabled"}),
        )
        for method, path, password, payload in cases:
            with self.subTest(method=method):
                session, _, set_cookies = self.call("POST", "/v1/auth/login", 200, body={
                    "username": "owner", "password": password,
                }, headers={"Origin": origin})
                cookies, _ = parse_set_cookies(set_cookies)
                headers = {"Origin": origin, "X-CSRF-Token": session["csrfToken"]}
                _, _, clear = self.call(method, path, 204, body=payload, cookies=cookies, headers=headers)
                cleared, _ = parse_set_cookies(clear)
                self.assertEqual(cleared, {name: "" for name in cookies})
                self.call("GET", "/v1/auth/me", 401, cookies=cookies)
                self.call("POST", "/v1/auth/refresh", 401, body={}, cookies=cookies, headers=headers)
