#!/bin/sh
# 仅 CI 准备编译器。本地契约检查不下载工具。
set -eu
cd "${RUNNER_TEMP:?}"
digest=10e108c9cf7d5f2879053dff18515fb405abf2ccef63eaaf017d9c571687a1d3
archive=typescript-5.9.3.tgz
verify() {
    echo "$digest  $1" | sha256sum -c -
}
if [ ! -f "$archive" ] && [ -n "${RUNNER_TOOL_CACHE:-}" ] && [ -f "$RUNNER_TOOL_CACHE/$archive" ]; then
    cp "$RUNNER_TOOL_CACHE/$archive" "$archive"
fi
if [ ! -f "$archive" ] || ! verify "$archive"; then
    echo "TypeScript 5.9.3 缓存缺失或校验失败，重新下载" >&2
    curl -fsSL --retry 3 "https://registry.npmjs.org/typescript/-/$archive" -o "$archive.part" ||
        { echo "TypeScript 5.9.3 下载失败" >&2; exit 1; }
    verify "$archive.part" || { echo "TypeScript 5.9.3 摘要不符" >&2; exit 1; }
    mv "$archive.part" "$archive"
fi
mkdir typescript
tar -xzf "$archive" --strip-components=1 -C typescript
