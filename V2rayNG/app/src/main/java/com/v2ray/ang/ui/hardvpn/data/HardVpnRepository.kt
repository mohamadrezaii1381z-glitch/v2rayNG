package com.v2ray.ang.ui.hardvpn.data

import androidx.annotation.StringRes
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.ui.hardvpn.ConfigDomain
import com.v2ray.ang.ui.hardvpn.WgProfileUi
import com.v2ray.ang.ui.hardvpn.DomainSnapshot
import com.v2ray.ang.ui.hardvpn.RecentEntry
import com.v2ray.ang.ui.hardvpn.RefreshReport
import com.v2ray.ang.ui.hardvpn.SafeServer
import com.v2ray.ang.ui.hardvpn.SourceUi
import com.v2ray.ang.ui.hardvpn.countryDisplayName
import com.v2ray.ang.ui.hardvpn.detectCountryCode
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Storage + lifecycle layer for the three independent HardVPN configuration domains.
 *
 * Ownership rules enforced here:
 *  - A subscription (source) belongs to exactly one domain; the domain index is a JSON list
 *    of source ids kept in MMKV settings under [sourcesKey].
 *  - Home and ExploreVPN servers are only ever read through their own source ids, so the two
 *    lists can never merge, even though both live in v2rayNG's existing profile storage.
 *  - Manual imports use a dedicated bucket that is never referenced by a domain index.
 *  - Subscription URLs are never returned to the UI. Only names and counts are exposed.
 *
 * Nothing in this class writes to the existing v2rayNG profiles of a user who never used
 * HardVPN: sources are created lazily and migration is additive.
 */
class HardVpnRepository(private val app: AngApplication) {

    /** Resolved per call, so a language change in the app applies without a restart. */
    private fun localized(@StringRes id: Int, vararg args: Any): String =
        AppLocaleManager.localizedContext(app).getString(id, *args)

    companion object {
        /** Bucket id for configurations the user imported by hand. */
        const val MANUAL_BUCKET = "hardvpn_manual"

        private const val PREFIX = "hardvpn_"
        private const val SELECTED_HOME = "hardvpn_selected_home"
        private const val SELECTED_EXPLORE = "hardvpn_selected_explore"
        private const val SELECTED_MANUAL = "hardvpn_selected_manual"
        private const val SELECTED_NAME = "hardvpn_selected_name_"
        private const val HOME_CHOSEN = "hardvpn_home_chosen"
        private const val AUTO_SELECT_HOME = "hardvpn_auto_select_home"
        private const val ACTIVE_DOMAIN = "hardvpn_active_domain"
        private const val TERMS_ACCEPTED_VERSION = "hardvpn_terms_accepted_version"

        /** Raise it when the terms or the VPN data notice change in substance: users are asked again. */
        private const val TERMS_VERSION = 2L

        private const val WG_PROFILES = "hardvpn_wg_profiles"
        private const val AUTO_PING_MEASURED_AT = "hardvpn_auto_ping_measured_at"
        private const val LIST_MEASURED_AT = "hardvpn_list_measured_at_"
        private const val WG_ACTIVE_PROFILE = "hardvpn_wg_active_profile"
        private const val RECENT_SERVERS = "hardvpn_recent_servers"

        /** URLs, host names, IPv4 addresses (each with an optional port) and UUIDs, in this order. */
        private val TECHNICAL_TOKENS = listOf(
            Regex("(?i)[a-z][a-z0-9+.-]*://\\S+"),
            Regex("(?i)\\b(?:[a-z0-9-]+\\.)+[a-z]{2,}\\b(?::\\d{1,5})?"),
            Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b(?::\\d{1,5})?"),
            Regex("(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b"),
        )
        private val WHITESPACE = Regex("\\s+")

        /** Sections filled from subscription links. */
        private val XRAY_DOMAINS = listOf(ConfigDomain.Home, ConfigDomain.Explore)
        private const val REFRESH_LOCK = "hardvpn_list_refresh.lock"
        private val refreshMutex = Mutex()
    }

