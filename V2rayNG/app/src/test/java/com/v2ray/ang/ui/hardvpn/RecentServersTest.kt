package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.ConnectTarget
import com.v2ray.ang.ui.hardvpn.data.ConnectionOwner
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
        val shown = visibleRecents(state.copy(recents = recents, homeChosen = true))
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
        val shown = visibleRecents(state.copy(recents = listOf(entry(RecentKind.Home, "old", "Home 2")), homeChosen = true))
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

    /** Every step between a tap and its result, with what the engines report meanwhile. */
    private fun steps(target: ConnectTarget, before: HardVpnUiState, started: HardVpnUiState): List<HardVpnUiState> = listOf(
        before.copy(connectRequested = true),
        before.copy(connectRequested = true, phase = ConnectionPhase.Disconnecting),
        state.copy(connectRequested = true, activeDomain = before.activeDomain, recents = before.recents),
        started.copy(phase = ConnectionPhase.Connecting),
        started.copy(phase = ConnectionPhase.Disconnecting),
    ).map { it.copy(connectTarget = target).displayed() }

    @Test
    fun anAttemptNeverShowsAnotherServer() {
        val explore = state.copy(activeDomain = ConfigDomain.Explore, recents = listOf(entry(RecentKind.WireGuard, "w1")))
        val wireGuard = ConnectTarget(ConnectionOwner.WireGuard, "w1")
        val onWireGuard = explore.copy(wireGuard = state.wireGuard.copy(activeProfileId = "w1"))
        // The engine that ran last was Explore's: its server used to flash up here.
        assertEquals(setOf("w1"), steps(wireGuard, explore, onWireGuard).map { currentHomeServer(it)?.id }.toSet())
        assertEquals(
            setOf("w1"),
            steps(wireGuard, explore.copy(phase = ConnectionPhase.Connected), onWireGuard).map { currentHomeServer(it)?.id }.toSet(),
        )
        val onOpenVpn = onWireGuard.copy(
            wireGuard = state.wireGuard,
            openVpn = state.openVpn.copy(activeServerId = "o1"),
        )
        assertEquals(
            setOf("o1"),
            steps(ConnectTarget(ConnectionOwner.OpenVpn, "o1"), onWireGuard, onOpenVpn).map { currentHomeServer(it)?.id }.toSet(),
        )
        assertEquals(
            setOf("e1"),
            steps(ConnectTarget(ConnectionOwner.Explore, "e1"), onWireGuard, explore).map { currentHomeServer(it)?.id }.toSet(),
        )
        assertEquals(
            setOf("h1"),
            steps(ConnectTarget(ConnectionOwner.Home, "h1"), onOpenVpn, state).map { currentHomeServer(it)?.id }.toSet(),
        )
    }

    @Test
    fun aSettledAttemptNoLongerDecides() {
        val target = ConnectTarget(ConnectionOwner.WireGuard, "w1")
        assertEquals("h1", currentHomeServer(state.copy(connectTarget = target))?.id)
        assertEquals(
            "e1",
            currentHomeServer(
                state.copy(connectTarget = target, phase = ConnectionPhase.Connected, activeDomain = ConfigDomain.Explore)
            )?.id,
        )
    }

    @Test
    fun theLightningStandsForNoHistoryAndForASearch() {
        assertEquals(true, state.showsAutomatic)
        assertEquals(false, state.copy(homeChosen = true).showsAutomatic)
        val known = state.copy(recents = listOf(entry(RecentKind.WireGuard, "w1"), entry(RecentKind.Home, "h2")))
        assertEquals(false, known.showsAutomatic)
        val searching = known.copy(automatic = true, phase = ConnectionPhase.Connecting)
        assertEquals(true, searching.showsAutomatic)
        // No server is in use yet, whichever one is being tried.
        assertEquals(listOf("w1", "h2"), visibleRecents(searching.copy(selectedHome = "h2")).map { it.id })
        assertEquals(false, searching.copy(phase = ConnectionPhase.Connected).showsAutomatic)
    }

    @Test
    fun aFirstServerChosenElsewhereIsShownWhileItConnects() {
        val target = ConnectTarget(ConnectionOwner.WireGuard, "w1")
        val connecting = state.copy(connectRequested = true, connectTarget = target).displayed()
        assertEquals(false, connecting.showsAutomatic)
        assertEquals("w1", currentHomeServer(connecting)?.id)
    }

    @Test
    fun homeStartsTheLastServerThatWorkedFromAnySection() {
        fun last(kind: RecentKind, id: String) = homeTarget(state.copy(recents = listOf(entry(kind, id), entry(RecentKind.Home, "h2"))))
        assertEquals("w1", last(RecentKind.WireGuard, "w1")?.id)
        assertEquals("o1", last(RecentKind.OpenVpn, "o1")?.id)
        assertEquals("e1", last(RecentKind.Explore, "e1")?.id)
        // It is gone: back to the Home server.
        assertEquals("h1", last(RecentKind.WireGuard, "deleted")?.id)
    }

    @Test
    fun aNewerChoiceInHomeGoesFirst() {
        val recents = listOf(entry(RecentKind.WireGuard, "w1"))
        assertEquals("h1", homeTarget(state.copy(recents = recents, homeChosen = true))?.id)
    }

    @Test
    fun automaticSelectionTestsAgainInsteadOfRepeatingItsLastServer() {
        assertNull(lastUsedServer(state.copy(recents = listOf(entry(RecentKind.Home, "h2")), autoSelect = true)))
        assertEquals("w1", lastUsedServer(state.copy(recents = listOf(entry(RecentKind.WireGuard, "w1")), autoSelect = true))?.id)
    }

    @Test
    fun theLastServerIsKnownWhileItsListStillLoads() {
        val loading = HardVpnUiState(homeLoading = true, recents = listOf(entry(RecentKind.Home, "h1", "Home 1")))
        assertEquals("Home 1", homeTarget(loading)?.name)
        assertNull(homeTarget(loading.copy(homeLoading = false)))
    }

    @Test
    fun aNewInstallUsesTheBestServerOfTheFirstSectionThatHasAny() {
        val fresh = state.copy(selectedHome = null, selectedExplore = null)
        assertEquals("h1", homeTarget(fresh)?.id)
        val withoutHome = fresh.copy(home = DomainSnapshot())
        assertEquals("e1", homeTarget(withoutHome)?.id)
        val openVpn = OpenVpnUiState(
            servers = listOf(OpenVpnServerUi("o1", "Japan", "JP", "Gate"), OpenVpnServerUi("o2", "Korea", "KR", "Gate")),
            pings = mapOf("o2" to 50L),
        )
        assertEquals("o2", homeTarget(withoutHome.copy(explore = DomainSnapshot(), openVpn = openVpn))?.id)
        assertEquals("w1", homeTarget(HardVpnUiState(wireGuard = state.wireGuard))?.id)
        assertNull(homeTarget(HardVpnUiState()))
    }

    @Test
    fun unmeasuredServersAreLeftToTheTestBeforeConnecting() {
        val fresh = HardVpnUiState(home = DomainSnapshot(servers = listOf(server("h2", "Home 2", ConfigDomain.Home))))
        assertNull(homeTarget(fresh))
        assertEquals(RecentKind.Home, homeFallback(fresh))
    }

    private fun titles(vararg servers: Pair<String, String?>): List<String> = recentTitles(
        servers.map { (name, _) -> HomeServer(RecentKind.Home, name, name) },
        servers.map { it.second },
    )

    @Test
    fun onlyServerOfACountryIsNamedAfterIt() {
        assertEquals(listOf("Germany", "Japan"), titles("DE Speed 01" to "Germany", "JP 7" to "Japan"))
    }

    @Test
    fun wireGuardProfilesNeverShowTheirStoredName() {
        fun names(vararg stored: String) =
            withWireGuardNames(stored.map { WgProfileUi(it, it, 1, true) }, "WireGuard Server").map { it.name }
        assertEquals(listOf("WireGuard Server"), names("WARP"))
        assertEquals(listOf("WireGuard Server 2", "WireGuard Server"), names("Cloudflare", "AmneziaWG profile"))
    }

    @Test
    fun aTitleNamesTheCountryAndTheNumberOfTheServer() {
        fun title(name: String) = numberedTitle(HomeServer(RecentKind.Home, "x", name), "Germany")
        assertEquals("Germany 01", title("Speed Server 01"))
        assertEquals("Germany", title("DE fast"))
    }

    @Test
    fun onlyThePublishersServersAreOfficial() {
        val own = server("h1", "Home 1", ConfigDomain.Home).copy(official = true)
        val both = state.copy(home = DomainSnapshot(servers = listOf(own, server("h2", "Home 2", ConfigDomain.Home))))
        assertEquals(true, homeTarget(both)?.official)
        assertEquals(false, homeTarget(both.copy(selectedHome = "h2"))?.official)
    }

    @Test
    fun serversOfOneCountryShowTheirNumber() {
        assertEquals(
            listOf("Germany 01", "Germany ۱۲", "Japan"),
            titles("Speed Server 01" to "Germany", "سرور ۱۲ TLS" to "Germany", "JP" to "Japan"),
        )
    }

    @Test
    fun namesStayWhenNumbersDoNotTellServersApart() {
        assertEquals(
            listOf("Fast 01", "Slow 01", "Backup", "WARP"),
            titles("Fast 01" to "Germany", "Slow 01" to "Germany", "Backup" to "Germany", "WARP" to null),
        )
    }
}
