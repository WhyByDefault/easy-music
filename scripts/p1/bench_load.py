"""V23 客户端。只经正式 HTTP 读写业务数据，原始证据存入忽略目录。"""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from dataclasses import dataclass
from datetime import datetime, timezone
import hashlib
import http.client
import json
import math
import os
from pathlib import Path
import random
import secrets
import shutil
import socket
import sqlite3
import statistics
import subprocess
import sys
import threading
import time
from urllib.parse import urlencode

from bench_load_service import LAB, PORT, quota

EVIDENCE = Path("/evidence")
SEED = 20261219
BASE = 1001
ADDED = 160
COPIES = 20
PAGE = 20
DURATION = 300
PASSWORD = secrets.token_urlsafe(24)
HISTORY = "/v1/history/events"
CATALOG = "/v1/admin/catalog"
MUSIC = LAB / "music"
FREQUENCIES = random.Random(SEED).sample(range(300, 14000), BASE + ADDED)
SPECIAL = {0: "重庆音乐", 1: "长大以后", 2: "Moonlight", 3: "Moonlighx"}
PRINT_LOCK = threading.Lock()


def report(kind, **fields):
    with PRINT_LOCK:
        print(json.dumps(dict(kind=kind, **fields), ensure_ascii=False), flush=True)


def check(actual, expected, description):
    if actual != expected:
        raise AssertionError(f"{description}，预期 {expected!r}，实测 {actual!r}")


def p95(values):
    return sorted(values)[math.ceil(len(values) * 0.95) - 1]


def ms(seconds):
    return round(seconds * 1000, 3)


def budget(value, limit):
    if limit is None:
        return "not-applicable"
    if value is None:
        return "unverified"
    return "within" if value <= limit else "exceeded"


def pause_until(when):
    time.sleep(max(0, when - time.monotonic()))


def control(verb, *args):
    with socket.socket(socket.AF_UNIX) as sock:
        sock.settimeout(20)
        sock.connect(str(LAB / "control.sock"))
        sock.sendall(json.dumps([verb, *args]).encode() + b"\n")
        with sock.makefile("rb") as stream:
            response = json.loads(stream.readline())
    if "error" in response:
        raise RuntimeError(response["error"])
    return response["result"]


def connection():
    return http.client.HTTPConnection("127.0.0.1", PORT, timeout=10)


def reply(conn, method, path, token=None, body=None, *, status=200):
    headers = {"Authorization": "Bearer " + token} if token else {}
    if body is not None:
        body = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    start = time.monotonic()
    conn.request(method, path, body, headers)
    response = conn.getresponse()
    raw = response.read()
    if response.status != status:
        code = json.loads(raw).get("code") if raw and response.status >= 400 else ""
        raise AssertionError(f"{method} {path.split('?')[0]} HTTP {response.status} {code or ''}，预期 {status}")
    check(response.getheader("Cache-Control"), "no-store", "响应缓存限制")
    if not response.getheader("X-Request-Id"):
        raise AssertionError("响应缺少追踪号")
    return (json.loads(raw) if raw else None), ms(time.monotonic() - start)


def api(method, path, token=None, body=None, *, status=200):
    with closing(connection()) as conn:
        return reply(conn, method, path, token, body, status=status)[0]


@dataclass(frozen=True)
class Song:
    index: int
    path: Path
    title: str
    duration: int

    @classmethod
    def fixture(cls, index):
        # 20 首长曲供轮换和冷转码，偶数与奇数分配到两个来源。
        duration = 90 if 20 <= index < 40 else (4 if index % 3 else 8)
        label = SPECIAL.get(index, f"冬夜 Winter {index:04d}")
        suffix = "mp3" if duration != 90 and index % 2 else "flac"
        directory = (LAB / "delta") if index >= BASE else MUSIC
        path = directory / str(index % 2) / f"{index:04d}.{suffix}"
        return cls(index, path, f"{index:04d} {label}", duration)


def generate(song):
    codec = ["-c:a", "libmp3lame", "-b:a", "128k"] if song.path.suffix == ".mp3" else ["-c:a", "flac"]
    subprocess.run([
        "ffmpeg", "-v", "error", "-nostdin", "-f", "lavfi", "-i",
        f"sine=frequency={FREQUENCIES[song.index]}:sample_rate=44100:duration={song.duration}",
        "-map_metadata", "-1", "-metadata", f"title={song.title}", "-metadata", "artist=Unison",
        "-metadata", f"album=合成唱片 {song.index % 4}", "-metadata", f"disc={song.index % 2 + 1}",
        "-metadata", f"track={song.index % 12 + 1}", *codec, "-threads", "1", str(song.path),
    ], check=True, timeout=30)
    if song.index == 0:
        song.path.with_suffix(".lrc").write_text("[00:01.00]银杏原词\n", encoding="utf-8")


