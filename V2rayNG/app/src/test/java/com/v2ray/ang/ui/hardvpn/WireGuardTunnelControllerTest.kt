package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine.TunnelState
import com.v2ray.ang.ui.hardvpn.data.WireGuardTunnelController
import org.amnezia.awg.backend.Backend
import org.amnezia.awg.backend.Statistics
import org.amnezia.awg.backend.StatusCallback
import org.amnezia.awg.backend.Tunnel
import org.amnezia.awg.config.Config
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class WireGuardTunnelControllerTest {

    /** Mirrors GoBackend: it reports DOWN until a start has completely finished. */
    private class FakeBackend(private val duringStart: () -> Unit = {}) : Backend {
        @Volatile
        var running: Tunnel? = null
        val transitions = mutableListOf<Tunnel.State>()

        override fun setState(tunnel: Tunnel, state: Tunnel.State, config: Config?): Tunnel.State {
            if (state == Tunnel.State.UP) duringStart()
            running = if (state == Tunnel.State.UP) tunnel else null
            transitions += state
            return getState(tunnel)
        }

        override fun getState(tunnel: Tunnel): Tunnel.State =
            if (running === tunnel) Tunnel.State.UP else Tunnel.State.DOWN

        override fun getRunningTunnelNames(): Set<String> = emptySet()
        override fun getLastHandshake(tunnel: Tunnel): Long = 7L
        override fun getStatistics(tunnel: Tunnel): Statistics = throw UnsupportedOperationException()
        override fun getVersion(): String = "fake"
        override fun setStatusCallback(callback: StatusCallback?) = Unit
    }

    private val tunnel = object : Tunnel {
        override fun getName(): String = "test"
        override fun onStateChange(newState: Tunnel.State) = Unit
    }

    private val config: Config = Config.parse(
        ByteArrayInputStream(
            """
            [Interface]
            PrivateKey = AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=
            AllowedIPs = 0.0.0.0/0
            Endpoint = 127.0.0.1:51820
            """.trimIndent().toByteArray()
        )
    )

    private var serviceStops = 0

    private fun controller(create: () -> Backend) =
        WireGuardTunnelController(tunnel, create) { serviceStops++ }

    @Test
    fun queriesBeforeTheFirstStartNeverCreateTheBackend() {
        val controller = controller { throw AssertionError("backend must not be created") }
        assertEquals(TunnelState.DOWN, controller.state())
        assertEquals(TunnelState.DOWN, controller.disconnect())
        assertEquals(-1L, controller.read(-1L) { backend, tunnel -> backend.getLastHandshake(tunnel) })
        assertEquals(0, serviceStops)
    }

    @Test
    fun startAndStopReportTheBackendStateAndWaitForTheService() {
        val controller = controller { FakeBackend() }
        assertEquals(TunnelState.UP, controller.connect(config) { true })
        assertEquals(TunnelState.UP, controller.state())
        assertEquals(7L, controller.read(-1L) { backend, tunnel -> backend.getLastHandshake(tunnel) })
        assertEquals(TunnelState.DOWN, controller.disconnect())
        assertEquals(1, serviceStops)
        controller.disconnect()
        assertEquals(1, serviceStops)
    }

    @Test
    fun runningStartIsUnknownAndAStopWaitsForIt() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val backend = FakeBackend {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        val controller = controller { backend }
        val starter = thread { controller.connect(config) { true } }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertEquals(TunnelState.UNKNOWN, controller.state())

        val stopper = thread { controller.disconnect() }
        release.countDown()
        starter.join(5_000)
        stopper.join(5_000)
        assertEquals(TunnelState.DOWN, controller.state())
    }

    @Test
    fun anUnresolvedServerNeverReachesTheBackend() {
        var wanted = true
        val controller = WireGuardTunnelController(
            tunnel,
            createBackend = { throw AssertionError("backend must not be created") },
            awaitEndpoints = { _, _ -> false },
        ) { serviceStops++ }
        assertThrows(IllegalStateException::class.java) { controller.connect(config) { wanted } }
        assertEquals(TunnelState.DOWN, controller.state())

        val cancelled = WireGuardTunnelController(
            tunnel,
            createBackend = { throw AssertionError("backend must not be created") },
            awaitEndpoints = { _, _ -> wanted = false; false },
        ) { serviceStops++ }
        assertEquals(TunnelState.DOWN, cancelled.connect(config) { wanted })
        assertEquals(0, serviceStops)
    }

    @Test
    fun startCancelledWhileRunningIsReverted() {
        var wanted = true
        val backend = FakeBackend { wanted = false }
        val controller = controller { backend }
        assertEquals(TunnelState.DOWN, controller.connect(config) { wanted })
        assertEquals(listOf(Tunnel.State.UP, Tunnel.State.DOWN), backend.transitions)
        assertEquals(1, serviceStops)
    }

    @Test
    fun startCancelledBeforeItsTurnLeavesTheRunningTunnelAlone() {
        val backend = FakeBackend()
        val controller = controller { backend }
        controller.connect(config) { true }
        assertEquals(TunnelState.UP, controller.connect(config) { false })
        assertEquals(listOf(Tunnel.State.UP), backend.transitions)
    }

    @Test
    fun failedStartReleasesTheLock() {
        val controller = controller { FakeBackend { throw IllegalStateException("dns") } }
        assertThrows(IllegalStateException::class.java) { controller.connect(config) { true } }
        assertEquals(TunnelState.DOWN, controller.state())
    }
}
