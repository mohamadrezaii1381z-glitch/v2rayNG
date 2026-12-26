package com.v2ray.ang.ui.hardvpn.data.openvpn

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.hardvpn.data.AndroidKeystoreKeyProvider
import com.v2ray.ang.ui.hardvpn.data.WireGuardConfigStore
import com.v2ray.ang.ui.hardvpn.data.ListUpdateFailures
import com.v2ray.ang.ui.hardvpn.data.UpdateRoute
import com.v2ray.ang.ui.hardvpn.data.isListOverdue
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A subscription shipped with the app. [id] is persisted, so it must never be reused. */
data class OpenVpnSource(
    val id: String,
    val name: String,
    /** Addresses of the same list, tried in order until one answers. */
    val urls: List<String>,
    /** Copy of the list inside the APK, for a first start on a network that blocks [urls]. */
    val starterAsset: String? = null,
)

/** The only server shape screens receive: no address, port, certificate or credential. */
data class OpenVpnServerUi(
    val id: String,
    val name: String,
    val countryCode: String?,
    val sourceName: String,
)

data class OpenVpnRefreshReport(val updatedSources: Int = 0, val failedSources: Int = 0)

/** What one download means for the stored list. */
sealed interface OpenVpnRefreshDecision {
    data class Replace(val servers: List<OpenVpnServer>) : OpenVpnRefreshDecision
    data object KeepPrevious : OpenVpnRefreshDecision
}

/**
 * A failed, empty or unusable download never discards the last working list. The one exception is
 * a list that says it is complete ([OpenVpnFeed.complete]) and has no servers: its last donor
 * withdrew, so their server must leave the device.
 */
fun decideOpenVpnRefresh(body: String?): OpenVpnRefreshDecision {
    val feed = body?.let { OpenVpnFeedParser.parse(it) } ?: return OpenVpnRefreshDecision.KeepPrevious
    val withdrawn = feed.complete && feed.rejected == 0
    return if (feed.servers.isEmpty() && !withdrawn) OpenVpnRefreshDecision.KeepPrevious
    else OpenVpnRefreshDecision.Replace(feed.servers)
}

/**
 * Servers whose last connection attempt failed, with the time of it. Kept for half a day only: a
 * volunteer server that was full or filtered may work again.
 */
data class OpenVpnFailures(val at: Map<String, Long> = emptyMap()) {

    fun after(serverId: String, connected: Boolean, now: Long): OpenVpnFailures {
        val current = at.filterValues { isRecent(it, now) } - serverId
        return OpenVpnFailures(if (connected) current else current + (serverId to now))
    }

    fun ids(now: Long): Set<String> = at.filterValues { isRecent(it, now) }.keys

    fun encode(): Set<String> = encodeIdNumbers(at)

    companion object {
        const val KEEP_MS = 12 * 60 * 60_000L

        fun decode(entries: Set<String>?): OpenVpnFailures = OpenVpnFailures(decodeIdNumbers(entries))

        private fun isRecent(time: Long, now: Long) = now - time in 0..KEEP_MS
    }
}

internal fun encodeIdNumbers(numbers: Map<String, Long>): Set<String> = numbers.map { (id, number) -> "$id $number" }.toSet()

internal fun decodeIdNumbers(entries: Set<String>?): Map<String, Long> =
    entries.orEmpty().mapNotNull { entry ->
        entry.substringAfter(' ', "").toLongOrNull()?.let { entry.substringBefore(' ') to it }
    }.toMap()

/** Best first: measured servers by ping, then unmeasured ones, then those that recently refused. */
fun openVpnOrder(pings: Map<String, Long>, failedIds: Set<String>): Comparator<String> =
    compareBy({ it in failedIds }, { pings[it] ?: Long.MAX_VALUE })

/** Unlike other lists, one that was downloaded empty is not overdue: its last donor withdrew. */
internal fun isOpenVpnListOverdue(updatedAt: Long, now: Long): Boolean =
    isListOverdue(updatedAt, now, serverCount = 1)

/**
 * Downloads a list by each route in turn until one gives a usable list. A route may be blocked, or
 * answer with a block page instead of the list. [onFailure] gets the route and what it threw.
 */
