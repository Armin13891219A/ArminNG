package app.subscanner.android.mihomo

/**
 * Parses mihomo's logrus-style output lines, e.g.
 * `time="2026-12-31T19:00:00+03:30" level=fatal msg="..."`.
 *
 * 1.3.7 surfaced the raw last line as the connect error, which in the UI
 * degenerated to a timestamp fragment. The honest error is the msg="..."
 * payload of the last fatal/error line, never the raw line.
 */
object MihomoLogParser {

    private val LEVEL_RE = Regex("""level=(fatal|error|warning|warn|info|debug)""")
    private val MSG_RE = Regex("""msg="((?:\\.|[^"\\])*)"""")

    fun levelOf(line: String): String? = LEVEL_RE.find(line)?.groupValues?.get(1)

    fun isError(line: String): Boolean {
        val level = levelOf(line)
        return level == "fatal" || level == "error"
    }

    /**
     * The honest dial failure from a `[TCP] dial ... error: ...` warning
     * line (the part after "error: "), or null. Tunnel-readiness failures
     * surface this instead of a generic "did not become ready".
     */
    fun dialErrorOf(line: String): String? {
        val msg = messageOf(line) ?: return null
        if (!msg.contains("] dial ") && !msg.startsWith("dial ")) return null
        val idx = msg.indexOf(" error: ")
        if (idx < 0) return null
        return msg.substring(idx + " error: ".length).trim().ifBlank { null }
    }

    /** The msg="..." payload with logrus escapes undone, or null. */
    fun messageOf(line: String): String? {
        val raw = MSG_RE.find(line)?.groupValues?.get(1) ?: return null
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val n = raw[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    else -> out.append(n)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString().trim().ifBlank { null }
    }

    /**
     * Best honest error from the core's recent output: msg of the last
     * fatal/error line in [lines] (searched newest-first), else the msg
     * of the last line that has one, else null. Raw lines (timestamps)
     * are never returned.
     */
    fun errorFrom(lines: List<String>): String? {
        for (line in lines.asReversed()) {
            if (isError(line)) messageOf(line)?.let { return it }
        }
        for (line in lines.asReversed()) {
            messageOf(line)?.let { return it }
        }
        return null
    }
}
