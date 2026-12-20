import app.easymusic.android.catalog.HttpCatalogApiClient
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.HttpAudioStreamApiClient
import app.easymusic.android.playhistory.HttpPlayEventApiClient
import app.easymusic.android.security.ByteCipher
import app.easymusic.android.security.CleartextBlockedException
import app.easymusic.android.security.CleartextHostEvaluator
import app.easymusic.android.security.CleartextHostKind
import app.easymusic.android.security.CleartextHostPolicy
import app.easymusic.android.security.CleartextPolicy
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.HttpConnectionFactory
import app.easymusic.android.security.LogLevel
import app.easymusic.android.security.LogSink
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.SimpleJson
import app.easymusic.android.security.VariantCleartextPolicy
import app.easymusic.android.security.writeAtomicBytes
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerOnboardingState
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.HttpSessionApiClient
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SessionCoordinator
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

private class CleartextTestLogSink : LogSink {
    val lines = mutableListOf<String>()
    override fun log(level: LogLevel, tag: String, message: String) {
        synchronized(lines) { lines.add("[$level/$tag] $message") }
    }
}

private class CleartextNoopCipher : ByteCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray = plaintext.copyOf()
    override fun decrypt(ciphertext: ByteArray): ByteArray = ciphertext.copyOf()
}

private fun parseAddr(raw: String): ServerAddress =
    (ServerAddress.parse(raw) as ServerAddressResult.Valid).address

private val RELEASE_EVALUATOR: CleartextHostEvaluator = { kind ->
    when (kind) {
        CleartextHostKind.LOCAL_OR_PRIVATE -> CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION
        CleartextHostKind.PUBLIC_IP,
        CleartextHostKind.DISALLOWED_DOMAIN_OR_IP,
        -> CleartextHostPolicy.FORBIDDEN
    }
}

private val DEBUG_EVALUATOR: CleartextHostEvaluator = { kind ->
    when (kind) {
        CleartextHostKind.LOCAL_OR_PRIVATE -> CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION
        CleartextHostKind.PUBLIC_IP -> CleartextHostPolicy.REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION
        CleartextHostKind.DISALLOWED_DOMAIN_OR_IP -> CleartextHostPolicy.FORBIDDEN
    }
}

private fun testHostClassificationAndVariantPolicies() {
    // 1. 回环与私有局域网 IP + localhost：Release 与 Debug 均要求局域网显式确认
    val allowedLocalHosts = listOf(
        "localhost",
        "LOCALHOST",
        "127.0.0.1",
        "127.255.255.254",
        "10.0.0.1",
        "10.0.2.2",
        "10.255.255.254",
        "172.16.0.1",
        "172.31.255.254",
        "192.168.0.1",
        "192.168.255.254",
        "[::1]",
        "::1",
        "[fc00::1]",
        "[fd12:3456:789a::1]",
        "[fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff]",
    )
    for (host in allowedLocalHosts) {
        val kind = CleartextPolicy.classifyHost(host)
        check(kind == CleartextHostKind.LOCAL_OR_PRIVATE) { "预期 LOCAL_OR_PRIVATE: $host 实际 $kind" }
        check(RELEASE_EVALUATOR(kind) == CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION)
        check(DEBUG_EVALUATOR(kind) == CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION)
    }

    // 2. 有效公网 IPv4 / IPv6：Release 彻底禁止；Debug 需强风险确认
    val publicIps = listOf(
        "1.1.1.1",
        "8.8.8.8",
        "172.15.255.255",
        "172.32.0.1",
        "192.167.1.1",
        "192.169.1.1",
        "203.0.113.10",
        "[2001:db8::1]",
        "[2606:4700:4700::1111]",
    )
    for (host in publicIps) {
        val kind = CleartextPolicy.classifyHost(host)
        check(kind == CleartextHostKind.PUBLIC_IP) { "预期 PUBLIC_IP: $host 实际 $kind" }
        check(RELEASE_EVALUATOR(kind) == CleartextHostPolicy.FORBIDDEN) { "Release 必须禁止公网 IP: $host" }
        check(DEBUG_EVALUATOR(kind) == CleartextHostPolicy.REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION) {
            "Debug 必须要求公网 IP 强风险确认: $host"
        }
    }

    // 3. 域名、*.local、非常规编码 IP、保留段、IPv4-mapped IPv6：Release 与 Debug 均彻底禁止
    val alwaysForbidden = listOf(
        "example.com",
        "music.example.com",
        "nas.local",
        "localhost.localdomain",
        "localhost.",
        "0.0.0.0",
        "0.1.2.3",
        "100.64.0.1",
        "100.127.255.254",
        "169.254.169.254",
        "224.0.0.1",
        "240.0.0.1",
        "255.255.255.255",
        "0177.0.0.1",
        "010.0.0.1",
        "0x7f000001",
        "2130706433",
        "127.1",
        "[::]",
        "[fe80::1]",
        "[fe80::1%wlan0]",
        "[ff02::1]",
        "[::ffff:192.168.1.1]",
        "[::ffff:8.8.8.8]",
        "[::ffff:c0a8:0101]",
        "[fbff::1]",
        "[fe00::1]",
    )
    for (host in alwaysForbidden) {
        val kind = CleartextPolicy.classifyHost(host)
        check(kind == CleartextHostKind.DISALLOWED_DOMAIN_OR_IP) { "预期 DISALLOWED_DOMAIN_OR_IP: $host 实际 $kind" }
        check(RELEASE_EVALUATOR(kind) == CleartextHostPolicy.FORBIDDEN) { "Release 必须禁止: $host" }
        check(DEBUG_EVALUATOR(kind) == CleartextHostPolicy.FORBIDDEN) { "Debug 必须禁止: $host" }
    }
}

