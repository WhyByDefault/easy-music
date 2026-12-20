import app.easymusic.android.security.CleartextHostKind
import app.easymusic.android.security.CleartextHostPolicy
import app.easymusic.android.security.CleartextPolicy
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult

private fun expectValid(raw: String, expectedDisplay: String, expectedInfoUrl: String, expectedCleartextKey: String?) {
    val result = ServerAddress.parse(raw)
    check(result is ServerAddressResult.Valid) { "预期有效地址 [$raw]，实际为 $result" }
    val addr = result.address
    check(addr.displayUrl == expectedDisplay) { "displayUrl 不匹配: 预期 $expectedDisplay，实际 ${addr.displayUrl}" }
    check(addr.infoEndpoint() == expectedInfoUrl) { "infoEndpoint 不匹配: 预期 $expectedInfoUrl，实际 ${addr.infoEndpoint()}" }
    check(addr.cleartextOriginKey == expectedCleartextKey) {
        "cleartextOriginKey 不匹配: 预期 $expectedCleartextKey，实际 ${addr.cleartextOriginKey}"
    }
    check(addr.isCleartext == (expectedCleartextKey != null)) { "isCleartext 状态不一致" }
}

private fun expectInvalid(raw: String) {
    val result = ServerAddress.parse(raw)
    check(result is ServerAddressResult.Invalid) { "预期无效地址 [$raw]，实际为 $result" }
    check(result.detail.isNotBlank()) { "无效地址必须提供错误说明" }
}

fun main() {
    // 1. HTTPS 默认端口、显式端口、反向代理路径、尾斜杠与空白裁剪
    expectValid(
        "  HTTPS://Music.Example.COM/  ",
        "https://music.example.com",
        "https://music.example.com/v1/info",
        null,
    )
    expectValid(
        "https://music.example.com:8443/proxy/easymusic/",
        "https://music.example.com:8443/proxy/easymusic",
        "https://music.example.com:8443/proxy/easymusic/v1/info",
        null,
    )
    expectValid(
        "https://music.example.com:8443/proxy/easymusic///",
        "https://music.example.com:8443/proxy/easymusic",
        "https://music.example.com:8443/proxy/easymusic/v1/info",
        null,
    )

    // 2. HTTP 含端口与反向代理路径，验证明文确认键（按 scheme+host+effectivePort）
    expectValid(
        "http://127.0.0.1:8080/music",
        "http://127.0.0.1:8080/music",
        "http://127.0.0.1:8080/music/v1/info",
        "http://127.0.0.1:8080",
    )
    expectValid(
        "https://nas.local",
        "https://nas.local",
        "https://nas.local/v1/info",
        null,
    )
    // http://nas.local 语法合法，但在明文策略中必须作为非 localhost 域名严格拒绝（Release 与 Debug 均禁止）
    val nasLocalHttp = (ServerAddress.parse("http://nas.local") as ServerAddressResult.Valid).address
    check(CleartextPolicy.classifyHost(nasLocalHttp.host) == CleartextHostKind.DISALLOWED_DOMAIN_OR_IP) {
        "http://nas.local 必须归类为 DISALLOWED_DOMAIN_OR_IP"
    }
    check(CleartextPolicy.evaluate(nasLocalHttp) == CleartextHostPolicy.FORBIDDEN) {
        "http://nas.local 必须禁止明文 HTTP"
    }
    expectValid(
        "http://[::1]:18080/sub/path/",
        "http://[::1]:18080/sub/path",
        "http://[::1]:18080/sub/path/v1/info",
        "http://[::1]:18080",
    )

    // 3. 无效地址拒绝
    expectInvalid("")
    expectInvalid("   ")
    expectInvalid("music.example.com")
    expectInvalid("ftp://music.example.com")
    expectInvalid("https://")
    expectInvalid("https://user:pass@music.example.com")
    expectInvalid("https://music.example.com?token=1")
    expectInvalid("https://music.example.com#section")
    expectInvalid("https://music.example.com:0")
    expectInvalid("https://music.example.com:70000")
    expectInvalid("https://music.example.com:abc")
    expectInvalid("https://bad host/music")

    println("ServerAddressCheck 通过")
}
