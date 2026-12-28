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
import java.util.concurrent.ConcurrentHashMap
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
    data class ApiFailed(val reason: String, val rateLimited: Boolean = false) : ProbeOutcome()
}

internal data class GeoEndpoint(
    val host: String,
    val path: String,
    val parse: (Int, JSONObject) -> GeoResult?,
)

private class DirectByteArrayOutputStream(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
    fun rawBuffer(): ByteArray = buf
    fun rawLength(): Int = count
}

object GeoProbe {

    internal const val MAX_WARM_SAMPLES = 2
    internal const val EXCELLENT_SAMPLE_MS = 150
    internal const val WARM_SAMPLE_TIMEOUT_MS = 900
    internal const val WARM_BUDGET_MS = 1200
    internal const val BODY_GRACE_MS = 1000
    private const val RATE_LIMIT_COOLDOWN_MS = 45_000L

    private val SSL_FACTORY: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
    private val CODE_REGEX = Regex("^[A-Za-z]{2}$")
    private val STATUS_200_REGEX = Regex("^HTTP/1\\.[01]\\s+200\\b", RegexOption.IGNORE_CASE)
    private val STATUS_429_REGEX = Regex("^HTTP/1\\.[01]\\s+429\\b", RegexOption.IGNORE_CASE)

    private val rateLimitedUntil = ConcurrentHashMap<String, Long>()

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
        val rotated = List(n) { i -> ENDPOINTS[(offset + i) % n] }
        val now = System.currentTimeMillis()
        val healthy = rotated.filter { (rateLimitedUntil[it.host] ?: 0L) <= now }
        val cooled = rotated.filter { (rateLimitedUntil[it.host] ?: 0L) > now }
        return if (healthy.isNotEmpty()) healthy + cooled else rotated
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
     * - Rotates the starting API endpoint across nodes and cools down HTTP 429 endpoints.
     * - Fails fast immediately on tunnel/SOCKS5/TLS/timeout failures.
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
                    if (outcome.rateLimited) {
                        rateLimitedUntil[ep.host] = System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS
                    }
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

    private fun findHeaderEnd(buf: ByteArray, len: Int): Int {
        for (i in 0 until len - 3) {
            if (buf[i] == 13.toByte() && buf[i + 1] == 10.toByte() &&
                buf[i + 2] == 13.toByte() && buf[i + 3] == 10.toByte()
            ) {
                return i + 4
            }
        }
        return -1
    }

