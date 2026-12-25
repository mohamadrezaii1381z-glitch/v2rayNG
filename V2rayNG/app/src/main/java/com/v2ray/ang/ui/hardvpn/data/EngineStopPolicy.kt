package com.v2ray.ang.ui.hardvpn.data

/**
 * Decides when a requested Xray stop may be reported as finished.
 *
 * The daemon registers its command receiver before it starts the core and removes it after
 * stopping, so "no receiver answered" proves that no core is running. The one exception is a
 * start that was requested but not confirmed yet: the daemon may still be launching.
 */
object EngineStopPolicy {

    enum class Decision { Stopped, Retry, TimedOut }

    /** How long an unanswered stop is repeated while a start may still be on its way. */
    const val START_GRACE_MS = 3_000L

    /**
     * Upper bound for the daemon to confirm a stop, which normally takes a fraction of a second.
     * After it the daemon's process is ended, so waiting longer would gain nothing.
     */
    const val STOP_TIMEOUT_MS = 2_500L

    /** A start that is confirmed this long after it was cancelled is still the cancelled one. */
    const val CANCELLED_START_WINDOW_MS = 30_000L

    /**
     * @param handled whether a daemon answered the stop request; null when that is unknown
     * @param startUnconfirmed a start was requested and the daemon never confirmed or refused it
     */
    fun decide(handled: Boolean?, startUnconfirmed: Boolean, waitedMs: Long): Decision = when {
        handled == false -> if (!startUnconfirmed || waitedMs >= START_GRACE_MS) Decision.Stopped else Decision.Retry
        waitedMs >= STOP_TIMEOUT_MS -> Decision.TimedOut
        else -> Decision.Retry
    }

    /** True when a "started" report belongs to a start the user already cancelled. */
    fun isCancelledStart(cancelledAtMs: Long?, nowMs: Long): Boolean =
        cancelledAtMs != null && nowMs - cancelledAtMs in 0L..CANCELLED_START_WINDOW_MS
}
