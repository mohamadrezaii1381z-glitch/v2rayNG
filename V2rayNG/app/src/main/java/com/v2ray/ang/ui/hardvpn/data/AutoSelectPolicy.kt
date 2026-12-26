package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.SafeServer

/** Rules for choosing a Home server automatically from real latency tests. */
object AutoSelectPolicy {

    /** Older results say little about a server now, and nothing about whether it still works. */
    const val RESULT_LIFETIME_MS = 10 * 60_000L

    /** Extra time for faster servers to answer after the first one did. */
    const val SETTLE_MS = 2_000L

    fun isFresh(measuredAtMs: Long, nowMs: Long): Boolean =
        measuredAtMs > 0L && nowMs - measuredAtMs in 0L until RESULT_LIFETIME_MS

    /** Up to [limit] servers, taken in turn from every source so one dead source cannot fill the test. */
    fun pickCandidates(servers: List<SafeServer>, limit: Int): List<SafeServer> {
        val queues = servers.groupBy { it.sourceId }.values.map { it.iterator() }
        val picked = ArrayList<SafeServer>(minOf(limit, servers.size))
        while (picked.size < limit) {
            val before = picked.size
            queues.forEach { if (picked.size < limit && it.hasNext()) picked.add(it.next()) }
            if (picked.size == before) break
        }
        return picked
    }

    /**
     * True when waiting longer cannot pay off: every server reported, or the first usable
     * answer is [SETTLE_MS] old. [delays] holds 0 for "no result yet" and a negative failure.
     */
    fun isComplete(delays: Collection<Long>, sinceFirstAnswerMs: Long?): Boolean =
        delays.none { it == 0L } || (sinceFirstAnswerMs != null && sinceFirstAnswerMs >= SETTLE_MS)
}