fun <Route> refreshOpenVpnByRoutes(
    routes: List<Route>,
    onFailure: (Route, Exception) -> Unit = { _, _ -> },
    download: (Route) -> String,
): OpenVpnRefreshDecision {
    for (route in routes) {
        val body = try {
            download(route)
        } catch (e: Exception) {
            onFailure(route, e)
            continue
        }
        val decision = decideOpenVpnRefresh(body)
        if (decision is OpenVpnRefreshDecision.Replace) return decision
        onFailure(route, IOException("Not a server list"))
    }
    return OpenVpnRefreshDecision.KeepPrevious
}

/**
 * Storage and daily refresh of the OpenVPN section.
 *
 * Separate from HardVpnRepository because these profiles are not Xray profiles: they are owned
 * by a different engine and must not appear in v2rayNG's own server storage. Lists are encrypted
 * at rest with the same Keystore-backed store as WireGuard configurations.
 */
class OpenVpnRepository(
    context: Context,
    val sources: List<OpenVpnSource> = OpenVpnSources.ALL,
) {
    private val store = WireGuardConfigStore(File(context.applicationContext.filesDir, "openvpn")) {
        AndroidKeystoreKeyProvider.getOrCreateKey()
    }

    private val assets = context.applicationContext.assets
    private val starterLists = ConcurrentHashMap<String, List<OpenVpnServer>>()

    suspend fun servers(): List<OpenVpnServerUi> = withContext(Dispatchers.IO) {
        sources.flatMap { source ->
            load(source).map { OpenVpnServerUi(it.id, it.name, it.countryCode, source.name) }
        }.distinctBy { it.id }
    }

    /** Engine use only. */
    suspend fun config(serverId: String): OpenVpnConfig? = withContext(Dispatchers.IO) {
        sources.firstNotNullOfOrNull { source ->
            load(source).firstOrNull { it.id == serverId }?.config
        }
    }

    /** Latency test use only. */
    suspend fun probeTargets(): List<OpenVpnProbeTarget> = withContext(Dispatchers.IO) {
        sources.flatMap { load(it) }.distinctBy { it.id }.map { OpenVpnProbeTarget(it.id, it.config) }
    }

    fun selectedServerId(): String? =
        MmkvManager.decodeSettingsString(KEY_SELECTED)?.takeIf { it.isNotBlank() }

    fun selectServer(serverId: String) {
        MmkvManager.encodeSettings(KEY_SELECTED, serverId)
    }

    fun failedServerIds(): Set<String> = failures().ids(System.currentTimeMillis())

    fun recordConnectResult(serverId: String, connected: Boolean) {
        val updated = failures().after(serverId, connected, System.currentTimeMillis())
        MmkvManager.encodeSettings(KEY_FAILURES, updated.encode().toMutableSet())
    }

    /** Results of the last latency tests, kept until the next one replaces them. */
    fun storedPings(): Map<String, Long> =
        decodeIdNumbers(MmkvManager.decodeSettingsStringSet(KEY_PINGS))

    fun storePings(pings: Map<String, Long>, measuredAt: Long) {
        MmkvManager.encodeSettings(KEY_PINGS, encodeIdNumbers(pings).toMutableSet())
        MmkvManager.encodeSettings(KEY_PINGED_AT, measuredAt)
    }

    fun pingedAt(): Long = MmkvManager.decodeSettingsLong(KEY_PINGED_AT, 0L)

    private fun failures() = OpenVpnFailures.decode(MmkvManager.decodeSettingsStringSet(KEY_FAILURES))

    /** Server of the tunnel this process started, so a reopened screen can attribute it. */
    fun activeServerId(): String? =
        MmkvManager.decodeSettingsString(KEY_ACTIVE)?.takeIf { it.isNotBlank() }

    fun setActiveServerId(serverId: String?) {
        MmkvManager.encodeSettings(KEY_ACTIVE, serverId.orEmpty())
    }

    /** Time of the last successful download of any source; 0 when there was none. */
    fun lastUpdatedAt(): Long = MmkvManager.decodeSettingsLong(KEY_LAST_UPDATED, 0L)

    /** Time of the last download of the source that waits longest; 0 when one never succeeded. */
    fun oldestUpdateAt(): Long = sources.minOfOrNull { updatedAt(it) } ?: 0L

    /** A list is about a day old and its last failure, if any, is long enough ago for [route]. */
    fun hasDueList(route: UpdateRoute, hasServers: Boolean): Boolean = sources.any { isDue(it, route, hasServers) }

    private fun isDue(source: OpenVpnSource, route: UpdateRoute, hasServers: Boolean): Boolean =
        isOpenVpnListOverdue(updatedAt(source), System.currentTimeMillis()) &&
                ListUpdateFailures.mayTry(source.id, route, hasServers)

    fun hasOverdueList(): Boolean =
        sources.any { isOpenVpnListOverdue(updatedAt(it), System.currentTimeMillis()) }

    /** @param dueOnly skips lists that are fresh or failed a short time ago; see [hasDueList] */
    suspend fun refresh(
        route: UpdateRoute?,
        dueOnly: Boolean = false,
    ): OpenVpnRefreshReport = withContext(Dispatchers.IO) {
        val results = sources
            .filter { !dueOnly || (route != null && isDue(it, route, hasServers = true)) }
            .map { source ->
                refreshSource(source).also { ListUpdateFailures.record(source.id, route, updated = it) }
            }
        OpenVpnRefreshReport(
            updatedSources = results.count { it },
            failedSources = results.count { !it },
        )
    }

    private fun updatedAt(source: OpenVpnSource): Long =
        MmkvManager.decodeSettingsLong(KEY_SOURCE_UPDATED + source.id, 0L)

    private fun refreshSource(source: OpenVpnSource): Boolean {
        // This app stays outside its own Xray VPN, so a list that is blocked on the user's network
        // is reached through the local proxy. Without a running core that port refuses at once.
        val routes = source.urls.filter { it.startsWith("https://") }
            .flatMap { listOf(it to SettingsManager.getHttpPort(), it to DIRECT) }
        val decision = refreshOpenVpnByRoutes(
            routes = routes,
            onFailure = { (url, port), e ->
                val address = source.urls.indexOf(url) + 1
                val route = if (port == DIRECT) "direct" else "proxy"
                LogUtil.e(
                    AppConfig.TAG,
                    "OpenVPN refresh: no usable list, source=${source.id} address=$address route=$route",
                    e
                )
            },
        ) { (url, port) ->
            HttpUtil.getUrlContentWithUserAgent(
                UrlContentRequest(
                    url = url,
                    totalTimeout = DOWNLOAD_TIMEOUT_MS,
                    answerTimeout = ANSWER_TIMEOUT_MS,
                    httpPort = port,
                    proxyUsername = SettingsManager.getSocksUsername(),
                    proxyPassword = SettingsManager.getSocksPassword(),
                )
            )
        }
        if (decision !is OpenVpnRefreshDecision.Replace) return false
        return try {
            store.save(source.id, JsonUtil.toJson(decision.servers.toTypedArray()))
            val now = System.currentTimeMillis()
            MmkvManager.encodeSettings(KEY_LAST_UPDATED, now)
            MmkvManager.encodeSettings(KEY_SOURCE_UPDATED + source.id, now)
            true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "OpenVPN refresh: save failed, source=${source.id}", e)
            false
        }
    }

    private fun load(source: OpenVpnSource): List<OpenVpnServer> {
        val json = store.load(source.id) ?: return starterList(source)
        return JsonUtil.fromJsonSafe(json, Array<OpenVpnServer>::class.java)?.toList().orEmpty()
    }

    /** Shown until the first download succeeds; it does not count as an update. */
    private fun starterList(source: OpenVpnSource): List<OpenVpnServer> {
        val asset = source.starterAsset ?: return emptyList()
        starterLists[source.id]?.let { return it }
        return try {
            val text = assets.open(asset).bufferedReader().use { it.readText() }
            OpenVpnFeedParser.parse(text).servers.also { starterLists[source.id] = it }
        } catch (e: IOException) {
            LogUtil.e(AppConfig.TAG, "OpenVPN starter list: read failed, source=${source.id}", e)
            emptyList()
        }
    }

    private companion object {
        const val DIRECT = 0
        const val DOWNLOAD_TIMEOUT_MS = 90_000
        const val ANSWER_TIMEOUT_MS = 20_000
        const val KEY_ACTIVE = "hardvpn_openvpn_active"
        const val KEY_FAILURES = "hardvpn_openvpn_failures"
        const val KEY_LAST_UPDATED = "hardvpn_openvpn_last_updated"
        const val KEY_SOURCE_UPDATED = "hardvpn_openvpn_updated_"
        const val KEY_PINGED_AT = "hardvpn_openvpn_pinged_at"
        const val KEY_PINGS = "hardvpn_openvpn_pings"
        const val KEY_SELECTED = "hardvpn_openvpn_selected"
    }
}
