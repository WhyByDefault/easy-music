"""P1-11 / V16 端到端验收：成员幂等播放事件、隐私隔离、下架时间窗与并发强杀恢复。"""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from datetime import datetime, timedelta, timezone
from hashlib import sha256
import http.client
import json
from pathlib import Path
import re
import sqlite3
import tempfile
import threading
import time
import unittest
from urllib.parse import urlencode

from test_auth import http_call, parse_set_cookies
from test_bootstrap import EasyMusicProcess


ISO_UTC_RE = re.compile(r"^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d{1,9}))?Z$")


def parse_utc_ns(raw: str) -> tuple[int, int]:
    m = ISO_UTC_RE.fullmatch(raw)
    if not m:
        raise ValueError(f"非法 UTC 时间: {raw}")
    base = datetime.strptime(m.group(1), "%Y-%m-%dT%H:%M:%S").replace(tzinfo=timezone.utc)
    sec = int(base.timestamp())
    frac = m.group(2) or ""
    nsec = int(frac.ljust(9, "0"))
    return sec, nsec


def format_utc_ns(sec: int, nsec: int) -> str:
    carry, nsec = divmod(nsec, 1_000_000_000)
    dt = datetime.fromtimestamp(sec + carry, tz=timezone.utc)
    prefix = dt.strftime("%Y-%m-%dT%H:%M:%S")
    if nsec == 0:
        return prefix + "Z"
    return f"{prefix}.{nsec:09d}".rstrip("0") + "Z"


def shift_utc_ns(raw: str, delta_ns: int) -> str:
    sec, nsec = parse_utc_ns(raw)
    return format_utc_ns(sec, nsec + delta_ns)


