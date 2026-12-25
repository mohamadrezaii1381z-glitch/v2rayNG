package com.v2ray.ang.ui.hardvpn.openvpn

import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine.TunnelState
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnConfig
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSession
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSessionState
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnTunnelController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class OpenVpnTunnelControllerTest {

    private val config = OpenVpnConfig("client", "203.0.113.5", 1194, "udp")
    private var starts = 0
    private var stops = 0

    private fun controller(
        connectTimeoutMs: Long = 2_000L,
        answerTimeoutMs: Long = connectTimeoutMs,
        stopTimeoutMs: Long = 2_000L,
        confirmStop: Boolean = true,
        onStart: (OpenVpnSession) -> Unit = { it.onCoreEvent("CONNECTED", false) },
    ): OpenVpnTunnelController {
        lateinit var created: OpenVpnTunnelController
        created = OpenVpnTunnelController(
            startService = {
                starts++
                onStart(created.session!!)
            },
            stopService = {
                stops++
                if (confirmStop) created.onSessionEnded(created.session!!)
            },
            now = { System.nanoTime() / 1_000_000 },
            connectTimeoutMs = connectTimeoutMs,
            answerTimeoutMs = answerTimeoutMs,
            stopTimeoutMs = stopTimeoutMs,
        )
        return created
    }

    @Test
    fun startsDownAndIsUpOnlyAfterTheServerAccepted() {
        val controller = controller()
        assertEquals(TunnelState.DOWN, controller.state())
        assertEquals(TunnelState.UP, controller.connect(config) { true })
        assertEquals(TunnelState.UP, controller.state())
        assertEquals(TunnelState.DOWN, controller.disconnect())
        assertEquals(TunnelState.DOWN, controller.disconnect())
        assertEquals(1, stops)
    }

    @Test
    fun refusedSessionIsTakenDown() {
        val controller = controller { it.onCoreEvent("AUTH_FAILED", true) }
        assertEquals(TunnelState.DOWN, controller.connect(config) { true })
        assertEquals(1, stops)
    }

    @Test
    fun silentServerIsTakenDownAfterTheTimeLimit() {
        val controller = controller(connectTimeoutMs = 120L) {}
        assertEquals(TunnelState.DOWN, controller.connect(config) { true })
        assertEquals(1, stops)
    }

    @Test
    fun onlyAnAnsweringServerGetsTheFullTimeLimit() {
        val silent = controller(answerTimeoutMs = 100L) { session ->
            thread { Thread.sleep(400); session.onCoreEvent("CONNECTED", false) }
        }
        assertEquals(TunnelState.DOWN, silent.connect(config) { true })
        val slow = controller(answerTimeoutMs = 100L) { session ->
            session.onCoreEvent("CONNECTING", false)
            thread { Thread.sleep(400); session.onCoreEvent("CONNECTED", false) }
        }
        assertEquals(TunnelState.UP, slow.connect(config) { true })
    }

    @Test
    fun cancelledStartIsRevertedAndAnUnwantedOneNeverRuns() {
        var wanted = true
        val controller = controller {
            it.onCoreEvent("CONNECTED", false)
            wanted = false
        }
        assertEquals(TunnelState.DOWN, controller.connect(config) { wanted })
        assertEquals(1, stops)
        assertEquals(TunnelState.DOWN, controller.connect(config) { false })
        assertEquals(1, starts)
    }

    @Test
    fun unconfirmedStopStaysUnknownAndBlocksTheNextStart() {
        val controller = controller(stopTimeoutMs = 60L, confirmStop = false)
        controller.connect(config) { true }
        assertEquals(TunnelState.UNKNOWN, controller.disconnect())
        assertEquals(TunnelState.UNKNOWN, controller.connect(config) { true })
        assertEquals(1, starts)
    }

    @Test
    fun stateIsUnknownWhileAStartIsRunning() {
        val inStart = CountDownLatch(1)
        val controller = controller { inStart.countDown() }
        val session = thread { controller.connect(config) { true } }
        inStart.await()
        assertEquals(TunnelState.UNKNOWN, controller.state())
        controller.session!!.onCoreEvent("CONNECTED", false)
        session.join()
        assertEquals(TunnelState.UP, controller.state())
    }

    @Test
    fun startThatAndroidRefusesLeavesNothingBehind() {
        val controller = controller { throw IllegalStateException("not allowed") }
        assertThrows(IllegalStateException::class.java) { controller.connect(config) { true } }
        assertEquals(TunnelState.DOWN, controller.state())
        assertEquals(0, stops)
    }

    @Test
    fun lostServerKeepsTheSlotAndRecovers() {
        val controller = controller()
        controller.connect(config) { true }
        val session = controller.session!!
        session.onCoreEvent("RECONNECTING", false)
        assertEquals(OpenVpnSessionState.Reconnecting, session.state.value)
        assertEquals(TunnelState.UP, controller.state())
        session.onCoreEvent("CONNECTED", false)
        assertEquals(OpenVpnSessionState.Connected, session.state.value)
        controller.onSessionEnded(session)
        session.onCoreEvent("CONNECTED", false)
        assertEquals(TunnelState.DOWN, controller.state())
        assertTrue(session.awaitEnded(0))
    }
}