    private fun sourcesKey(domain: ConfigDomain) = "${PREFIX}sources_${domain.storageTag}"

    private fun selectedKey(domain: ConfigDomain) = when (domain) {
        ConfigDomain.Home -> SELECTED_HOME
        ConfigDomain.Explore -> SELECTED_EXPLORE
        ConfigDomain.Manual -> SELECTED_MANUAL
    }

    private fun sourceFailureKey(sourceId: String) = "${PREFIX}source_failed_$sourceId"

    // ------------------------------------------------------------------
    // Domain index
    // ------------------------------------------------------------------

    /** Source ids owned by [domain]. Never includes ids of another domain. */
    fun sourceIds(domain: ConfigDomain): List<String> {
        val json = MmkvManager.decodeSettingsString(sourcesKey(domain)) ?: return emptyList()
        return JsonUtil.fromJsonSafe(json, Array<String>::class.java)
            ?.distinct()
            ?.toList()
            .orEmpty()
    }

    private fun storeSourceIds(domain: ConfigDomain, ids: List<String>) {
        MmkvManager.encodeSettings(
            sourcesKey(domain),
            JsonUtil.toJson(ids.distinct().toMutableList())
        )
    }

    /** Owning domain of a source id, derived from the indexes only. */
    fun domainOfSource(sourceId: String): ConfigDomain? =
        ConfigDomain.entries.firstOrNull { sourceIds(it).contains(sourceId) }

    /** Owning domain of a stored profile, so the active configuration always has an origin. */
    fun domainOfProfile(guid: String?): ConfigDomain? {
        val safeGuid = guid?.takeIf { it.isNotBlank() } ?: return null
        val profile = MmkvManager.decodeServerConfig(safeGuid) ?: return null
        return domainOfSource(profile.subscriptionId)
    }

    // ------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------

    suspend fun load(domain: ConfigDomain): DomainSnapshot = withContext(Dispatchers.IO) {
        val sources = loadSources(domain)
        val servers = ArrayList<SafeServer>(sources.sumOf { it.serverCount }.coerceAtLeast(0))
        sources.forEach { source ->
            MmkvManager.decodeServerList(source.id).forEach { guid ->
                toSafeServer(guid, domain, source.id, source.name)?.let { servers.add(it) }
            }
        }
        followSelection(domain, servers)
        DomainSnapshot(sources = sources, servers = servers)
    }

    private fun loadSources(domain: ConfigDomain): List<SourceUi> =
        sourceIds(domain).mapNotNull { id ->
            val item = MmkvManager.decodeSubscription(id) ?: return@mapNotNull null
            SourceUi(
                id = id,
                name = if (id == DonatedServers.EXPLORE_SOURCE_ID) localized(R.string.hv_donated_source)
                else sanitizeName(item.remarks).ifBlank { "Source" },
                serverCount = MmkvManager.decodeServerList(id).size,
                lastUpdatedAt = item.lastUpdated,
                failedLastRefresh = MmkvManager.decodeSettingsBool(sourceFailureKey(id), false),
                builtIn = isBuiltIn(id),
            )
        }

    /** Manual bucket contents plus configurations owned by Import Config subscriptions. */
    suspend fun loadManual(): List<SafeServer> = withContext(Dispatchers.IO) {
        val servers = ArrayList<SafeServer>()
        MmkvManager.decodeServerList(MANUAL_BUCKET).forEach { guid ->
            toSafeServer(guid, ConfigDomain.Manual, MANUAL_BUCKET, localized(R.string.hardvpn_msg_label_manual))
                ?.let { servers.add(it) }
        }
        loadSources(ConfigDomain.Manual).forEach { source ->
            MmkvManager.decodeServerList(source.id).forEach { guid ->
                toSafeServer(guid, ConfigDomain.Manual, source.id, source.name)
                    ?.let { servers.add(it) }
            }
        }
        servers
    }

