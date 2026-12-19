package app.easymusic.android.server

data class ServerSubmitDecision(
    val state: ServerOnboardingState,
    val addressToProbe: ServerAddress? = null,
)

/**
 * 首次添加兼容后台的状态机：不预置任何后台地址，失败保留输入并可重试，
 * HTTP 明文传输按协议/主机/端口确认风险。
 */
data class ServerOnboardingState(
    val input: String = "",
    val confirmedCleartextOrigin: String? = null,
    val pendingCleartextConfirmation: ServerAddress? = null,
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
        return copy(
            input = newInput,
            confirmedCleartextOrigin = if (keepCleartext) confirmedCleartextOrigin else null,
            pendingCleartextConfirmation = null,
            error = null,
        )
    }

    fun submit(): ServerSubmitDecision {
        if (isProbing) return ServerSubmitDecision(this, null)

        val parsed = ServerAddress.parse(input)
        if (parsed is ServerAddressResult.Invalid) {
            return ServerSubmitDecision(
                state = copy(
                    error = ServerProbeError.InvalidAddress(parsed.detail),
                    pendingCleartextConfirmation = null,
                ),
                addressToProbe = null,
            )
        }

        val address = (parsed as ServerAddressResult.Valid).address
        if (address.isCleartext && confirmedCleartextOrigin != address.cleartextOriginKey) {
            return ServerSubmitDecision(
                state = copy(
                    pendingCleartextConfirmation = address,
                    error = null,
                ),
                addressToProbe = null,
            )
        }

        return ServerSubmitDecision(
            state = copy(
                isProbing = true,
                error = null,
                pendingCleartextConfirmation = null,
            ),
            addressToProbe = address,
        )
    }

    fun confirmCleartextAndSubmit(): ServerSubmitDecision {
        val target = pendingCleartextConfirmation ?: return ServerSubmitDecision(this, null)
        return ServerSubmitDecision(
            state = copy(
                confirmedCleartextOrigin = target.cleartextOriginKey,
                pendingCleartextConfirmation = null,
                isProbing = true,
                error = null,
            ),
            addressToProbe = target,
        )
    }

    fun dismissCleartextConfirmation(): ServerOnboardingState =
        copy(pendingCleartextConfirmation = null)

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
