#!/bin/sh
# 运行正式 Android 客户端的纯领域检查（复用项目已有 Kotlin 编译器与 Android SDK 35）。
set -eu
ROOT_DIR=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT_DIR"

ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$ANDROID_HOME" ]; then
    for sdk in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "$HOME/Android/sdk" /usr/local/lib/android/sdk /opt/android-sdk; do
        if [ -r "$sdk/platforms/android-35/android.jar" ]; then ANDROID_HOME=$sdk; break; fi
    done
fi
export ANDROID_HOME
test -r "$ANDROID_HOME/platforms/android-35/android.jar" || { echo "需要 Android SDK Platform 35，请检查 ANDROID_HOME" >&2; exit 1; }

if [ -z "${KOTLIN_LIB:-}" ] && ! command -v kotlinc >/dev/null 2>&1; then
    for lib in "${GRADLE_USER_HOME:-$HOME/.gradle}"/wrapper/dists/gradle-8.11.1-bin/*/gradle-8.11.1/lib; do
        if [ -r "$lib/kotlin-compiler-embeddable-2.0.20.jar" ]; then
            export KOTLIN_LIB="$lib"
            break
        fi
    done
fi

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
cp android/contract/Wire.kt \
    android/app/src/main/kotlin/app/easymusic/android/server/ServerAddress.kt \
    android/app/src/main/kotlin/app/easymusic/android/server/ServerCompatibility.kt \
    android/app/src/main/kotlin/app/easymusic/android/server/ServerOnboardingState.kt \
    android/app/src/main/kotlin/app/easymusic/android/server/ServerProber.kt \
    android/app/src/main/kotlin/app/easymusic/android/security/SanitizedLogger.kt \
    android/app/src/main/kotlin/app/easymusic/android/security/SimpleJson.kt \
    android/app/src/main/kotlin/app/easymusic/android/security/AtomicFileIO.kt \
    android/app/src/main/kotlin/app/easymusic/android/security/CredentialCipher.kt \
    android/app/src/main/kotlin/app/easymusic/android/security/CredentialStore.kt \
    android/app/src/main/kotlin/app/easymusic/android/partition/AccountPartition.kt \
    android/app/src/main/kotlin/app/easymusic/android/session/AuthApiClient.kt \
    android/app/src/main/kotlin/app/easymusic/android/session/SessionCoordinator.kt \
    android/app/src/main/kotlin/app/easymusic/android/catalog/CatalogModels.kt \
    android/app/src/main/kotlin/app/easymusic/android/catalog/CatalogApiClient.kt \
    android/app/src/main/kotlin/app/easymusic/android/catalog/CatalogBrowser.kt \
    android/app/src/main/kotlin/app/easymusic/android/lyrics/PlaybackLyrics.kt \
    android/app/src/main/kotlin/app/easymusic/android/reconnect/BackendIdentityVerifier.kt \
    android/app/src/main/kotlin/app/easymusic/android/playhistory/PlayEventApiClient.kt \
    android/app/src/main/kotlin/app/easymusic/android/playhistory/PlayEventCoordinator.kt \
    android/app/src/main/kotlin/app/easymusic/android/playback/AudioQuality.kt \
    android/app/src/main/kotlin/app/easymusic/android/playback/AudioStreamApiClient.kt \
    android/app/src/main/kotlin/app/easymusic/android/playback/PlaybackController.kt \
    android/app/src/main/kotlin/app/easymusic/android/playback/PlaybackEventSampler.kt \
    android/app/src/main/kotlin/app/easymusic/android/playback/PlaybackQueue.kt \
    android/app/src/main/kotlin/app/easymusic/android/playback/PlaybackStreamInput.kt \
    android/checks/AndroidMediaPlayerEngine.kt \
    android/checks/ServerAddressCheck.kt \
    android/checks/ServerOnboardingCheck.kt \
    android/checks/MultiServerSessionCheck.kt \
    android/checks/AccountManagementCheck.kt \
    android/checks/CatalogBrowseCheck.kt \
    android/checks/LyricsCheck.kt \
    android/checks/PlaybackQualityCheck.kt \
    android/checks/PlayEventOutboxCheck.kt \
    android/checks/PlaybackEventSamplerCheck.kt \
    android/app/src/main/kotlin/app/easymusic/android/downloads/DownloadCoordinator.kt \
    android/app/src/main/kotlin/app/easymusic/android/downloads/DownloadStorage.kt \
    android/app/src/main/kotlin/app/easymusic/android/reconnect/ReconnectCoordinator.kt \
    android/checks/ReconnectCheck.kt \
    android/checks/DownloadCheck.kt \
    "$out/"
KOTLIN_SRC_DIR="$out" sh scripts/contract/android.sh "$out/client.jar" --compile-only
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" ServerAddressCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" ServerOnboardingCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" MultiServerSessionCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" AccountManagementCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" CatalogBrowseCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" LyricsCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" PlaybackQualityCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" PlaybackEventSamplerCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" DownloadCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" PlayEventOutboxCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" ReconnectCheckKt