    /** Import Config subscription sources (names and counts only, never URLs). */


    /**
     * Projects one stored profile into the safe display model.
     *
     * Only the friendly remark, a country hint derived from that remark and the persisted
     * ping are copied. Addresses, ports, ids, keys, transport and TLS values are dropped here
     * so no downstream screen can render them.
     */
    private fun toSafeServer(
        guid: String,
        domain: ConfigDomain,
        sourceId: String,
        sourceName: String,
    ): SafeServer? {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return null
        // Public lists hold many of these. A user's own server stays visible in Home, where
        // connecting explains the reason.
        if (domain == ConfigDomain.Explore &&
            lacksRequiredEncryption(profile.configType, profile.security, profile.method, profile.server)
        ) return null
        val remark = sanitizeName(profile.remarks)
        val countryCode = detectCountryCode(remark)
        val location = countryDisplayName(countryCode).orEmpty()
        val ping = MmkvManager.decodeServerAffiliationInfo(guid)
            ?.testDelayMillis
            ?.takeIf { it > 0L }
        return SafeServer(
            guid = guid,
            displayName = remark.ifBlank { localized(R.string.hardvpn_msg_unnamed_server) },
            location = location,
            countryCode = countryCode,
            pingMs = ping,
            domain = domain,
            sourceId = sourceId,
            sourceName = sourceName,
            official = domain == ConfigDomain.Home && isBuiltIn(sourceId),
        )
    }

    /**
     * Removes technical tokens from a user-facing remark. A remark comes from a remote panel,
     * so it is treated as untrusted text: URLs, host:port pairs, IP addresses and UUIDs are
     * stripped even though the remark is usually a friendly name.
     */
    private fun sanitizeName(raw: String?): String {
        var text = raw.orEmpty().trim()
        if (text.isEmpty()) return ""
        TECHNICAL_TOKENS.forEach { text = text.replace(it, " ") }
        text = text.replace(WHITESPACE, " ").trim().trim('-', '_', '|', ':')
        return text.take(48)
    }

    // ------------------------------------------------------------------
    // Selection
    // ------------------------------------------------------------------

    fun selectedGuid(domain: ConfigDomain): String? =
        MmkvManager.decodeSettingsString(selectedKey(domain))?.takeIf { it.isNotBlank() }

    /** The selected server alone; long lists take noticeable time to load as a whole. */
    fun selectedServer(domain: ConfigDomain): SafeServer? {
        return server(domain, selectedGuid(domain) ?: return null)
    }

    fun server(domain: ConfigDomain, guid: String): SafeServer? {
        val sourceId = MmkvManager.decodeServerConfig(guid)?.subscriptionId ?: return null
        if (sourceId !in sourceIds(domain) || guid !in MmkvManager.decodeServerList(sourceId)) return null
        return toSafeServer(guid, domain, sourceId, sourceName = "")
    }

    /** Selects a profile for [domain] and mirrors it into the engine's selected server. */
    fun selectServer(guid: String, domain: ConfigDomain) {
        MmkvManager.encodeSettings(selectedKey(domain), guid)
        MmkvManager.decodeServerConfig(guid)?.let {
            MmkvManager.encodeSettings(SELECTED_NAME + domain.storageTag, sanitizeName(it.remarks))
        }
        MmkvManager.encodeSettings(ACTIVE_DOMAIN, domain.name)
        MmkvManager.setSelectServer(guid)
    }

    /** A list update gives every server a new id; the selection then moves to the same name. */
    private fun followSelection(domain: ConfigDomain, servers: List<SafeServer>) {
        val selected = selectedGuid(domain) ?: return
        val name = MmkvManager.decodeSettingsString(SELECTED_NAME + domain.storageTag)?.ifBlank { null }
            ?: recentServers().firstOrNull { it.id == selected }?.name
        val successor = renumberedServer(selected, name, servers) ?: return
        MmkvManager.encodeSettings(selectedKey(domain), successor.guid)
    }

