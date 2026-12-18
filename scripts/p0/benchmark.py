"""V11 持续负载入口：Linux 临时库、每轮独立进程，JSON 行输出。"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from hashlib import sha256
import http.client
import json
import math
import os
from pathlib import Path
import platform
import re
import statistics
import sys
import tempfile
import threading
import time
import wave

from service import BINARY, Service
from test_drivers import SEED, tracks
from test_search import fixtures, search

RATE = 48000 * 2 * 2


class EvidenceError(ValueError):
    """可安全显示给调用方的证据缺口。"""


def summary(values):
    values = sorted(values)
    if not values:
        return None
    return dict(n=len(values), median=statistics.median(values),
                p95=values[math.ceil(.95 * len(values))-1], peak=values[-1])


def documents(count):
    rows = fixtures()
    for row in tracks(count)[len(rows):]:
        i = row["id"]
        rows.append(dict(row, kind="track", artists=[f"北岸{i % 64}", "川流"],
                         album=f"季节{i % 200}", lyrics=f"[00:02]橙色的山谷{i}", pinyin="dong ye"))
    return rows


def cgroup():
    """兼容容器命名空间根目录和宿主上的嵌套 cgroup v2。"""
    root = Path("/sys/fs/cgroup")
    relative = next(line.split(":", 2)[2] for line in Path("/proc/self/cgroup").read_text().splitlines()
                    if line.startswith("0::"))
    nested = root / relative.lstrip("/")
    return nested if (nested / "memory.current").is_file() else root


def resource(pid):
    status = Path(f"/proc/{pid}/status").read_text().splitlines()
    rss = int(next(s for s in status if s.startswith("VmRSS:")).split()[1]) * 1024
    stat = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
    io = dict(line.split(": ") for line in Path(f"/proc/{pid}/io").read_text().splitlines())
    cg = cgroup()
    return dict(rssBytes=rss, cpuSeconds=(int(stat[11])+int(stat[12]))/os.sysconf("SC_CLK_TCK"),
                readBytes=int(io["read_bytes"]), writeBytes=int(io["write_bytes"]),
                containerBytes=int((cg / "memory.current").read_text()))


def phase(server, name, seconds, clients, count, digest, round_number):
    stop = threading.Event()
    started = threading.Barrier(clients + 1)
    samples = []
    sample_errors = []

    def monitor():
        next_sample = time.monotonic()
        while not stop.is_set() and server.process.poll() is None:
            try:
                samples.append(resource(server.process.pid))
            except (OSError, ValueError, StopIteration) as error:
                sample_errors.append(type(error).__name__)
            next_sample += 1
            stop.wait(max(0, next_sample-time.monotonic()))

    def player(index):
        started.wait(timeout=15)
        start = time.monotonic()
        deadline = start + seconds
        first_bytes, reads, errors, stalls, seeks = [], 0, 0, 0, 0
        position = index * RATE % (30 * RATE)
        with closing(http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)) as conn:
            while time.monotonic() < deadline:
                try:
                    request_start = time.monotonic()
                    conn.request("GET", "/v1/audio/1", headers={"X-P0-Member": "demo",
                                 "Range": f"bytes={44+position}-"})
                    with conn.getresponse() as response:
                        if (response.getheader("Content-Range") != f"bytes {44+position}-{len(ORIGINAL)-1}/{len(ORIGINAL)}"
                                or response.getheader("Content-Length") != str(len(ORIGINAL)-44-position)):
                            raise AssertionError("范围响应头错误")
                        first = response.read(1)
                        first_bytes.append((time.monotonic()-request_start)*1000)
                        if response.status != 206 or first != ORIGINAL[44+position:45+position]:
                            raise AssertionError("范围或首字节错误")
                        remaining = len(ORIGINAL) - 45 - position
                        cursor = 45 + position
                        until_seek = min(deadline, time.monotonic() + 15)
                        while remaining and time.monotonic() < until_seek:
                            n = min(RATE // 4, remaining)
                            begin = time.monotonic()
                            data = response.read(n)
                            delay = time.monotonic()-begin
                            if data != ORIGINAL[cursor:cursor+n]:
                                raise AssertionError("原音字节错误")
                            stalls += int(delay > n/RATE + .25)
                            reads += n
                            cursor += n
                            remaining -= n
                            time.sleep(max(0, min(n/RATE-delay, deadline-time.monotonic())))
                    conn.close()
                    position = (position + 7 * RATE) % (30 * RATE)
                    seeks += 1
                except (OSError, http.client.HTTPException, AssertionError) as error:
                    errors += 1
                    conn.close()
                    time.sleep(min(.1, max(0, deadline-time.monotonic())))
        return dict(seconds=time.monotonic()-start, firstByteMs=first_bytes,
                    bytes=reads, errors=errors, stalls=stalls, seeks=seeks)

    monitoring = threading.Thread(target=monitor, daemon=True)
    monitoring.start()
    queries, query_errors = [], 0
    with ThreadPoolExecutor(max(1, clients)) as pool:
        futures = [pool.submit(player, i) for i in range(clients)]
        started.wait(timeout=15)
        start = time.monotonic()
        tick = 0
        while time.monotonic()-start < seconds:
            if name == "regular":
                before = time.monotonic()
                try:
                    if tick % 2:
                        page = search(server, "冬夜", limit=20, offset=(count//2))
                        expected = list(range(count//2+10, count//2+30))
                        if page["total"] != count-9 or [r["id"] for r in page["items"]] != expected:
                            raise AssertionError("分页错误")
                    else:
                        if [r["id"] for r in search(server, "xinghedu")["items"]] != [1, 2, 3]:
                            raise AssertionError("检索错误")
                    queries.append((time.monotonic()-before)*1000)
                except (OSError, http.client.HTTPException, AssertionError, ValueError):
                    query_errors += 1
            tick += 1
            time.sleep(max(0, min(start+tick, start+seconds)-time.monotonic()))
        results = [f.result() for f in futures]
    stop.set()
    monitoring.join()
    elapsed = time.monotonic()-start
    if not samples or sample_errors:
        raise RuntimeError("资源采样失败")
    result = dict(phase=name, round=round_number, seconds=elapsed, clients=clients, rows=count,
                  inputSha256=digest, seed=SEED, binarySha256=sha256(BINARY.read_bytes()).hexdigest(),
                  arch=platform.machine(), python=platform.python_version(),
                  cpuLimit=(cgroup() / "cpu.max").read_text().strip(),
                  memoryLimit=(cgroup() / "memory.max").read_text().strip(),
                  audioSha256=sha256(ORIGINAL).hexdigest(), audioBytes=len(ORIGINAL),
                  readyMs=server.start_ms, rssBytes=summary([s["rssBytes"] for s in samples]),
                  containerBytes=summary([s["containerBytes"] for s in samples]),
                  cpuSeconds=samples[-1]["cpuSeconds"]-samples[0]["cpuSeconds"],
                  readBytes=samples[-1]["readBytes"]-samples[0]["readBytes"],
                  writeBytes=samples[-1]["writeBytes"]-samples[0]["writeBytes"],
                  errors=query_errors+sum(r["errors"] for r in results),
                  queryErrors=query_errors, queryMs=queries, firstByteMs=[v for r in results for v in r["firstByteMs"]],
                  minClientSeconds=min((r["seconds"] for r in results), default=0),
                  minClientBytes=min((r["bytes"] for r in results), default=0),
                  stalls=sum(r["stalls"] for r in results), seeks=sum(r["seeks"] for r in results),
                  resourceSamples=samples)
    print(json.dumps(result, ensure_ascii=False), flush=True)
    if result["errors"]:
        raise AssertionError("持续负载发生错误")


def validate(rows):
    if [(r["round"], r["phase"]) for r in rows] != [(i, p) for i in (1, 2, 3) for p in ("idle", "regular", "stream")]:
        raise EvidenceError("需要三轮空闲、常规和二十路原音")
    for row in rows:
        if (not re.fullmatch(r"[a-f0-9]{64}", row["inputSha256"])
                or not re.fullmatch(r"[a-f0-9]{64}", row["binarySha256"])
                or not re.fullmatch(r"[a-f0-9]{64}", row["audioSha256"])
                or row["seed"] != SEED or row["cpuLimit"] != "200000 100000"
                or row["memoryLimit"] != "2147483648"):
            raise EvidenceError("缺少固定输入或标准环境硬配额")
        for value in [row["seconds"], row["readyMs"], row["minClientSeconds"],
                      *row["queryMs"], *row["firstByteMs"]]:
            if type(value) not in (int, float) or not math.isfinite(value) or value < 0:
                raise EvidenceError("非法时延")
        for key in ("rssBytes", "containerBytes"):
            values = [s[key] for s in row["resourceSamples"]]
            if any(type(v) is not int or v <= 0 for v in values) or summary(values) != row[key]:
                raise EvidenceError("资源汇总与原始采样不符")
        seconds = 60 if row["phase"] == "idle" else 300
        clients = {"idle": 0, "regular": 1, "stream": 20}[row["phase"]]
        if (row["seconds"] < seconds or row["clients"] != clients or row["errors"] != 0
                or row["rows"] != 100000 or len(row["resourceSamples"]) < seconds
                or row["rssBytes"]["p95"] <= 0 or row["containerBytes"]["p95"] <= 0):
            raise EvidenceError("时长、负载、采样或正确性不完整")
        if clients and (row["minClientSeconds"] < 300 or row["minClientBytes"] < RATE * 290
                        or len(row["firstByteMs"]) < clients or row["seeks"] < clients):
            raise EvidenceError("客户端未持续读取或没有跳转")
        if row["phase"] == "regular" and (len(row["queryMs"]) < 300 or row["queryErrors"]):
            raise EvidenceError("常规查询缺失")
    for key in ("inputSha256", "binarySha256", "audioSha256", "arch", "seed"):
        if len({r[key] for r in rows}) != 1:
            raise EvidenceError("输入、二进制或环境不一致")


def run(args):
    global ORIGINAL
    docs = documents(args.rows)
    digest = sha256(json.dumps(docs, ensure_ascii=False).encode()).hexdigest()
    with tempfile.TemporaryDirectory(prefix="easy-benchmark-") as root:
        source = Path(root, "source")
        source.mkdir()
        with wave.open(str(source / "original.wav"), "wb") as audio:
            audio.setparams((2, 2, 48000, 0, "NONE", ""))
            audio.writeframes((b"\x00\x10"*100+b"\x00\xf0"*100)*14400)
        ORIGINAL = (source / "original.wav").read_bytes()
        for i in range(args.start_round, args.start_round + args.rounds):
            data = Path(root, f"round{i}")
            data.mkdir()
            with Service(data, 0, "-store", "new", "-sample", "-source", source) as server:
                phase(server, "idle", args.idle_seconds, 0, args.rows, digest, i)
                for offset in range(0, args.rows, 1000):
                    batch = docs[offset:offset+1000]
                    if server.call("PUT", "search/documents", batch) != {"written": len(batch)}:
                        raise AssertionError("建库失败")
            with Service(data, 0, "-store", "open", "-sample", "-source", source) as server:
                phase(server, "regular", args.seconds, 1, args.rows, digest, i)
                phase(server, "stream", args.seconds, 20, args.rows, digest, i)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("inputs")
    check = commands.add_parser("validate")
    check.add_argument("file")
    runner = commands.add_parser("run")
    runner.add_argument("--seconds", type=int, default=300)
    runner.add_argument("--idle-seconds", type=int, default=60)
    runner.add_argument("--start-round", type=int, choices=(1, 2, 3), default=1)
    runner.add_argument("--rounds", type=int, default=3)
    runner.add_argument("--rows", type=int, choices=(1000, 10000, 100000, 300000), default=100000)
    args = parser.parse_args()
    try:
        if args.command == "inputs":
            for count in (1000, 10000, 100000, 300000):
                docs = documents(count)
                print(json.dumps(dict(rows=len(docs), seed=SEED, generator="v11-1",
                                      physicalFiles=0, sha256=sha256(json.dumps(docs, ensure_ascii=False).encode()).hexdigest())))
        elif args.command == "run":
            if args.seconds < 1 or args.idle_seconds < 1 or args.rounds < 1:
                parser.error("时长与轮次必须为正数")
            run(args)
        else:
            with open(args.file, encoding="utf-8") as source:
                validate([json.loads(line) for line in source])
    except (OSError, ValueError, KeyError, TypeError, AssertionError, RuntimeError) as error:
        detail = str(error) if isinstance(error, EvidenceError) else type(error).__name__
        print(f"基准证据不完整：{detail}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
