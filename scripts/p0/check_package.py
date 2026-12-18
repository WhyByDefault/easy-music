"""在无网络的单容器内请求回环地址。只使用临时合成样本和实验库。"""
import argparse
from contextlib import contextmanager
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import tempfile

from test_audio import sample

# Bash 将标准输入转到容器回环地址，无需发布端口或安装请求工具。
CLIENT = """
for ((i=0; i<100; i++)); do
    if { exec 3<>/dev/tcp/127.0.0.1/8080; } 2>/dev/null; then
        cat >&3 && cat <&3
        exit $?
    fi
    sleep .1
done
exit 1
"""


def docker(*args, data=None):
    return subprocess.check_output(["docker", *args], input=data, timeout=60)


def request(container, path, payload=None):
    body = json.dumps(payload).encode() if payload else b""
    method = "POST" if body else "GET"
    headers = (f"{method} {path} HTTP/1.0\r\nHost: localhost\r\nX-P0-Member: demo\r\n"
               f"Content-Type: application/json\r\nContent-Length: {len(body)}\r\n\r\n")
    response = docker("exec", "-i", container, "bash", "-c", CLIENT, data=headers.encode() + body)
    header, result = response.split(b"\r\n\r\n", 1)
    if header.split()[1] != b"200":
        raise RuntimeError(header)
    return result


@contextmanager
def service(options, mode):
    container = docker("run", "-d", *options, "-sample", "-jobs", "1", "-source", "/source",
                       "-data", "/data", "-store", mode, "-ffmpeg", "/usr/bin/ffmpeg",
                       "-ffprobe", "/usr/bin/ffprobe").decode().strip()
    try:
        if not json.loads(request(container, "/v1/health"))["ready"]:
            raise RuntimeError("未就绪")
        yield container
    finally:
        try:
            docker("stop", container)
        finally:
            docker("rm", "-f", container)


def verify(arch, root):
    source, data = root / "source", root / "data"
    source.mkdir()
    data.mkdir()
    data.chmod(0o777)
    path = source / "original.wav"
    original = sample(path)
    digest = sha256(original).hexdigest()
    options = ["--pull", "never", "--network", "none", "--platform", "linux/" + arch,
               "-v", f"{source}:/source:ro", "-v", f"{data}:/data", "easy-music-p0:v10-" + arch]
    for flag in ["-source", "-data"]:
        failed = subprocess.run(["docker", "run", "--rm", *options, "-sample", "-source", "/source",
                                 "-data", "/data", flag, "/missing"], capture_output=True, timeout=20)
        if failed.returncode != 1 or flag.encode() not in failed.stderr:
            raise RuntimeError(failed.stderr)
    tracks = [{"id": 1, "title": "合成样本"}]
    with service(options, "new") as cid:
        request(cid, "/v1/tracks", tracks)
        if b"<audio" not in request(cid, "/") or request(cid, "/v1/audio/1") != original:
            raise RuntimeError("页面或原音不匹配")
        encoded = request(cid, "/v1/audio/1?quality=128")
        codec = docker("exec", "-i", cid, "ffprobe", "-v", "error", "-show_entries",
                       "stream=codec_name", "-of", "csv=p=0", "-", data=encoded)
        if codec.strip() != b"aac":
            raise RuntimeError(codec)
        docker("exec", "-i", cid, "ffmpeg", "-v", "error", "-xerror", "-i", "-", "-f", "null", "-", data=encoded)
        print(arch, digest, len(encoded), docker("exec", cid, "cat", "/sys/fs/cgroup/memory.peak").strip())
    with service(options, "open") as cid:
        if json.loads(request(cid, "/v1/tracks"))["items"] != tracks:
            raise RuntimeError("重建后曲目丢失")
    if sha256(path.read_bytes()).hexdigest() != digest:
        raise RuntimeError("源文件发生变化")
    print(arch, "通过")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("arch", choices=["amd64", "arm64"])
    with tempfile.TemporaryDirectory() as directory:
        verify(parser.parse_args().arch, Path(directory))
