#!/bin/sh
# 仅编译契约样例，使用现有 Kotlin 编译器和 Android SDK。
set -eu
platform="${ANDROID_HOME:?}/platforms/android-35/android.jar"
out=$(dirname "$1")
target=$1
mode=${2:-}
if [ -n "${KOTLIN_LIB:-}" ]; then
    set -- "$KOTLIN_LIB"/kotlin-stdlib-[0-9]*.jar
    test "$#" -eq 1 && test -f "$1" || { echo "请检查 KOTLIN_LIB 中的 Kotlin 标准库" >&2; exit 1; }
    java -cp "$KOTLIN_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -version \
        -no-stdlib -no-reflect -classpath "$platform:$1" android/contract/*.kt -d "$out/client.jar"
else
    kotlinc -version -classpath "$platform" -include-runtime android/contract/*.kt -d "$out/client.jar"
    set --
fi
test -s "$out/client.jar"
if [ "$mode" = --compile-only ]; then exit 0; fi
d8 --min-api 34 --lib "$platform" --output "$target" "$out/client.jar" "$@"
