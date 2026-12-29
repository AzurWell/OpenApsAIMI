package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.OapsProfileAimi

data class IobActionProfile(
    /**
     * Kept as before on purpose: the sum of the positive IOB entries of the projection (not the IOB now).
     * The PKPD runtime and the insulin observer read it; changing it would change them too, and this
     * fix is meant to change only the peak timing read by PAI. One change at a time.
     */
    val iobTotal: Double,
    val peakMinutes: Double,      // Minutes until the activity of the insulin on board peaks; 0 once it has peaked.
    val activityNow: Double,      // Activity now, relative to the peak of the projection (0..1)
    val activityIn30Min: Double   // Activity in 30 minutes, same scale (0..1)
)

/**
 * Where the insulin on board stands on its action curve.
 *
 * The array given here is the IOB **projection** of `calculateIobArrayForSMB`: index 0 is now, each next
 * entry is 5 minutes later, and each one holds the IOB and activity of all the insulin already delivered
 * (boluses, SMBs and temp basals) at that future time. A previous version read each entry as a past
 * bolus: entries in the future gave a negative age, so activity was 0 % on every tick, the peak always
 * looked about two hours away, and PAI cut the ISF by 40 % ("IOB badly timed") on every rise, even when
 * insulin given 30 minutes earlier was about to peak.
 *
 * Now: the peak is where the projected activity is highest, and activities are relative to that peak.
 * [IobActionProfile.iobTotal] is left as it was (see there).
 */
object InsulinActionProfiler {

    private const val STEP_MIN = 5.0

    @Suppress("UNUSED_PARAMETER")
    fun calculate(iobArray: Array<IobTotal>, profile: OapsProfileAimi, snsDominance: Double = 0.3): IobActionProfile {
        if (iobArray.isEmpty()) return IobActionProfile(0.0, 0.0, 0.0, 0.0)
        val legacyTotal = iobArray.sumOf { if (it.iob > 0.0) it.iob else 0.0 }
        if (legacyTotal == 0.0 || iobArray[0].iob <= 0.0) return IobActionProfile(legacyTotal, 0.0, 0.0, 0.0)

        var peakIndex = 0
        var peakActivity = iobArray[0].activity
        for (i in iobArray.indices) {
            if (iobArray[i].activity > peakActivity) {
                peakActivity = iobArray[i].activity
                peakIndex = i
            }
        }
        if (peakActivity <= 0.0) return IobActionProfile(legacyTotal, 0.0, 0.0, 0.0)

        val in30Index = (30.0 / STEP_MIN).toInt().coerceAtMost(iobArray.size - 1)
        return IobActionProfile(
            iobTotal = legacyTotal,
            peakMinutes = peakIndex * STEP_MIN,
            activityNow = (iobArray[0].activity / peakActivity).coerceIn(0.0, 1.0),
            activityIn30Min = (iobArray[in30Index].activity / peakActivity).coerceIn(0.0, 1.0)
        )
    }
}
