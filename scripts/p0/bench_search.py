"""固定查询的端到端对照。计时包括 HTTP、结果读取与 JSON 解析。"""
from contextlib import closing
from hashlib import sha256
import http.client
import json
from pathlib import Path
import tempfile
import time

from service import Service
from test_drivers import tracks
from test_search import CASES, fixtures, search


# 查询词、两半短语并集大小、过滤后总数、首页有序 ID。
FUZZY = [
    ("moonligt", 1, 1, [7]),
    ("冬夜不存在", 99991, 0, []),
    ("song", 99994, 99991, list(range(10, 30))),
]


def fuzzy_load(server, conn, word, candidates, total, ids):
    # 在固定索引上通过普通检索的总数测量并集，排除探测请求的耗时。
    mid = len(word) // 2
    left, right = word[:mid], word[mid:]

    def count(term):
        return search(server, term, limit=1, connection=conn)["total"]

    actual = count(left) + count(right) - count(left + " " + right)
    if actual != candidates:
        raise AssertionError((word, actual, candidates))
    elapsed = []
    errors = 0
    for i in range(110):
        start = time.monotonic_ns()
        try:
            result = search(server, word, fuzzy=1, limit=20, connection=conn)
            ms = (time.monotonic_ns() - start) / 1e6
            if result["total"] != total or [x["id"] for x in result["items"]] != ids:
                raise AssertionError("近似检索总数或排序错误")
        except (OSError, http.client.HTTPException, AssertionError, ValueError):
            if i < 10:
                raise
            conn.close()
            errors += 1
            continue
        if i >= 10:
            elapsed.append(ms)
    print(json.dumps(dict(fuzzy=word, candidates=actual, total=total, ordered=len(elapsed),
                          n=100, errors=errors, p95=None if errors else sorted(elapsed)[94]),
                     ensure_ascii=False))
    return errors


def usage(root):
    return sum(p.stat().st_size for p in Path(root).glob("p0.db*"))


def run():
    docs = fixtures()
    for row in tracks(100000)[len(docs):]:
        i = row["id"]
        docs.append(dict(row, kind="track", album=f"季节{i % 200}", artists=[f"北岸{i % 64}", "川流"],
                         lyrics=f"[00:02]橙色的山谷{i}", pinyin="dong ye"))
    digest = sha256(json.dumps(docs, ensure_ascii=False).encode()).hexdigest()
    with tempfile.TemporaryDirectory() as root, Service(root, 0, "-store", "new") as server:
        before = usage(root)
        start = time.monotonic()
        for offset in range(0, len(docs), 1000):
            result = server.call("PUT", "search/documents", docs[offset:offset+1000])
            if result != {"written": 1000}:
                raise AssertionError(result)
        full = time.monotonic() - start
        indexed = usage(root)
        for offset in (0, 50000, 99980):
            page = search(server, "冬夜", limit=20, offset=offset)
            ids = [item["id"] for item in page["items"]]
            if page["total"] != 99991 or ids != list(range(offset+10, min(offset+30, 100001))):
                raise AssertionError("背景条目分页不符")
        print(json.dumps(dict(sha256=digest, rows=len(docs), seconds=full, bytes=indexed-before)))
        failures = 0
        with closing(http.client.HTTPConnection("127.0.0.1", server.port, timeout=15)) as conn:
            for offset in (0, 50000, 99980):
                expected = list(range(offset+10, min(offset+30, 100001)))
                latencies = []
                errors = 0
                for i in range(110):
                    start = time.monotonic_ns()
                    try:
                        page = search(server, "冬夜", limit=20, offset=offset, connection=conn)
                        elapsed = (time.monotonic_ns() - start) / 1e6
                        if page["total"] != 99991 or [x["id"] for x in page["items"]] != expected:
                            raise AssertionError("高频分页不一致")
                    except (OSError, http.client.HTTPException, AssertionError, ValueError):
                        if i < 10:
                            raise
                        conn.close()
                        errors += 1
                        continue
                    if i >= 10:
                        latencies.append(elapsed)
                failures += errors
                print(json.dumps(dict(offset=offset, n=100, errors=errors,
                                      p95=None if errors else sorted(latencies)[94])))
            for kind, word, ids in CASES:
                elapsed, hits, extra, errors, ordered = [], 0, 0, 0, 0
                for i in range(110):
                    start = time.monotonic_ns()
                    try:
                        result = search(server, word, connection=conn, fuzzy=int(kind == "近似"))
                    except (OSError, http.client.HTTPException, AssertionError, ValueError):
                        if i < 10:
                            raise
                        conn.close()
                        errors += 1
                        continue
                    if i < 10:
                        continue
                    elapsed.append((time.monotonic_ns() - start) / 1e6)
                    got = [item["id"] for item in result["items"]]
                    hits += len(set(got).intersection(ids))
                    extra += len(set(got).difference(ids))
                    ordered += int(got == ids and result["total"] == len(ids))
                failures += 100 - ordered
                p95 = sorted(elapsed)[94] if len(elapsed) == 100 else None
                print(json.dumps(dict(kind=kind, n=100, hits=hits, expected=100*len(ids),
                                      extra=extra, ordered=ordered, errors=errors, p95=p95),
                                 ensure_ascii=False))
            for case in FUZZY:
                failures += fuzzy_load(server, conn, *case)
        start = time.monotonic_ns()
        server.call("PUT", "search/documents", [dict(docs[1], artists=["山南"], lyrics="落霞漫天")])
        elapsed = (time.monotonic_ns() - start) / 1e6
        print(json.dumps(dict(updateMs=elapsed, delta=usage(root)-indexed)))
        for q, count in [("山南", 1), ("落霞漫天", 1), ("南枝", 0), ("过白塔", 0)]:
            if search(server, q)["total"] != count:
                raise AssertionError(q)
        if failures:
            raise AssertionError(failures)


if __name__ == "__main__":
    for _ in range(3):
        run()
