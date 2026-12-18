"""物理扫描基准；与纯元数据检索分开，临时音频和实验库退出即清理。"""
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time

from service import BINARY, Service
from test_history import all_items, event


def media(*args):
    subprocess.run(["ffmpeg", "-v", "error", "-nostdin", *map(str, args)], check=True)


def manifest(root):
    return {p.relative_to(root).as_posix(): sha256(p.read_bytes()).hexdigest()
            for p in sorted(root.rglob("*")) if p.is_file()}


def prepare(root):
    for name, hz, duration in [("short.wav", 440, 1), ("long.wav", 660, 30), ("lossless.flac", 880, 1)]:
        media("-f", "lavfi", "-i", f"sine=frequency={hz}:duration={duration}", root / name)
    media("-i", root / "short.wav", "-c:a", "aac", "-b:a", "128k", root / "lossy.m4a")
    media("-i", root / "lossy.m4a", "-c:a", "copy", "-map_metadata", "-1", root / "remux.m4a")
    shutil.copyfile(root / "lossless.flac", root / "copy.flac")
    (root / "bad.flac").write_bytes(b"not audio")
    (root / "short.lrc").write_text("[00:00]风过合成山谷\n", encoding="utf-8")
    inputs = []
    for path in sorted(root.iterdir()):
        row = dict(name=path.name, bytes=path.stat().st_size, sha256=sha256(path.read_bytes()).hexdigest())
        if path.suffix != ".lrc" and path.name != "bad.flac":
            streams = json.loads(subprocess.check_output(["ffprobe", "-v", "error", "-show_streams",
                                                          "-of", "json", path]))["streams"]
            audio = next(s for s in streams if s["codec_type"] == "audio")
            row.update(codec=audio["codec_name"], seconds=float(audio["duration"]), channels=audio["channels"])
        inputs.append(row)
    return inputs


def timed(server, action, body=None):
    start = time.monotonic_ns()
    report = server.call("POST", "legacy/" + action, body)
    return report, (time.monotonic_ns()-start)/1e6


def run(round_number):
    with tempfile.TemporaryDirectory(prefix="easy-scan-benchmark-") as directory:
        root, data = Path(directory, "music"), Path(directory, "data")
        root.mkdir()
        data.mkdir()
        inputs = prepare(root)
        before = manifest(root)
        with Service(data, 0, "-store", "new", "-legacy", root) as server:
            report, preview_ms = timed(server, "preview")
            expected = dict(files=7, unique=4, duplicates=2, errors=1)
            if any(report[k] != v for k, v in expected.items()):
                raise AssertionError("物理扫描统计不符")
            if manifest(root) != before:
                raise AssertionError("预览修改了源文件")
            (root / "bad.flac").unlink()
            before = manifest(root)
            report, _ = timed(server, "preview")
            expected = dict(files=6, unique=4, duplicates=2, errors=0)
            confirmed, confirm_ms = timed(server, "confirm", {"token": report["token"]})
            if any(confirmed[k] != v for k, v in expected.items()):
                raise AssertionError("首次入库不符")
            # 曲目/事件实验表与扫描投影独立；并发只用来测共享写入调度。
            server.call("POST", "tracks", [dict(id=1, title="合成事件曲目")])
            barrier = threading.Barrier(2, timeout=10)
            wait = server.call("GET", "storage")["writerWaitNs"]
            wal = Path(data, "p0.db-wal")
            wal_before = wal.stat().st_size

            def scan():
                barrier.wait()
                return timed(server, "incremental")

            def events():
                barrier.wait()
                start = time.monotonic_ns()
                for i in range(1, 101):
                    if server.call("POST", "events", [event(i)]) != {"accepted": 1}:
                        raise AssertionError("事件回执不符")
                return (time.monotonic_ns()-start)/1e6

            with ThreadPoolExecutor(2) as pool:
                scan_future, events_future = pool.submit(scan), pool.submit(events)
                incremental, incremental_ms = scan_future.result()
                events_ms = events_future.result()
            if incremental["files"] != 6 or incremental["unique"] != 4:
                raise AssertionError("增量统计不符")
            stored = server.call("GET", "storage")
            wal_delta = wal.stat().st_size - wal_before
            if stored["integrity"] != "ok" or all_items(server, "events") != [event(i) for i in range(1, 101)]:
                raise AssertionError("提交回读失败")
            if manifest(root) != before:
                raise AssertionError("扫描修改了源文件")
            server.process.kill()
            server.process.wait(5)
        start = time.monotonic_ns()
        with Service(data, 0, "-store", "open", "-legacy", root) as restored:
            if (all_items(restored, "events") != [event(i) for i in range(1, 101)]
                    or restored.call("GET", "storage")["integrity"] != "ok"):
                raise AssertionError("异常退出恢复失败")
            recovery_ms = (time.monotonic_ns()-start)/1e6
        print(json.dumps(dict(round=round_number, binarySha256=sha256(BINARY.read_bytes()).hexdigest(),
                              inputs=inputs, physicalFiles=7, sidecars=1, fingerprints=4,
                              totalBytes=sum(r["bytes"] for r in inputs), previewMs=preview_ms,
                              confirmMs=confirm_ms, incrementalMs=incremental_ms,
                              eventWrites=100, eventErrors=0, eventsMs=events_ms,
                              overlapVerified=False,
                              writerWaitMs=(stored["writerWaitNs"]-wait)/1e6, walDelta=wal_delta,
                              recoveryMs=recovery_ms, integrity="ok", sourceUnchanged=True), ensure_ascii=False), flush=True)


if __name__ == "__main__":
    for i in (1, 2, 3):
        run(i)
