package app.subscanner.android.core

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.subscanner.android.EXTRA_OPEN_TELEGRAM
import app.subscanner.android.MainActivity
import app.subscanner.android.R
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Telegram tab data layer: public Telegram channel posts fetched over
 * plain DNS by the bundled feed daemon (`libfeedcore.so`, a trimmed
 * thefeed client — MIT; see tools/feedcore). No Telegram login, no
 * messenger, no X: the daemon only reads public channels from a
 * thefeed server outside the censored network, which is exactly what
 * still works when the international internet is cut but DNS answers.
 *
 * The daemon is a child process from nativeLibraryDir (same pattern as
 * libmihomo.so / libarmancore.so: legacy packaging extracts it with the
 * exec bit, and the app UID is already excluded from our own TUN, so
 * its DNS queries never loop into the VPN). It speaks JSON-lines on
 * stdin/stdout; see [FeedDaemon] for the contract.
 *
 * Everything user-visible is cached on disk per profile so the tab
 * opens instantly (and offline) and refreshes in the background.
 */

// ---------------------------------------------------------------------
// Models
// ---------------------------------------------------------------------

data class FeedProfile(
    val nickname: String,
    val domain: String,
    val key: String,
    val serverKey: String = "",
    val extraDomains: List<String> = emptyList(),
    /** Resolvers carried by an imported thefeed:// URI (empty = shared bank). */
    val resolvers: List<String> = emptyList(),
    /** True for profiles the user imported; false for daemon defaults. */
    val imported: Boolean = false,
) {
    /** Stable identity across restarts (domain+key define a server). */
    val id: String get() = "$domain\n$key"

    fun toJson(): JSONObject = JSONObject().apply {
        put("nickname", nickname)
        put("domain", domain)
        put("key", key)
        put("serverKey", serverKey)
        put("extraDomains", JSONArray(extraDomains))
        put("resolvers", JSONArray(resolvers))
        put("imported", imported)
    }

    companion object {
        fun fromJson(o: JSONObject): FeedProfile? {
            val domain = o.optString("domain").trim()
            val key = o.optString("key")
            if (domain.isEmpty() || key.isEmpty()) return null
            return FeedProfile(
                nickname = o.optString("nickname").ifBlank { domain },
                domain = domain,
                key = key,
                serverKey = o.optString("serverKey"),
                extraDomains = o.optJSONArray("extraDomains").toStringList(),
                resolvers = o.optJSONArray("resolvers").toStringList(),
                imported = o.optBoolean("imported", false),
            )
        }
    }
}

data class FeedChannel(
    val index: Int,
    val name: String,
    val displayName: String,
    val blocks: Int,
    val lastMsgId: Long,
    val contentHash: Long,
) {
    val title: String get() = displayName.ifBlank { name.removePrefix("@") }

    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        put("name", name)
        put("displayName", displayName)
        put("blocks", blocks)
        put("lastMsgId", lastMsgId)
        put("contentHash", contentHash)
    }

    companion object {
        fun fromJson(o: JSONObject): FeedChannel = FeedChannel(
            index = o.optInt("index", -1),
            name = o.optString("name"),
            displayName = o.optString("displayName"),
            blocks = o.optInt("blocks", 0),
            lastMsgId = o.optLong("lastMsgId", 0L),
            contentHash = o.optLong("contentHash", 0L),
        )
    }
}

data class FeedMessage(
    val id: Long,
    val timestampSec: Long,
    val text: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("timestamp", timestampSec)
        put("text", text)
    }

    companion object {
        fun fromJson(o: JSONObject): FeedMessage = FeedMessage(
            id = o.optLong("id", 0L),
            timestampSec = o.optLong("timestamp", 0L),
            text = o.optString("text"),
        )
    }
}

data class FeedResolverStat(
    val addr: String,
    val score: Double,
    val success: Long,
    val failure: Long,
    val avgMs: Double,
)

data class FeedStats(
    val responses: Long = 0,
    val errors: Long = 0,
    val resolvers: List<FeedResolverStat> = emptyList(),
) {
    /** Resolvers that have answered at least once and mostly succeed. */
    val healthyCount: Int
        get() = resolvers.count { it.success > 0 && it.success >= it.failure }
}

/** Honest, user-mappable failure kinds for the Telegram tab. */
sealed class FeedError {
    /** libfeedcore.so is not in this build (or not executable). */
    data object DaemonMissing : FeedError()

    /** Daemon process died / pipe broke; [detail] is its own last words. */
    data class DaemonDied(val detail: String) : FeedError()

    /** No answer within the budget — DNS path is very slow or cut. */
    data object Timeout : FeedError()

    /** Daemon answered with an error (DNS unreachable, bad config, …). */
    data class Remote(val detail: String) : FeedError()
}

data class TelegramFeedState(
    /** First load (no cache yet): show skeleton. */
    val loading: Boolean = false,
    /** Background refresh over existing content. */
    val refreshing: Boolean = false,
    val error: FeedError? = null,
    val profiles: List<FeedProfile> = emptyList(),
    val selectedProfileId: String? = null,
    val channels: List<FeedChannel> = emptyList(),
    /** Channel names the user hid for the selected profile. */
    val hiddenChannels: Set<String> = emptySet(),
    /** Channel names the user pinned for the selected profile, pin order. */
    val pinnedChannels: List<String> = emptyList(),
    /** channel name -> cached messages, oldest first. */
    val messages: Map<String, List<FeedMessage>> = emptyMap(),
    /** channel name -> highest message id the user has seen. */
    val seen: Map<String, Long> = emptyMap(),
    /** Bookmarked posts for the selected profile, newest bookmark first. */
    val bookmarks: List<FeedBookmark> = emptyList(),
    /** channel name currently fetching its posts. */
    val channelLoading: String? = null,
    val channelError: FeedError? = null,
    val stats: FeedStats? = null,
    val daemonVersion: String = "",
    val lastRefreshAtMs: Long = 0L,
    /** Transport carrying the feed: "direct" | "system" | "doh" | "". */
    val transport: String = "",
    /** FeedAvatarKey -> cached avatar file path. */
    val avatars: Map<String, String> = emptyMap(),
    /** Post text size in sp (display setting). */
    val postFontSizeSp: Float = 13.5f,
    /** Post bubble style: "card" | "flat" | "accent". */
    val bubbleStyle: String = "card",
    /** Home-screen widget settings (persisted). */
    val widgetSettings: TelegramWidgetSettings = TelegramWidgetSettings(),
    /** Auto-download small photos (Armin: default OFF, 1.5.1). */
    val autoDownloadPhotos: Boolean = false,
    /** Auto-download cap in KB when enabled. */
    val autoDownloadMaxKb: Int = 500,
    /** Offline translation enabled (opt-in, default OFF — 1.5.2). */
    val translateEnabled: Boolean = false,
    /** "off" | "downloading" | "ready" | "error" (language packs). */
    val translatePackState: String = "off",
    /** Bytes of downloaded media + avatars + feed cache on disk. */
    val downloadedBytes: Long = 0L,
    /** Pure-black AMOLED theme for the Telegram tab only (1.5.2). */
    val amoledBlack: Boolean = false,
    /** Channels the user opted IN to new-post notifications for
     *  (selected profile). Default: none — opt-in model (1.5.4). */
    val notifyChannels: Set<String> = emptySet(),
    /** Data saver: caps auto-download, skips avatar refresh (1.5.4). */
    val dataSaver: Boolean = false,
    /** Downloaded-content breakdown for settings (1.5.4). */
    val downloadedMediaBytes: Long = 0L,
    val downloadedAvatarBytes: Long = 0L,
    val downloadedCacheBytes: Long = 0L,
) {
    val selectedProfile: FeedProfile?
        get() = profiles.firstOrNull { it.id == selectedProfileId } ?: profiles.firstOrNull()

    fun isUnread(channel: FeedChannel): Boolean =
        channel.lastMsgId > (seen[channel.name] ?: 0L) && channel.lastMsgId > 0L

    fun previewOf(channel: FeedChannel): FeedMessage? =
        messages[channel.name]?.maxByOrNull { it.id }

    val visibleChannels: List<FeedChannel>
        get() = FeedChannelFilter.visible(channels, hiddenChannels, pinnedChannels)

    val hiddenChannelList: List<FeedChannel>
        get() = channels.filter { it.name in hiddenChannels }
}

/** Pure hide/pin ordering, unit-tested. */
object FeedChannelFilter {
    /**
     * Visible channels with pinned ones first (in pin order, hidden or
     * unknown pins dropped), then the rest in server order.
     */
    fun visible(
        channels: List<FeedChannel>,
        hidden: Set<String>,
        pinned: List<String> = emptyList(),
    ): List<FeedChannel> {
        val shown = if (hidden.isEmpty()) channels else channels.filterNot { it.name in hidden }
        if (pinned.isEmpty()) return shown
        val byName = shown.associateBy { it.name }
        val pinnedShown = pinned.mapNotNull { byName[it] }
        val pinnedNames = pinnedShown.mapTo(HashSet()) { it.name }
        return pinnedShown + shown.filterNot { it.name in pinnedNames }
    }
}

/** Pure reply-target matching, unit-tested. */
object FeedReplyTarget {
    /** Index of the replied-to message in [messages], or -1. */
    fun indexOf(messages: List<FeedMessage>, replyToId: Long?): Int {
        if (replyToId == null || replyToId <= 0L) return -1
        return messages.indexOfFirst { it.id == replyToId }
    }
}

/** Pure in-channel post search, unit-tested. */
object FeedPostSearch {
    /** Posts whose visible body contains [query] (case-insensitive). */
    fun filter(messages: List<FeedMessage>, query: String): List<FeedMessage> {
        val q = query.trim()
        if (q.isEmpty()) return messages
        return messages.filter { FeedTextParser.parse(it.text).body.contains(q, ignoreCase = true) }
    }
}

/** One message hit in global search, with a ready-to-show snippet. */
data class FeedSearchMessageHit(
    val channel: FeedChannel,
    val message: FeedMessage,
    val snippet: String,
    val bookmarked: Boolean,
)

/** Grouped global-search results: channels first, then messages. */
data class FeedSearchResults(
    val channels: List<FeedChannel> = emptyList(),
    val messages: List<FeedSearchMessageHit> = emptyList(),
) {
    val isEmpty: Boolean get() = channels.isEmpty() && messages.isEmpty()
}

/**
 * Pure Telegram-style global search, unit-tested. Matches channel
 * titles/@usernames and message text across visible channels'
 * cached/prefetched posts plus bookmarks (deduplicated). Message
 * hits are newest first. Hidden channels never contribute cached
 * posts; a bookmarked post still surfaces (it is the user's own
 * saved copy) with its channel resolved when known.
 */
