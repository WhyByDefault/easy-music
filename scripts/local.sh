#!/bin/sh
# 在子进程中启用项目已有工具，不下载或更改全局配置。
set -eu
cd "$(dirname "$0")/.."
export PATH="$PWD/tmp/tools/go/bin:$PWD/tmp/tools:$PATH"
export GOCACHE="$PWD/tmp/cache" GOMODCACHE="$PWD/tmp/modules" GOTOOLCHAIN=local
case "${1:-}" in
    --android|--prototype) exec sh scripts/checks/android.sh "$@" ;;
esac
if [ "${1:-}" = --contract ]; then
    shift
    exec sh scripts/contract/check.sh "$@"
fi
if [ "${1:-}" = --media ]; then
    shift
    exec sh scripts/p1/check-media.sh "$@"
fi

for tool in go sqlc python3 git; do
    command -v "$tool" >/dev/null || { echo "缺少 $tool" >&2; exit 1; }
done
go version
sqlc version
mkdir -p "$GOCACHE" "$GOMODCACHE"
if [ "$#" -eq 1 ] && [ "$1" = ./scripts/check.sh ]; then
    ./scripts/check.sh
    targets=$(python3 scripts/checks/android_scope.py)
    failed=""
    for target in $targets; do
        sh scripts/checks/android.sh "--$target" || failed="$failed --$target"
    done
    if [ -n "$failed" ]; then
        echo "本地专项检查失败：$failed" >&2
        exit 1
    fi
    exit 0
fi
if [ "$#" -gt 0 ]; then exec "$@"; fi
