package com.v2ray.ang.ui.hardvpn.data

/**
 * Detects a WireGuard server that stopped answering, from the tunnel's own byte counters.
 *
 * A WireGuard peer answers received data within about 10 seconds, with a keepalive when it has
 * nothing else to send. Bytes that stay unanswered much longer mean the server is unreachable.
 * An idle tunnel sends nothing and is therefore never reported.
 */
class TunnelResponseMonitor {

    private var lastRx = -1L
    private var lastTx = -1L
    private var lastSampleAt = 0L
    private var unansweredSince: Long? = null
    private var reported = false

    /** Feeds one sample; returns true once per outage, when it is first detected. */
    fun onSample(rx: Long, tx: Long, nowMs: Long): Boolean {
        val gap = nowMs - lastSampleAt
        val answered = rx != lastRx
        val sent = tx > lastTx
        lastRx = rx
        lastTx = tx
        lastSampleAt = nowMs
        if (answered || gap !in 0L..MAX_SAMPLE_GAP_MS) {
            unansweredSince = null
            if (answered) reported = false
            return false
        }
        val since = unansweredSince ?: if (sent) nowMs.also { unansweredSince = it } else return false
        if (reported || nowMs - since < SILENCE_LIMIT_MS) return false
        reported = true
        return true
    }

    companion object {
        const val SILENCE_LIMIT_MS = 30_000L

        /** Counters are read only while Home is visible; a longer pause proves nothing. */
        const val MAX_SAMPLE_GAP_MS = 10_000L
    }
}
