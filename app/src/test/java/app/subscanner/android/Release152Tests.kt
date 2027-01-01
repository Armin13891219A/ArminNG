package app.subscanner.android

import app.subscanner.android.core.FeedChannel
import app.subscanner.android.core.FeedDownloadedContent
import app.subscanner.android.core.FeedTextDirection
import app.subscanner.android.core.FeedNotificationPolicy
import app.subscanner.android.core.ImportDetector
import app.subscanner.android.core.TelegramTranslate
import com.google.mlkit.nl.translate.TranslateLanguage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Release152Tests {

    @Test
    fun translateDirectionByScript() {
        assertTrue(TelegramTranslate.isPersianText("سلام دنیا، این یک خبر است"))
        assertFalse(TelegramTranslate.isPersianText("Breaking news from Tehran"))
        // Mixed post with a link: Persian body still wins.
        assertTrue(
            TelegramTranslate.isPersianText(
                "خبر فوری: اینترنت قطع شد https://example.com/news",
            ),
        )
        assertEquals(
            TranslateLanguage.PERSIAN to TranslateLanguage.ENGLISH,
            TelegramTranslate.directionFor("سلام"),
        )
        assertEquals(
            TranslateLanguage.ENGLISH to TranslateLanguage.PERSIAN,
            TelegramTranslate.directionFor("hello world"),
        )
    }

    @Test
    fun widgetHeadlineDirectionByScript() {
        assertTrue(FeedTextDirection.isRtl("خبر فوری از تهران"))
        assertFalse(FeedTextDirection.isRtl("Breaking: markets rally"))
        assertTrue(FeedTextDirection.isRtl("قیمت دلار ۱۰۰ هزار تومان شد"))
        assertFalse(FeedTextDirection.isRtl("VahidOnline"))
    }

    @Test
    fun downloadedContentSizeAndClear() {
        val root = Files.createTempDirectory("feed152").toFile()
        try {
            val media = File(root, "telegram_media").apply { mkdirs() }
            val avatars = File(root, "telegram_avatars").apply { mkdirs() }
            val cache = File(root, "telegram_feed").apply { mkdirs() }
            File(media, "a.mp4").writeBytes(ByteArray(1000))
            File(media, "b.jpg").writeBytes(ByteArray(500))
            File(avatars, "chan_1.img").writeBytes(ByteArray(200))
            File(cache, "cache_x.json").writeText("{}")
            val dirs = listOf(media, avatars, cache)
            assertEquals(1702L, FeedDownloadedContent.totalBytes(dirs))
            val freed = FeedDownloadedContent.clear(dirs)
            assertEquals(1702L, freed)
            assertEquals(0L, FeedDownloadedContent.totalBytes(dirs))
            // Missing dirs are fine.
            assertEquals(
                0L,
                FeedDownloadedContent.totalBytes(listOf(File(root, "nope"))),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mutedPinnedChannelDoesNotNotify() {
        fun ch(name: String, last: Long) = FeedChannel(
            index = 1, name = name, displayName = "",
            blocks = 1, lastMsgId = last, contentHash = 0L,
        )
        val previous = listOf(ch("@a", 10L), ch("@b", 10L))
        val current = listOf(ch("@a", 11L), ch("@b", 11L))
        val targets = FeedNotificationPolicy.channelsToNotify(
            previous = previous,
            current = current,
            pinned = listOf("@a", "@b"),
            seen = emptyMap(),
            notified = emptyMap(),
            telegramTabOpen = false,
            permissionGranted = true,
            muted = setOf("@a"),
        )
        assertEquals(listOf("@b"), targets.map { it.name })
    }

    @Test
    fun configLinksDetectedInPostText() {
        val post = """
            کانفیگ جدید 👇
            vless://12345678-1234-1234-1234-123456789abc@example.com:443?security=tls#node1
            trojan://secretpass@example.org:443#node2
            موفق باشید
        """.trimIndent()
        val lines = ImportDetector.detect(post).configLines
        assertEquals(2, lines.size)
        assertTrue(lines.any { it.startsWith("vless://") })
        assertTrue(lines.any { it.startsWith("trojan://") })
        // A plain news post has no config links (menu item hidden).
        assertTrue(
            ImportDetector.detect("خبر: قیمت دلار بالا رفت").configLines.isEmpty(),
        )
    }
}
