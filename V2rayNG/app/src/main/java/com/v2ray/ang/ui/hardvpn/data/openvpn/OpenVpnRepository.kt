package com.v2ray.ang.ui.hardvpn.data.openvpn

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.ui.hardvpn.data.AndroidKeystoreKeyProvider
import com.v2ray.ang.ui.hardvpn.data.WireGuardConfigStore
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A subscription shipped with the app. [id] is persisted, so it must never be reused. */
data class OpenVpnSource(val id: String, val name: String, val url: String)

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

    suspend fun servers(): List<OpenVpnServerUi> = withContext(Dispatchers.IO) {
        sources.flatMap { source ->
            load(source.id).map { OpenVpnServerUi(it.id, it.name, it.countryCode, source.name) }
        }.distinctBy { it.id }
    }

    /** Engine use only. */
    suspend fun config(serverId: String): OpenVpnConfig? = withContext(Dispatchers.IO) {
        sources.firstNotNullOfOrNull { source ->
            load(source.id).firstOrNull { it.id == serverId }?.config
        }
    }

    /** Latency test use only. */
    suspend fun probeTargets(): List<OpenVpnProbeTarget> = withContext(Dispatchers.IO) {
        sources.flatMap { load(it.id) }.distinctBy { it.id }.map { OpenVpnProbeTarget(it.id, it.config) }
    }

    fun selectedServerId(): String? =
        MmkvManager.decodeSettingsString(KEY_SELECTED)?.takeIf { it.isNotBlank() }

    fun selectServer(serverId: String) {
        MmkvManager.encodeSettings(KEY_SELECTED, serverId)
    }

    /** Server of the tunnel this process started, so a reopened screen can attribute it. */
    fun activeServerId(): String? =
        MmkvManager.decodeSettingsString(KEY_ACTIVE)?.takeIf { it.isNotBlank() }

    fun setActiveServerId(serverId: String?) {
        MmkvManager.encodeSettings(KEY_ACTIVE, serverId.orEmpty())
    }

    /** Time of the last successful download of any source; 0 when there was none. */
    fun lastUpdatedAt(): Long = MmkvManager.decodeSettingsLong(KEY_LAST_UPDATED, 0L)

    suspend fun refresh(): OpenVpnRefreshReport = withContext(Dispatchers.IO) {
        val results = sources.map { refreshSource(it) }
        OpenVpnRefreshReport(
            updatedSources = results.count { it },
            failedSources = results.count { !it },
        )
    }

    private fun refreshSource(source: OpenVpnSource): Boolean {
        val body = try {
            require(source.url.startsWith("https://")) { "OpenVPN sources must use HTTPS" }
            HttpUtil.getUrlContentWithUserAgent(UrlContentRequest(url = source.url))
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "OpenVPN refresh: download failed, source=${source.id}", e)
            null
        }
        val decision = decideOpenVpnRefresh(body)
        if (decision !is OpenVpnRefreshDecision.Replace) return false
        return try {
            store.save(source.id, JsonUtil.toJson(decision.servers.toTypedArray()))
            MmkvManager.encodeSettings(KEY_LAST_UPDATED, System.currentTimeMillis())
            true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "OpenVPN refresh: save failed, source=${source.id}", e)
            false
        }
    }

    private fun load(sourceId: String): List<OpenVpnServer> {
        val json = store.load(sourceId) ?: return emptyList()
        return JsonUtil.fromJsonSafe(json, Array<OpenVpnServer>::class.java)?.toList().orEmpty()
    }

    private companion object {
        const val KEY_ACTIVE = "hardvpn_openvpn_active"
        const val KEY_LAST_UPDATED = "hardvpn_openvpn_last_updated"
        const val KEY_SELECTED = "hardvpn_openvpn_selected"
    }
}
