package com.v2ray.ang.ui.hardvpn.data.openvpn

import com.v2ray.ang.BuildConfig
import com.v2ray.ang.ui.hardvpn.data.BuiltInSources
import com.v2ray.ang.ui.hardvpn.data.DonatedServers

/** Subscriptions of the OpenVPN section. */
object OpenVpnSources {

    /** Chosen by the product owner. Release builds use only these. */
    private val RELEASE: List<OpenVpnSource> = listOfNotNull(
        DonatedServers.openVpnFeedUrl?.let { OpenVpnSource("donated", "Donated servers", it) },
    ) + BuiltInSources.openVpn

    /**
     * Public volunteer servers, so the section can be tried on a phone. Debug builds only: their
     * operators keep connection logs, which release users would have to be told about first.
     */
    private val TESTING = listOf(
        OpenVpnSource("vpngate", "VPN Gate", "https://www.vpngate.net/api/iphone/"),
    )

    val ALL: List<OpenVpnSource> = if (BuildConfig.DEBUG) RELEASE + TESTING else RELEASE
}