private fun testOnboardingStateReleaseVsDebug() {
    // Release：公网 IP、公网域名、nas.local 均直接拒绝，绝不弹确认框
    for (raw in listOf("http://1.1.1.1:8080", "http://[2001:db8::1]:8080", "http://example.com", "http://nas.local:8080")) {
        val decision = ServerOnboardingState(input = raw).submit(RELEASE_EVALUATOR)
        check(decision.addressToProbe == null) { "Release 不得探测 $raw" }
        check(decision.state.pendingCleartextConfirmation == null) { "Release 不得为 $raw 弹出确认框" }
        check(decision.state.error is ServerProbeError.InvalidAddress) { "Release 必须直接报错拒绝 $raw: ${decision.state.error}" }
    }

    // Release：私网 IP 弹出局域网确认框，确认后放行
    val lanFirst = ServerOnboardingState(input = "http://192.168.1.10:8080").submit(RELEASE_EVALUATOR)
    check(lanFirst.addressToProbe == null)
    check(lanFirst.state.pendingCleartextPolicy == CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION)
    val lanConfirmed = lanFirst.state.confirmCleartextAndSubmit(RELEASE_EVALUATOR)
    check(lanConfirmed.addressToProbe?.displayUrl == "http://192.168.1.10:8080")

    // Debug：公网 IP 弹出强风险确认框，确认后允许探测；域名/nas.local 依然直接拒绝
    val dbgPubFirst = ServerOnboardingState(input = "http://203.0.113.10:8080").submit(DEBUG_EVALUATOR)
    check(dbgPubFirst.addressToProbe == null)
    check(dbgPubFirst.state.pendingCleartextPolicy == CleartextHostPolicy.REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION)
    val dbgPubConfirmed = dbgPubFirst.state.confirmCleartextAndSubmit(DEBUG_EVALUATOR)
    check(dbgPubConfirmed.addressToProbe?.displayUrl == "http://203.0.113.10:8080")
    check(dbgPubConfirmed.state.confirmedCleartextOrigin == "http://203.0.113.10:8080")

    for (raw in listOf("http://example.com", "http://nas.local:8080")) {
        val dbgDomain = ServerOnboardingState(input = raw).submit(DEBUG_EVALUATOR)
        check(dbgDomain.addressToProbe == null && dbgDomain.state.pendingCleartextConfirmation == null)
        check(dbgDomain.state.error is ServerProbeError.InvalidAddress) { "Debug 仍必须禁止域名明文: $raw" }
    }
}

