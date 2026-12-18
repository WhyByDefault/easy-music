#!/bin/sh
# 从 scripts/local.sh 进入。只在本进程选择已有工具。
set -eu
fail() { echo "$1" >&2; exit 1; }

# Node 22.18 起可直接运行这里的 TypeScript 样例。
node_ready() {
    node -e 'const [major, minor] = process.versions.node.split(".").map(Number)
        process.exit(major >= 24 || (major === 22 && minor >= 18) ? 0 : 1)' 2>/dev/null
}
if ! node_ready; then
    for bin in "${FNM_DIR:-$HOME/.local/share/fnm}"/node-versions/v22.*/installation/bin \
               "${RUNNER_TOOL_CACHE:-/opt/hostedtoolcache}"/node/22.*/x64/bin; do
        [ -x "$bin/node" ] || continue
        PATH="$bin:$PATH"
        if node_ready; then break; fi
    done
    node_ready || fail "需要 Node.js 22.18+（22.x）或 24+，请检查 PATH"
fi
node --version
if [ -x tmp/tools/typescript/bin/tsc ]; then PATH="$PWD/tmp/tools/typescript/bin:$PATH"; fi
command -v tsc >/dev/null || fail "缺少 tsc，检查 PATH 或 tmp/tools/typescript/bin"
tsc --version

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
[ -r "$ANDROID_HOME/platforms/android-35/android.jar" ] || fail "请检查 ANDROID_HOME 和 Android SDK Platform 35"
if [ -n "${JAVA_HOME:-}" ]; then PATH="$JAVA_HOME/bin:$PATH"; fi
PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/35.0.1:$PATH"
command -v javac >/dev/null || fail "缺少 JDK，请检查 JAVA_HOME"
javac -version
if [ -z "${KOTLIN_LIB:-}" ] && ! command -v kotlinc >/dev/null; then
    for lib in "${GRADLE_USER_HOME:-$HOME/.gradle}"/wrapper/dists/gradle-8.11.1-bin/*/gradle-8.11.1/lib; do
        if [ -f "$lib/kotlin-compiler-embeddable-2.0.20.jar" ]; then
            export KOTLIN_LIB="$lib"
            break
        fi
    done
fi
if [ -z "${KOTLIN_LIB:-}" ]; then
    command -v kotlinc >/dev/null || fail "缺少 kotlinc，请检查 PATH 或指定 KOTLIN_LIB"
fi

case "$*" in
    ""|--smoke) ;;
    "--android "*) [ "$#" -eq 2 ] || fail "请提供模拟器序列号" ;;
    *) fail "用法：./scripts/local.sh --contract [--smoke | --android 模拟器序列号]" ;;
esac
tsc --strict --target es2022 --module esnext --moduleResolution bundler \
    --allowImportingTsExtensions --noEmit admin/contract/*.ts
if [ "${1:-}" = --android ]; then
    command -v adb >/dev/null && command -v d8 >/dev/null || fail "模拟器验证需要 adb 和 d8"
    PYTHONPATH=scripts/p0 exec python3 scripts/contract/smoke.py "$@"
fi
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
sh scripts/contract/android.sh "$out/sample.jar" --compile-only
if [ "${1:-}" = --smoke ]; then
    PYTHONPATH=scripts/p0 python3 scripts/contract/smoke.py
fi
