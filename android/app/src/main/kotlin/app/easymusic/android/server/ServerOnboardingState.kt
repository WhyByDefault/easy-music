package app.easymusic.android.server

import app.easymusic.android.security.CleartextHostEvaluator
import app.easymusic.android.security.CleartextHostPolicy
import app.easymusic.android.security.CleartextPolicy
import app.easymusic.android.security.VariantCleartextPolicy

data class ServerSubmitDecision(
    val state: ServerOnboardingState,
    val addressToProbe: ServerAddress? = null,
)

/**
 * 首次添加兼容后台的状态机：不预置任何后台地址，失败保留输入并可重试；
 * 明文 HTTP 受 CleartextPolicy 约束（Release 仅允许回环与私有局域网 IP 显式确认，禁止公网与域名明文；
 * Debug 额外允许有效公网 IP 强风险确认后过渡），确认键按协议/主机/端口绑定。
 */
data class ServerOnboardingState(
    val input: String = "",
    val confirmedCleartextOrigin: String? = null,
    val pendingCleartextConfirmation: ServerAddress? = null,
    val pendingCleartextPolicy: CleartextHostPolicy? = null,
    val isProbing: Boolean = false,
    val error: ServerProbeError? = null,
    val detectedServer: DetectedServer? = null,
) {
    fun onInputChange(newInput: String): ServerOnboardingState {
        val parsed = ServerAddress.parse(newInput)
        val keepCleartext = when (parsed) {
            is ServerAddressResult.Valid ->
                parsed.address.isCleartext && parsed.address.cleartextOriginKey == confirmedCleartextOrigin
            is ServerAddressResult.Invalid -> false
        }
        val keepDetected = parsed is ServerAddressResult.Valid && parsed.address == detectedServer?.address
        return copy(
            input = newInput,
            confirmedCleartextOrigin = if (keepCleartext) confirmedCleartextOrigin else null,
            pendingCleartextConfirmation = null,
            pendingCleartextPolicy = null,
            error = null,
            detectedServer = if (keepDetected) detectedServer else null,
        )
    }

    fun submit(
        cleartextEvaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    ): ServerSubmitDecision {
        if (isProbing) return ServerSubmitDecision(this, null)

        val parsed = ServerAddress.parse(input)
        if (parsed is ServerAddressResult.Invalid) {
            return ServerSubmitDecision(
                state = copy(
                    error = ServerProbeError.InvalidAddress(parsed.detail),
                    pendingCleartextConfirmation = null,
                    pendingCleartextPolicy = null,
                ),
                addressToProbe = null,
            )
        }

        val address = (parsed as ServerAddressResult.Valid).address
        if (address.isCleartext) {
            val hostKind = CleartextPolicy.classifyHost(address.host)
            val policy = cleartextEvaluator(hostKind)
            if (policy == CleartextHostPolicy.FORBIDDEN) {
                return ServerSubmitDecision(
                    state = copy(
                        error = ServerProbeError.InvalidAddress(CleartextPolicy.forbiddenMessage(hostKind)),
                        pendingCleartextConfirmation = null,
                        pendingCleartextPolicy = null,
                    ),
                    addressToProbe = null,
                )
            }
            if (confirmedCleartextOrigin != address.cleartextOriginKey) {
                return ServerSubmitDecision(
                    state = copy(
                        pendingCleartextConfirmation = address,
                        pendingCleartextPolicy = policy,
                        error = null,
                    ),
                    addressToProbe = null,
                )
            }
        }

        return ServerSubmitDecision(
            state = copy(
                isProbing = true,
                error = null,
                pendingCleartextConfirmation = null,
                pendingCleartextPolicy = null,
            ),
            addressToProbe = address,
        )
    }

    fun confirmCleartextAndSubmit(
        cleartextEvaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    ): ServerSubmitDecision {
        val target = pendingCleartextConfirmation ?: return ServerSubmitDecision(this, null)
        val hostKind = CleartextPolicy.classifyHost(target.host)
        if (target.isCleartext && cleartextEvaluator(hostKind) == CleartextHostPolicy.FORBIDDEN) {
            return ServerSubmitDecision(
                state = copy(
                    pendingCleartextConfirmation = null,
                    pendingCleartextPolicy = null,
                    error = ServerProbeError.InvalidAddress(CleartextPolicy.forbiddenMessage(hostKind)),
                ),
                addressToProbe = null,
            )
        }
        return ServerSubmitDecision(
            state = copy(
                confirmedCleartextOrigin = target.cleartextOriginKey,
                pendingCleartextConfirmation = null,
                pendingCleartextPolicy = null,
                isProbing = true,
                error = null,
            ),
            addressToProbe = target,
        )
    }

    fun dismissCleartextConfirmation(): ServerOnboardingState =
        copy(pendingCleartextConfirmation = null, pendingCleartextPolicy = null)

    fun onProbeResult(result: ServerProbeResult): ServerOnboardingState = when (result) {
        is ServerProbeResult.Compatible -> copy(
            isProbing = false,
            error = null,
            detectedServer = result.server,
        )
        is ServerProbeResult.Failure -> copy(
            isProbing = false,
            error = result.error,
        )
    }

    fun editServer(): ServerOnboardingState = copy(
        detectedServer = null,
        error = null,
        isProbing = false,
    )
}
