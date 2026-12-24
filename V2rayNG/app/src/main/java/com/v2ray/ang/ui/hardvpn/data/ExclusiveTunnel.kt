package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine.TunnelState
import kotlinx.coroutines.flow.SharedFlow

/**
 * A tunnel that runs in the app process and competes for the single Android VPN slot.
 *
 * Switching engines goes through this contract, so every engine is stopped by the same rule:
 * the next one may start only after [state] positively reports DOWN. UNKNOWN blocks.
 */
interface ExclusiveTunnel {

    /** State changes reported by the backend itself; [state] stays authoritative. */
    val stateChanges: SharedFlow<TunnelState>

    /** Current state without blocking; UNKNOWN while a start or stop is still running. */
    fun state(): TunnelState

    /** Takes the tunnel down and returns the resulting state. Blocks; call it off the main thread. */
    fun disconnect(): TunnelState
}
