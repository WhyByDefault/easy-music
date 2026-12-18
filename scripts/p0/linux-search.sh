#!/bin/sh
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
export P0_BINARY="$out/pure"
(cd server && CGO_ENABLED=0 go build -trimpath -o "$P0_BINARY" ./cmd/p0)
failed=0
python3 -u scripts/p0/bench_search.py > "$out/results" || failed=1
python3 scripts/p0/evidence.py search "$out/results"
exit "$failed"
