package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.ConnectionOwner
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnServerUi
import com.v2ray.ang.ui.hardvpn.data.openvpn.openVpnOrder

/** Section a recently connected server belongs to; it decides which engine a tap uses. */
enum class RecentKind { Home, Explore, WireGuard, OpenVpn }

/**
 * A server that really connected, newest first in storage. Only the opaque id and the display
 * name are kept. [kind] is null when a newer app version stored a section unknown to this one.
 */
data class RecentEntry(val kind: RecentKind?, val id: String, val name: String)

/** Safe projection for Home. [pingMs] is a real measurement, only known for Xray servers here. */
data class HomeServer(
    val kind: RecentKind,
    val id: String,
    val name: String,
    val countryCode: String? = null,
    val pingMs: Long? = null,
    val official: Boolean = false,
)

/** More than are shown, because entries whose server was deleted are skipped. */
private const val MAX_STORED_RECENTS = 8
const val MAX_SHOWN_RECENTS = 3

/** Moves [entry] to the front, replacing an older record of the same server. */
fun addRecent(entries: List<RecentEntry>, entry: RecentEntry): List<RecentEntry> =
    (listOf(entry) + entries.filterNot { it.kind == entry.kind && (it.id == entry.id || it.sameRenumbered(entry)) })
        .take(MAX_STORED_RECENTS)

/**
 * Xray lists give a server a new id on every update. WireGuard and OpenVPN ids are stable, and
 * OpenVPN names are often only the country, so a name never identifies a server there.
 */
private fun RecentEntry.sameRenumbered(other: RecentEntry): Boolean =
    (kind == RecentKind.Home || kind == RecentKind.Explore) && name == other.name

private fun SafeServer.toHomeServer(kind: RecentKind) = HomeServer(kind, guid, displayName, countryCode, pingMs, official)

/**
 * The server Home describes: the one being connected or in use, whatever engine runs it, otherwise
 * the one its connect button starts.
 */
fun currentHomeServer(state: HardVpnUiState): HomeServer? {
    val attempt = state.attempt
    // The automatic connection is still looking for one.
    if (state.autoSearching && attempt == null) return null
    when (attempt?.owner) {
        // Automatic selection moves the selection of its section to the server it found.
        ConnectionOwner.Home ->
            return (state.home.servers.firstOrNull { it.guid == state.selectedHome } ?: state.home.servers.fastest())
                ?.toHomeServer(RecentKind.Home)

        ConnectionOwner.Explore ->
            return (state.explore.servers.firstOrNull { it.guid == state.selectedExplore } ?: state.explore.servers.fastest())
                ?.toHomeServer(RecentKind.Explore)

        ConnectionOwner.WireGuard -> state.wireGuard.profiles.firstOrNull { it.id == attempt.id }
            ?.let { return HomeServer(RecentKind.WireGuard, it.id, it.name) }

        ConnectionOwner.OpenVpn ->
            (state.openVpn.servers.firstOrNull { it.id == attempt.id } ?: bestOpenVpnServer(state.openVpn))
                ?.let { return HomeServer(RecentKind.OpenVpn, it.id, it.name, it.countryCode) }

        ConnectionOwner.Manual, ConnectionOwner.None, null -> Unit
    }
    state.wireGuard.activeProfileId?.let { id ->
        val name = state.wireGuard.profiles.firstOrNull { it.id == id }?.name.orEmpty()
        return HomeServer(RecentKind.WireGuard, id, name)
    }
    state.openVpn.activeServerId?.let { id ->
        val server = state.openVpn.servers.firstOrNull { it.id == id }
        return HomeServer(RecentKind.OpenVpn, id, server?.name.orEmpty(), server?.countryCode)
    }
    if (state.activeDomain == ConfigDomain.Explore && (state.isConnected || state.isBusy)) {
        val id = state.selectedExplore ?: return null
        return state.explore.servers.firstOrNull { it.guid == id }?.toHomeServer(RecentKind.Explore)
            ?: HomeServer(RecentKind.Explore, id, state.activeServerName, state.activeServerCountryCode, state.activeServerPing)
    }
    return homeTarget(state)
}

/**
 * The server of the last successful connection, whatever section it belongs to. Null when it no
 * longer exists, when the user chose something else in Home since then, or when Home selects
 * automatically and would test again.
 */
fun lastUsedServer(state: HardVpnUiState): HomeServer? {
    if (state.homeChosen) return null
    val entry = state.recents.firstOrNull() ?: return null
    if (entry.kind == RecentKind.Home && state.autoSelect) return null
    val stillLoading = when (entry.kind) {
        RecentKind.Home -> state.homeLoading && state.home.servers.isEmpty()
        RecentKind.Explore -> state.exploreLoading && state.explore.servers.isEmpty()
        RecentKind.OpenVpn -> state.openVpn.loading && state.openVpn.servers.isEmpty()
        RecentKind.WireGuard, null -> false
    }
    return state.resolve(entry) ?: entry.kind?.takeIf { stillLoading }?.let { HomeServer(it, entry.id, entry.name) }
}

