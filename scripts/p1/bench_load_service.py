"""在受限容器内启动正式进程，通过私有 Unix 套接字控制生命周期。"""

import http.client
import json
import os
from pathlib import Path
import socketserver
import subprocess
import time

from test_bootstrap import clean_env

LAB = Path("/lab")
GROUP = Path("/sys/fs/cgroup")
PORT = 18766


def counters(path):
    return {key: int(value) for key, value in (line.split() for line in path.read_text().splitlines())}


def quota():
    return {name: (GROUP / name).read_text().strip()
            for name in ("cpu.max", "memory.max", "memory.swap.max", "cpuset.cpus.effective")}


def sample(pid, data, detail):
    row = {"time": time.monotonic(), "rss": 0, "ffmpegRss": 0, "ffprobeRss": 0, "encoders": []}
    for process in Path("/proc").iterdir():
        if not process.name.isdecimal():
            continue
        try:
            name = (process / "comm").read_text().strip()
            if process.name != str(pid) and name not in ("ffmpeg", "ffprobe"):
                continue
            stat = (process / "status").read_text()
            rss = next((int(s.split()[1]) * 1024 for s in stat.splitlines() if s.startswith("VmRSS:")), 0)
            if name == "ffmpeg":
                row["ffmpegRss"] += rss
                args = (process / "cmdline").read_bytes().split(b"\0")
                if b"aac" in args:
                    row["encoders"].append(int(process.name))
            elif name == "ffprobe":
                row["ffprobeRss"] += rss
            else:
                row["rss"] = rss
        except (FileNotFoundError, ProcessLookupError):
            continue
    row["combinedRss"] = row["rss"] + row["ffmpegRss"]
    wal = data / "easymusic.db-wal"
    try:
        row["walBytes"] = wal.stat().st_size
    except FileNotFoundError:
        row["walBytes"] = 0
    if detail:
        row.update(cpu=counters(GROUP / "cpu.stat"), memory=int((GROUP / "memory.current").read_text()),
                   memoryEvents=counters(GROUP / "memory.events"), io=(GROUP / "io.stat").read_text())
    return row


class Controller(socketserver.StreamRequestHandler):
    def handle(self):
        try:
            verb, *args = json.loads(self.rfile.readline())
            result = getattr(self.server, "do_" + verb)(*args)
            msg = {"result": result}
        except Exception as error:
            msg = {"error": str(error)}
        self.wfile.write(json.dumps(msg).encode() + b"\n")


class Service(socketserver.UnixStreamServer):
    process = None

    def do_environment(self):
        return {"quota": quota(), "group": Path("/proc/self/cgroup").read_text().strip(),
                "interfaces": sorted(p.name for p in Path("/sys/class/net").iterdir()),
                "kernel": os.uname().release, "architecture": os.uname().machine,
                "storage": subprocess.check_output(["stat", "-f", "-c", "%T", str(LAB)], text=True).strip(),
                "ffmpeg": subprocess.check_output(["ffmpeg", "-version"], text=True).splitlines()[0],
                "ffprobe": subprocess.check_output(["ffprobe", "-version"], text=True).splitlines()[0]}

    def do_start(self, round_number, phase):
        if self.process is not None:
            raise RuntimeError("正式服务已启动")
        self.data = LAB / f"round-{round_number}"
        self.data.mkdir(exist_ok=True)
        self.log_path = LAB / f"server-{round_number}-{phase}.jsonl"
        env = clean_env({
            "EASYMUSIC_DATA_DIR": str(self.data), "EASYMUSIC_PORT": str(PORT),
            "EASYMUSIC_ALLOWED_SOURCE_ROOTS": str(LAB / "music"),
            "EASYMUSIC_LOG_LEVEL": "debug", "EASYMUSIC_TRANSCODE_ENABLED": "true",
            "EASYMUSIC_TRANSCODE_MAX_JOBS": "2",
            "EASYMUSIC_FFMPEG_PATH": "/work/scripts/p1/bench-load-ffmpeg.sh",
        })
        with self.log_path.open("xb") as log:
            started = time.monotonic()
            self.process = subprocess.Popen(["/easymusic"], env=env, stdout=subprocess.DEVNULL, stderr=log)
        conn = http.client.HTTPConnection("127.0.0.1", PORT, timeout=1)
        try:
            while time.monotonic() - started < 15 and self.process.poll() is None:
                try:
                    conn.request("GET", "/v1/health")
                    response = conn.getresponse()
                    if response.status == 200 and json.loads(response.read()) == {"ready": True}:
                        return (time.monotonic() - started) * 1000
                except OSError:
                    conn.close()
                time.sleep(0.002)
        finally:
            conn.close()
        raise RuntimeError("正式服务启动至就绪失败")

    def do_sample(self, detail=False):
        return sample(self.process.pid, self.data, detail)

    def do_stop(self, crash=False):
        if crash:
            self.process.kill()
        else:
            self.process.terminate()
        expected = -9 if crash else 0
        actual = self.process.wait(15)
        self.process = None
        if actual != expected:
            raise RuntimeError(f"正式服务退出码 {actual}，预期 {expected}")


if __name__ == "__main__":
    with Service(str(LAB / "control.sock"), Controller) as service:
        service.serve_forever()
