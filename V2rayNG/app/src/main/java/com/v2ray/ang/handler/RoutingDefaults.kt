package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.RulesetItem

/** Decisions behind the default routing rules, kept free of storage and Android types for tests. */
internal object RoutingDefaults {

    /** True when [saved] still is [preset]; ids are assigned locally and say nothing about edits. */
    fun isUntouched(saved: List<RulesetItem>, preset: List<RulesetItem>?): Boolean =
        !preset.isNullOrEmpty() && saved.map { it.copy(id = "") } == preset.map { it.copy(id = "") }

    /**
     * Resolvers for sites that open directly.
     *
     * Root mode sends the device's own port 53 traffic into the core, so asking the system
     * resolver from there would loop back; it keeps a resolver address instead.
     */
    fun directDnsServers(configured: List<String>, rootMode: Boolean): List<String> {
        val servers = configured.ifEmpty { listOf(AppConfig.DNS_DIRECT_SYSTEM) }
        if (!rootMode) return servers
        return servers.map { if (it == AppConfig.DNS_DIRECT_SYSTEM) AppConfig.DNS_DIRECT else it }.distinct()
    }
}
