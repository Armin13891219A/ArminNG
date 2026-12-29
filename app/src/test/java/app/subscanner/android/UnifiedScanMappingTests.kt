package app.subscanner.android

import app.subscanner.android.core.NodeDetails
import app.subscanner.android.core.VerifiedNode
import app.subscanner.android.core.mapVerifiedNodesToSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedScanMappingTests {
    private fun node(host: String, pingMs: Int, uuid: String = "u1"): VerifiedNode {
        val d = NodeDetails(protocol = "vless", host = host, port = 443, uuid = uuid)
        return VerifiedNode(
            rawConfig = "vless://$uuid@$host:443#n",
            details = d,
            pingMs = pingMs,
            exitIp = "1.2.3.4",
            country = "Germany",
            countryCode = "DE",
        )
    }

    @Test
    fun mapsVerifiedNodesToOwningSourcesIncludingSharedConfigs() {
        val n1 = node("a.example", 120)
        val n2 = node("b.example", 250)
        val nDead = node("c.example", 0)
        val nUnknown = node("d.example", 90)

        val map = mapVerifiedNodesToSources(
            verifiedNodes = listOf(n1, n2, nDead, nUnknown),
            sourceKeysById = mapOf(
                "sub-1" to setOf(n1.details.dedupKey(), nDead.details.dedupKey()),
                "txt-1" to setOf(n1.details.dedupKey(), n2.details.dedupKey()),
            ),
        )

        assertEquals(setOf(n1.details.dedupKey()), map["sub-1"]?.keys)
        assertEquals(120, map["sub-1"]?.get(n1.details.dedupKey())?.pingMs)
        assertEquals(setOf(n1.details.dedupKey(), n2.details.dedupKey()), map["txt-1"]?.keys)
        assertEquals(250, map["txt-1"]?.get(n2.details.dedupKey())?.pingMs)
        assertNull(map["other"])
    }

    @Test
    fun keepsFastestPingSamplePerSourceAndKey() {
        val slow = node("fast.example", 310)
        val fast = node("fast.example", 105)
        val key = fast.details.dedupKey()

        val map = mapVerifiedNodesToSources(
            verifiedNodes = listOf(slow, fast),
            sourceKeysById = mapOf("sub-1" to setOf(key)),
        )

        assertEquals(105, map["sub-1"]?.get(key)?.pingMs)
    }

    @Test
    fun returnsEmptyWhenNoSourceKeysProvided() {
        val res = mapVerifiedNodesToSources(listOf(node("x.example", 80)), emptyMap())
        assertTrue(res.isEmpty())
    }
}
