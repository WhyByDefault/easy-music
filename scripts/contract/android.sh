#!/bin/sh
# 仅编译契约样例，使用现有 Kotlin 编译器和 Android SDK。
set -eu
platform="${ANDROID_HOME:?}/platforms/android-35/android.jar"
out=$(dirname "$1")
set -- "$1" "${KOTLIN_LIB:?}"/kotlin-stdlib-[0-9]*.jar
test "$#" -eq 2 && test -f "$2" || { echo "请提供唯一的 Kotlin 标准库" >&2; exit 1; }
java -cp "$KOTLIN_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$platform:$2" android/contract/*.kt -d "$out/client.jar"
d8 --min-api 34 --lib "$platform" --output "$1" "$out/client.jar" "$2"
