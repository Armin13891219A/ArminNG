package app.subscanner.android.mihomo

/**
 * Throttles repeated identical core log lines. A failing mihomo dial
 * retries every probe attempt and flooded Armin's in-app log with
 * hundreds of identical "[TCP] dial ... error" lines (1.3.9). The
 * first occurrence is emitted immediately; identical repeats inside
 * [windowMs] are suppressed and counted, and the next emission after
 * the window carries a "(×N repeated)" suffix so nothing is hidden.
 */
class MihomoLogDeduper(
    private val windowMs: Long = 15_000L,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private var lastMsg: String? = null
    private var lastEmitMs: Long = Long.MIN_VALUE
    private var suppressed: Int = 0

    /** Returns the line to log, or null when it is a suppressed repeat. */
    @Synchronized
    fun offer(msg: String): String? {
        val now = nowMs()
        if (msg == lastMsg && now - lastEmitMs < windowMs) {
            suppressed++
            return null
        }
        val out = if (msg == lastMsg && suppressed > 0) {
            "$msg (×${suppressed + 1} repeated)"
        } else {
            msg
        }
        lastMsg = msg
        lastEmitMs = now
        suppressed = 0
        return out
    }

    @Synchronized
    fun reset() {
        lastMsg = null
        lastEmitMs = Long.MIN_VALUE
        suppressed = 0
    }
}
