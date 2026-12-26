package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.SafeServer

/** Which servers the automatic connection tests and in what order it tries them. */
object AutoConnectPolicy {

    /** Enough for a good choice in about a second; the second group only follows when none answers. */
    const val FIRST_GROUP = 12
    const val SECOND_GROUP = 48

    /** Attempts per kind of server. A server that just answered a test rarely refuses. */
    const val MAX_XRAY_ATTEMPTS = 3
    const val MAX_WIREGUARD_ATTEMPTS = 3
    const val MAX_OPENVPN_ATTEMPTS = 4

    /** Extra time for a faster server to answer after the first one did. */
    const val SETTLE_MS = 600L

    /** Fastest known servers of all sections first, with some untested ones from every list. */
    fun testGroup(servers: List<SafeServer>, limit: Int): List<SafeServer> {
        val (measured, unknown) = servers.partition { it.hasMeasuredPing }
        val known = measured.sortedBy { it.pingMs }.take(maxOf(limit * 2 / 3, limit - unknown.size))
        return known + AutoSelectPolicy.pickCandidates(unknown, limit - known.size)
    }

    /** Servers that answered, fastest first. */
    fun answered(servers: List<SafeServer>, delays: Map<String, Long>): List<SafeServer> =
        servers.filter { (delays[it.guid] ?: 0L) > 0L }
            .map { it.copy(pingMs = delays.getValue(it.guid)) }
            .sortedBy { it.pingMs }
}
