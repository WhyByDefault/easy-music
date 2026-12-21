#!/bin/sh
# 运行正式 Android 客户端的纯领域检查与安全静态守卫（复用项目已有 Kotlin 编译器与 Android SDK 35）。
set -eu
ROOT_DIR=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT_DIR"

# 1. 安全静态源码与资源守卫（H2 & M2 防回归）
python3 - <<'PY'
import pathlib, re, sys

root = pathlib.Path(".")
main_kt = root / "android/app/src/main/kotlin"
release_dir = root / "android/app/src/release"
main_res_nsc = root / "android/app/src/main/res/xml/network_security_config.xml"
release_nsc = release_dir / "res/xml/network_security_config.xml"
debug_nsc = root / "android/app/src/debug/res/xml/network_security_config.xml"

errors = []

if main_res_nsc.exists():
    errors.append(f"不应保留共用 {main_res_nsc}，请按 debug/release 变体隔离配置")
if not release_nsc.is_file():
    errors.append(f"缺少 Release 网络安全配置: {release_nsc}")
if not debug_nsc.is_file():
    errors.append(f"缺少 Debug 网络安全配置: {debug_nsc}")

if release_nsc.is_file():
    import xml.etree.ElementTree as ET
    tree = ET.parse(release_nsc)
    nsc_root = tree.getroot()
    if nsc_root.find(".//debug-overrides") is not None:
        errors.append("Release network_security_config.xml 禁止包含 <debug-overrides>")
    cert_srcs = [el.attrib.get("src", "") for el in nsc_root.findall(".//certificates")]
    if any(src != "system" for src in cert_srcs) or "system" not in cert_srcs:
        errors.append(f"Release network_security_config.xml 必须且仅信任 system 根证书，实际: {cert_srcs}")

for kt in sorted(release_dir.rglob("*.kt")):
    text = kt.read_text(encoding="utf-8")
    if "REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION" in text:
        errors.append(f"Release 源码集不得包含公网 IP 明文放行策略: {kt}")

for kt in sorted(main_kt.rglob("*.kt")):
    text = kt.read_text(encoding="utf-8")
    if kt.name != "HttpConnectionFactory.kt":
        for pat, desc in (
            (r"\.openConnection\s*\(", "直接调用 openConnection（必须收口至 HttpConnectionFactory）"),
            (r"\b(?:java\.net\.)?(?:Socket|ServerSocket|DatagramSocket)\s*\(", "直接构造原始 Socket"),
            (r"\bDefaultHttpDataSource\b", "使用未受控的 DefaultHttpDataSource"),
            (r"\bWebView\b", "引入未受控的 WebView"),
        ):
            if re.search(pat, text):
                errors.append(f"{kt}: 禁止{desc}")
    if kt.name != "SanitizedLogger.kt":
        if re.search(r"\bandroid\.util\.Log\b|\bLog\.[dvie w]\s*\(", text):
            errors.append(f"{kt}: 禁止绕过 SanitizedLogger 直接调用 android.util.Log")

if errors:
    for err in errors:
        print(f"SECURITY GUARD FAILED: {err}", file=sys.stderr)
    sys.exit(1)
print("Android 安全静态守卫通过")
PY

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
    android/app/src/main/kotlin/app/easymusic/android/security/CleartextPolicy.kt \
    android/app/src/main/kotlin/app/easymusic/android/security/HttpConnectionFactory.kt \
    android/app/src/release/kotlin/app/easymusic/android/security/VariantCleartextPolicy.kt \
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
    android/app/src/main/kotlin/app/easymusic/android/catalog/CatalogPlayback.kt \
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
    android/checks/CleartextPolicyCheck.kt \
    android/checks/SanitizedLoggerCheck.kt \
    android/checks/MultiServerSessionCheck.kt \
    android/checks/AccountManagementCheck.kt \
    android/checks/CatalogBrowseCheck.kt \
    android/checks/LyricsCheck.kt \
    android/app/src/main/kotlin/app/easymusic/android/ui/HomeSelection.kt \
    android/app/src/main/kotlin/app/easymusic/android/ui/RecentTracks.kt \
    android/checks/HomeSelectionCheck.kt \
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
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" CleartextPolicyCheckKt --expect-release
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" SanitizedLoggerCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" MultiServerSessionCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" AccountManagementCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" CatalogBrowseCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" LyricsCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" HomeSelectionCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" PlaybackQualityCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" PlaybackEventSamplerCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" DownloadCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" PlayEventOutboxCheckKt
java -cp "$out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" ReconnectCheckKt

# 额外验证 Debug 变体源码集（VariantCleartextPolicy）行为
mkdir -p "$out/debug-out"
cp android/app/src/debug/kotlin/app/easymusic/android/security/VariantCleartextPolicy.kt "$out/VariantCleartextPolicy.kt"
KOTLIN_SRC_DIR="$out" sh scripts/contract/android.sh "$out/debug-out/client.jar" --compile-only
java -cp "$out/debug-out/client.jar:$ANDROID_HOME/platforms/android-35/android.jar${KOTLIN_LIB:+:$KOTLIN_LIB/*}" CleartextPolicyCheckKt --expect-debug
