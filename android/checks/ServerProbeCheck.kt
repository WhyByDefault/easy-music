import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.ServerProbeResult

fun main(args: Array<String>) {
    check(args.size == 2) { "用法: ServerProbeCheckKt <rawUrl> <expectedKind>" }
    val rawUrl = args[0]
    val expected = args[1]

    val parsed = ServerAddress.parse(rawUrl)
    if (expected == "invalid_address") {
        check(parsed is ServerAddressResult.Invalid) { "预期 invalid_address，实际 $parsed" }
        println("OK invalid_address: ${parsed.detail}")
        return
    }
    check(parsed is ServerAddressResult.Valid) { "地址解析失败: $parsed" }

    val prober = HttpServerProber(connectTimeoutMs = 4_000, readTimeoutMs = 4_000)
    val result = prober.probe(parsed.address, parsed.address.cleartextOriginKey)

    when (expected) {
        "compatible" -> {
            check(result is ServerProbeResult.Compatible) { "预期 compatible，实际 $result" }
            val s = result.server
            println("OK compatible api=${s.apiVersion} version=${s.serverVersion} audio=${s.audio} transcode=${s.transcode} relay=${s.relay}")
        }
        "certificate_error" -> {
            check(result is ServerProbeResult.Failure && result.error is ServerProbeError.CertificateError) {
                "预期 certificate_error，实际 $result"
            }
            println("OK certificate_error: ${result.error.detail}")
        }
        "unreachable" -> {
            check(result is ServerProbeResult.Failure && result.error is ServerProbeError.Unreachable) {
                "预期 unreachable，实际 $result"
            }
            println("OK unreachable: ${result.error.detail} reqId=${result.error.requestId ?: ""}")
        }
        "incompatible" -> {
            check(result is ServerProbeResult.Failure && result.error is ServerProbeError.Incompatible) {
                "预期 incompatible，实际 $result"
            }
            println("OK incompatible: ${result.error.detail}")
        }
        else -> error("未知 expectedKind: $expected")
    }
}
