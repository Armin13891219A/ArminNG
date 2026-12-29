package app.subscanner.android

import app.subscanner.android.core.VpnEngine
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.firefox.FirefoxCoreManager
import app.subscanner.android.vpn.AutoBestWatchOutcome
import app.subscanner.android.vpn.AutoBestWatchPolicy
import app.subscanner.android.vpn.EngineSwitchPlan
import app.subscanner.android.vpn.EngineSwitchPolicy
import app.subscanner.android.vpn.FailoverExclusions
import app.subscanner.android.vpn.GenerationGuard
import app.subscanner.android.vpn.NextNodePolicy
import app.subscanner.android.vpn.SplitTunnelPolicy
import app.subscanner.android.vpn.TunnelHealthPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.3.0 audit fixes: lifecycle generation gating, failover exclusion,
 * allow-only split tunnel, Firefox tunnel-death detection, auto-best
 * watch identity, and the Firefox launch auto-ping gate.
 */
class VpnLifecyclePolicyTests {

    @Test
    fun generationSupersedesOlderOperations() {
        val guard = GenerationGuard()
        val connect = guard.next()
        assertTrue(guard.isCurrent(connect))
        // Disconnect during connect invalidates the connect generation,
        // so its late side effects (power-on/TUN/core/CONNECTED) are gated.
        val stop = guard.next()
        assertFalse(guard.isCurrent(connect))
        assertTrue(guard.isCurrent(stop))
        // A fresh connect after the stop supersedes the stop in turn.
        val reconnect = guard.next()
        assertFalse(guard.isCurrent(stop))
        assertTrue(guard.isCurrent(reconnect))
        assertEquals(reconnect, guard.current)
    }

    @Test
    fun generationInvalidateDropsInFlightOperation() {
        val guard = GenerationGuard()
        val gen = guard.next()
        guard.invalidate()
        assertFalse(guard.isCurrent(gen))
    }

    @Test
    fun failoverAlwaysExcludesCurrentNode() {
        // Even with an empty/cleared failed set, the node that just died
        // can never be re-picked as its own fallback.
        assertEquals(setOf("cur"), FailoverExclusions.forFailover(emptySet(), "cur"))
        assertEquals(
            setOf("a", "b", "cur"),
            FailoverExclusions.forFailover(setOf("a", "b"), "cur"),
        )
        // Blank keys never pollute the exclusion set.
        assertEquals(setOf("a"), FailoverExclusions.forFailover(setOf("a", ""), ""))
        assertEquals(setOf("a"), FailoverExclusions.forFailover(setOf("a"), null))
    }

    @Test
    fun nextNodeAllowedWhileConnecting() {
        // The bug: Next was dead during CONNECTING at both UI and manager.
        assertTrue(NextNodePolicy.canNext(VpnStatus.CONNECTING))
        assertTrue(NextNodePolicy.canNext(VpnStatus.RECONNECTING))
        assertTrue(NextNodePolicy.canNext(VpnStatus.CONNECTED))
        assertFalse(NextNodePolicy.canNext(VpnStatus.DISCONNECTED))
        assertFalse(NextNodePolicy.canNext(VpnStatus.ERROR))
    }

    @Test
    fun nextNodeExcludesConnectingAndShownNodes() {
        // Candidate must never be the connected, connecting, pending or
        // UI-shown node, nor anything already failed this cycle.
        assertEquals(
            setOf("failed", "active", "connecting", "pending", "shown"),
            NextNodePolicy.exclusionKeys(
                setOf("failed", ""),
                "active", "connecting", "pending", "shown",
            ),
        )
        // Null/blank current keys never pollute the set.
        assertEquals(
            setOf("connecting"),
            NextNodePolicy.exclusionKeys(emptySet(), null, "connecting", "", null),
        )
    }

    @Test
    fun allowOnlyAbortsWhenNoAppCouldBeAllowed() {
        assertTrue(SplitTunnelPolicy.shouldAbortAllowOnly(0))
        assertFalse(SplitTunnelPolicy.shouldAbortAllowOnly(1))
        assertFalse(SplitTunnelPolicy.shouldAbortAllowOnly(5))
    }

    @Test
    fun firefoxTunnelDeclaredDeadAfterRepeatedMisses() {
        assertFalse(TunnelHealthPolicy.isFirefoxTunnelDead(0))
        assertFalse(
            TunnelHealthPolicy.isFirefoxTunnelDead(
                TunnelHealthPolicy.FIREFOX_DEAD_THRESHOLD - 1,
            ),
        )
        assertTrue(
            TunnelHealthPolicy.isFirefoxTunnelDead(
                TunnelHealthPolicy.FIREFOX_DEAD_THRESHOLD,
            ),
        )
        assertTrue(TunnelHealthPolicy.isFirefoxTunnelDead(10))
    }

