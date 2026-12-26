package com.v2ray.ang.ui.hardvpn.data.openvpn

import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine.TunnelState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Serializes every transition of the one OpenVPN tunnel this process can own.
 *
 *  - only one transition runs at a time, and a query during it answers UNKNOWN;
 *  - a start that is no longer wanted, fails or times out is taken down before anyone else acts;
 *  - DOWN is only reported after the session ended, see [OpenVpnSessionState.Ended].
 *
 * Holds no Android dependency, so these rules can be tested on the JVM.
 */
internal class OpenVpnTunnelController(
    private val startService: () -> Unit,
    private val stopService: () -> Unit,
    private val now: () -> Long,
    private val connectTimeoutMs: Long = 30_000L,
    /** A server that sent nothing by then is unreachable; the user should not wait longer. */
    private val answerTimeoutMs: Long = 8_000L,
    private val stopTimeoutMs: Long = 8_000L,
) {
    private val lock = ReentrantLock()

    @Volatile
    var session: OpenVpnSession? = null
        private set

    private val _stateChanges = MutableSharedFlow<TunnelState>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val stateChanges: SharedFlow<TunnelState> = _stateChanges.asSharedFlow()

    fun connect(config: OpenVpnConfig, isWanted: () -> Boolean): TunnelState = lock.withLock {
        if (!isWanted()) return@withLock query()
        if (!takeDown()) return@withLock TunnelState.UNKNOWN
        val started = OpenVpnSession(config)
        session = started
        try {
            startService()
        } catch (e: Exception) {
            // The service never saw this session, so nothing has to be stopped.
            session = null
            throw e
        }
        val startedAt = now()
        while (started.state.value == OpenVpnSessionState.Starting && !started.failed &&
            isWanted() &&
            now() - startedAt < (if (started.answered) connectTimeoutMs else answerTimeoutMs)
        ) {
            Thread.sleep(POLL_MS)
        }
        val up = started.state.value == OpenVpnSessionState.Connected && isWanted()
        if (up || takeDown()) query() else TunnelState.UNKNOWN
    }

    fun disconnect(): TunnelState = lock.withLock {
        if (takeDown()) TunnelState.DOWN else TunnelState.UNKNOWN
    }

    /** Never blocks. */
    fun state(): TunnelState {
        if (!lock.tryLock()) return TunnelState.UNKNOWN
        return try {
            query()
        } finally {
            lock.unlock()
        }
    }

    /** Called by the service once [ended] released the VPN slot. */
    fun onSessionEnded(ended: OpenVpnSession) {
        ended.markEnded()
        _stateChanges.tryEmit(TunnelState.DOWN)
    }

    private fun query(): TunnelState = when (session?.state?.value) {
        null, OpenVpnSessionState.Ended -> TunnelState.DOWN
        // The interface stays up while the core reconnects, so the slot is still taken.
        OpenVpnSessionState.Connected, OpenVpnSessionState.Reconnecting -> TunnelState.UP
        OpenVpnSessionState.Starting -> TunnelState.UNKNOWN
    }

    /** False when the session did not confirm its end in time; it is kept, so UNKNOWN blocks. */
    private fun takeDown(): Boolean {
        val current = session ?: return true
        if (current.state.value != OpenVpnSessionState.Ended) {
            current.requestStop()
            stopService()
            if (!current.awaitEnded(stopTimeoutMs)) return false
        }
        session = null
        return true
    }

    private companion object {
        const val POLL_MS = 50L
    }
}
