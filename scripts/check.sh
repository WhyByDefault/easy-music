#!/bin/sh
set -eu

cd "$(dirname "$0")/.."
python3 scripts/check_docs.py
python3 -m unittest discover -s scripts/checks -v
sh scripts/checks/generated.sh
python3 scripts/contract/generate.py
python3 -m unittest discover -s scripts/contract -v
(
    cd server
    go mod verify
    go vet ./...
    go test ./...
    CGO_ENABLED=0 go build -trimpath -o bin/easymusic ./cmd/easymusic
)
EASYMUSIC_BINARY=server/bin/easymusic GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p1 -v
