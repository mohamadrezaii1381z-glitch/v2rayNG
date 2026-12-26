package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine.TunnelState
import org.amnezia.awg.backend.Backend
import org.amnezia.awg.backend.Tunnel
import org.amnezia.awg.config.Config
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.write

/**
 * Serializes every transition of the one AmneziaWG tunnel this process can own.
 *
 * `GoBackend` is not synchronized and keeps the running tunnel in instance fields, so it
 * reports DOWN while a start is still resolving DNS. This class adds what the backend lacks:
 *  - only one transition runs at a time;
 *  - a query made during a transition answers [TunnelState.UNKNOWN], never DOWN;
 *  - a start that was cancelled while it ran is reverted before anyone else can act.
 *
 * It differs from [WireGuardEngine] in ownership only: it holds no Android dependency, so the
 * transition rules can be tested on the JVM.
 *
 * @param createBackend called at most once, on the first start. Loading the native library is
 *   therefore skipped for users who never start a WireGuard tunnel.
 * @param awaitEndpoints blocks until the server names are resolved; false when they are not or
 *   the start is no longer wanted. It runs inside the transition, so queries answer UNKNOWN.
 * @param awaitServiceStopped blocks until the backend's VpnService is gone after a teardown.
 */
internal class WireGuardTunnelController(
    private val tunnel: Tunnel,
    private val createBackend: () -> Backend,
    private val awaitEndpoints: (Config, isWanted: () -> Boolean) -> Boolean = { _, _ -> true },
    private val awaitServiceStopped: () -> Unit,
) {
    private val lock = ReentrantReadWriteLock()

    @Volatile
    private var backend: Backend? = null

    /**
     * Brings the tunnel up. [isWanted] is checked before the start and again after it, inside
     * the same transition, so a cancelled start can neither survive nor hit a newer tunnel.
     */
    fun connect(config: Config, isWanted: () -> Boolean): TunnelState = lock.write {
        if (!isWanted()) return@write query(backend)
        if (!awaitEndpoints(config, isWanted)) {
            check(!isWanted()) { "server name could not be resolved" }
            return@write query(backend)
        }
        val active = backend ?: createBackend().also { backend = it }
        active.setState(tunnel, Tunnel.State.UP, config)
        if (!isWanted()) takeDown(active)
        query(active)
    }

    /** Brings the tunnel down; waits for a running transition to finish first. */
    fun disconnect(): TunnelState = lock.write {
        backend?.let { takeDown(it) }
        query(backend)
    }

    /** Current state; UNKNOWN while a transition is running. Never blocks. */
    fun state(): TunnelState = observe(TunnelState.UNKNOWN) { query(it) }

    /** Runs [block] on the backend, or returns [fallback] when none exists or it is changing. */
    fun <T> read(fallback: T, block: (Backend, Tunnel) -> T): T =
        observe(fallback) { active -> if (active == null) fallback else block(active, tunnel) }

    private fun takeDown(active: Backend) {
        if (active.getState(tunnel) != Tunnel.State.UP) return
        active.setState(tunnel, Tunnel.State.DOWN, null)
        awaitServiceStopped()
    }

    // Without a backend this process never started a tunnel, and no other process can own one.
    private fun query(active: Backend?): TunnelState =
        if (active == null) TunnelState.DOWN else WireGuardEngine.resolveState { active.getState(tunnel) }

    private fun <T> observe(inTransition: T, block: (Backend?) -> T): T {
        val readLock = lock.readLock()
        if (!readLock.tryLock()) return inTransition
        return try {
            block(backend)
        } finally {
            readLock.unlock()
        }
    }
}
