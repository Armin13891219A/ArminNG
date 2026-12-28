package app.subscanner.android.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class GeoResult(
    /**
     * Warm HTTPS time-to-first-byte through the tunnel to the GeoIP endpoint
     * (median of up to two HEAD requests on the already-established TLS
     * connection). This is not an ICMP ping and not a TCP-connect time to
     * the VPN server itself, so the UI should label it as tunnel HTTPS TTFB.
     */
    val pingMs: Int,
    val exitIp: String,
    val country: String,
    val countryCode: String,
    /** Best (minimum) warm sample; used only to rank/select nodes. */
    val bestSampleMs: Int = pingMs,
)

internal sealed class ProbeOutcome {
    data class Success(val result: GeoResult) : ProbeOutcome()
    data class TunnelFailed(val reason: String) : ProbeOutcome()
    data class ApiFailed(val reason: String) : ProbeOutcome()
}

internal data class GeoEndpoint(
    val host: String,
    val path: String,
    val parse: (Int, JSONObject) -> GeoResult?,
)

object GeoProbe {

    /**
     * At most two warm HEAD samples. Three sequential samples added two
     * extra tunnel round trips to every probe (the pre-1.1.3 code took one),
     * which measurably delayed scan batches and connecting; two samples
     * still give a median for display and a best sample for ranking.
     */
    internal const val MAX_WARM_SAMPLES = 2

    /** First sample at or below this is excellent; skip further samples. */
    internal const val EXCELLENT_SAMPLE_MS = 150

    /** Per-sample cap; a warm HEAD slower than this is a bad exit anyway. */
    internal const val WARM_SAMPLE_TIMEOUT_MS = 900

    /** Total budget for warm samples after the pass point. */
    internal const val WARM_BUDGET_MS = 1200

    /** Extra time to finish reading a body whose headers already arrived. */
    internal const val BODY_GRACE_MS = 1000

    private val SSL_FACTORY: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
    private val CODE_REGEX = Regex("^[A-Za-z]{2}$")
    private val STATUS_200_REGEX = Regex("^HTTP/1\\.[01]\\s+200\\b", RegexOption.IGNORE_CASE)

    internal val ENDPOINTS: List<GeoEndpoint> = listOf(
        GeoEndpoint("ipwho.is", "/") { pingMs, json ->
            if (!json.optBoolean("success", false)) return@GeoEndpoint null
            val code = json.optString("country_code", "").trim().uppercase(Locale.US)
            val ip = json.optString("ip", "").trim()
            val country = sanitizeCountry(json.optString("country", ""), code)
            if (isValidResult(code, ip)) GeoResult(pingMs, ip, country, code) else null
        },
        GeoEndpoint("ipinfo.io", "/json") { pingMs, json ->
            val code = json.optString("country", "").trim().uppercase(Locale.US)
            val ip = json.optString("ip", "").trim()
            val country = sanitizeCountry("", code)
            if (isValidResult(code, ip)) GeoResult(pingMs, ip, country, code) else null
        },
        GeoEndpoint("freeipapi.com", "/api/json") { pingMs, json ->
            val code = json.optString("countryCode", "").trim().uppercase(Locale.US)
            val ip = json.optString("ipAddress", "").trim()
            val country = sanitizeCountry(json.optString("countryName", ""), code)
            if (isValidResult(code, ip)) GeoResult(pingMs, ip, country, code) else null
        },
    )

    internal fun orderedEndpoints(startIndex: Int): List<GeoEndpoint> {
        val n = ENDPOINTS.size
        val offset = ((startIndex % n) + n) % n
        return List(n) { i -> ENDPOINTS[(offset + i) % n] }
    }

    internal fun remainingTimeoutMs(deadlineNs: Long, nowNs: Long = System.nanoTime()): Int {
        val remMs = (deadlineNs - nowNs) / 1_000_000L
        return if (remMs <= 0L) 0 else remMs.toInt()
    }

    /** Elapsed whole milliseconds, rounded to nearest instead of truncated. */
    internal fun elapsedMsRounded(startNs: Long, endNs: Long): Int {
        val elapsedNs = (endNs - startNs).coerceAtLeast(0L)
        return ((elapsedNs + 500_000L) / 1_000_000L).toInt().coerceAtLeast(1)
    }

