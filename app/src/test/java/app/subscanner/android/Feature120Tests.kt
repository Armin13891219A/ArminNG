package app.subscanner.android

import app.subscanner.android.core.SpeedStreamSample
import app.subscanner.android.core.SpeedTest
import app.subscanner.android.core.VpnStatus
import app.subscanner.android.widget.WidgetArt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Feature120Tests {

    @Test
    fun aggregateRoundsExcludesInterRoundGap() {
        // Round 1: 12.5 MB in 1s window = 100 Mbps. Round 2 starts 5s later
        // (gap + setup) and also moves 12.5 MB in 1s. Combined must stay
        // 100 Mbps, not be diluted by the gap.
        val round1 = listOf(SpeedStreamSample(12_500_000L, 0L, 1_000_000_000L))
        val round2 = listOf(SpeedStreamSample(12_500_000L, 6_000_000_000L, 7_000_000_000L))
        assertEquals(100.0, SpeedTest.aggregateRoundsMbps(listOf(round1, round2)), 0.0001)
        assertEquals(0.0, SpeedTest.aggregateRoundsMbps(emptyList()), 0.0)
    }

    @Test
    fun widgetStateMapping() {
        val profiles = VpnStatus.values().map { WidgetArt.profileFor(it) }.toSet()
        assertTrue(profiles.size >= 4)
        assertEquals(0f, WidgetArt.waveFraction(VpnStatus.DISCONNECTED, 0), 0f)
        assertEquals(1f, WidgetArt.waveFraction(VpnStatus.CONNECTED, 80), 0f)
        assertTrue(WidgetArt.waveFraction(VpnStatus.CONNECTED, 500) < 1f)
        val connecting = WidgetArt.waveFraction(VpnStatus.CONNECTING, 0)
        assertTrue(connecting in 0.01f..0.99f)
    }
}
