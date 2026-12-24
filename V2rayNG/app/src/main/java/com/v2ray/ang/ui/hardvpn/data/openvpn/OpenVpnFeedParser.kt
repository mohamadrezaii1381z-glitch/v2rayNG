package com.v2ray.ang.ui.hardvpn.data.openvpn

import java.security.MessageDigest
import java.util.Locale
import kotlin.io.encoding.Base64

/** One usable server of a feed. [config] is engine input and must never reach UI state. */
data class OpenVpnServer(
    val id: String,
    val name: String,
    val countryCode: String?,
    val config: OpenVpnConfig,
)

data class OpenVpnFeed(
    val servers: List<OpenVpnServer>,
    val rejected: Int,
    /** The publisher marked the end of the list, so an empty one is intended and not a fault. */
    val complete: Boolean = false,
)

/**
 * Parses an OpenVPN subscription body. Supported shapes:
 *  - the VPN Gate CSV list, whose last column is a Base64 `.ovpn`;
 *  - one plain `.ovpn` text, or a Base64 encoding of either shape.
 *
 * Ping and speed columns of a CSV are measured by the list's publisher, not by this device,
 * so they are only used to order servers and are never exposed as a latency.
 */
object OpenVpnFeedParser {

    private const val MAX_SERVERS = 300
    private val BASE64 = Base64.Mime.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
    /** Last line of a donated list; see donation-server/store.mjs. */
    private const val END_MARKER = "*end"
    private const val CONFIG_COLUMN = "OpenVPN_ConfigData_Base64"

    fun parse(body: String): OpenVpnFeed {
        val text = body.removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return OpenVpnFeed(emptyList(), 0)
        if (text.contains(CONFIG_COLUMN)) return parseCsv(text)
        if (looksLikeConfig(text)) return parseSingle(text)
        val decoded = decodeBase64(text)?.trim() ?: return OpenVpnFeed(emptyList(), 0)
        return when {
            decoded.contains(CONFIG_COLUMN) -> parseCsv(decoded)
            looksLikeConfig(decoded) -> parseSingle(decoded)
            else -> OpenVpnFeed(emptyList(), 0)
        }
    }

    private fun looksLikeConfig(text: String): Boolean =
        text.lineSequence().any { it.trim().startsWith("remote ") }

    private fun parseSingle(text: String): OpenVpnFeed =
        when (val result = OpenVpnConfigSanitizer.sanitize(text)) {
            is OpenVpnSanitizeResult.Accepted ->
                OpenVpnFeed(listOf(toServer(result.config, "", null)), 0)
            is OpenVpnSanitizeResult.Rejected -> OpenVpnFeed(emptyList(), 1)
        }

    private data class Row(val score: Long, val server: OpenVpnServer)

    private fun parseCsv(text: String): OpenVpnFeed {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val headerIndex = lines.indexOfFirst { it.contains(CONFIG_COLUMN) }
        val header = lines[headerIndex].removePrefix("#").split(',').map { it.trim() }
        val configAt = header.indexOf(CONFIG_COLUMN)
        val scoreAt = header.indexOf("Score")
        val countryAt = header.indexOf("CountryShort")
        val countryNameAt = header.indexOf("CountryLong")

        val rows = LinkedHashMap<String, Row>()
        var rejected = 0
        for (line in lines.drop(headerIndex + 1)) {
            if (line.startsWith("*")) continue
            // Free-text columns may contain commas, so the config is read from the end.
            val cells = line.split(',')
            if (cells.size < header.size) {
                rejected++
                continue
            }
            val encoded = cells[cells.size - (header.size - configAt)]
            val config = decodeBase64(encoded)
                ?.let { OpenVpnConfigSanitizer.sanitize(it) as? OpenVpnSanitizeResult.Accepted }
                ?.config
            if (config == null) {
                rejected++
                continue
            }
            val country = cells.getOrNull(countryAt)?.trim()?.uppercase(Locale.ROOT)
                ?.takeIf { code -> code.length == 2 && code.all { it in 'A'..'Z' } }
            val server = toServer(config, cells.getOrNull(countryNameAt).orEmpty(), country)
            val row = Row(cells.getOrNull(scoreAt)?.toLongOrNull() ?: 0L, server)
            val existing = rows[server.id]
            if (existing == null || existing.score < row.score) rows[server.id] = row
        }
        return OpenVpnFeed(
            servers = rows.values.sortedByDescending { it.score }.take(MAX_SERVERS).map { it.server },
            rejected = rejected,
            complete = lines.last() == END_MARKER,
        )
    }

    private fun toServer(config: OpenVpnConfig, label: String, countryCode: String?) = OpenVpnServer(
        id = stableId(config),
        // Never falls back to the host: addresses must not appear on ordinary screens.
        name = label.filter { it.isLetterOrDigit() || it in " -().'" }.trim().take(48),
        countryCode = countryCode,
        config = config,
    )

    /** Same endpoint, same id: a selection survives the daily refresh. */
    private fun stableId(config: OpenVpnConfig): String =
        MessageDigest.getInstance("SHA-256")
            .digest("${config.host.lowercase(Locale.ROOT)}|${config.port}|${config.protocol}".toByteArray())
            .take(12)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private fun decodeBase64(value: String): String? = try {
        // Not java.util.Base64: it only exists from API 26 and minSdk is 24.
        String(BASE64.decode(value.trim()), Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }
}
