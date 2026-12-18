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
ts_version=$(tsc --version)
echo "$ts_version"
[ "$ts_version" = "Version 5.9.3" ] || fail "需要 TypeScript 5.9.3，当前为 $ts_version"

ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$ANDROID_HOME" ]; then
    case "$(uname -s)" in
        Darwin) ANDROID_HOME="$HOME/Library/Android/sdk" ;;
        Linux)
            for sdk in "$HOME/Android/Sdk" "$HOME/Android/sdk" /usr/local/lib/android/sdk /opt/android-sdk; do
                if [ -r "$sdk/platforms/android-35/android.jar" ]; then ANDROID_HOME=$sdk; break; fi
            done ;;
    esac
fi
export ANDROID_HOME
[ -n "$ANDROID_HOME" ] && [ -r "$ANDROID_HOME/platforms/android-35/android.jar" ] ||
    fail "请检查 ANDROID_HOME 和 Android SDK Platform 35"
PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/35.0.1:$PATH"
if [ -n "${JAVA_HOME:-}" ]; then
    [ -x "$JAVA_HOME/bin/java" ] && [ -x "$JAVA_HOME/bin/javac" ] || fail "请检查 JAVA_HOME 和 JDK 21"
    PATH="$JAVA_HOME/bin:$PATH"
fi
javac_version=$(javac -version 2>&1) && java_version=$(java -version 2>&1) || fail "需要 JDK 21"
echo "$javac_version"
echo "$java_version"
echo "$javac_version" | grep -Eq '^javac 21([.]|$)' &&
    echo "$java_version" | grep -Eq '^(openjdk|java) version "21([.]|")' || fail "需要 JDK 21 的 java 和 javac"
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

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT

# 复杂契约夹具仅在临时目录生成并校验 TS/Kotlin 编译，绝不进入正式构建目录。
if [ -f admin/contract/sample.ts ] && [ -f scripts/contract/fixtures/complex_v1.json ]; then
    mkdir -p "$out/fixture"
    python3 scripts/contract/generate.py \
        --spec scripts/contract/fixtures/complex_v1.json \
        --baseline scripts/contract/fixtures/complex_v1.json \
        --out-dir "$out/fixture" \
        --fixture-layout \
        --targets ts,kt \
        --write
    cp scripts/contract/fixtures/sample.ts "$out/fixture/sample.ts"
    cp scripts/contract/fixtures/Sample.kt "$out/fixture/Sample.kt"
    tsc --strict --target es2022 --module esnext --moduleResolution bundler \
        --allowImportingTsExtensions --noEmit "$out/fixture"/*.ts
    KOTLIN_SRC_DIR="$out/fixture" sh scripts/contract/android.sh "$out/fixture.jar" --compile-only
fi

if [ "${1:-}" = --android ]; then
    command -v adb >/dev/null && command -v d8 >/dev/null || fail "模拟器验证需要 adb 和 d8"
    PYTHONPATH=scripts/p0:scripts/p1 exec python3 scripts/contract/smoke.py "$@"
fi

sh scripts/contract/android.sh "$out/sample.jar" --compile-only
if [ "${1:-}" = --smoke ]; then
    PYTHONPATH=scripts/p0:scripts/p1 python3 scripts/contract/smoke.py
fi
