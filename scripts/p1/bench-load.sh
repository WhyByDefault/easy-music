#!/bin/sh
# 在独立客户端容器和离线服务容器中运行 V23 全量基准。
set -eu
cd "$(dirname "$0")/../.."

if [ "$#" -ne 1 ]; then
    echo "用法：$0 tmp/新的证据目录" >&2
    exit 2
fi
case "$1" in
    tmp/?*) ;;
    *) echo "证据目录须位于项目 tmp/" >&2; exit 2 ;;
esac
case "${1#tmp/}" in
    .|..|*/*) echo "请指定 tmp/ 下的新目录" >&2; exit 2 ;;
esac
mkdir -p tmp
case "$(cd tmp && pwd -P)" in
    "$(pwd -P)/tmp") ;;
    *) echo "证据目录须位于项目 tmp/" >&2; exit 2 ;;
esac
mkdir -- "$1"
out=$(cd "$1" && pwd -P)

server=
client=
cleanup() {
    status=$?
    [ -z "$client" ] || docker rm -fv "$client" >/dev/null || status=1
    [ -z "$server" ] || docker rm -fv "$server" >/dev/null || status=1
    printf '%s\n' "$status" > "$out/exit-code"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

exec 2> "$out/driver.stderr"
image=${LAB_IMAGE:-easy-p0-lab:local}
platform=$(docker image inspect --format '{{.Os}}/{{.Architecture}}' -- "$image")
image_id=$(docker image inspect --format '{{.Id}}' -- "$image")
case "$platform" in
    linux/arm64|linux/amd64) ;;
    *) echo "V23 需要 Linux arm64 或 amd64 镜像" >&2; exit 1 ;;
esac
revision=$(git rev-parse HEAD)
snapshot="$out/source"
mkdir "$snapshot"
git archive --output="$out/source.tar" "$revision" server scripts/p1
tar -xf "$out/source.tar" -C "$snapshot"
./scripts/local.sh env GOOS=linux GOARCH="${platform#linux/}" CGO_ENABLED=0 GOPROXY=off \
    go -C "$snapshot/server" build -buildvcs=false -trimpath -o "$out/easymusic" ./cmd/easymusic \
    > "$out/build.stdout"
./scripts/local.sh go version -m "$out/easymusic" > "$out/build.txt"
shasum -a 256 "$out/easymusic" >> "$out/build.txt"
printf '%s\n' "$revision" > "$out/revision.txt"
shasum -a 256 "$out/source.tar" > "$out/source-sha256.txt"
printf '%s\n' "$platform $image_id" > "$out/image.txt"

server=$(docker run -d --pull never --network none --cpus 2 --memory 2g --memory-swap 2g \
    --platform "$platform" --entrypoint python3 -v /lab \
    -v "$snapshot/scripts/p1:/work/scripts/p1:ro" -v "$out/easymusic:/easymusic:ro" \
    -e PYTHONDONTWRITEBYTECODE=1 "$image_id" /work/scripts/p1/bench_load_service.py)
client=$(docker create --pull never --network "container:$server" --platform "$platform" \
    --volumes-from "$server" --entrypoint python3 -v "$out:/evidence" \
    -e PYTHONDONTWRITEBYTECODE=1 "$image_id" /work/scripts/p1/bench_load.py)
docker inspect --format '{{.HostConfig.NetworkMode}} {{.HostConfig.NanoCpus}} {{.HostConfig.Memory}} {{.HostConfig.MemorySwap}}' \
    "$server" "$client" > "$out/containers.txt"
status=0
docker start -a "$client" > "$out/run.jsonl" 2> "$out/client.stderr" || status=$?
docker logs "$server" > "$out/controller.stdout" 2> "$out/controller.stderr" || status=1
exit "$status"
