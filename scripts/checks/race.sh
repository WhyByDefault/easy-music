#!/bin/sh
set -eu
(cd server && CGO_ENABLED=1 go test -race ./... && CGO_ENABLED=1 go build -race -o bin/easymusic-race ./cmd/easymusic && CGO_ENABLED=1 go build -race -o bin/p0-race ./cmd/p0)
GORACE=halt_on_error=1 EASYMUSIC_BINARY=server/bin/easymusic-race GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p1 -v
GORACE=halt_on_error=1 P0_BINARY=server/bin/p0-race GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -v
(cd server && CGO_ENABLED=1 go build -race -tags sqlite_cgo,sqlite_fts5 -o bin/p0-cgo-race ./cmd/p0)
for suite in drivers history search; do
    GORACE=halt_on_error=1 P0_BINARY=server/bin/p0-cgo-race GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p0 -p "test_$suite.py" -v
done
