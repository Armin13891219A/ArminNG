package app.subscanner.android

import app.subscanner.android.core.MihomoConfigBuilder
import app.subscanner.android.core.NodeDetails
import app.subscanner.android.core.SubParser
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Offline sweep harness (not a CI test): when ARMINNG_SUB_FILE points at a
 * decoded subscription (one share link per line) and ARMINNG_SWEEP_OUT at a
 * directory, writes one real-builder mihomo config per parseable node plus a
 * synthetic nasty-strings config, so each file can be validated with the
 * actual core (`mihomo -t`). Skipped when the env vars are absent.
 */
class MihomoConfigSweepTest {

    @Test
    fun dumpConfigsForCoreValidation() {
        val subFile = System.getenv("ARMINNG_SUB_FILE")
        val outDir = System.getenv("ARMINNG_SWEEP_OUT")
        assumeTrue(!subFile.isNullOrBlank() && !outDir.isNullOrBlank())
        val out = File(outDir!!).apply { mkdirs() }
        val index = StringBuilder()
        var written = 0
        var skipped = 0
        File(subFile!!).readLines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEachIndexed { i, line ->
                val details = SubParser.parseConfig(line)
                val config = details?.let {
                    MihomoConfigBuilder.buildConfig(listOf(31900 to it))
                }
                if (details == null || config == null) {
                    skipped++
                    index.append("$i\tSKIP\t${line.substringBefore("://")}\n")
                } else {
                    File(out, "cfg-%03d.json".format(i)).writeText(config)
                    written++
                    val name = line.substringAfter("#", "")
                    index.append("$i\tOK\t${details.protocol}\t${details.host}\t$name\n")
                }
            }
        // Synthetic worst case: every interpolated string carries sequences
        // that broke YAML escaping (</, backslash escapes, quotes, newline,
        // emoji, colon, leading specials).
        val nasty = NodeDetails(
            protocol = "vless",
            host = "example.com",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            net = "ws",
            security = "tls",
            sni = "sni</example>.com",
            hostHeader = "host\\d\\s\\w.example.com",
            path = "/</ws>\\d+\"quoted\"\nline2 🇩🇪:x",
            fp = "chrome",
            alpn = "h2,http/1.1",
        )
        MihomoConfigBuilder.buildConfig(listOf(31901 to nasty))?.let {
            File(out, "cfg-synthetic.json").writeText(it)
        }
        File(out, "index.tsv").writeText(index.toString())
        println("SWEEP written=$written skipped=$skipped")
    }
}
