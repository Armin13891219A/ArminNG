package app.subscanner.android

import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedChannelFilter
import app.subscanner.android.core.FeedMessage
import app.subscanner.android.core.FeedPostSearch
import app.subscanner.android.core.SubAutoUpdateInterval
import app.subscanner.android.scan.AutoScanPolicy
import app.subscanner.android.scan.ScanFetchFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Release147Tests {

    // -- every-entry auto-scan (1.4.8 policy, now an option) ------------

    @Test
    fun autoScanOnFirstEntry() {
        assertTrue(
            AutoScanPolicy.shouldAutoScan(
                nowMs = 1_000_000L, interval = SubAutoUpdateInterval.EVERY_ENTRY,
                lastAutoUpdateAtMs = 0L, lastEntryScanStartedAtMs = 0L, isRunning = false,
            ),
        )
    }

    @Test
    fun autoScanSkippedWhileRunning() {
        assertFalse(
            AutoScanPolicy.shouldAutoScan(
                nowMs = 1_000_000L, interval = SubAutoUpdateInterval.EVERY_ENTRY,
                lastAutoUpdateAtMs = 0L, lastEntryScanStartedAtMs = 0L, isRunning = true,
            ),
        )
        assertFalse(
            AutoScanPolicy.shouldAutoScan(
                nowMs = 10_000_000L, interval = SubAutoUpdateInterval.DAILY,
                lastAutoUpdateAtMs = 1L, lastEntryScanStartedAtMs = 1L, isRunning = true,
            ),
        )
    }

    @Test
    fun autoScanDebouncesOnlyRapidReentry() {
        val started = 1_000_000L
        assertFalse(
            AutoScanPolicy.shouldAutoScan(
                nowMs = started + AutoScanPolicy.ENTRY_DEBOUNCE_MS - 1L,
                interval = SubAutoUpdateInterval.EVERY_ENTRY,
                lastAutoUpdateAtMs = started,
                lastEntryScanStartedAtMs = started,
                isRunning = false,
            ),
        )
        // Exactly at the debounce boundary a genuine re-entry scans again,
        // and any later entry always does (no 30-minute staleness window).
        assertTrue(
            AutoScanPolicy.shouldAutoScan(
                nowMs = started + AutoScanPolicy.ENTRY_DEBOUNCE_MS,
                interval = SubAutoUpdateInterval.EVERY_ENTRY,
                lastAutoUpdateAtMs = started,
                lastEntryScanStartedAtMs = started,
                isRunning = false,
            ),
        )
        assertTrue(
            AutoScanPolicy.shouldAutoScan(
                nowMs = started + 5L * 60L * 1000L,
                interval = SubAutoUpdateInterval.EVERY_ENTRY,
                lastAutoUpdateAtMs = started,
                lastEntryScanStartedAtMs = started,
                isRunning = false,
            ),
        )
    }

    // -- cached-config fallback selection ------------------------------

    @Test
    fun fallbackOnlyForOwnersWithZeroFetchedAndSomeCached() {
        val owners = ScanFetchFallback.ownersNeedingFallback(
            ownerIds = listOf("a", "b", "c", "d"),
            fetchedCountByOwner = mapOf("a" to 0, "b" to 5, "c" to 0),
            cachedCountByOwner = mapOf("a" to 10, "b" to 10, "c" to 0, "d" to 3),
        )
        // a: fetched nothing, has cache. d: absent from fetched map = zero.
        assertEquals(setOf("a", "d"), owners)
    }

    @Test
    fun fallbackEmptyWhenEverythingFetched() {
        val owners = ScanFetchFallback.ownersNeedingFallback(
            ownerIds = listOf("a"),
            fetchedCountByOwner = mapOf("a" to 1),
            cachedCountByOwner = mapOf("a" to 10),
        )
        assertTrue(owners.isEmpty())
    }

    // -- pin ordering ---------------------------------------------------

    private fun channel(name: String) = FeedChannel(
        index = 0, name = name, displayName = "", blocks = 1, lastMsgId = 0L, contentHash = 0L,
    )

    @Test
    fun pinnedChannelsComeFirstInPinOrder() {
        val channels = listOf(channel("@a"), channel("@b"), channel("@c"), channel("@d"))
        val visible = FeedChannelFilter.visible(channels, hidden = emptySet(), pinned = listOf("@c", "@a"))
        assertEquals(listOf("@c", "@a", "@b", "@d"), visible.map { it.name })
    }

    @Test
    fun hiddenPinnedChannelStaysHiddenAndUnknownPinIgnored() {
        val channels = listOf(channel("@a"), channel("@b"))
        val visible = FeedChannelFilter.visible(
            channels,
            hidden = setOf("@a"),
            pinned = listOf("@a", "@gone", "@b"),
        )
        assertEquals(listOf("@b"), visible.map { it.name })
    }

    @Test
    fun noPinsKeepsServerOrderMinusHidden() {
        val channels = listOf(channel("@a"), channel("@b"), channel("@c"))
        val visible = FeedChannelFilter.visible(channels, hidden = setOf("@b"))
        assertEquals(listOf("@a", "@c"), visible.map { it.name })
    }

    // -- in-channel post search -----------------------------------------

    @Test
    fun postSearchMatchesBodyCaseInsensitively() {
        val messages = listOf(
            FeedMessage(1L, 0L, "Hello World"),
            FeedMessage(2L, 0L, "nothing here"),
            FeedMessage(3L, 0L, "say hello again"),
        )
        assertEquals(listOf(1L, 3L), FeedPostSearch.filter(messages, "HELLO").map { it.id })
        assertEquals(3, FeedPostSearch.filter(messages, "  ").size)
        assertTrue(FeedPostSearch.filter(messages, "absent").isEmpty())
    }
}
