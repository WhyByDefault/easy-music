"""正式成员 HTTP 浏览与检索验收，仅使用可再生合成媒体和隔离数据库。"""

import base64
from contextlib import closing
from hashlib import sha256
import json
import sqlite3
import unittest
from urllib.parse import urlencode

import test_catalog
import test_uploads
from test_auth import http_call


class MemberCatalogTest(unittest.TestCase):
    # 复用同一正式 HTTP 服务和合成媒体配置。
    start = test_catalog.CatalogTest.start
    call = test_catalog.CatalogTest.call
    catalog = test_catalog.CatalogTest.catalog
    register = test_catalog.CatalogTest.register
    scan = test_catalog.CatalogTest.scan
    wait = test_catalog.CatalogTest.wait
    require_media = test_catalog.CatalogTest.require_media
    encode = test_catalog.CatalogTest.encode
    upload = test_uploads.UploadTest.upload

    def setUp(self):
        test_catalog.CatalogTest.setUp(self)
        self.require_media()
        self.source = self.allowed / "readonly-media"
        self.source.mkdir()
        self.folder = self.source / "春季"
        self.folder.mkdir()
        self.server = self.start()
        for name in ("reader", "peer"):
            created = self.call("POST", "/v1/admin/members", 201, {
                "username": name, "password": "isolated-test-password!", "role": "member",
            })
            token = self.call("POST", "/v1/auth/login", 200, {
                "username": name, "password": "isolated-test-password!", "transport": "bearer",
            })["accessToken"]
            setattr(self, name, token)
            setattr(self, name + "_id", created["id"])

    def seed(self, items, extra_files=None):
        for i, (name, title, artist, album, genre, disc, track) in enumerate(items):
            tags = dict(title=title, artist=artist, album=album, album_artist="合辑艺人",
                        genre=genre, disc=disc, track=track)
            args = [arg for k, v in tags.items() if v for arg in ("-metadata", f"{k}={v}")]
            self.encode(self.folder / f"{name}.flac", "flac", frequency=440 + i, extra=args)
        for name, content in (extra_files or {}).items():
            (self.folder / name).write_bytes(content)
        self.job = self.register(self.source)
        self.assertEqual("completed", self.wait(self.job)["state"])

    def member(self, path, status=200, *, token=None, **kwargs):
        return self.call("GET", "/v1/catalog" + path, status,
                         token=self.reader if token is None else token, **kwargs)

    def test_member_page_rechecks_credential_and_hides_delisted_tracks(self):
        self.seed([
            ("one", "同行", "歌手甲;歌手乙", "四季", "民谣", "1", "2"),
            ("two", "同行", "歌手甲", "四季", "民谣", "2", "1"),
        ])
        self.member("/tracks", 401, token="")
        first = self.member("/tracks?limit=1")
        self.assertEqual(2, first["total"])
        cursor = first["nextCursor"]
        path = "/tracks?" + urlencode(dict(limit=1, cursor=cursor))
        self.member(path, 400, token=self.peer)
        self.member(path + "x", 400)
        second = self.member(path)
        self.assertNotIn("nextCursor", second)
        first_id, second_id = first["items"][0]["id"], second["items"][0]["id"]
        self.assertLess(first_id, second_id)
        self.assertEqual("active", self.member(f"/tracks/{second_id}")["status"])
        self.catalog("POST", f"/tracks/{second_id}/delist", 200)
        self.assertEqual("stale_cursor", self.member(path, 400)["code"])
        self.member(f"/tracks/{second_id}", 404)
        self.assertEqual(1, self.member("/tracks")["total"])
        self.call("PATCH", "/v1/admin/members/" + self.reader_id + "/status",
                  204, {"status": "disabled"}, binary=True)
        self.member(path, 401)

    def test_search_reports_projection_wait_timeout_then_recovers(self):
        self.seed([("one", "钟声", "歌手甲", "四季", "民谣", "1", "1")])
        query = "/search?" + urlencode({"q": "钟声"})
        track_id = self.member(query)["items"][0]["id"]
        self.catalog("POST", f"/tracks/{track_id}/delist", 200)
        with closing(sqlite3.connect(self.data / "easymusic.db")) as competing_writer:
            competing_writer.execute("BEGIN IMMEDIATE")
            self.assertEqual("search_timeout", self.member(query, 503)["code"])
        self.assertEqual([], self.member(query)["items"])

    def pages(self, path, size=1):
        items = []
        cursor = None
        total = None
        for _ in range(40):
            separator = "&" if "?" in path else "?"
            query = {"limit": size}
            if cursor:
                query["cursor"] = cursor
            page = self.member(path + separator + urlencode(query))
            total = page.get("total", total)
            items.extend(page["items"])
            cursor = page.get("nextCursor")
            if cursor is None:
                if total is not None:
                    self.assertEqual(total, len(items))
                self.assertEqual(len(items), len({item["id"] for item in items}))
                return items
        self.fail("分页未到达末页")

    def test_browse_classifications_and_unavailable_sources(self):
        secret_cover = base64.b64decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGMQMgkDAAD4AJ3MaiF4AAAAAElFTkSuQmCC"
        )
        self.seed([
            ("duet", "同行", "歌手甲;歌手乙", "四季", "民谣", "1", "2"),
            ("second", "换季", "歌手甲", "四季", "民谣", "2", "1"),
            ("unknown", "未知", "歌手甲", "四季", "民谣", None, None),
            ("rock", "暗号", "乐队乙", "单曲", "摇滚", "1", "1"),
        ], {"rock.png": secret_cover, "rock.lrc": "[00:01.00]私密标记".encode()})
        self.member("/tracks?limit=101", 400)
        self.member("/tracks?limit=2&limit=1", 400)
        all_tracks = self.pages("/tracks")
        self.assertEqual({"同行", "换季", "未知", "暗号"}, {
            t["metadata"]["title"]["value"] for t in all_tracks
        })
        ids = {t["metadata"]["title"]["value"]: t["id"] for t in all_tracks}
        expected = {
            "artists": {"歌手甲": 3, "歌手乙": 1, "乐队乙": 1},
            "albums": {"四季": 3, "单曲": 1},
            "genres": {"民谣": 3, "摇滚": 1},
        }
        for kind, groups in expected.items():
            result = self.pages("/" + kind)
            self.assertEqual(groups, {g["name"]: g["trackCount"] for g in result})
            for group in result:
                self.assertEqual(group, self.member(f"/{kind}/{group['id']}"))
                linked = self.pages("/tracks?" + urlencode({kind[:-1] + "Id": group["id"]}))
                self.assertEqual(group["trackCount"], len(linked))
                if kind == "albums" and group["name"] == "四季":
                    self.assertEqual([ids[name] for name in ("同行", "换季", "未知")], [x["id"] for x in linked])
                if kind == "artists" and group["name"] == "歌手乙":
                    self.assertEqual([ids["同行"]], [x["id"] for x in linked])
        folders = self.pages("/folders")
        self.assertEqual({"", "春季"}, {g["relativePath"] for g in folders})
        root = next(g for g in folders if not g["relativePath"])
        child = self.pages("/folders?parentId=" + root["id"])
        self.assertEqual(1, len(child))
        self.assertEqual(root["id"], child[0]["parentId"])
        self.assertEqual(root["sourceAlias"], child[0]["sourceAlias"])
        self.assertNotIn(str(self.source), json.dumps(folders))
        self.assertNotIn(self.source.name, json.dumps(folders))
        self.assertEqual({t["id"] for t in all_tracks}, {
            t["id"] for t in self.pages("/tracks?folderId=" + child[0]["id"])
        })
        first = self.member("/tracks?limit=1")["nextCursor"]
        self.member("/tracks?" + urlencode(dict(limit=1, cursor=first, folderId=root["id"])), 400)
        self.member("/folders?" + urlencode(dict(limit=1, cursor=first)), 400)

        rock = self.member("/tracks/" + ids["暗号"])
        cover_path = "/covers/" + rock["metadata"]["cover"]["value"]
        self.assertEqual(secret_cover, self.member(cover_path, binary=True))
        self.assertEqual("私密标记", rock["metadata"]["lyrics"]["lines"][0]["text"])
        rock_group = next(g for g in self.pages("/genres") if g["name"] == "摇滚")
        self.source.rename(self.allowed / "temporarily-disconnected")
        self.assertEqual("failed", self.wait(self.scan(self.job["sourceId"], "full"))["state"])
        self.assertEqual("unavailable", self.member("/tracks/" + ids["暗号"])["status"])
        self.assertEqual("unavailable", self.member("/search?" + urlencode({"q": "私密标记"}))["items"][0]["status"])
        (self.allowed / "temporarily-disconnected").rename(self.source)
        self.assertEqual("completed", self.wait(self.scan(self.job["sourceId"], "full"))["state"])
        self.assertEqual("active", self.member("/tracks/" + ids["暗号"])["status"])
        self.catalog("POST", f"/tracks/{ids['暗号']}/delist", 200)
        self.member("/tracks/" + ids["暗号"], 404)
        self.member("/genres/" + rock_group["id"], 404)
        self.member(cover_path, 404)
        self.assertEqual([], self.member("/search?" + urlencode({"q": "私密标记"}))["items"])
        self.assertEqual(1, self.member("/genres")["total"])

    def test_frozen_search_words_and_mutations(self):
        self.seed([
            ("exact", "重庆", "陈晓", "微风", "流行", "1", "1"),
            ("prefix", "重庆音乐", "歌手乙", "小调", "流行", "1", "2"),
            ("unknown", "长大以后", "歌手乙", "小调", "民谣", "1", "3"),
            ("latin", "Moonlight", "歌手乙", "小调", "流行", "1", "4"),
            ("fuzzy", "Moonlighx", "歌手甲", "晨光", "民谣", "1", "1"),
            ("forbidden", "重要时光", "歌手甲", "晨光", "民谣", "1", "2"),
        ], {"exact.lrc": "[00:01.00]银杏原词".encode()})

        # 预期顺序是固定字面清单，未列出的曲目一律视为误命中。
        words = [
            ("重庆", "0", ["重庆", "重庆音乐"]),
            ("chongqing", "0", ["重庆", "重庆音乐"]),
            ("cqyy", "0", ["重庆音乐"]),
            ("zhongqing", "0", []),
            ("zhongyao", "0", ["重要时光"]),
            ("zhangda", "0", ["长大以后"]),
            ("cxd", "0", []),
            ("chenxiao", "0", ["重庆"]),
            ("重庆 陈晓", "0", ["重庆"]),
            ("xiaodiao 重庆", "0", ["重庆音乐"]),
            ("银杏", "0", ["重庆"]),
            ("yinxing", "0", ["重庆"]),
            ("yx", "0", ["重庆"]),
            ("moonlight", "1", ["Moonlight", "Moonlighx"]),
            ("moonligt", "1", ["Moonlight"]),
            ("chongqingyix", "1", ["重庆音乐"]),
            ("不会出现的专有词", "0", []),
        ]
        for word, fuzzy, expected in words:
            with self.subTest(word=word, fuzzy=fuzzy):
                hits = self.pages("/search?" + urlencode(dict(q=word, fuzzy=fuzzy)))
                self.assertEqual(expected, [t["metadata"]["title"]["value"] for t in hits])
        for bad in ("", "星"*101, "a b c d e f g h i"):
            self.member("/search?" + urlencode(dict(q=bad)), 400)
        self.member("/search?" + urlencode(dict(q="短", fuzzy=1)), 400)
        page = self.member("/search?" + urlencode(dict(q="重庆", limit=1)))
        cursor = page["nextCursor"]
        first_id = page["items"][0]["id"]
        self.member("/search?" + urlencode(dict(q="chongqing", cursor=cursor, limit=1)), 400)
        (self.folder / "exact.lrc").write_text("[00:01.00]红枫新词", encoding="utf-8")
        self.assertEqual("completed", self.wait(self.scan(self.job["sourceId"]))["state"])
        self.assertEqual("stale_cursor", self.member("/search?" + urlencode(
            dict(q="重庆", cursor=cursor, limit=1)), 400)["code"])
        self.assertEqual([], self.pages("/search?" + urlencode(dict(q="银杏"))))
        self.assertEqual([first_id], [t["id"] for t in self.pages("/search?" + urlencode(dict(q="红枫")))])
        self.catalog("POST", f"/tracks/{first_id}/delist", 200)
        self.assertEqual([], self.pages("/search?" + urlencode(dict(q="红枫"))))
        self.assertEqual("completed", self.wait(self.scan(self.job["sourceId"], "full"))["state"])
        self.assertEqual([], self.pages("/search?" + urlencode(dict(q="红枫"))))
        self.catalog("POST", f"/tracks/{first_id}/restore", 200)
        self.assertEqual([first_id], [t["id"] for t in self.pages("/search?" + urlencode(dict(q="红枫")))])
        self.catalog("POST", "/search/rebuild", 403, token=self.reader)
        self.catalog("POST", "/search/rebuild", 200)
        self.assertEqual([first_id], [t["id"] for t in self.pages("/search?" + urlencode(dict(q="红枫")))])
        self.log.seek(0)
        logs = self.log.read()
        self.assertNotIn("不会出现的专有词", logs)
        self.assertNotIn("moonligt", logs)
        self.assertNotIn("%E9%87%8D%E5%BA%86", logs)

    def test_upload_search_and_original_share_identity_and_delist_state(self):
        target = self.root / "upload.flac"
        self.encode(target, "flac", extra=["-metadata", "title=上传水星"])
        media = target.read_bytes()
        receipt = self.upload("member-catalog", [("track1", "upload.flac", media)])
        self.assertEqual("created", receipt["items"][0]["status"])
        track = receipt["items"][0]["trackId"]
        self.assertEqual(receipt, self.catalog("GET", "/uploads/member-catalog", 200))
        copies = self.catalog("GET", f"/tracks/{track}/copies", 200)["items"]
        self.assertEqual(["managed-uploads"], [copy["sourceId"] for copy in copies])
        root = self.member("/folders")["items"][0]
        self.assertEqual("uploads", root["sourceAlias"])
        self.assertEqual("", root["relativePath"])
        self.assertEqual([track], [t["id"] for t in self.pages("/tracks?folderId=" + root["id"])])
        query = "/search?" + urlencode({"q": "shangchuanshuixing"})
        self.assertEqual([track], [t["id"] for t in self.pages(query)])
        self.assertEqual("active", self.member(f"/tracks/{track}")["status"])

        def audio():
            return http_call(self.port, "GET", f"/v1/audio/{track}", headers={
                "Authorization": f"Bearer {self.reader}", "Range": "bytes=4-19",
            })

        code, headers, raw, _ = audio()
        self.assertEqual(206, code)
        self.assertEqual(f"bytes 4-19/{len(media)}", headers["Content-Range"])
        self.assertEqual(f'"{sha256(media).hexdigest()}"', headers["ETag"])
        self.assertEqual(media[4:20], raw)

        def assert_delisted():
            self.assertEqual("manual", self.catalog("GET", f"/tracks/{track}/availability", 200)["status"])
            self.assertEqual(receipt, self.catalog("GET", "/uploads/member-catalog", 200))
            self.member(f"/tracks/{track}", 404)
            self.assertEqual([], self.pages(query))
            self.assertEqual([], self.pages("/folders"))
            code, _, raw, _ = audio()
            self.assertEqual(410, code)
            self.assertEqual("track_delisted", json.loads(raw)["code"])

        self.catalog("POST", f"/tracks/{track}/delist", 200)
        assert_delisted()
        self.server.process.terminate()
        self.assertEqual(0, self.server.process.wait(10))
        self.start()
        assert_delisted()


if __name__ == "__main__":
    unittest.main()
