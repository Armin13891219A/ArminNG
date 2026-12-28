package app.subscanner.android.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Automatic Tor bridge fetching from the Tor Project's own moat
 * circumvention API — the same service Tor Browser's connection
 * assist uses. No third-party bridge lists: bridge addresses handed
 * out by strangers are a classic deanonymisation trap.
 *
 * Order: fresh fetch (builtin + country settings) -> on-disk cache
 * from the last successful fetch -> empty (Aether then falls back to
 * its own automatic bridge discovery).
 */
object TorBridgeFetcher {

    private const val BASE = "https://bridges.torproject.org/moat/circumvention/"
    private const val CACHE_FILE = "tor-bridges-cache.txt"
    private const val MAX_CACHE_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    data class Result(
        val lines: List<String>,
        val fromCache: Boolean,
    )

    suspend fun fetch(cacheDir: File, countryCode: String = ""): Result =
        withContext(Dispatchers.IO) {
            val fresh = runCatching { fetchFresh(countryCode) }.getOrDefault(emptyList())
            if (fresh.isNotEmpty()) {
                runCatching {
                    File(cacheDir, CACHE_FILE).writeText(
                        fresh.joinToString("\n"),
                        Charsets.UTF_8,
                    )
                }
                return@withContext Result(fresh, fromCache = false)
            }
            val cached = readCache(cacheDir)
            Result(cached, fromCache = cached.isNotEmpty())
        }

    private fun fetchFresh(countryCode: String): List<String> {
        val out = mutableListOf<String>()
        // Built-in bridges (obfs4/snowflake sets Tor Browser ships).
        runCatching {
            val body = get(BASE + "builtin")
            out += FreeEngines.parseMoatBuiltin(body)
        }
        // Country-specific suggested settings, when we know the country.
        val cc = countryCode.trim().lowercase()
        if (cc.matches(Regex("[a-z]{2}"))) {
            runCatching {
                val payload = """{"country":"$cc"}"""
                val body = post(BASE + "settings", payload)
                out += FreeEngines.parseMoatSettings(body)
            }
        }
        return out.distinct()
    }

    private fun readCache(cacheDir: File): List<String> {
        val file = File(cacheDir, CACHE_FILE)
        if (!file.isFile) return emptyList()
        if (System.currentTimeMillis() - file.lastModified() > MAX_CACHE_AGE_MS) {
            return emptyList()
        }
        return runCatching {
            FreeEngines.parseBridgeLines(file.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
    }

    private fun get(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.api+json")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("HTTP ${res.code}")
            return res.body?.string().orEmpty()
        }
    }

    private fun post(url: String, json: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.api+json")
            .post(json.toRequestBody("application/vnd.api+json".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("HTTP ${res.code}")
            return res.body?.string().orEmpty()
        }
    }
}
