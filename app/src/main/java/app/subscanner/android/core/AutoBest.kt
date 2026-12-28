package app.subscanner.android.core

enum class AutoBestPhase {
    IDLE,
    WAITING_PERMISSION,
    SCANNING,
    CONNECTING,
    DONE,
    ERROR,
    CANCELLED,
}

data class AutoBestUiState(
    val phase: AutoBestPhase = AutoBestPhase.IDLE,
    val selectedCountryCode: String = "",
    val selectedPingMs: Int = 0,
    val errorMessage: String = "",
) {
    val isRunning: Boolean
        get() = phase == AutoBestPhase.WAITING_PERMISSION ||
            phase == AutoBestPhase.SCANNING ||
            phase == AutoBestPhase.CONNECTING
}

/**
 * Selection rule for "best config automatically".
 *
 * Ranking uses [VerifiedNode.rankMs] (best warm HTTPS TTFB sample), exactly
 * like the existing failover ranking; the UI still displays the honest
 * median [VerifiedNode.pingMs]. Unprobed nodes (ping <= 0) can never win,
 * so an untested config is never presented as a fake fastest node.
 */
object AutoBest {

    fun chooseFastest(
        scanned: List<VerifiedNode>,
        pinned: List<VerifiedNode>,
        excludeKeys: Set<String> = emptySet(),
    ): VerifiedNode? {
        return (scanned + pinned)
            .filter { it.pingMs > 0 && it.rankMs > 0 }
            .filter { it.details.protocol != "firefox" }
            .distinctBy { it.details.dedupKey() }
            .filter { it.details.dedupKey() !in excludeKeys }
            .sortedWith(
                compareBy<VerifiedNode> { it.rankMs }
                    .thenBy { it.pingMs }
                    .thenBy { it.countryCode }
                    .thenBy { it.exitIp },
            )
            .firstOrNull()
    }
}
