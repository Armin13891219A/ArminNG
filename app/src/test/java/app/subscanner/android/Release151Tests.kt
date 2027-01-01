package app.subscanner.android

import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedTextParser
import app.subscanner.android.core.FeedWidgetFilter
import app.subscanner.android.core.TelegramWidgetSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Release151Tests {

    private fun ch(name: String) = FeedChannel(
        index = 1, name = name, displayName = "",
        blocks = 1, lastMsgId = 1L, contentHash = 0L,
    )

    @Test
    fun widgetSettingsSanitizeClamps() {
        val clean = TelegramWidgetSettings(
            source = "bogus", count = 99, theme = "neon",
            opacityPercent = 5, refreshMinutes = 7, tapTarget = "mars",
        ).sanitized()
        assertEquals("all", clean.source)
        assertEquals(6, clean.count)
        assertEquals("app", clean.theme)
        assertEquals(40, clean.opacityPercent)
        assertEquals(60, clean.refreshMinutes)
        assertEquals("telegram", clean.tapTarget)
    }

    @Test
    fun widgetFilterSources() {
        val channels = listOf(ch("@a"), ch("@b"), ch("@c"))
        val hidden = setOf("@c")
        val pinned = listOf("@b")
        assertEquals(
            listOf("@b", "@a"),
            FeedWidgetFilter.channels(
                channels, hidden, pinned, TelegramWidgetSettings(),
            ).map { it.name },
        )
        assertEquals(
            listOf("@b"),
            FeedWidgetFilter.channels(
                channels, hidden, pinned,
                TelegramWidgetSettings(source = "pinned"),
            ).map { it.name },
        )
        assertEquals(
            listOf("@a"),
            FeedWidgetFilter.channels(
                channels, hidden, pinned,
                TelegramWidgetSettings(source = "channel", channelName = "@a"),
            ).map { it.name },
        )
        // Unknown pinned/channel selection falls back to visible list.
        assertEquals(
            listOf("@a", "@b"),
            FeedWidgetFilter.channels(
                channels, hidden, emptyList(),
                TelegramWidgetSettings(source = "pinned"),
            ).map { it.name },
        )
    }

    @Test
    fun mediaRelayFlagsGateDownloadable() {
        val dns = FeedTextParser.parse("[IMAGE]12345:1,1:10000:35:abcd1234:pic.jpg\ncap")
        assertTrue(dns.mediaDownloadable)
        val githubOnly = FeedTextParser.parse("[IMAGE]12345:0,1:0:0:abcd1234:pic.jpg\ncap")
        // 1.5.1: GitHub relay implemented — this is the common news case.
        assertTrue(githubOnly.mediaDownloadable)
        assertTrue(githubOnly.mediaRelayGitHub)
        val noRelay = FeedTextParser.parse("[VIDEO]999:0,0:0:0:abcd1234:v.mp4\ncap")
        assertFalse(noRelay.mediaDownloadable)
    }
}

class Release151AlbumTests {
    @org.junit.Test
    fun albumMarkersAllParsedNoLeak() {
        val parsed = FeedTextParser.parse(
            "[IMAGE]1000:0,1:0:0:aaaa0001:a.jpg\n" +
                "[IMAGE]2000:0,1:0:0:aaaa0002:b.jpg\n" +
                "[VIDEO]3000:0,1:0:0:aaaa0003:c.mp4\n" +
                "caption here",
        )
        org.junit.Assert.assertEquals(2, parsed.albumMedia.size)
        org.junit.Assert.assertEquals("caption here", parsed.body)
        org.junit.Assert.assertTrue(parsed.albumMedia.all { it.mediaDownloadable })
    }
}
