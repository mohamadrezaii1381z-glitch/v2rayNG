package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.SafeServer
import kotlin.random.Random

/** When the server lists are measured without a tap, and which servers a run covers. */
object PingSchedule {

    /** Repeat while the app stays open. */
    const val INTERVAL_MS = 3 * 60 * 60_000L

    /** Leaving and reopening the app within this time does not measure again. */
    const val REOPEN_GAP_MS = 2 * 60_000L

    /** Next try after a run in which no server answered, which usually means a bad network. */
    const val RETRY_MS = 10 * 60_000L

    /** Keeps the start of the app, and the seconds after a disconnect, free for the user. */
    const val SETTLE_MS = 2_000L

    /**
     * @param measuredAtMs end of the last run, 0 for none
     * @param opened the app was opened and has not measured since
     */
    fun isDue(measuredAtMs: Long, nowMs: Long, opened: Boolean): Boolean =
        remainingMs(measuredAtMs, nowMs, opened) == 0L

    /** Time until the next run. A clock that was set back counts as due. */
    fun remainingMs(measuredAtMs: Long, nowMs: Long, opened: Boolean): Long {
        val age = nowMs - measuredAtMs
        if (measuredAtMs <= 0L || age < 0L) return 0L
        return ((if (opened) REOPEN_GAP_MS else INTERVAL_MS) - age).coerceAtLeast(0L)
    }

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