    /**
     * Median of the warm TTFB samples. The median is reported instead of the
     * minimum so one unusually fast (or slow) sample cannot present itself
     * as the node's typical delay.
     */
    internal fun medianPingMs(samples: List<Int>): Int? {
        if (samples.isEmpty()) return null
        val sorted = samples.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            ((sorted[mid - 1].toLong() + sorted[mid].toLong() + 1L) / 2L).toInt()
        }
    }

    /**
     * Picks the reported delay (and the ranking sample) for [mode].
     * WARM: median warm sample for display, best warm sample for ranking,
     * falling back to the cold first-request TTFB when no warm sample could
     * be taken. COLD: the first request's TTFB for both — no warm samples
     * are taken at all in that mode.
     */
    internal fun selectDelayMs(
        mode: DelayTestMode,
        coldMs: Int,
        warmSamplesMs: List<Int>,
    ): Pair<Int, Int> = when (mode) {
        DelayTestMode.COLD -> coldMs to coldMs
        DelayTestMode.WARM ->
            (medianPingMs(warmSamplesMs) ?: coldMs) to (warmSamplesMs.minOrNull() ?: coldMs)
    }

    /**
     * Fast HTTPS GeoIP probe:
     * - Rotates the starting API endpoint across nodes to avoid burst HTTP 429 limits.
     * - Fails fast immediately on tunnel/SOCKS5/TLS/timeout failures (never wastes time trying 3 APIs on dead nodes).
     * - Falls back to the next API only when the tunnel succeeded and the API itself errored/rate-limited.
     */
    suspend fun probeViaSocks5(
        socksPort: Int,
        timeoutMs: Int,
        startIndex: Int = 0,
        delayMode: DelayTestMode = DelayTestMode.WARM,
        onError: ((String) -> Unit)? = null,
    ): GeoResult? = withContext(Dispatchers.IO) {
        val safeTimeout = timeoutMs.coerceIn(1500, 12000)
        // Retries across GeoIP endpoints share a 2x budget so a flaky node
        // gets a second chance without tripling batch time.
        val retryDeadlineNs = System.nanoTime() + safeTimeout * 2L * 1_000_000L
        for (ep in orderedEndpoints(startIndex)) {
            val remainingMs = remainingTimeoutMs(retryDeadlineNs)
            if (remainingMs < 800) break
            when (val outcome = socks5HttpsGetGeo(socksPort, ep, minOf(safeTimeout, remainingMs), delayMode)) {
                is ProbeOutcome.Success -> return@withContext outcome.result
                is ProbeOutcome.TunnelFailed -> {
                    onError?.invoke(outcome.reason)
                    return@withContext null
                }
                is ProbeOutcome.ApiFailed -> {
                    onError?.invoke(outcome.reason)
                }
            }
        }
        null
    }

    private fun isValidResult(code: String, ip: String): Boolean {
        return CODE_REGEX.matches(code) && code != "UN" && ip.isNotEmpty() && ip.length <= 45
    }

    private fun sanitizeCountry(raw: String, code: String): String {
        val cleaned = raw.trim().filter { it >= ' ' && it != '<' && it != '>' }.take(60)
        if (cleaned.isNotEmpty()) return cleaned
        return runCatching {
            Locale("", code).getDisplayCountry(Locale.ENGLISH).ifEmpty { code }
        }.getOrDefault(code)
    }

    internal fun decodeChunkedIfNeeded(headers: String, rawBody: String): String {
        if (!headers.contains("transfer-encoding:", ignoreCase = true) ||
            !headers.contains("chunked", ignoreCase = true)
        ) {
            return rawBody
        }
        val out = StringBuilder(rawBody.length)
        var pos = 0
        while (pos < rawBody.length) {
            val lineEnd = rawBody.indexOf("\r\n", pos)
            if (lineEnd == -1) break
            val sizeHex = rawBody.substring(pos, lineEnd).substringBefore(";").trim()
            val size = sizeHex.toIntOrNull(16) ?: break
            if (size == 0) break
            val dataStart = lineEnd + 2
            val dataEnd = (dataStart + size).coerceAtMost(rawBody.length)
            out.append(rawBody, dataStart, dataEnd)
            pos = dataEnd + 2
        }
        return if (out.isNotEmpty()) out.toString() else rawBody
    }

    /**
     * Opens a SOCKS5 tunnel using ATYP=0x03 (domain name) so DNS resolves remotely inside Xray,
     * enforces a strict single wall-clock deadline across SOCKS5 + TLS + HTTP read,
     * and upgrades to TLS with full standard CA + hostname verification (`HTTPS` endpoint ID).
     */
    private fun socks5HttpsGetGeo(
        socksPort: Int,
        endpoint: GeoEndpoint,
        timeoutMs: Int,
        delayMode: DelayTestMode = DelayTestMode.WARM,
    ): ProbeOutcome {
        val host = endpoint.host
        val port = 443
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        val rawSocket = Socket()
        var tlsSocket: SSLSocket? = null
        var tunnelEstablished = false
        var socksEstablished = false

        fun requireRemaining(): Int {
            val rem = remainingTimeoutMs(deadlineNs)
            if (rem <= 0) throw SocketTimeoutException("deadline")
            return rem
        }

        return try {
            rawSocket.tcpNoDelay = true
            rawSocket.connect(InetSocketAddress("127.0.0.1", socksPort), minOf(1000, requireRemaining()))
            rawSocket.soTimeout = requireRemaining()

            val out = rawSocket.getOutputStream()
            val inp = DataInputStream(rawSocket.getInputStream())

            // SOCKS5 greeting (no auth)
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val greet = ByteArray(2)
            inp.readFully(greet)
            if (greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) {
                return ProbeOutcome.TunnelFailed("$host: bad socks5 greeting")
            }

            // SOCKS5 CONNECT with domain name (ATYP 0x03) -> avoids local DNS leaks/poisoning
            val hostBytes = host.toByteArray(Charsets.US_ASCII)
            val reqBuf = ByteArray(4 + 1 + hostBytes.size + 2)
            reqBuf[0] = 0x05
            reqBuf[1] = 0x01
            reqBuf[2] = 0x00
            reqBuf[3] = 0x03
            reqBuf[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, reqBuf, 5, hostBytes.size)
            reqBuf[5 + hostBytes.size] = ((port ushr 8) and 0xFF).toByte()
            reqBuf[6 + hostBytes.size] = (port and 0xFF).toByte()
            rawSocket.soTimeout = requireRemaining()
            out.write(reqBuf)
            out.flush()

            val respHead = ByteArray(4)
            inp.readFully(respHead)
            if (respHead[0] != 0x05.toByte() || respHead[1] != 0x00.toByte()) {
                return ProbeOutcome.TunnelFailed("$host: socks5 reply ${respHead[1].toInt() and 0xFF}")
            }
            when (respHead[3].toInt() and 0xFF) {
                0x01 -> inp.readFully(ByteArray(6))
                0x03 -> {
                    val dLen = inp.readUnsignedByte()
                    inp.readFully(ByteArray(dLen + 2))
                }
                0x04 -> inp.readFully(ByteArray(18))
                else -> return ProbeOutcome.TunnelFailed("$host: bad socks5 atyp")
            }

            socksEstablished = true

            // Upgrade socket to verified TLS with SNI and HTTPS hostname verification.
            tlsSocket = (SSL_FACTORY.createSocket(rawSocket, host, port, true) as SSLSocket).apply {
                soTimeout = requireRemaining()
                val params = SSLParameters().apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                    serverNames = listOf(SNIHostName(host))
                }
                sslParameters = params
                startHandshake()
            }
            tunnelEstablished = true

            val httpReq = buildString {
                append("GET ").append(endpoint.path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append("\r\n")
                append("User-Agent: SubScannerAndroid/1.0\r\n")
                append("Accept: application/json\r\n")
                append("Connection: keep-alive\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)

            val tIn = tlsSocket.inputStream
            val tOut = tlsSocket.outputStream

            // Measure first HTTP TTFB *after* TLS handshake (excludes cold TLS 1.2/1.3 & cert verify)
            val firstReqStartNs = System.nanoTime()
            tlsSocket.soTimeout = requireRemaining()
            tOut.write(httpReq)
            tOut.flush()

            val firstByte = tIn.read()
            if (firstByte == -1) {
                return ProbeOutcome.TunnelFailed("$host: empty HTTP reply")
            }
            val coldPostTlsTtfbMs = elapsedMsRounded(firstReqStartNs, System.nanoTime())

            val collector = ByteArrayOutputStream(4096)
            collector.write(firstByte)
            val buf = ByteArray(4096)
            var headerEnd = -1
            var expectedContentLen = -1
            var isChunked = false
            var connectionClose = false

            fun checkHeadersAndBodyComplete(bytes: ByteArray): Boolean {
                if (headerEnd == -1) {
                    val text = bytes.toString(Charsets.ISO_8859_1)
                    val idx = text.indexOf("\r\n\r\n")
                    if (idx == -1) return false
                    headerEnd = idx + 4
                    val hdrText = text.substring(0, idx)
                    hdrText.lineSequence().forEach { line ->
                        val low = line.lowercase(Locale.US)
                        if (low.startsWith("content-length:")) {
                            expectedContentLen = low.substringAfter(':').trim().toIntOrNull() ?: -1
                        } else if (low.startsWith("transfer-encoding:") && low.contains("chunked")) {
                            isChunked = true
                        } else if (low.startsWith("connection:") && low.contains("close")) {
                            connectionClose = true
                        }
                    }
                }
                val bodyLen = bytes.size - headerEnd
                return when {
                    expectedContentLen >= 0 -> bodyLen >= expectedContentLen
                    isChunked -> {
                        val bodyStr = String(bytes, headerEnd, bodyLen, Charsets.ISO_8859_1)
                        bodyStr.endsWith("0\r\n\r\n") || bodyStr.contains("\r\n0\r\n\r\n")
                    }
                    else -> false
                }
            }

            var responseComplete = false
            while (collector.size() < 32768) {
                if (checkHeadersAndBodyComplete(collector.toByteArray())) {
                    responseComplete = true
                    break
                }
                // Pass criteria: tunnel + one successful response. If the
                // headers already arrived, give the body a short grace
                // period past the deadline instead of failing a working
                // config on a truncated JSON body.
                val effectiveDeadlineNs = if (headerEnd != -1) {
                    deadlineNs + BODY_GRACE_MS * 1_000_000L
                } else {
                    deadlineNs
                }
                val rem = remainingTimeoutMs(effectiveDeadlineNs)
                if (rem <= 0) break
                tlsSocket.soTimeout = rem
                val read = try {
                    tIn.read(buf)
                } catch (_: EOFException) {
                    -1
                }
                if (read <= 0) break
                collector.write(buf, 0, read)
            }

            val rawResponse = collector.toString(Charsets.UTF_8.name())
            val splitIdx = rawResponse.indexOf("\r\n\r\n")
            if (splitIdx == -1) {
                return ProbeOutcome.TunnelFailed("$host: empty HTTP reply")
            }
            val headers = rawResponse.substring(0, splitIdx)
            val statusLine = headers.substringBefore("\r\n")
            if (!STATUS_200_REGEX.containsMatchIn(statusLine)) {
                return ProbeOutcome.ApiFailed("$host: $statusLine")
            }
            val body = decodeChunkedIfNeeded(headers, rawResponse.substring(splitIdx + 4))
            val jStart = body.indexOf('{')
            val jEnd = body.lastIndexOf('}')
            if (jStart == -1 || jEnd <= jStart) {
                return ProbeOutcome.ApiFailed("$host: non-JSON body")
            }
            val json = JSONObject(body.substring(jStart, jEnd + 1))

            // PASS POINT: tunnel works and the GeoIP response is valid.
            // Everything below only refines the displayed delay and must
            // never turn this pass into a fail.
            val geoBase = endpoint.parse(coldPostTlsTtfbMs, json)
                ?: return ProbeOutcome.ApiFailed("$host: invalid geo payload")

            // Reported delay = median warm HTTPS TTFB through the tunnel.
            // The first GET is deliberately not mixed into the samples: it
            // includes GeoIP lookup/JSON generation on the API server, so
            // taking min(cold GET, warm HEAD) understated the typical delay
            // and compared two different operations. Warm HEAD requests on
            // the same TLS connection measure the same thing every time.
            // Only reuse the connection when the first response was consumed
            // exactly; otherwise the stream is not aligned to a new response.
            val warmSamplesMs = mutableListOf<Int>()
            // Warm samples get their own small budget after the pass point
            // (pre-1.1.3 the warm sample effectively had a fresh 1500 ms);
            // squeezing them into the overall deadline made slow-but-working
            // configs look worse and delayed batches.
            val warmDeadlineNs = System.nanoTime() + WARM_BUDGET_MS * 1_000_000L
            // COLD mode reports the first request's TTFB and takes no warm
            // samples at all (faster probe, higher/cold-load-like number).
            if (delayMode == DelayTestMode.WARM &&
                responseComplete && !connectionClose && (expectedContentLen >= 0 || isChunked)
            ) {
                for (sampleIndex in 0 until MAX_WARM_SAMPLES) {
                    val remainingMs = remainingTimeoutMs(warmDeadlineNs)
                    if (remainingMs <= 0) break
                    val sampleMs = runCatching {
                        val lastSample = sampleIndex == MAX_WARM_SAMPLES - 1
                        val warmReq = buildString {
                            append("HEAD ").append(endpoint.path).append(" HTTP/1.1\r\n")
                            append("Host: ").append(host).append("\r\n")
                            append("User-Agent: SubScannerAndroid/1.0\r\n")
                            append(if (lastSample) "Connection: close\r\n" else "Connection: keep-alive\r\n")
                            append("\r\n")
                        }.toByteArray(Charsets.US_ASCII)
                        // Stay inside the probe's overall deadline instead
                        // of granting every warm sample a fresh 1500 ms.
                        tlsSocket.soTimeout = minOf(WARM_SAMPLE_TIMEOUT_MS, remainingMs)
                        val warmStartNs = System.nanoTime()
                        tOut.write(warmReq)
                        tOut.flush()
                        val first = tIn.read()
                        if (first == -1) return@runCatching null
                        val sample = elapsedMsRounded(warmStartNs, System.nanoTime())
                        // Consume the HEAD response headers (a HEAD response
                        // has no body) so the next sample starts aligned.
                        // Any HTTP status still proves a full HTTP round
                        // trip; only a non-HTTP reply invalidates the sample.
                        val headerBytes = ByteArrayOutputStream(1024)
                        headerBytes.write(first)
                        val headerBuf = ByteArray(4096)
                        while (headerBytes.size() < 16384) {
                            val text = headerBytes.toString(Charsets.ISO_8859_1.name())
                            if (text.contains("\r\n\r\n")) break
                            // soTimeout applies per read, so re-arm it from
                            // the overall deadline before every chunk;
                            // otherwise several slow reads could each wait
                            // the full timeout and overrun the probe deadline.
                            val headerRemainingMs = remainingTimeoutMs(warmDeadlineNs)
                            if (headerRemainingMs <= 0) break
                            tlsSocket.soTimeout = minOf(WARM_SAMPLE_TIMEOUT_MS, headerRemainingMs)
                            // Safe to read in chunks: the server sends
                            // nothing after HEAD headers until we ask again.
                            val read = tIn.read(headerBuf)
                            if (read <= 0) break
                            headerBytes.write(headerBuf, 0, read)
                        }
                        val headerText = headerBytes.toString(Charsets.ISO_8859_1.name())
                        if (headerText.startsWith("HTTP/") && headerText.contains("\r\n\r\n")) sample else null
                    }.getOrNull() ?: break
                    warmSamplesMs += sampleMs
                    // Early exit: an excellent first sample already proves a
                    // fast exit; extra sequential HEAD round trips only delay
                    // scan completion and connecting. The single real sample
                    // is reported as-is (no fabricated number).
                    if (sampleMs <= EXCELLENT_SAMPLE_MS) break
                }
            }
            // Fall back to the cold post-TLS GET TTFB only when no warm
            // sample could be taken (server closed the connection, the
            // first body was not fully consumed, or the deadline ran out).
            // In COLD mode the first-request TTFB is the reported delay.
            val (measuredPingMs, bestSampleMs) =
                selectDelayMs(delayMode, coldPostTlsTtfbMs, warmSamplesMs)

            ProbeOutcome.Success(
                geoBase.copy(pingMs = measuredPingMs, bestSampleMs = bestSampleMs),
            )
        } catch (e: Exception) {
            val msg = "$host: ${e.javaClass.simpleName}: ${e.message ?: ""}".trim()
            when {
                tunnelEstablished -> ProbeOutcome.ApiFailed(msg)
                // SOCKS through the tunnel worked but TLS timed out: the exit
                // may just be slow to this endpoint; retry the next GeoIP
                // endpoint instead of failing the config outright.
                socksEstablished && e is SocketTimeoutException -> ProbeOutcome.ApiFailed(msg)
                else -> ProbeOutcome.TunnelFailed(msg)
            }
        } finally {
            runCatching { tlsSocket?.close() }
            runCatching { rawSocket.close() }
        }
    }
}
