"""在正式服务和隔离合成 FLAC 上实测 V11、V12，保留每个 HTTP 样本。"""

from concurrent.futures import ThreadPoolExecutor
import http.client
from contextlib import closing
from itertools import repeat
import json
import math
import os
import socket
import sqlite3
import sys
import time
import unittest
from urllib.parse import urlencode

from test_member_catalog import MemberCatalogTest


class Benchmark(MemberCatalogTest):
    def test_benchmark(self):
        count = 520
        sample_count = 100
        limit = 20

        def prepare(i):
            tags = ["-metadata", f"title=冬夜 Winter {i:04d}", "-metadata", "artist=合成歌手"]
            self.encode(self.folder / f"{i:04d}.flac", "flac", frequency=440 + i, extra=tags)

        with ThreadPoolExecutor(max_workers=2) as workers:
            list(workers.map(prepare, range(count)))
        job = self.register(self.source)
        for _ in range(6000):
            result = self.catalog("GET", f"/scans/{job['id']}", 200)
            if result["state"] == "completed":
                break
            self.assertNotIn(result["state"], ("failed", "canceled"), result)
            time.sleep(0.025)
        else:
            self.fail("合成 520 曲扫描超时")

        tracks = self.pages("/tracks", size=100)
        self.assertEqual(count, len(tracks))
        names = [x["metadata"]["title"]["value"] for x in tracks]
        self.assertEqual([f"冬夜 Winter {i:04d}" for i in range(count)], names)
        browse = [t["id"] for t in tracks]
        search = sorted(browse)

        with closing(http.client.HTTPConnection("127.0.0.1", self.port, timeout=15)) as conn:
            def read(path, expected=200):
                start = time.perf_counter_ns()
                conn.request("GET", path, headers={"Authorization": "Bearer " + self.reader})
                resp = conn.getresponse()
                data = json.loads(resp.read())
                elapsed = (time.perf_counter_ns()-start)/1_000_000
                if expected is not None:
                    self.assertEqual(expected, resp.status, data)
                return data, elapsed, resp.status

            for kind, expected_ids, query, target in (
                ("browse", browse, {}, 100), ("search", search, {"q": "冬夜"}, 300),
            ):
                path = "/v1/catalog/" + ("tracks" if kind == "browse" else "search")
                args = {"limit": limit, **query}
                for pos in range(0, count, limit):
                    url = path + "?" + urlencode(args)
                    page, _, _ = read(url)
                    expected = expected_ids[pos:pos+limit]
                    self.assertEqual(expected, [t["id"] for t in page["items"]])
                    if pos in (0, count//2, count-limit):
                        samples = []
                        for run in range(10+sample_count):
                            sample, ms, _ = read(url)
                            self.assertEqual(expected, [t["id"] for t in sample["items"]])
                            if run >= 10:
                                samples.append(ms)
                        p95 = sorted(samples)[math.ceil(len(samples)*0.95)-1]
                        report(dict(kind=kind, position=pos, tracks=count, requests=len(samples),
                                    errors=0, p95Ms=round(p95, 3), samplesMs=[round(x, 3) for x in samples]))
                        self.assertLessEqual(p95, target)
                    if pos < count-limit:
                        args["cursor"] = page["nextCursor"]
                    else:
                        self.assertNotIn("nextCursor", page)

            fuzzy = "/v1/catalog/search?" + urlencode({"q": "wintermystery", "fuzzy": "1"})
            fuzzy_samples = []
            for _ in repeat(None, sample_count):
                data, ms, _ = read(fuzzy)
                self.assertEqual({"items": [], "truncated": True}, data)
                fuzzy_samples.append(ms)
            report(dict(kind="fuzzy_truncated", queries=sample_count, matched=0,
                        eligible=count, maxCandidates=512, truncated=sample_count,
                        samplesMs=[round(x, 3) for x in fuzzy_samples]))
            self.assertEqual(200, read("/v1/catalog/search?q=winter")[2])

        # 在真实请求仍未返回时断开连接，再验证服务可在同一数据目录工作。
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as io:
            io.sendall((
                "POST /v1/admin/catalog/search/rebuild HTTP/1.1\r\nHost: localhost\r\n"
                f"Authorization: Bearer {self.token}\r\nContent-Length: 0\r\n\r\n"
            ).encode())
            io.settimeout(0.015)
            with self.assertRaises(TimeoutError):
                io.recv(1)
        self.assertEqual(search, [t["id"] for t in self.pages("/search?q=winter", size=100)])
        report(dict(kind="canceled_rebuild", recovered=len(search), guard="15ms_no_response"))

        # 让隔离库在完成首批后拒绝其中一个投影写入。用公开 HTTP
        # 观察失败和重启恢复，始终以独立收集的曲目清单为预期。
        db = self.data / "easymusic.db"
        threshold = search[400]
        with closing(sqlite3.connect(db, timeout=10)) as fault:
            fault.execute(
                "CREATE TRIGGER injected_rebuild_failure BEFORE INSERT ON member_catalog_tracks "
                f"WHEN NEW.id='{threshold}' BEGIN SELECT RAISE(ABORT,'isolated-fault'); END"
            )
            fault.commit()
            self.catalog("POST", "/search/rebuild", 503)
            fault.execute("DROP TRIGGER injected_rebuild_failure")
            fault.commit()
        hidden = search[-1]
        self.catalog("POST", f"/tracks/{hidden}/delist", 200)
        self.server.process.kill()
        self.server.process.wait(timeout=10)
        self.server = self.start()
        self.assertEqual(search[:-1], [t["id"] for t in self.pages("/search?q=winter", size=100)])
        self.member("/tracks/" + hidden, 404)
        report(dict(kind="interrupted_rebuild", recovered=len(search)-1, hidden=1, trigger=503))

        # 让查询执行真正的模糊候选核验，以重复歌词探测硬时限。
        # 较快的 CPU 可能在时限内结束，仍单独记录实际状态和耗时。
        lyric_tracks = int(os.getenv("EASYMUSIC_BENCH_LYRIC_TRACKS", "96"))
        self.assertGreaterEqual(lyric_tracks, 1)
        self.assertLessEqual(lyric_tracks, count)
        for index in range(lyric_tracks):
            (self.folder / f"{index:04d}.lrc").write_text(
                "[00:01.00]" + "surge " * 9900, encoding="utf-8"
            )
        self.assertEqual("completed", self.wait(self.scan(job["sourceId"]))["state"])
        self.member("/tracks?limit=1")
        with closing(http.client.HTTPConnection("127.0.0.1", self.port, timeout=15)) as conn:
            data, ms, status = read("/v1/catalog/search?" + urlencode({"q": "surgemoonx", "fuzzy": "1"}), None)
            if status == 503:
                self.assertEqual("search_timeout", data["code"])
            else:
                self.assertEqual(200, status, data)
                self.assertEqual([], data["items"])
            self.assertEqual(200, read("/v1/catalog/search?q=winter")[2])
        report(dict(kind="timeout_probe", status=status, ms=round(ms, 3), limitMs=250, lyricTracks=lyric_tracks))
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as io:
            io.sendall((
                "GET /v1/catalog/search?q=surgemoonx&fuzzy=1 HTTP/1.1\r\nHost: localhost\r\n"
                f"Authorization: Bearer {self.reader}\r\n\r\n"
            ).encode())
            io.settimeout(0.015)
            with self.assertRaises(TimeoutError):
                io.recv(1)
        self.assertEqual(search[:-1], [t["id"] for t in self.pages("/search?q=winter", size=100)])
        report(dict(kind="canceled_search", recovered=len(search)-1, guard="15ms_no_response"))


records = []


def report(value):
    records.append(value)
    print(json.dumps(value, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    rounds = int(os.getenv("EASYMUSIC_BENCH_ROUNDS", "3"))
    probe = rounds == 1 and int(os.getenv("EASYMUSIC_BENCH_LYRIC_TRACKS", "96")) > 96
    if rounds != 3 and not probe:
        raise SystemExit("常规验收须执行三轮，额外长歌词探针可单独执行一轮")
    for round_number in range(1, rounds+1):
        records.clear()
        report({"round": round_number})
        result = unittest.TextTestRunner(stream=sys.stderr).run(Benchmark("test_benchmark"))
        if not result.wasSuccessful() or result.skipped:
            raise SystemExit(1)
        measured = [(r["kind"], r["position"]) for r in records
                    if r.get("kind") in ("browse", "search") and len(r.get("samplesMs", [])) == 100]
        expected = [(kind, position) for kind in ("browse", "search") for position in (0, 260, 500)]
        if measured != expected:
            raise SystemExit(f"第 {round_number} 轮首、中、末页采样不完整")
