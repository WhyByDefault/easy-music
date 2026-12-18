"""三轮构建测量：空编译缓存、增量构建和不复用结果的 Go 单测。"""
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time


def timed(command, env):
    start = time.monotonic_ns()
    subprocess.run(command, env=env, check=True, stdout=subprocess.DEVNULL)
    return (time.monotonic_ns()-start)/1e9


if __name__ == "__main__":
    version = subprocess.check_output(["go", "version"], text=True).strip()
    for i in (1, 2, 3):
        with tempfile.TemporaryDirectory(prefix="easy-build-benchmark-") as root:
            env = dict(os.environ, GOCACHE=str(Path(root, "cache")), CGO_ENABLED="0", GOPROXY="off")
            binary = Path(root, "p0")
            command = ["go", "-C", "server", "build", "-trimpath", "-o", str(binary), "./cmd/p0"]
            cold = timed(command, env)
            incremental = timed(command, env)
            tests = timed(["go", "-C", "server", "test", "-count=1", "./..."], env)
            print(json.dumps(dict(round=i, go=version, coldSeconds=cold,
                                  incrementalSeconds=incremental, testSeconds=tests,
                                  binaryBytes=binary.stat().st_size,
                                  binarySha256=sha256(binary.read_bytes()).hexdigest())), flush=True)
