package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.BuildConfig
import com.v2ray.ang.ui.hardvpn.ConfigDomain
import com.v2ray.ang.ui.hardvpn.SafeServer
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSource

/**
 * A server list shipped with the app. The app downloads it, so servers change without an update.
 *
 * @property id persisted; stays the same when the name or the addresses change
 * @property urls addresses of the same list, tried in order until one answers
 */
data class BuiltInSource(
    val id: String,
    val domain: ConfigDomain,
    val name: String,
    val urls: List<String>,
)

/**
 * The publisher's own lists, set in `hardvpn-servers.properties` when the app is built. That file
 * is not part of the repository. See `hardvpn-servers.properties.example`.
 */
object BuiltInSources {

    const val ID_PREFIX = "hardvpn_builtin_"

    /** Below a day, because the background check runs every six hours. */
    const val MAX_AGE_MS = 20L * 60 * 60 * 1000

    private val configured = parseBuiltInSources(BuildConfig.BUILT_IN_SOURCES)

    val xray: List<BuiltInSource> = listOfNotNull(
        DonatedServers.xrayFeedUrl?.let {
            BuiltInSource(DonatedServers.EXPLORE_SOURCE_ID, ConfigDomain.Explore, "Donated servers", listOf(it))
        },
    ) + configured.xray

    val openVpn: List<OpenVpnSource> = configured.openVpn

    fun find(sourceId: String): BuiltInSource? = xray.firstOrNull { it.id == sourceId }
}

/** True for a list that is empty or was not downloaded for about a day. A clock set back counts. */
internal fun isListOverdue(lastUpdatedMs: Long, nowMs: Long, serverCount: Int): Boolean =
    serverCount == 0 || lastUpdatedMs <= 0L || nowMs - lastUpdatedMs !in 0..BuiltInSources.MAX_AGE_MS

/** The server that took the place of [selected] after a list update, null when none is needed or known. */
internal fun renumberedServer(selected: String, name: String?, servers: List<SafeServer>): SafeServer? {
    if (name.isNullOrBlank() || servers.any { it.guid == selected }) return null
    return servers.filter { it.displayName == name }.minByOrNull { it.pingMs ?: Long.MAX_VALUE }
}

internal data class ParsedSources(val xray: List<BuiltInSource>, val openVpn: List<OpenVpnSource>)

/** Reads the lines the build writes: slot, name and addresses, separated by tabs and spaces. */
internal fun parseBuiltInSources(text: String): ParsedSources {
    val xray = mutableListOf<BuiltInSource>()
    val openVpn = mutableListOf<OpenVpnSource>()
    text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
        val (slot, name, addresses) = line.split('\t')
        val id = BuiltInSources.ID_PREFIX + slot.replace('.', '_')
        val urls = addresses.split(' ').filter { it.startsWith("https://") }
        if (urls.isEmpty()) return@forEach
        when (slot.substringBefore('.')) {
            "home" -> xray += BuiltInSource(id, ConfigDomain.Home, name, urls)
            "explore" -> xray += BuiltInSource(id, ConfigDomain.Explore, name, urls)
            "openvpn" -> openVpn += OpenVpnSource(id, name, urls.first())
        }
    }
    return ParsedSources(xray, openVpn)
}
