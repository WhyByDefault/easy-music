#!/bin/sh
# 在 Linux 官方 Go 构建环境内运行，测试数据写入容器临时目录。
set -eu
export GOMAXPROCS=2 GOMEMLIMIT=512MiB
out=$(mktemp -d)
cleanup() {
  if [ -f "$out/results" ]; then cat "$out/results" || true; fi
  rm -rf "$out"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
go version
gcc --version | head -1
python3 --version
(
  cd server
  CGO_ENABLED=0 go build -trimpath -o "$out/pure" ./cmd/p0
  CGO_ENABLED=1 go build -trimpath -tags sqlite_cgo,sqlite_fts5 -o "$out/cgo" ./cmd/p0
)
for variant in pure cgo; do
  P0_BINARY="$out/$variant" python3 -m unittest discover -s scripts/p0 -p test_drivers.py
done
failed=0
for variant in pure cgo cgo pure pure cgo; do
  P0_BINARY="$out/$variant" python3 scripts/p0/bench_drivers.py >> "$out/results" || failed=1
done
python3 scripts/p0/evidence.py drivers "$out/results"
exit "$failed"
