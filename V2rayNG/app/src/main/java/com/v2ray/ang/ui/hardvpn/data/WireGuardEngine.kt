package com.v2ray.ang.ui.hardvpn.data

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.amnezia.awg.backend.Backend
import org.amnezia.awg.backend.GoBackend
import org.amnezia.awg.backend.Tunnel
import org.amnezia.awg.config.Config
import java.io.ByteArrayInputStream

/**
 * The HardVPN <-> AmneziaWG boundary: a thin wrapper over the genuine
 * AmneziaWG Android tunnel library (`org.amnezia.awg`, built from the pinned
 * `amneziawg-android` submodule, which embeds amneziawg-go).
 *
 * No protocol logic lives here: configurations are parsed by the engine's own
 * [Config.parse] (WireGuard wg-quick format including the AmneziaWG
 * obfuscation parameters Jc/Jmin/Jmax/S1/S2/H1-H4), and the tunnel is driven
 * through the official [Backend.setState] API of [GoBackend], whose
 * VpnService performs the real Android VPN setup. Reported state always comes
 * from the backend, never from local assumptions.
 *
 * All backend calls block (handshake/DNS resolution inside the engine), so
 * callers must invoke them off the main thread.
 */
class WireGuardEngine(context: Context) {

    private val appContext = context.applicationContext
    private val backend: Backend by lazy { GoBackend(appContext) }

    /**
     * Backend-reported state changes, delivered from the backend's own thread.
     *
     * The authoritative query is still [state]; this stream exists so lifecycle
     * events the app would otherwise never observe — most importantly the
     * engine's VpnService teardown after another VPN revoked the tunnel
     * (`VpnService.onRevoke` → `stopSelf` → `onDestroy` → `onStateChange(DOWN)`)
     * — can be reflected honestly instead of leaving a stale "Connected" on
     * screen. Buffer overflow drops the oldest event: every event is a
     * re-queryable state, so no event is worth blocking the backend thread for.
     */
    private val _stateChanges = MutableSharedFlow<TunnelState>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val stateChanges: SharedFlow<TunnelState> = _stateChanges.asSharedFlow()

    private val tunnel = object : Tunnel {
        override fun getName(): String = TUNNEL_NAME
        override fun onStateChange(newState: Tunnel.State) {
            val mapped = when (newState) {
                Tunnel.State.UP -> TunnelState.UP
                else -> TunnelState.DOWN
            }
            _stateChanges.tryEmit(mapped)
        }
    }

    /**
     * Validates [configText] with the genuine AmneziaWG parser.
     * @throws Exception (BadConfigException/ParseException/IOException) when invalid.
     */
    fun parse(configText: String): Config =
        Config.parse(ByteArrayInputStream(configText.toByteArray(Charsets.UTF_8))).also {
            WireGuardBackendValidation.validate(it)
        }

    /** Brings the tunnel up with [configText]; returns the resulting state as [TunnelState]. */
    fun connect(configText: String): TunnelState {
        val config = parse(configText)
        val state = resolveState { backend.setState(tunnel, Tunnel.State.UP, config) }
        LogUtil.i(AppConfig.TAG, "AmneziaWG tunnel state after connect: $state")
        return state
    }

    /** Brings the tunnel down; returns the resulting state as [TunnelState]. */
    fun disconnect(): TunnelState {
        val state = resolveState { backend.setState(tunnel, Tunnel.State.DOWN, null) }
        LogUtil.i(AppConfig.TAG, "AmneziaWG tunnel state after disconnect: $state")
        return state
    }

    /**
     * Backend-reported tunnel state as an explicit tri-state.
     *
     * A failed query is [TunnelState.UNKNOWN], never DOWN: callers must not
     * treat "could not ask" as "the tunnel stopped", because starting another
     * VPN engine while this tunnel might still hold the Android VPN slot
     * would break the single-owner invariant.
     */
    fun state(): TunnelState = try {
        resolveState { backend.getState(tunnel) }
    } catch (e: Exception) {
        LogUtil.e(AppConfig.TAG, "AmneziaWG state query failed", e)
        TunnelState.UNKNOWN
    }

    /**
     * Seconds since the last successful WireGuard handshake as reported by the
     * engine, or a negative value when unavailable / not connected. Used only
     * to describe an already-UP tunnel honestly; never fabricated.
     */
    fun lastHandshakeSeconds(): Long = try {
        backend.getLastHandshake(tunnel)
    } catch (e: Exception) {
        -1L
    }

    /**
     * Waits until the engine reports a real first handshake for the current
     * tunnel, up to [timeoutMs].
     *
     * The backend reports state UP as soon as the TUN fd and Go device are
     * created — that only proves the start request was accepted. A handshake is
     * the first evidence the configured server actually answered, so callers
     * must not report Connected before this returns true. Returns false
     * promptly if the tunnel goes DOWN while waiting.
     */
    suspend fun awaitFirstHandshake(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (state() == TunnelState.DOWN) return false
            if (lastHandshakeSeconds() > 0L) return true
            delay(HANDSHAKE_POLL_INTERVAL_MS)
        }
        return lastHandshakeSeconds() > 0L
    }

    /**
     * True when any peer of [configText] configures a positive
     * PersistentKeepalive (a range counts when its lower bound is positive).
     *
     * The engine initiates a handshake on its own only for such peers:
     * amnezia-go `device.go` `upLocked()` calls `peer.Start()` for everyone but
     * `SendKeepalive()` only when `persistentKeepaliveInterval` is non-zero,
     * and `device/peer.go` `Start()` itself sends nothing. An idle tunnel
     * without keepalive therefore never handshakes on its own — callers use
     * this to decide whether first-handshake silence is a failure or the
     * normal state of a valid idle tunnel.
     */
    fun hasPersistentKeepalive(configText: String): Boolean = parse(configText).peers.any { peer ->
        val value = peer.persistentKeepalive.orElse(null)
        val lowerBound = value?.split('-')?.firstOrNull()?.trim()?.toIntOrNull()
        lowerBound != null && lowerBound > 0
    }

    /** Cumulative tunnel traffic straight from the engine's UAPI counters. */
    data class TrafficTotals(val rx: Long, val tx: Long)

    /**
     * Real rx/tx byte totals reported by the engine for this tunnel (zeros
     * when the tunnel is not active). Never sourced from the Xray daemon.
     */
    fun statistics(): TrafficTotals = try {
        val stats = backend.getStatistics(tunnel)
        TrafficTotals(rx = stats.totalRx(), tx = stats.totalTx())
    } catch (e: Exception) {
        LogUtil.e(AppConfig.TAG, "AmneziaWG statistics query failed", e)
        TrafficTotals(rx = 0L, tx = 0L)
    }

    /** Explicit backend state; UNKNOWN blocks any other VPN engine from starting. */
    enum class TunnelState { UP, DOWN, UNKNOWN }

    companion object {
        /** Single fixed tunnel name (must match Tunnel.NAME_PATTERN, max 15 chars). */
        const val TUNNEL_NAME = "hardvpn"

        /** Handshake poll cadence while waiting for the first server response. */
        private const val HANDSHAKE_POLL_INTERVAL_MS = 500L

        /**
         * Maps a backend state query to [TunnelState]. Any exception from the
         * query — including a backend that is not ready yet — maps to UNKNOWN,
         * never to DOWN. Pure and unit-testable.
         */
        fun resolveState(query: () -> Tunnel.State): TunnelState = try {
            when (query()) {
                Tunnel.State.UP -> TunnelState.UP
                else -> TunnelState.DOWN
            }
        } catch (e: Exception) {
            TunnelState.UNKNOWN
        }
    }
}
