package com.v2ray.ang.ui.hardvpn.data

import org.amnezia.awg.config.Config

/**
 * Checks missing from the official Android model, after Config.parse, without
 * parsing or rewriting wg-quick text. Rules: pinned amneziawg-go v3.1.20260814
 * device/uapi.go (handleDeviceLine, mergeWithDevice), obf.go and obf_*.go;
 * scalar/range grammar is documented in that pin's README. No native device is
 * created during import. Messages contain field names only, never values.
 */
object WireGuardBackendValidation {
    fun validate(config: Config) {
        val i = config.`interface`
        val headers = listOf(i.initPacketMagicHeader, i.responsePacketMagicHeader,
            i.underloadPacketMagicHeader, i.transportPacketMagicHeader)
            .mapIndexed { index, value -> uintRange(value.orElse("${index + 1}"), "H${index + 1}") }
        for (a in headers.indices) for (b in a + 1 until headers.size) {
            require(headers[a].last < headers[b].first || headers[b].last < headers[a].first) {
                "H1–H4 ranges must not overlap"
            }
        }
        listOf(
            "ContentPaddingAddition" to i.contentPaddingAddition,
            "MaxHandshakeAttempts" to i.maxHandshakeAttempts,
            "KeepaliveTimeout" to i.keepaliveTimeout,
            "RejectAfterTime" to i.rejectAfterTime,
            "RekeyAfterTime" to i.rekeyAfterTime,
            "RekeyTimeout" to i.rekeyTimeout,
        ).forEach { (name, value) -> value.ifPresent { uintRange(it, name) } }
        listOf(i.specialJunkI1, i.specialJunkI2, i.specialJunkI3, i.specialJunkI4, i.specialJunkI5)
            .forEachIndexed { index, value -> value.ifPresent { chain(it, "I${index + 1}") } }
        val paddings = listOf(i.initPacketJunkSize, i.responsePacketJunkSize,
            i.cookieReplyPacketJunkSize, i.transportPacketJunkSize).map { it.orElse(0) }
        paddings.forEachIndexed { index, value ->
            require(value in 0..65535) { "S${index + 1} must fit an unsigned 16-bit value" }
        }
        if (i.headerProtectionKey.isPresent && i.headerProtectionKey.get().toHex().any { it != '0' }) {
            require(paddings.all { it >= 12 }) { "HeaderProtectionKey requires S1–S4 of at least 12" }
        }
    }

    internal fun uintRange(value: String, field: String): LongRange {
        // README specifies the disabled sentinel as (off).
        if (value == "(off)") return 0L..0L
        val parts = value.split('-')
        require(parts.size in 1..2) { "$field requires an unsigned number or range" }
        val numbers = parts.map {
            require(it.isNotEmpty() && it.all { c -> c in '0'..'9' }) {
                "$field requires an unsigned number or range"
            }
            val number = it.toLongOrNull()
            require(number != null && number in 0L..4294967295L) { "$field exceeds uint32 bounds" }
            number
        }
        require(numbers.first() <= numbers.last()) { "$field range is reversed" }
        return numbers.first()..numbers.last()
    }

    internal fun chain(value: String, field: String) {
        // Match Go newObfChain's scanning, including ignored surrounding text,
        // surplus tag arguments and the no-tags/no-chain case. Do not impose a
        // stricter competing grammar where upstream intentionally ignores input.
        var remaining = value
        while (true) {
            val start = remaining.indexOf('<')
            if (start < 0) return
            val end = remaining.indexOf('>', start)
            require(end >= 0) { "$field has an unclosed packet tag" }
            val parts = remaining.substring(start + 1, end).trim()
                .split(Regex("\\s+")).filter { it.isNotEmpty() }
            require(parts.isNotEmpty()) { "$field has an empty packet tag" }
            val argument = parts.getOrElse(1) { "" }
            when (parts[0]) {
                "b" -> {
                    val hex = argument.removePrefix("0x")
                    require(hex.isNotEmpty() && hex.length % 2 == 0 &&
                        hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                        "$field has invalid packet bytes"
                    }
                }
                "r", "rc", "rd", "dz" -> {
                    // Go Atoi accepts a sign, but negative lengths cannot be used
                    // safely by the packet writers. Bound to the 32-bit Android ABI.
                    require(argument.matches(Regex("[+]?\\d+")) &&
                        argument.toLongOrNull()?.let { it in 0..Int.MAX_VALUE.toLong() } == true) {
                        "$field has an invalid packet length"
                    }
                }
                "t", "d", "ds" -> Unit // Their upstream builders ignore arguments.
                else -> throw IllegalArgumentException("$field has an unsupported packet tag")
            }
            remaining = remaining.substring(end + 1)
        }
    }
}
