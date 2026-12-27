package app.subscanner.android.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ResultsExporter {

    private val SAFE_CODE_REGEX = Regex("[^A-Za-z0-9_-]")

    fun safeCountryCode(code: String): String =
        code.trim().uppercase(Locale.US).replace(SAFE_CODE_REGEX, "").ifEmpty { "UN" }

    fun groupByExitIp(working: List<VerifiedNode>): List<CountryGroup> {
        val bestByExitIp = LinkedHashMap<String, VerifiedNode>()
        for (node in working) {
            val code = safeCountryCode(node.countryCode)
            if (code == "UN" || node.exitIp.isBlank()) continue
            val prev = bestByExitIp[node.exitIp]
            if (prev == null || node.pingMs < prev.pingMs) {
                bestByExitIp[node.exitIp] = node.copy(countryCode = code)
            }
        }

        val grouped = LinkedHashMap<String, MutableList<VerifiedNode>>()
        val names = HashMap<String, String>()
        for (node in bestByExitIp.values) {
            val code = node.countryCode
            grouped.getOrPut(code) { ArrayList() }.add(node)
            val prevName = names[code]
            val candidate = node.country.trim().ifEmpty { code }
            if (prevName == null || candidate.length > prevName.length) {
                names[code] = candidate
            }
        }

        return grouped.entries
            .map { (code, list) ->
                CountryGroup(
                    code = code,
                    country = names[code] ?: code,
                    items = list.sortedBy { it.pingMs },
                )
            }
            .sortedByDescending { it.count }
    }

    fun formatCombined(groups: List<CountryGroup>, timestamp: String = nowTimestamp()): String {
        val total = groups.sumOf { it.count }
        val sb = StringBuilder()
        sb.append("# ArminNg (Android) · Verified Exit-IP Configs | ").append(timestamp).append('\n')
        sb.append("# Countries: ").append(groups.size).append(" | Unique Working: ").append(total).append('\n')
        sb.append('\n')
        for (group in groups) {
            val code = safeCountryCode(group.code)
            sb.append("### ").append(code).append(" — ").append(group.country)
                .append(" (").append(group.count).append(" working) ###\n")
            for (item in group.items) {
                sb.append(item.rawConfig).append('\n')
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    fun formatCountry(group: CountryGroup): String {
        return group.items.joinToString("\n", postfix = if (group.items.isEmpty()) "" else "\n") { it.rawConfig }
    }

    /**
     * Safely writes outputs strictly inside an app-owned subdirectory (`exports/`).
     * Never deletes arbitrary user `.txt` files outside our own generated naming pattern.
     */
    fun writeToAppExports(exportsDir: File, groups: List<CountryGroup>): File {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val byCountryDir = File(exportsDir, "by_country")
        if (!byCountryDir.exists()) byCountryDir.mkdirs()

        val combinedFile = File(exportsDir, "All_Countries.txt")
        atomicWrite(combinedFile, formatCombined(groups))

        val activeNames = HashSet<String>()
        for (group in groups) {
            val fname = "${safeCountryCode(group.code)}.txt"
            activeNames.add(fname)
            atomicWrite(File(byCountryDir, fname), formatCountry(group))
        }

        // Only remove stale 2-letter/safe country files that we manage inside by_country/.
        byCountryDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".txt") && file.name !in activeNames) {
                file.delete()
            }
        }
        return combinedFile
    }

    fun nowTimestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    data class LastScanSnapshot(
        val countries: List<CountryGroup>,
        val lastUpdatedAt: String,
        val totalParsed: Int,
        val tcpReachable: Int,
    )

    fun saveLastScan(file: File, snapshot: LastScanSnapshot) {
        if (file.parentFile?.exists() == false) file.parentFile?.mkdirs()
        val root = org.json.JSONObject()
            .put("lastUpdatedAt", snapshot.lastUpdatedAt)
            .put("totalParsed", snapshot.totalParsed)
            .put("tcpReachable", snapshot.tcpReachable)
        val countriesArr = org.json.JSONArray()
        for (group in snapshot.countries) {
            val itemsArr = org.json.JSONArray()
            for (node in group.items) {
                itemsArr.put(
                    org.json.JSONObject()
                        .put("rawConfig", node.rawConfig)
                        .put("pingMs", node.pingMs)
                        .put("exitIp", node.exitIp)
                        .put("country", node.country)
                        .put("countryCode", node.countryCode),
                )
            }
            countriesArr.put(
                org.json.JSONObject()
                    .put("code", group.code)
                    .put("country", group.country)
                    .put("items", itemsArr),
            )
        }
        root.put("countries", countriesArr)
        atomicWrite(file, root.toString())
    }

    fun loadLastScan(file: File): LastScanSnapshot? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val root = org.json.JSONObject(file.readText(Charsets.UTF_8))
            val countriesArr = root.optJSONArray("countries") ?: org.json.JSONArray()
            val groups = ArrayList<CountryGroup>(countriesArr.length())
            for (i in 0 until countriesArr.length()) {
                val gObj = countriesArr.optJSONObject(i) ?: continue
                val code = safeCountryCode(gObj.optString("code", ""))
                if (code == "UN") continue
                val countryName = gObj.optString("country", code).ifBlank { code }
                val itemsArr = gObj.optJSONArray("items") ?: org.json.JSONArray()
                val items = ArrayList<VerifiedNode>(itemsArr.length())
                for (j in 0 until itemsArr.length()) {
                    val nObj = itemsArr.optJSONObject(j) ?: continue
                    val rawCfg = nObj.optString("rawConfig", "")
                    if (rawCfg.isEmpty()) continue
                    val details = SubParser.parseConfig(rawCfg) ?: continue
                    items.add(
                        VerifiedNode(
                            rawConfig = rawCfg,
                            details = details,
                            pingMs = nObj.optInt("pingMs", 1).coerceAtLeast(1),
                            exitIp = nObj.optString("exitIp", ""),
                            country = nObj.optString("country", countryName).ifBlank { countryName },
                            countryCode = safeCountryCode(nObj.optString("countryCode", code)),
                        ),
                    )
                }
                if (items.isNotEmpty()) {
                    groups.add(CountryGroup(code = code, country = countryName, items = items.sortedBy { it.pingMs }))
                }
            }
            LastScanSnapshot(
                countries = groups.sortedByDescending { it.count },
                lastUpdatedAt = root.optString("lastUpdatedAt", ""),
                totalParsed = root.optInt("totalParsed", 0),
                tcpReachable = root.optInt("tcpReachable", 0),
            )
        }.getOrNull()
    }

    private fun atomicWrite(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
