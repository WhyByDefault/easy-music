#!/bin/sh
# 在子进程中启用项目已有工具，不下载或更改全局配置。
set -eu
cd "$(dirname "$0")/.."
export PATH="$PWD/tmp/tools/go/bin:$PWD/tmp/tools:$PATH"
export GOCACHE="$PWD/tmp/cache" GOMODCACHE="$PWD/tmp/modules" GOTOOLCHAIN=local
if [ "${1:-}" = --contract ]; then
    shift
    exec sh scripts/contract/check.sh "$@"
fi
if [ "${1:-}" = --media ]; then
    shift
    exec sh scripts/p1/check-media.sh "$@"
fi

for tool in go sqlc python3 cc git; do
    command -v "$tool" >/dev/null || { echo "缺少 $tool" >&2; exit 1; }
done
go version
sqlc version
mkdir -p "$GOCACHE" "$GOMODCACHE"
if [ "$#" -gt 0 ]; then exec "$@"; fi
