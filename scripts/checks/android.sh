#!/bin/sh
# 从 scripts/local.sh 进入。正式应用与样板独立构建，禁止自动安装或联网取依赖。
set -eu
case "$1" in
    --android) project=android ;;
    --prototype) project=prototypes/m0-h ;;
    *) exit 2 ;;
esac
test "$#" -eq 1 || { echo "用法：./scripts/local.sh --android 或 --prototype" >&2; exit 2; }
ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$ANDROID_HOME" ]; then
    for sdk in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "$HOME/Android/sdk" /usr/local/lib/android/sdk /opt/android-sdk; do
        if [ -r "$sdk/platforms/android-35/android.jar" ]; then ANDROID_HOME=$sdk; break; fi
    done
fi
export ANDROID_HOME
test -r "$ANDROID_HOME/platforms/android-35/android.jar" || { echo "需要 Android SDK Platform 35，请检查 ANDROID_HOME" >&2; exit 1; }
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
echo "本地检查 $project"
# 直接调用 Wrapper 已安装的发行包，避免启动器在处理 --offline 前下载。
dist="${GRADLE_USER_HOME:-$HOME/.gradle}/wrapper/dists/gradle-8.11.1-bin"
gradle=""
for cache in "$dist"/*; do
    if [ -f "$cache/gradle-8.11.1-bin.zip.ok" ] && [ -x "$cache/gradle-8.11.1/bin/gradle" ]; then
        gradle="$cache/gradle-8.11.1/bin/gradle"
        break
    fi
done
test -n "$gradle" || { echo "缺少 Gradle 8.11.1 离线缓存" >&2; exit 1; }
"$gradle" -p "$project" --offline :app:assembleDebug :app:lintDebug
if [ "$project" = android ]; then exit 0; fi

# 复用契约样例的 Kotlin 编译入口，将生产快照编解码与检查一起编译。
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
cp "$project/app/src/main/java/QueueSnapshot.kt" "$project/checks/QueueCheck.kt" "$out/"
if [ -z "${KOTLIN_LIB:-}" ] && ! command -v kotlinc >/dev/null; then
    for lib in "${GRADLE_USER_HOME:-$HOME/.gradle}"/wrapper/dists/gradle-8.11.1-bin/*/gradle-8.11.1/lib; do
        if [ -r "$lib/kotlin-compiler-embeddable-2.0.20.jar" ]; then
            export KOTLIN_LIB="$lib"
            break
        fi
    done
fi
KOTLIN_SRC_DIR="$out" sh scripts/contract/android.sh "$out/client.jar" --compile-only
java -cp "$out/client.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" QueueCheckKt
