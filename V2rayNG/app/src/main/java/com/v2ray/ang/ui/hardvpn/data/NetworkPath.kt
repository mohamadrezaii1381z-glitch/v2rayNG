package com.v2ray.ang.ui.hardvpn.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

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
