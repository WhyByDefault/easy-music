import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerOnboardingState
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.server.classifyProbeException
import app.easymusic.android.server.evaluateServiceInfo
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

private fun validAddress(raw: String): ServerAddress =
    (ServerAddress.parse(raw) as ServerAddressResult.Valid).address

fun main() {
    // 1. 兼容性判定：真实后台与独立兼容后台（缺省可选字段）
    val httpsAddr = validAddress("https://music.example:8443/proxy")
    val realResult = evaluateServiceInfo(
        httpsAddr,
        ServiceInfo(
            apiVersion = "v1",
            version = "0.1.0-dev",
            audio = true,
            transcode = true,
            relay = false,
            instanceId = "em_0123456789abcdef0123456789abcdef", favorites = null, playlists = null, playlistSubscriptions = null, playlistCopy = null,
        ),
    )
    check(realResult is ServerProbeResult.Compatible) { "真实后台应判兼容: $realResult" }
    check(realResult.server.apiVersion == "v1" && realResult.server.audio && realResult.server.transcode && !realResult.server.relay)
    check(realResult.server.instanceId == "em_0123456789abcdef0123456789abcdef")

    val minimalResult = evaluateServiceInfo(
        httpsAddr,
        ServiceInfo(apiVersion = "v1", version = "compat-1", audio = true, transcode = null, relay = null, instanceId = null, favorites = null, playlists = null, playlistSubscriptions = null, playlistCopy = null),
    )
    check(minimalResult is ServerProbeResult.Compatible) { "缺省可选能力的兼容后台应判兼容: $minimalResult" }
    check(!minimalResult.server.transcode && !minimalResult.server.relay && minimalResult.server.instanceId == null)

    val badVersion = evaluateServiceInfo(
        httpsAddr,
        ServiceInfo(apiVersion = "v2", version = "2.0.0", audio = true, transcode = true, relay = false, instanceId = null, favorites = null, playlists = null, playlistSubscriptions = null, playlistCopy = null),
        requestIdHeader = "req-v2",
    )
    check(badVersion is ServerProbeResult.Failure && badVersion.error is ServerProbeError.Incompatible)
    check(badVersion.error.requestId == "req-v2")

    val noAudio = evaluateServiceInfo(
        httpsAddr,
        ServiceInfo(apiVersion = "v1", version = "0.1.0", audio = false, transcode = false, relay = false, instanceId = null, favorites = null, playlists = null, playlistSubscriptions = null, playlistCopy = null),
    )
    check(noAudio is ServerProbeResult.Failure && noAudio.error is ServerProbeError.Incompatible)

    // 2. 异常分类：证书错误与不可达严格区分（含 TLS 握手期间网络超时/断连）
    check(classifyProbeException(SSLHandshakeException("cert invalid")) is ServerProbeError.CertificateError)
    check(classifyProbeException(SSLPeerUnverifiedException("host mismatch")) is ServerProbeError.CertificateError)
    val wrappedPeer = classifyProbeException(IOException("wrap", SSLPeerUnverifiedException("host mismatch")))
    check(wrappedPeer is ServerProbeError.CertificateError && wrappedPeer.detail.contains("主机名"))
    check(classifyProbeException(IOException("tls", CertificateException("expired"))) is ServerProbeError.CertificateError)
    check(classifyProbeException(SSLException("read timeout", SocketTimeoutException("timeout"))) is ServerProbeError.Unreachable)
    check(classifyProbeException(SSLHandshakeException("eof").apply { initCause(EOFException("closed")) }) is ServerProbeError.Unreachable)
    check(classifyProbeException(UnknownHostException("no host")) is ServerProbeError.Unreachable)
    check(classifyProbeException(ConnectException("refused")) is ServerProbeError.Unreachable)
    check(classifyProbeException(SocketTimeoutException("timeout")) is ServerProbeError.Unreachable)

    // 3. 首次安装状态机：无预置地址，错误保留输入，HTTP 明文按协议/主机/端口确认
    var state = ServerOnboardingState()
    check(state.input.isEmpty()) { "官方包不得预置后台地址" }

    // 无效地址保留输入
    state = state.onInputChange("not-a-url")
    val invalidAction = state.submit()
    state = invalidAction.state
    check(invalidAction.addressToProbe == null)
    check(state.input == "not-a-url")
    check(state.error is ServerProbeError.InvalidAddress)

    // HTTP 首次提交需要明文确认，不直接发请求
    state = state.onInputChange("http://192.168.1.10:8080/music")
    val httpFirst = state.submit()
    state = httpFirst.state
    check(httpFirst.addressToProbe == null)
    check(state.pendingCleartextConfirmation?.displayUrl == "http://192.168.1.10:8080/music")
    check(state.input == "http://192.168.1.10:8080/music")

    // 确认后开始探测
    val confirmed = state.confirmCleartextAndSubmit()
    state = confirmed.state
    check(confirmed.addressToProbe?.infoEndpoint() == "http://192.168.1.10:8080/music/v1/info")
    check(state.isProbing)
    check(state.pendingCleartextConfirmation == null)

    // 探测失败保留输入并允许直接重试（无需重复弹明文确认）
    state = state.onProbeResult(ServerProbeResult.Failure(ServerProbeError.Unreachable("无法连接服务器")))
    check(!state.isProbing)
    check(state.input == "http://192.168.1.10:8080/music")
    check(state.error is ServerProbeError.Unreachable)
    val retry = state.submit()
    check(retry.addressToProbe?.infoEndpoint() == "http://192.168.1.10:8080/music/v1/info")

    // 修改端口后必须重新确认明文风险
    state = state.onInputChange("http://192.168.1.10:9090/music")
    val changedPort = state.submit()
    check(changedPort.addressToProbe == null)
    check(changedPort.state.pendingCleartextConfirmation?.displayUrl == "http://192.168.1.10:9090/music")

    // HTTPS 探测成功后进入个人登录，返回修改时保留原输入
    state = state.onInputChange("https://music.example:8443/proxy")
    val httpsSubmit = state.submit()
    state = httpsSubmit.state
    check(httpsSubmit.addressToProbe?.infoEndpoint() == "https://music.example:8443/proxy/v1/info")
    val detected = DetectedServer(httpsAddr, "v1", "0.1.0-dev", audio = true, transcode = true, relay = false)
    state = state.onProbeResult(ServerProbeResult.Compatible(detected))
    check(!state.isProbing && state.error == null && state.detectedServer == detected)

    // 修改后台地址输入时必须清除旧 detectedServer，避免复用已探测的旧后台地址
    val changedAfterDetect = state.onInputChange("http://192.168.1.20:8080")
    check(changedAfterDetect.detectedServer == null) { "修改后台地址后必须清除旧 detectedServer" }

    state = state.editServer()
    check(state.detectedServer == null && state.input == "https://music.example:8443/proxy")

    println("ServerOnboardingCheck 通过")
}
