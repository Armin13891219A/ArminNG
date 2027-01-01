package app.subscanner.android

import app.subscanner.android.core.FeedBookmark
import app.subscanner.android.core.FeedBookmarks
import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedMessage
import app.subscanner.android.core.FeedNotificationPolicy
import app.subscanner.android.core.FeedReplyTarget
import app.subscanner.android.core.FeedTextParser
import app.subscanner.android.core.FeedTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Release148Tests {

    private fun channel(name: String, lastMsgId: Long = 0L) = FeedChannel(
        index = 0, name = name, displayName = "", blocks = 1,
        lastMsgId = lastMsgId, contentHash = 0L,
    )

    private fun msg(id: Long, ts: Long) = FeedMessage(id, ts, "post $id")

    // -- combined timeline ---------------------------------------------

    @Test
    fun timelineMergesNewestFirstAndSkipsHidden() {
        val channels = listOf(channel("@a"), channel("@b"), channel("@hidden"))
        val messages = mapOf(
            "@a" to listOf(msg(1, 100), msg(3, 300)),
            "@b" to listOf(msg(2, 200), msg(4, 300)),
            "@hidden" to listOf(msg(9, 999)),
        )
        val timeline = FeedTimeline.merge(channels, messages, hidden = setOf("@hidden"))
        assertEquals(
            listOf("@b" to 4L, "@a" to 3L, "@b" to 2L, "@a" to 1L),
            timeline.map { it.channel.name to it.message.id },
        )
    }

    @Test
    fun timelineDedupesAndLimits() {
        val channels = listOf(channel("@a"), channel("@a"))
        val messages = mapOf("@a" to listOf(msg(1, 100), msg(2, 200), msg(3, 300)))
        val timeline = FeedTimeline.merge(channels, messages, limit = 2)
        assertEquals(listOf(3L, 2L), timeline.map { it.message.id })
        assertTrue(FeedTimeline.merge(channels, messages, limit = 0).isEmpty())
    }

    // -- bookmarks -------------------------------------------------------

    private fun bookmark(profile: String, channelName: String, id: Long, savedAt: Long) =
        FeedBookmark(profile, channelName, channelName, msg(id, id * 10), savedAt)

    @Test
    fun bookmarkToggleAddsFrontAndRemoves() {
        val first = bookmark("p1", "@a", 1, 100)
        val second = bookmark("p1", "@b", 2, 200)
        var list = FeedBookmarks.toggle(emptyList(), first)
        list = FeedBookmarks.toggle(list, second)
        assertEquals(listOf(second, first), list)
        assertTrue(FeedBookmarks.isBookmarked(list, "p1", "@a", 1))
        list = FeedBookmarks.toggle(list, first.copy(savedAtMs = 999))
        assertEquals(listOf(second), list)
        assertFalse(FeedBookmarks.isBookmarked(list, "p1", "@a", 1))
    }

    @Test
    fun bookmarksFilteredByProfileNewestFirst() {
        val list = listOf(
            bookmark("p1", "@a", 1, 100),
            bookmark("p2", "@a", 1, 300),
            bookmark("p1", "@b", 2, 200),
        )
        assertEquals(
            listOf(2L, 1L),
            FeedBookmarks.forProfile(list, "p1").map { it.message.id },
        )
    }

    // -- reply target ----------------------------------------------------

    @Test
    fun replyMarkerParsesTargetId() {
        val parsed = FeedTextParser.parse("[REPLY]:12345\nhello")
        assertEquals(12345L, parsed.replyToId)
        assertEquals("hello", parsed.body)
        assertEquals(null, FeedTextParser.parse("[REPLY]\nhello").replyToId)
    }

    @Test
    fun replyTargetIndexMatching() {
        val messages = listOf(msg(10, 100), msg(11, 200), msg(12, 300))
        assertEquals(1, FeedReplyTarget.indexOf(messages, 11L))
        assertEquals(-1, FeedReplyTarget.indexOf(messages, 99L))
        assertEquals(-1, FeedReplyTarget.indexOf(messages, null))
        assertEquals(-1, FeedReplyTarget.indexOf(messages, 0L))
    }

    // -- notification decision -------------------------------------------

    @Test
    fun notifiesOnlyPinnedAdvancedUnseen() {
        val previous = listOf(channel("@pin", 10), channel("@other", 10))
        val current = listOf(channel("@pin", 12), channel("@other", 12))
        val targets = FeedNotificationPolicy.channelsToNotify(
            previous = previous,
            current = current,
            pinned = listOf("@pin"),
            seen = mapOf("@pin" to 10L),
            notified = emptyMap(),
            telegramTabOpen = false,
            permissionGranted = true,
        )
        assertEquals(listOf("@pin"), targets.map { it.name })
    }

    @Test
    fun notificationSuppressedCases() {
        val previous = listOf(channel("@pin", 10))
        val current = listOf(channel("@pin", 12))
        fun decide(
            prev: List<FeedChannel> = previous,
            seen: Map<String, Long> = emptyMap(),
            notified: Map<String, Long> = emptyMap(),
            tabOpen: Boolean = false,
            permission: Boolean = true,
        ) = FeedNotificationPolicy.channelsToNotify(
            prev, current, listOf("@pin"), seen, notified, tabOpen, permission,
        )
        assertTrue(decide(prev = emptyList()).isEmpty()) // first snapshot
        assertTrue(decide(seen = mapOf("@pin" to 12L)).isEmpty()) // already seen
        assertTrue(decide(notified = mapOf("@pin" to 12L)).isEmpty()) // already notified
        assertTrue(decide(tabOpen = true).isEmpty())
        assertTrue(decide(permission = false).isEmpty())
        assertEquals(1, decide().size)
    }
}
