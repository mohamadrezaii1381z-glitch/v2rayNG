package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.ConnectTarget
import com.v2ray.ang.ui.hardvpn.data.ConnectionOwner
import com.v2ray.ang.ui.hardvpn.data.SwitchPolicy
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SwitchPolicyTest {

    private val later = SwitchPolicy.DOUBLE_TAP_MS
    private val policy = SwitchPolicy()
    private val home = ConnectTarget(ConnectionOwner.Home, "a")
    private val wireGuard = ConnectTarget(ConnectionOwner.WireGuard, "b")

    @Test
    fun secondTapOfADoubleTapDoesNotCancelTheConnect() {
        assertTrue(policy.acceptConnect(home, 0L, busy = false))
        assertFalse(policy.acceptStop(later - 1))
        assertTrue(policy.isWanted(home))
        assertTrue(policy.acceptStop(later))
        assertFalse(policy.isWanted(home))
    }

    @Test
    fun secondTapOfADoubleTapDoesNotReconnectAfterAStop() {
        assertTrue(policy.acceptStop(0L))
        assertFalse(policy.acceptConnect(home, later - 1, busy = true))
        assertTrue(policy.acceptConnect(home, later, busy = true))
    }

    @Test
    fun repeatedTapsOnARunningRequestCountOnce() {
        assertTrue(policy.acceptConnect(home, 0L, busy = false))
        assertFalse(policy.acceptConnect(home.copy(), 10L, busy = true))
        assertTrue(policy.isWanted(home))
        // Once it has finished or failed, the same server can be requested again.
        assertTrue(policy.acceptConnect(home.copy(), 20L, busy = false))
    }

    @Test
    fun newestTargetReplacesTheOneInProgress() {
        assertTrue(policy.acceptConnect(home, 0L, busy = false))
        assertTrue(policy.acceptConnect(wireGuard, 10L, busy = true))
        assertFalse(policy.isWanted(home))
        assertTrue(policy.isWanted(wireGuard))
    }

    @Test
    fun aCancelledRequestStaysCancelledWhenTheSameServerIsRequestedAgain() {
        assertTrue(policy.acceptConnect(home, 0L, busy = false))
        assertTrue(policy.acceptStop(later))
        val again = home.copy()
        assertTrue(policy.acceptConnect(again, 2 * later, busy = true))
        assertFalse(policy.isWanted(home))
        assertTrue(policy.isWanted(again))
    }
}
