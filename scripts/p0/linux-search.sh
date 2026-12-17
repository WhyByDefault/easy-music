#!/bin/sh
set -eu
export GOMAXPROCS=2 GOMEMLIMIT=512MiB
export P0_BINARY="$(mktemp -d)/pure"
(cd server && CGO_ENABLED=0 go build -trimpath -o "$P0_BINARY" ./cmd/p0)
python3 -u scripts/p0/bench_search.py
