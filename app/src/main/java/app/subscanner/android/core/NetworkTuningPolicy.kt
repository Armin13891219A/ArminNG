package app.subscanner.android.core

/**
 * 1.2.7 Instagram-slowness fix: pure migration logic for the new
 * network defaults, kept separate so it is unit-testable.
 *
 * Diagnosis (Wi-Fi + Xray, true ~100 ms ping, Instagram barely loads):
 * QUIC allowed by default (UDP/443 relayed over TCP transports stalls)
 * compounded by MTU 1500 (fragmentation/blackhole on paths <1500).
 */
object NetworkTuningPolicy {
    const val DEFAULT_MTU = 1400
    const val LEGACY_MTU = 1500

    /**
     * One-time migration: force QUIC blocking ON once for existing
     * installs (same pattern as the 1.2.3 auto-failover migration).
     * After that the Settings toggle choice sticks.
     */
    fun migrateBlockQuic(alreadyMigrated: Boolean, saved: Boolean): Boolean =
        if (alreadyMigrated) saved else true

    /**
     * One-time migration: move MTU to 1400 only when it still sits at
     * the untouched legacy default 1500. Any other saved value is a
     * deliberate user choice and is kept; after migration the slider
     * choice sticks (including back to 1500).
     */
    fun migrateMtu(alreadyMigrated: Boolean, savedMtu: Int): Int =
        if (!alreadyMigrated && savedMtu == LEGACY_MTU) DEFAULT_MTU else savedMtu
}
