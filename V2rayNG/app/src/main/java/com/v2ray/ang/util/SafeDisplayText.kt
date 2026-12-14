package com.v2ray.ang.util

/**
 * Strips technical identifiers from untrusted display text before it reaches a
 * user-visible or log surface (notification titles, service logs).
 *
 * Remarks come from remote subscription panels and are treated as untrusted:
 * URLs, domains, host:port pairs, IPv4 addresses and UUIDs are removed even
 * though a remark is usually a friendly name. Pure and Android-free so the
 * behaviour is unit-testable on the JVM.
 */
object SafeDisplayText {

    private val URL = Regex("(?i)[a-z][a-z0-9+.-]*://\\S+")
    private val DOMAIN = Regex("(?i)\\b(?:[a-z0-9-]+\\.)+[a-z]{2,}\\b(?::\\d{1,5})?")
    private val IPV4 = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b(?::\\d{1,5})?")
    private val UUID =
        Regex("(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b")
    private val SPACES = Regex("\\s+")

    /** Returns a short, identifier-free version of [raw]; never null. */
    fun sanitize(raw: String?): String {
        var text = raw.orEmpty().trim()
        if (text.isEmpty()) return ""
        text = text.replace(URL, " ")
        text = text.replace(DOMAIN, " ")
        text = text.replace(IPV4, " ")
        text = text.replace(UUID, " ")
        text = text.replace(SPACES, " ").trim().trim('-', '_', '|', ':')
        return text.take(48)
    }
}
