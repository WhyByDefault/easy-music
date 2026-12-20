package app.easymusic.android.reconnect

import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator

/** 重连的破坏性本机操作与待报事件提交前，共用后台实例和当前账号核验。 */
class BackendIdentityVerifier(
    private val sessionCoordinator: SessionCoordinator,
    private val serverProber: ServerProber,
) {
    fun verify(epoch: Long, profile: SavedServerProfile): Boolean {
        val generation = sessionCoordinator.currentNetworkGeneration()
        if (!isCurrentOnline(epoch, profile)) return false
        // 先匿名确认实例，地址被复用时绝不向另一后台发出旧账号凭据。
        val info = (serverProber.probe(profile.address, profile.cleartextConfirmedOrigin) as? ServerProbeResult.Compatible)?.server
            ?: return false
        if (info.instanceId != profile.instanceId || info.address != profile.address ||
            generation != sessionCoordinator.currentNetworkGeneration() || !isCurrentOnline(epoch, profile)) return false

        val current = sessionCoordinator.verifyCurrentSession(epoch, profile)
        val identity = (current as? ScopedCallResult.Success)?.value ?: return false
        return identity.user.id == profile.account.userId &&
            identity.user.status == "active" &&
            identity.session.transport == "bearer" &&
            identity.session.id == sessionCoordinator.currentSessionIdFor(profile) &&
            generation == sessionCoordinator.currentNetworkGeneration() &&
            isCurrentOnline(epoch, profile)
    }

    internal fun isCurrentOnline(epoch: Long, profile: SavedServerProfile): Boolean =
        sessionCoordinator.withActivePartitionAccess(epoch, profile, requireOnline = true) { true } == true
}