    /** The user chose a Home server, or automatic selection, after the last successful connection. */
    fun isHomeChosen(): Boolean = MmkvManager.decodeSettingsBool(HOME_CHOSEN, false)

    fun setHomeChosen(chosen: Boolean) {
        MmkvManager.encodeSettings(HOME_CHOSEN, chosen)
    }

    /** Domain that currently owns the engine configuration, if it is still known. */
    fun activeDomain(): ConfigDomain {
        val stored = MmkvManager.decodeSettingsString(ACTIVE_DOMAIN)
        domainOfProfile(MmkvManager.getSelectServer())?.let { return it }
        return ConfigDomain.entries.firstOrNull { it.name == stored } ?: ConfigDomain.Home
    }

    /** The user accepted the current first-launch terms and VPN data notice. */
    fun termsAccepted(): Boolean =
        MmkvManager.decodeSettingsLong(TERMS_ACCEPTED_VERSION, 0L) >= TERMS_VERSION

    fun acceptTerms() {
        MmkvManager.encodeSettings(TERMS_ACCEPTED_VERSION, TERMS_VERSION)
    }

    fun isAutoSelect(domain: ConfigDomain): Boolean =
        domain == ConfigDomain.Home &&
                MmkvManager.decodeSettingsBool(AUTO_SELECT_HOME, false)

    fun setAutoSelect(enabled: Boolean) {
        MmkvManager.encodeSettings(AUTO_SELECT_HOME, enabled)
    }

    /** Servers of [domain] that can be used for a real connection attempt. */
    suspend fun eligibleServers(domain: ConfigDomain): List<SafeServer> =
        load(domain).servers

    // ------------------------------------------------------------------
    // Sources (subscriptions)
    // ------------------------------------------------------------------

    sealed interface AddSourceResult {
        data class Added(val sourceId: String) : AddSourceResult
        data class Rejected(val reason: String) : AddSourceResult
    }

    /**
     * Adds a source to [domain] and imports its first batch.
     *
     * The URL is validated with v2rayNG's own rules, stored through the existing subscription
     * storage and never echoed back to the caller or logged.
     */
    suspend fun addSource(
        domain: ConfigDomain,
        name: String,
        url: String,
    ): AddSourceResult = withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        val displayName = sanitizeName(name).ifBlank { "Source" }

        if (trimmedUrl.isEmpty()) return@withContext AddSourceResult.Rejected(localized(R.string.hardvpn_msg_url_required))
        if (!Utils.isValidSubUrl(trimmedUrl)) {
            return@withContext AddSourceResult.Rejected(localized(R.string.hardvpn_msg_url_unsupported))
        }
        val duplicate = ConfigDomain.entries
            .flatMap { sourceIds(it) }
            .any { MmkvManager.decodeSubscription(it)?.url == trimmedUrl }
        if (duplicate) {
            return@withContext AddSourceResult.Rejected(localized(R.string.hardvpn_msg_source_exists))
        }

        val sourceId = UUID.randomUUID().toString()
        val item = SubscriptionItem(
            remarks = displayName,
            url = trimmedUrl,
            enabled = true,
            // ServerListUpdateWorker refreshes it daily.
            autoUpdate = false,
        )
        runCatching { MmkvManager.encodeSubscription(sourceId, item) }
            .onFailure { return@withContext AddSourceResult.Rejected(localized(R.string.hardvpn_msg_source_save_failed)) }

        storeSourceIds(domain, sourceIds(domain) + sourceId)

