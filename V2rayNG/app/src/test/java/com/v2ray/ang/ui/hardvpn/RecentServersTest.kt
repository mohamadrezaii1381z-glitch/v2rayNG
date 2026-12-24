package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnServerUi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RecentServersTest {

    private fun server(id: String, name: String, domain: ConfigDomain, ping: Long? = null) =
        SafeServer(id, name, "", "DE", ping, domain, "s", "Main")

    private fun entry(kind: RecentKind?, id: String, name: String = id) = RecentEntry(kind, id, name)

    private val state = HardVpnUiState(
        home = DomainSnapshot(servers = listOf(server("h1", "Home 1", ConfigDomain.Home, 40), server("h2", "Home 2", ConfigDomain.Home))),
        explore = DomainSnapshot(servers = listOf(server("e1", "Free 1", ConfigDomain.Explore, 90))),
        selectedHome = "h1",
        selectedExplore = "e1",
        wireGuard = WireGuardUiState(profiles = listOf(WgProfileUi("w1", "WARP", 1, true))),
        openVpn = OpenVpnUiState(servers = listOf(OpenVpnServerUi("o1", "Japan", "JP", "Gate"))),
    )

    @Test
    fun newestIsFirstAndNotRepeated() {
        val list = addRecent(listOf(entry(RecentKind.Home, "h1"), entry(RecentKind.WireGuard, "w1")), entry(RecentKind.WireGuard, "w1"))
        assertEquals(listOf("w1", "h1"), list.map { it.id })
    }

    @Test
    fun storageIsBounded() {
        val list = (1..20).fold(emptyList<RecentEntry>()) { acc, i -> addRecent(acc, entry(RecentKind.Home, "h$i")) }
        assertEquals(8, list.size)
        assertEquals("h20", list.first().id)
    }

    @Test
    fun everySectionAppearsAndOnlyRealPingIsShown() {
        val recents = listOf(entry(RecentKind.WireGuard, "w1"), entry(RecentKind.OpenVpn, "o1"), entry(RecentKind.Explore, "e1"))
        val shown = visibleRecents(state.copy(recents = recents))
        assertEquals(listOf(RecentKind.WireGuard, RecentKind.OpenVpn, RecentKind.Explore), shown.map { it.kind })
        assertEquals(listOf(null, null, 90L), shown.map { it.pingMs })
    }

    @Test
    fun deletedUnknownAndCurrentServersAreSkipped() {
        val recents = listOf(entry(RecentKind.Home, "h1"), entry(RecentKind.Home, "gone"), entry(null, "x"), entry(RecentKind.Home, "h2"))
        assertEquals(listOf("h2"), visibleRecents(state.copy(recents = recents)).map { it.id })
    }

    @Test
    fun serverIsFoundByNameAfterAListUpdateChangedItsId() {
        val shown = visibleRecents(state.copy(recents = listOf(entry(RecentKind.Home, "old", "Home 2"))))
        assertEquals("h2", shown.single().id)
    }

    @Test
    fun openVpnServersWithTheSameCountryNameStaySeparate() {
        val recents = addRecent(listOf(entry(RecentKind.OpenVpn, "o1", "Japan")), entry(RecentKind.OpenVpn, "gone", "Japan"))
        assertEquals(listOf("gone", "o1"), recents.map { it.id })
        assertEquals(listOf("o1"), visibleRecents(state.copy(recents = recents)).map { it.id })
    }

    @Test
    fun homeDescribesTheRunningServerThenReturnsToTheHomeServer() {
        val connected = state.copy(phase = ConnectionPhase.Connected)
        assertEquals("w1", currentHomeServer(connected.copy(wireGuard = state.wireGuard.copy(activeProfileId = "w1")))?.id)
        assertEquals("o1", currentHomeServer(connected.copy(openVpn = state.openVpn.copy(activeServerId = "o1")))?.id)
        assertEquals("e1", currentHomeServer(connected.copy(activeDomain = ConfigDomain.Explore))?.id)
        assertEquals("h1", currentHomeServer(state.copy(activeDomain = ConfigDomain.Explore))?.id)
        assertNull(currentHomeServer(HardVpnUiState()))
    }
}
