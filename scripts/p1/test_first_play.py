"""V21 从空库经正式 HTTP 入口收录、播放、治理与重启回读。"""

from datetime import datetime, timezone
import json
import subprocess
import unittest
from urllib.parse import urlencode

from test_auth import http_call, parse_set_cookies
from test_bootstrap import EasyMusicProcess
import test_catalog
import test_uploads


class FirstPlayTest(unittest.TestCase):
    # 本用例自己管理进程与凭据，复用扫描、合成音频和 multipart 夹具。
    setUp = test_catalog.CatalogTest.setUp
    call = test_catalog.CatalogTest.call
    catalog = test_catalog.CatalogTest.catalog
    register = test_catalog.CatalogTest.register
    wait = test_catalog.CatalogTest.wait
    require_media = test_catalog.CatalogTest.require_media
    encode = test_catalog.CatalogTest.encode
    tracks = test_catalog.CatalogTest.tracks
    upload = test_uploads.UploadTest.upload
    password = "first-play-private-pass-2026!"

    def test_first_play_and_restart(self):
        self.require_media()
        scanned = self.allowed / "firstplay-scan.flac"
        uploaded = self.root / "firstplay-upload.flac"
        self.encode(scanned, "flac", 520)
        self.encode(uploaded, "flac", 660)
        original = scanned.read_bytes()
        self.env.update(EASYMUSIC_TRANSCODE_ENABLED="true", EASYMUSIC_TRANSCODE_MAX_JOBS="1")
        username = "firstplaymember"
        event_id = "firstplay-private-event"
        audio_qualities = ("original", "aac_64", "aac_128", "aac_256")

        def login(device):
            return self.call("POST", "/v1/auth/login", 200, {
                "username": username, "password": self.password,
                "transport": "bearer", "deviceName": device,
            }, token="")

        def search(title):
            path = "/v1/catalog/search?" + urlencode({"q": title})
            return [item["id"] for item in self.call("GET", path, 200, token=member_token)["items"]]

        def media(quality, status, token, **headers):
            actual, response, body, _ = http_call(
                self.port, "GET", f"/v1/audio/{track}?quality={quality}",
                headers={"Authorization": "Bearer " + token, **headers},
            )
            self.assertEqual(actual, status, (quality, actual))
            self.assertEqual(response["Cache-Control"], "no-store")
            self.assertTrue(response["X-Request-Id"])
            if status >= 400:
                problem = json.loads(body)
                self.assertEqual(problem["requestId"], response["X-Request-Id"])
                self.assertEqual(problem["status"], status)
            return response, body

        with EasyMusicProcess(self.env, stderr=self.log) as server:
            self.port = server.port
            info = self.call("GET", "/v1/info", 200)
            self.assertTrue(info.get("transcode"))
            self.assertFalse(info.get("relay", False))
            status, _, raw, cookies = http_call(self.port, "POST", "/v1/bootstrap/admin", {
                "setupToken": (self.data / "bootstrap.token").read_text().strip(),
                "username": "firstplayowner", "password": self.password, "transport": "cookie",
            }, {"Origin": f"http://127.0.0.1:{self.port}", "Sec-Fetch-Site": "same-origin"})
            self.assertEqual(status, 201)
            admin = json.loads(raw)
            admin_cookies, _ = parse_set_cookies(cookies)
            origin = f"http://127.0.0.1:{self.port}"
            status, _, raw, _ = http_call(self.port, "POST", "/v1/admin/members", {
                "username": username, "password": self.password, "role": "member",
            }, {"Origin": origin, "X-CSRF-Token": admin["csrfToken"]}, cookies=admin_cookies)
            self.assertEqual(status, 201)
            member_id = json.loads(raw)["id"]

            # 按后端提供的正式 bearer 流程建立第二个管理员会话，读取治理结果。
            self.token = self.call("POST", "/v1/auth/login", 200, {
                "username": "firstplayowner", "password": self.password, "transport": "bearer",
            }, token="")["accessToken"]
            scan = self.wait(self.register(self.allowed))
            self.assertEqual(scan["state"], "completed")
            track = self.tracks()[0]["id"]
            upload = self.upload("firstplay-batch", [("upload", uploaded.name, uploaded.read_bytes())])
            upload_item = upload["items"][0]
            self.assertEqual(upload_item["status"], "created")

            phone, tablet = login("Phone"), login("Tablet")
            member_token = phone["accessToken"]
            self.assertEqual(search("firstplay-scan"), [track])
            self.assertEqual(search("firstplay-upload"), [upload_item["trackId"]])
            headers, first = media("original", 206, member_token, Range="bytes=0-511")
            remainder_headers, remainder = media(
                "original", 206, member_token, Range="bytes=512-",
                **{"If-Range": headers["ETag"]},
            )
            self.assertEqual(remainder_headers["Content-Range"], f"bytes 512-{len(original)-1}/{len(original)}")
            self.assertEqual(first + remainder, original)
            for quality in audio_qualities[1:]:
                headers, payload = media(quality, 200, tablet["accessToken"])
                self.assertEqual(headers["X-Quality"], quality)
                subprocess.run([self.ffmpeg, "-v", "error", "-i", "pipe:0", "-f", "null", "-"],
                               input=payload, check=True, timeout=10)
                self.assertEqual(media(quality, 200, member_token)[1], payload)
            self.assertEqual(self.call("GET", "/v1/admin/transcode", 200)["cacheEntryCount"], 3)
            self.call("DELETE", f"/v1/auth/sessions/{tablet['session']['id']}", 204, token=member_token, binary=True)
            for quality in audio_qualities[1:]:
                media(quality, 401, tablet["accessToken"])
                media(quality, 200, member_token)

            event = {"eventId": event_id, "trackId": track,
                     "playedAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")}
            history_path = "/v1/history/events"
            self.assertEqual(self.call("POST", history_path, 200, {"events": [event]}, token=member_token),
                             {"accepted": 1, "deduplicated": 0})
            history = self.call("GET", history_path, 200, token=member_token)
            self.assertEqual([item["eventId"] for item in history["items"]], [event_id])
            self.assertEqual(self.call("GET", history_path, 200)["items"], [])
            self.call("GET", "/v1/admin/audit", 403, token=member_token)
            self.assertNotIn(event_id, json.dumps(self.call("GET", "/v1/admin/audit", 200)))
            self.assertNotIn(event_id, json.dumps(self.call("GET", "/v1/admin/members", 200)))

            self.catalog("POST", f"/tracks/{track}/delist", 200)
            self.assertEqual(search("firstplay-scan"), [])
            for quality in audio_qualities:
                media(quality, 410, member_token)
            self.catalog("POST", f"/tracks/{track}/restore", 200)
            self.assertEqual(search("firstplay-scan"), [track])
            self.assertEqual(media("original", 200, member_token)[1], original)

        with EasyMusicProcess(self.env, stderr=self.log) as restarted:
            self.port = restarted.port
            self.assertEqual(login("After restart")["user"]["id"], member_id)
            self.assertEqual(self.catalog("GET", f"/scans/{scan['id']}", 200), scan)
            self.assertEqual(self.call("GET", "/v1/admin/catalog/uploads/firstplay-batch", 200), upload)
            self.assertEqual(search("firstplay-scan"), [track])
            self.assertEqual(self.call("GET", history_path, 200, token=member_token), history)
            media("aac_128", 401, tablet["accessToken"])

        self.assertEqual(scanned.read_bytes(), original)
        self.log.seek(0)
        logs = self.log.read()
        for marker in (str(self.root), username, self.password, event_id, member_token,
                       tablet["accessToken"], admin["csrfToken"], "firstplay-scan"):
            self.assertNotIn(marker, logs)
        records = [json.loads(line) for line in logs.splitlines()]
        self.assertTrue(any(row.get("status") == 401 for row in records))
        self.assertTrue(any(row.get("status") == 410 for row in records))
