package app.subscanner.android.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.max

/** Honest speed-test lifecycle shown next to the live HTTPS TTFB. */
enum class SpeedTestPhase {
    IDLE,
    DOWNLOADING,
    UPLOADING,
    DONE,
    ERROR,
}

data class SpeedTestResult(
    val downloadMbps: Double,
    val uploadMbps: Double,
    val downloadBytes: Long,
    val uploadBytes: Long,
    val testedAtMs: Long,
    val serverHost: String = SpeedTest.SERVER_HOST,
)

data class SpeedStreamSample(
    val bytes: Long,
    val firstByteNs: Long,
    val endNs: Long,
)

/**
 * Real through-tunnel throughput measurement.
 *
 * The app's own sockets are deliberately excluded from the Android TUN (so
 * Xray's outbound cannot loop back into itself), therefore a plain HTTPS
 * request from the UI would measure the direct connection, not the VPN.
 * Instead the VPN config exposes one extra loopback SOCKS5 inbound that is
 * protected by a per-process random username/password and is routed
 * straight to the `proxy` outbound. This object speaks SOCKS5 + verified
 * TLS through that inbound to Cloudflare's public measurement endpoints:
 *
 *   GET  https://speed.cloudflare.com/__down?bytes=N
 *   POST https://speed.cloudflare.com/__up?bytes=N
 *
 * Parallel streams use the t0..t2 measurement hosts. A small warm-up is
 * discarded; the reported rate is actual body bytes divided by the actual
 * wall-clock transfer window. Nothing is estimated from ping and no number
 * is shown unless bytes really moved.
 */
object SpeedTest {

    const val SERVER_HOST = "speed.cloudflare.com"

    private val STREAM_HOSTS = listOf(
        "t0.speed.cloudflare.com",
        "t1.speed.cloudflare.com",
        "t2.speed.cloudflare.com",
    )

    private const val WARMUP_BYTES = 100_000L
    private const val DOWNLOAD_STREAM_BYTES = 2_000_000L
    private const val DOWNLOAD_EXTRA_STREAM_BYTES = 4_000_000L
    private const val UPLOAD_STREAM_BYTES = 1_000_000L
    private const val UPLOAD_EXTRA_STREAM_BYTES = 2_000_000L
    private const val ROUND_DEADLINE_MS = 12_000L
    private const val EXTRA_ROUND_THRESHOLD_MS = 2_500L
    private const val MIN_MEASURED_BYTES = 100_000L
    private const val BUFFER_SIZE = 64 * 1024

    private val sslFactory: SSLSocketFactory =
        SSLSocketFactory.getDefault() as SSLSocketFactory

    private val uploadBuffer: ByteArray by lazy {
        ByteArray(BUFFER_SIZE).also { SecureRandom().nextBytes(it) }
    }

    /** Megabits per second for [bytes] moved in [durationNs]; 0 if invalid. */
    fun mbps(bytes: Long, durationNs: Long): Double {
        if (bytes <= 0L || durationNs <= 0L) return 0.0
        return bytes.toDouble() * 8.0 / (durationNs.toDouble() / 1_000_000_000.0) / 1_000_000.0
    }

    /**
     * Aggregate parallel streams as total bytes over the wall-clock window
     * from the earliest first byte to the latest finish.
     */
    fun aggregateMbps(samples: List<SpeedStreamSample>): Double {
        val usable = samples.filter { it.bytes > 0L && it.endNs > it.firstByteNs }
        if (usable.isEmpty()) return 0.0
        val bytes = usable.sumOf { it.bytes }
        val windowNs = usable.maxOf { it.endNs } - usable.minOf { it.firstByteNs }
        return mbps(bytes, windowNs)
    }

    fun aggregateBytes(samples: List<SpeedStreamSample>): Long =
        samples.filter { it.bytes > 0L }.sumOf { it.bytes }

    /**
     * Combine sequential rounds as total bytes over the sum of each round's
     * own transfer window. Aggregating all samples into one window would
     * include the inter-round gap and the second round's connection setup,
     * understating the real rate.
     */
    fun aggregateRoundsMbps(rounds: List<List<SpeedStreamSample>>): Double {
        var bytes = 0L
        var windowNs = 0L
        for (samples in rounds) {
            val usable = samples.filter { it.bytes > 0L && it.endNs > it.firstByteNs }
            if (usable.isEmpty()) continue
            bytes += usable.sumOf { it.bytes }
            windowNs += usable.maxOf { it.endNs } - usable.minOf { it.firstByteNs }
        }
        return mbps(bytes, windowNs)
    }

