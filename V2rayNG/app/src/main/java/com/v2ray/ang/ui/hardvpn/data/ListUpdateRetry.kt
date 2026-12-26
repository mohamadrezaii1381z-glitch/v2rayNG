package com.v2ray.ang.ui.hardvpn.data

import android.content.Context
import android.net.ConnectivityManager
import com.v2ray.ang.handler.MmkvManager

/** The way a download takes. A list that is blocked on one way is often reachable on another. */
data class UpdateRoute(val network: Long, val vpn: Boolean) {
    companion object {
        /** @param vpnConnected the Xray tunnel leaves this app out, so Android does not report it here */
        fun current(context: Context, vpnConnected: Boolean): UpdateRoute? {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
            val network = manager.activeNetwork ?: return null
            return UpdateRoute(
                network = network.networkHandle,
                vpn = vpnConnected || NetworkPath.current(context) == NetworkPath.Tunnel,
            )
        }
    }
}

/** Failed downloads of one list in a row, and when and how the last one was tried. */
data class FailedUpdate(val count: Int, val atMs: Long, val route: UpdateRoute) {

    fun encode(): String = "$count $atMs ${route.network} ${route.vpn}"

    companion object {
        fun decode(text: String?): FailedUpdate? {
            val parts = text.orEmpty().split(' ')
            if (parts.size != 4) return null
            return FailedUpdate(
                count = parts[0].toIntOrNull()?.coerceAtLeast(1) ?: return null,
                atMs = parts[1].toLongOrNull() ?: return null,
                route = UpdateRoute(parts[2].toLongOrNull() ?: return null, parts[3].toBoolean()),
            )
        }
    }
}

/**
 * When a list whose download failed is tried again without a tap. Another way out is a reason to
 * try sooner, and the pauses double, so a list that is blocked everywhere costs almost nothing.
 */
object ListRetryPolicy {
    private const val SECOND = 1_000L
    private const val MINUTE = 60 * SECOND

    fun mayTry(last: FailedUpdate?, route: UpdateRoute, nowMs: Long, hasServers: Boolean): Boolean {
        if (last == null || nowMs < last.atMs) return true
        // The list may only be blocked without a VPN. Repeats itself only after a try without one.
        if (route.vpn && !last.route.vpn) return true
        val pause = when {
            route != last.route -> if (hasServers) growing(2 * MINUTE, 60 * MINUTE, last) else growing(5 * SECOND, 5 * MINUTE, last)
            hasServers -> growing(30 * MINUTE, 6 * 60 * MINUTE, last)
            else -> growing(15 * SECOND, 10 * MINUTE, last)
        }
        return nowMs - last.atMs >= pause
    }

    private fun growing(first: Long, longest: Long, last: FailedUpdate): Long =
        (first shl (last.count - 1).coerceAtMost(12)).coerceAtMost(longest)
}

/** Stored, so the app and the daily check in its own process keep to the same pauses. */
object ListUpdateFailures {
    private const val KEY = "hardvpn_update_failed_"

    fun mayTry(sourceId: String, route: UpdateRoute, hasServers: Boolean): Boolean =
        ListRetryPolicy.mayTry(read(sourceId), route, System.currentTimeMillis(), hasServers)

    fun record(sourceId: String, route: UpdateRoute?, updated: Boolean) {
        if (updated) {
            clear(sourceId)
        } else if (route != null) {
            // Without a network nothing was tried.
            val failure = FailedUpdate((read(sourceId)?.count ?: 0) + 1, System.currentTimeMillis(), route)
            MmkvManager.encodeSettings(KEY + sourceId, failure.encode())
        }
    }

    fun clear(sourceId: String) {
        MmkvManager.encodeSettings(KEY + sourceId, "")
    }

    private fun read(sourceId: String) = FailedUpdate.decode(MmkvManager.decodeSettingsString(KEY + sourceId))
}
