from contextlib import closing, ExitStack
import http.client
import json
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import tempfile
import threading
import shutil
import sqlite3
import time
import unittest

from service import Service, request
from test_drivers import tracks


def event(i, track=1):
    return {"id": i, "trackId": track, "playedAt": "2026-01-01T00:00:00Z"}


def all_items(server, path, member="demo"):
    items = []
    with closing(http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)) as conn:
        for _ in range(200):
            page = request(server.port, "GET", f"{path}?limit=100&offset={len(items)}",
                           member=member, connection=conn)["items"]
            items.extend(page)
            if len(page) < 100:
                return items
    raise AssertionError("分页超过实验上限")


class History(unittest.TestCase):
    def test_member_replay(self):
        with tempfile.TemporaryDirectory() as root, Service(root, 0, "-store", "new") as server:
            server.call("POST", "tracks", tracks(2))
            batch = [event(1), event(2)]
            with ThreadPoolExecutor(6) as pool:
                results = list(pool.map(lambda _: server.call("POST", "events", batch), range(12)))
            self.assertEqual(results, [{"accepted": 2}] * 12)
            server.call("POST", "events", [event(3), event(2, 2)], 409)
            server.call("POST", "events", [event(3), event(4, 99)], 400)
            server.call("POST", "events", [event(3), event(0)], 400)
            server.call("POST", "events", [event(5), event(5, 2)], 409)
            server.call("POST", "events", [dict(event(3), playedAt="invalid")], 400)
            request(server.port, "DELETE", "tracks/2", status=401, member="peer")
            server.call("DELETE", "tracks/1", status=409)
            self.assertEqual(all_items(server, "events", "peer"), [])
            request(server.port, "POST", "events", [event(1, 2)], member="peer")
            self.assertEqual(all_items(server, "events", "peer"), [event(1, 2)])
            self.assertEqual(all_items(server, "events"), batch)
            request(server.port, "GET", "events", status=401, member=None)
            server.call("POST", "events", [dict(event(3), member="peer")], 400)
            server.call("POST", "snapshot")
            with tempfile.TemporaryDirectory() as target:
                shutil.copyfile(Path(root, "snapshot.db"), Path(target, "p0.db"))
                with Service(target, 0, "-store", "open") as restored:
                    restored.call("POST", "events", batch)
                    self.assertEqual(all_items(restored, "events"), batch)
                    self.assertEqual(all_items(restored, "events", "peer"), [event(1, 2)])

    def test_delete_during_event(self):
        with tempfile.TemporaryDirectory() as root:
            gate = threading.Barrier(2, timeout=5)

            def send(method, path, body=None):
                with closing(http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)) as conn:
                    gate.wait()
                    conn.request(method, "/v1/" + path, body,
                                 {"X-P0-Member": "demo", "Content-Type": "application/json"})
                    response = conn.getresponse()
                    return response.status, json.loads(response.read())

            with Service(root, 0, "-store", "new") as server, ThreadPoolExecutor(2) as pool:
                server.call("POST", "tracks", tracks(1))
                delete = pool.submit(send, "DELETE", "tracks/1")
                write = pool.submit(send, "POST", "events", json.dumps([event(1)]))
                removed, recorded = delete.result(), write.result()
                # 两种合法顺序均须可回读，禁止删除和事件同时成功。
                if removed[0] == 200:
                    self.assertEqual(removed[1], {"deleted": True})
                    self.assertEqual((recorded[0], recorded[1]["code"]), (400, "invalid"))
                    expected = []
                else:
                    self.assertEqual((removed[0], removed[1]["code"]), (409, "conflict"))
                    self.assertEqual(recorded, (200, {"accepted": 1}))
                    expected = [event(1)]
            with Service(root, 0, "-store", "open") as restored:
                self.assertEqual(all_items(restored, "events"), expected)
                self.assertEqual(all_items(restored, "tracks"), tracks(len(expected)))
            with closing(sqlite3.connect(Path(root, "p0.db").as_uri() + "?mode=ro", uri=True)) as db:
                self.assertEqual(db.execute("PRAGMA foreign_key_check").fetchall(), [])

    def test_lost_receipt_after_commit(self):
        # 不读取 POST 响应。用独立读者确认提交已可见后立即中断。
        with tempfile.TemporaryDirectory() as root:
            batch = [event(1), event(2)]
            with Service(root, 0, "-store", "new") as server:
                server.call("POST", "tracks", tracks(1))
                with closing(http.client.HTTPConnection("127.0.0.1", server.port, timeout=5)) as conn:
                    conn.request("POST", "/v1/events", json.dumps(batch).encode(),
                                 {"X-P0-Member": "demo", "Content-Type": "application/json"})
                    deadline = time.monotonic() + 5
                    while not all_items(server, "events"):
                        self.assertLess(time.monotonic(), deadline)
                        time.sleep(0.01)
                    server.process.kill()
                    server.process.wait(5)
            with Service(root, 0, "-store", "open") as restored:
                self.assertEqual(all_items(restored, "events"), batch)
                restored.call("POST", "events", batch)
                self.assertEqual(all_items(restored, "events"), batch)

    def test_crash_replay(self):
        with tempfile.TemporaryDirectory() as root:
            rows = tracks(3200)
            with Service(root, 0, "-store", "new") as server:
                server.call("POST", "tracks", rows[:200])
                self.workload(server, [], 1)
                self.workload(server, rows[200:2200], 101)
                receipts = [event(i) for i in range(1, 201)]
                pending = [event(i) for i in range(201, 301)]
                wal = Path(root, "p0.db-wal").stat().st_size
                self.assertGreater(wal, 0)
                # 两个请求只送完正文，不取回执，在隔离进程上模拟异常停止。
                with closing(http.client.HTTPConnection("127.0.0.1", server.port, timeout=5)) as scan, \
                     closing(http.client.HTTPConnection("127.0.0.1", server.port, timeout=5)) as play:
                    for conn, path, data in [(scan, "tracks", rows[2200:]), (play, "events", pending)]:
                        conn.request("POST", "/v1/" + path, json.dumps(data).encode(),
                                     {"X-P0-Member": "demo", "Content-Type": "application/json"})
                    server.process.kill()
                    server.process.wait(5)
            start = time.monotonic_ns()
            with Service(root, 0, "-store", "open") as restored:
                events = all_items(restored, "events")
                catalog = all_items(restored, "tracks")
                self.assertIn(events, [receipts, receipts + pending])
                self.assertIn(catalog, [rows[:2200], rows])
                integrity = restored.call("GET", "storage")["integrity"]
                self.assertEqual(integrity, "ok")
                elapsed = (time.monotonic_ns() - start) / 1e6
                print(f"wal={wal} ready={restored.start_ms:.3f} recovery={elapsed:.3f}",
                      f"events={len(events)} tracks={len(catalog)} integrity={integrity}")
                if len(catalog) == 2200:
                    restored.call("POST", "tracks", rows[2200:])
                restored.call("POST", "events", pending)
                restored.call("POST", "events", receipts[-10:] + pending[:10])
                self.assertEqual(all_items(restored, "events"), receipts + pending)
                self.assertEqual(all_items(restored, "tracks"), rows)

    def workload(self, server, scan_rows, first):
        barrier = threading.Barrier(3 if scan_rows else 2, timeout=10)
        retries = []
        wal_path = Path(server.directory, "p0.db-wal")
        before = wal_path.stat().st_size
        wait = server.call("GET", "storage")["writerWaitNs"]
        scan_times = []
        completed = {"GET": [], "POST": []}

        def timed(conn, method, path, data=None):
            start = time.monotonic_ns()
            for attempt in range(3):
                try:
                    result = request(server.port, method, path, data, connection=conn)
                    end = time.monotonic_ns()
                    completed[method].append(end)
                    return result, (end - start) / 1e6
                except AssertionError as error:
                    if error.args[0][1] != 503 or attempt == 2:
                        raise
                    retries.append(path)
                    time.sleep(0.01 * (attempt + 1))

        def browse():
            barrier.wait()
            reads = []
            for i in range(100):
                offset = (i % 10) * 20
                page, latency = timed(browse_conn, "GET", f"tracks?limit=20&offset={offset}")
                self.assertEqual([t["id"] for t in page["items"]], list(range(offset+1, offset+21)))
                reads.append(latency)
            return reads

        def play():
            barrier.wait()
            writes = []
            for i in range(first, first+100):
                receipt, latency = timed(play_conn, "POST", "events", [event(i)])
                self.assertEqual(receipt, {"accepted": 1})
                writes.append(latency)
            return writes

        def scan():
            barrier.wait()
            for i in range(0, len(scan_rows), 100):
                receipt = request(server.port, "POST", "tracks", scan_rows[i:i+100], connection=scan_conn)
                self.assertEqual(receipt, {"written": 100})
                scan_times.append(time.monotonic_ns())

        with ExitStack() as stack, ThreadPoolExecutor(3) as pool:
            browse_conn, play_conn, scan_conn = [
                stack.enter_context(closing(http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)))
                for _ in range(3)]
            reader, writer = pool.submit(browse), pool.submit(play)
            if scan_rows:
                pool.submit(scan).result()
            read, write = reader.result(), writer.result()
        if scan_times:
            counts = [sum(scan_times[0] < end < scan_times[-1] for end in times)
                      for times in completed.values()]
            self.assertGreater(min(counts), 0)
            print("overlap", counts)
        queued = server.call("GET", "storage")["writerWaitNs"] - wait
        print(f"waitMs={queued/1e6:.3f} walDelta={wal_path.stat().st_size-before}",
              f"scan={len(scan_rows)} readP95={sorted(read)[94]:.3f}",
              f"writeP95={sorted(write)[94]:.3f} retries={len(retries)}")
