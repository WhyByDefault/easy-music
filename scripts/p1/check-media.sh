#!/bin/sh
# 由 scripts/local.sh 调用，在本地离线镜像中验收正式服务。
set -eu

if [ "$#" -eq 0 ]; then
    set -- test_catalog test_uploads test_member_catalog test_original test_transcode test_first_play
fi

for tool in go docker; do
    command -v "$tool" >/dev/null || { echo "缺少 $tool" >&2; exit 1; }
done
image=${LAB_IMAGE:-easy-p0-lab:local}
image_info=$(docker image inspect --format '{{.Os}}/{{.Architecture}} {{.Id}}' -- "$image") || {
    echo "请检查 Docker 连接和本地镜像 ${image}，或用 LAB_IMAGE 指定实验镜像" >&2
    exit 1
}
platform=${image_info%% *}
image_id=${image_info#* }
case "$platform" in
    linux/arm64|linux/amd64) ;;
    *) echo "媒体验收需要 Linux arm64 或 amd64 镜像，当前为 $platform" >&2; exit 1 ;;
esac

mkdir -p tmp
scratch=$(mktemp -d "$PWD/tmp/p1-media.XXXXXX")
trap 'rm -f "$scratch/easymusic"; rmdir "$scratch"' EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

go version
echo "测试镜像 $image ($platform) $image_id"
GOOS=linux GOARCH="${platform#linux/}" CGO_ENABLED=0 GOPROXY=off \
    go -C server build -trimpath -o "$scratch/easymusic" ./cmd/easymusic

docker run --rm --pull never --network none --platform "$platform" --entrypoint sh -w /work \
    -v "$PWD/scripts:/work/scripts:ro" \
    -v "$scratch/easymusic:/work/easymusic:ro" \
    -e EASYMUSIC_BINARY=/work/easymusic -e PYTHONPATH=/work/scripts/p1 \
    -e PYTHONDONTWRITEBYTECODE=1 -e GOMAXPROCS=2 -e GOMEMLIMIT=512MiB \
    "$image_id" -eu -c '
        for tool in python3 ffmpeg ffprobe; do
            command -v "$tool" >/dev/null || { echo "测试镜像缺少 $tool" >&2; exit 1; }
        done
        python3 --version
        exec python3 -c "
import unittest

result = unittest.main(module=None, verbosity=2, exit=False).result
skipped = len(result.skipped)
print(f\"媒体验收执行 {result.testsRun - skipped} 项，跳过 {skipped} 项\", flush=True)
raise SystemExit(not result.wasSuccessful() or result.testsRun == 0 or skipped > 0)
" "$@"
    ' p1-media "$@"
