package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.data.HardVpnEngine.EngineEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Runs one latency batch at a time through the existing test service. Main thread only. */
class ServerPingRunner(private val engine: HardVpnEngine) {

    private var activeBatch: String? = null

    /**
     * Tests [guids] and returns the delay of each server that was tested, negative for no answer,
     * or null when the test service was told to stop, for example from its notification.
     * [onProgress] receives all results so far, at most once per [stepMs]. A batch that goes silent
     * ends with what it has, because the test service may have been killed.
     */
    suspend fun measure(
        guids: List<String>,
        stepMs: Long = STEP_MS,
        onProgress: (Map<String, Long>) -> Unit,
    ): Map<String, Long>? {
        val batch = UUID.randomUUID().toString()
        val results = HashMap<String, Long>(guids.size)
        var cancelled = false
        activeBatch = batch
        try {
            coroutineScope {
                val ended = CompletableDeferred<Unit>()
                val listener = launch(start = CoroutineStart.UNDISPATCHED) {
                    engine.engineEvents.collect { event ->
                        when (event) {
                            is EngineEvent.PingResult -> if (event.requestId == batch) results[event.guid] = event.delayMs
                            is EngineEvent.PingEnded -> if (event.requestId == batch) {
                                cancelled = !event.completed
                                ended.complete(Unit)
                            }
                            else -> Unit
                        }
                    }
                }
                engine.startPingBatch(guids, batch)
                var reported = 0
                var silentMs = 0L
                while (!ended.isCompleted && silentMs < SILENCE_LIMIT_MS) {
                    withTimeoutOrNull(stepMs) { ended.await() }
                    if (results.size == reported) {
                        silentMs += stepMs
                    } else {
                        silentMs = 0L
                        reported = results.size
                        onProgress(HashMap(results))
                    }
                }
                listener.cancel()
                if (ended.isCompleted) activeBatch = null
            }
        } finally {
            if (activeBatch == batch) stop()
        }
        return results.takeUnless { cancelled }
    }

    /** Ends the running batch at once, so that nothing competes with a connection. */
    fun stop() {
        if (activeBatch == null) return
        activeBatch = null
        engine.cancelPing()
    }

    private companion object {
        const val STEP_MS = 500L
        const val SILENCE_LIMIT_MS = 20_000L
    }
}
