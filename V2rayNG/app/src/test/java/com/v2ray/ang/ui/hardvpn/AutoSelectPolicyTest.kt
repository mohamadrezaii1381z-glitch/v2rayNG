package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.AutoSelectPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoSelectPolicyTest {

    private fun server(guid: String, source: String) = SafeServer(
        guid = guid,
        displayName = guid,
        location = "",
        countryCode = null,
        pingMs = null,
        domain = ConfigDomain.Home,
        sourceId = source,
        sourceName = source,
    )

    @Test
    fun resultsExpireAndAreInvalidWhenNeverMeasuredOrFromTheFuture() {
        val now = 10_000_000L
        assertTrue(AutoSelectPolicy.isFresh(now, now))
        assertTrue(AutoSelectPolicy.isFresh(now - AutoSelectPolicy.RESULT_LIFETIME_MS + 1, now))
        assertFalse(AutoSelectPolicy.isFresh(now - AutoSelectPolicy.RESULT_LIFETIME_MS, now))
        assertFalse(AutoSelectPolicy.isFresh(0L, now))
        assertFalse(AutoSelectPolicy.isFresh(now + 1, now))
    }

    @Test
    fun candidatesAreSharedBetweenSources() {
        val servers = (1..5).map { server("a$it", "a") } + server("b1", "b") + server("c1", "c")
        assertEquals(
            listOf("a1", "b1", "c1", "a2"),
            AutoSelectPolicy.pickCandidates(servers, 4).map { it.guid },
        )
        assertEquals(7, AutoSelectPolicy.pickCandidates(servers, 75).size)
        assertTrue(AutoSelectPolicy.pickCandidates(emptyList(), 75).isEmpty())
    }

    @Test
    fun testingEndsWhenAllAnsweredOrTheFirstAnswerSettled() {
        assertFalse(AutoSelectPolicy.isComplete(listOf(0L, -1L), null))
        assertFalse(AutoSelectPolicy.isComplete(listOf(0L, 90L), AutoSelectPolicy.SETTLE_MS - 1))
        assertTrue(AutoSelectPolicy.isComplete(listOf(0L, 90L), AutoSelectPolicy.SETTLE_MS))
        assertTrue(AutoSelectPolicy.isComplete(listOf(-1L, -1L), null))
    }
}
