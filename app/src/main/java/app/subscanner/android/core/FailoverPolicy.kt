package app.subscanner.android.core

/**
 * Auto-failover (auto-switch config) decision logic, kept pure for tests.
 *
 * 1.2.3: OFF by default. When the setting is off the VPN must never switch
 * configs by itself — it stays on the config the user chose, whatever the
 * health check says. Only an explicit user action (picking a config, the
 * manual «next node» button) may change the exit IP then.
 */
object FailoverPolicy {
    /** Consecutive missed health checks before an auto-switch may happen. */
    const val FAIL_THRESHOLD = 2

    fun shouldAutoSwitch(autoFailoverEnabled: Boolean, consecutiveFails: Int): Boolean =
        autoFailoverEnabled && consecutiveFails >= FAIL_THRESHOLD
}