object FeedGlobalSearch {
    fun search(
        channels: List<FeedChannel>,
        hidden: Set<String>,
        messages: Map<String, List<FeedMessage>>,
        bookmarks: List<FeedBookmark>,
        query: String,
        messageLimit: Int = 100,
    ): FeedSearchResults {
        val q = query.trim().removePrefix("@")
        if (q.isEmpty()) return FeedSearchResults()
        val visible = channels.filterNot { it.name in hidden }
        val channelHits = visible.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.name.removePrefix("@").contains(q, ignoreCase = true)
        }
        val bookmarkKeys = bookmarks.mapTo(HashSet()) { it.channelName to it.message.id }
        val seen = HashSet<Pair<String, Long>>()
        val hits = ArrayList<FeedSearchMessageHit>()
        fun consider(channel: FeedChannel, message: FeedMessage) {
            if (!seen.add(channel.name to message.id)) return
            val body = FeedRichText.plainText(FeedTextParser.parse(message.text).body)
            if (!body.contains(q, ignoreCase = true)) return
            hits += FeedSearchMessageHit(
                channel = channel,
                message = message,
                snippet = snippet(body, q),
                bookmarked = (channel.name to message.id) in bookmarkKeys,
            )
        }
        for (channel in visible) {
            for (message in messages[channel.name].orEmpty()) consider(channel, message)
        }
        val byName = channels.associateBy { it.name }
        for (bookmark in bookmarks) {
            val channel = byName[bookmark.channelName] ?: FeedChannel(
                index = -1,
                name = bookmark.channelName,
                displayName = bookmark.channelTitle,
                blocks = 0,
                lastMsgId = bookmark.message.id,
                contentHash = 0L,
            )
            consider(channel, bookmark.message)
        }
        val sorted = hits.sortedWith(
            compareByDescending<FeedSearchMessageHit> { it.message.timestampSec }
                .thenByDescending { it.message.id }
                .thenBy { it.channel.name },
        ).take(messageLimit.coerceAtLeast(0))
        return FeedSearchResults(channels = channelHits, messages = sorted)
    }

    /** One-line excerpt around the first match, ellipsized. */
    fun snippet(body: String, query: String, radius: Int = 60): String {
        val flat = body.replace(Regex("\\s+"), " ").trim()
        val idx = flat.indexOf(query.trim().removePrefix("@"), ignoreCase = true)
        if (idx < 0) return flat.take(radius * 2)
        val start = (idx - radius).coerceAtLeast(0)
        val end = (idx + query.trim().length + radius).coerceAtMost(flat.length)
        return buildString {
            if (start > 0) append("…")
            append(flat.substring(start, end).trim())
            if (end < flat.length) append("…")
        }
    }
}

/** One post in the combined timeline, with its source channel. */
data class FeedTimelinePost(
    val channel: FeedChannel,
    val message: FeedMessage,
)

/** Pure combined-timeline merge, unit-tested. */
object FeedTimeline {
    /**
     * Latest cached/prefetched posts across visible channels, newest
     * first. Hidden channels are excluded; duplicate channel/message
     * pairs collapse to one row.
     */
    fun merge(
        channels: List<FeedChannel>,
        messages: Map<String, List<FeedMessage>>,
        hidden: Set<String> = emptySet(),
        limit: Int = 200,
    ): List<FeedTimelinePost> {
        if (limit <= 0) return emptyList()
        val seenKeys = HashSet<Pair<String, Long>>()
        return channels
            .filterNot { it.name in hidden }
            .flatMap { channel ->
                messages[channel.name].orEmpty().map { FeedTimelinePost(channel, it) }
            }
            .filter { seenKeys.add(it.channel.name to it.message.id) }
            .sortedWith(
                compareByDescending<FeedTimelinePost> { it.message.timestampSec }
                    .thenByDescending { it.message.id }
                    .thenBy { it.channel.name },
            )
            .take(limit)
    }
}

/** A persisted bookmarked post (full text kept so it survives cache churn). */
data class FeedBookmark(
    val profileId: String,
    val channelName: String,
    val channelTitle: String,
    val message: FeedMessage,
    val savedAtMs: Long,
) {
    val key: String get() = "$profileId\n$channelName\n${message.id}"

    fun toJson(): JSONObject = JSONObject().apply {
        put("profileId", profileId)
        put("channelName", channelName)
        put("channelTitle", channelTitle)
        put("message", message.toJson())
        put("savedAtMs", savedAtMs)
    }

    companion object {
        fun fromJson(o: JSONObject): FeedBookmark? {
            val profileId = o.optString("profileId")
            val channelName = o.optString("channelName")
            val message = o.optJSONObject("message")?.let { FeedMessage.fromJson(it) }
            if (profileId.isBlank() || channelName.isBlank() || message == null) return null
            return FeedBookmark(
                profileId = profileId,
                channelName = channelName,
                channelTitle = o.optString("channelTitle"),
                message = message,
                savedAtMs = o.optLong("savedAtMs", 0L),
            )
        }
    }
}

/** Pure bookmark list operations, unit-tested. */
/**
 * 1.5.3: the extra upstream feed collections (Twitter / messenger /
 * telegram proxy) were removed, leaving only the first two default
 * profiles. Pure helpers for pruning per-profile data that belonged
 * to profiles which no longer exist; kept/imported profiles are
 * untouched. Unit-tested.
 */
object FeedProfilePrune {
    /** Keys of a per-profile JSON root that must be dropped. */
    fun orphanKeys(keys: Collection<String>, validIds: Set<String>): List<String> =
        keys.filterNot { it in validIds }

    /** Cache file name for a profile id (matches repository naming). */
    fun cacheFileName(profileId: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(profileId.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        return "cache_$hex.json"
    }

    /** Cache files in the feed dir that belong to removed profiles. */
    fun orphanCacheFiles(fileNames: Collection<String>, validIds: Set<String>): List<String> {
        val keep = validIds.map { cacheFileName(it) }.toSet()
        return fileNames.filter { it.startsWith("cache_") && it.endsWith(".json") && it !in keep }
    }

    /** Selected profile after removal: keep if valid, else first. */
    fun resolveSelected(saved: String?, validIds: List<String>): String? =
        saved?.takeIf { it in validIds } ?: validIds.firstOrNull()
}

object FeedBookmarks {
    fun isBookmarked(
        bookmarks: List<FeedBookmark>,
        profileId: String,
        channelName: String,
        messageId: Long,
    ): Boolean = bookmarks.any {
        it.profileId == profileId && it.channelName == channelName &&
            it.message.id == messageId
    }

    /** Adds [bookmark] at the front, or removes the matching one. */
    fun toggle(bookmarks: List<FeedBookmark>, bookmark: FeedBookmark): List<FeedBookmark> =
        if (bookmarks.any { it.key == bookmark.key }) {
            bookmarks.filterNot { it.key == bookmark.key }
        } else {
            listOf(bookmark) + bookmarks.filterNot { it.key == bookmark.key }
        }

    fun forProfile(bookmarks: List<FeedBookmark>, profileId: String): List<FeedBookmark> =
        bookmarks.filter { it.profileId == profileId }
            .sortedByDescending { it.savedAtMs }
}

/** Pure new-post notification decision, unit-tested. */
object FeedNotificationPolicy {
    /**
     * Opt-in model (1.5.4, Armin: «نوتیف همه چنل ها پیش فرض بسته
     * باشه به جز چیز هایی که کاربر انتخاب میکنه»): ONLY channels
     * the user explicitly enabled notify, and only when their latest
     * message advanced beyond the previous snapshot and what the
     * user has seen / already been notified about. Pins no longer
     * imply notifications. First snapshot never notifies; nothing
     * notifies while the Telegram tab is open or permission missing.
     */
    fun channelsToNotify(
        previous: List<FeedChannel>,
        current: List<FeedChannel>,
        enabled: Set<String>,
        seen: Map<String, Long>,
        notified: Map<String, Long>,
        telegramTabOpen: Boolean,
        permissionGranted: Boolean,
    ): List<FeedChannel> {
        if (previous.isEmpty() || enabled.isEmpty()) return emptyList()
        if (telegramTabOpen || !permissionGranted) return emptyList()
        val previousByName = previous.associateBy { it.name }
        return current.filter { channel ->
            if (channel.name !in enabled || channel.lastMsgId <= 0L) {
                false
            } else {
                val before = previousByName[channel.name]?.lastMsgId ?: 0L
                channel.lastMsgId > before &&
                    channel.lastMsgId > (seen[channel.name] ?: 0L) &&
                    channel.lastMsgId > (notified[channel.name] ?: 0L)
            }
        }
    }
}

/** Pure channel-swipe direction, unit-tested (1.5.4). */
object FeedChannelSwipe {
    /**
     * Index to move to for a horizontal drag of [dragPx] in a list of
     * [count] visible channels, or -1 to stay. LTR: swipe left =
     * next, right = previous. RTL mirrors it (next is to the left,
     * so a rightward swipe advances). Below [thresholdPx] = stay.
     */
    fun targetIndex(
        current: Int,
        count: Int,
        dragPx: Float,
        thresholdPx: Float,
        rtl: Boolean,
    ): Int {
        if (count <= 1 || current !in 0 until count) return -1
        if (kotlin.math.abs(dragPx) < thresholdPx) return -1
        val forward = if (rtl) dragPx > 0 else dragPx < 0
        val next = if (forward) current + 1 else current - 1
        return if (next in 0 until count) next else -1
    }
}

/** Script direction for mixed FA/EN feed text (widget + posts). */
object FeedTextDirection {
    /** True when [text] is predominantly Persian/Arabic script. */
    fun isRtl(text: String): Boolean {
        var fa = 0
        var latin = 0
        for (ch in text) {
            when (ch) {
                in '\u0600'..'\u06FF', in '\uFB50'..'\uFDFF',
                in '\uFE70'..'\uFEFF',
                -> fa++
                in 'a'..'z', in 'A'..'Z' -> latin++
            }
        }
        return fa > 0 && fa >= latin
    }
}

/**
 * Downloaded-content accounting (1.5.2): media, avatars and the feed
 * post cache under filesDir. Pure file math, unit-tested; clearing
 * never touches bookmarks/pins/hidden/settings (those live in prefs).
 */
object FeedDownloadedContent {
    fun totalBytes(dirs: List<File>): Long = dirs.sumOf { dir ->
        if (!dir.isDirectory) {
            0L
        } else {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }

    /** Deletes every file under [dirs]; returns bytes freed. */
    fun clear(dirs: List<File>): Long {
        var freed = 0L
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isFile }.forEach { file ->
                val len = file.length()
                if (file.delete()) freed += len
            }
        }
        return freed
    }
}

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optString(it).trim().takeIf { s -> s.isNotEmpty() } }
}

// ---------------------------------------------------------------------
// Pure parsers (unit-tested)
// ---------------------------------------------------------------------

object FeedUriParser {
    /**
     * Parses a thefeed:// import URI:
     * `thefeed://<domain>/<key>?n=<nickname>&sk=<serverKey>&d=<extra,domains>&r=<resolvers>`
     * Domain/key/nickname/extra-domains/resolvers are percent-encoded;
     * resolvers may omit the default :53 port. Returns null on anything
     * that is not a usable config (wrong scheme, missing domain/key).
     */
    fun parse(raw: String): FeedProfile? {
        val uri = raw.trim()
        if (!uri.startsWith("thefeed://", ignoreCase = true)) return null
        val body = uri.substring("thefeed://".length)
        val qIdx = body.indexOf('?')
        val path = if (qIdx >= 0) body.substring(0, qIdx) else body
        val params = if (qIdx >= 0) body.substring(qIdx + 1) else ""
        val parts = path.split('/')
        val domain = decode(parts.getOrNull(0).orEmpty()).trim()
        val key = decode(parts.getOrNull(1).orEmpty())
        if (domain.isEmpty() || key.isEmpty()) return null
        if (domain.any { it.isWhitespace() } || !domain.contains('.')) return null

        var nickname = ""
        var serverKey = ""
        var extraDomains = emptyList<String>()
        var resolvers = emptyList<String>()
        for (kv in params.split('&')) {
            val eq = kv.indexOf('=')
            if (eq <= 0) continue
            val k = kv.substring(0, eq)
            val v = kv.substring(eq + 1)
            when (k) {
                "n" -> nickname = decode(v).trim().take(48)
                "sk" -> serverKey = v.trim()
                "d" -> extraDomains = decode(v).split(',')
                    .map { it.trim() }.filter { it.isNotEmpty() }
                "r" -> resolvers = decode(v).split(',')
                    .map { it.trim() }.filter { it.isNotEmpty() }
                    .map { if (it.contains(':')) it else "$it:53" }
            }
        }
        return FeedProfile(
            nickname = nickname.ifBlank { domain },
            domain = domain,
            key = key,
            serverKey = serverKey,
            extraDomains = extraDomains,
            resolvers = resolvers,
            imported = true,
        )
    }