    @Test
    fun autoBestWatchRequiresSelectedNodeIdentity() {
        assertEquals(
            AutoBestWatchOutcome.DONE,
            AutoBestWatchPolicy.decide(VpnStatus.CONNECTED, "node-a", "node-a"),
        )
        // CONNECTED on a different config is not auto-best success.
        assertEquals(
            AutoBestWatchOutcome.FAILED,
            AutoBestWatchPolicy.decide(VpnStatus.CONNECTED, "node-b", "node-a"),
        )
        assertEquals(
            AutoBestWatchOutcome.FAILED,
            AutoBestWatchPolicy.decide(VpnStatus.CONNECTED, null, "node-a"),
        )
        assertEquals(
            AutoBestWatchOutcome.FAILED,
            AutoBestWatchPolicy.decide(VpnStatus.ERROR, "node-a", "node-a"),
        )
        // Disconnect is terminal, not a 45s wait.
        assertEquals(
            AutoBestWatchOutcome.DISCONNECTED,
            AutoBestWatchPolicy.decide(VpnStatus.DISCONNECTED, null, "node-a"),
        )
        assertEquals(
            AutoBestWatchOutcome.WAITING,
            AutoBestWatchPolicy.decide(VpnStatus.CONNECTING, "node-a", "node-a"),
        )
        assertEquals(
            AutoBestWatchOutcome.WAITING,
            AutoBestWatchPolicy.decide(VpnStatus.RECONNECTING, "node-a", "node-a"),
        )
    }

    @Test
    fun autoPingOnlyForFirefoxUsers() {
        // Never used Firefox: no engine, no session, core not running.
        assertFalse(
            FirefoxCoreManager.shouldAutoPing(
                engineIsFirefox = false,
                hasSessionOnDisk = false,
                coreAlreadyActive = false,
            ),
        )
        assertTrue(
            FirefoxCoreManager.shouldAutoPing(
                engineIsFirefox = true,
                hasSessionOnDisk = false,
                coreAlreadyActive = false,
            ),
        )
        assertTrue(
            FirefoxCoreManager.shouldAutoPing(
                engineIsFirefox = false,
                hasSessionOnDisk = true,
                coreAlreadyActive = false,
            ),
        )
        assertTrue(
            FirefoxCoreManager.shouldAutoPing(
                engineIsFirefox = false,
                hasSessionOnDisk = false,
                coreAlreadyActive = true,
            ),
        )
    }

    @Test
    fun engineSwitchWhileConnectedIsLive() {
        assertEquals(
            EngineSwitchPlan.SWITCH_LIVE,
            EngineSwitchPolicy.decide(VpnStatus.CONNECTED, "vless", VpnEngine.FIREFOX),
        )
        assertEquals(
            EngineSwitchPlan.SWITCH_LIVE,
            EngineSwitchPolicy.decide(VpnStatus.CONNECTED, "firefox", VpnEngine.XRAY),
        )
        assertEquals(
            EngineSwitchPlan.SWITCH_LIVE,
            EngineSwitchPolicy.decide(VpnStatus.CONNECTING, "trojan", VpnEngine.FIREFOX),
        )
        assertEquals(
            EngineSwitchPlan.SWITCH_LIVE,
            EngineSwitchPolicy.decide(VpnStatus.RECONNECTING, "firefox", VpnEngine.XRAY),
        )
    }

    @Test
    fun engineSwitchSettingOnlyWhenDisconnectedOrSameEngine() {
        assertEquals(
            EngineSwitchPlan.SETTING_ONLY,
            EngineSwitchPolicy.decide(VpnStatus.DISCONNECTED, null, VpnEngine.FIREFOX),
        )
        assertEquals(
            EngineSwitchPlan.SETTING_ONLY,
            EngineSwitchPolicy.decide(VpnStatus.ERROR, "vless", VpnEngine.FIREFOX),
        )
        assertEquals(
            EngineSwitchPlan.SETTING_ONLY,
            EngineSwitchPolicy.decide(VpnStatus.CONNECTED, "firefox", VpnEngine.FIREFOX),
        )
        assertEquals(
            EngineSwitchPlan.SETTING_ONLY,
            EngineSwitchPolicy.decide(VpnStatus.CONNECTED, "vless", VpnEngine.XRAY),
        )
    }
}
