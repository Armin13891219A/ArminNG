package app.subscanner.android

import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedChannelFilter
import app.subscanner.android.core.FeedMediaKind
import app.subscanner.android.core.FeedTextParser
import app.subscanner.android.core.FeedTime
import app.subscanner.android.core.FeedUriParser
import app.subscanner.android.core.RelativeTime
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramFeedTests {

    // -- thefeed:// URI parsing ---------------------------------------

    @Test
    fun parsesFullFeedUri() {
        val profile = FeedUriParser.parse(
            "thefeed://t.example.com/my%20key?n=News%20Feed&sk=abcDEF-_" +
                "&d=c.example.com%2Cm.example.com&r=1.2.3.4%2C5.6.7.8%3A5353",
        )
        assertNotNull(profile)
        profile!!
        assertEquals("t.example.com", profile.domain)
        assertEquals("my key", profile.key)
        assertEquals("News Feed", profile.nickname)
        assertEquals("abcDEF-_", profile.serverKey)
        assertEquals(listOf("c.example.com", "m.example.com"), profile.extraDomains)
        // Bare resolver gets the default :53; explicit port is kept.
        assertEquals(listOf("1.2.3.4:53", "5.6.7.8:5353"), profile.resolvers)
        assertTrue(profile.imported)
    }

    @Test
    fun parsesMinimalFeedUri() {
        val profile = FeedUriParser.parse("thefeed://feed.example.org/secret")
        assertNotNull(profile)
        assertEquals("feed.example.org", profile!!.nickname)
        assertEquals("", profile.serverKey)
        assertTrue(profile.extraDomains.isEmpty())
        assertTrue(profile.resolvers.isEmpty())
    }

    @Test
    fun rejectsInvalidFeedUris() {
        assertNull(FeedUriParser.parse(""))
        assertNull(FeedUriParser.parse("https://t.example.com/key"))
        assertNull(FeedUriParser.parse("thefeed://t.example.com"))
        assertNull(FeedUriParser.parse("thefeed://t.example.com/"))
        assertNull(FeedUriParser.parse("thefeed:///key"))
        assertNull(FeedUriParser.parse("thefeed://localhost/key"))
        assertNull(FeedUriParser.parse("thefeed://bad domain.example.com/key"))
    }

    // -- media / reply marker parsing ---------------------------------

    @Test
    fun parsesImageMarkerWithCaption() {
        val parsed = FeedTextParser.parse(
            "[IMAGE]123456:1,0:42:7:deadbeef:photo.jpg\nسلام دنیا",
        )
        assertEquals(FeedMediaKind.IMAGE, parsed.media)
        assertEquals(123456L, parsed.mediaSizeBytes)
        assertEquals("photo.jpg", parsed.mediaFilename)
        assertEquals("سلام دنیا", parsed.body)
        assertNull(parsed.replyToId)
    }

    @Test
    fun parsesVideoMarkerWithoutFilename() {
        val parsed = FeedTextParser.parse("[VIDEO]999:0,1:0:0:0123abcd\n")
        assertEquals(FeedMediaKind.VIDEO, parsed.media)
        assertEquals(999L, parsed.mediaSizeBytes)
        assertEquals("", parsed.mediaFilename)
        assertEquals("", parsed.body)
    }

    @Test
    fun parsesReplyThenMedia() {
        val parsed = FeedTextParser.parse(
            "[REPLY]:777\n[FILE]2048:1,1:9:2:cafef00d:doc.pdf\nپیوست",
        )
        assertEquals(777L, parsed.replyToId)
        assertEquals(FeedMediaKind.FILE, parsed.media)
        assertEquals("doc.pdf", parsed.mediaFilename)
        assertEquals("پیوست", parsed.body)
    }

    @Test
    fun parsesBareReplyMarker() {
        val parsed = FeedTextParser.parse("[REPLY]\nمتن پاسخ")
        assertNull(parsed.replyToId)
        assertNull(parsed.media)
        assertEquals("متن پاسخ", parsed.body)
    }

    @Test
    fun pollMarkerKeepsQuestionText() {
        val parsed = FeedTextParser.parse("[POLL]بهترین گزینه؟")
        assertEquals(FeedMediaKind.POLL, parsed.media)
        assertEquals("بهترین گزینه؟", parsed.body)
    }

    @Test
    fun plainTextPassesThrough() {
        val parsed = FeedTextParser.parse("  خبر فوری\nخط دوم  ")
        assertNull(parsed.media)
        assertNull(parsed.replyToId)
        assertEquals("خبر فوری\nخط دوم", parsed.body)
    }

    @Test
    fun markerLikeTextMidMessageIsNotStripped() {
        val parsed = FeedTextParser.parse("دیدی [IMAGE] رو؟")
        assertNull(parsed.media)
        assertEquals("دیدی [IMAGE] رو؟", parsed.body)
    }

    // -- relative time -------------------------------------------------

    @Test
    fun relativeTimeBuckets() {
        val now = 1_800_000_000L
        assertEquals(RelativeTime.Now, FeedTime.relative(now - 30, now))
        assertEquals(RelativeTime.Now, FeedTime.relative(now + 120, now))
        assertEquals(RelativeTime.Minutes(5), FeedTime.relative(now - 5 * 60, now))
        assertEquals(RelativeTime.Hours(3), FeedTime.relative(now - 3 * 3600, now))
        assertEquals(RelativeTime.Days(2), FeedTime.relative(now - 2 * 86400, now))
        assertTrue(FeedTime.relative(now - 30L * 86400, now) is RelativeTime.Absolute)
        assertTrue(FeedTime.relative(now + 3600, now) is RelativeTime.Absolute)
        assertTrue(FeedTime.relative(0, now) is RelativeTime.Absolute)
    }

    @Test
    fun sameDayRespectsTimeZone() {
        val utc = TimeZone.getTimeZone("UTC")
        // 2027-01-01T23:30Z and 2027-01-02T00:30Z: different UTC days,
        // same day in Tehran (+03:30 -> 03:00 and 04:00 local).
        val a = 1_798_846_200L // 2027-01-01T23:30:00Z
        val b = a + 3600L
        assertFalse(FeedTime.sameDay(a, b, utc))
        assertTrue(FeedTime.sameDay(a, b, TimeZone.getTimeZone("Asia/Tehran")))
        assertTrue(FeedTime.sameDay(a, a + 60, utc))
    }

    // -- hidden channels ----------------------------------------------

    @Test
    fun hiddenChannelsAreFilteredOut() {
        fun ch(name: String) = FeedChannel(
            index = 1, name = name, displayName = "",
            blocks = 1, lastMsgId = 1L, contentHash = 0L,
        )
        val channels = listOf(ch("@a"), ch("@b"), ch("@c"))
        assertEquals(channels, FeedChannelFilter.visible(channels, emptySet()))
        assertEquals(
            listOf(ch("@a"), ch("@c")),
            FeedChannelFilter.visible(channels, setOf("@b")),
        )
        assertEquals(
            emptyList<FeedChannel>(),
            FeedChannelFilter.visible(channels, setOf("@a", "@b", "@c")),
        )
        // Hiding a name that is not in the list changes nothing.
        assertEquals(channels, FeedChannelFilter.visible(channels, setOf("@zzz")))
    }

    @Test
    fun mediaMarkerKeepsDnsDownloadCoordinates() {
        val parsed = FeedTextParser.parse(
            "[IMAGE]39147:1,1:10000:35:1a56091a:photo.jpg\nکپشن",
        )
        assertEquals(39147L, parsed.mediaSizeBytes)
        assertEquals("photo.jpg", parsed.mediaFilename)
        assertEquals(10000, parsed.mediaDnsChannel)
        assertEquals(35, parsed.mediaDnsBlocks)
        assertEquals(0x1a56091aL, parsed.mediaCrc32)
        assertTrue(parsed.mediaRelayDns)
        assertTrue(parsed.mediaDownloadable)
        assertEquals("کپشن", parsed.body)
        // DNS relay off but GitHub relay on -> downloadable (1.5.1).
        val noDns = FeedTextParser.parse("[FILE]100:0,1:10000:3:abcd:x.pdf")
        assertTrue(noDns.mediaDownloadable)
        assertTrue(noDns.mediaRelayGitHub)
    }
}
