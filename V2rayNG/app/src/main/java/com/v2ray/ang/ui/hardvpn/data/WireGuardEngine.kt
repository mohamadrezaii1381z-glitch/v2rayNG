package com.v2ray.ang.ui.hardvpn.data

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
 *
 * One instance serves the whole process (see [get]): the backend remembers the
 * running tunnel in its own fields, so an instance per screen would lose sight
 * of a tunnel that outlived the screen and report it as DOWN.
 */
class WireGuardEngine private constructor(context: Context) : ExclusiveTunnel {

    private val appContext = context.applicationContext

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
    override val stateChanges: SharedFlow<TunnelState> = _stateChanges.asSharedFlow()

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

    private val controller = WireGuardTunnelController(
        tunnel = tunnel,
        createBackend = { GoBackend(appContext) },
        awaitEndpoints = EndpointResolver<Config> { config ->
            config.peers.all { peer -> peer.endpoint.map { it.resolved.isPresent }.orElse(true) }
        }::await,
        awaitServiceStopped = ::awaitBackendServiceStopped,
    )

    /**
     * Validates [configText] with the genuine AmneziaWG parser.
     * @throws Exception (BadConfigException/ParseException/IOException) when invalid.
     */
    fun parse(configText: String): Config =
        Config.parse(ByteArrayInputStream(configText.toByteArray(Charsets.UTF_8))).also {
            WireGuardBackendValidation.validate(it)
        }

    /**
     * Brings the tunnel up with [configText]; returns the resulting state as [TunnelState].
     * When [isWanted] turns false before the start finished, the tunnel is taken down again.
     * @throws Exception when the configuration is invalid or the backend refuses to start.
     */
    fun connect(configText: String, isWanted: () -> Boolean): TunnelState {
        val config = parse(configText)
        val state = controller.connect(config, isWanted)
        LogUtil.i(AppConfig.TAG, "AmneziaWG tunnel state after connect: $state")
        return state
    }

    /** Brings the tunnel down; returns the resulting state as [TunnelState]. */
    override fun disconnect(): TunnelState {
        val state = controller.disconnect()
        LogUtil.i(AppConfig.TAG, "AmneziaWG tunnel state after disconnect: $state")
        return state
    }

    /**
     * Backend-reported tunnel state as an explicit tri-state.
     *
     * A failed query is [TunnelState.UNKNOWN], never DOWN: callers must not
     * treat "could not ask" as "the tunnel stopped", because starting another
     * VPN engine while this tunnel might still hold the Android VPN slot
     * would break the single-owner invariant. A start or stop that is still
     * running is UNKNOWN too. This call never blocks.
     */
    override fun state(): TunnelState = controller.state()

    /**
     * Seconds since the last successful WireGuard handshake as reported by the
     * engine, or a negative value when unavailable / not connected. Used only
     * to describe an already-UP tunnel honestly; never fabricated.
     */
    fun lastHandshakeSeconds(): Long = try {
        controller.read(-1L) { backend, tunnel -> backend.getLastHandshake(tunnel) }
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
        controller.read(TrafficTotals(rx = 0L, tx = 0L)) { backend, tunnel ->
            val stats = backend.getStatistics(tunnel)
            TrafficTotals(rx = stats.totalRx(), tx = stats.totalTx())
        }
    } catch (e: Exception) {
        LogUtil.e(AppConfig.TAG, "AmneziaWG statistics query failed", e)
        TrafficTotals(rx = 0L, tx = 0L)
    }

    /**
     * Blocks until Android destroyed the engine's VpnService after a teardown.
     *
     * Workaround for GoBackend (amneziawg-android v3.1.20260814, all Android versions): DOWN
     * only calls `stopSelf()`, and a start issued before `onDestroy` ran reuses the dying
     * service, whose `onDestroy` then closes the new tunnel. Remove this once GoBackend itself
     * waits for its service to stop.
     *
     * `getRunningServices` is deprecated for looking at other apps, but it still returns the
     * caller's own services and no other API reports them. Replace it if one appears.
     */
    @Suppress("DEPRECATION")
    private fun awaitBackendServiceStopped() {
        val manager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val serviceName = GoBackend.VpnService::class.java.name
        val deadline = SystemClock.elapsedRealtime() + SERVICE_STOP_TIMEOUT_MS
        while (manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == serviceName }) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                LogUtil.w(AppConfig.TAG, "AmneziaWG service still running after teardown")
                return
            }
            Thread.sleep(SERVICE_STOP_POLL_MS)
        }
        // Android drops the service record just before onDestroy reaches the main thread.
        Thread.sleep(SERVICE_DESTROY_SETTLE_MS)
    }

    /** Explicit backend state; UNKNOWN blocks any other VPN engine from starting. */
    enum class TunnelState { UP, DOWN, UNKNOWN }

    companion object {
        /** Single fixed tunnel name (must match Tunnel.NAME_PATTERN, max 15 chars). */
        const val TUNNEL_NAME = "hardvpn"

        private const val SERVICE_STOP_TIMEOUT_MS = 3_000L
        private const val SERVICE_STOP_POLL_MS = 50L
        private const val SERVICE_DESTROY_SETTLE_MS = 150L

        @Volatile
        private var instance: WireGuardEngine? = null

        /** The process-wide engine; it must outlive every activity and ViewModel. */
        fun get(context: Context): WireGuardEngine = instance ?: synchronized(this) {
            instance ?: WireGuardEngine(context).also { instance = it }
        }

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