        // A failed first download keeps the source, so the user can retry.
        refreshSource(sourceId, route = null)
        AddSourceResult.Added(sourceId)
    }

    /**
     * Makes the stored sources match [BuiltInSources] and downloads every list that is missing or
     * older than a day. Returns the sections whose servers changed.
     *
     * @param route null without a network, when nothing is downloaded
     * @param asked the user waits for a server, so an earlier failure is no reason to wait
     */
    suspend fun syncSources(route: UpdateRoute?, asked: Boolean = false): Set<ConfigDomain> = withContext(Dispatchers.IO) {
        val changed = mutableSetOf<ConfigDomain>()
        XRAY_DOMAINS.forEach { domain ->
            sourceIds(domain)
                .filter { isBuiltIn(it) && BuiltInSources.find(it)?.domain != domain }
                .forEach { removeSource(domain, it); changed += domain }
        }
        BuiltInSources.xray.forEach { source ->
            val stored = MmkvManager.decodeSubscription(source.id)
            val ids = sourceIds(source.domain)
            if (stored == null || stored.url !in source.urls || stored.remarks != source.name || source.id !in ids) {
                // Another address is another list, so its age starts again.
                val lastUpdated = stored?.takeIf { it.url in source.urls }?.lastUpdated ?: -1L
                MmkvManager.encodeSubscription(
                    source.id,
                    (stored ?: SubscriptionItem()).copy(
                        remarks = source.name,
                        url = source.urls.first(),
                        autoUpdate = false,
                        lastUpdated = lastUpdated,
                    ),
                )
                storeSourceIds(source.domain, listOf(source.id) + (ids - source.id))
            }
        }
        XRAY_DOMAINS.forEach { domain ->
            sourceIds(domain).forEach { id ->
                leaveUpstreamUpdater(id)
                if (route == null || !isOverdue(id)) return@forEach
                val hasServers = MmkvManager.decodeServerList(id).isNotEmpty()
                if (!asked && !ListUpdateFailures.mayTry(id, route, hasServers)) return@forEach
                if (refreshSource(id, route, onlyOverdue = true).updatedSources > 0) changed += domain
            }
        }
        changed
    }

    /** Earlier versions let SubscriptionUpdater refresh the lists; see [ServerListUpdateWorker]. */
    private fun leaveUpstreamUpdater(sourceId: String) {
        val item = MmkvManager.decodeSubscription(sourceId)?.takeIf { it.autoUpdate } ?: return
        MmkvManager.encodeSubscription(sourceId, item.copy(autoUpdate = false))
        runCatching { SubscriptionUpdater.cancelOne(app, sourceId) }
            .onFailure { LogUtil.e(AppConfig.TAG, "HardVPN lists: cancel old update failed, source=$sourceId", it) }
    }

    fun hasOverdueSource(): Boolean = XRAY_DOMAINS.any { domain -> sourceIds(domain).any(::isOverdue) }

    private fun isOverdue(sourceId: String): Boolean {
        val item = MmkvManager.decodeSubscription(sourceId) ?: return false
        return isListOverdue(item.lastUpdated, System.currentTimeMillis(), MmkvManager.decodeServerList(sourceId).size)
    }

    private fun isBuiltIn(sourceId: String): Boolean =
        sourceId == DonatedServers.EXPLORE_SOURCE_ID || sourceId.startsWith(BuiltInSources.ID_PREFIX)

    fun renameSource(domain: ConfigDomain, sourceId: String, newName: String) {
        if (!sourceIds(domain).contains(sourceId)) return
        val item = MmkvManager.decodeSubscription(sourceId) ?: return
        item.remarks = sanitizeName(newName).ifBlank { item.remarks }
        MmkvManager.encodeSubscription(sourceId, item)
    }

    /** Removes a source and only that source's profiles. */
    fun removeSource(domain: ConfigDomain, sourceId: String) {
        if (!sourceIds(domain).contains(sourceId)) return
        runCatching { SubscriptionUpdater.cancelOne(app, sourceId) }
        MmkvManager.removeSubscription(sourceId)
        MmkvManager.encodeSettings(sourceFailureKey(sourceId), false)
        ListUpdateFailures.clear(sourceId)
        storeSourceIds(domain, sourceIds(domain) - sourceId)
        if (selectedGuid(domain)?.let { MmkvManager.decodeServerConfig(it) == null } == true) {
            MmkvManager.encodeSettings(selectedKey(domain), "")
        }
    }

    /**
     * Refreshes every source of [domain], or a single one when [onlySourceId] is set.
     *
     * Failure isolation: each source is updated through v2rayNG's own subscription updater,
     * which only replaces stored profiles after a successful, parseable download. A failed or
     * empty response therefore leaves the previous configurations untouched.
     */
    suspend fun refresh(
        domain: ConfigDomain,
        onlySourceId: String? = null,
        route: UpdateRoute?,
    ): RefreshReport = withContext(Dispatchers.IO) {
        val ids = sourceIds(domain).filter { onlySourceId == null || it == onlySourceId }
        if (ids.isEmpty()) return@withContext RefreshReport()

        var updated = 0
        var failed = 0
        var configs = 0
        ids.forEach { id ->
            val single = refreshSource(id, route)
            updated += single.updatedSources
            failed += single.failedSources
            configs += single.importedConfigs
        }
        RefreshReport(
            requestedSources = ids.size,
            updatedSources = updated,
            failedSources = failed,
            importedConfigs = configs,
        )
    }

    /** One download at a time, also between the app and the daily update in its own process. */
    private suspend fun refreshSource(
        sourceId: String,
        route: UpdateRoute?,
        onlyOverdue: Boolean = false,
    ): RefreshReport =
        refreshMutex.withLock {
            withContext(Dispatchers.IO) {
                RandomAccessFile(File(app.filesDir, REFRESH_LOCK), "rw").use { file ->
                    file.channel.lock().use {
                        if (onlyOverdue && !isOverdue(sourceId)) RefreshReport() else downloadSource(sourceId, route)
                    }
                }
            }
        }

    private fun downloadSource(sourceId: String, route: UpdateRoute?): RefreshReport {
        val item = MmkvManager.decodeSubscription(sourceId)
            ?: return RefreshReport(requestedSources = 1, failedSources = 1)
        // The address that worked last comes first; the others are for networks that block it.
        val urls = BuiltInSources.find(sourceId)?.urls?.sortedByDescending { it == item.url } ?: listOf(item.url)
        val pings = pingsByServer(sourceId)
        val result = urls.firstNotNullOfOrNull { url ->
            AngConfigManager.updateConfigViaSub(SubscriptionCache(sourceId, item.copy(url = url)))
                .takeIf { it.successCount > 0 }
        }

        MmkvManager.encodeSettings(sourceFailureKey(sourceId), result == null)
        ListUpdateFailures.record(sourceId, route, updated = result != null)
        if (result != null && pings.isNotEmpty()) keepPings(sourceId, pings)
        return if (result != null) {
            RefreshReport(requestedSources = 1, updatedSources = 1, importedConfigs = result.configCount)
        } else {
            RefreshReport(requestedSources = 1, failedSources = 1)
        }
    }

    /** An update gives every server a new id; the result of the last test belongs to the server. */
    private fun keepPings(sourceId: String, pings: Map<ProfileItem, Long>) {
        MmkvManager.decodeServerList(sourceId).forEach { guid ->
            if (persistedPing(guid) != null) return@forEach
            val ping = MmkvManager.decodeServerConfig(guid)?.duplicateIdentity()?.let(pings::get) ?: return@forEach
            MmkvManager.encodeServerTestDelayMillis(guid, ping)
        }
    }

    /** Custom configurations are left out: what tells them apart is not part of the profile. */
    private fun pingsByServer(sourceId: String): Map<ProfileItem, Long> = buildMap {
        MmkvManager.decodeServerList(sourceId).forEach { guid ->
            val ping = persistedPing(guid) ?: return@forEach
            val profile = MmkvManager.decodeServerConfig(guid)?.takeIf { it.configType != EConfigType.CUSTOM } ?: return@forEach
            put(profile.duplicateIdentity(), ping)
        }
    }

    // ------------------------------------------------------------------
    // Boost Security (real, verified engine setting only)
    // ------------------------------------------------------------------

    /**
     * "Boost Security" is wired to v2rayNG's local DNS interception preference
     * ([AppConfig.PREF_LOCAL_DNS_ENABLED]), which the core config builder actually consumes.
     * It is stored, not forced: the running tunnel keeps its current configuration until the
     * next connection, and the UI states that honestly.
     */
    fun isLocalDnsEnabled(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED, false)

    fun setLocalDnsEnabled(enabled: Boolean): Boolean =
        MmkvManager.encodeSettings(AppConfig.PREF_LOCAL_DNS_ENABLED, enabled)

    // ------------------------------------------------------------------
    // WireGuard (AmneziaWG) profiles
    // ------------------------------------------------------------------

    /**
     * Saved WireGuard profiles. Metadata (name + structural summary only) lives in MMKV;
     * the raw configuration text — which contains private keys — is stored only as
     * Keystore-backed ciphertext (see [WireGuardConfigStore]) and never returned to
     * the UI layer.
     */
    fun wireGuardProfiles(): List<WgProfileUi> {
        val json = MmkvManager.decodeSettingsString(WG_PROFILES) ?: return emptyList()
        return runCatching {
            JsonUtil.fromJsonSafe(json, Array<WgProfileUi>::class.java)?.toList().orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun storeWireGuardProfiles(profiles: List<WgProfileUi>): Boolean =
        MmkvManager.encodeSettings(WG_PROFILES, JsonUtil.toJson(profiles.toTypedArray()))

    /**
     * Encrypted configuration store: private keys are only ever persisted as
     * AES/GCM ciphertext under an Android Keystore key (see WireGuardCrypto).
     */
    private val wireGuardStore by lazy {
        WireGuardConfigStore(java.io.File(app.filesDir, "wireguard")) {
            AndroidKeystoreKeyProvider.getOrCreateKey()
        }
    }

    data class WireGuardSaveResult(val profile: WgProfileUi? = null, val error: String? = null)

    /** Fixed stage diagnostics only: exception messages may contain sensitive input. */
    fun saveWireGuardProfile(name: String, configText: String, summary: WireGuardConfigSupport.Summary): WireGuardSaveResult {
        val id = UUID.randomUUID().toString()
        val profile = WgProfileUi(
            id = id,
            name = name.trim().take(48).ifBlank { "AmneziaWG profile" },
            peerCount = summary.peerCount,
            isAmnezia = summary.isAmnezia,
        )
        var error = localized(R.string.hardvpn_msg_wg_storage_unavailable)
        return try {
            wireGuardStore.save(id, configText)
            error = localized(R.string.hardvpn_msg_wg_index_failed)
            check(storeWireGuardProfiles(listOf(profile) + wireGuardProfiles())) {
                "WireGuard profile index write failed"
            }
            WireGuardSaveResult(profile = profile)
        } catch (e: Exception) {
            // Cleanup failure must not hide the original stage or escape into the UI.
            runCatching { wireGuardStore.delete(id) }
            WireGuardSaveResult(error = error)
        }
    }

    /** Decrypted configuration text for [id], or null when unavailable/corrupted. Engine use only. */
    fun wireGuardConfigText(id: String): String? = try {
        wireGuardStore.load(id)
    } catch (e: Exception) {
        null
    }

    fun removeWireGuardProfile(id: String) {
        storeWireGuardProfiles(wireGuardProfiles().filterNot { it.id == id })
        if (wireGuardActiveProfileId() == id) setWireGuardActiveProfileId(null)
        wireGuardStore.delete(id)
    }

    /**
     * Profile id of the WireGuard tunnel that was confirmed UP in this process,
     * persisted so a relaunch can adopt a still-running tunnel honestly instead
     * of claiming Disconnected. Cleared on every confirmed-down path.
     */
    fun wireGuardActiveProfileId(): String? =
        MmkvManager.decodeSettingsString(WG_ACTIVE_PROFILE)?.takeIf { it.isNotBlank() }

    fun setWireGuardActiveProfileId(profileId: String?) {
        MmkvManager.encodeSettings(WG_ACTIVE_PROFILE, profileId.orEmpty())
    }

    /** Servers that really connected, newest first. */
    fun recentServers(): List<RecentEntry> {
        val json = MmkvManager.decodeSettingsString(RECENT_SERVERS) ?: return emptyList()
        return JsonUtil.fromJsonSafe(json, Array<RecentEntry>::class.java)?.toList().orEmpty()
    }

    fun storeRecentServers(entries: List<RecentEntry>) {
        MmkvManager.encodeSettings(RECENT_SERVERS, JsonUtil.toJson(entries.toTypedArray()))
    }

    // ------------------------------------------------------------------
    // Engine configuration helpers
    // ------------------------------------------------------------------

    /** Returns the fastest server with a real measured ping, if any. */
    suspend fun fastestMeasured(domain: ConfigDomain): SafeServer? =
        load(domain).servers
            .filter { it.hasMeasuredPing }
            .minByOrNull { it.pingMs ?: Long.MAX_VALUE }

    /** When automatic selection last finished a latency test, 0 when its results are void. */
    fun autoPingMeasuredAt(): Long = MmkvManager.decodeSettingsLong(AUTO_PING_MEASURED_AT, 0L)

    fun setAutoPingMeasuredAt(atMillis: Long) {
        MmkvManager.encodeSettings(AUTO_PING_MEASURED_AT, atMillis)
    }

    /** When the list of [domain] was last measured as a whole, 0 for never. */
    fun listMeasuredAt(domain: ConfigDomain): Long =
        MmkvManager.decodeSettingsLong(LIST_MEASURED_AT + domain.storageTag, 0L)

    fun setListMeasuredAt(domain: ConfigDomain, atMillis: Long) {
        MmkvManager.encodeSettings(LIST_MEASURED_AT + domain.storageTag, atMillis)
    }

    /** Forgets earlier results, so every value read afterwards comes from the next test. */
    suspend fun clearPings(guids: List<String>) = withContext(Dispatchers.IO) {
        MmkvManager.clearAllTestDelayResults(guids)
    }

    /** Puts earlier results back for servers whose new test did not finish. */
    suspend fun restorePings(earlier: Map<String, Long>) = withContext(Dispatchers.IO) {
        earlier.forEach { (guid, delay) ->
            val current = MmkvManager.decodeServerAffiliationInfo(guid)?.testDelayMillis ?: 0L
            if (current == 0L && delay != 0L) MmkvManager.encodeServerTestDelayMillis(guid, delay)
        }
    }

    /** Raw test results: 0 without a result, negative for a server that did not answer. */
    suspend fun testDelays(guids: List<String>): Map<String, Long> = withContext(Dispatchers.IO) {
        guids.associateWith { MmkvManager.decodeServerAffiliationInfo(it)?.testDelayMillis ?: 0L }
    }

    fun persistedPing(guid: String): Long? =
        MmkvManager.decodeServerAffiliationInfo(guid)
            ?.testDelayMillis
            ?.takeIf { it > 0L }

    /** Friendly name of the profile the engine is configured to use, sanitised for display. */
    fun activeServerLabel(): String {
        val guid = MmkvManager.getSelectServer() ?: return ""
        if (guid.isBlank()) return ""
        val profile = MmkvManager.decodeServerConfig(guid) ?: return ""
        return sanitizeName(profile.remarks).ifBlank { localized(R.string.hardvpn_msg_unnamed_server) }
    }

    fun activeServerCountryCode(): String? {
        val guid = MmkvManager.getSelectServer() ?: return null
        if (guid.isBlank()) return null
        val profile = MmkvManager.decodeServerConfig(guid) ?: return null
        return detectCountryCode(sanitizeName(profile.remarks))
    }

    fun hasAnyEngineSelection(): Boolean =
        !MmkvManager.getSelectServer().isNullOrBlank()
}
