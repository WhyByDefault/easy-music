package app.easymusic.android.security

/**
 * Debug 变体明文策略（仅限调试过渡）：
 * - 回环与私有局域网 IP、localhost：按地址显式确认后允许 HTTP；
 * - 有效公网 IPv4/IPv6 字面量：按地址显式确认强风险提示后允许 HTTP；
 * - 非 localhost 域名（含 *.local 与公网域名）与非法/保留 IP：一律禁止明文 HTTP。
 */
object VariantCleartextPolicy {
    fun evaluateHost(kind: CleartextHostKind): CleartextHostPolicy = when (kind) {
        CleartextHostKind.LOCAL_OR_PRIVATE -> CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION
        CleartextHostKind.PUBLIC_IP -> CleartextHostPolicy.REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION
        CleartextHostKind.DISALLOWED_DOMAIN_OR_IP -> CleartextHostPolicy.FORBIDDEN
    }
}
