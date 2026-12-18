#!/bin/sh
# 仅编译契约样例，使用现有 Kotlin 编译器和 Android SDK。
set -eu
platform="${ANDROID_HOME:?}/platforms/android-35/android.jar"
src_dir="${KOTLIN_SRC_DIR:-android/contract}"
out=$(dirname "$1")
target=$1
mode=${2:-}
if [ -n "${KOTLIN_LIB:-}" ]; then
    set -- "$KOTLIN_LIB"/kotlin-stdlib-[0-9]*.jar
    test "$#" -eq 1 && test -f "$1" || { echo "请检查 KOTLIN_LIB 中的 Kotlin 标准库" >&2; exit 1; }
    compiler() { java -cp "$KOTLIN_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect "$@"; }
    classpath="$platform:$1"
    runtime=
else
    compiler() { kotlinc "$@"; }
    classpath=$platform
    runtime=-include-runtime
    set --
fi
version=$(compiler -version 2>&1) || { echo "$version" >&2; exit 1; }
echo "$version"
echo "$version" | awk '
    $2 == "kotlinc-jvm" && $3 ~ /^2[.][0-9]+[.][0-9]+$/ {
        split($3, v, "[.]")
        ok = v[2] > 0 || v[3] >= 20
    }
    END { exit !ok }
' ||
    { echo "需要 Kotlin 2.x 稳定版，最低 2.0.20" >&2; exit 1; }
compiler $runtime -classpath "$classpath" "$src_dir"/*.kt -d "$out/client.jar"
test -s "$out/client.jar"
if [ "$mode" = --compile-only ]; then exit 0; fi
d8 --min-api 34 --lib "$platform" --output "$target" "$out/client.jar" "$@"