private fun testGatewayClientsProxyRedirectAndDns() {
    val backendHits = AtomicInteger(0)
    val proxyHits = AtomicInteger(0)

    val backend = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    backend.createContext("/v1/info") { ex ->
        backendHits.incrementAndGet()
        val body = """{"apiVersion":"v1","version":"0.1.0","audio":true,"transcode":false,"relay":false,"instanceId":"inst-local-1"}""".toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.responseHeaders.add("X-Request-Id", "req-local-info")
        ex.sendResponseHeaders(200, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }
    backend.createContext("/redirect/v1/info") { ex ->
        backendHits.incrementAndGet()
        ex.responseHeaders.add("Location", "http://example.com/v1/info")
        ex.sendResponseHeaders(302, -1)
        ex.close()
    }
    backend.createContext("/redirect/v1/auth/me") { ex ->
        backendHits.incrementAndGet()
        ex.responseHeaders.add("Location", "http://example.com/steal")
        ex.sendResponseHeaders(302, -1)
        ex.close()
    }
    backend.start()

    val sentinelProxy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    sentinelProxy.createContext("/") { ex ->
        proxyHits.incrementAndGet()
        ex.sendResponseHeaders(500, -1)
        ex.close()
    }
    sentinelProxy.start()

    val prevProxyHost = System.getProperty("http.proxyHost")
    val prevProxyPort = System.getProperty("http.proxyPort")
    val prevNonProxy = System.getProperty("http.nonProxyHosts")

    try {
        val localAddr = parseAddr("http://127.0.0.1:${backend.address.port}")
        val redirectAddr = parseAddr("http://127.0.0.1:${backend.address.port}/redirect")
        val publicIpAddr = parseAddr("http://1.1.1.1:8080")
        val publicDomainAddr = parseAddr("http://example.com")
        val localDomainAddr = parseAddr("http://nas.local:8080")

        val sink = CleartextTestLogSink()
        val logger = SanitizedLogger(sink)
        val proberRelease = HttpServerProber(cleartextEvaluator = RELEASE_EVALUATOR)
        val authClientRelease = HttpSessionApiClient(logger = logger, cleartextEvaluator = RELEASE_EVALUATOR)
        val catalogClientRelease = HttpCatalogApiClient(logger = logger, cleartextEvaluator = RELEASE_EVALUATOR)
        val streamClientRelease = HttpAudioStreamApiClient(logger = logger, cleartextEvaluator = RELEASE_EVALUATOR)
        val historyClientRelease = HttpPlayEventApiClient(cleartextEvaluator = RELEASE_EVALUATOR)

        // 1. 未确认的 127.0.0.1 在所有客户端均拦截且 0 发包
        val unconfirmedProbe = proberRelease.probe(localAddr, null)
        check(unconfirmedProbe is ServerProbeResult.Failure && unconfirmedProbe.error is ServerProbeError.InvalidAddress)
        val unconfirmedAuth = authClientRelease.me(localAddr, null, "tok")
        check(unconfirmedAuth is ApiCallResult.Failure && unconfirmedAuth.error is ApiError.TransportBlocked)
        val unconfirmedCatalog = catalogClientRelease.listTracks(localAddr, null, "tok")
        check(unconfirmedCatalog is ApiCallResult.Failure && unconfirmedCatalog.error is ApiError.TransportBlocked)
        val unconfirmedStream = streamClientRelease.probeAudio(localAddr, null, "tok", "a".repeat(64), AudioQuality.ORIGINAL)
        check(unconfirmedStream is ApiCallResult.Failure && unconfirmedStream.error is ApiError.TransportBlocked)
        val unconfirmedHistory = historyClientRelease.list(localAddr, null, "tok", 10, null)
        check(unconfirmedHistory is ApiCallResult.Failure && unconfirmedHistory.error is ApiError.TransportBlocked)
        check(backendHits.get() == 0) { "未确认明文绝不能发出任何网络请求" }

        // 2. Release 下即使伪造 cleartextConfirmedOrigin == cleartextOriginKey，公网 IP / 公网域名 / nas.local 仍被彻底拦截
        for (addr in listOf(publicIpAddr, publicDomainAddr, localDomainAddr)) {
            val probeRes = proberRelease.probe(addr, addr.cleartextOriginKey)
            check(probeRes is ServerProbeResult.Failure && probeRes.error is ServerProbeError.InvalidAddress) {
                "Release 探活必须拦截 ${addr.displayUrl}: $probeRes"
            }
            val authRes = authClientRelease.me(addr, addr.cleartextOriginKey, "tok")
            check(authRes is ApiCallResult.Failure && authRes.error is ApiError.TransportBlocked) {
                "Release 认证客户端必须拦截 ${addr.displayUrl}: $authRes"
            }
        }
        check(sink.lines.any { it.contains("code=cleartext_public_blocked") }) {
            "拦截公网明文应记录 cleartext_public_blocked: ${sink.lines}"
        }

        // 3. Debug 策略下：未确认公网 IP 仍拦截；确认公网 IP 允许通过策略校验（不抛出 CleartextBlockedException）；域名仍拦截
        check(CleartextPolicy.checkRequestAllowed(publicIpAddr, null, DEBUG_EVALUATOR)?.errorCode == CleartextPolicy.CODE_UNCONFIRMED)
        check(CleartextPolicy.checkRequestAllowed(publicIpAddr, publicIpAddr.cleartextOriginKey, DEBUG_EVALUATOR) == null)
        check(CleartextPolicy.checkRequestAllowed(publicDomainAddr, publicDomainAddr.cleartextOriginKey, DEBUG_EVALUATOR)?.errorCode == CleartextPolicy.CODE_PUBLIC_BLOCKED)
        check(CleartextPolicy.checkRequestAllowed(localDomainAddr, localDomainAddr.cleartextOriginKey, DEBUG_EVALUATOR)?.errorCode == CleartextPolicy.CODE_PUBLIC_BLOCKED)

        // 4. localhost 解析到公网 IP（模拟 DNS/hosts 污染）必须在连接前拦截
        val localhostAddr = parseAddr("http://localhost:${backend.address.port}")
        val poisonedResolver: (String) -> Array<InetAddress> = {
            arrayOf(InetAddress.getByAddress("localhost", byteArrayOf(8, 8, 8, 8)))
        }
        var blockedByDns = false
        try {
            HttpConnectionFactory.open(
                address = localhostAddr,
                pathAndQuery = "/v1/info",
                cleartextConfirmedOrigin = localhostAddr.cleartextOriginKey,
                method = "GET",
                connectTimeoutMs = 2_000,
                readTimeoutMs = 2_000,
                evaluator = RELEASE_EVALUATOR,
                hostResolver = poisonedResolver,
            )
        } catch (e: CleartextBlockedException) {
            blockedByDns = e.errorCode == CleartextPolicy.CODE_PUBLIC_BLOCKED
        }
        check(blockedByDns) { "localhost 解析为公网 IP 时必须被拦截" }

        // 5. 系统 HTTP 代理隔离：开启 http.proxyHost 指向本地哨兵代理，已确认的局域网 HTTP 必须直连后台且哨兵代理 0 命中
        System.setProperty("http.proxyHost", "127.0.0.1")
        System.setProperty("http.proxyPort", sentinelProxy.address.port.toString())
        System.setProperty("http.nonProxyHosts", "")

        val directConn = HttpConnectionFactory.open(
            address = localAddr,
            pathAndQuery = "/v1/info",
            cleartextConfirmedOrigin = localAddr.cleartextOriginKey,
            method = "GET",
            connectTimeoutMs = 2_000,
            readTimeoutMs = 2_000,
            evaluator = RELEASE_EVALUATOR,
        )
        try {
            val status = directConn.responseCode
            check(status == 200) { "已确认回环 HTTP 直连应返回 200，实际 $status" }
            check(!directConn.instanceFollowRedirects) { "必须强制关闭自动重定向" }
        } finally {
            directConn.disconnect()
        }
        check(proxyHits.get() == 0) { "明文 HTTP 必须强制 Proxy.NO_PROXY，哨兵代理命中应为 0，实际 ${proxyHits.get()}" }
        check(backendHits.get() == 1) { "后台应直连收到 1 次请求，实际 ${backendHits.get()}" }

        // 6. 302 重定向到公网 HTTP 必须拒绝跟随
        val redirectProbe = proberRelease.probe(redirectAddr, redirectAddr.cleartextOriginKey)
        check(redirectProbe is ServerProbeResult.Failure && redirectProbe.error is ServerProbeError.Incompatible) {
            "302 重定向必须被探活拒绝: $redirectProbe"
        }
        val redirectAuth = authClientRelease.me(redirectAddr, redirectAddr.cleartextOriginKey, "tok")
        check(redirectAuth is ApiCallResult.Failure && (redirectAuth.error as? ApiError.HttpFailure)?.code == "redirect_blocked") {
            "302 重定向必须返回 redirect_blocked: $redirectAuth"
        }
        check(proxyHits.get() == 0) { "重定向拦截过程不得命中代理" }
    } finally {
        if (prevProxyHost == null) System.clearProperty("http.proxyHost") else System.setProperty("http.proxyHost", prevProxyHost)
        if (prevProxyPort == null) System.clearProperty("http.proxyPort") else System.setProperty("http.proxyPort", prevProxyPort)
        if (prevNonProxy == null) System.clearProperty("http.nonProxyHosts") else System.setProperty("http.nonProxyHosts", prevNonProxy)
        backend.stop(0)
        sentinelProxy.stop(0)
    }
}

private fun testLegacyDiskPublicCleartextProfilePreservesOfflineDataButBlocksNetwork() {
    val tmp = Files.createTempDirectory("em_h2_legacy_profile_").toFile()
    try {
        val storage = PartitionStorage(tmp)
        val key = PartitionKey("inst_legacy_pub", "user_1")
        storage.writeDownloadPayload(key, "trk_offline", "offline-bytes".toByteArray())

        // 写入历史不合规公网明文配置
        val legacyProfiles = linkedMapOf<String, Any?>(
            "activeInstanceId" to "inst_legacy_pub",
            "servers" to listOf(
                linkedMapOf<String, Any?>(
                    "instanceId" to "inst_legacy_pub",
                    "displayUrl" to "http://1.1.1.1:8080",
                    "cleartextConfirmedOrigin" to "http://1.1.1.1:8080",
                    "serverVersion" to "0.1.0",
                    "audio" to true,
                    "transcode" to false,
                    "relay" to false,
                    "userId" to "user_1",
                    "username" to "alice",
                    "displayName" to "Alice",
                    "role" to "member",
                    "health" to "ACTIVE",
                )
            ),
        )
        writeAtomicBytes(File(tmp, "profiles.json"), SimpleJson.encode(legacyProfiles).toByteArray(Charsets.UTF_8))

        val logger = SanitizedLogger(CleartextTestLogSink())
        val coord = SessionCoordinator(
            rootDir = tmp,
            apiClient = HttpSessionApiClient(logger = logger, cleartextEvaluator = RELEASE_EVALUATOR),
            credentialStore = CredentialStore(tmp, CleartextNoopCipher(), logger),
            partitionStorage = storage,
            logger = logger,
            cleartextEvaluator = RELEASE_EVALUATOR,
        )
        val active = coord.currentSnapshot().activeServer
        check(active != null && active.instanceId == "inst_legacy_pub") { "历史配置应保留以便读取离线数据" }
        check(active.cleartextConfirmedOrigin == null) { "Release 加载历史公网明文配置必须撤销其确认状态" }
        check(coord.readActiveDownloadPayload("trk_offline")?.decodeToString() == "offline-bytes") {
            "历史离线下载数据不得被误删"
        }
        val reloginBlocked = coord.reloginServer("inst_legacy_pub", "alice", "SecretPass123!")
        check(reloginBlocked is LoginOutcome.Failure && reloginBlocked.detail.contains("HTTPS")) {
            "历史公网明文配置重登必须被阻断并提示升级 HTTPS: $reloginBlocked"
        }
    } finally {
        tmp.deleteRecursively()
    }
}

private fun testCompiledVariantDefault() {
    // 核对当前编译链接的 VariantCleartextPolicy 符合其预期语义（默认 run.sh 链接 Release 变体，禁止公网 IP）
    val pubPolicy = VariantCleartextPolicy.evaluateHost(CleartextHostKind.PUBLIC_IP)
    val lanPolicy = VariantCleartextPolicy.evaluateHost(CleartextHostKind.LOCAL_OR_PRIVATE)
    val domainPolicy = VariantCleartextPolicy.evaluateHost(CleartextHostKind.DISALLOWED_DOMAIN_OR_IP)
    check(lanPolicy == CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION)
    check(domainPolicy == CleartextHostPolicy.FORBIDDEN)
    check(pubPolicy == CleartextHostPolicy.FORBIDDEN || pubPolicy == CleartextHostPolicy.REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION)
}

fun main(args: Array<String>) {
    testHostClassificationAndVariantPolicies()
    testOnboardingStateReleaseVsDebug()
    testGatewayClientsProxyRedirectAndDns()
    testLegacyDiskPublicCleartextProfilePreservesOfflineDataButBlocksNetwork()
    testCompiledVariantDefault()

    val expectedVariant = args.firstOrNull()
    if (expectedVariant == "--expect-release") {
        check(VariantCleartextPolicy.evaluateHost(CleartextHostKind.PUBLIC_IP) == CleartextHostPolicy.FORBIDDEN) {
            "Release 变体源码集必须彻底禁止公网 IP 明文"
        }
    } else if (expectedVariant == "--expect-debug") {
        check(
            VariantCleartextPolicy.evaluateHost(CleartextHostKind.PUBLIC_IP) ==
                CleartextHostPolicy.REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION
        ) {
            "Debug 变体源码集必须要求公网 IP 强风险确认"
        }
    }
    println("CleartextPolicyCheck 通过${expectedVariant?.let { " ($it)" } ?: ""}")
}
