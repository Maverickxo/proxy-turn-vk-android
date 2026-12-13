package com.wdtt.client

import kotlin.math.min
import kotlin.random.Random

/**
 * Backoff used by the foreground sync loop.  The first retry is 20 seconds,
 * then 40, 80 ... up to five minutes.  Jitter is deliberately injected so a
 * fleet of clients does not reconnect at the same instant after an outage.
 */
internal object ProfileSyncScheduler {
    const val SUCCESS_DELAY_MS = 20_000L
    const val MAX_DELAY_MS = 300_000L

    fun nextDelayMs(previousFailureDelayMs: Long?, succeeded: Boolean, jitterMs: Long = 0L): Long {
        val base = if (succeeded) {
            SUCCESS_DELAY_MS
        } else {
            val previous = previousFailureDelayMs
            if (previous == null) SUCCESS_DELAY_MS
            else min(MAX_DELAY_MS, previous.coerceAtLeast(SUCCESS_DELAY_MS) * 2L)
        }
        return (base + jitterMs.coerceIn(0L, 5_000L)).coerceAtMost(MAX_DELAY_MS + 5_000L)
    }

    fun jitter(random: Random = Random.Default): Long = random.nextLong(0L, 5_001L)
}
