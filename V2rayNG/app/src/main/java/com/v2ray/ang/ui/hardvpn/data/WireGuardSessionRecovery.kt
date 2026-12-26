package com.v2ray.ang.ui.hardvpn.data

import android.content.Intent
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.WireGuardSessionService
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.amnezia.awg.backend.GoBackend

/**
 * Restores a WireGuard session that ended because Android killed the app process.
 *
 * Android restarts the engine's VpnService in that case (and starts it for Always-on VPN), but
 * the engine then does nothing by itself and traffic would leave the device unprotected. A
 * session the user ended is never restored: its stored profile id is cleared on disconnect.
 *
 * Separate from the ViewModel because it runs when no screen exists; the scope lives as long as
 * the process, like the tunnel it restores.
 */
object WireGuardSessionRecovery {

    private const val DAEMON_ANSWER_TIMEOUT_MS = 3_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Must run before Android delivers the service start, so from Application.onCreate. */
    fun install(app: AngApplication) {
        GoBackend.setAlwaysOnCallback { scope.launch { restore(app) } }
    }

    private suspend fun restore(app: AngApplication) {
        val repository = HardVpnRepository(app)
        val profileId = repository.wireGuardActiveProfileId()
        val restored = profileId != null && try {
            // Any user action started from here on wins over the restore.
            val operation = HardVpnConnectionCoordinator.currentOperation()
            val config = repository.wireGuardConfigText(profileId)
            config != null && !isXrayDaemonPresent(app) &&
                    WireGuardEngine.get(app).connect(config) {
                        HardVpnConnectionCoordinator.isCurrent(operation) &&
                                repository.wireGuardActiveProfileId() == profileId
                    } == WireGuardEngine.TunnelState.UP
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "WireGuard session restore failed", e)
            false
        }
        if (restored) {
            HardVpnConnectionCoordinator.markActive(ConnectionOwner.WireGuard)
            WireGuardSessionService.start(app)
            return
        }
        // Leave everything alone when something else took over the engine meanwhile.
        if (WireGuardEngine.get(app).state() != WireGuardEngine.TunnelState.DOWN) return
        if (profileId != null && repository.wireGuardActiveProfileId() == profileId) {
            repository.setWireGuardActiveProfileId(null)
        }
        app.stopService(Intent(app, GoBackend.VpnService::class.java))
    }

    /** An Xray session started after the kill owns the VPN slot and must not be replaced. */
    private suspend fun isXrayDaemonPresent(app: AngApplication): Boolean {
        val answer = CompletableDeferred<Boolean>()
        MessageHelper.sendMsg2ServiceForResult(app, AppConfig.MSG_REGISTER_CLIENT, "") { answer.complete(it) }
        return withTimeoutOrNull(DAEMON_ANSWER_TIMEOUT_MS) { answer.await() } ?: true
    }
}