/**
 * What the Home button starts, so nobody has to choose a server first: the last used server, then
 * the chosen Home server, then the best measured one of the first section that has servers. Null
 * while that section is unmeasured; connecting then tests it, see [homeFallback].
 */
fun homeTarget(state: HardVpnUiState): HomeServer? {
    lastUsedServer(state)?.let { return it }
    state.home.servers.firstOrNull { it.guid == state.selectedHome }?.let { return it.toHomeServer(RecentKind.Home) }
    return when (homeFallback(state)) {
        RecentKind.Home -> state.home.servers.fastest()?.toHomeServer(RecentKind.Home)
        RecentKind.Explore -> state.explore.servers.fastest()?.toHomeServer(RecentKind.Explore)
        RecentKind.OpenVpn -> bestOpenVpnServer(state.openVpn)
            ?.let { HomeServer(RecentKind.OpenVpn, it.id, it.name, it.countryCode) }

        RecentKind.WireGuard -> state.wireGuard.profiles.first().let { HomeServer(RecentKind.WireGuard, it.id, it.name) }
        null -> null
    }
}

/** The section Home uses without a last server; the publisher's own Home list comes first. */
fun homeFallback(state: HardVpnUiState): RecentKind? = when {
    state.home.servers.isNotEmpty() -> RecentKind.Home
    state.explore.servers.isNotEmpty() -> RecentKind.Explore
    state.openVpn.servers.isNotEmpty() -> RecentKind.OpenVpn
    state.wireGuard.profiles.isNotEmpty() -> RecentKind.WireGuard
    else -> null
}

/** Best real ping without a recent failure, otherwise the first of the list. */
fun bestOpenVpnServer(openVpn: OpenVpnUiState): OpenVpnServerUi? =
    openVpn.servers.minWithOrNull(compareBy(openVpnOrder(openVpn.pings, openVpn.failedIds)) { it.id })

private fun List<SafeServer>.fastest(): SafeServer? = filter { it.hasMeasuredPing }.minByOrNull { it.pingMs ?: Long.MAX_VALUE }

private fun HardVpnUiState.resolve(entry: RecentEntry): HomeServer? = when (entry.kind) {
    RecentKind.Home -> home.servers.find(entry)?.toHomeServer(entry.kind)
    RecentKind.Explore -> explore.servers.find(entry)?.toHomeServer(entry.kind)
    RecentKind.WireGuard -> wireGuard.profiles.firstOrNull { it.id == entry.id }
        ?.let { HomeServer(entry.kind, it.id, it.name) }

    RecentKind.OpenVpn -> openVpn.servers.firstOrNull { it.id == entry.id }
        ?.let { HomeServer(entry.kind, it.id, it.name, it.countryCode) }

    null -> null
}

/**
 * Recent servers that still exist, without the one Home already describes. An Xray list update
 * gives its servers new ids, so a server is also recognised by its name within its section.
 */
fun visibleRecents(state: HardVpnUiState): List<HomeServer> {
    val current = if (state.showsAutomatic) null else currentHomeServer(state)
    return state.recents.mapNotNull { state.resolve(it) }
        .filterNot { it.kind == current?.kind && it.id == current.id }
        .distinctBy { it.kind to it.id }
        .take(MAX_SHOWN_RECENTS)
}

private fun List<SafeServer>.find(entry: RecentEntry): SafeServer? =
    firstOrNull { it.guid == entry.id } ?: firstOrNull { it.displayName == entry.name }

private val LastNumber = Regex("""(\p{Nd}{1,4})\P{Nd}*$""")

/** Country with the last number of the server's name, so that servers of one country differ. */
fun numberedTitle(server: HomeServer, country: String): String =
    LastNumber.find(server.name)?.let { "$country ${it.groupValues[1]}" } ?: country

/**
 * Short titles that tell the tiles apart: the country alone when only one server is there,
 * otherwise with the last number of the server's name, and the full name when that is not enough.
 */
fun recentTitles(servers: List<HomeServer>, countries: List<String?>): List<String> {
    val short = servers.mapIndexed { index, server ->
        val country = countries[index]
        when {
            country == null -> server.name
            countries.count { it == country } == 1 -> country
            else -> LastNumber.find(server.name)?.let { "$country ${it.groupValues[1]}" } ?: server.name
        }
    }
    return short.mapIndexed { index, title ->
        if (short.count { it == title } == 1) title else servers[index].name
    }
}
