package app.easymusic.android.security

/**
 * Release 变体明文策略：编译期不包含任何公网 IP 明文放行分支，
 * 仅允许 localhost 与回环/私有局域网 IP 字面量在用户显式确认后使用 HTTP。
 */
object VariantCleartextPolicy {
    fun evaluateHost(kind: CleartextHostKind): CleartextHostPolicy = when (kind) {
        CleartextHostKind.LOCAL_OR_PRIVATE -> CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION
        CleartextHostKind.PUBLIC_IP,
        CleartextHostKind.DISALLOWED_DOMAIN_OR_IP,
        -> CleartextHostPolicy.FORBIDDEN
    }
}
