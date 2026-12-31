package app.subscanner.android.vpn

import app.subscanner.android.core.VpnEngine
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

internal object NextNodePolicy {
    /**
     * Next Node is meaningful whenever a tunnel exists or is being built:
     * CONNECTING included — the user is asking to abandon the in-flight
     * attempt, and the lifecycle serializer cancels it for real.
     * DISCONNECTED/ERROR have nothing to move away from.
     */
    fun canNext(status: VpnStatus): Boolean = when (status) {
        VpnStatus.CONNECTING, VpnStatus.RECONNECTING, VpnStatus.CONNECTED -> true
        VpnStatus.DISCONNECTED, VpnStatus.ERROR -> false
    }

    /**
     * Candidate exclusions for a manual Next: everything already failed
     * plus every node the user is moving away from — the connected node,
     * the node still connecting, the pending node and the node the UI
     * currently shows (rapid repeated taps update the UI first).
     */
    fun exclusionKeys(
        failedKeys: Set<String>,
        vararg currentKeys: String?,
    ): Set<String> {
        val out = failedKeys.filterTo(HashSet()) { it.isNotBlank() }
        for (key in currentKeys) {
            if (!key.isNullOrBlank()) out.add(key)
        }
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

internal enum class EngineSwitchPlan {
    /** Not connected: only the persisted engine selection changes. */
    SETTING_ONLY,

    /** Live tunnel on the other engine: stop it, start the new engine, probe, then Connected. */
    SWITCH_LIVE,
}

internal object EngineSwitchPolicy {
    /**
     * The engine toggle used to only rewrite the persisted setting, so a
     * running tunnel kept the old engine while the UI showed the new one.
     * A live (or in-flight) tunnel must be switched for real; anything
     * else is a selection change for the next connect.
     */
    fun decide(status: VpnStatus, activeProtocol: String?, target: VpnEngine): EngineSwitchPlan {
        val active = if (activeProtocol == "firefox") VpnEngine.FIREFOX else VpnEngine.XRAY
        return decideForEngine(status, active, target)
    }

    /**
     * Three-engine form. The active engine must be the real one: Xray and
     * mihomo nodes share protocol names, so protocol-based inference would
     * call an XRAY->MIHOMO switch "same engine" and silently keep the old
     * core running.
     */
    fun decideForEngine(status: VpnStatus, activeEngine: VpnEngine?, target: VpnEngine): EngineSwitchPlan {
        val live = status == VpnStatus.CONNECTED ||
            status == VpnStatus.CONNECTING ||
            status == VpnStatus.RECONNECTING
        if (!live) return EngineSwitchPlan.SETTING_ONLY
        return if (activeEngine == target) {
            EngineSwitchPlan.SETTING_ONLY
        } else {
            EngineSwitchPlan.SWITCH_LIVE
        }
    }
}
