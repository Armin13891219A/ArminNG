package app.subscanner.android

import app.subscanner.android.core.FeedAvatarKey
import app.subscanner.android.core.FeedBookmark
import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedGallery
import app.subscanner.android.core.FeedGlobalSearch
import app.subscanner.android.core.FeedMessage
import app.subscanner.android.core.FeedRichText
import app.subscanner.android.core.ImportedTextSource
import app.subscanner.android.core.PASTED_SOURCE_ID
import app.subscanner.android.core.ScanSettings
import app.subscanner.android.core.SubAutoUpdateInterval
import app.subscanner.android.core.mergePastedSources
import app.subscanner.android.scan.AutoScanPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Release150Tests {

    // Samples shaped like real feed posts (census 2027-01-01: markdown
    // links, bare URLs, mentions, Persian hashtags).
    @Test
    fun `markdown link renders text with url target`() {
        val segs = FeedRichText.parse(
            "نصب:\n[🔽 نصب از طریق گوگل پلی](https://play.google.com/store/apps/details?id=com.thefeed.android)",
        )
        val link = segs.single { it.link != null }
        assertEquals("🔽 نصب از طریق گوگل پلی", link.text)
        assertEquals(
            "https://play.google.com/store/apps/details?id=com.thefeed.android",
            link.link,
        )
        assertEquals(
            "نصب:\n🔽 نصب از طریق گوگل پلی",
            FeedRichText.plainText(
                "نصب:\n[🔽 نصب از طریق گوگل پلی](https://play.google.com/store/apps/details?id=com.thefeed.android)",
            ),
        )
    }

    @Test
    fun `bare url mention hashtag www`() {
        val segs = FeedRichText.parse(
            "ببین https://t.me/networkti/613 و @networkti #دفید www.axios.com/x).",
        )
        val links = segs.filter { it.link != null }
        assertEquals(3, links.size)
        assertEquals("https://t.me/networkti/613", links[0].link)
        assertEquals("https://t.me/networkti", links[1].link)
        assertTrue(links[1].mention)
        // Trailing ")." is sentence punctuation, not part of the URL.
        assertEquals("https://www.axios.com/x", links[2].link)
        assertEquals("www.axios.com/x", links[2].text)
        val tag = segs.single { it.hashtag }
        assertEquals("#دفید", tag.text)
        assertNull(tag.link)
    }

    @Test
    fun `bold italic strike code and code block`() {
        val segs = FeedRichText.parse(
            "**مهم** و __کج__ و ~~حذف~~ و `vless://x` تمام",
        )
        assertTrue(segs.single { it.text == "مهم" }.bold)
        assertTrue(segs.single { it.text == "کج" }.italic)
        assertTrue(segs.single { it.text == "حذف" }.strike)
        assertTrue(segs.single { it.text == "vless://x" }.code)

        val block = FeedRichText.parse("قبل\n```\nline1\n**not bold**\n```\nبعد")
        val code = block.single { it.codeBlock }
        assertEquals("line1\n**not bold**", code.text)
        assertTrue(code.code)
    }

    @Test
    fun `nested bold inside link and email stays plain`() {
        val segs = FeedRichText.parse("[**دانلود**](https://example.com) ایمیل a@b.com")
        val link = segs.single { it.link != null }
        assertEquals("دانلود", link.text)
        assertTrue(link.bold)
        assertTrue(segs.none { it.mention })
    }

    @Test
    fun `plain persian text unchanged`() {
        val body = "هم‌میهنان عزیزم،\n\nمن به بروکسل آمده‌ام."
        assertEquals(body, FeedRichText.plainText(body))
        assertTrue(FeedRichText.parse(body).all { it.link == null })
    }

    @Test
    fun `avatar key normalization`() {
        assertEquals("iranintltv", FeedAvatarKey.of("@IranintlTV"))
        assertEquals("networkti", FeedAvatarKey.of("networkti"))
        assertEquals("foo", FeedAvatarKey.of("telegram:Foo"))
        assertEquals("officialrezapahlavi", FeedAvatarKey.of("OfficialRezaPahlavi"))
    }

    @Test
    fun `gallery matches downloaded images newest first`() {
        val msgs = listOf(
            FeedMessage(1, 100, "[IMAGE]100:1,1:100:10:aaaa1111\nold"),
            FeedMessage(2, 200, "[VIDEO]100:1,1:101:10:bbbb2222\nvid"),
            FeedMessage(3, 300, "[IMAGE]100:1,1:102:10:cccc3333\nnew"),
            FeedMessage(4, 400, "plain text"),
        )
        val files = listOf(
            "aaaa1111_media_aaaa1111",
            "bbbb2222_movie.mp4",
            "cccc3333_media_cccc3333",
            "dddd4444_unrelated",
        )
        assertEquals(
            listOf("cccc3333_media_cccc3333", "aaaa1111_media_aaaa1111"),
            FeedGallery.downloadedImages(msgs, files),
        )
    }

    private fun src(
        id: String,
        origin: String,
        configs: List<String>,
        customName: String = "",
    ) = ImportedTextSource(
        id = id,
        fileName = "$id.txt",
        filePath = "/data/$id.txt",
        configCount = configs.size,
        addedAt = "",
        cachedConfigs = configs,
        customName = customName,
        origin = origin,
    )

    @Test
    fun `paste sections merge into one without losing configs`() {
        val files = listOf(
            src("txt1", "txt", listOf("vless://a")),
            src("p1", "paste", listOf("vless://1", "vless://2")),
            src("p2", "paste", listOf("vless://2", "vless://3")),
            src("txt2", "txt", listOf("vless://b")),
        )
        val (merged, folded) = mergePastedSources(files)
        assertEquals(3, merged.size)
        assertEquals(2, folded.size)
        val pasted = merged.single { it.id == PASTED_SOURCE_ID }
        assertEquals(listOf("vless://1", "vless://2", "vless://3"), pasted.cachedConfigs)
        assertEquals(3, pasted.configCount)
        assertTrue(pasted.isPastedSection)
        // txt imports keep identity and relative order; pasted section
        // sits where the first paste section was.
        assertEquals(listOf("txt1", PASTED_SOURCE_ID, "txt2"), merged.map { it.id })
        // Idempotent: merging again changes nothing.
        val (again, foldedAgain) = mergePastedSources(merged)
        assertEquals(merged, again)
        assertTrue(foldedAgain.isEmpty())
    }

    @Test
    fun `single legacy paste section is renamed to stable id`() {
        val files = listOf(src("uuid-1", "paste", listOf("vless://1"), customName = "Mine"))
        val (merged, folded) = mergePastedSources(files)
        assertEquals(1, merged.size)
        assertEquals(PASTED_SOURCE_ID, merged.single().id)
        assertEquals("Mine", merged.single().customName)
        assertEquals(listOf("vless://1"), merged.single().cachedConfigs)
        assertEquals(1, folded.size)
    }

    @Test
    fun `no paste sections leaves list untouched`() {
        val files = listOf(src("txt1", "txt", listOf("vless://a")))
        val (merged, folded) = mergePastedSources(files)
        assertEquals(files, merged)
        assertTrue(folded.isEmpty())
    }

    // -- sub auto-update interval (1.5.0: default daily) ---------------

    @Test
    fun `sub auto-update defaults to daily`() {
        assertEquals(SubAutoUpdateInterval.DAILY, ScanSettings().subAutoUpdateInterval)
        assertEquals(24L * 60L * 60L * 1000L, SubAutoUpdateInterval.DAILY.intervalMs)
    }

    @Test
    fun `update interval gates refresh only, entry scan still runs`() {
        val last = 10_000_000_000L
        for (interval in listOf(
            SubAutoUpdateInterval.HOURLY, SubAutoUpdateInterval.EVERY_3H,
            SubAutoUpdateInterval.EVERY_6H, SubAutoUpdateInterval.EVERY_12H,
            SubAutoUpdateInterval.DAILY,
        )) {
            assertFalse(
                AutoScanPolicy.shouldUpdateSubscriptions(
                    nowMs = last + interval.intervalMs - 1L, interval = interval,
                    lastAutoUpdateAtMs = last,
                ),
            )
            // Even before the update interval elapses, entry scans existing configs.
            assertTrue(
                AutoScanPolicy.shouldScanOnEntry(
                    nowMs = last + interval.intervalMs - 1L,
                    lastEntryScanStartedAtMs = 0L, isRunning = false,
                ),
            )
            assertTrue(
                AutoScanPolicy.shouldUpdateSubscriptions(
                    nowMs = last + interval.intervalMs, interval = interval,
                    lastAutoUpdateAtMs = last,
                ),
            )
        }
    }

    @Test
    fun `never updated refreshes and every-entry always refreshes`() {
        assertTrue(
            AutoScanPolicy.shouldUpdateSubscriptions(
                nowMs = 1_000L, interval = SubAutoUpdateInterval.DAILY,
                lastAutoUpdateAtMs = 0L,
            ),
        )
        assertTrue(
            AutoScanPolicy.shouldUpdateSubscriptions(
                nowMs = 1_000L, interval = SubAutoUpdateInterval.EVERY_ENTRY,
                lastAutoUpdateAtMs = 999L,
            ),
        )
    }

    // -- global search (1.5.0) ------------------------------------------

    private fun ch(name: String, title: String) =
        FeedChannel(index = 0, name = name, displayName = title, blocks = 1, lastMsgId = 9L, contentHash = 0L)

    @Test
    fun `global search matches channels and messages grouped`() {
        val a = ch("@alpha", "Alpha News")
        val b = ch("@beta", "Beta")
        val hidden = ch("@secret", "Alpha Secret")
        val messages = mapOf(
            "@alpha" to listOf(
                FeedMessage(1L, 100L, "hello **world** today"),
                FeedMessage(2L, 300L, "another WORLD post"),
            ),
            "@beta" to listOf(FeedMessage(3L, 200L, "world from beta")),
            "@secret" to listOf(FeedMessage(4L, 400L, "world secret")),
        )
        val r = FeedGlobalSearch.search(
            channels = listOf(a, b, hidden), hidden = setOf("@secret"),
            messages = messages, bookmarks = emptyList(), query = "world",
        )
        assertEquals(emptyList<FeedChannel>(), r.channels)
        // newest first, hidden channel excluded, markdown markers stripped
        assertEquals(listOf(2L, 3L, 1L), r.messages.map { it.message.id })
        assertTrue(r.messages.last().snippet.contains("hello world today"))
        val byTitle = FeedGlobalSearch.search(
            channels = listOf(a, b, hidden), hidden = setOf("@secret"),
            messages = messages, bookmarks = emptyList(), query = "alpha",
        )
        assertEquals(listOf("@alpha"), byTitle.channels.map { it.name })
        val byUser = FeedGlobalSearch.search(
            channels = listOf(a, b), hidden = emptySet(),
            messages = messages, bookmarks = emptyList(), query = "@bet",
        )
        assertEquals(listOf("@beta"), byUser.channels.map { it.name })
    }

    @Test
    fun `global search includes bookmarks deduped and empty query`() {
        val a = ch("@alpha", "Alpha")
        val msg = FeedMessage(7L, 500L, "saved needle here")
        val bookmark = FeedBookmark("p1", "@alpha", "Alpha", msg, 1L)
        val orphan = FeedBookmark("p1", "@gone", "Gone", FeedMessage(8L, 600L, "needle orphan"), 2L)
        val r = FeedGlobalSearch.search(
            channels = listOf(a), hidden = emptySet(),
            messages = mapOf("@alpha" to listOf(msg)),
            bookmarks = listOf(bookmark, orphan), query = "needle",
        )
        assertEquals(listOf(8L, 7L), r.messages.map { it.message.id })
        assertTrue(r.messages.all { it.bookmarked })
        assertTrue(
            FeedGlobalSearch.search(
                listOf(a), emptySet(), emptyMap(), emptyList(), "  ",
            ).isEmpty,
        )
        assertTrue(
            FeedGlobalSearch.search(
                listOf(a), emptySet(), emptyMap(), emptyList(), "absent",
            ).isEmpty,
        )
    }

    @Test
    fun `snippet centers on match with ellipses`() {
        val body = "x".repeat(200) + " needle " + "y".repeat(200)
        val s = FeedGlobalSearch.snippet(body, "needle", radius = 10)
        assertTrue(s.startsWith("…") && s.endsWith("…") && s.contains("needle"))
        assertTrue(s.length < 60)
    }
}
