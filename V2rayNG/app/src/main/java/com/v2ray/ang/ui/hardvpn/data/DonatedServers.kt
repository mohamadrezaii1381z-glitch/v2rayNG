package com.v2ray.ang.ui.hardvpn.data

/**
 * Servers that people donated to HardVPN through the site in `donation-server/`.
 *
 * Every address is null until the site is hosted, and the app then shows neither the source nor
 * the donate button.
 */
object DonatedServers {

    /** HTTPS address of the donation site, without a path. Empty while it is not hosted. */
    private const val BASE_URL = ""

    /** Persisted id of the ExploreVPN source; must never be reused for another one. */
    const val EXPLORE_SOURCE_ID = "hardvpn_donated"

    val formUrl: String? = donationUrl(BASE_URL, "/")
    val xrayFeedUrl: String? = donationUrl(BASE_URL, "/feed/xray")
    val openVpnFeedUrl: String? = donationUrl(BASE_URL, "/feed/openvpn")
}

/** Address of [path] on the site, or null when [baseUrl] is unset or not HTTPS. */
internal fun donationUrl(baseUrl: String, path: String): String? {
    val base = baseUrl.trim().trimEnd('/')
    return if (base.startsWith("https://") && base.length > "https://".length) base + path else null
}