    private fun decode(s: String): String =
        runCatching { URLDecoder.decode(s, Charsets.UTF_8.name()) }.getOrDefault(s)
}

enum class FeedMediaKind { IMAGE, VIDEO, FILE, AUDIO, STICKER, GIF, POLL, CONTACT, LOCATION }

data class ParsedFeedText(
    val media: FeedMediaKind? = null,
    /** Media size in bytes when the marker carries one, else 0. */
    val mediaSizeBytes: Long = 0L,
    val mediaFilename: String = "",
    /** DNS relay coordinates for download-on-tap (0 = not downloadable). */
    val mediaDnsChannel: Int = 0,
    val mediaDnsBlocks: Int = 0,
    val mediaCrc32: Long = 0L,
    val mediaRelayDns: Boolean = false,
    /** GitHub relay flag (flags[1]): server only puts <=100KB media on
     *  the DNS relay; larger files live on the GitHub relay (1.5.1). */
    val mediaRelayGitHub: Boolean = false,
    /** Extra album items after the first marker line. */
    val albumMedia: List<ParsedFeedText> = emptyList(),
    /** Message id this post replies to, when marked. */
    val replyToId: Long? = null,
    /** Clean caption/body text — never contains raw markers. */
    val body: String = "",
) {
    val mediaDownloadable: Boolean
        get() = media != null && (
            (mediaRelayDns && mediaDnsChannel > 0 && mediaDnsBlocks > 0) ||
                (mediaRelayGitHub && mediaSizeBytes > 0L && mediaCrc32 != 0L)
            )
}

object FeedTextParser {
    private val mediaTags = mapOf(
        "[IMAGE]" to FeedMediaKind.IMAGE,
        "[VIDEO]" to FeedMediaKind.VIDEO,
        "[FILE]" to FeedMediaKind.FILE,
        "[AUDIO]" to FeedMediaKind.AUDIO,
        "[STICKER]" to FeedMediaKind.STICKER,
        "[GIF]" to FeedMediaKind.GIF,
        "[POLL]" to FeedMediaKind.POLL,
        "[CONTACT]" to FeedMediaKind.CONTACT,
        "[LOCATION]" to FeedMediaKind.LOCATION,
    )

    /**
     * Strips thefeed wire markers from a message:
     *  - optional first line `[REPLY]:<id>` (or `[REPLY]`)
     *  - optional media line `[IMAGE]<size>:<flags>:<ch>:<blk>:<crc>[:<filename>]`
     *    (same shape for VIDEO/FILE/AUDIO/STICKER/GIF; POLL/CONTACT/
     *    LOCATION may carry free text after the tag instead)
     * Everything after that is the caption, returned verbatim.
     */
    fun parse(raw: String): ParsedFeedText {
        var rest = raw
        var replyToId: Long? = null

        // Reply marker: "[REPLY]:123\n…" or "[REPLY]\n…"
        if (rest.startsWith("[REPLY]")) {
            val nl = rest.indexOf('\n')
            val head = if (nl >= 0) rest.substring(0, nl) else rest
            replyToId = head.removePrefix("[REPLY]").removePrefix(":")
                .trim().toLongOrNull()
            rest = if (nl >= 0) rest.substring(nl + 1) else ""
        }

        // Album posts carry consecutive marker lines; parse them all so
        // raw markers never leak into the caption (1.5.1).
        val album = mutableListOf<ParsedFeedText>()
        var first: ParsedFeedText? = null
        while (true) {
            val hit = mediaTags.entries.firstOrNull { rest.startsWith(it.key) }
                ?: break
            val (tag, kind) = hit.key to hit.value
            val nl = rest.indexOf('\n')
            val head = if (nl >= 0) rest.substring(tag.length, nl) else rest.substring(tag.length)
            val caption = if (nl >= 0) rest.substring(nl + 1) else ""
            val fields = head.trim().split(':')
            val size = fields.getOrNull(0)?.toLongOrNull()
            if (size == null || fields.size < 5) break
            val flags = fields[1].split(',').map { it.trim() }
            val item = ParsedFeedText(
                media = kind,
                mediaSizeBytes = size,
                mediaFilename = fields.drop(5).joinToString(":").trim(),
                mediaDnsChannel = fields.getOrNull(2)?.toIntOrNull() ?: 0,
                mediaDnsBlocks = fields.getOrNull(3)?.toIntOrNull() ?: 0,
                mediaCrc32 = fields.getOrNull(4)?.toLongOrNull(16) ?: 0L,
                mediaRelayDns = flags.getOrNull(0) == "1",
                mediaRelayGitHub = flags.getOrNull(1) == "1",
            )
            if (first == null) first = item else album += item
            rest = caption
        }
        if (first != null) {
            return first.copy(
                albumMedia = album,
                replyToId = replyToId,
                body = rest.trim(),
            )
        }
        for ((tag, kind) in mediaTags) {
            if (!rest.startsWith(tag)) continue
            val nl = rest.indexOf('\n')
            val head = if (nl >= 0) rest.substring(tag.length, nl) else rest.substring(tag.length)
            val caption = if (nl >= 0) rest.substring(nl + 1) else ""
            return run {
                // Tag with free-text payload (poll question, contact, …):
                // keep that text as part of the body, drop only the tag.
                val inline = head.trim()
                ParsedFeedText(
                    media = kind,
                    replyToId = replyToId,
                    body = listOf(inline, caption.trim())
                        .filter { it.isNotEmpty() }.joinToString("\n"),
                )
            }
        }
        return ParsedFeedText(replyToId = replyToId, body = rest.trim())
    }
}

/** One styled run of post text. [link] is the tap target when set. */
data class RichSegment(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val codeBlock: Boolean = false,
    val strike: Boolean = false,
    val link: String? = null,
    val mention: Boolean = false,
    val hashtag: Boolean = false,
)

/**
 * Pure rich-text parser for post bodies, unit-tested.
 *
 * What the feed server actually emits (census over 209 real posts,
 * 2027-01-01): markdown links `[text](url)` for Telegram text-link
 * entities (123), bare URLs (184), @mentions (112), #hashtags (60,
 * incl. Persian), www. links (8); no bold/italic/code markers in the
 * sample. Those are still parsed (**bold**, __italic__, ~~strike~~,
 * `code`, ```blocks```) so imported profiles / future server versions
 * render correctly. Media/reply markers are stripped earlier by
 * [FeedTextParser]; this parser only sees the clean body.
 */
object FeedRichText {
    private val urlRegex = Regex("""https?://[^\s<>\[\](){}"']+""")
    private val wwwRegex = Regex("""www\.[^\s<>\[\](){}"']+""")
    private val mentionRegex = Regex("""@[A-Za-z][A-Za-z0-9_]{2,}""")
    private val hashtagRegex = Regex("""#[\p{L}\p{N}_]+""")

    fun parse(body: String): List<RichSegment> {
        val out = ArrayList<RichSegment>()
        parseInto(body, RichSegment(""), out)
        return out.filter { it.text.isNotEmpty() }
    }

    /** Plain rendered text (markers removed) — search highlight base. */
    fun plainText(body: String): String =
        parse(body).joinToString("") { it.text }

    private fun parseInto(
        text: String,
        base: RichSegment,
        out: MutableList<RichSegment>,
    ) {
        var i = 0
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                out += base.copy(text = plain.toString())
                plain.clear()
            }
        }
        while (i < text.length) {
            val rest = text.substring(i)
            when {
                // Code block ```...``` (content verbatim, no nesting).
                rest.startsWith("```") -> {
                    val end = rest.indexOf("```", 3)
                    if (end > 3) {
                        flush()
                        out += base.copy(
                            text = rest.substring(3, end).trim('\n'),
                            code = true,
                            codeBlock = true,
                        )
                        i += end + 3
                        continue
                    }
                }
                // Inline code `...`
                rest.startsWith("`") -> {
                    val end = rest.indexOf('`', 1)
                    if (end > 1 && !rest.substring(1, end).contains('\n')) {
                        flush()
                        out += base.copy(text = rest.substring(1, end), code = true)
                        i += end + 1
                        continue
                    }
                }
                // Markdown link [text](url)
                rest.startsWith("[") -> {
                    val close = rest.indexOf("](")
                    if (close > 1) {
                        val urlEnd = rest.indexOf(')', close + 2)
                        if (urlEnd > close + 2) {
                            val url = rest.substring(close + 2, urlEnd).trim()
                            if (url.startsWith("http://") || url.startsWith("https://")) {
                                flush()
                                parseInto(
                                    rest.substring(1, close),
                                    base.copy(link = url),
                                    out,
                                )
                                i += urlEnd + 1
                                continue
                            }
                        }
                    }
                }
                // Bold **...**
                rest.startsWith("**") -> {
                    val end = rest.indexOf("**", 2)
                    if (end > 2) {
                        flush()
                        parseInto(rest.substring(2, end), base.copy(bold = true), out)
                        i += end + 2
                        continue
                    }
                }
                // Italic __...__
                rest.startsWith("__") -> {
                    val end = rest.indexOf("__", 2)
                    if (end > 2) {
                        flush()
                        parseInto(rest.substring(2, end), base.copy(italic = true), out)
                        i += end + 2
                        continue
                    }
                }
                // Strike ~~...~~
                rest.startsWith("~~") -> {
                    val end = rest.indexOf("~~", 2)
                    if (end > 2) {
                        flush()
                        parseInto(rest.substring(2, end), base.copy(strike = true), out)
                        i += end + 2
                        continue
                    }
                }
                else -> {
                    val url = urlRegex.matchAt(rest, 0)
                        ?: wwwRegex.matchAt(rest, 0)
                    if (url != null && base.link == null) {
                        val trimmed = trimUrlTail(url.value)
                        if (trimmed.length >= 8) {
                            flush()
                            val href = if (trimmed.startsWith("www.")) {
                                "https://$trimmed"
                            } else {
                                trimmed
                            }
                            out += base.copy(text = trimmed, link = href)
                            i += trimmed.length
                            continue
                        }
                    }
                    // Mention/hashtag only at a word boundary so
                    // emails and mid-word # stay plain.
                    val boundary = i == 0 ||
                        text[i - 1].isWhitespace() || text[i - 1] in "([«\"'"
                    if (boundary && base.link == null) {
                        val mention = mentionRegex.matchAt(rest, 0)
                        if (mention != null) {
                            flush()
                            val name = mention.value.removePrefix("@")
                            out += base.copy(
                                text = mention.value,
                                link = "https://t.me/$name",
                                mention = true,
                            )
                            i += mention.value.length
                            continue
                        }
                        val tag = hashtagRegex.matchAt(rest, 0)
                        if (tag != null && tag.value.any { it.isLetter() }) {
                            flush()
                            out += base.copy(text = tag.value, hashtag = true)
                            i += tag.value.length
                            continue
                        }
                    }
                }
            }
            plain.append(text[i])
            i++
        }
        flush()
    }

    /** Drops sentence punctuation glued to a bare URL's tail. */
    private fun trimUrlTail(url: String): String {
        var end = url.length
        while (end > 0 && url[end - 1] in ".,;:!?،؛؟…»\"'") end--
        // Unbalanced closing paren belongs to the sentence, not URL.
        while (end > 0 && url[end - 1] == ')' &&
            url.substring(0, end).count { it == '(' } <
            url.substring(0, end).count { it == ')' }
        ) {
            end--
        }
        return url.substring(0, end)
    }
}