def digest_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def manifest(songs):
    return [{"file": song.path.name, "duration": song.duration, "title": song.title,
             "bytes": song.path.stat().st_size, "sha256": digest_file(song.path)}
            for song in songs]


def prepare():
    for directory in (MUSIC, LAB / "delta"):
        for source in ("0", "1"):
            (directory / source).mkdir(parents=True)
    songs = [Song.fixture(i) for i in range(BASE + ADDED)]
    initial, incremental = songs[:BASE], songs[BASE:]
    with ThreadPoolExecutor(4) as pool:
        list(pool.map(generate, songs))
    for song in initial[50:50 + COPIES]:
        shutil.copyfile(song.path, MUSIC / str(1 - song.index % 2) / song.path.name)
    rows = manifest(songs)
    encoded = json.dumps(rows, ensure_ascii=False, sort_keys=True).encode()
    (EVIDENCE / "media-manifest.json").write_bytes(encoded + b"\n")
    report("fixture", seed=SEED, tracks=BASE, additional=ADDED, duplicateFiles=COPIES,
           audioFiles=BASE + COPIES, bytes=sum(x["bytes"] for x in rows[:BASE]) +
           sum(x["bytes"] for x in rows[50:50 + COPIES]), manifestSHA256=hashlib.sha256(encoded + b"\n").hexdigest())
    return initial, incremental


def catalog_items(path, token, limit=100):
    cursor = None
    while True:
        query = {"limit": limit}
        if cursor:
            query["cursor"] = cursor
        page = api("GET", path + ("&" if "?" in path else "?") + urlencode(query), token)
        yield from page["items"]
        cursor = page.get("nextCursor")
        if not cursor:
            return


def wait_scan(job, owner, trace=None):
    deadline = time.monotonic() + 120
    with closing(connection()) as conn:
        while time.monotonic() < deadline:
            started = time.monotonic()
            current, _ = reply(conn, "GET", CATALOG + "/scans/" + job["id"], owner)
            ended = time.monotonic()
            if trace is not None:
                trace.append((started, ended, current["state"], current["parsed"]))
                report("scan-poll", job=job["id"], started=started, ended=ended,
                       state=current["state"], parsed=current["parsed"])
            if current["state"] == "completed":
                check(current["errors"], 0, "扫描错误数")
                check(current.get("reason", ""), "", "扫描结束原因")
                return current
            if current["state"] not in ("queued", "running"):
                raise AssertionError(f"扫描失败 {current['state']} {current.get('reason')}")
            time.sleep(0.05)
    raise TimeoutError("扫描 120 秒未完成")


def login(name, index):
    return api("POST", "/v1/auth/login", body={
        "username": name, "password": PASSWORD, "transport": "bearer", "deviceName": f"v23-{index}",
    })["accessToken"]


def setup(round_number, songs):
    start = time.monotonic()
    empty = round(control("start", round_number, "seed"), 3)
    report("start-empty", ms=empty, targetMs=3000, budget=budget(empty, 3000))
    owner = api("POST", "/v1/bootstrap/admin", body={
        "setupToken": (LAB / f"round-{round_number}" / "bootstrap.token").read_text().strip(),
        "username": "v23owner", "password": PASSWORD, "transport": "bearer",
    }, status=201)["accessToken"]
    for name in ("v23alice", "v23bob"):
        api("POST", "/v1/admin/members", owner, {
            "username": name, "password": PASSWORD, "role": "member",
        }, status=201)
    tokens = [login(("v23alice", "v23bob")[i % 2], i) for i in range(20)]
    check(len(set(tokens)), 20, "20 台设备的独立会话")
    scans = []
    for path in (MUSIC / "0", MUSIC / "1"):
        scans.append(api("POST", CATALOG + "/sources", owner, {"path": str(path)}, status=202))
    results = [wait_scan(job, owner) for job in scans]
    check(sum(r["unsupported"] for r in results), 0, "扫描中不支持的音频文件数")
    tracks = list(catalog_items("/v1/catalog/tracks", tokens[0]))
    check([x["metadata"]["title"]["value"] for x in tracks], [x.title for x in songs], "全量浏览顺序")
    ids = [x["id"] for x in tracks]
    check(len(set(ids)), BASE, "正式音频指纹数")
    check(sum(x["copies"] for x in tracks), BASE + COPIES, "曲库音频副本数")
    check(sum(r["files"] for r in results), BASE + COPIES, "扫描音频文件数")
    check([i for i, x in enumerate(tracks) if x["copies"] == 2], list(range(50, 50 + COPIES)), "复制项位置")
    # 让常规浏览、全文和模糊检索始终核对下架项的排除。
    api("POST", CATALOG + f"/tracks/{ids[-1]}/delist", owner)
    api("GET", f"/v1/catalog/tracks/{ids[-1]}", tokens[0], status=404)
    control("stop")
    report("seeded", elapsedMs=ms(time.monotonic() - start), files=BASE + COPIES, unique=BASE,
           duplicates=COPIES, sessions=len(tokens), scans=results)
    filled = round(control("start", round_number, "single"), 3)
    report("start-filled", ms=filled, targetMs=3000, budget=budget(filled, 3000))
    return owner, tokens, ids, [job["sourceId"] for job in scans]