    private fun endsWithChunkedTerminator(buf: ByteArray, bodyStart: Int, len: Int): Boolean {
        val bodyLen = len - bodyStart
        if (bodyLen < 5) return false
        return buf[len - 5] == '0'.code.toByte() &&
            buf[len - 4] == 13.toByte() &&
            buf[len - 3] == 10.toByte() &&
            buf[len - 2] == 13.toByte() &&
            buf[len - 1] == 10.toByte()
    }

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
                append("User-Agent: ArminNg/1.3.3\r\n")
                append("Accept: application/json\r\n")
                append("Connection: keep-alive\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)

            val tIn = tlsSocket.inputStream
            val tOut = tlsSocket.outputStream

            val firstReqStartNs = System.nanoTime()
            tlsSocket.soTimeout = requireRemaining()
            tOut.write(httpReq)
            tOut.flush()

            val firstByte = tIn.read()
            if (firstByte == -1) {
                return ProbeOutcome.TunnelFailed("$host: empty HTTP reply")
            }
            val coldPostTlsTtfbMs = elapsedMsRounded(firstReqStartNs, System.nanoTime())

            val collector = DirectByteArrayOutputStream(4096)
            collector.write(firstByte)
            val buf = ByteArray(4096)
            var headerEnd = -1
            var expectedContentLen = -1
            var isChunked = false
            var connectionClose = false

            fun isResponseComplete(): Boolean {
                val rawBuf = collector.rawBuffer()
                val rawLen = collector.rawLength()
                if (headerEnd == -1) {
                    val foundEnd = findHeaderEnd(rawBuf, rawLen)
                    if (foundEnd == -1) return false
                    headerEnd = foundEnd
                    val hdrText = String(rawBuf, 0, headerEnd - 4, Charsets.ISO_8859_1)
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
                val bodyLen = rawLen - headerEnd
                return when {
                    expectedContentLen >= 0 -> bodyLen >= expectedContentLen
                    isChunked -> endsWithChunkedTerminator(rawBuf, headerEnd, rawLen)
                    else -> false
                }
            }

            var responseComplete = false
            while (collector.rawLength() < 32768) {
                if (isResponseComplete()) {
                    responseComplete = true
                    break
                }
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

            val rawResponse = String(collector.rawBuffer(), 0, collector.rawLength(), Charsets.UTF_8)
            val splitIdx = rawResponse.indexOf("\r\n\r\n")
            if (splitIdx == -1) {
                return ProbeOutcome.TunnelFailed("$host: empty HTTP reply")
            }
            val headers = rawResponse.substring(0, splitIdx)
            val statusLine = headers.substringBefore("\r\n")
            if (!STATUS_200_REGEX.containsMatchIn(statusLine)) {
                return ProbeOutcome.ApiFailed("$host: $statusLine", rateLimited = STATUS_429_REGEX.containsMatchIn(statusLine))
            }
            val body = decodeChunkedIfNeeded(headers, rawResponse.substring(splitIdx + 4))
            val jStart = body.indexOf('{')
            val jEnd = body.lastIndexOf('}')
            if (jStart == -1 || jEnd <= jStart) {
                return ProbeOutcome.ApiFailed("$host: non-JSON body")
            }
            val json = JSONObject(body.substring(jStart, jEnd + 1))

            val geoBase = endpoint.parse(coldPostTlsTtfbMs, json)
                ?: return ProbeOutcome.ApiFailed("$host: invalid geo payload")

            val warmSamplesMs = mutableListOf<Int>()
            val warmDeadlineNs = System.nanoTime() + WARM_BUDGET_MS * 1_000_000L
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
                            append("User-Agent: ArminNg/1.3.3\r\n")
                            append(if (lastSample) "Connection: close\r\n" else "Connection: keep-alive\r\n")
                            append("\r\n")
                        }.toByteArray(Charsets.US_ASCII)
                        tlsSocket.soTimeout = minOf(WARM_SAMPLE_TIMEOUT_MS, remainingMs)
                        val warmStartNs = System.nanoTime()
                        tOut.write(warmReq)
                        tOut.flush()
                        val first = tIn.read()
                        if (first == -1) return@runCatching null
                        val sample = elapsedMsRounded(warmStartNs, System.nanoTime())
                        val headerBytes = DirectByteArrayOutputStream(1024)
                        headerBytes.write(first)
                        val headerBuf = ByteArray(4096)
                        while (headerBytes.rawLength() < 16384) {
                            if (findHeaderEnd(headerBytes.rawBuffer(), headerBytes.rawLength()) != -1) break
                            val headerRemainingMs = remainingTimeoutMs(warmDeadlineNs)
                            if (headerRemainingMs <= 0) break
                            tlsSocket.soTimeout = minOf(WARM_SAMPLE_TIMEOUT_MS, headerRemainingMs)
                            val read = tIn.read(headerBuf)
                            if (read <= 0) break
                            headerBytes.write(headerBuf, 0, read)
                        }
                        val hLen = headerBytes.rawLength()
                        val hBuf = headerBytes.rawBuffer()
                        val validHead = hLen >= 9 &&
                            hBuf[0] == 'H'.code.toByte() &&
                            hBuf[1] == 'T'.code.toByte() &&
                            hBuf[2] == 'T'.code.toByte() &&
                            hBuf[3] == 'P'.code.toByte() &&
                            hBuf[4] == '/'.code.toByte() &&
                            findHeaderEnd(hBuf, hLen) != -1
                        if (validHead) sample else null
                    }.getOrNull() ?: break
                    warmSamplesMs += sampleMs
                    if (sampleMs <= EXCELLENT_SAMPLE_MS) break
                }
            }

            val (measuredPingMs, bestSampleMs) =
                selectDelayMs(delayMode, coldPostTlsTtfbMs, warmSamplesMs)

            ProbeOutcome.Success(
                geoBase.copy(pingMs = measuredPingMs, bestSampleMs = bestSampleMs),
            )
        } catch (e: Exception) {
            val msg = "$host: ${e.javaClass.simpleName}: ${e.message ?: ""}".trim()
            when {
                tunnelEstablished -> ProbeOutcome.ApiFailed(msg)
                socksEstablished && e is SocketTimeoutException -> ProbeOutcome.ApiFailed(msg)
                else -> ProbeOutcome.TunnelFailed(msg)
            }
        } finally {
            runCatching { tlsSocket?.close() }
            runCatching { rawSocket.close() }
        }
    }
}