/** Normalized avatar lookup key for a channel/entry username. */
object FeedAvatarKey {
    fun of(name: String): String =
        name.trim().removePrefix("@").substringAfterLast(':')
            .lowercase().filter { it.isLetterOrDigit() || it == '_' }
}

/** Pure downloaded-media matching for the channel gallery. */
object FeedGallery {
    /**
     * File names (in telegram_media, "<crcHex>_<name>") that belong to
     * image-like posts of [messages], newest post first, deduped.
     */
    fun downloadedImages(
        messages: List<FeedMessage>,
        fileNames: List<String>,
    ): List<String> {
        val byPrefix = fileNames.groupBy { it.substringBefore('_') }
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (msg in messages.sortedByDescending { it.id }) {
            val parsed = FeedTextParser.parse(msg.text)
            val kind = parsed.media ?: continue
            if (kind != FeedMediaKind.IMAGE && kind != FeedMediaKind.STICKER &&
                kind != FeedMediaKind.GIF
            ) {
                continue
            }
            if (parsed.mediaCrc32 == 0L) continue
            val prefix = parsed.mediaCrc32.toString(16)
            for (name in byPrefix[prefix].orEmpty()) {
                if (seen.add(name)) out += name
            }
        }
        return out
    }
}

/** Relative-time buckets; the UI localizes them (FA/EN). */
sealed class RelativeTime {
    data object Now : RelativeTime()
    data class Minutes(val value: Long) : RelativeTime()
    data class Hours(val value: Long) : RelativeTime()
    data class Days(val value: Long) : RelativeTime()
    /** Older than a week (or in the future): show an absolute date. */
    data class Absolute(val timestampSec: Long) : RelativeTime()
}

object FeedTime {
    fun relative(timestampSec: Long, nowSec: Long): RelativeTime {
        if (timestampSec <= 0L) return RelativeTime.Absolute(timestampSec)
        val diff = nowSec - timestampSec
        return when {
            diff < -300L -> RelativeTime.Absolute(timestampSec)
            diff < 60L -> RelativeTime.Now
            diff < 3_600L -> RelativeTime.Minutes(diff / 60L)
            diff < 86_400L -> RelativeTime.Hours(diff / 3_600L)
            diff < 7L * 86_400L -> RelativeTime.Days(diff / 86_400L)
            else -> RelativeTime.Absolute(timestampSec)
        }
    }

    /** True when both timestamps fall on the same local calendar day. */
    fun sameDay(aSec: Long, bSec: Long, zone: java.util.TimeZone): Boolean {
        val cal = java.util.Calendar.getInstance(zone)
        cal.timeInMillis = aSec * 1000L
        val ay = cal.get(java.util.Calendar.YEAR)
        val ad = cal.get(java.util.Calendar.DAY_OF_YEAR)
        cal.timeInMillis = bSec * 1000L
        return ay == cal.get(java.util.Calendar.YEAR) &&
            ad == cal.get(java.util.Calendar.DAY_OF_YEAR)
    }
}

// ---------------------------------------------------------------------
// Daemon process (JSON-lines over stdin/stdout)
// ---------------------------------------------------------------------

private class FeedDaemonException(val error: FeedError) : Exception(error.toString())

/**
 * One libfeedcore.so child process.
 *
 * Contract (one JSON object per line):
 *  request:  {"id":int,"method":str,"params":{}}
 *  response: {"id":int,"result":{}} | {"id":int,"error":str}
 *  log:      {"log":str}
 * Methods: hello, init, metadata, channel, stats, shutdown.
 */
private class FeedDaemon(context: Context) {
    private val appContext = context.applicationContext
    private val workDir: File = File(appContext.filesDir, "telegram_feed")

    @Volatile
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private val writeMutex = Mutex()
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()

    @Volatile
    var lastLogLine: String = ""

    /** Media download progress (done, total blocks), set per request. */
    @Volatile
    var onMediaProgress: ((Int, Int) -> Unit)? = null

    val isAlive: Boolean get() = process?.isAlive == true

    fun binaryFile(): File =
        File(appContext.applicationInfo.nativeLibraryDir, "libfeedcore.so")

    /** Starts the process if needed. Throws FeedDaemonException(DaemonMissing). */
    suspend fun ensureStarted() {
        if (isAlive) return
        writeMutex.withLock {
            if (isAlive) return
            val binary = binaryFile()
            if (!binary.exists() || !binary.canExecute()) {
                throw FeedDaemonException(FeedError.DaemonMissing)
            }
            try {
                workDir.mkdirs()
                val pb = ProcessBuilder(binary.absolutePath)
                pb.directory(workDir)
                pb.environment()["HOME"] = workDir.absolutePath
                pb.environment()["TMPDIR"] = workDir.absolutePath
                // stderr stays separate: a Go panic must not corrupt the
                // JSON-lines stream; it is drained into the app log.
                pb.redirectErrorStream(false)
                val proc = pb.start()
                process = proc
                writer = BufferedWriter(
                    OutputStreamWriter(proc.outputStream, Charsets.UTF_8),
                )
                startReader(proc)
                startStderrDrain(proc)
            } catch (e: Exception) {
                process = null
                writer = null
                throw FeedDaemonException(
                    FeedError.DaemonDied(
                        "feed daemon start failed: ${(e.message ?: e.javaClass.simpleName).take(160)}",
                    ),
                )
            }
        }
    }

    /**
     * Sends one request and awaits its response. DNS fetches are slow
     * by nature, so callers pass generous budgets; a timeout leaves the
     * daemon alive (its late answer is dropped by id).
     */
    suspend fun request(
        method: String,
        params: JSONObject = JSONObject(),
        timeoutMs: Long = 90_000L,
    ): JSONObject {
        ensureStarted()
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        try {
            val line = JSONObject().apply {
                put("id", id)
                put("method", method)
                put("params", params)
            }.toString()
            writeMutex.withLock {
                val w = writer ?: throw FeedDaemonException(
                    FeedError.DaemonDied(lastLogLine.ifBlank { "feed daemon not running" }),
                )
                try {
                    w.write(line)
                    w.newLine()
                    w.flush()
                } catch (e: Exception) {
                    throw FeedDaemonException(
                        FeedError.DaemonDied(
                            lastLogLine.ifBlank { "feed daemon pipe broken" },
                        ),
                    )
                }
            }
            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: throw FeedDaemonException(FeedError.Timeout)
            return result
        } finally {
            pending.remove(id)
        }
    }

    fun shutdown() {
        val proc = process
        process = null
        writer = null
        failAllPending(FeedError.DaemonDied("feed daemon stopped"))
        if (proc != null) {
            runCatching { proc.destroy() }
            runCatching {
                if (!proc.waitFor(600L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
    }

    private fun failAllPending(error: FeedError) {
        val waiting = pending.values.toList()
        pending.clear()
        waiting.forEach { it.completeExceptionally(FeedDaemonException(error)) }
    }

    private fun startReader(proc: Process) {
        val t = Thread {
            var lastForwarded = ""
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
                    .forEachLine { line ->
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) return@forEachLine
                        val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                        if (obj == null) {
                            // Non-JSON stdout: swallowed, feed logs
                            // are never shown (Armin's request).
                            lastLogLine = trimmed
                            return@forEachLine
                        }
                        when {
                            obj.has("progress") -> {
                                val pr = obj.optJSONObject("progress")
                                if (pr != null) {
                                    onMediaProgress?.invoke(
                                        pr.optInt("done", 0),
                                        pr.optInt("total", 0),
                                    )
                                }
                            }
                            obj.has("log") -> {
                                val msg = obj.optString("log").trim()
                                if (msg.isNotEmpty() && msg != lastForwarded) {
                                    lastForwarded = msg
                                    lastLogLine = msg
                                }
                            }
                            obj.has("id") -> {
                                val id = obj.optInt("id", -1)
                                val deferred = pending.remove(id)
                                if (deferred != null) {
                                    val err = obj.optString("error")
                                    if (err.isNotEmpty()) {
                                        deferred.completeExceptionally(
                                            FeedDaemonException(FeedError.Remote(err)),
                                        )
                                    } else {
                                        deferred.complete(
                                            obj.optJSONObject("result") ?: JSONObject(),
                                        )
                                    }
                                }
                            }
                        }
                    }
            }
            // EOF: process exited (or pipe broke). Fail everything in
            // flight; the next request restarts the daemon lazily.
            if (process === proc) {
                process = null
                writer = null
            }
            failAllPending(
                FeedError.DaemonDied(
                    lastLogLine.ifBlank { "feed daemon exited" },
                ),
            )
        }
        t.isDaemon = true
        t.name = "feedcore-reader"
        t.start()
    }

    private fun startStderrDrain(proc: Process) {
        val t = Thread {
            runCatching {
                BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8))
                    .forEachLine { line ->
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            // Feed logs are never shown to the user
                            // (Armin's request); keep only the last line
                            // for the in-tab error message if daemon dies.
                            lastLogLine = trimmed
                        }
                    }
            }
        }
        t.isDaemon = true
        t.name = "feedcore-stderr"
        t.start()
    }

}

/**
 * Home-screen widget settings (1.5.1, Armin: widget had problems and
 * needs real settings). Persisted in subscanner_prefs; the Glance
 * widget reads them directly, the display sheet edits them.
 */
data class TelegramWidgetSettings(
    /** "all" | "pinned" | "channel" */
    val source: String = "all",
    /** Channel name when source == "channel" (also tap target). */
    val channelName: String = "",
    /** Headlines to show, 1..6 (widget size may cap lower). */
    val count: Int = 4,
    /** "app" | "light" | "dark" */
    val theme: String = "app",
    /** Background opacity percent, 40..100. */
    val opacityPercent: Int = 100,
    /** Auto-refresh minutes; 0 = manual only. Android widget updates
     *  are clamped to >=30min by the system regardless. */
    val refreshMinutes: Int = 60,
    /** "telegram" | "timeline" | "channel" */
    val tapTarget: String = "telegram",
) {
    fun sanitized(): TelegramWidgetSettings = copy(
        source = source.takeIf { it in setOf("all", "pinned", "channel") } ?: "all",
        count = count.coerceIn(1, 6),
        theme = theme.takeIf { it in setOf("app", "light", "dark") } ?: "app",
        opacityPercent = opacityPercent.coerceIn(40, 100),
        refreshMinutes = refreshMinutes.takeIf { it in setOf(0, 30, 60, 180, 360) } ?: 60,
        tapTarget = tapTarget.takeIf {
            it in setOf("telegram", "timeline", "channel")
        } ?: "telegram",
    )
}

/** Pure widget headline channel selection, unit-tested. */
object FeedWidgetFilter {
    fun channels(
        channels: List<FeedChannel>,
        hidden: Set<String>,
        pinned: List<String>,
        settings: TelegramWidgetSettings,
    ): List<FeedChannel> {
        val visible = FeedChannelFilter.visible(channels, hidden, pinned)
        return when (settings.source) {
            "pinned" -> visible.filter { it.name in pinned }
                .ifEmpty { visible }
            "channel" -> visible.filter { it.name == settings.channelName }
                .ifEmpty { visible }
            else -> visible
        }
    }
}

// ---------------------------------------------------------------------
// Repository
// ---------------------------------------------------------------------