    /** A second, larger round is only spent when the first was fast. */
    fun shouldRunExtraRound(elapsedMs: Long, completed: Boolean): Boolean =
        completed && elapsedMs in 1 until EXTRA_ROUND_THRESHOLD_MS

    fun formatMbps(value: Double): String = when {
        value <= 0.0 || value.isNaN() || value.isInfinite() -> "—"
        value < 10.0 -> String.format(Locale.US, "%.1f", value)
        value < 100.0 -> String.format(Locale.US, "%.0f", value)
        else -> String.format(Locale.US, "%.0f", value)
    }

    suspend fun run(
        socksPort: Int,
        username: String,
        password: String,
        onPhase: (SpeedTestPhase) -> Unit = {},
        onProgressBytes: (Long) -> Unit = {},
    ): SpeedTestResult = withContext(Dispatchers.IO) {
        require(socksPort in 1..65535) { "Invalid speed-test port" }
        require(username.isNotEmpty() && password.isNotEmpty()) {
            "Speed-test credentials are missing"
        }

        onPhase(SpeedTestPhase.DOWNLOADING)
        // Warm-up opens the tunnel path and is never counted.
        runCatching {
            downloadRound(
                socksPort = socksPort,
                username = username,
                password = password,
                hosts = listOf(SERVER_HOST),
                bytesPerStream = WARMUP_BYTES,
                deadlineMs = 8_000L,
                onProgressBytes = {},
            )
        }

        val downloadRounds = ArrayList<List<SpeedStreamSample>>()
        val firstDownload = downloadRound(
            socksPort, username, password, STREAM_HOSTS,
            DOWNLOAD_STREAM_BYTES, ROUND_DEADLINE_MS, onProgressBytes,
        )
        downloadRounds += firstDownload.samples
        if (shouldRunExtraRound(firstDownload.elapsedMs, firstDownload.completed)) {
            val extra = downloadRound(
                socksPort, username, password, STREAM_HOSTS,
                DOWNLOAD_EXTRA_STREAM_BYTES, ROUND_DEADLINE_MS, onProgressBytes,
            )
            downloadRounds += extra.samples
        }
        val downloadBytes = downloadRounds.sumOf { aggregateBytes(it) }
        val downloadMbps = aggregateRoundsMbps(downloadRounds)
        if (downloadBytes < MIN_MEASURED_BYTES || downloadMbps <= 0.0) {
            throw IOException("Download speed test moved too little data")
        }

        onPhase(SpeedTestPhase.UPLOADING)
        val uploadRounds = ArrayList<List<SpeedStreamSample>>()
        val firstUpload = uploadRound(
            socksPort, username, password, STREAM_HOSTS.take(2),
            UPLOAD_STREAM_BYTES, ROUND_DEADLINE_MS, onProgressBytes,
        )
        uploadRounds += firstUpload.samples
        if (shouldRunExtraRound(firstUpload.elapsedMs, firstUpload.completed)) {
            val extra = uploadRound(
                socksPort, username, password, STREAM_HOSTS.take(2),
                UPLOAD_EXTRA_STREAM_BYTES, ROUND_DEADLINE_MS, onProgressBytes,
            )
            uploadRounds += extra.samples
        }
        val uploadBytes = uploadRounds.sumOf { aggregateBytes(it) }
        val uploadMbps = aggregateRoundsMbps(uploadRounds)
        if (uploadBytes < MIN_MEASURED_BYTES || uploadMbps <= 0.0) {
            throw IOException("Upload speed test moved too little data")
        }

        SpeedTestResult(
            downloadMbps = downloadMbps,
            uploadMbps = uploadMbps,
            downloadBytes = downloadBytes,
            uploadBytes = uploadBytes,
            testedAtMs = System.currentTimeMillis(),
        )
    }

    private data class RoundResult(
        val samples: List<SpeedStreamSample>,
        val elapsedMs: Long,
        val completed: Boolean,
    )

