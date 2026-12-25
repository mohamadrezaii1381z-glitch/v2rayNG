package com.v2ray.ang.ui.hardvpn.openvpn

import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnConfig
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnHandshakePacket
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnLatencyProbe
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnProbeTarget
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnPingSchedule
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class OpenVpnLatencyProbeTest {

    private val probe = OpenVpnLatencyProbe(timeoutMs = 150)
    private val loopback = InetAddress.getLoopbackAddress()

    private fun config(port: Int, protocol: String, text: String = "client\n") =
        OpenVpnConfig(text, loopback.hostAddress!!, port, protocol)

    private fun <T> udpServer(answer: (ByteArray) -> ByteArray?, block: (Int) -> T): T =
        DatagramSocket(0, loopback).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val packet = DatagramPacket(ByteArray(1500), 1500)
                        server.receive(packet)
                        answer(packet.data.copyOf(packet.length))
                            ?.let { server.send(DatagramPacket(it, it.size, packet.socketAddress)) }
                    }
                }
            }
            block(server.localPort)
        }

    private fun staticKey() = (0 until 256).joinToString("") { "%02x".format(it) }.chunked(32).joinToString("\n")

    @Test
    fun tcpServerIsMeasuredAndAClosedPortIsNot() {
        val port = ServerSocket(0, 5, loopback).use { server ->
            assertNotNull(probe.probe(config(server.localPort, "tcp")))
            server.localPort
        }
        assertNull(probe.probe(config(port, "tcp")))
    }

    @Test
    fun udpNeedsAnOpenVpnAnswer() {
        val reset = ByteArray(26).also { it[0] = 0x40 }
        udpServer({ reset }) { assertNotNull(probe.probe(config(it, "udp"))) }
        udpServer({ "hello, not openvpn".toByteArray() }) { assertNull(probe.probe(config(it, "udp"))) }
        udpServer({ null }) { assertNull(probe.probe(config(it, "udp"))) }
    }

    @Test
    fun oneLostUdpPacketIsRepeated() {
        var received = 0
        udpServer({ if (++received == 1) null else ByteArray(26).also { it[0] = 0x40 } }) {
            assertNotNull(probe.probe(config(it, "udp")))
        }
        assertEquals(2, received)
    }

    @Test
    fun packetMatchesTheServersProtection() {
        val plain = OpenVpnHandshakePacket.build(config(1, "udp"))!!
        assertEquals(14, plain.size)
        assertEquals(0x38, plain[0].toInt())
        val auth = "client\nauth SHA256\nkey-direction 1\n<tls-auth>\n${staticKey()}\n</tls-auth>\n"
        assertEquals(14 + 32 + 8, OpenVpnHandshakePacket.build(config(1, "udp", auth))!!.size)
        val crypt = "client\n<tls-crypt>\n${staticKey()}\n</tls-crypt>\n"
        assertEquals(14 + 32 + 8, OpenVpnHandshakePacket.build(config(1, "udp", crypt))!!.size)
        assertNull(OpenVpnHandshakePacket.build(config(1, "udp", "client\n<tls-crypt>\nbroken\n</tls-crypt>\n")))
        assertNull(OpenVpnHandshakePacket.build(config(1, "udp", "client\n<tls-crypt-v2>\nabc\n</tls-crypt-v2>\n")))
    }

    @Test
    fun automaticTestRunsOnOpenAndEveryThreeHours() {
        val minute = 60_000L
        val lastRun = 600 * minute
        assertTrue(OpenVpnPingSchedule.isDue(null, 0L, 0L))
        assertFalse(OpenVpnPingSchedule.isDue(lastRun, 0L, lastRun + 179 * minute))
        assertTrue(OpenVpnPingSchedule.isDue(lastRun, 0L, lastRun + 180 * minute))
        assertTrue(OpenVpnPingSchedule.isDue(lastRun, lastRun + 10 * minute, lastRun + 10 * minute))
        assertFalse(OpenVpnPingSchedule.isDue(lastRun, lastRun + minute, lastRun + minute))
    }

    @Test
    fun onlyAnsweringServersAreReported() = runBlocking {
        ServerSocket(0, 5, loopback).use { server ->
            val targets = listOf(
                OpenVpnProbeTarget("up", config(server.localPort, "tcp")),
                OpenVpnProbeTarget("down", config(1, "tcp")),
            )
            assertEquals(listOf("up"), probe.measure(targets) { true }.toList().map { it.first })
            assertTrue(probe.measure(targets) { false }.toList().isEmpty())
        }
    }
}
