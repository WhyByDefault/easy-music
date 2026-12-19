#!/bin/sh
set -eu
(cd server && CGO_ENABLED=1 go test -race ./... && CGO_ENABLED=1 go build -race -o bin/easymusic-race ./cmd/easymusic)
GORACE=halt_on_error=1 EASYMUSIC_BINARY=server/bin/easymusic-race GOMAXPROCS=2 GOMEMLIMIT=512MiB python3 -m unittest discover -s scripts/p1 -v
