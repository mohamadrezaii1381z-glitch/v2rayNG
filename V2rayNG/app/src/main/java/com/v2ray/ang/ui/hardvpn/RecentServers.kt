package com.v2ray.ang.ui.hardvpn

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
)

/** More than are shown, because entries whose server was deleted are skipped. */
private const val MAX_STORED_RECENTS = 8
const val MAX_SHOWN_RECENTS = 4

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

private fun SafeServer.toHomeServer(kind: RecentKind) = HomeServer(kind, guid, displayName, countryCode, pingMs)

/**
 * The server Home describes: the one in use, whatever engine runs it, otherwise the user's own
 * Home server, which is also what the connect button starts.
 */
fun currentHomeServer(state: HardVpnUiState): HomeServer? {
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
    val id = state.selectedHome ?: return null
    state.home.servers.firstOrNull { it.guid == id }?.let { return it.toHomeServer(RecentKind.Home) }
    // The list may still be loading; the active server's details are already known then.
    if (state.activeDomain != ConfigDomain.Home || state.activeServerName.isBlank()) return null
    return HomeServer(RecentKind.Home, id, state.activeServerName, state.activeServerCountryCode, state.activeServerPing)
}

/**
 * Recent servers that still exist, without the one Home already describes. An Xray list update
 * gives its servers new ids, so a server is also recognised by its name within its section.
 */
fun visibleRecents(state: HardVpnUiState): List<HomeServer> {
    val current = currentHomeServer(state)
    return state.recents.mapNotNull { entry ->
        when (entry.kind) {
            RecentKind.Home -> state.home.servers.find(entry)?.toHomeServer(entry.kind)
            RecentKind.Explore -> state.explore.servers.find(entry)?.toHomeServer(entry.kind)
            RecentKind.WireGuard -> state.wireGuard.profiles.firstOrNull { it.id == entry.id }
                ?.let { HomeServer(entry.kind, it.id, it.name) }

            RecentKind.OpenVpn -> state.openVpn.servers.firstOrNull { it.id == entry.id }
                ?.let { HomeServer(entry.kind, it.id, it.name, it.countryCode) }

            null -> null
        }
    }
        .filterNot { it.kind == current?.kind && it.id == current.id }
        .distinctBy { it.kind to it.id }
        .take(MAX_SHOWN_RECENTS)
}

private fun List<SafeServer>.find(entry: RecentEntry): SafeServer? =
    firstOrNull { it.guid == entry.id } ?: firstOrNull { it.displayName == entry.name }
