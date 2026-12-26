package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.PingSchedule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class PingScheduleTest {

    private val now = 1_000_000_000L

    private fun server(id: String, ping: Long? = null, source: String = "s") = SafeServer(
        guid = id, displayName = id, location = "", countryCode = null, pingMs = ping,
        domain = ConfigDomain.Explore, sourceId = source, sourceName = source,
    )

    @Test
    fun neverMeasuredIsDue() {
        assertTrue(PingSchedule.isDue(0L, now, opened = false))
    }

    @Test
    fun openingMeasuresAgainExceptRightAfterARun() {
        assertFalse(PingSchedule.isDue(now - 60_000L, now, opened = true))
        assertTrue(PingSchedule.isDue(now - PingSchedule.REOPEN_GAP_MS, now, opened = true))
        assertFalse(PingSchedule.isDue(now - PingSchedule.REOPEN_GAP_MS, now, opened = false))
    }

    @Test
    fun openAppRepeatsAfterThreeHours() {
        assertEquals(1L, PingSchedule.remainingMs(now - PingSchedule.INTERVAL_MS + 1, now, opened = false))
        assertTrue(PingSchedule.isDue(now - PingSchedule.INTERVAL_MS, now, opened = false))
    }

    @Test
    fun clockSetBackIsDue() {
        assertTrue(PingSchedule.isDue(now + 5_000L, now, opened = false))
    }

    @Test
    fun shortListIsTestedCompletely() {
        val servers = List(5) { server("$it") }
        assertEquals(servers, PingSchedule.pick(servers, 10))
    }

    @Test
    fun longListRepeatsTheFastestAndTriesNewOnes() {
        val measured = List(30) { server("m$it", ping = 500L - it) }
        val unknown = List(100) { server("u$it") }
        val picked = PingSchedule.pick(unknown + measured, 20, Random(1)).map { it.guid }
        assertEquals(20, picked.toSet().size)
        assertEquals((20..29).map { "m$it" }.toSet(), picked.filter { it.startsWith("m") }.toSet())
    }

    @Test
    fun freeSlotsGoToWhicheverGroupHasServers() {
        val measured = List(30) { server("m$it", ping = 1L + it) }
        val picked = PingSchedule.pick(measured + server("u"), 20, Random(1)).map { it.guid }
        assertEquals(20, picked.size)
        assertTrue("u" in picked)
    }

    @Test
    fun fastestComesFirstAndUnmeasuredKeepTheirOrder() {
        val sorted = sortedByPing(
            listOf(server("a"), server("b", 90L), server("c", -1L), server("d", 40L)),
        ) { it.pingMs }
        assertEquals(listOf("d", "b", "a", "c"), sorted.map { it.guid })
    }

    @Test
    fun newOrderIsTheSameSetOfServers() {
        val list = listOf(server("a"), server("b"))
        assertTrue(sameEntries(list, list.reversed()) { it.guid })
        assertFalse(sameEntries(list, listOf(server("a"), server("c"))) { it.guid })
    }

    @Test
    fun rowsShowTheNewestResult() {
        val ping = PingUiState(domain = ConfigDomain.Home, progress = 0.5f, live = mapOf("a" to 70L, "b" to -1L))
        assertEquals(70L, ping.of(server("a", 200L)))
        assertEquals(-1L, ping.of(server("b", 200L)))
        assertEquals(200L, ping.of(server("c", 200L)))
        assertEquals(0.5f, ping.progressOf(ConfigDomain.Home))
        assertEquals(null, ping.progressOf(ConfigDomain.Explore))
    }
}