object TelegramFeedRepository {
    private const val PREFS_NAME = "subscanner_prefs"
    private const val KEY_SELECTED = "feed_selected_profile"
    private const val KEY_IMPORTED = "feed_imported_profiles"
    private const val KEY_SEEN = "feed_seen_last_msg"
    private const val KEY_HEALTHY = "feed_healthy_resolvers"
    private const val KEY_HIDDEN = "feed_hidden_channels"
    private const val KEY_PINNED = "feed_pinned_channels"
    private const val KEY_BOOKMARKS = "feed_bookmarks"
    private const val KEY_NOTIFIED = "feed_notified_last_msg"
    private const val KEY_FONT_SIZE = "feed_post_font_size"
    private const val KEY_BUBBLE_STYLE = "feed_bubble_style"
    private const val KEY_WIDGET_SOURCE = "feed_widget_source"
    private const val KEY_WIDGET_CHANNEL = "feed_widget_channel"
    private const val KEY_WIDGET_COUNT = "feed_widget_count"
    private const val KEY_WIDGET_THEME = "feed_widget_theme"
    private const val KEY_WIDGET_OPACITY = "feed_widget_opacity"
    private const val KEY_WIDGET_REFRESH_MIN = "feed_widget_refresh_min"
    private const val KEY_WIDGET_TAP = "feed_widget_tap"
    private const val KEY_AUTO_DL = "feed_auto_download_photos"
    private const val KEY_AUTO_DL_KB = "feed_auto_download_max_kb"
    private const val KEY_TRANSLATE = "feed_translate_enabled"
    private const val KEY_AMOLED = "feed_amoled_black"
    private const val KEY_MUTED_LEGACY = "feed_muted_channels"
    private const val KEY_NOTIFY = "feed_notify_channels"
    private const val KEY_DATA_SAVER = "feed_data_saver"
    private val TELEGRAM_BACKUP_KEYS = listOf(
        KEY_HIDDEN, KEY_PINNED, KEY_NOTIFY, KEY_BOOKMARKS,
        KEY_FONT_SIZE, KEY_BUBBLE_STYLE, KEY_AUTO_DL, KEY_AUTO_DL_KB,
        KEY_TRANSLATE, KEY_AMOLED, KEY_DATA_SAVER,
        KEY_WIDGET_SOURCE, KEY_WIDGET_CHANNEL, KEY_WIDGET_COUNT,
        KEY_WIDGET_THEME, KEY_WIDGET_OPACITY, KEY_WIDGET_REFRESH_MIN,
        KEY_WIDGET_TAP,
    )
    private const val NOTIFICATION_CHANNEL_ID = "telegram_feed_new_posts"
    private const val NOTIFICATION_ID = 4107

    // Conservative step up from 1.4.4 (6/2/10): qps also caps in-flight
    // chunk requests in the daemon, so 8 parallelizes fetches a bit
    // more; 1.4.5's 20/3/8 overloaded resolvers on Armin's network and
    // felt slower, so scatter stays 2 and timeout drops to 8s so dead
    // resolvers are abandoned sooner.
    private const val QPS = 8.0
    private const val TIMEOUT_SEC = 8
    private const val SCATTER = 2

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(TelegramFeedState())
    val state: StateFlow<TelegramFeedState> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    private var daemon: FeedDaemon? = null

    /** Profile id the running daemon was last init'ed with. */
    @Volatile
    private var initializedProfileId: String? = null

    /** Shared resolver bank from the daemon's hello. */
    @Volatile
    private var bankResolvers: List<String> = emptyList()

    private val refreshMutex = Mutex()
    private var prefetchJob: kotlinx.coroutines.Job? = null

    @Volatile
    private var appForeground = false

    @Volatile
    private var telegramTabOpen = false

    /** MainActivity lifecycle hook for notification suppression. */
    fun setAppForeground(foreground: Boolean) {
        appForeground = foreground
    }

    /** TelegramScreen visibility hook for notification suppression. */
    fun setTelegramTabOpen(open: Boolean) {
        telegramTabOpen = open
    }

