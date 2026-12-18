#!/bin/sh
set -eu
export GOMAXPROCS=2 GOMEMLIMIT=512MiB
export P0_BINARY="$(mktemp -d)/pure"
(cd server && CGO_ENABLED=0 go build -trimpath -o "$P0_BINARY" ./cmd/p0)
failed=0
python3 -u scripts/p0/bench_search.py > "$P0_BINARY.log" || failed=1
cat "$P0_BINARY.log"
python3 scripts/p0/evidence.py search "$P0_BINARY.log"
exit "$failed"
