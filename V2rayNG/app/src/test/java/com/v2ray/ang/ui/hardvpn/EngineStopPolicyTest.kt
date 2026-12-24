package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.EngineStopPolicy
import com.v2ray.ang.ui.hardvpn.data.EngineStopPolicy.Decision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EngineStopPolicyTest {

    @Test
    fun missingDaemonMeansStoppedWhenNoStartIsPending() {
        assertEquals(Decision.Stopped, EngineStopPolicy.decide(false, startUnconfirmed = false, waitedMs = 0L))
    }

    @Test
    fun missingDaemonIsRetriedWhileAStartMayStillArrive() {
        val grace = EngineStopPolicy.START_GRACE_MS
        assertEquals(Decision.Retry, EngineStopPolicy.decide(false, startUnconfirmed = true, waitedMs = grace - 1))
        assertEquals(Decision.Stopped, EngineStopPolicy.decide(false, startUnconfirmed = true, waitedMs = grace))
    }

    @Test
    fun answeredOrUnknownStopIsNeverAssumedToBeFinished() {
        val timeout = EngineStopPolicy.STOP_TIMEOUT_MS
        listOf(true, null).forEach { handled ->
            assertEquals(Decision.Retry, EngineStopPolicy.decide(handled, startUnconfirmed = false, waitedMs = 0L))
            assertEquals(Decision.TimedOut, EngineStopPolicy.decide(handled, startUnconfirmed = false, waitedMs = timeout))
        }
    }

    @Test
    fun onlyARecentCancellationClaimsAStartReport() {
        val window = EngineStopPolicy.CANCELLED_START_WINDOW_MS
        assertFalse(EngineStopPolicy.isCancelledStart(null, nowMs = 1_000L))
        assertTrue(EngineStopPolicy.isCancelledStart(1_000L, nowMs = 1_000L + window))
        assertFalse(EngineStopPolicy.isCancelledStart(1_000L, nowMs = 1_001L + window))
    }
}
