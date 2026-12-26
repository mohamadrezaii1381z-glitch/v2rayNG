package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.SafeServer
import kotlin.random.Random

/** When the server lists are measured without a tap, and which servers a run covers. */
object PingSchedule {

    /** Results stay stored and visible for as long as it takes until the next run. */
    const val INTERVAL_MS = 5 * 60 * 60_000L

    /** Next try after a run that no server answered, or that a connection or leaving the app ended. */
    const val RETRY_MS = 30 * 60_000L

    /** Keeps the start of the app, and the seconds after a disconnect, free for the user. */
    const val SETTLE_MS = 2_000L

    /** @param measuredAtMs end of the last run, 0 for none. A clock that was set back counts as due. */
    fun isDue(measuredAtMs: Long, nowMs: Long): Boolean =
        measuredAtMs <= 0L || nowMs - measuredAtMs !in 0L until INTERVAL_MS

    /** What to store as the end of a run without a usable result, so the next one is [RETRY_MS] away. */
    fun retryMark(previousMs: Long, nowMs: Long): Long =
        maxOf(previousMs.takeIf { it <= nowMs } ?: 0L, nowMs - INTERVAL_MS + RETRY_MS)

    /**
     * Up to [limit] servers. In a longer list one half repeats the fastest known servers and the
     * other half tries new ones, so the list keeps improving with every run.
     */
    fun pick(servers: List<SafeServer>, limit: Int, random: Random = Random.Default): List<SafeServer> {
        if (servers.size <= limit) return servers
        val (measured, unknown) = servers.partition { it.hasMeasuredPing }
        val known = measured.sortedBy { it.pingMs }.take(maxOf(limit / 2, limit - unknown.size))
        return known + AutoSelectPolicy.pickCandidates(unknown.shuffled(random), limit - known.size)
    }
}
