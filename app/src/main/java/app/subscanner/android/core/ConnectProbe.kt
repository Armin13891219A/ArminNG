package app.subscanner.android.core

import kotlinx.coroutines.delay

/**
 * Honest connection readiness: the UI must stay in CONNECTING until the
 * tunnel actually carries traffic. Xray's startLoop returns as soon as the
 * core process is up, seconds before the outbound handshake/DNS/first byte,
 * so "connected" is only claimed after the first successful probe through
 * the tunnel.
 */
object ConnectProbe {

    /** Total budget for the first successful through-tunnel probe. */
    const val READY_TIMEOUT_MS = 20_000L

    /** Pause between probe attempts while the tunnel warms up. */
    const val RETRY_DELAY_MS = 250L

    /**
     * Repeatedly runs [probe] (returns delay ms, <= 0 on failure) until it
     * succeeds, [timeoutMs] elapses, or [isCancelled] turns true.
     * Returns the successful probe delay, or null on timeout/cancel.
     */
    suspend fun awaitReady(
        timeoutMs: Long = READY_TIMEOUT_MS,
        retryDelayMs: Long = RETRY_DELAY_MS,
        isCancelled: () -> Boolean = { false },
        nowMs: () -> Long = { System.currentTimeMillis() },
        probe: suspend () -> Long,
    ): Long? {
        val deadline = nowMs() + timeoutMs
        while (!isCancelled()) {
            val delayMs = runCatching { probe() }.getOrDefault(-1L)
            if (delayMs > 0L) return delayMs
            if (isCancelled() || nowMs() >= deadline) return null
            delay(retryDelayMs)
        }
        return null
    }
}