def search_path(word, **params):
    return "/v1/catalog/search?" + urlencode(dict(q=word, **params))


def check_page(page, ids, cursor=None):
    check([x["id"] for x in page["items"]], ids, "查询命中、排除和顺序")
    check(page.get("truncated", False), False, "查询截断")
    if cursor is not None:
        check(bool(page.get("nextCursor")), cursor, "分页结束状态")


def query_samples(token, ids):
    with closing(connection()) as conn:
        def read(url):
            return reply(conn, "GET", url, token)

        def measure(label, url, expected, target, cursor=None):
            samples = []
            errors = []
            for index in range(110):
                try:
                    page, elapsed = read(url)
                    check_page(page, expected, cursor)
                    if index >= 10:
                        samples.append(elapsed)
                except (OSError, http.client.HTTPException, AssertionError) as error:
                    errors.append({"index": index, "type": type(error).__name__, "detail": str(error)})
                    conn.close()
            latency = p95(samples) if samples else None
            report("query", category=label, p95Ms=latency, targetMs=target, errors=errors, samplesMs=samples,
                   budget=budget(latency if not errors and len(samples) == 100 else None, target))
            return not errors and len(samples) == 100

        valid = []
        for label, url, expected, target in (
            ("browse", "/v1/catalog/tracks?limit=20", ids[:-1], 100),
            ("high-frequency", search_path("unison", limit=PAGE), sorted(ids[:-1]), 300),
        ):
            first = url
            for offset in range(0, len(expected), PAGE):
                page, _ = read(url)
                page_ids = expected[offset:offset + PAGE]
                more = offset + PAGE < len(expected)
                check_page(page, page_ids, more)
                if offset in (0, 500, 980):
                    valid.append(measure(f"{label}-{offset}", url, page_ids, target, more))
                if more:
                    url = first + "&" + urlencode({"cursor": page["nextCursor"]})
        for label, word, expected, fuzzy in (
            ("exact", "0000 重庆音乐", [ids[0]], 0), ("prefix", "重庆音", [ids[0]], 0),
            ("pinyin", "chongqing", [ids[0]], 0), ("initials", "cqyy", [ids[0]], 0),
            ("lyrics", "银杏原词", [ids[0]], 0), ("fuzzy", "moonligt", [ids[2]], 1),
            ("no-hit", "zhongqing", [], 0), ("delisted", "1000 冬夜", [], 0),
        ):
            valid.append(measure(label, search_path(word, limit=PAGE, fuzzy=fuzzy), expected, 300, False))
    check(all(valid), True, "查询样本全部齐全")


