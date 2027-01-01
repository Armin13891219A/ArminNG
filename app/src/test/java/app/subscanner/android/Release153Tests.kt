package app.subscanner.android

import app.subscanner.android.core.FeedProfilePrune
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Release153Tests {

    private val news = "news.example\nkey1"
    private val cfg = "cfg.example\nkey2"
    private val removed = "twitter.example\nkey3"

    @Test
    fun orphanKeysOnlyRemovedProfiles() {
        val orphans = FeedProfilePrune.orphanKeys(
            listOf(news, cfg, removed),
            setOf(news, cfg),
        )
        assertEquals(listOf(removed), orphans)
        assertTrue(
            FeedProfilePrune.orphanKeys(listOf(news, cfg), setOf(news, cfg))
                .isEmpty(),
        )
    }

    @Test
    fun orphanCacheFilesKeepsValidProfiles() {
        val keepNews = FeedProfilePrune.cacheFileName(news)
        val keepCfg = FeedProfilePrune.cacheFileName(cfg)
        val drop = FeedProfilePrune.cacheFileName(removed)
        val orphans = FeedProfilePrune.orphanCacheFiles(
            listOf(keepNews, keepCfg, drop, "other.txt"),
            setOf(news, cfg),
        )
        assertEquals(listOf(drop), orphans)
    }

    @Test
    fun selectedFallsBackToFirstProfile() {
        assertEquals(
            news,
            FeedProfilePrune.resolveSelected(removed, listOf(news, cfg)),
        )
        assertEquals(
            cfg,
            FeedProfilePrune.resolveSelected(cfg, listOf(news, cfg)),
        )
        assertEquals(
            news,
            FeedProfilePrune.resolveSelected(null, listOf(news, cfg)),
        )
        assertNull(FeedProfilePrune.resolveSelected(removed, emptyList()))
    }
}
