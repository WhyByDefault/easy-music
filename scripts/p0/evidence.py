"""验证单次 Linux 基准运行的完整输出。"""
import json
import math
import re
import statistics
import sys

from bench_search import FUZZY
from test_drivers import SEED
from test_search import CASES


def require(ok, message):
    if not ok:
        raise ValueError(message)


def latency(value):
    return type(value) in (float, int) and math.isfinite(value) and value >= 0


def validate(mode, rows):
    size = len(CASES) + len(FUZZY) + 5
    inputs = rows if mode == "drivers" else rows[::size]
    hashes = {row.get("sha256", "") for row in inputs}
    require(len(hashes) == 1 and re.fullmatch("[a-f0-9]{64}", next(iter(hashes))), "输入摘要缺失或变化")
    if mode == "drivers":
        require([r["binary"] for r in rows] == ["pure", "cgo", "cgo", "pure", "pure", "cgo"],
                "驱动轮次缺失或顺序错误")
        for row in rows:
            require(row["arch"] == rows[0]["arch"] and row["seed"] == SEED and row["count"] == 1000
                    and row["bytes"] > 0 and row["rssKiB"] > 0 and latency(row["readyMs"])
                    and latency(row["writeMs"]), "驱动运行记录不完整")
            storage = row["storage"]
            require(storage["integrity"] == "ok" and storage["journal"] == "wal"
                    and storage["synchronous"] == 2 and storage["busyMs"] == 5000
                    and storage["engine"], "存储状态异常")
            samples = row["readMs"]
            require(not row.get("failed") and len(samples) == 100 and all(map(latency, samples))
                    and statistics.median(samples) == row["readMedianMs"]
                    and sorted(samples)[94] == row["readP95Ms"], "驱动实验失败或采样不完整")
        return
    queries = [(kind, 100 * len(ids)) for kind, _, ids in CASES]
    require(mode == "search" and len(rows) == size * 3, "检索轮次不完整")
    for start in range(0, len(rows), size):
        group = rows[start:start + size]
        require(group[0]["rows"] == 100000 and latency(group[0]["seconds"])
                and group[0]["bytes"] > 0 and type(group[-1]["delta"]) is int
                and latency(group[-1]["updateMs"]), "建库或更新缺失")
        require([r["offset"] for r in group[1:4]] == [0, 50000, 99980], "分页不完整")
        for row in group[1:-1]:
            require(row["n"] == 100 and row["errors"] == 0 and latency(row["p95"]), "计时失败")
        for row, (kind, hits) in zip(group[4:4 + len(queries)], queries):
            require(row["kind"] == kind and row["ordered"] == 100 and row["extra"] == 0
                    and row["hits"] == hits == row["expected"], "查询缺失或结果不符")

        for row, (word, count, total, _) in zip(group[4 + len(queries):-1], FUZZY):
            require(row["fuzzy"] == word and row["candidates"] == count and row["total"] == total
                    and row["ordered"] == 100, "近似检索候选规模、结果或排序不符")


def measurements(stream):
    for line in stream:
        if not line.startswith("{"):
            continue
        row = json.loads(line)
        # 驱动回归的拒绝请求会向标准错误输出诊断，合并日志时须与采样分开。
        if set(row) == {"requestId", "status", "code"} and row["status"] in (400, 401, 404, 409):
            continue
        yield row


if __name__ == "__main__":
    with open(sys.argv[2], encoding="utf-8") as stream:
        validate(sys.argv[1], list(measurements(stream)))
