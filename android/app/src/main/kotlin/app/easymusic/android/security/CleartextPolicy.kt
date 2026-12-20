package app.easymusic.android.security

import app.easymusic.android.server.ServerAddress
import java.net.InetAddress

/**
 * 明文 HTTP 主机字面量分类结果（纯语法解析，绝不触发 DNS）。
 */
enum class CleartextHostKind {
    /** localhost 与回环/私有局域网 IP：127/8、10/8、172.16/12、192.168/16、::1、fc00::/7。 */
    LOCAL_OR_PRIVATE,

    /** 有效公网单播 IPv4/IPv6 字面量（非保留段、非 IPv4-mapped IPv6）。 */
    PUBLIC_IP,

    /** 非 localhost 域名（含公网域名与 *.local）、非常规 IP 编码或不可路由/保留地址。 */
    DISALLOWED_DOMAIN_OR_IP,
}

/**
 * 当前构建变体对指定明文主机的准入结论。
 */
enum class CleartextHostPolicy {
    /** 仅允许经用户按地址显式确认局域网明文风险后使用 HTTP。 */
    REQUIRE_LOCAL_CONFIRMATION,

    /** 仅限 Debug 变体过渡：允许经用户按地址显式确认公网明文强风险提示后使用 HTTP。 */
    REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION,

    /** 彻底禁止明文 HTTP，不得弹窗放行或发包。 */
    FORBIDDEN,
}

typealias CleartextHostEvaluator = (CleartextHostKind) -> CleartextHostPolicy

data class CleartextBlockReason(
    val errorCode: String,
    val detail: String,
)

/**
 * 统一明文 HTTP 准入策略：
 * - HTTPS 始终允许（TLS 校验交由系统默认根证书与主机名校验执行）；
 * - HTTP 仅按纯字面量分类，再交由变体策略对象（Release / Debug）判定；
 * - 即使命中允许类别，也必须匹配按 scheme://host:effectivePort 绑定的显式确认键。
 */
object CleartextPolicy {
    const val CODE_PUBLIC_BLOCKED = "cleartext_public_blocked"
    const val CODE_UNCONFIRMED = "cleartext_unconfirmed"

    fun classifyHost(rawHost: String): CleartextHostKind {
        val host = rawHost.trim().lowercase()
        if (host.isEmpty()) return CleartextHostKind.DISALLOWED_DOMAIN_OR_IP
        if (host == "localhost") return CleartextHostKind.LOCAL_OR_PRIVATE

        parseStrictIpv4(host)?.let { bytes ->
            return classifyIpv4(bytes)
        }
        parseStrictIpv6(host)?.let { bytes ->
            return classifyIpv6(bytes)
        }
        return CleartextHostKind.DISALLOWED_DOMAIN_OR_IP
    }

    fun evaluate(
        address: ServerAddress,
        evaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    ): CleartextHostPolicy {
        if (!address.isCleartext) return CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION
        return evaluator(classifyHost(address.host))
    }

    /**
     * 校验某次请求是否允许发出。返回 null 表示允许，否则返回阻断原因与稳定错误码。
     */
    fun checkRequestAllowed(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        evaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    ): CleartextBlockReason? {
        if (!address.isCleartext) return null
        val policy = evaluator(classifyHost(address.host))
        if (policy == CleartextHostPolicy.FORBIDDEN) {
            return CleartextBlockReason(
                errorCode = CODE_PUBLIC_BLOCKED,
                detail = forbiddenMessage(classifyHost(address.host)),
            )
        }
        if (cleartextConfirmedOrigin != address.cleartextOriginKey) {
            return CleartextBlockReason(
                errorCode = CODE_UNCONFIRMED,
                detail = "明文 HTTP 连接尚未针对当前协议、主机与端口确认，已阻止发送请求",
            )
        }
        return null
    }

    fun forbiddenMessage(kind: CleartextHostKind): String = when (kind) {
        CleartextHostKind.PUBLIC_IP ->
            "正式版禁止对公网 IP 使用明文 HTTP，请改用 HTTPS；仅回环与私有局域网 IP 允许在确认风险后使用 HTTP"
        CleartextHostKind.DISALLOWED_DOMAIN_OR_IP ->
            "禁止对域名（含公网域名与 .local）或保留地址使用明文 HTTP，请改用 HTTPS 或私有局域网 IP"
        CleartextHostKind.LOCAL_OR_PRIVATE ->
            "当前地址需要确认明文 HTTP 风险后才能继续"
    }

    fun isStrictLoopbackInetAddress(inetAddress: InetAddress): Boolean {
        val raw = inetAddress.address
        return when (raw.size) {
            4 -> (raw[0].toInt() and 0xFF) == 127
            16 -> {
                for (i in 0 until 15) {
                    if (raw[i].toInt() != 0) return false
                }
                raw[15].toInt() == 1
            }
            else -> false
        }
    }

