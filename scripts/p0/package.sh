#!/bin/sh
# 从仓库根目录执行。构建上下文只包含本次生成的 Linux 程序。
set -eu
arch=${1:?需要 amd64 或 arm64}
case "$arch" in amd64|arm64) ;; *) exit 2 ;; esac
out=${2:?需要全新的输出目录}
mkdir "$out"
go version
docker version --format '{{.Server.Version}}'
binary=$(cd "$out" && pwd)/p0
(cd server && CGO_ENABLED=0 GOOS=linux GOARCH="$arch" go build -trimpath -buildvcs=false -o "$binary" ./cmd/p0)
chmod 755 "$out/p0"
python3 - "$out/p0" <<'PY'
from hashlib import sha256
from pathlib import Path
import sys
data = Path(sys.argv[1]).read_bytes()
print(len(data), sha256(data).hexdigest())
PY
image=easy-music-p0:v10-$arch
docker build --platform "linux/$arch" -f scripts/p0/Dockerfile -t "$image" "$out"
docker run --rm --network none --platform "linux/$arch" --entrypoint dpkg-query "$image" -W > "$out/packages.txt"
docker run --rm --network none --platform "linux/$arch" --entrypoint ffmpeg "$image" -version > "$out/ffmpeg.txt"
docker run --rm --network none --platform "linux/$arch" --entrypoint ffprobe "$image" -version > "$out/ffprobe.txt"
docker image inspect "$image" --format '{{.Architecture}} {{.Size}} {{.Id}}'
