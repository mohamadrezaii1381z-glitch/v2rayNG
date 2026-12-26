package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.AutoConnectPolicy
import com.v2ray.ang.ui.hardvpn.data.ConnectTarget
import com.v2ray.ang.ui.hardvpn.data.ConnectionOwner
import com.v2ray.ang.ui.hardvpn.data.SwitchPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoConnectPolicyTest {

    private fun server(id: String, ping: Long? = null, domain: ConfigDomain = ConfigDomain.Home) =
        SafeServer(id, id, "", null, ping, domain, domain.name, domain.name)

    @Test
    fun fastestServersOfAllSectionsAreTestedFirst() {
        val servers = List(20) { server("h$it", 100L + it) } + List(20) { server("e$it", 50L + it, ConfigDomain.Explore) } +
                List(20) { server("u$it") }
        val group = AutoConnectPolicy.testGroup(servers, 12)
        assertEquals((0..7).map { "e$it" } + (0..3).map { "u$it" }, group.map { it.guid })
    }

    @Test
    fun aNewInstallTestsServersOfEveryList() {
        val group = AutoConnectPolicy.testGroup(
            List(20) { server("h$it") } + List(20) { server("e$it", domain = ConfigDomain.Explore) }, 12,
        )
        assertEquals(6, group.count { it.domain == ConfigDomain.Home })
        assertEquals(6, group.count { it.domain == ConfigDomain.Explore })
    }

    @Test
    fun onlyAnsweringServersAreTriedFastestFirst() {
        val group = listOf(server("a", 10), server("b"), server("c"), server("d"))
        val order = AutoConnectPolicy.answered(group, mapOf("a" to -1L, "b" to 90L, "c" to 40L))
        assertEquals(listOf("c" to 40L, "b" to 90L), order.map { it.guid to it.pingMs })
    }

    @Test
    fun aCancelRightAfterTheNextAttemptCounts() {
        val policy = SwitchPolicy()
        assertTrue(policy.acceptConnect(ConnectTarget(ConnectionOwner.None, null), 0L, busy = false))
        val next = ConnectTarget(ConnectionOwner.Home, "a")
        policy.follow(next)
        assertTrue(policy.isWanted(next))
        assertTrue(policy.acceptStop(SwitchPolicy.DOUBLE_TAP_MS))
        assertFalse(policy.isWanted(next))
    }

    @Test
    fun homeNamesNoServerWhileTheSearchIsStillTesting() {
        val state = HardVpnUiState(
            home = DomainSnapshot(servers = listOf(server("a", 40))),
            recents = listOf(RecentEntry(RecentKind.Home, "a", "a")),
            autoSearching = true,
            automatic = true,
        )
        assertNull(currentHomeServer(state))
        assertEquals("a", currentHomeServer(state.copy(connectTarget = ConnectTarget(ConnectionOwner.Home, "a"), selectedHome = "a"))?.id)
        assertEquals(ConnectionPhase.Connecting, state.copy(phase = ConnectionPhase.Error).displayed().phase)
    }
}
