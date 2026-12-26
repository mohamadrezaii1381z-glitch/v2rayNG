package com.v2ray.ang.ui.hardvpn.data

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Waits for the server name lookups of a WireGuard start without giving up control.
 *
 * GoBackend (amneziawg-android v3.1.20260814) resolves names itself, up to ten times and without
 * a way to interrupt it. With a network that does not answer, a cancelled start kept every other
 * connection waiting for minutes. The lookups therefore run here first, on a thread that can be
 * left behind; GoBackend then finds the answers in the config's own cache. Remove this once
 * GoBackend can cancel a start.
 *
 * @param resolve performs one blocking round of lookups and returns true once all succeeded
 */
internal class EndpointResolver<T>(
    private val timeoutMs: Long = 20_000L,
    private val retryMs: Long = 1_000L,
    private val resolve: (T) -> Boolean,
) {
    /** True when resolved; false on timeout or as soon as [isWanted] turns false. */
    fun await(target: T, isWanted: () -> Boolean): Boolean {
        val resolved = CountDownLatch(1)
        val abandoned = CountDownLatch(1)
        thread(name = "endpoint-lookup", isDaemon = true) {
            do {
                if (runCatching { resolve(target) }.getOrDefault(false)) {
                    resolved.countDown()
                    return@thread
                }
            } while (!abandoned.await(retryMs, TimeUnit.MILLISECONDS))
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (isWanted() && System.nanoTime() < deadline) {
                if (resolved.await(POLL_MS, TimeUnit.MILLISECONDS)) return true
            }
            return false
        } finally {
            abandoned.countDown()
        }
    }

    private companion object {
        const val POLL_MS = 50L
    }
}
