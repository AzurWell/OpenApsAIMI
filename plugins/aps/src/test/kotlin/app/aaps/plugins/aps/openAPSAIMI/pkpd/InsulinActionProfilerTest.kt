package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.OapsProfileAimi
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InsulinActionProfilerTest {

    private val profile = mockk<OapsProfileAimi>(relaxed = true).also { every { it.peakTime } returns 55.0 }

    /** A projection: index 0 is now, one entry every 5 minutes. */
    private fun projection(vararg points: Pair<Double, Double>): Array<IobTotal> {
        val now = System.currentTimeMillis()
        return points.mapIndexed { i, (iob, activity) ->
            IobTotal(time = now + i * 5 * 60_000L).also { it.iob = iob; it.activity = activity }
        }.toTypedArray()
    }

    @Test
    fun `empty projection`() {
        assertEquals(0.0, InsulinActionProfiler.calculate(emptyArray(), profile).iobTotal, 0.0)
    }

    @Test
    fun `insulin still ramping up peaks later`() {
        // activity rises for 3 steps then falls: peak in 15 min
        val r = InsulinActionProfiler.calculate(
            projection(4.0 to 0.02, 3.9 to 0.03, 3.7 to 0.035, 3.5 to 0.04, 3.3 to 0.035, 3.1 to 0.03, 2.9 to 0.025),
            profile
        )
        assertEquals(24.4, r.iobTotal, 1e-9)  // unchanged on purpose: sum of the projection
        assertEquals(15.0, r.peakMinutes, 1e-9)
        assertEquals(0.5, r.activityNow, 1e-9)
        assertEquals(0.625, r.activityIn30Min, 1e-9)
    }

    @Test
    fun `insulin past its peak`() {
        val r = InsulinActionProfiler.calculate(
            projection(2.0 to 0.04, 1.8 to 0.035, 1.6 to 0.03, 1.4 to 0.025, 1.2 to 0.02, 1.0 to 0.015, 0.9 to 0.01),
            profile
        )
        assertEquals(0.0, r.peakMinutes, 1e-9)
        assertEquals(1.0, r.activityNow, 1e-9)
        assertEquals(0.25, r.activityIn30Min, 1e-9)
    }
}
