package app.subscanner.android.vpn

import app.subscanner.android.core.VpnStatus
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure decision logic for the VPN lifecycle, kept Android-free for tests.
 *
 * The service serializes start/switch/stop bodies behind a mutex and
 * cancels the superseded operation, but cancellation alone is not enough:
 * blocking calls (Firefox power-on, TUN establish, Xray startLoop) return
 * after the cancel lands, so every side effect is also gated on the
 * operation's generation still being current.
 */
internal class GenerationGuard {
    private val value = AtomicInteger(0)

    /** Starts a new operation; every older generation becomes stale. */
    fun next(): Int = value.incrementAndGet()

    /** Invalidates whatever operation is in flight (disconnect/destroy). */
    fun invalidate(): Int = value.incrementAndGet()

    fun isCurrent(gen: Int): Boolean = value.get() == gen

    val current: Int get() = value.get()
}

internal object FailoverExclusions {
    /**
     * Keys a failover candidate must never have: everything that already
     * failed in this cycle plus the current node, unconditionally. The
     * current node used to be excluded only because the health check
     * happened to add it to the failed set first; any path that cleared
     * that set (a fresh establish, a manual switch) could re-pick the
     * very node that just died.
     */
    fun forFailover(failedKeys: Set<String>, currentKey: String?): Set<String> {
        val out = failedKeys.filterTo(HashSet()) { it.isNotBlank() }
        if (!currentKey.isNullOrBlank()) out.add(currentKey)
        return out
    }
}

internal object SplitTunnelPolicy {
    /**
     * ALLOW_ONLY with zero successfully allowed apps would silently route
     * every app through the VPN — the exact opposite of what the user
     * selected. Abort with an honest error instead.
     */
    fun shouldAbortAllowOnly(addedCount: Int): Boolean = addedCount <= 0
}

internal object TunnelHealthPolicy {
    /**
     * Consecutive missed health checks before a Firefox tunnel is declared
     * dead. Firefox has no failover candidate (auto-switching would change
     * the engine behind the user's back), so the honest outcome is an
     * ERROR state — even when auto-switch is off.
     */
    const val FIREFOX_DEAD_THRESHOLD = 3

    fun isFirefoxTunnelDead(consecutiveFails: Int): Boolean =
        consecutiveFails >= FIREFOX_DEAD_THRESHOLD
}

internal enum class AutoBestWatchOutcome {
    DONE,
    FAILED,
    DISCONNECTED,
    WAITING,
}

internal object AutoBestWatchPolicy {
    /**
     * What the auto-best watcher may conclude from the VPN state. DONE
     * requires the connected node to be the selected one: CONNECTED on a
     * different config (user switched manually, switch never landed) is
     * not success. DISCONNECTED is terminal too — waiting for the full
     * timeout after the user disconnected only delays the honest answer.
     */
    fun decide(
        status: VpnStatus,
        activeKey: String?,
        expectedKey: String,
    ): AutoBestWatchOutcome = when (status) {
        VpnStatus.CONNECTED ->
            if (activeKey == expectedKey) AutoBestWatchOutcome.DONE
            else AutoBestWatchOutcome.FAILED
        VpnStatus.ERROR -> AutoBestWatchOutcome.FAILED
        VpnStatus.DISCONNECTED -> AutoBestWatchOutcome.DISCONNECTED
        VpnStatus.CONNECTING, VpnStatus.RECONNECTING -> AutoBestWatchOutcome.WAITING
    }
}
