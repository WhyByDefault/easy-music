from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import shutil
import threading
from tempfile import TemporaryDirectory
import unittest
from urllib.parse import urlencode

from service import Service, request


def fixtures():
    return [
        dict(id=1, kind="track", title="星河渡 Live", pinyin="xing he du live"),
        dict(id=2, kind="track", title="星河渡", artists=["南枝", "Echo Blue"],
             album="夜行手记", lyrics="[00:01]风过白塔", pinyin="xing he du"),
        dict(id=3, kind="track", title="星河渡", artists=["木舟"], pinyin="xing he du"),
        dict(id=4, kind="track", title="星河渡", delisted=True),
        dict(id=5, kind="playlist", title="星河渡 私藏", owner="peer"),
        dict(id=6, kind="playlist", title="星河渡 夜航", owner="demo", public=True),
        dict(id=7, kind="track", title="Moonlight"),
        dict(id=8, kind="track", title="风和木舟"),
        dict(id=9, kind="playlist", title="星河渡 收藏", owner="demo"),
    ]


# 允许且必须按序返回的完整 ID 列表，其余 ID 均禁止。
CASES = [
    ("中文同名", "星河渡", [2, 3, 1, 6, 9]),
    ("前缀", "星河", [1, 2, 3, 6, 9]),
    ("混合", "星河渡 live", [1]),
    ("多艺人", "echo blue", [2]),
    ("专辑", "夜行手记", [2]),
    ("歌词", "过白塔", [2]),
    ("拼音", "xinghedu", [1, 2, 3]),
    ("首字母", "xhd", [1, 2, 3]),
    ("多词", "星河 南枝 blue", [2]),
    ("近似", "moonligt", [7]),
    ("空结果", "云边孤岛", []),
]


def search(server, q, member="demo", connection=None, **params):
    path = "search?" + urlencode(dict(q=q, **params))
    return request(server.port, "GET", path, member=member, connection=connection)


class Search(unittest.TestCase):
    def test_recall_visibility_and_update(self):
        with TemporaryDirectory() as root, Service(root, 0, "-store", "new") as server:
            docs = fixtures()
            server.call("PUT", "search/documents", docs)
            for kind, query, expected in CASES:
                result = search(server, query, fuzzy=int(kind == "近似"))
                self.assertEqual(result["total"], len(expected), query)
                self.assertEqual([r["id"] for r in result["items"]], expected, query)
            for member, ids in [("demo", [2, 3, 1, 6, 9]), ("peer", [2, 3, 1, 5, 6])]:
                seen = []
                for offset in range(0, 7, 2):
                    result = search(server, "星河渡", member, limit=2, offset=offset)
                    self.assertEqual(result["total"], len(ids))
                    seen.extend(r["id"] for r in result["items"])
                self.assertEqual(seen, ids)
            request(server.port, "PUT", "search/documents", docs, 401, member="peer")
            server.call("GET", "search?q=abc&limit=0", status=400)
            changed = dict(docs[1], title="云间", pinyin="yun jian", lyrics="芦花轻摇",
                           artists=["星晚"], album="青石巷")
            server.call("PUT", "search/documents", [changed])
            for word in ["南枝", "过白塔", "夜行", "xinghedu", "星河渡", "xhd"]:
                self.assertNotIn(2, [x["id"] for x in search(server, word)["items"]])
            for word in ["星晚", "芦花", "青石巷", "yunjian", "云间", "yj"]:
                self.assertEqual([x["id"] for x in search(server, word)["items"]], [2])

    def test_visibility_changes_and_invalid_batches(self):
        with TemporaryDirectory() as root, Service(root, 0, "-store", "new") as server:
            track = dict(id=1, kind="track", title="紫藤日记")
            playlist = dict(id=2, kind="playlist", title="紫藤日记", owner="demo", public=True)
            server.call("PUT", "search/documents", [track, playlist])
            self.assertEqual(search(server, "紫藤", "peer")["total"], 2)
            hidden = [dict(track, delisted=True), dict(playlist, public=False)]
            server.call("PUT", "search/documents", hidden)
            self.assertEqual(search(server, "紫藤", "peer"), {"total": 0, "items": []})
            self.assertEqual(search(server, "紫藤")["total"], 1)
            server.call("PUT", "search/documents", [track, track], 400)
            server.call("PUT", "search/documents", [track, dict(playlist, owner="")], 400)
            server.call("PUT", "search/documents", [dict(track, delisted=None)], 400)
            self.assertEqual(search(server, "紫藤", "peer")["total"], 0)
            request(server.port, "GET", "search?q=test", status=401, member=None)

    def test_edit_distance(self):
        with TemporaryDirectory() as root, Service(root, 0, "-store", "new") as server:
            server.call("PUT", "search/documents", fixtures())
            for q in ["mooxlight", "moonllight", "monlight"]:
                self.assertEqual([r["id"] for r in search(server, q, fuzzy=1)["items"]], [7])
            self.assertEqual(search(server, "moonliZZt", fuzzy=1)["total"], 0)

    def test_read_snapshot_during_replacement(self):
        with TemporaryDirectory() as root, TemporaryDirectory() as target:
            with Service(root, 0, "-store", "new") as server:
                docs = [dict(id=i, kind="playlist", title="远山", owner="peer")
                        for i in range(1, 501)]
                hidden = [dict(row, delisted=True) for row in docs]
                server.call("PUT", "search/documents", docs)
                barrier = threading.Barrier(2, timeout=5)

                def update():
                    barrier.wait()
                    for batch in [hidden, docs] * 3:
                        server.call("PUT", "search/documents", batch)

                with ThreadPoolExecutor(1) as pool:
                    writer = pool.submit(update)
                    barrier.wait()
                    for _ in range(20):
                        page = search(server, "远山", "peer", offset=490)
                        self.assertIn(page["total"], [0, 500])
                        expected = list(range(491, 501)) if page["total"] else []
                        self.assertEqual([h["id"] for h in page["items"]], expected)
                    writer.result()
                server.call("POST", "snapshot")
                shutil.copyfile(Path(root, "snapshot.db"), Path(target, "p0.db"))
            for directory in [root, target]:
                with Service(directory, 0, "-store", "open") as server:
                    self.assertEqual(search(server, "远山")["total"], 0)
                    self.assertEqual(search(server, "远山", "peer")["total"], 500)
