package com.v2ray.ang.ui.hardvpn.data.openvpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What one OpenVPN session reported so far.
 *
 * [Ended] is only reached when the core returned and Android destroyed the VpnService, so it is
 * the one state that proves the VPN slot is free.
 */
enum class OpenVpnSessionState { Starting, Connected, Reconnecting, Ended }

/**
 * Shared record of one session between the engine that asked for it and the service that runs it.
 * Holds no Android dependency, so its transitions can be tested on the JVM.
 */
class OpenVpnSession(val config: OpenVpnConfig) {

    private val _state = MutableStateFlow(OpenVpnSessionState.Starting)
    val state: StateFlow<OpenVpnSessionState> = _state.asStateFlow()

    /** The server or the profile refused the session; it will not recover by itself. */
    @Volatile
    var failed = false
        private set

    /** The server sent at least one packet of the handshake. */
    @Volatile
    var answered = false
        private set

    @Volatile
    var stopRequested = false
        private set

    private val ended = CountDownLatch(1)

    fun requestStop() {
        stopRequested = true
    }

    /** Maps an OpenVPN 3 core event. Unknown and informational events change nothing. */
    @Synchronized
    fun onCoreEvent(name: String, fatal: Boolean) {
        if (_state.value == OpenVpnSessionState.Ended) return
        if (fatal) failed = true
        when (name) {
            "CONNECTING" -> answered = true
            "CONNECTED" -> _state.value = OpenVpnSessionState.Connected
            "RECONNECTING", "TRANSPORT_ERROR", "PAUSE" ->
                if (_state.value == OpenVpnSessionState.Connected) {
                    _state.value = OpenVpnSessionState.Reconnecting
                }
        }
    }

    @Synchronized
    fun markEnded() {
        _state.value = OpenVpnSessionState.Ended
        ended.countDown()
    }

    fun awaitEnded(timeoutMs: Long): Boolean = ended.await(timeoutMs, TimeUnit.MILLISECONDS)
}