class Sampler:
    def __init__(self, round_number, name, interval=1):
        self.path = EVIDENCE / f"round-{round_number}-{name}-resources.jsonl"
        self.interval = interval
        self.finished = threading.Event()
        self.rows = []
        self.error = None

    def __enter__(self):
        self.thread = threading.Thread(target=self.run)
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.finished.set()
        self.thread.join()
        if self.error:
            raise self.error
        if not self.rows:
            raise AssertionError("资源采样为空")

    def run(self):
        try:
            with self.path.open("x") as stream:
                next_sample = next_detail = time.monotonic()
                while not self.finished.is_set():
                    detailed = next_sample >= next_detail
                    row = control("sample", detailed)
                    self.rows.append(row)
                    stream.write(json.dumps(row) + "\n")
                    stream.flush()
                    next_sample = max(next_sample + self.interval, time.monotonic())
                    if detailed:
                        next_detail = max(next_detail + 1, next_sample)
                    self.finished.wait(max(0, next_sample - time.monotonic()))
                row = control("sample", True)
                self.rows.append(row)
                stream.write(json.dumps(row) + "\n")
        except Exception as error:
            self.error = error

    def summary(self, start, end, target=None):
        rows = [r for r in self.rows if start <= r["time"] < end and "cpu" in r]
        check(len(rows) >= int(end - start) - 1, True, "每秒资源采样数量")
        times = [start, *(row["time"] for row in rows), end]
        max_gap = max(b - a for a, b in zip(times, times[1:]))
        check(max_gap <= 1.25, True, f"每秒资源采样连续性，实际最大间隔 {max_gap:.3f} 秒")
        rss = [r["rss"] for r in rows]
        detail = [r for r in self.rows if "cpu" in r]
        peak = [r for r in self.rows if start <= r["time"] <= end]
        first, last = detail[0], detail[-1]
        return dict(samples=len(rows), maxSampleGapMs=ms(max_gap), medianRSS=statistics.median(rss),
                    p95RSS=p95(rss), budget=budget(p95(rss), target),
                    peakRSS=max(r["rss"] for r in peak), targetRSS=target,
                    peakFFmpeg=max(r["ffmpegRss"] for r in peak), peakFFprobe=max(r["ffprobeRss"] for r in peak),
                    combinedPeak=max(r["combinedRss"] for r in peak),
                    memoryPeak=max(r["memory"] for r in detail), maxWAL=max(r["walBytes"] for r in peak),
                    firstWAL=first["walBytes"], lastWAL=last["walBytes"],
                    cpuDelta={k: last["cpu"][k] - first["cpu"][k] for k in first["cpu"]},
                    memoryEventsDelta={k: last["memoryEvents"][k] - first["memoryEvents"][k]
                                       for k in first["memoryEvents"]},
                    ioBefore=first["io"], ioAfter=last["io"])


def audio_path(track, quality="original"):
    return f"/v1/audio/{track}?quality={quality}"


