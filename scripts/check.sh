#!/bin/sh
set -eu

cd "$(dirname "$0")/.."
python3 scripts/check_docs.py
(
    cd server
    go vet ./...
    go test ./...
    go build -trimpath -o bin/p0 ./cmd/p0
)
P0_BINARY=server/bin/p0 GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -v
