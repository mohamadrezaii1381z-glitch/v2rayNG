package com.v2ray.ang.ui.hardvpn.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** How this app reaches the internet, which decides whether a latency test can be true. */
enum class NetworkPath {
    Offline,

    /** Through a VPN, ours or another app's: a test would measure that VPN instead. */
    Tunnel,
    Direct;

    companion object {
        /** The Xray tunnel leaves this app out, so it is [Direct] while that one is connected. */
        fun current(context: Context): NetworkPath {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return Offline
            val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities) ?: return Offline
            return if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) Tunnel else Direct
        }
    }
}

/** The network this app uses, null while there is none. Emits again on every change. */
fun networkChanges(context: Context): Flow<Long?> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(network.networkHandle)
        }

        override fun onLost(network: Network) {
            trySend(null)
        }
    }
    trySend(manager?.activeNetwork?.networkHandle)
    try {
        manager?.registerDefaultNetworkCallback(callback)
    } catch (e: RuntimeException) {
        // Android limits the callbacks per app; without one, a retry waits for the next check.
        LogUtil.e(AppConfig.TAG, "HardVPN lists: cannot watch the network", e)
    }
    awaitClose { runCatching { manager?.unregisterNetworkCallback(callback) } }
}.distinctUntilChanged().conflate()
