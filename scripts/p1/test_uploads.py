"""P1-07 正式服务上传验收，使用隔离库及合成媒体。"""

import hashlib
import http.client
import json
import os
import shlex
import socket
import sqlite3
import time
import unittest
from unittest.mock import patch

import test_catalog
from test_auth import http_call, parse_set_cookies


UPLOAD = "/v1/admin/catalog/uploads"
BOUNDARY = "v10-isolated-test-boundary"
CONTENT_TYPE = "multipart/form-data; boundary=" + BOUNDARY


def form_parts(files):
    parts = [
        f'--{BOUNDARY}\r\nContent-Disposition: form-data; name="itemIds"\r\n\r\n'
        f'{",".join(item for item, _, _ in files)}\r\n'.encode(),
    ]
    for _, name, data in files:
        parts.extend([
            f'--{BOUNDARY}\r\nContent-Disposition: form-data; name="files"; filename="{name}"\r\n'
            'Content-Type: application/octet-stream\r\n\r\n'.encode(),
            data, b"\r\n",
        ])
    return [*parts, f"--{BOUNDARY}--\r\n".encode()]


class UploadTest(unittest.TestCase):
    setUp = test_catalog.CatalogTest.setUp
    start = test_catalog.CatalogTest.start
    call = test_catalog.CatalogTest.call
    catalog = test_catalog.CatalogTest.catalog
    register = test_catalog.CatalogTest.register
    wait = test_catalog.CatalogTest.wait
    require_media = test_catalog.CatalogTest.require_media
    encode = test_catalog.CatalogTest.encode
    tracks = test_catalog.CatalogTest.tracks

    def upload(self, batch, files, expected=200, *, headers=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=35)
        self.addCleanup(connection.close)
        if headers is None:
            headers = {"Authorization": "Bearer " + self.token}
        body = form_parts(files)
        connection.request("POST", f"{UPLOAD}/{batch}", iter(body), {
            "Content-Type": CONTENT_TYPE,
            "Content-Length": str(sum(map(len, body))),
            **headers,
        })
        response = connection.getresponse()
        raw = response.read()
        self.assertEqual(response.status, expected, raw)
        self.assertEqual(response.getheader("Cache-Control"), "no-store")
        self.assertNotIn(str(self.root).encode(), raw)
        result = json.loads(raw)
        if expected >= 400:
            self.assertEqual(result["requestId"], response.getheader("X-Request-Id"))
        return result

    def test_mixed_batch_and_authorization(self):
        self.require_media()
        new = self.root / "new.flac"
        self.encode(new, "flac", 570)
        original = self.allowed / "original.flac"
        self.encode(original, "flac")
        before = hashlib.sha256(original.read_bytes()).hexdigest()
        self.start()
        scan = self.wait(self.register(self.allowed))
        self.assertEqual(scan["state"], "completed", scan)
        original_track = self.tracks()[0]["id"]
        self.catalog("POST", f"/tracks/{original_track}/delist", 200)
        files = [
            ("new", "new.flac", new.read_bytes()),
            ("existing", "existing.flac", original.read_bytes()),
            ("fake", "fake.mp3", new.read_bytes()),
            ("huge", "huge.flac", bytes((16 << 20) + 1)),
            ("escape", "../escape.flac", new.read_bytes()),
            ("unsupported", "name.wav", b""),
        ]
        self.upload("mixed", files[:1], 401, headers={})
        self.call("POST", "/v1/admin/members", 201, {
            "username": "member", "password": "isolated-test-password!", "role": "member",
        })
        member = self.call("POST", "/v1/auth/login", 200, {
            "username": "member", "password": "isolated-test-password!", "transport": "bearer",
        })["accessToken"]
        self.upload("mixed", files[:1], 403, headers={"Authorization": "Bearer " + member})
        self.call("GET", f"{UPLOAD}/mixed", 403, token=member)
        self.call("GET", f"{UPLOAD}/mixed", 404)
        batch = self.upload("mixed", files)
        self.assertEqual(batch["batchId"], "mixed")
        items = batch["items"]
        new_track = items[0]["trackId"]
        self.assertEqual(items, [
            {"itemId": "new", "status": "created", "trackId": new_track},
            {"itemId": "existing", "status": "duplicate", "trackId": original_track},
            {"itemId": "fake", "status": "failed", "code": "invalid_audio"},
            {"itemId": "huge", "status": "failed", "code": "item_too_large"},
            {"itemId": "escape", "status": "failed", "code": "invalid_filename"},
            {"itemId": "unsupported", "status": "failed", "code": "unsupported_format"},
        ])
        self.assertEqual(self.call("GET", f"{UPLOAD}/mixed", 200), batch)
        self.assertEqual(self.upload("mixed", [("new", "change.flac", b"discard")]), batch)
        availability = self.catalog("GET", f"/tracks/{original_track}/availability", 200)
        self.assertEqual((availability["status"], availability["copies"]), ("manual", 2))
        copies = self.catalog("GET", f"/tracks/{new_track}/copies", 200)["items"]
        self.assertEqual([item["sourceId"] for item in copies], ["managed-uploads"])
        self.assertEqual([s["id"] for s in self.catalog("GET", "/sources", 200)["items"]], [scan["sourceId"]])
        self.catalog("POST", "/sources/managed-uploads/scans", 400, {"mode": "full"})
        self.catalog("POST", "/sources", 400, {"path": str(self.data / "uploads")})
        self.assertEqual(hashlib.sha256(original.read_bytes()).hexdigest(), before)
        self.assertEqual(set(self.allowed.iterdir()), {original})
        managed = list((self.data / "uploads").iterdir())
        self.assertCountEqual([f.read_bytes() for f in managed], [original.read_bytes(), new.read_bytes()])
        self.assertEqual(self.catalog("POST", f"/tracks/{new_track}/delist", 200)["status"], "manual")
        self.assertEqual(self.catalog("POST", f"/tracks/{new_track}/restore", 200)["status"], "active")

    def test_unavailable_managed_copy_does_not_interrupt_batch(self):
        self.require_media()
        original = self.root / "stored.flac"
        new = self.root / "new.flac"
        self.encode(original, "flac", 440)
        self.encode(new, "flac", 570)
        self.start()
        original_bytes, new_bytes = original.read_bytes(), new.read_bytes()
        original_item = ("known", "stored.flac", original_bytes)
        receipt = self.upload("stored", [original_item])
        track_id = receipt["items"][0]["trackId"]
        managed = self.data / "uploads"
        stored, = managed.iterdir()
        saved = self.root / "saved.flac"
        stored.rename(saved)

        batch = self.upload("mixed-copy", [original_item, ("new", "new.flac", new_bytes)])
        failed, created = batch["items"]
        self.assertEqual(failed, {"itemId": "known", "status": "failed", "code": "item_unavailable"})
        self.assertEqual(created["status"], "created")
        self.assertNotEqual(created["trackId"], track_id)
        self.assertEqual(self.call("GET", f"{UPLOAD}/mixed-copy", 200), batch)
        self.assertEqual([p.read_bytes() for p in managed.iterdir()], [new_bytes])
        self.assertEqual(saved.read_bytes(), original_bytes)

        damaged = b"\x00" + original_bytes[1:]
        stored.write_bytes(damaged)
        self.assertEqual(self.upload("mixed-copy", [original_item]), batch)
        self.assertEqual(stored.read_bytes(), damaged)
        saved.replace(stored)
        result = self.upload("mixed-copy", [original_item])
        self.assertEqual(result["items"], [
            {"itemId": "known", "status": "duplicate", "trackId": track_id}, created,
        ])
        self.assertEqual(self.call("GET", f"{UPLOAD}/mixed-copy", 200), result)
        self.assertEqual(self.call("GET", f"{UPLOAD}/stored", 200), receipt)
        self.assertCountEqual([p.read_bytes() for p in managed.iterdir()], [original_bytes, new_bytes])
        copies = self.catalog("GET", f"/tracks/{track_id}/copies", 200)["items"]
        self.assertEqual([copy["sourceId"] for copy in copies], ["managed-uploads"])

    def raw_upload(self, batch, body, *, omit_last=False):
        """发送 HTTP 上传但保留响应待读，用于精确控制暂存进度或丢回执。"""
        conn = self.enterContext(socket.create_connection(("127.0.0.1", self.port), timeout=5))
        conn.sendall((
            f"POST {UPLOAD}/{batch} HTTP/1.1\r\nHost: 127.0.0.1:{self.port}\r\n"
            f"Authorization: Bearer {self.token}\r\nContent-Type: {CONTENT_TYPE}\r\n"
            f"Content-Length: {sum(map(len, body))}\r\n\r\n"
        ).encode())
        for part in (body[:-2] if omit_last else body):
            conn.sendall(part)
        return conn

    def wait_for(self, check, label):
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            value = check()
            if value:
                return value
            time.sleep(0.01)
        self.fail(label)

    def test_batch_limits_multipart_shape_and_cookie_csrf(self):
        self.start()
        files = [("x", "fake.wav", b"")]
        self.assertEqual(self.upload("limit", [(str(i), "f.wav", b"") for i in range(9)], 413)["code"],
                         "upload_batch_limit")
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        self.addCleanup(conn.close)
        conn.request("POST", f"{UPLOAD}/limit", headers={
            "Authorization": f"Bearer {self.token}", "Content-Type": CONTENT_TYPE,
            "Content-Length": str((64 << 20) + 1),
        })
        response = conn.getresponse()
        self.assertEqual(response.status, 413)
        self.assertEqual(json.loads(response.read())["code"], "upload_batch_limit")
        self.call("GET", f"{UPLOAD}/limit", 404)
        # 无 Content-Length 的请求仍必须遵守总正文预算。支持的后缀迫使服务先实际写入暂存。
        block = bytes(16 << 20)
        chunks = form_parts([(str(i), "large.flac", block) for i in range(4)])
        chunked = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        self.addCleanup(chunked.close)
        try:
            chunked.request("POST", f"{UPLOAD}/chunked", iter(chunks), {
                "Authorization": f"Bearer {self.token}", "Content-Type": CONTENT_TYPE,
            }, encode_chunked=True)
        except BrokenPipeError:
            # 服务读到正文上限即可关闭连接，此时 413 响应已经可读。
            pass
        response = chunked.getresponse()
        self.assertEqual(response.status, 413)
        self.assertEqual(json.loads(response.read())["code"], "upload_batch_limit")

        def interrupted():
            items = self.call("GET", f"{UPLOAD}/chunked", 200)["items"]
            return items if all(item["status"] == "failed" for item in items) else None

        self.wait_for(interrupted, "超限请求的暂存未回收")
        self.assertEqual(list((self.data / "uploads").iterdir()), [])
        self.assertEqual(self.upload("invalid", [*files, *files], 400)["code"], "invalid_upload_request")
        self.call("GET", f"{UPLOAD}/invalid", 404)

        status, _, raw, cookies = http_call(self.port, "POST", "/v1/auth/login", body={
            "username": "owner", "password": "isolated-test-password!", "transport": "cookie",
        })
        self.assertEqual(status, 200, raw)
        cookie_vals, _ = parse_set_cookies(cookies)
        csrf = json.loads(raw)["csrfToken"]
        same_origin = f"http://127.0.0.1:{self.port}"
        cookie = {"Cookie": f"em_session={cookie_vals['em_session']}"}
        for headers in (cookie, dict(cookie, Origin=same_origin),
                        {**cookie, "Origin": "https://invalid.test", "X-CSRF-Token": csrf}):
            self.assertEqual(self.upload("cookie", files, 403, headers=headers)["code"], "csrf_rejected")
        self.call("GET", f"{UPLOAD}/cookie", 404)
        batch = self.upload("cookie", files, headers={**cookie, "Origin": same_origin, "X-CSRF-Token": csrf})
        self.assertEqual(batch["items"], [{"itemId": "x", "status": "failed", "code": "unsupported_format"}])
        self.assertEqual(self.upload("cookie", [("new-id", "f.wav", b"")], 409)["code"], "upload_conflict")
        self.assertEqual(self.tracks(), [])
        self.assertEqual(list((self.data / "uploads").iterdir()), [])

    def test_staging_kill_and_failed_item_retry(self):
        self.require_media()
        fixture = self.root / "partial.flac"
        self.encode(fixture, "flac", 480)
        media = fixture.read_bytes()
        self.assertGreater(len(media), 4096)
        server = self.start()
        batch_path = f"{UPLOAD}/staging"
        body = form_parts([("torn", fixture.name, media)])
        conn = self.raw_upload("staging", body, omit_last=True)
        managed = self.data / "uploads"
        self.wait_for(lambda: any(p.stat().st_size > 0 for p in managed.glob("*.part")), "未观察到已写入的暂存文件")
        self.assertEqual(self.call("GET", batch_path, 200)["items"], [{"itemId": "torn", "status": "pending"}])
        self.assertEqual(self.upload("concurrent", [("other", "fake.wav", b"")], 409)["code"], "upload_conflict")
        self.assertEqual(self.tracks(), [])
        server.process.kill()
        server.process.wait(5)
        conn.close()

        self.start()
        self.assertEqual(self.call("GET", batch_path, 200)["items"], [
            {"itemId": "torn", "status": "failed", "code": "interrupted"},
        ])
        self.assertEqual(list(managed.iterdir()), [])
        receipt = self.upload("staging", [("torn", fixture.name, media)])
        self.assertEqual(receipt["items"][0]["status"], "created")
        self.assertEqual(self.tracks()[0]["id"], receipt["items"][0]["trackId"])
        self.assertEqual([p.read_bytes() for p in managed.iterdir()], [media])

    def test_kill_after_file_publication_and_lost_receipt(self):
        self.require_media()
        files = [self.root / "kept.flac", self.root / "retried.flac"]
        self.encode(files[0], "flac", 380)
        self.encode(files[1], "flac", 780)
        kept, retried = [p.read_bytes() for p in files]
        arm, ready, proceed, leak = [self.root / n for n in ("arm", "ready", "proceed", "leak")]
        wrapper = self.root / "ffprobe-wrapper"
        wrapper.write_text(
            "#!/bin/sh\n"
            f'if [ "${{UPLOAD_PROBE_SECRET+set}}" = set ]; then touch {shlex.quote(str(leak))}; exit 1; fi\n'
            f"if [ -e {shlex.quote(str(arm))} ]; then\n"
            f"  touch {shlex.quote(str(ready))}\n"
            f"  while [ ! -e {shlex.quote(str(proceed))} ]; do sleep 0.01; done\n"
            "fi\n"
            f'exec {shlex.quote(self.ffprobe)} "$@"\n'
        )
        wrapper.chmod(0o700)
        self.env["EASYMUSIC_FFPROBE_PATH"] = str(wrapper)
        self.enterContext(patch.dict(os.environ, {"UPLOAD_PROBE_SECRET": "synthetic-private-test-value"}))
        server = self.start()
        batch_path = f"{UPLOAD}/publish"
        conn = self.raw_upload("publish", form_parts([
            ("kept", "kept.flac", kept), ("retriable", "bad.flac", b"not audio"),
        ]))

        def completed():
            status, _, raw, _ = http_call(self.port, "GET", batch_path, headers={"Authorization": "Bearer " + self.token})
            if status == 200:
                items = json.loads(raw)["items"]
                if all(item["status"] != "pending" for item in items):
                    return items
            else:
                self.assertEqual(status, 404, raw)
            return None

        first = self.wait_for(completed, "丢回执前未在曲库读到批次结算")
        conn.close()
        self.assertEqual([i["status"] for i in first], ["created", "failed"])
        self.assertFalse(leak.exists())
        managed = self.data / "uploads"
        kept_path, = managed.iterdir()
        self.assertEqual(kept_path.read_bytes(), kept)

        arm.touch()
        timed_out = self.upload("timeout", [("slow", "slow.flac", retried)])
        self.assertEqual(timed_out["items"], [{"itemId": "slow", "status": "failed", "code": "processing_timeout"}])
        self.assertEqual(list(managed.iterdir()), [kept_path])
        ready.unlink()

        conn = self.raw_upload("publish", form_parts([("retriable", "retried.flac", retried)]))
        self.wait_for(ready.exists, "媒体进程未到达隔离故障注入点")
        # SQLite 写锁来自一次性库，强杀窗口位于受管文件发布后、曲库和回执事务提交前。
        db = sqlite3.connect(self.data / "easymusic.db", timeout=2)
        try:
            db.execute("BEGIN IMMEDIATE")
            proceed.touch()
            self.wait_for(lambda: len(list(managed.glob("*.flac"))) == 2, "临界区内未观察到已发布文件")
            self.assertEqual(len(self.tracks()), 1)
            before_kill = self.call("GET", batch_path, 200)["items"]
            self.assertEqual(before_kill, [first[0], {"itemId": "retriable", "status": "pending"}])
            server.process.kill()
            server.process.wait(5)
        finally:
            db.rollback()
            db.close()
            conn.close()

        self.start()
        recovered = self.call("GET", batch_path, 200)["items"]
        self.assertEqual(recovered, [first[0], {"itemId": "retriable", "status": "failed", "code": "interrupted"}])
        self.assertEqual(list(managed.iterdir()), [kept_path])
        self.assertEqual(self.tracks()[0]["id"], first[0]["trackId"])

        result = self.upload("publish", [("retriable", "retried.flac", retried)])
        self.assertEqual([item["status"] for item in result["items"]], ["created", "created"])
        self.assertEqual(result["items"][0], first[0])
        self.assertEqual(self.call("GET", batch_path, 200), result)
        self.assertEqual(self.upload("again", [("different", "renamed.flac", retried)])["items"], [
            {"itemId": "different", "status": "duplicate", "trackId": result["items"][1]["trackId"]},
        ])
        self.assertCountEqual([p.read_bytes() for p in managed.iterdir()], [kept, retried])
        self.assertCountEqual([track["id"] for track in self.tracks()], [item["trackId"] for item in result["items"]])
        self.assertFalse(leak.exists())
        self.log.seek(0)
        logs = self.log.read()
        for private in ("synthetic-private-test-value", self.token, str(self.root), "kept.flac", "retried.flac"):
            self.assertNotIn(private, logs)

    def test_upload_directory_is_isolated_from_config_and_source_links(self):
        from test_bootstrap import BINARY, clean_env
        import subprocess

        managed = self.data / "uploads"
        managed.mkdir()
        for extra in (
            {"EASYMUSIC_CACHE_DIR": str(managed)},
            {"EASYMUSIC_TEMP_DIR": str(managed)},
            {"EASYMUSIC_BACKUP_DIR": str(managed)},
            {"EASYMUSIC_DB_PATH": str(managed / "nested.db")},
        ):
            attempted = subprocess.run([str(BINARY)], env=clean_env({**self.env, **extra}),
                                       capture_output=True, text=True, timeout=5)
            self.assertEqual(attempted.returncode, 1)
            self.assertIn('"code":"path_overlap"', attempted.stderr)
            self.assertNotIn(str(self.root), attempted.stderr)
            self.assertFalse((self.data / "easymusic.db").exists())
            self.assertEqual(list(managed.iterdir()), [])
        managed.rmdir()
        managed.symlink_to(self.allowed, target_is_directory=True)
        self.start()
        coded = self.upload("symlink", [("first", "first.flac", b"private")], 503)
        self.assertEqual(coded["code"], "upload_unavailable")
        self.assertEqual(list(self.allowed.iterdir()), [])
        self.call("GET", f"{UPLOAD}/symlink", 404)

    def test_each_supported_encoding_uses_scanner_metadata(self):
        self.require_media()
        files = []
        for filename, codec in (("one.flac", "flac"), ("two.m4a", "alac"), ("three.mp3", "libmp3lame"), ("four.aac", "aac")):
            fixture = self.root / filename
            self.encode(fixture, codec)
            files.append((codec, filename, fixture.read_bytes()))
        self.start()
        items = self.upload("encodings", files)["items"]
        self.assertEqual([item["status"] for item in items], ["created"] * 4)
        self.assertEqual(len({item["trackId"] for item in items}), 4)
        self.assertEqual({track["metadata"]["title"]["value"] for track in self.tracks()}, {"one", "two", "three", "four"})
        self.assertCountEqual([p.read_bytes() for p in (self.data / "uploads").iterdir()], [f[2] for f in files])