    private fun classifyIpv4(bytes: ByteArray): CleartextHostKind {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            b0 == 127 -> CleartextHostKind.LOCAL_OR_PRIVATE
            b0 == 10 -> CleartextHostKind.LOCAL_OR_PRIVATE
            b0 == 172 && b1 in 16..31 -> CleartextHostKind.LOCAL_OR_PRIVATE
            b0 == 192 && b1 == 168 -> CleartextHostKind.LOCAL_OR_PRIVATE
            b0 == 0 -> CleartextHostKind.DISALLOWED_DOMAIN_OR_IP
            b0 == 100 && b1 in 64..127 -> CleartextHostKind.DISALLOWED_DOMAIN_OR_IP
            b0 == 169 && b1 == 254 -> CleartextHostKind.DISALLOWED_DOMAIN_OR_IP
            b0 >= 224 -> CleartextHostKind.DISALLOWED_DOMAIN_OR_IP
            else -> CleartextHostKind.PUBLIC_IP
        }
    }

    private fun classifyIpv6(bytes: ByteArray): CleartextHostKind {
        var isLoopback = true
        for (i in 0 until 15) {
            if (bytes[i].toInt() != 0) {
                isLoopback = false
                break
            }
        }
        if (isLoopback && bytes[15].toInt() == 1) {
            return CleartextHostKind.LOCAL_OR_PRIVATE
        }
        val b0 = bytes[0].toInt() and 0xFF
        if ((b0 and 0xFE) == 0xFC) {
            return CleartextHostKind.LOCAL_OR_PRIVATE
        }
        if ((b0 and 0xE0) == 0x20) {
            return CleartextHostKind.PUBLIC_IP
        }
        return CleartextHostKind.DISALLOWED_DOMAIN_OR_IP
    }

    /**
     * 严格十进制四段 IPv4 解析：拒绝八进制前导零、十六进制、单整数与简写形式。
     */
    internal fun parseStrictIpv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return null
            if (part.length > 1 && part[0] == '0') return null
            var value = 0
            for (ch in part) {
                if (ch !in '0'..'9') return null
                value = value * 10 + (ch - '0')
            }
            if (value > 255) return null
            out[i] = value.toByte()
        }
        return out
    }

    /**
     * 严格纯十六进制 IPv6 解析：剥离外层方括号，拒绝 zone id（%）与 IPv4-embedded/mapped 写法。
     */
    internal fun parseStrictIpv6(rawHost: String): ByteArray? {
        val inner = if (rawHost.startsWith("[") && rawHost.endsWith("]")) {
            rawHost.substring(1, rawHost.length - 1)
        } else {
            rawHost
        }
        if (inner.isEmpty() || !inner.contains(':')) return null
        if (inner.contains('%') || inner.contains('.') || inner.contains('[') || inner.contains(']')) {
            return null
        }

        val doubleColonIndex = inner.indexOf("::")
        val groups = ArrayList<Int>(8)
        if (doubleColonIndex >= 0) {
            if (inner.indexOf("::", doubleColonIndex + 2) >= 0) return null
            val leftStr = inner.substring(0, doubleColonIndex)
            val rightStr = inner.substring(doubleColonIndex + 2)
            val leftGroups = if (leftStr.isEmpty()) emptyList() else parseIpv6Hextets(leftStr) ?: return null
            val rightGroups = if (rightStr.isEmpty()) emptyList() else parseIpv6Hextets(rightStr) ?: return null
            val missing = 8 - (leftGroups.size + rightGroups.size)
            if (missing < 1) return null
            groups.addAll(leftGroups)
            repeat(missing) { groups.add(0) }
            groups.addAll(rightGroups)
        } else {
            val parsed = parseIpv6Hextets(inner) ?: return null
            if (parsed.size != 8) return null
            groups.addAll(parsed)
        }

        val out = ByteArray(16)
        for (i in 0 until 8) {
            val word = groups[i]
            out[i * 2] = ((word ushr 8) and 0xFF).toByte()
            out[i * 2 + 1] = (word and 0xFF).toByte()
        }
        return out
    }

    private fun parseIpv6Hextets(segment: String): List<Int>? {
        val parts = segment.split(':')
        val result = ArrayList<Int>(parts.size)
        for (part in parts) {
            if (part.isEmpty() || part.length > 4) return null
            var word = 0
            for (ch in part) {
                val digit = when (ch) {
                    in '0'..'9' -> ch - '0'
                    in 'a'..'f' -> ch - 'a' + 10
                    in 'A'..'F' -> ch - 'A' + 10
                    else -> return null
                }
                word = (word shl 4) or digit
            }
            result.add(word)
        }
        return result
    }
}
