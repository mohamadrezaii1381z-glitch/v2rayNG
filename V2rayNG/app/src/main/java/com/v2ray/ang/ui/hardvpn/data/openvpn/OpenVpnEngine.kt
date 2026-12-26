package com.v2ray.ang.ui.hardvpn.data.openvpn

import android.content.Context
import android.os.SystemClock
import com.v2ray.ang.AppConfig
import com.v2ray.ang.service.OpenVpnService
import com.v2ray.ang.ui.hardvpn.data.ExclusiveTunnel
import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine.TunnelState
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.flow.SharedFlow

/**
 * The HardVPN <-> OpenVPN boundary. The protocol runs in the OpenVPN 3 core inside
 * [OpenVpnService]; the transition rules live in [OpenVpnTunnelController].
 *
 * One instance serves the whole process, so a tunnel that outlived its screen is still known.
 * It is separate from WireGuardEngine because a different native backend owns the tunnel; both
 * are switched through [ExclusiveTunnel].
 */
class OpenVpnEngine private constructor(context: Context) : ExclusiveTunnel {

    private val controller = OpenVpnTunnelController(
        startService = { OpenVpnService.start(context) },
        stopService = { OpenVpnService.stop() },
        now = SystemClock::elapsedRealtime,
    )

    override val stateChanges: SharedFlow<TunnelState> = controller.stateChanges

    override fun state(): TunnelState = controller.state()

    /**
     * Connects and blocks until the server accepted the session, it failed, [isWanted] turned
     * false or the time limit passed. UP therefore means a completed OpenVPN handshake.
     */
    fun connect(config: OpenVpnConfig, isWanted: () -> Boolean): TunnelState {
        val state = controller.connect(config, isWanted)
        LogUtil.i(AppConfig.TAG, "OpenVPN tunnel state after connect: $state")
        return state
    }

    override fun disconnect(): TunnelState {
        val state = controller.disconnect()
        LogUtil.i(AppConfig.TAG, "OpenVPN tunnel state after disconnect: $state")
        return state
    }

    /** Bytes received and sent by the running session, or null when there is none. */
    fun traffic(): Pair<Long, Long>? = OpenVpnService.traffic()

    /** Session the service must run, or null when the start was withdrawn meanwhile. */
    internal fun currentSession(): OpenVpnSession? = controller.session

    /** Called by the service after the core returned and the service was destroyed. */
    internal fun onSessionEnded(session: OpenVpnSession) = controller.onSessionEnded(session)

    companion object {
        @Volatile
        private var instance: OpenVpnEngine? = null

        fun get(context: Context): OpenVpnEngine = instance ?: synchronized(this) {
            instance ?: OpenVpnEngine(context.applicationContext).also { instance = it }
        }
    }
}
