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
    CGO_ENABLED=1 go vet -tags sqlite_cgo,sqlite_fts5 ./...
    go test ./...
    CGO_ENABLED=0 go build -trimpath -o bin/easymusic ./cmd/easymusic
    CGO_ENABLED=0 go build -trimpath -o bin/p0 ./cmd/p0
)
EASYMUSIC_BINARY=server/bin/easymusic GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p1 -v
P0_BINARY=server/bin/p0 GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -v
(
    cd server
    CGO_ENABLED=1 go build -trimpath -tags sqlite_cgo,sqlite_fts5 -o bin/p0-cgo ./cmd/p0
)
P0_BINARY=server/bin/p0-cgo GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -p test_drivers.py -v
P0_BINARY=server/bin/p0-cgo GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -p test_history.py -v
P0_BINARY=server/bin/p0-cgo GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -p test_search.py -v
