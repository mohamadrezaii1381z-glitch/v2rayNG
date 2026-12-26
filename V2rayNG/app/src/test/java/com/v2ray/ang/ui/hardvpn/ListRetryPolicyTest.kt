package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.FailedUpdate
import com.v2ray.ang.ui.hardvpn.data.ListRetryPolicy
import com.v2ray.ang.ui.hardvpn.data.UpdateRoute
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ListRetryPolicyTest {

    private val now = 1_000_000_000L
    private val minute = 60_000L
    private val wifi = UpdateRoute(network = 1, vpn = false)

    private fun failed(count: Int, minutesAgo: Long, route: UpdateRoute = wifi) = FailedUpdate(count, now - minutesAgo * minute, route)

    private fun mayTry(last: FailedUpdate?, route: UpdateRoute = wifi, hasServers: Boolean = true) =
        ListRetryPolicy.mayTry(last, route, now, hasServers)

    @Test
    fun aListThatDidNotFailIsTriedAtOnce() {
        assertTrue(mayTry(null))
    }

    @Test
    fun pausesOnTheSameNetworkDouble() {
        assertFalse(mayTry(failed(1, 29)))
        assertTrue(mayTry(failed(1, 30)))
        assertFalse(mayTry(failed(2, 59)))
        assertTrue(mayTry(failed(2, 60)))
        assertFalse(mayTry(failed(40, 6 * 60 - 1)))
        assertTrue(mayTry(failed(40, 6 * 60)))
    }

    @Test
    fun aVpnIsTriedAtOnceButOnlyOnce() {
        val vpn = wifi.copy(vpn = true)
        assertTrue(mayTry(failed(9, 0), route = vpn))
        assertFalse(mayTry(failed(1, 5, route = vpn), route = vpn))
    }

    @Test
    fun anotherNetworkIsTriedSooner() {
        val mobile = UpdateRoute(network = 2, vpn = false)
        assertFalse(mayTry(failed(1, 1), route = mobile))
        assertTrue(mayTry(failed(1, 2), route = mobile))
        assertTrue(mayTry(failed(40, 60), route = mobile))
    }

    @Test
    fun anEmptySectionIsTriedMoreOften() {
        assertTrue(mayTry(failed(1, 1), hasServers = false))
        assertFalse(mayTry(failed(9, 9), hasServers = false))
        assertTrue(mayTry(failed(9, 10), hasServers = false))
    }

    @Test
    fun failuresSurviveStorage() {
        val failure = failed(3, 7, UpdateRoute(network = 1234567890123L, vpn = true))
        assertEquals(failure, FailedUpdate.decode(failure.encode()))
        listOf(null, "", "1 2 3", "x 2 3 true").forEach { assertNull(FailedUpdate.decode(it)) }
    }
}
