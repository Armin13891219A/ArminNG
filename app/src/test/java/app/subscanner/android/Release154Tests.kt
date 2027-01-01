package app.subscanner.android

import app.subscanner.android.core.BackupManager
import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedChannelSwipe
import app.subscanner.android.core.FeedNotificationPolicy
import app.subscanner.android.core.ScanSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Release154Tests {

    private fun ch(name: String, last: Long) = FeedChannel(
        index = 1, name = name, displayName = "",
        blocks = 1, lastMsgId = last, contentHash = 0L,
    )

    @Test
    fun notificationsOffByDefaultForAllChannels() {
        // Armin 1.5.4: every channel off unless the user enables it.
        val previous = listOf(ch("@a", 10L), ch("@b", 10L))
        val current = listOf(ch("@a", 99L), ch("@b", 99L))
        val none = FeedNotificationPolicy.channelsToNotify(
            previous, current, emptySet(), emptyMap(), emptyMap(),
            telegramTabOpen = false, permissionGranted = true,
        )
        assertTrue(none.isEmpty())
        val onlyA = FeedNotificationPolicy.channelsToNotify(
            previous, current, setOf("@a"), emptyMap(), emptyMap(),
            telegramTabOpen = false, permissionGranted = true,
        )
        assertEquals(listOf("@a"), onlyA.map { it.name })
    }

    @Test
    fun swipeDirectionLtrAndRtl() {
        // LTR: left = next, right = previous.
        assertEquals(2, FeedChannelSwipe.targetIndex(1, 5, -120f, 72f, rtl = false))
        assertEquals(0, FeedChannelSwipe.targetIndex(1, 5, 120f, 72f, rtl = false))
        // RTL mirrors: right = next, left = previous.
        assertEquals(2, FeedChannelSwipe.targetIndex(1, 5, 120f, 72f, rtl = true))
        assertEquals(0, FeedChannelSwipe.targetIndex(1, 5, -120f, 72f, rtl = true))
        // Below threshold and at edges: stay.
        assertEquals(-1, FeedChannelSwipe.targetIndex(1, 5, -40f, 72f, rtl = false))
        assertEquals(-1, FeedChannelSwipe.targetIndex(0, 5, 120f, 72f, rtl = false))
        assertEquals(-1, FeedChannelSwipe.targetIndex(4, 5, -120f, 72f, rtl = false))
        assertEquals(-1, FeedChannelSwipe.targetIndex(0, 1, -120f, 72f, rtl = false))
    }

    @Test
    fun telegramDataRoundTripsInEncryptedBackup() {
        val telegram = "{\"feed_notify_channels\":\"{\\\"p1\\\":[\\\"@a\\\"]}\"}"
        val payload = BackupManager.BackupPayload(
            linksText = "",
            privateSubs = emptyList(),
            pinnedNodes = emptyList(),
            settings = ScanSettings(),
            telegramJson = telegram,
        )
        val encrypted = BackupManager.exportEncrypted(
            payload, "StrongPass!42", 68, "1.5.4", iterations = 20_000,
        )
        assertTrue(encrypted.contains("\"formatVersion\": 3") ||
            encrypted.contains("\"formatVersion\":3"))
        val restored = BackupManager.importEncrypted(encrypted, "StrongPass!42")
        assertEquals(telegram, restored.telegramJson)
    }
}
