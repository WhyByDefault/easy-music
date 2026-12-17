"""每轮交替实验顺序，同一组曲目与分页请求，单独记录耗时样本。"""
import hashlib
import json
import os
from pathlib import Path
import statistics
import sys
import tempfile
import time

from service import BINARY, Service
from test_drivers import SEED, tracks


def sample(server, method, path, data, expected):
    start = time.perf_counter_ns()
    actual = server.call(method, path, data)
    elapsed = (time.perf_counter_ns() - start) / 1e6
    if actual != expected:
        raise AssertionError(path)
    return elapsed


def run():
    rows = tracks()
    with tempfile.TemporaryDirectory() as root, Service(root, 0, "-store", "new") as server:
        write = sample(server, "POST", "tracks", rows, {"written": len(rows)})
        reads = []
        for i in range(110):
            offset = i % 10 * 100
            latency = sample(server, "GET", f"tracks?limit=100&offset={offset}", None,
                             {"items": rows[offset:offset + 100]})
            if i >= 10:
                reads.append(latency)
        stats = server.call("GET", "storage")
        status = Path(f"/proc/{server.process.pid}/status").read_text().splitlines()
        rss = int(next(line for line in status if line.startswith("VmRSS:")).split()[1])
        print(json.dumps({
            "arch": os.uname().machine, "binary": BINARY.name, "bytes": BINARY.stat().st_size,
            "storage": stats, "seed": SEED, "count": len(rows),
            "sha256": hashlib.sha256(json.dumps(rows, ensure_ascii=False).encode()).hexdigest(),
            "readyMs": server.start_ms, "writeMs": write, "rssKiB": rss,
            "readMedianMs": statistics.median(reads), "readP95Ms": sorted(reads)[94],
            "readMs": reads,
        }))


if __name__ == "__main__":
    try:
        run()
    except Exception as error:
        print(json.dumps({"binary": BINARY.name, "failed": 1,
                          "timeouts": int(isinstance(error, TimeoutError)),
                          "error": type(error).__name__}), flush=True)
        sys.exit(1)