def original_client(index, token, ids, songs, start, deadline, phase):
    data = {i: songs[i].path.read_bytes() for i in (20 + index, 40 + index)}
    records = []
    with closing(connection()) as conn:
        pause_until(start)
        sequence = 0
        previous_end = start
        while time.monotonic() < deadline:
            started = time.monotonic()
            song_index = (20 if sequence % 2 == 0 else 40) + index
            song = songs[song_index]
            raw = data[song_index]
            rate = len(raw) / song.duration
            offset = (sequence * 7919 + index * 997) % (len(raw) // 2)
            size = min(int(rate * 5), len(raw) - offset)
            end = offset + size - 1
            record = dict(client=index, sequence=sequence, song=song_index, offset=offset,
                          size=size, started=started, stalls=0, gaps=[], egressBytes=0)
            records.append(record)
            try:
                conn.request("GET", audio_path(ids[song_index]), headers={
                    "Authorization": "Bearer " + token, "Range": f"bytes={offset}-{end}",
                })
                resp = conn.getresponse()
                record["status"] = resp.status
                check(resp.status, 206, "原音范围响应")
                check(resp.getheader("Content-Range"), f"bytes {offset}-{end}/{len(raw)}", "原音跳转位置")
                read = 0
                while read < size:
                    scheduled = started + read / rate
                    pause_until(scheduled)
                    block_size = min(max(1, int(rate / 5)), size - read)
                    if read == 0:
                        first = resp.read(1)
                        first_at = time.monotonic()
                        record["firstMs"] = ms(first_at - started)
                        record["firstAt"] = first_at
                        record["rangeGapMs"] = ms(max(0, first_at - previous_end))
                        if first_at - previous_end > 0.250:
                            record["gaps"].append((previous_end, first_at))
                        block = first + resp.read(block_size - 1) if first else b""
                    else:
                        block = resp.read(block_size)
                    arrived = time.monotonic()
                    if not block or block != raw[offset + read:offset + read + len(block)]:
                        raise AssertionError("跳转字节不匹配或响应截断")
                    if arrived - scheduled > 0.250:
                        record["stalls"] += 1
                        if read:
                            record["gaps"].append((scheduled, arrived))
                    read += len(block)
                    record["egressBytes"] = read
                check(resp.read(), b"", "原音范围结束")
                record["done"] = time.monotonic()
                previous_end = max(started + size / rate, record["done"])
                record["playUntil"] = previous_end
                pause_until(previous_end)
            except (OSError, http.client.HTTPException, AssertionError) as error:
                record["error"] = {"type": type(error).__name__, "detail": str(error)}
                conn.close()
                pause_until(started + 1)
            sequence += 1
    with (EVIDENCE / f"{phase}-audio-{index:02d}.jsonl").open("x") as stream:
        for record in records:
            stream.write(json.dumps(record, ensure_ascii=False) + "\n")
    return records


def original_summary(rows, start, end, clients):
    errors = [r for r in rows if "error" in r]
    good = [r for r in rows if "done" in r]
    firsts = [r["firstMs"] for r in good]
    counts = [sum(r["client"] == i for r in good) for i in range(clients)]
    by_client = [[r for r in good if r["client"] == i] for i in range(clients)]
    check(all(counts), True, "每个客户端至少完成一个原音范围")
    stable_start = max(r[0]["firstAt"] for r in by_client)
    stable_end = min(r[-1]["playUntil"] for r in by_client)
    windows = sorted((a, b) for row in good for a, b in row["gaps"] if a < stable_end and b > stable_start)
    longest = 0
    cursor = stable_start
    for gap_start, gap_end in windows:
        longest = max(longest, gap_start - cursor)
        cursor = max(cursor, gap_end)
    longest = max(longest, stable_end - cursor)
    result = dict(clients=clients, seconds=end-start, stableSeconds=longest,
                  stableTargetSeconds=DURATION, stableBudget="within" if longest >= DURATION else "exceeded",
                  egressBytes=sum(r["egressBytes"] for r in good),
                  firstP95Ms=p95(firsts), firstPeakMs=max(firsts),
                  stalls=sum(r["stalls"] for r in good), errors=len(errors), chunksPerClient=counts,
                  rangeGapPeakMs=max(r["rangeGapMs"] for r in good), interruptions=len(windows))
    return result


def track_media(conn, token, track, *, send_only=False):
    conn.request("GET", audio_path(track, "aac_128"), headers={"Authorization": "Bearer " + token})
    if send_only:
        return
    response = conn.getresponse()
    check((response.status, response.getheader("X-Quality")), (200, "aac_128"), "降档响应")
    return response.read()


def decode_aac(body, duration):
    # 播放验证读完全部包，同时用探测时长拒绝截断产物。
    probe = subprocess.run([
        "ffprobe", "-v", "error", "-show_entries", "stream=codec_name,duration",
        "-of", "json", "-i", "pipe:0",
    ], input=body, capture_output=True, check=True, timeout=20)
    audio = json.loads(probe.stdout)["streams"][0]
    check(audio["codec_name"], "aac", "转码产物编码")
    check(abs(float(audio["duration"]) - duration) < 0.2, True, "转码产物完整时长")
    subprocess.run(["ffmpeg", "-v", "error", "-xerror", "-i", "pipe:0", "-f", "null", "-"],
                   input=body, check=True, timeout=25)


def encoder_pids():
    path = LAB / "encode-pids"
    return path.read_text().splitlines() if path.exists() else []


def six_cold(owner, tokens, track, duration):
    before = len(encoder_pids())
    gate = threading.Barrier(6, timeout=10)

    def fetch(token):
        with closing(connection()) as conn:
            gate.wait()
            started = time.monotonic()
            payload = track_media(conn, token, track)
            return payload, ms(time.monotonic() - started)

    with ThreadPoolExecutor(5) as pool, closing(connection()) as cancelled, closing(connection()) as monitor:
        waiters = [pool.submit(fetch, token) for token in tokens[:5]]
        gate.wait()
        track_media(cancelled, tokens[5], track, send_only=True)
        observed = False
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            state, _ = reply(monitor, "GET", "/v1/admin/transcode", owner)
            if state["waitingRequests"] == 6 and state["activeJobs"] == 1:
                observed = True
                cancelled.sock.shutdown(socket.SHUT_RDWR)
                cancelled.close()
                break
            if all(task.done() for task in waiters):
                break
            time.sleep(0.005)
        outputs = [task.result() for task in waiters]
    pids = encoder_pids()[before:]
    report("six-cold", observedSix=observed, cancelled=int(observed), encoderPids=pids,
           samplesMs=[elapsed for _, elapsed in outputs],
           digests=[hashlib.sha256(data).hexdigest() for data, _ in outputs])
    check(observed, True, "编码进行中并存六个请求")
    check(len(pids), 1, "同曲同档编码启动数")
    check(len(set(payload for payload, _ in outputs)), 1, "五路转码字节一致")
    decode_aac(outputs[0][0], duration)


def foreground(round_number, name, clients, tokens, ids, songs, extra=None):
    start = time.monotonic() + 2
    end = start + DURATION + 2
    phase = f"round-{round_number}-{name}"
    with Sampler(round_number, name, 0.025 if name == "combined" else 1) as monitor:
        with ThreadPoolExecutor(clients + 1) as pool:
            playing = [pool.submit(original_client, i, tokens[i], ids, songs, start, end, phase)
                       for i in range(clients)]
            optional = pool.submit(extra, start) if extra else None
            rows = [row for task in playing for row in task.result()]
            detail = optional.result() if optional else None
        resource_summary = monitor.summary(start, end, 150_000_000 if clients == 1 else None)
    playback = original_summary(rows, start, end, clients)
    report(name, playback=playback, resources=resource_summary)
    check(playback["errors"], 0, "原音 HTTP、超时或字节校验失败数")
    check(playback["stableSeconds"] >= DURATION, True, "所有客户端连续播放达到规定时长")
    check(resource_summary["memoryEventsDelta"]["oom_kill"], 0, "容器 OOM 强杀数")
    return rows, detail, monitor.rows


def routine_queries(token, start, first_id, ids):
    rows = []
    with closing(connection()) as conn:
        for tick in range(DURATION):
            pause_until(start + tick)
            try:
                if tick % 2 == 0:
                    url, expected = search_path("银杏原词", limit=PAGE), [first_id]
                else:
                    url, expected = "/v1/catalog/tracks?limit=20", ids[:PAGE]
                page, elapsed = reply(conn, "GET", url, token)
                check_page(page, expected)
                rows.append({"tick": tick, "ms": elapsed})
            except (OSError, http.client.HTTPException, AssertionError) as error:
                rows.append({"tick": tick, "error": str(error)})
                conn.close()
    report("routine-queries", rows=rows)
    check(sum("error" in row for row in rows), 0, "常规负载检索和翻页失败数")


def event_batch(member, number, ids):
    now = datetime.now(timezone.utc).isoformat(timespec="microseconds")[:-6].rstrip("0").rstrip(".") + "Z"
    return [{"eventId": f"v23-{member}-{number:04d}-{i}", "playedAt": now,
             "trackId": ids[(number * 4 + i) % 20]} for i in range(4)]


def write_batch(conn, token, events, deduplicated=0):
    result, elapsed = reply(conn, "POST", HISTORY, token, {"events": events})
    check(result, {"accepted": len(events) - deduplicated, "deduplicated": deduplicated}, "事件提交回执")
    return elapsed


def combined_work(owner, tokens, ids, sources, changes, start):
    pause_until(start + 10)
    for song in changes:
        # 文件实质变更在扫描提交前完成，所以扫描读取稳定文件。
        shutil.copyfile(song.path, MUSIC / str(song.index % 2) / song.path.name)
    jobs = [api("POST", CATALOG + f"/sources/{src}/scans", owner, {"mode": "incremental"}, status=202)
            for src in sources]
    stop = threading.Event()
    traces = [[] for _ in jobs]
    began = time.monotonic()

    def events(member):
        confirmed = []
        with closing(connection()) as conn:
            while not stop.is_set():
                payload = event_batch(member, len(confirmed), ids)
                started = time.monotonic()
                elapsed = write_batch(conn, tokens[member], payload)
                record = dict(started=started, done=time.monotonic(), ms=elapsed, events=payload)
                confirmed.append(record)
                report("event-receipt", member=member, **record)
                stop.wait(0.1)
        return confirmed

    def convert(i):
        with closing(connection()) as conn:
            started = time.monotonic()
            payload = track_media(conn, tokens[i], ids[21 + i])
            record = dict(song=21 + i, start=started, done=time.monotonic(),
                          sha256=hashlib.sha256(payload).hexdigest())
            report("cold-transcode-receipt", **record)
            return record, payload

    before = len(encoder_pids())
    with ThreadPoolExecutor(12) as pool:
        scans = [pool.submit(wait_scan, job, owner, trace) for job, trace in zip(jobs, traces)]
        writers = [pool.submit(events, member) for member in range(2)]
        try:
            cold = [pool.submit(convert, i) for i in range(8)]
            outputs = [task.result() for task in cold]
            results = [task.result() for task in scans]
        finally:
            stop.set()
        confirmed = [task.result() for task in writers]
    pids = encoder_pids()[before:]
    report("combined-work", began=began, ended=time.monotonic(), scans=results, scanPolls=traces,
           confirmed=confirmed, transcodes=[row for row, _ in outputs], encoderPids=pids)
    check([r["parsed"] for r in results], [ADDED // 2] * 2, "两个来源的新增音频解析量")
    check(len(pids), 8, "组合负载多曲冷编码次数")
    for _, payload in outputs:
        decode_aac(payload, 90)
    return results, traces, confirmed, [row for row, _ in outputs]


def overlap(audio, traces, confirmed, transcodes, samples):
    intervals = []
    encoders = {}
    scan_windows = []
    for sample in samples:
        for pid in sample["encoders"]:
            encoders.setdefault(pid, []).append(sample["time"])
    for trace in traces:
        running = [row for row in trace if row[2] == "running"]
        if len(running) >= 2:
            # 扫描状态为单向推进。只用首个回执之后到最后一次探测之前的保守区间。
            scan_windows.append((running[0][1], running[-1][0]))
    for first, last in scan_windows:
        for pid, times in encoders.items():
            start, end = max(first, times[0]), min(last, times[-1])
            if start >= end:
                continue
            alice, bob = [[row for row in member if start <= row["done"] <= end] for member in confirmed]
            concurrent = sum(max(a["started"], b["started"], start) < min(a["done"], b["done"], end)
                             for a in alice for b in bob)
            finished = sum(start <= row["done"] <= end for row in audio)
            intervals.append(dict(start=start, end=end, pid=pid, eventBatches=[len(alice), len(bob)],
                                  concurrentWritePairs=concurrent, audioRanges=finished))
    in_scan = [row for row in transcodes if any(a <= row["done"] <= b for a, b in scan_windows)]
    report("overlap", intervals=intervals, transcodesCompletedDuringScan=len(in_scan))
    check(any(item["concurrentWritePairs"] > 0 and item["audioRanges"] > 0 for item in intervals), True,
          "运行中扫描和真实编码期间有双成员并发事件确认与原音范围完成")
    check(bool(in_scan), True, "扫描进行时有冷转码完成")


def history(token):
    return {x["eventId"]: {k: x[k] for k in ("eventId", "trackId", "playedAt")}
            for x in catalog_items(HISTORY, token)}


def recover(round_number, owner, tokens, ids, scans, confirmed, changes):
    control("start", round_number, "fault")
    expected = [{event["eventId"]: event for row in member for event in row["events"]} for member in confirmed]
    pending = [event_batch(i, 9001, ids) for i in range(2)]
    sent = []
    with closing(connection()) as alice, closing(connection()) as bob:
        for i, conn in enumerate((alice, bob)):
            anchor = event_batch(i, 9000, ids)
            write_batch(conn, tokens[i], anchor)
            report("recovery-anchor-receipt", member=i, events=anchor, done=time.monotonic())
            expected[i].update((x["eventId"], x) for x in anchor)
        wal = control("sample")["walBytes"]
        if not wal:
            raise AssertionError("故障注入时 WAL 为空")
        for i, conn in enumerate((alice, bob)):
            conn.request("POST", HISTORY, json.dumps({"events": pending[i]}), {
                "Authorization": "Bearer " + tokens[i], "Content-Type": "application/json",
            })
            sent.append(time.monotonic())
        crashed = time.monotonic()
        control("stop", True)
        report("recovery-sigkill", requested=crashed, exited=time.monotonic(), walBytes=wal)
        for i, when in enumerate(sent):
            report("recovery-pending-sent", member=i, events=pending[i], sent=when)
    ready = control("start", round_number, "recover")
    replay_counts = []
    for i in range(2):
        data = history(tokens[i])
        found = {x["eventId"]: x for x in pending[i] if x["eventId"] in data}
        with (EVIDENCE / f"round-{round_number}-recovery-member-{i}.json").open("x") as stream:
            json.dump(dict(firstReadback=data, confirmed=expected[i], pending=pending[i]), stream)
        check(len(found) in (0, len(pending[i])), True, "未读回执批次保持原子性")
        check(data, expected[i] | found, "逐项回读已确认及在途清单")
        with closing(connection()) as conn:
            write_batch(conn, tokens[i], pending[i], len(found))
            write_batch(conn, tokens[i], pending[i], len(pending[i]))
            write_batch(conn, tokens[i], next(iter(confirmed[i]))["events"], 4)
        report("recovery-replays", member=i, firstAccepted=len(pending[i]) - len(found),
               firstDeduplicated=len(found), secondDeduplicated=len(pending[i]), priorDeduplicated=4)
        expected[i].update((x["eventId"], x) for x in pending[i])
        check(history(tokens[i]), expected[i], "重放后每个成员的完整清单")
        replay_counts.append(len(found))
    for scan in scans:
        check(api("GET", CATALOG + "/scans/" + scan["id"], owner), scan, "重启后扫描回执")
    tracks = list(catalog_items("/v1/catalog/tracks", tokens[0]))
    check([x["id"] for x in tracks[:BASE - 1]], ids[:-1], "重启后未变曲目身份和顺序")
    check([x["metadata"]["title"]["value"] for x in tracks[BASE - 1:]], [x.title for x in changes],
          "重启后新增曲目清单")
    with closing(sqlite3.connect(f"file:{LAB}/round-{round_number}/easymusic.db?mode=ro", uri=True)) as db:
        check(db.execute("PRAGMA integrity_check").fetchall(), [("ok",)], "SQLite 完整性")
        check(db.execute("PRAGMA foreign_key_check").fetchall(), [], "SQLite 外键完整性")
        indexes = [row[0] for row in db.execute(
            "SELECT name FROM sqlite_schema WHERE type = 'index' ORDER BY name")]
        schema = db.execute("PRAGMA user_version").fetchone()[0]
    report("recovery", signal="SIGKILL", walBytes=wal, readyMs=round(ready, 3),
           totalMs=ms(time.monotonic() - crashed), confirmed=[len(x) - 4 for x in expected],
           pendingCommitted=replay_counts, replayed=[len(x) for x in expected], integrity="ok",
           foreignKeys="ok", schema=schema, indexes=indexes)


def run_round(round_number, songs, changes):
    report("round", number=round_number)
    owner, tokens, ids, sources = setup(round_number, songs)
    with Sampler(round_number, "idle") as sampler:
        started = time.monotonic()
        pause_until(started + 60)
    report("idle", **sampler.summary(started, started + 60, 50_000_000))
    query_samples(tokens[0], ids)
    foreground(round_number, "routine", 1, tokens, ids, songs,
               lambda start: routine_queries(tokens[0], start, ids[0], ids))
    six_cold(owner, tokens, ids[20], songs[20].duration)
    foreground(round_number, "original", 20, tokens, ids, songs)
    control("stop")
    control("start", round_number, "combined")
    audio, details, resource_samples = foreground(
        round_number, "combined", 20, tokens, ids, songs,
        lambda start: combined_work(owner, tokens, ids, sources, changes, start))
    scans, traces, confirmed, transcodes = details
    overlap(audio, traces, confirmed, transcodes, resource_samples)
    control("stop")
    lines = (LAB / f"server-{round_number}-combined.jsonl").read_text().splitlines()
    stats = [record for line in lines if (record := json.loads(line)).get("msg") == "storage.writer_summary"]
    check(len(stats), 1, "组合负载写队列指标")
    report("writer", **stats[0])
    recover(round_number, owner, tokens, ids, scans, confirmed, changes)
    control("stop")
    report("round-complete", number=round_number)


def main():
    for _ in range(100):
        if (LAB / "control.sock").is_socket():
            break
        time.sleep(0.05)
    service = control("environment")
    outside = quota()
    check(service["quota"]["cpu.max"], "200000 100000", "服务 CPU 配额")
    check(service["quota"]["memory.max"], str(2 * 1024**3), "服务内存配额")
    check(service["quota"]["memory.swap.max"], "0", "服务交换空间")
    check((outside["cpu.max"], outside["memory.max"]), ("max 100000", "max"), "客户端独立配额")
    check(service["interfaces"], ["lo"], "容器网络隔离")
    report("environment", server=service, clientQuota=outside, python=sys.version.split()[0],
           linuxClock="CLOCK_MONOTONIC", network="shared isolated loopback")
    songs, changes = prepare()
    passed = 0
    for round_number in (1, 2, 3):
        try:
            run_round(round_number, songs, changes)
            passed += 1
        except Exception as error:
            report("failed", round=round_number, type=type(error).__name__, detail=str(error))
            import traceback
            traceback.print_exc()
            try:
                control("stop", True)
            except RuntimeError:
                pass
        finally:
            for song in changes:
                (MUSIC / str(song.index % 2) / song.path.name).unlink(missing_ok=True)
            for log in LAB.glob(f"server-{round_number}-*.jsonl"):
                shutil.copyfile(log, EVIDENCE / log.name)
    report("complete", measuredRounds=passed, expectedRounds=3)
    return passed != 3


if __name__ == "__main__":
    sys.exit(main())