    /** Post display settings (persisted). */
    fun setPostFontSize(sp: Float) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_FONT_SIZE, sp).apply()
        _state.update { it.copy(postFontSizeSp = sp) }
    }

    /** Auto-download photos setting (persisted, default off). */
    fun setAutoDownload(enabled: Boolean, maxKb: Int) {
        val ctx = appContext ?: return
        val cap = maxKb.coerceIn(50, 5120)
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_DL, enabled)
            .putInt(KEY_AUTO_DL_KB, cap)
            .apply()
        _state.update {
            it.copy(autoDownloadPhotos = enabled, autoDownloadMaxKb = cap)
        }
    }

    fun setBubbleStyle(style: String) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_BUBBLE_STYLE, style).apply()
        _state.update { it.copy(bubbleStyle = style) }
    }

    /**
     * Offline translation toggle (1.5.2, opt-in, default OFF).
     * Enabling downloads the FA/EN packs once; disabling keeps the
     * packs (delete is a separate explicit action in settings).
     */
    fun setTranslateEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TRANSLATE, enabled).apply()
        if (!enabled) {
            _state.update {
                it.copy(translateEnabled = false, translatePackState = "off")
            }
            return
        }
        _state.update {
            it.copy(translateEnabled = true, translatePackState = "downloading")
        }
        scope.launch {
            val ready = TelegramTranslate.packsDownloaded() ||
                TelegramTranslate.downloadPacks()
            _state.update {
                if (!it.translateEnabled) {
                    it
                } else {
                    it.copy(
                        translatePackState = if (ready) "ready" else "error",
                    )
                }
            }
        }
    }

    /** Deletes the translation language packs and turns the feature off. */
    fun deleteTranslatePacks() {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TRANSLATE, false).apply()
        _state.update {
            it.copy(translateEnabled = false, translatePackState = "off")
        }
        scope.launch { TelegramTranslate.deletePacks() }
    }

    /** AMOLED pure-black theme for the Telegram tab (persisted). */
    fun setAmoledBlack(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AMOLED, enabled).apply()
        _state.update { it.copy(amoledBlack = enabled) }
    }

    /** Opts one channel in/out of new-post notifications (per profile). */
    fun toggleNotifyChannel(channel: FeedChannel) {
        val profile = _state.value.selectedProfile ?: return
        val current = _state.value.notifyChannels
        val next = if (channel.name in current) {
            current - channel.name
        } else {
            current + channel.name
        }
        _state.update { it.copy(notifyChannels = next) }
        saveNotify(profile.id, next)
    }

    private fun loadNotify(profileId: String): Set<String> {
        val ctx = appContext ?: return emptySet()
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // 1.5.4 migration: the old mute model is gone. Drop its data
        // so nothing from the pinned+mute era can keep notifying;
        // opt-ins start empty until the user enables channels.
        if (prefs.contains(KEY_MUTED_LEGACY)) {
            prefs.edit().remove(KEY_MUTED_LEGACY).apply()
        }
        val raw = prefs.getString(KEY_NOTIFY, null) ?: return emptySet()
        return runCatching {
            val arr = JSONObject(raw).optJSONArray(profileId) ?: JSONArray()
            (0 until arr.length())
                .mapNotNull { arr.optString(it).takeIf { n -> n.isNotBlank() } }
                .toSet()
        }.getOrDefault(emptySet())
    }

    private fun saveNotify(profileId: String, enabled: Set<String>) {
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val root = runCatching {
            JSONObject(prefs.getString(KEY_NOTIFY, "{}") ?: "{}")
        }.getOrDefault(JSONObject())
        root.put(profileId, JSONArray(enabled.toList()))
        prefs.edit().putString(KEY_NOTIFY, root.toString()).apply()
    }

    /** Data saver toggle (persisted, default off — 1.5.4). */
    fun setDataSaver(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DATA_SAVER, enabled).apply()
        _state.update { it.copy(dataSaver = enabled) }
    }

    /**
     * Telegram data for the app backup (1.5.4): bookmarks, pins,
     * hidden + notification opt-ins and Telegram settings as one
     * JSON string. Imported-profile keys are never included.
     */
    fun exportTelegramBackupJson(): String? {
        val ctx = appContext ?: return null
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val root = JSONObject()
        for (key in TELEGRAM_BACKUP_KEYS) {
            when (val v = prefs.all[key]) {
                is String -> root.put(key, v)
                is Boolean -> root.put(key, v)
                is Int -> root.put(key, v)
                is Float -> root.put(key, v.toDouble())
                is Long -> root.put(key, v)
                else -> Unit
            }
        }
        return if (root.length() == 0) null else root.toString()
    }

    /** Restores [exportTelegramBackupJson] output; false if invalid. */
    fun applyTelegramBackupJson(json: String?): Boolean {
        if (json.isNullOrBlank()) return false
        val ctx = appContext ?: return false
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return false
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        var applied = 0
        for (key in TELEGRAM_BACKUP_KEYS) {
            if (!root.has(key)) continue
            when (val v = root.opt(key)) {
                is String -> { edit.putString(key, v.take(2_000_000)); applied++ }
                is Boolean -> { edit.putBoolean(key, v); applied++ }
                is Int -> { edit.putInt(key, v); applied++ }
                is Double -> { edit.putFloat(key, v.toFloat()); applied++ }
                is Long -> { edit.putLong(key, v); applied++ }
                else -> Unit
            }
        }
        if (applied == 0) return false
        edit.apply()
        restorePersisted(ctx)
        val selected = _state.value.selectedProfileId
        if (selected != null) {
            _state.update {
                it.copy(
                    hiddenChannels = loadHidden(selected),
                    pinnedChannels = loadPinned(selected),
                    notifyChannels = loadNotify(selected),
                    bookmarks = FeedBookmarks.forProfile(
                        loadBookmarks(), selected,
                    ),
                )
            }
        }
        return true
    }

    /** Directories counted as downloaded content. */
    private fun downloadedDirs(ctx: Context): List<File> = listOf(
        File(ctx.filesDir, "telegram_media"),
        File(ctx.filesDir, "telegram_avatars"),
        File(ctx.filesDir, "telegram_feed"),
    )

    /** Recomputes downloaded-content size for the settings sheet. */
    fun refreshDownloadedSize() {
        val ctx = appContext ?: return
        scope.launch {
            val parts = withContext(Dispatchers.IO) {
                downloadedDirs(ctx).map { FeedDownloadedContent.totalBytes(listOf(it)) }
            }
            _state.update {
                it.copy(
                    downloadedBytes = parts.sum(),
                    downloadedMediaBytes = parts.getOrElse(0) { 0L },
                    downloadedAvatarBytes = parts.getOrElse(1) { 0L },
                    downloadedCacheBytes = parts.getOrElse(2) { 0L },
                )
            }
        }
    }

    /**
     * Clears downloaded media, avatars and the post cache (1.5.2).
     * Bookmarks, pins, hidden channels, notification opt-ins and settings stay.
     */
    fun clearDownloadedContent() {
        val ctx = appContext ?: return
        scope.launch {
            withContext(Dispatchers.IO) {
                FeedDownloadedContent.clear(downloadedDirs(ctx))
            }
            _state.update {
                it.copy(
                    downloadedBytes = 0L, downloadedMediaBytes = 0L,
                    downloadedAvatarBytes = 0L, downloadedCacheBytes = 0L,
                    avatars = emptyMap(),
                )
            }
            refreshDownloadedSize()
        }
    }

    /** Widget settings (persisted); widget redraws immediately. */
    fun setWidgetSettings(settings: TelegramWidgetSettings) {
        val ctx = appContext ?: return
        val clean = settings.sanitized()
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_WIDGET_SOURCE, clean.source)
            .putString(KEY_WIDGET_CHANNEL, clean.channelName)
            .putInt(KEY_WIDGET_COUNT, clean.count)
            .putString(KEY_WIDGET_THEME, clean.theme)
            .putInt(KEY_WIDGET_OPACITY, clean.opacityPercent)
            .putInt(KEY_WIDGET_REFRESH_MIN, clean.refreshMinutes)
            .putString(KEY_WIDGET_TAP, clean.tapTarget)
            .apply()
        _state.update { it.copy(widgetSettings = clean) }
        app.subscanner.android.widget.TelegramWidget.refresh(ctx)
    }

    /** Manual widget refresh from settings. */
    fun refreshWidgetNow() {
        val ctx = appContext ?: return
        app.subscanner.android.widget.TelegramWidget.refresh(ctx)
    }

    /** Widget tap target waiting for TelegramScreen ("timeline" or
     *  "channel:<name>"), consumed once. */
    @Volatile
    var pendingWidgetOpen: String? = null

    /**
     * The network's recursive DNS servers, for the daemon's system
     * transport. Collected from non-VPN networks (our own TUN would
     * report tunnel DNS, which the excluded app process cannot use);
     * falls back to the active network. Empty when unknown.
     */
    private fun systemDnsServers(): List<String> {
        val ctx = appContext ?: return emptyList()
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
                as android.net.ConnectivityManager
            val servers = LinkedHashSet<String>()
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                    continue
                }
                cm.getLinkProperties(network)?.dnsServers?.forEach { addr ->
                    addr.hostAddress?.let { servers += it }
                }
            }
            if (servers.isEmpty()) {
                cm.activeNetwork?.let { network ->
                    cm.getLinkProperties(network)?.dnsServers?.forEach { addr ->
                        addr.hostAddress?.let { servers += it }
                    }
                }
            }
            servers.toList()
        }.getOrDefault(emptyList())
    }

    /**
     * First open of the Telegram tab: restore cache instantly, then
     * refresh from the network in the background. Safe to call on
     * every tab entry — later calls only refresh when stale.
     */
    fun ensureLoaded(context: Context) {
        val ctx = context.applicationContext
        val first = appContext == null
        appContext = ctx
        if (daemon == null) daemon = FeedDaemon(ctx)
        if (first) {
            restorePersisted(ctx)
        }
        val st = _state.value
        val stale = System.currentTimeMillis() - st.lastRefreshAtMs > 120_000L
        if (first || stale || st.channels.isEmpty()) {
            refresh()
        }
    }

    fun refresh() {
        scope.launch { refreshInternal() }
    }

    /**
     * Background warm-up shortly after app start: daemon start +
     * resolver scan + metadata fetch happen before the user opens the
     * Telegram tab. Silent on failure; never blocks UI or VPN.
     */
    fun warmUp(context: Context) {
        runCatching { ensureLoaded(context) }
    }

    private fun loadHealthyResolvers(): List<String> {
        val ctx = appContext ?: return emptyList()
        val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HEALTHY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { a -> a.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    private fun saveHealthyResolvers(stats: List<FeedResolverStat>) {
        val ctx = appContext ?: return
        val healthy = stats
            .filter { it.success > 0 && it.addr.isNotBlank() }
            .sortedWith(compareByDescending<FeedResolverStat> { it.score }.thenBy { if (it.avgMs > 0) it.avgMs else Double.MAX_VALUE })
            .take(24)
            .map { it.addr }
        if (healthy.isEmpty()) return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_HEALTHY, JSONArray(healthy).toString()).apply()
    }

    fun selectProfile(profile: FeedProfile) {
        prefetchJob?.cancel()
        val ctx = appContext ?: return
        if (_state.value.selectedProfileId == profile.id) return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SELECTED, profile.id).apply()
        initializedProfileId = null
        _state.update {
            it.copy(
                selectedProfileId = profile.id,
                hiddenChannels = loadHidden(profile.id),
                pinnedChannels = loadPinned(profile.id),
                notifyChannels = loadNotify(profile.id),
                bookmarks = FeedBookmarks.forProfile(loadBookmarks(), profile.id),
                channels = emptyList(),
                messages = emptyMap(),
                error = null,
                channelError = null,
            )
        }
        loadCacheFor(profile)
        refresh()
    }

    /** Imports a thefeed:// URI. Returns false when the URI is invalid. */
    fun importProfile(rawUri: String): Boolean {
        val profile = FeedUriParser.parse(rawUri) ?: return false
        val ctx = appContext ?: return false
        val imported = loadImported(ctx)
            .filterNot { it.id == profile.id } + profile
        saveImported(ctx, imported)
        _state.update { st ->
            val defaults = st.profiles.filterNot { it.imported }
            st.copy(profiles = defaults + imported)
        }
        selectProfile(profile)
        return true
    }

    fun removeImportedProfile(profile: FeedProfile) {
        if (!profile.imported) return
        val ctx = appContext ?: return
        val imported = loadImported(ctx).filterNot { it.id == profile.id }
        saveImported(ctx, imported)
        val wasSelected = _state.value.selectedProfileId == profile.id
        _state.update { st ->
            st.copy(
                profiles = st.profiles.filterNot { it.id == profile.id },
                selectedProfileId = if (wasSelected) null else st.selectedProfileId,
            )
        }
        if (wasSelected) {
            _state.value.selectedProfile?.let { selectProfile(it) }
        }
    }

    /** Fetches (or revalidates) one channel's posts and marks it seen. */
    fun openChannel(channel: FeedChannel) {
        markSeen(channel)
        scope.launch {
            val profile = _state.value.selectedProfile ?: return@launch
            _state.update { it.copy(channelLoading = channel.name, channelError = null) }
            try {
                // Never fetch posts against stale metadata: an old
                // blocks/contentHash pair happily returns the old post
                // set and the tab looks frozen. If metadata is stale
                // or the last refresh failed, refresh it first and use
                // the fresh channel entry.
                val stale = System.currentTimeMillis() -
                    _state.value.lastRefreshAtMs > 120_000L
                if (stale || _state.value.error != null) {
                    refreshInternal(waitForInFlight = true)
                }
                val fresh = _state.value.channels
                    .firstOrNull { it.name == channel.name } ?: channel
                ensureInitialized(profile)
                val result = daemon().request(
                    "channel",
                    JSONObject().apply {
                        put("index", fresh.index)
                        put("blocks", fresh.blocks)
                        put("contentHash", fresh.contentHash)
                    },
                    timeoutMs = 120_000L,
                )
                val arr = result.optJSONArray("messages") ?: JSONArray()
                val msgs = (0 until arr.length())
                    .mapNotNull { arr.optJSONObject(it) }
                    .map { FeedMessage.fromJson(it) }
                    .sortedBy { it.id }
                _state.update { st ->
                    st.copy(
                        messages = st.messages + (channel.name to msgs),
                        channelLoading = null,
                    )
                }
                markSeen(fresh.copy(lastMsgId = maxOf(fresh.lastMsgId, msgs.maxOfOrNull { it.id } ?: 0L)))
                saveCache(profile)
                refreshStats()
            } catch (e: FeedDaemonException) {
                _state.update {
                    it.copy(channelLoading = null, channelError = e.error)
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        channelLoading = null,
                        channelError = FeedError.Remote(
                            (e.message ?: e.javaClass.simpleName).take(200),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Download-on-tap media fetch over DNS. Writes to a cache file
     * keyed by CRC32+filename; returns the file. Refuses >32MB (GitHub relay cap is ~30MB).
     * Progress is (done,total) blocks.
     */
    suspend fun downloadMedia(
        parsed: ParsedFeedText,
        onProgress: (Int, Int) -> Unit,
    ): File {
        val ctx = appContext ?: throw FeedDaemonException(FeedError.DaemonMissing)
        require(parsed.mediaDownloadable) { "media not downloadable" }
        require(parsed.mediaSizeBytes <= 32L * 1024 * 1024) { "media too large" }
        val profile = _state.value.selectedProfile
            ?: throw FeedDaemonException(FeedError.DaemonMissing)
        val dir = File(ctx.filesDir, "telegram_media").apply { mkdirs() }
        val safeName = parsed.mediaFilename
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "media_${parsed.mediaCrc32.toString(16)}" }
        val dest = File(dir, "${parsed.mediaCrc32.toString(16)}_$safeName")
        if (dest.isFile && dest.length() > 0L &&
            (parsed.mediaSizeBytes == 0L || dest.length() == parsed.mediaSizeBytes)
        ) {
            return dest
        }
        ensureInitialized(profile)
        val d = daemon()
        d.onMediaProgress = onProgress
        try {
            val result = d.request(
                "media",
                JSONObject().apply {
                    put("channel", parsed.mediaDnsChannel)
                    put("blocks", parsed.mediaDnsBlocks)
                    put("crc32", parsed.mediaCrc32)
                    put("size", parsed.mediaSizeBytes)
                    put("relayDns", parsed.mediaRelayDns)
                    put("relayGitHub", parsed.mediaRelayGitHub)
                    put("path", dest.absolutePath)
                },
                timeoutMs = 600_000L,
            )
            val written = result.optLong("bytes", 0L)
            check(dest.isFile && dest.length() == written && written > 0L) {
                "media download incomplete"
            }
            return dest
        } finally {
            d.onMediaProgress = null
        }
    }

    fun markSeen(channel: FeedChannel) {
        if (channel.lastMsgId <= 0L) return
        val ctx = appContext ?: return
        val current = _state.value.seen[channel.name] ?: 0L
        if (channel.lastMsgId <= current) return
        val next = _state.value.seen + (channel.name to channel.lastMsgId)
        _state.update { it.copy(seen = next) }
        val obj = JSONObject()
        next.forEach { (k, v) -> obj.put(k, v) }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SEEN, obj.toString()).apply()
    }

    /** Hides a channel from the list (persisted per profile). */
    fun hideChannel(channel: FeedChannel) {
        val profile = _state.value.selectedProfile ?: return
        val next = _state.value.hiddenChannels + channel.name
        val nextPinned = _state.value.pinnedChannels - channel.name
        _state.update { it.copy(hiddenChannels = next, pinnedChannels = nextPinned) }
        saveHidden(profile.id, next)
        savePinned(profile.id, nextPinned)
    }

    /** Pins/unpins a channel (persisted per profile, pin order kept). */
    fun togglePinChannel(channel: FeedChannel) {
        val profile = _state.value.selectedProfile ?: return
        val current = _state.value.pinnedChannels
        val next = if (channel.name in current) {
            current - channel.name
        } else {
            current + channel.name
        }
        _state.update { it.copy(pinnedChannels = next) }
        savePinned(profile.id, next)
    }

    fun isBookmarked(channelName: String, messageId: Long): Boolean {
        val profile = _state.value.selectedProfile ?: return false
        return FeedBookmarks.isBookmarked(
            _state.value.bookmarks, profile.id, channelName, messageId,
        )
    }

    /** Bookmarks/unbookmarks a post (persisted across profiles). */
    fun toggleBookmark(channel: FeedChannel, message: FeedMessage) {
        val profile = _state.value.selectedProfile ?: return
        val bookmark = FeedBookmark(
            profileId = profile.id,
            channelName = channel.name,
            channelTitle = channel.title,
            message = message,
            savedAtMs = System.currentTimeMillis(),
        )
        val all = FeedBookmarks.toggle(loadBookmarks(), bookmark)
        saveBookmarks(all)
        _state.update {
            it.copy(bookmarks = FeedBookmarks.forProfile(all, profile.id))
        }
    }

    fun removeBookmark(bookmark: FeedBookmark) {
        val profile = _state.value.selectedProfile ?: return
        val all = loadBookmarks().filterNot { it.key == bookmark.key }
        saveBookmarks(all)
        _state.update {
            it.copy(bookmarks = FeedBookmarks.forProfile(all, profile.id))
        }
    }

    private fun loadBookmarks(): List<FeedBookmark> {
        val ctx = appContext ?: return emptyList()
        val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BOOKMARKS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length())
                .mapNotNull { arr.optJSONObject(it) }
                .mapNotNull { FeedBookmark.fromJson(it) }
        }.getOrDefault(emptyList())
    }

    private fun saveBookmarks(bookmarks: List<FeedBookmark>) {
        val ctx = appContext ?: return
        val arr = JSONArray()
        // Cap total stored bookmarks so prefs stay small.
        bookmarks.take(500).forEach { arr.put(it.toJson()) }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
    }

    private fun loadNotified(): Map<String, Long> {
        val ctx = appContext ?: return emptyMap()
        val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_NOTIFIED, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().associateWith { obj.optLong(it, 0L) }
        }.getOrDefault(emptyMap())
    }

    private fun saveNotified(notified: Map<String, Long>) {
        val ctx = appContext ?: return
        val obj = JSONObject()
        notified.forEach { (k, v) -> obj.put(k, v) }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_NOTIFIED, obj.toString()).apply()
    }

    /**
     * Lightweight new-post notification: evaluated only when a feed
     * refresh/warm-up already fetched fresh metadata (no periodic
     * polling). One summary notification for opted-in channels with
     * newer posts, suppressed while the Telegram tab is open.
     */
    private fun maybeNotifyNewPosts(
        previous: List<FeedChannel>,
        current: List<FeedChannel>,
    ) {
        val ctx = appContext ?: return
        val permissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        val st = _state.value
        val notified = loadNotified()
        val targets = FeedNotificationPolicy.channelsToNotify(
            previous = previous,
            current = current,
            enabled = st.notifyChannels,
            seen = st.seen,
            notified = notified,
            telegramTabOpen = telegramTabOpen && appForeground,
            permissionGranted = permissionGranted,
        )
        if (targets.isEmpty()) return
        val isFa = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("language", AppLanguage.FA.name) == AppLanguage.FA.name
        val title = if (isFa) "پست جدید در تلگرام" else "New Telegram posts"
        val names = targets.joinToString("، ") { it.title }
        val text = if (targets.size == 1) {
            if (isFa) "کانال ${targets.first().title} پست جدید داره"
            else "Channel ${targets.first().title} has a new post"
        } else {
            if (isFa) "${targets.size} کانال پست جدید دارن: $names"
            else "${targets.size} channels have new posts: $names"
        }
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        NOTIFICATION_CHANNEL_ID,
                        if (isFa) "پست‌های جدید تلگرام" else "New Telegram posts",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
            val intent = Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TELEGRAM, true)
            }
            val pending = PendingIntent.getActivity(
                ctx,
                NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(ctx, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_scan)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .build()
            nm.notify(NOTIFICATION_ID, notification)
            saveNotified(
                notified + targets.associate { it.name to it.lastMsgId },
            )
        }
    }

    private fun loadPinned(profileId: String): List<String> {
        val ctx = appContext ?: return emptyList()
        val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PINNED, null) ?: return emptyList()
        return runCatching {
            val arr = JSONObject(raw).optJSONArray(profileId) ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { n -> n.isNotBlank() } }
                .distinct()
        }.getOrDefault(emptyList())
    }

    private fun savePinned(profileId: String, pinned: List<String>) {
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val root = runCatching { JSONObject(prefs.getString(KEY_PINNED, "{}") ?: "{}") }
            .getOrDefault(JSONObject())
        root.put(profileId, JSONArray(pinned))
        prefs.edit().putString(KEY_PINNED, root.toString()).apply()
    }

    fun unhideChannel(channel: FeedChannel) {
        val profile = _state.value.selectedProfile ?: return
        val next = _state.value.hiddenChannels - channel.name
        _state.update { it.copy(hiddenChannels = next) }
        saveHidden(profile.id, next)
    }

    private fun loadHidden(profileId: String): Set<String> {
        val ctx = appContext ?: return emptySet()
        val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HIDDEN, null) ?: return emptySet()
        return runCatching {
            val arr = JSONObject(raw).optJSONArray(profileId) ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { n -> n.isNotBlank() } }.toSet()
        }.getOrDefault(emptySet())
    }

    private fun saveHidden(profileId: String, hidden: Set<String>) {
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val root = runCatching { JSONObject(prefs.getString(KEY_HIDDEN, "{}") ?: "{}") }
            .getOrDefault(JSONObject())
        root.put(profileId, JSONArray(hidden.toList()))
        prefs.edit().putString(KEY_HIDDEN, root.toString()).apply()
    }

    // -- internals -----------------------------------------------------

    private fun daemon(): FeedDaemon =
        daemon ?: throw FeedDaemonException(FeedError.DaemonMissing)

    private suspend fun refreshInternal(waitForInFlight: Boolean = false) {
        if (waitForInFlight) {
            refreshMutex.lock()
        } else if (!refreshMutex.tryLock()) {
            return
        }
        try {
            // A waited-for in-flight refresh may already have made
            // metadata fresh; do not fetch it twice.
            if (waitForInFlight && _state.value.error == null &&
                System.currentTimeMillis() - _state.value.lastRefreshAtMs <= 120_000L &&
                _state.value.channels.isNotEmpty()
            ) {
                return
            }
            val hasContent = _state.value.channels.isNotEmpty()
            _state.update {
                it.copy(
                    loading = !hasContent,
                    refreshing = hasContent,
                    error = null,
                )
            }
            try {
                val hello = daemon().request("hello", timeoutMs = 15_000L)
                applyHello(hello)
                val profile = _state.value.selectedProfile
                    ?: throw FeedDaemonException(
                        FeedError.Remote("no feed profile available"),
                    )
                ensureInitialized(profile)
                val previousChannels = _state.value.channels
                val meta = daemon().request("metadata", timeoutMs = 120_000L)
                val arr = meta.optJSONArray("channels") ?: JSONArray()
                val channels = (0 until arr.length())
                    .mapNotNull { arr.optJSONObject(it) }
                    .map { FeedChannel.fromJson(it) }
                    .filter { it.index >= 0 && it.name.isNotBlank() }
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        error = null,
                        channels = channels,
                        lastRefreshAtMs = System.currentTimeMillis(),
                        transport = meta.optString("transport")
                            .ifBlank { it.transport },
                    )
                }
                saveCache(profile)
                maybeNotifyNewPosts(previousChannels, channels)
                refreshStats()
                prefetchTopChannels(profile)
                fetchAvatars(profile)
            } catch (e: FeedDaemonException) {
                // Force re-init on the next refresh: the network may
                // have changed under us (VPN toggled), and init is
                // where fresh system-DNS servers are handed over.
                initializedProfileId = null
                _state.update {
                    it.copy(loading = false, refreshing = false, error = e.error)
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        error = FeedError.Remote(
                            (e.message ?: e.javaClass.simpleName).take(200),
                        ),
                    )
                }
            }
        } finally {
            refreshMutex.unlock()
        }
    }


    /**
     * Drops per-profile data (hidden/pinned/notify/bookmarks/cache)
     * for profiles that no longer exist (1.5.3 removed collections).
     * Kept and user-imported profiles are never touched.
     */
    private fun pruneOrphanedProfileData(valid: List<FeedProfile>) {
        val ctx = appContext ?: return
        val validIds = valid.map { it.id }.toSet()
        runCatching {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val edit = prefs.edit()
            for (key in listOf(KEY_HIDDEN, KEY_PINNED, KEY_NOTIFY)) {
                val raw = prefs.getString(key, null) ?: continue
                val root = runCatching { JSONObject(raw) }.getOrNull() ?: continue
                val orphans = FeedProfilePrune.orphanKeys(
                    root.keys().asSequence().toList(), validIds,
                )
                if (orphans.isNotEmpty()) {
                    orphans.forEach { root.remove(it) }
                    edit.putString(key, root.toString())
                }
            }
            val saved = prefs.getString(KEY_SELECTED, null)
            val resolved = FeedProfilePrune.resolveSelected(
                saved, valid.map { it.id },
            )
            if (resolved != saved) edit.putString(KEY_SELECTED, resolved)
            edit.apply()
            val bookmarks = loadBookmarks()
            val kept = bookmarks.filter { it.profileId in validIds }
            if (kept.size != bookmarks.size) saveBookmarks(kept)
            val dir = File(ctx.filesDir, "telegram_feed")
            val names = dir.list()?.toList().orEmpty()
            FeedProfilePrune.orphanCacheFiles(names, validIds)
                .forEach { File(dir, it).delete() }
        }
    }

    private fun applyHello(hello: JSONObject) {
        val ctx = appContext ?: return
        val arr = hello.optJSONArray("profiles") ?: JSONArray()
        val defaults = (0 until arr.length())
            .mapNotNull { arr.optJSONObject(it) }
            .mapNotNull { FeedProfile.fromJson(it) }
        bankResolvers = hello.optJSONArray("resolvers").toStringList()
        val imported = loadImported(ctx)
        val all = defaults + imported.filterNot { imp ->
            defaults.any { it.id == imp.id }
        }
        pruneOrphanedProfileData(all)
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedSelected = prefs.getString(KEY_SELECTED, null)
        _state.update { st ->
            val selected = when {
                all.any { it.id == st.selectedProfileId } -> st.selectedProfileId
                all.any { it.id == savedSelected } -> savedSelected
                else -> all.firstOrNull()?.id
            }
            st.copy(
                profiles = all,
                selectedProfileId = selected,
                hiddenChannels = selected?.let { loadHidden(it) } ?: st.hiddenChannels,
                pinnedChannels = selected?.let { loadPinned(it) } ?: st.pinnedChannels,
                notifyChannels = selected?.let { loadNotify(it) } ?: st.notifyChannels,
                bookmarks = selected?.let {
                    FeedBookmarks.forProfile(loadBookmarks(), it)
                } ?: st.bookmarks,
                daemonVersion = hello.optString("version"),
            )
        }
        // Default profiles only become known here; pull their cache in
        // so a restart shows saved channels/posts before DNS answers.
        _state.value.selectedProfile?.let { loadCacheFor(it) }
    }

    /**
     * Background-prefetch posts for the first visible channels so
     * opening one is instant from cache. Sequential requests (the
     * daemon parallelizes chunks within the rate limit); cancelled on
     * profile switch; silent on failure.
     */
    private fun prefetchTopChannels(profile: FeedProfile) {
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            val targets = _state.value.visibleChannels.take(8)
            for (channel in targets) {
                if (_state.value.selectedProfileId != profile.id) return@launch
                val cached = _state.value.messages[channel.name]
                if (!cached.isNullOrEmpty() &&
                    (cached.maxOfOrNull { it.id } ?: 0L) >= channel.lastMsgId
                ) {
                    continue
                }
                runCatching {
                    ensureInitialized(profile)
                    val result = daemon().request(
                        "channel",
                        JSONObject().apply {
                            put("index", channel.index)
                            put("blocks", channel.blocks)
                            put("contentHash", channel.contentHash)
                        },
                        timeoutMs = 120_000L,
                    )
                    val arr = result.optJSONArray("messages") ?: JSONArray()
                    val msgs = (0 until arr.length())
                        .mapNotNull { arr.optJSONObject(it) }
                        .map { FeedMessage.fromJson(it) }
                        .sortedBy { it.id }
                    if (msgs.isNotEmpty() &&
                        _state.value.selectedProfileId == profile.id
                    ) {
                        _state.update { st ->
                            st.copy(messages = st.messages + (channel.name to msgs))
                        }
                        saveCache(profile)
                    }
                }
            }
        }
    }

    private var avatarJob: kotlinx.coroutines.Job? = null

    private fun avatarDir(ctx: Context): File =
        File(ctx.filesDir, "telegram_avatars").apply { mkdirs() }

    /** Rebuilds the avatar map from cached files on disk. */
    private fun scanAvatars() {
        val ctx = appContext ?: return
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    avatarDir(ctx).listFiles()
                        .orEmpty()
                        .filter { it.isFile && it.length() > 0L }
                        .associate {
                            it.name.substringBeforeLast('_') to it.absolutePath
                        }
                }.getOrDefault(emptyMap())
            }
            if (found.isNotEmpty()) {
                _state.update { it.copy(avatars = found + it.avatars) }
            }
        }
    }

    /**
     * Downloads channel profile pictures in the background: directory
     * from the daemon (ProfilePicsChannel), avatar bytes via the same
     * media path as post media, cached on disk by username+crc so a
     * changed avatar re-downloads and an unchanged one never does.
     * Sequential and capped — avatars must never starve post fetches.
     */
    private fun fetchAvatars(profile: FeedProfile) {
        // Data saver (1.5.4): cached avatars still show, no refresh.
        if (_state.value.dataSaver) return
        if (avatarJob?.isActive == true) return
        val ctx = appContext ?: return
        avatarJob = scope.launch {
            runCatching {
                ensureInitialized(profile)
                val result = daemon().request(
                    "profilePics",
                    timeoutMs = 90_000L,
                )
                val arr = result.optJSONArray("entries") ?: JSONArray()
                val byKey = HashMap<String, JSONObject>()
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    byKey[FeedAvatarKey.of(e.optString("username"))] = e
                }
                if (byKey.isEmpty()) return@launch
                val dir = avatarDir(ctx)
                var downloaded = 0
                for (channel in _state.value.visibleChannels.take(40)) {
                    if (_state.value.selectedProfileId != profile.id) return@launch
                    val key = FeedAvatarKey.of(channel.name)
                    val entry = byKey[key] ?: continue
                    val crc = entry.optLong("crc32", 0L)
                    val size = entry.optLong("size", 0L)
                    if (crc == 0L || size <= 0L || size > 2L * 1024 * 1024) continue
                    val dest = File(dir, "${key}_${crc.toString(16)}.img")
                    if (dest.isFile && dest.length() == size) {
                        if (_state.value.avatars[key] != dest.absolutePath) {
                            _state.update {
                                it.copy(avatars = it.avatars + (key to dest.absolutePath))
                            }
                        }
                        continue
                    }
                    if (downloaded >= 40) break
                    val ok = runCatching {
                        ensureInitialized(profile)
                        val res = daemon().request(
                            "media",
                            JSONObject().apply {
                                put("channel", entry.optInt("mediaChannel", 0))
                                put("blocks", entry.optInt("blocks", 0))
                                put("crc32", crc)
                                put("size", size)
                                put("path", dest.absolutePath)
                            },
                            timeoutMs = 180_000L,
                        )
                        res.optLong("bytes", 0L) == size && dest.length() == size
                    }.getOrDefault(false)
                    if (ok) {
                        downloaded++
                        _state.update {
                            it.copy(avatars = it.avatars + (key to dest.absolutePath))
                        }
                    }
                }
            }
        }
    }

    /** Downloaded image files for one channel's gallery, newest first. */
    fun downloadedMediaFiles(channelName: String): List<File> {
        val ctx = appContext ?: return emptyList()
        val dir = File(ctx.filesDir, "telegram_media")
        val names = runCatching {
            dir.listFiles().orEmpty()
                .filter { it.isFile && it.length() > 0L }
                .map { it.name }
        }.getOrDefault(emptyList())
        val messages = _state.value.messages[channelName].orEmpty()
        return FeedGallery.downloadedImages(messages, names)
            .map { File(dir, it) }
            .filter { it.isFile }
    }

    private suspend fun ensureInitialized(profile: FeedProfile) {
        if (initializedProfileId == profile.id && daemon().isAlive) return
        val resolvers = (profile.resolvers + bankResolvers).distinct()
        val seeds = loadHealthyResolvers().filter { it in resolvers }
        daemon().request(
            "init",
            JSONObject().apply {
                put("domain", profile.domain)
                put("key", profile.key)
                put("serverKey", profile.serverKey)
                put("extraDomains", JSONArray(profile.extraDomains))
                put("resolvers", JSONArray(resolvers))
                put("seedResolvers", JSONArray(seeds))
                // Fallback transports: network recursive DNS first,
                // then the daemon's default DoH endpoints. This is
                // what keeps the feed alive with the VPN off on
                // networks that block direct UDP/53 to the bank.
                put("systemDns", JSONArray(systemDnsServers()))
                put("qps", QPS)
                put("timeoutSec", TIMEOUT_SEC)
                put("scatter", SCATTER)
            },
            timeoutMs = 30_000L,
        )
        initializedProfileId = profile.id
    }

    private suspend fun refreshStats() {
        runCatching {
            val result = daemon().request("stats", timeoutMs = 10_000L)
            val arr = result.optJSONArray("resolvers") ?: JSONArray()
            val resolvers = (0 until arr.length())
                .mapNotNull { arr.optJSONObject(it) }
                .map {
                    FeedResolverStat(
                        addr = it.optString("addr"),
                        score = it.optDouble("score", 0.0),
                        success = it.optLong("success", 0L),
                        failure = it.optLong("failure", 0L),
                        avgMs = it.optDouble("avgMs", 0.0),
                    )
                }
            saveHealthyResolvers(resolvers)
            _state.update {
                it.copy(
                    stats = FeedStats(
                        responses = result.optLong("responses", 0L),
                        errors = result.optLong("errors", 0L),
                        resolvers = resolvers,
                    ),
                    transport = result.optString("transport")
                        .ifBlank { it.transport },
                )
            }
        }
    }

    // -- persistence ---------------------------------------------------

    private fun restorePersisted(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val seen = runCatching {
            val obj = JSONObject(prefs.getString(KEY_SEEN, "{}") ?: "{}")
            obj.keys().asSequence().associateWith { obj.optLong(it, 0L) }
        }.getOrDefault(emptyMap())
        val imported = loadImported(ctx)
        val savedSelected = prefs.getString(KEY_SELECTED, null)
        _state.update {
            it.copy(
                seen = seen,
                profiles = imported,
                selectedProfileId = savedSelected,
                postFontSizeSp = prefs.getFloat(KEY_FONT_SIZE, 13.5f),
                bubbleStyle = prefs.getString(KEY_BUBBLE_STYLE, "card") ?: "card",
                autoDownloadPhotos = prefs.getBoolean(KEY_AUTO_DL, false),
                autoDownloadMaxKb = prefs.getInt(KEY_AUTO_DL_KB, 500)
                    .coerceIn(50, 5120),
                widgetSettings = TelegramWidgetSettings(
                    source = prefs.getString(KEY_WIDGET_SOURCE, "all") ?: "all",
                    channelName = prefs.getString(KEY_WIDGET_CHANNEL, "") ?: "",
                    count = prefs.getInt(KEY_WIDGET_COUNT, 4),
                    theme = prefs.getString(KEY_WIDGET_THEME, "app") ?: "app",
                    opacityPercent = prefs.getInt(KEY_WIDGET_OPACITY, 100),
                    refreshMinutes = prefs.getInt(KEY_WIDGET_REFRESH_MIN, 60),
                    tapTarget = prefs.getString(KEY_WIDGET_TAP, "telegram")
                        ?: "telegram",
                ).sanitized(),
                hiddenChannels = savedSelected?.let { id -> loadHidden(id) } ?: emptySet(),
                pinnedChannels = savedSelected?.let { id -> loadPinned(id) } ?: emptyList(),
                notifyChannels = savedSelected?.let { id -> loadNotify(id) } ?: emptySet(),
                translateEnabled = prefs.getBoolean(KEY_TRANSLATE, false),
                translatePackState = if (prefs.getBoolean(KEY_TRANSLATE, false)) {
                    "downloading"
                } else {
                    "off"
                },
                amoledBlack = prefs.getBoolean(KEY_AMOLED, false),
                dataSaver = prefs.getBoolean(KEY_DATA_SAVER, false),
                bookmarks = savedSelected?.let { id ->
                    FeedBookmarks.forProfile(loadBookmarks(), id)
                } ?: emptyList(),
            )
        }
        // Cache for the last selected profile (if it is an imported one
        // we already know it; defaults arrive with hello, then the
        // refresh path re-saves — load what we can right now).
        _state.value.selectedProfile?.let { loadCacheFor(it) }
        scanAvatars()
        refreshDownloadedSize()
        if (_state.value.translateEnabled) {
            // Packs were downloaded in a previous session; verify
            // they are still there (no download without the toggle).
            scope.launch {
                val ready = TelegramTranslate.packsDownloaded()
                _state.update {
                    if (!it.translateEnabled) {
                        it
                    } else {
                        it.copy(
                            translatePackState = if (ready) "ready" else "error",
                        )
                    }
                }
            }
        }
    }

    private fun loadImported(ctx: Context): List<FeedProfile> {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return runCatching {
            val arr = JSONArray(prefs.getString(KEY_IMPORTED, "[]") ?: "[]")
            (0 until arr.length())
                .mapNotNull { arr.optJSONObject(it) }
                .mapNotNull { FeedProfile.fromJson(it) }
        }.getOrDefault(emptyList())
    }

    private fun saveImported(ctx: Context, imported: List<FeedProfile>) {
        val arr = JSONArray()
        imported.forEach { arr.put(it.toJson()) }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_IMPORTED, arr.toString()).apply()
    }

    private fun cacheFile(ctx: Context, profile: FeedProfile): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(profile.id.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        val dir = File(ctx.filesDir, "telegram_feed").apply { mkdirs() }
        return File(dir, "cache_$hex.json")
    }

    private fun loadCacheFor(profile: FeedProfile) {
        val ctx = appContext ?: return
        scope.launch {
            val parsed = withContext(Dispatchers.IO) {
                runCatching {
                    val file = cacheFile(ctx, profile)
                    if (!file.isFile) return@runCatching null
                    val root = JSONObject(file.readText(Charsets.UTF_8))
                    val chArr = root.optJSONArray("channels") ?: JSONArray()
                    val channels = (0 until chArr.length())
                        .mapNotNull { chArr.optJSONObject(it) }
                        .map { FeedChannel.fromJson(it) }
                    val msgObj = root.optJSONObject("messages") ?: JSONObject()
                    val messages = msgObj.keys().asSequence().associateWith { name ->
                        val arr = msgObj.optJSONArray(name) ?: JSONArray()
                        (0 until arr.length())
                            .mapNotNull { arr.optJSONObject(it) }
                            .map { FeedMessage.fromJson(it) }
                            .sortedBy { it.id }
                    }
                    channels to messages
                }.getOrNull()
            } ?: return@launch
            // Only apply if this profile is still the selected one and
            // the network has not already delivered fresher channels.
            _state.update { st ->
                if (st.selectedProfileId != profile.id) {
                    st
                } else {
                    st.copy(
                        channels = if (st.channels.isEmpty()) parsed.first else st.channels,
                        messages = parsed.second + st.messages,
                    )
                }
            }
        }
    }

    private fun saveCache(profile: FeedProfile) {
        val ctx = appContext ?: return
        val st = _state.value
        if (st.selectedProfileId != profile.id) return
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val root = JSONObject().apply {
                        put(
                            "channels",
                            JSONArray().apply { st.channels.forEach { put(it.toJson()) } },
                        )
                        put(
                            "messages",
                            JSONObject().apply {
                                st.messages.forEach { (name, msgs) ->
                                    put(
                                        name,
                                        JSONArray().apply {
                                            // Keep the newest 200 per channel.
                                            msgs.takeLast(200).forEach { put(it.toJson()) }
                                        },
                                    )
                                }
                            },
                        )
                    }
                    val file = cacheFile(ctx, profile)
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    tmp.writeText(root.toString(), Charsets.UTF_8)
                    tmp.renameTo(file)
                }
            }
            // Home-screen headlines widget reads this cache.
            runCatching {
                app.subscanner.android.widget.TelegramWidget.refresh(ctx)
            }
        }
    }
}
