package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.Utils

/**
 * True for a server the Xray core refuses: VLESS or Trojan over the public internet without TLS,
 * REALITY or VLESS encryption. Mirrors `validateOutboundTransportSecurity` of Xray, but only
 * for IPv4 addresses and names without a dot; the core stays the judge of anything unusual.
 */
internal fun lacksRequiredEncryption(type: EConfigType, security: String?, encryption: String?, address: String?): Boolean {
    if (!security.isNullOrBlank() && security != "none") return false
    val open = when (type) {
        EConfigType.VLESS -> encryption.isNullOrBlank() || encryption == "none"
        EConfigType.TROJAN -> true
        else -> false
    }
    return open && isPublicAddress(address.orEmpty().trim())
}

private val PRIVATE_IPV4 =
    listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "169.254.0.0/16")

private fun isPublicAddress(address: String): Boolean = when {
    ':' in address || '.' !in address -> false
    Utils.isPureIpAddress(address) -> PRIVATE_IPV4.none { Utils.isIpInCidr(address, it) }
    else -> listOf(".local", ".lan", ".internal", ".home.arpa").none { address.lowercase().endsWith(it) }
}

/** Recognises the refusal of Xray 26.11.9 for both protocols. */
internal fun isMissingEncryptionError(message: String): Boolean =
    "is prohibited unless the server address is a private" in message
