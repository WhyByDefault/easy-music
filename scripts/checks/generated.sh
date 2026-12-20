#!/bin/sh
set -eu
cd server
[ "$(sqlc version)" = v1.31.1 ] || { echo '需要 sqlc v1.31.1'; exit 1; }
# 即使漏掉的表尚未用于查询，也不能让生成检查静默跳过新版本。
for schema in internal/*/sql/*.up.sql; do
    awk -v file="$schema" '$1 == "-" && $2 == file { found=1 } END { exit !found }' sqlc.yaml || { echo "sqlc 缺少 $schema" >&2; exit 1; }
done
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
cp -R sqlc.yaml internal "$out/"
outputs='platform/queries auth/queries catalogscan/queries playhistory/queries favorites/queries playlist/queries'
for output in $outputs; do
    mv "$out/internal/$output" "$out/${output%/*}-${output##*/}"
done
(cd "$out" && sqlc generate)
for output in $outputs; do
    diff -ru "$out/${output%/*}-${output##*/}" "$out/internal/$output"
done