def midpoint_utc(a: str, b: str) -> str:
    sa, na = parse_utc_ns(a)
    sb, nb = parse_utc_ns(b)
    ta = sa * 1_000_000_000 + na
    tb = sb * 1_000_000_000 + nb
    mid = (ta + tb) // 2
    return format_utc_ns(mid // 1_000_000_000, mid % 1_000_000_000)


class PlayHistoryEventsTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.data = self.root / "data"
        self.music = self.root / "music"
        self.data.mkdir()
        self.music.mkdir()
        self.env = {
            "EASYMUSIC_DATA_DIR": str(self.data),
            "EASYMUSIC_PORT": "0",
            "EASYMUSIC_ALLOWED_SOURCE_ROOTS": str(self.music),
        }
        self.password = "isolated-events-pass-2026!"

    def start_server(self, log_file=None):
        srv = EasyMusicProcess(self.env, stderr=log_file)
        srv.__enter__()
        return srv

    def bootstrap_and_seed_tracks(self, track_names=("alpha", "beta"), log_file=None):
        """启动正式服务、初始化管理员与两名成员，并准备含真实磁盘文件的可下架/可恢复/可读原音曲目。"""
        with EasyMusicProcess(self.env, stderr=log_file) as srv:
            port = srv.port
            token_path = self.data / "bootstrap.token"
            st, _, raw, _ = http_call(port, "POST", "/v1/bootstrap/admin", {
                "setupToken": token_path.read_text().strip(),
                "username": "owner",
                "password": self.password,
                "transport": "bearer",
            })
            self.assertEqual(st, 201, raw)
            owner_tok = json.loads(raw)["accessToken"]

            # 创建普通成员 alice 与 bob
            members = {}
            for uname in ("alice", "bob"):
                st, _, raw, _ = http_call(port, "POST", "/v1/admin/members", {
                    "username": uname, "password": self.password, "role": "member",
                }, {"Authorization": f"Bearer {owner_tok}"})
                self.assertEqual(st, 201, raw)
                members[uname] = json.loads(raw)["id"]

            # 注册真实允许根目录来源（空目录扫描不依赖外部 ffmpeg，写入合法 OS 来源 identity）
            st, _, raw, _ = http_call(port, "POST", "/v1/admin/catalog/sources",
                                      {"path": str(self.music)},
                                      {"Authorization": f"Bearer {owner_tok}"})
            self.assertEqual(st, 202, raw)
            job = json.loads(raw)
            source_id = job["sourceId"]
            for _ in range(200):
                st, _, raw, _ = http_call(port, "GET", f"/v1/admin/catalog/scans/{job['id']}",
                                          headers={"Authorization": f"Bearer {owner_tok}"})
                self.assertEqual(st, 200, raw)
                if json.loads(raw)["state"] == "completed":
                    break
                time.sleep(0.02)
            else:
                self.fail("空来源注册扫描未完成")

        # 写入真实音频文件并在隔离正式库登记副本，使原音读取与下架/恢复均可走真实 HTTP 链路。
        tracks = {}
        db_path = self.data / "easymusic.db"
        with closing(sqlite3.connect(db_path)) as conn:
            for idx, name in enumerate(track_names):
                rel = f"{name}.mp3"
                # 最小可识别 MP3 同步帧合成字节（纯确定性字节，不依赖外部二进制工具）
                payload = (b"\xff\xfb\x90\x00" + bytes([(idx + 17) & 0xFF]) * 413) * 8
                (self.music / rel).write_bytes(payload)
                digest = sha256(payload).hexdigest()
                track_id = sha256(f"track:{name}".encode()).hexdigest()
                file_key = sha256(f"file:{source_id}:{rel}".encode()).hexdigest()
                meta = json.dumps({"title": {"source": "filename", "value": name}})
                conn.execute("INSERT INTO catalog_tracks(id) VALUES(?)", (track_id,))
                conn.execute(
                    "INSERT INTO catalog_copies(source_id, path, file_key, digest, track_id, embedded, metadata) "
                    "VALUES(?, ?, ?, ?, ?, ?, ?)",
                    (source_id, rel, file_key, digest, track_id, meta, meta),
                )
                tracks[name] = track_id
            conn.commit()
        return members, tracks

    def login(self, port: int, username: str, transport: str = "bearer"):
        st, _, raw, set_cookies = http_call(port, "POST", "/v1/auth/login", {
            "username": username,
            "password": self.password,
            "transport": transport,
        })
        self.assertEqual(st, 200, raw)
        return json.loads(raw), parse_set_cookies(set_cookies)[0]

    def fetch_all_events(self, port: int, token: str, limit: int = 20):
        items = []
        cursor = None
        seen_total = None
        for _ in range(100):
            params = {"limit": str(limit)}
            if cursor:
                params["cursor"] = cursor
            path = "/v1/history/events?" + urlencode(params)
            st, hdrs, raw, _ = http_call(port, "GET", path, headers={"Authorization": f"Bearer {token}"})
            self.assertEqual(st, 200, raw)
            self.assertEqual(hdrs.get("Cache-Control"), "no-store")
            self.assertTrue(hdrs.get("X-Request-Id"))
            page = json.loads(raw)
            if seen_total is None:
                seen_total = page["total"]
            else:
                self.assertEqual(page["total"], seen_total)
            items.extend(page["items"])
            cursor = page.get("nextCursor")
            if not cursor:
                return items, seen_total
        self.fail("分页超过安全上限")

    def test_v16_dual_accounts_auth_csrf_pagination_media_no_infer_and_privacy(self):
        log_file = self.enterContext(tempfile.TemporaryFile(mode="w+"))
        members, tracks = self.bootstrap_and_seed_tracks(("alpha", "beta"), log_file=log_file)
        track_a, track_b = tracks["alpha"], tracks["beta"]

        with EasyMusicProcess(self.env, stderr=log_file) as srv:
            port = srv.port
            origin = f"http://127.0.0.1:{port}"
            owner_tok = self.login(port, "owner")[0]["accessToken"]
            alice_tok = self.login(port, "alice")[0]["accessToken"]
            bob_tok = self.login(port, "bob")[0]["accessToken"]
            alice_cookie_body, alice_cookies = self.login(port, "alice", transport="cookie")
            alice_csrf = alice_cookie_body["csrfToken"]

            # 1. 匿名及 X-P0-Member 均被 401 拒绝
            for method in ("POST", "GET"):
                st, hdrs, raw, _ = http_call(
                    port, method, "/v1/history/events",
                    body={"events": [{"eventId": "anon-1", "trackId": track_a, "playedAt": "2026-01-01T00:00:00Z"}]}
                    if method == "POST" else None,
                    headers={"X-P0-Member": "demo"},
                )
                self.assertEqual(st, 401, raw)
                self.assertEqual(hdrs.get("Cache-Control"), "no-store")
                self.assertTrue(hdrs.get("X-Request-Id"))

            # 2. Cookie 通道强制同源、JSON Content-Type 与 CSRF
            cookie_payload = {"events": [{"eventId": "cookie-evt-1", "trackId": track_a, "playedAt": "2026-01-01T09:00:00Z"}]}
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events", cookie_payload,
                headers={"Origin": origin}, cookies=alice_cookies,
            )
            self.assertEqual(st, 403, raw)
            self.assertEqual(json.loads(raw)["code"], "csrf_rejected")

            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events", cookie_payload,
                headers={"Origin": "http://evil.example", "X-CSRF-Token": alice_csrf},
                cookies=alice_cookies,
            )
            self.assertEqual(st, 403, raw)
            self.assertEqual(json.loads(raw)["code"], "csrf_rejected")

            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events", cookie_payload,
                headers={"Origin": origin, "X-CSRF-Token": alice_csrf, "Content-Type": "text/plain"},
                cookies=alice_cookies,
            )
            self.assertEqual(st, 400, raw)

            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events", cookie_payload,
                headers={"Origin": origin, "X-CSRF-Token": alice_csrf},
                cookies=alice_cookies,
            )
            self.assertEqual(st, 200, raw)
            self.assertEqual(json.loads(raw), {"accepted": 1, "deduplicated": 0})

            # 3. 禁止客户端伪造他人成员 ID（请求体未知字段或查询参数均返回 400）
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events",
                {"events": [{"eventId": "forged-1", "trackId": track_a, "playedAt": "2026-01-01T10:00:00Z", "member": members["bob"]}]},
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 400, raw)
            st, _, raw, _ = http_call(
                port, "GET", f"/v1/history/events?member={members['bob']}",
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 400, raw)

            # 4. 双账号同 eventId 独立入账、各自计数、同批等价去重
            alice_batch = [
                {"eventId": "shared-evt-1", "trackId": track_a, "playedAt": "2026-01-01T10:00:00Z"},
                {"eventId": "shared-evt-2", "trackId": track_b, "playedAt": "2026-01-01T10:05:00.500Z"},
                {"eventId": "shared-evt-1", "trackId": track_a, "playedAt": "2026-01-01T10:00:00.000Z"},
            ]
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events", {"events": alice_batch},
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 200, raw)
            self.assertEqual(json.loads(raw), {"accepted": 2, "deduplicated": 1})

            # 重放等价亚秒（.5Z == .500Z）不重复计次
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events",
                {"events": [
                    {"eventId": "shared-evt-1", "trackId": track_a, "playedAt": "2026-01-01T10:00:00Z"},
                    {"eventId": "shared-evt-2", "trackId": track_b, "playedAt": "2026-01-01T10:05:00.5Z"},
                ]},
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 200, raw)
            self.assertEqual(json.loads(raw), {"accepted": 0, "deduplicated": 2})

            # bob 用相同 eventId 但不同曲目和时刻提交：独立入账，不与 alice 冲突
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events",
                {"events": [
                    {"eventId": "shared-evt-1", "trackId": track_b, "playedAt": "2026-02-02T08:00:00Z"},
                ]},
                headers={"Authorization": f"Bearer {bob_tok}"},
            )
            self.assertEqual(st, 200, raw)
            self.assertEqual(json.loads(raw), {"accepted": 1, "deduplicated": 0})

            # 5. 409 冲突与非法项整批回滚（零部分入账）
            rollback_cases = [
                (409, "event_conflict", [
                    {"eventId": "must-rollback-1", "trackId": track_a, "playedAt": "2026-01-01T11:00:00Z"},
                    {"eventId": "shared-evt-1", "trackId": track_b, "playedAt": "2026-01-01T10:00:00Z"},
                ]),
                (409, "event_conflict", [
                    {"eventId": "must-rollback-2", "trackId": track_a, "playedAt": "2026-01-01T11:00:00Z"},
                    {"eventId": "shared-evt-2", "trackId": track_b, "playedAt": "2026-01-01T10:05:00.500000001Z"},
                ]),
                (409, "event_conflict", [
                    {"eventId": "must-rollback-3", "trackId": track_a, "playedAt": "2026-01-01T11:00:00Z"},
                    {"eventId": "intra-dup", "trackId": track_a, "playedAt": "2026-01-01T11:01:00Z"},
                    {"eventId": "intra-dup", "trackId": track_b, "playedAt": "2026-01-01T11:01:00Z"},
                ]),
                (400, "unknown_track", [
                    {"eventId": "must-rollback-4", "trackId": track_a, "playedAt": "2026-01-01T11:00:00Z"},
                    {"eventId": "bad-track-ref", "trackId": "0" * 64, "playedAt": "2026-01-01T11:02:00Z"},
                ]),
                (400, "validation_error", [
                    {"eventId": "must-rollback-5", "trackId": track_a, "playedAt": "2026-01-01T11:00:00Z"},
                    {"eventId": "bad-tz", "trackId": track_a, "playedAt": "2026-01-01T19:00:00+08:00"},
                ]),
            ]
            for want_status, want_code, events in rollback_cases:
                st, _, raw, _ = http_call(
                    port, "POST", "/v1/history/events", {"events": events},
                    headers={"Authorization": f"Bearer {alice_tok}"},
                )
                self.assertEqual(st, want_status, (want_code, raw))
                prob = json.loads(raw)
                self.assertEqual(prob["code"], want_code)
                self.assertTrue(prob.get("errors"), raw)

            # 6. 补充若干事件并验证本人游标分页回读（limit=2）与双账号隔离
            extra = [
                {"eventId": f"page-evt-{i}", "trackId": track_a if i % 2 == 0 else track_b,
                 "playedAt": f"2026-01-01T12:0{i}:00Z"}
                for i in range(4)
            ]
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events", {"events": extra},
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 200, raw)
            self.assertEqual(json.loads(raw), {"accepted": 4, "deduplicated": 0})

            alice_items, alice_total = self.fetch_all_events(port, alice_tok, limit=2)
            self.assertEqual(alice_total, 7)
            self.assertEqual(len(alice_items), 7)
            alice_ids = [item["eventId"] for item in alice_items]
            self.assertEqual(alice_ids, [
                "page-evt-3", "page-evt-2", "page-evt-1", "page-evt-0",
                "shared-evt-2", "shared-evt-1", "cookie-evt-1",
            ])

            bob_items, bob_total = self.fetch_all_events(port, bob_tok, limit=2)
            self.assertEqual(bob_total, 1)
            self.assertEqual([(e["eventId"], e["trackId"]) for e in bob_items], [("shared-evt-1", track_b)])

            # 非法游标返回 400
            st, _, raw, _ = http_call(
                port, "GET", "/v1/history/events?cursor=invalid-cursor",
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 400, raw)

            # 7. 核对媒体读取（GET / HEAD / Range）绝不自动推断或写入播放事件
            st, _, _, _ = http_call(port, "GET", f"/v1/audio/{track_a}",
                                    headers={"Authorization": f"Bearer {alice_tok}"})
            self.assertEqual(st, 200)
            st, _, _, _ = http_call(port, "HEAD", f"/v1/audio/{track_a}",
                                    headers={"Authorization": f"Bearer {alice_tok}"})
            self.assertEqual(st, 200)
            st, _, _, _ = http_call(port, "GET", f"/v1/audio/{track_a}",
                                    headers={"Authorization": f"Bearer {alice_tok}", "Range": "bytes=0-31"})
            self.assertEqual(st, 206)
            _, alice_total_after_audio = self.fetch_all_events(port, alice_tok, limit=20)
            self.assertEqual(alice_total_after_audio, 7, "媒体读取不应自动产生播放事件")

            # 8. 核对所有管理接口不返回个人播放事件明细
            for admin_path in ("/v1/admin/status", "/v1/admin/members", "/v1/admin/audit", "/v1/admin/catalog/tracks"):
                st, _, raw, _ = http_call(port, "GET", admin_path,
                                          headers={"Authorization": f"Bearer {owner_tok}"})
                self.assertEqual(st, 200, (admin_path, raw))
                for secret_evt in ("shared-evt-1", "cookie-evt-1", "page-evt-3"):
                    self.assertNotIn(secret_evt.encode(), raw, f"管理接口 {admin_path} 泄露了个人播放事件")

        # 核对结构化脱敏日志不泄露任何个人播放事件 ID 或播放时间
        log_file.seek(0)
        log_text = log_file.read()
        for sensitive in ("shared-evt-1", "cookie-evt-1", "page-evt-3", "must-rollback-1"):
            self.assertNotIn(sensitive, log_text, f"日志泄露了个人事件详情: {sensitive}")

    def test_v16_delist_restore_second_delist_windows_and_replay(self):
        _, tracks = self.bootstrap_and_seed_tracks(("alpha", "beta"))
        track_a, track_b = tracks["alpha"], tracks["beta"]

        with EasyMusicProcess(self.env) as srv:
            port = srv.port
            owner_tok = self.login(port, "owner")[0]["accessToken"]
            alice_tok = self.login(port, "alice")[0]["accessToken"]

            # 预提交一条正常事件，供后续下架期间验证幂等重放
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events",
                {"events": [{"eventId": "evt-pre", "trackId": track_a, "playedAt": "2026-01-01T08:00:00Z"}]},
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 200, raw)

            # 第一轮下架 -> 等待 -> 恢复 -> 等待 -> 第二轮下架
            st, _, raw, _ = http_call(port, "POST", f"/v1/admin/catalog/tracks/{track_a}/delist",
                                      headers={"Authorization": f"Bearer {owner_tok}"})
            self.assertEqual(st, 200, raw)
            t_delist_1 = json.loads(raw)["delistedAt"]
            time.sleep(0.02)

            st, _, raw, _ = http_call(port, "POST", f"/v1/admin/catalog/tracks/{track_a}/restore",
                                      headers={"Authorization": f"Bearer {owner_tok}"})
            self.assertEqual(st, 200, raw)
            t_restore_1 = json.loads(raw)["restoredAt"]
            time.sleep(0.02)

            st, _, raw, _ = http_call(port, "POST", f"/v1/admin/catalog/tracks/{track_a}/delist",
                                      headers={"Authorization": f"Bearer {owner_tok}"})
            self.assertEqual(st, 200, raw)
            t_delist_2 = json.loads(raw)["delistedAt"]

            # 验证允许补报：下架前、第一轮下架精确时刻、第一轮恢复精确时刻、恢复至二次下架间、二次下架精确时刻
            allowed_events = [
                {"eventId": "win-before-d1", "trackId": track_a, "playedAt": shift_utc_ns(t_delist_1, -1)},
                {"eventId": "win-exact-d1", "trackId": track_a, "playedAt": t_delist_1},
                {"eventId": "win-exact-r1", "trackId": track_a, "playedAt": t_restore_1},
                {"eventId": "win-between-r1-d2", "trackId": track_a, "playedAt": midpoint_utc(t_restore_1, t_delist_2)},
                {"eventId": "win-exact-d2", "trackId": track_a, "playedAt": t_delist_2},
            ]
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events", {"events": allowed_events},
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 200, raw)
            self.assertEqual(json.loads(raw), {"accepted": len(allowed_events), "deduplicated": 0})

            # 验证拒绝新事件：第一轮下架区间内（哪怕已恢复）与第二轮下架区间内，且整批回滚（track_b 也不入账）
            blocked_times = [
                shift_utc_ns(t_delist_1, +1),
                midpoint_utc(t_delist_1, t_restore_1),
                shift_utc_ns(t_restore_1, -1),
                shift_utc_ns(t_delist_2, +1),
                shift_utc_ns(t_delist_2, +1_000_000_000),
            ]
            for idx, blocked_ts in enumerate(blocked_times):
                st, _, raw, _ = http_call(
                    port, "POST", "/v1/history/events",
                    {"events": [
                        {"eventId": f"companion-rollback-{idx}", "trackId": track_b, "playedAt": blocked_ts},
                        {"eventId": f"blocked-delist-{idx}", "trackId": track_a, "playedAt": blocked_ts},
                    ]},
                    headers={"Authorization": f"Bearer {alice_tok}"},
                )
                self.assertEqual(st, 409, (idx, blocked_ts, raw))
                self.assertEqual(json.loads(raw)["code"], "track_delisted")

            # 下架状态下重放已提交事件必须幂等放行
            st, _, raw, _ = http_call(
                port, "POST", "/v1/history/events",
                {"events": [{"eventId": "evt-pre", "trackId": track_a, "playedAt": "2026-01-01T08:00:00Z"}, *allowed_events]},
                headers={"Authorization": f"Bearer {alice_tok}"},
            )
            self.assertEqual(st, 200, raw)
            self.assertEqual(json.loads(raw), {"accepted": 0, "deduplicated": 1 + len(allowed_events)})

        # 重启服务后核对持久化数据与计数
        with EasyMusicProcess(self.env) as restarted:
            alice_tok = self.login(restarted.port, "alice")[0]["accessToken"]
            items, total = self.fetch_all_events(restarted.port, alice_tok, limit=10)
            self.assertEqual(total, 6)
            self.assertEqual(
                {e["eventId"] for e in items},
                {"evt-pre", "win-before-d1", "win-exact-d1", "win-exact-r1", "win-between-r1-d2", "win-exact-d2"},
            )

    def test_v16_concurrent_writes_sigkill_recovery_and_replay(self):
        _, tracks = self.bootstrap_and_seed_tracks(("alpha", "beta"))
        track_a, track_b = tracks["alpha"], tracks["beta"]

        confirmed = {"alice": {}, "bob": {}}
        pending_batches = {"alice": [], "bob": []}
        base = datetime(2026, 4, 1, 0, 0, 0, tzinfo=timezone.utc)

        def make_batch(prefix: str, start_idx: int, count: int, track_id: str):
            return [
                {
                    "eventId": f"{prefix}-{i:04d}",
                    "trackId": track_id,
                    "playedAt": (base + timedelta(seconds=i)).strftime("%Y-%m-%dT%H:%M:%SZ"),
                }
                for i in range(start_idx, start_idx + count)
            ]

        srv = self.start_server()
        try:
            port = srv.port
            tokens = {
                "alice": self.login(port, "alice")[0]["accessToken"],
                "bob": self.login(port, "bob")[0]["accessToken"],
            }

            # 第一阶段：双账号并发写入 + 并发分页读取，收集明确 200 确认清单
            lock = threading.Lock()
            barrier = threading.Barrier(3, timeout=10)

            def writer(member: str, track_id: str):
                barrier.wait()
                for b in range(15):
                    batch = make_batch(f"conf-{member}", b * 5, 5, track_id)
                    st, _, raw, _ = http_call(
                        port, "POST", "/v1/history/events", {"events": batch},
                        headers={"Authorization": f"Bearer {tokens[member]}"},
                    )
                    self.assertEqual(st, 200, raw)
                    with lock:
                        for ev in batch:
                            confirmed[member][ev["eventId"]] = ev

            def reader():
                barrier.wait()
                for _ in range(20):
                    for member in ("alice", "bob"):
                        st, _, raw, _ = http_call(
                            port, "GET", "/v1/history/events?limit=10",
                            headers={"Authorization": f"Bearer {tokens[member]}"},
                        )
                        self.assertEqual(st, 200, raw)

            with ThreadPoolExecutor(3) as pool:
                f1 = pool.submit(writer, "alice", track_a)
                f2 = pool.submit(writer, "bob", track_b)
                f3 = pool.submit(reader)
                for f in (f1, f2, f3):
                    f.result()

            self.assertEqual(len(confirmed["alice"]), 75)
            self.assertEqual(len(confirmed["bob"]), 75)

            # 第二阶段：发送未等待回执的并发在途批次并立即 SIGKILL 强杀隔离进程
            for idx in range(4):
                pending_batches["alice"].append(make_batch("pend-alice", idx * 10, 10, track_a))
                pending_batches["bob"].append(make_batch("pend-bob", idx * 10, 10, track_b))

            conns = []
            try:
                for member in ("alice", "bob"):
                    for batch in pending_batches[member]:
                        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
                        conns.append(conn)
                        conn.request(
                            "POST",
                            "/v1/history/events",
                            body=json.dumps({"events": batch}).encode("utf-8"),
                            headers={
                                "Host": f"127.0.0.1:{port}",
                                "Content-Type": "application/json",
                                "Authorization": f"Bearer {tokens[member]}",
                            },
                        )
                srv.process.kill()
                srv.process.wait(timeout=5)
            finally:
                for conn in conns:
                    conn.close()
        finally:
            if srv.process.poll() is None:
                srv.process.kill()
                srv.process.wait(timeout=5)
            if srv.process.stdout:
                srv.process.stdout.close()
            if srv.process.stderr:
                srv.process.stderr.close()

        # 第三阶段：重启隔离进程，核对数据库完整性、已确认不丢、在途整批原子性及重放最终一致
        with EasyMusicProcess(self.env) as restarted:
            port = restarted.port
            tokens = {
                "alice": self.login(port, "alice")[0]["accessToken"],
                "bob": self.login(port, "bob")[0]["accessToken"],
            }

            with closing(sqlite3.connect(self.data / "easymusic.db")) as conn:
                self.assertEqual(conn.execute("PRAGMA integrity_check").fetchone()[0], "ok")
                self.assertEqual(conn.execute("PRAGMA foreign_key_check").fetchall(), [])

            for member in ("alice", "bob"):
                items, total = self.fetch_all_events(port, tokens[member], limit=50)
                self.assertEqual(total, len(items))
                present = {e["eventId"]: (e["trackId"], e["playedAt"]) for e in items}

                # 已确认清单 100% 不丢
                for eid, ev in confirmed[member].items():
                    self.assertIn(eid, present, f"{member} 丢失已提交事件 {eid}")
                    self.assertEqual(present[eid], (ev["trackId"], ev["playedAt"]))

                # 每个在途批次要么全在、要么全不在（原子性）
                for batch in pending_batches[member]:
                    hits = sum(1 for ev in batch if ev["eventId"] in present)
                    self.assertIn(hits, (0, len(batch)), f"{member} 出现半提交批次: {hits}/{len(batch)}")

                # 按确认清单 + 在途清单全部重放：幂等不丢不重
                replay_all = list(confirmed[member].values()) + [ev for b in pending_batches[member] for ev in b]
                for offset in range(0, len(replay_all), 25):
                    chunk = replay_all[offset:offset + 25]
                    st, _, raw, _ = http_call(
                        port, "POST", "/v1/history/events", {"events": chunk},
                        headers={"Authorization": f"Bearer {tokens[member]}"},
                    )
                    self.assertEqual(st, 200, raw)
                    body = json.loads(raw)
                    self.assertEqual(body["accepted"] + body["deduplicated"], len(chunk))

                final_items, final_total = self.fetch_all_events(port, tokens[member], limit=50)
                expected_map = {ev["eventId"]: (ev["trackId"], ev["playedAt"]) for ev in replay_all}
                self.assertEqual(final_total, len(expected_map))
                self.assertEqual(len(final_items), len(expected_map))
                self.assertEqual(
                    {e["eventId"]: (e["trackId"], e["playedAt"]) for e in final_items},
                    expected_map,
                )
