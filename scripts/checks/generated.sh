#!/bin/sh
set -eu
cd server
[ "$(sqlc version)" = v1.31.1 ] || { echo '需要 sqlc v1.31.1'; exit 1; }
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
cp -R sqlc.yaml internal "$out/"
for module in catalog history; do
    mv "$out/internal/$module/queries" "$out/$module"
done
(cd "$out" && sqlc generate)
for module in catalog history; do
    diff -ru "$out/$module" "$out/internal/$module/queries"
done