    private suspend fun downloadRound(
        socksPort: Int,
        username: String,
        password: String,
        hosts: List<String>,
        bytesPerStream: Long,
        deadlineMs: Long,
        onProgressBytes: (Long) -> Unit,
    ): RoundResult {
        val startedNs = System.nanoTime()
        val deadlineNs = startedNs + deadlineMs * 1_000_000L
        val sockets = Collections.synchronizedSet(HashSet<Socket>())
        val cancelHandle = currentCoroutineContext()[Job]
            ?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    synchronized(sockets) { sockets.toList() }
                        .forEach { runCatching { it.close() } }
                }
            }
        try {
            val samples = coroutineScope {
                hosts.map { host ->
                    async(Dispatchers.IO) {
                        runCatching {
                            downloadStream(
                                socksPort, username, password, host,
                                bytesPerStream, deadlineNs, sockets, onProgressBytes,
                            )
                        }.getOrElse { e ->
                            if (e is CancellationException) throw e
                            SpeedStreamSample(0L, startedNs, System.nanoTime())
                        }
                    }
                }.awaitAll()
            }
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            val completed = samples.all { it.bytes >= bytesPerStream }
            return RoundResult(samples, elapsedMs, completed)
        } finally {
            cancelHandle?.dispose()
            synchronized(sockets) { sockets.toList() }.forEach { runCatching { it.close() } }
        }
    }

    private suspend fun uploadRound(
        socksPort: Int,
        username: String,
        password: String,
        hosts: List<String>,
        bytesPerStream: Long,
        deadlineMs: Long,
        onProgressBytes: (Long) -> Unit,
    ): RoundResult {
        val startedNs = System.nanoTime()
        val deadlineNs = startedNs + deadlineMs * 1_000_000L
        val sockets = Collections.synchronizedSet(HashSet<Socket>())
        val cancelHandle = currentCoroutineContext()[Job]
            ?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    synchronized(sockets) { sockets.toList() }
                        .forEach { runCatching { it.close() } }
                }
            }
        try {
            val samples = coroutineScope {
                hosts.map { host ->
                    async(Dispatchers.IO) {
                        runCatching {
                            uploadStream(
                                socksPort, username, password, host,
                                bytesPerStream, deadlineNs, sockets, onProgressBytes,
                            )
                        }.getOrElse { e ->
                            if (e is CancellationException) throw e
                            SpeedStreamSample(0L, startedNs, System.nanoTime())
                        }
                    }
                }.awaitAll()
            }
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            val completed = samples.all { it.bytes >= bytesPerStream }
            return RoundResult(samples, elapsedMs, completed)
        } finally {
            cancelHandle?.dispose()
            synchronized(sockets) { sockets.toList() }.forEach { runCatching { it.close() } }
        }
    }

    private suspend fun downloadStream(
        socksPort: Int,
        username: String,
        password: String,
        host: String,
        requestedBytes: Long,
        deadlineNs: Long,
        sockets: MutableSet<Socket>,
        onProgressBytes: (Long) -> Unit,
    ): SpeedStreamSample {
        val tls = openTlsViaSocks(socksPort, username, password, host, deadlineNs, sockets)
        try {
            val request = buildString {
                append("GET /__down?bytes=").append(requestedBytes).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append("\r\n")
                append("User-Agent: ArminNg-SpeedTest\r\n")
                append("Accept: application/octet-stream\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)
            tls.outputStream.write(request)
            tls.outputStream.flush()

            val input = BufferedInputStream(tls.inputStream, BUFFER_SIZE)
            val headers = readHeaders(input, deadlineNs, tls)
            requireHttp200(headers)
            val contentLength = headerLong(headers, "content-length")
            val chunked = headers.contains("transfer-encoding:", ignoreCase = true) &&
                headers.contains("chunked", ignoreCase = true)

            var received = 0L
            var firstByteNs = 0L
            val buffer = ByteArray(BUFFER_SIZE)

            suspend fun countChunk(count: Int) {
                if (count <= 0) return
                if (firstByteNs == 0L) firstByteNs = System.nanoTime()
                received += count
                onProgressBytes(count.toLong())
                currentCoroutineContext().ensureActive()
            }

            if (chunked) {
                while (received < requestedBytes) {
                    val sizeLine = readLine(input, deadlineNs, tls) ?: break
                    val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                    if (size == 0) break
                    var remaining = size
                    while (remaining > 0) {
                        val read = readWithDeadline(
                            input, buffer, 0, minOf(buffer.size, remaining), deadlineNs, tls,
                        )
                        if (read <= 0) break
                        countChunk(read)
                        remaining -= read
                    }
                    // Trailing CRLF after each chunk.
                    readLine(input, deadlineNs, tls)
                    if (remaining > 0) break
                }
            } else {
                val target = if (contentLength > 0L) {
                    minOf(contentLength, requestedBytes)
                } else {
                    requestedBytes
                }
                while (received < target) {
                    val wanted = minOf(buffer.size.toLong(), target - received).toInt()
                    val read = readWithDeadline(input, buffer, 0, wanted, deadlineNs, tls)
                    if (read <= 0) break
                    countChunk(read)
                }
            }

            val endNs = System.nanoTime()
            return SpeedStreamSample(
                bytes = received,
                firstByteNs = if (firstByteNs == 0L) endNs else firstByteNs,
                endNs = max(endNs, firstByteNs + 1L),
            )
        } finally {
            sockets.remove(tls)
            runCatching { tls.close() }
        }
    }

    private suspend fun uploadStream(
        socksPort: Int,
        username: String,
        password: String,
        host: String,
        requestedBytes: Long,
        deadlineNs: Long,
        sockets: MutableSet<Socket>,
        onProgressBytes: (Long) -> Unit,
    ): SpeedStreamSample {
        val tls = openTlsViaSocks(socksPort, username, password, host, deadlineNs, sockets)
        try {
            val request = buildString {
                append("POST /__up?bytes=").append(requestedBytes).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append("\r\n")
                append("User-Agent: ArminNg-SpeedTest\r\n")
                append("Content-Type: application/octet-stream\r\n")
                append("Content-Length: ").append(requestedBytes).append("\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)
            tls.outputStream.write(request)
            tls.outputStream.flush()

            val firstByteNs = System.nanoTime()
            var sent = 0L
            while (sent < requestedBytes) {
                currentCoroutineContext().ensureActive()
                if (System.nanoTime() >= deadlineNs) break
                tls.soTimeout = remainingMs(deadlineNs).coerceIn(250, 2_000)
                val count = minOf(uploadBuffer.size.toLong(), requestedBytes - sent).toInt()
                tls.outputStream.write(uploadBuffer, 0, count)
                sent += count
                onProgressBytes(count.toLong())
            }
            tls.outputStream.flush()

            // Only count the upload as measured once the server has had the
            // chance to consume it and answer; socket-buffer writes alone
            // would overstate the rate.
            if (sent >= requestedBytes) {
                val input = BufferedInputStream(tls.inputStream, BUFFER_SIZE)
                val headers = readHeaders(input, deadlineNs, tls)
                requireHttp200(headers)
            }
            val endNs = System.nanoTime()
            return SpeedStreamSample(sent, firstByteNs, max(endNs, firstByteNs + 1L))
        } finally {
            sockets.remove(tls)
            runCatching { tls.close() }
        }
    }

    private fun openTlsViaSocks(
        socksPort: Int,
        username: String,
        password: String,
        host: String,
        deadlineNs: Long,
        sockets: MutableSet<Socket>,
    ): SSLSocket {
        val raw = Socket()
        sockets.add(raw)
        try {
            raw.tcpNoDelay = true
            raw.connect(
                InetSocketAddress("127.0.0.1", socksPort),
                remainingMs(deadlineNs).coerceIn(250, 3_000),
            )
            raw.soTimeout = remainingMs(deadlineNs).coerceIn(250, 3_000)
            val out = raw.getOutputStream()
            val input = DataInputStream(raw.getInputStream())

            // SOCKS5 greeting: username/password only, never no-auth.
            out.write(byteArrayOf(0x05, 0x01, 0x02))
            out.flush()
            val greeting = ByteArray(2)
            input.readFully(greeting)
            if (greeting[0] != 0x05.toByte() || greeting[1] != 0x02.toByte()) {
                throw IOException("Speed-test proxy refused password auth")
            }

            val userBytes = username.toByteArray(Charsets.US_ASCII)
            val passBytes = password.toByteArray(Charsets.US_ASCII)
            require(userBytes.size in 1..255 && passBytes.size in 1..255)
            out.write(0x01)
            out.write(userBytes.size)
            out.write(userBytes)
            out.write(passBytes.size)
            out.write(passBytes)
            out.flush()
            val auth = ByteArray(2)
            input.readFully(auth)
            if (auth[0] != 0x01.toByte() || auth[1] != 0x00.toByte()) {
                throw IOException("Speed-test proxy authentication failed")
            }

            // CONNECT with a domain name so DNS resolves inside the tunnel.
            val hostBytes = host.toByteArray(Charsets.US_ASCII)
            val connect = ByteArray(4 + 1 + hostBytes.size + 2)
            connect[0] = 0x05
            connect[1] = 0x01
            connect[2] = 0x00
            connect[3] = 0x03
            connect[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, connect, 5, hostBytes.size)
            connect[5 + hostBytes.size] = ((443 ushr 8) and 0xFF).toByte()
            connect[6 + hostBytes.size] = (443 and 0xFF).toByte()
            raw.soTimeout = remainingMs(deadlineNs).coerceIn(250, 5_000)
            out.write(connect)
            out.flush()

            val reply = ByteArray(4)
            input.readFully(reply)
            if (reply[0] != 0x05.toByte() || reply[1] != 0x00.toByte()) {
                throw IOException("Speed-test tunnel CONNECT failed")
            }
            when (reply[3].toInt() and 0xFF) {
                0x01 -> input.readFully(ByteArray(6))
                0x03 -> {
                    val len = input.readUnsignedByte()
                    input.readFully(ByteArray(len + 2))
                }
                0x04 -> input.readFully(ByteArray(18))
                else -> throw IOException("Speed-test tunnel returned a bad address type")
            }

            val tls = sslFactory.createSocket(raw, host, 443, true) as SSLSocket
            sockets.remove(raw)
            sockets.add(tls)
            tls.soTimeout = remainingMs(deadlineNs).coerceIn(250, 5_000)
            tls.sslParameters = SSLParameters().apply {
                endpointIdentificationAlgorithm = "HTTPS"
                serverNames = listOf(SNIHostName(host))
            }
            tls.startHandshake()
            return tls
        } catch (e: Exception) {
            sockets.remove(raw)
            runCatching { raw.close() }
            throw e
        }
    }

    private fun readHeaders(
        input: BufferedInputStream,
        deadlineNs: Long,
        socket: Socket,
    ): String {
        val bytes = ArrayList<Byte>(1024)
        var matched = 0
        val end = byteArrayOf(13, 10, 13, 10)
        while (bytes.size < 32 * 1024) {
            val single = ByteArray(1)
            val read = readWithDeadline(input, single, 0, 1, deadlineNs, socket)
            if (read <= 0) break
            val b = single[0]
            bytes.add(b)
            matched = if (b == end[matched]) matched + 1 else if (b == end[0]) 1 else 0
            if (matched == end.size) break
        }
        if (matched != end.size) throw IOException("Speed-test server sent incomplete headers")
        return bytes.toByteArray().toString(Charsets.ISO_8859_1)
    }

    private fun readLine(
        input: BufferedInputStream,
        deadlineNs: Long,
        socket: Socket,
    ): String? {
        val bytes = ArrayList<Byte>(64)
        while (bytes.size < 8192) {
            val single = ByteArray(1)
            val read = readWithDeadline(input, single, 0, 1, deadlineNs, socket)
            if (read <= 0) return if (bytes.isEmpty()) null else bytes.toByteArray()
                .toString(Charsets.ISO_8859_1).trim()
            if (single[0] == '\n'.code.toByte()) {
                return bytes.toByteArray().toString(Charsets.ISO_8859_1).trim()
            }
            if (single[0] != '\r'.code.toByte()) bytes.add(single[0])
        }
        throw IOException("Speed-test server sent an oversized line")
    }

    private fun readWithDeadline(
        input: BufferedInputStream,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        deadlineNs: Long,
        socket: Socket,
    ): Int {
        while (true) {
            val remaining = remainingMs(deadlineNs)
            if (remaining <= 0) return -1
            socket.soTimeout = remaining.coerceIn(250, 2_000)
            try {
                return input.read(buffer, offset, length)
            } catch (_: SocketTimeoutException) {
                if (System.nanoTime() >= deadlineNs) return -1
            }
        }
    }

    private fun requireHttp200(headers: String) {
        val status = headers.substringBefore("\r\n")
        if (!status.contains(" 200")) {
            throw IOException("Speed-test server replied: ${status.take(80)}")
        }
    }

    private fun headerLong(headers: String, name: String): Long {
        return headers.lineSequence()
            .firstOrNull { it.startsWith("$name:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.toLongOrNull()
            ?: -1L
    }

    private fun remainingMs(deadlineNs: Long): Int {
        val remaining = (deadlineNs - System.nanoTime()) / 1_000_000L
        return when {
            remaining <= 0L -> 0
            remaining > Int.MAX_VALUE -> Int.MAX_VALUE
            else -> remaining.toInt()
        }
    }

    private fun ArrayList<Byte>.toByteArray(): ByteArray {
        val out = ByteArray(size)
        for (i in indices) out[i] = this[i]
        return out
    }
}
