package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.EndpointResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EndpointResolverTest {

    @Test
    fun failedLookupsAreRepeatedUntilOneSucceeds() {
        val calls = AtomicInteger()
        val resolver = EndpointResolver<String>(timeoutMs = 5_000, retryMs = 5) {
            when (calls.incrementAndGet()) {
                1 -> false
                2 -> throw IllegalStateException("lookup failed")
                else -> true
            }
        }
        assertTrue(resolver.await("server") { true })
        assertEquals(3, calls.get())
    }

    @Test
    fun aCancelledStartDoesNotWaitForAHangingLookup() {
        val hanging = CountDownLatch(1)
        val resolver = EndpointResolver<String>(timeoutMs = 60_000) { hanging.await(60, TimeUnit.SECONDS) }
        val questions = AtomicInteger()
        val startedAt = System.nanoTime()
        assertFalse(resolver.await("server") { questions.incrementAndGet() < 3 })
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt) < 5_000)
        hanging.countDown()
    }

    @Test
    fun anUnresolvableServerEndsAtTheTimeLimit() {
        val resolver = EndpointResolver<String>(timeoutMs = 100, retryMs = 5) { false }
        assertFalse(resolver.await("server") { true })
    }
}
