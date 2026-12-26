package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.TunnelResponseMonitor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class TunnelResponseMonitorTest {

    /** Feeds one sample every 2 seconds and returns the times at which an outage was reported. */
    private fun report(
        monitor: TunnelResponseMonitor,
        seconds: IntProgression,
        rx: (Int) -> Long,
        tx: (Int) -> Long,
    ): List<Int> = seconds.filter { monitor.onSample(rx(it), tx(it), it * 1_000L) }

    @Test
    fun idleTunnelIsNeverReported() {
        assertEquals(emptyList<Int>(), report(TunnelResponseMonitor(), 0..600 step 2, { 100L }, { 100L }))
    }

    @Test
    fun unansweredTrafficIsReportedOnce() {
        val reports = report(TunnelResponseMonitor(), 0..120 step 2, { 100L }, { 100L + it })
        // First unanswered bytes are seen at 2 s.
        assertEquals(listOf(32), reports)
    }

    @Test
    fun answersResetTheOutage() {
        val monitor = TunnelResponseMonitor()
        assertEquals(listOf(32), report(monitor, 0..40 step 2, { 100L }, { 100L + it }))
        assertFalse(monitor.onSample(200L, 200L, 42_000L))
        assertEquals(listOf(74), report(monitor, 44..100 step 2, { 200L }, { 200L + it }))
    }

    @Test
    fun pausedSamplingStartsOver() {
        val monitor = TunnelResponseMonitor()
        report(monitor, 0..20 step 2, { 100L }, { 100L + it })
        assertFalse(monitor.onSample(100L, 900L, 300_000L))
    }
}
