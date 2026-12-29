package app.aaps.plugins.aps.openAPSAIMI.mealconfirm

import app.aaps.core.keys.interfaces.LongNonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test

/**
 * Locks what counts as a second wave of a declared meal, and the insulin-on-board cap on it.
 *
 * Every sequence below is one glucose value every ten minutes, starting at the tick the meal was
 * declared.
 */
class SecondWaveGateTest {

    private val min = 60_000L
    private val t0 = 1_790_000_000_000L

    /** Preferences that keep what is written. */
    private fun prefs(): Preferences {
        val longs = mutableMapOf<String, Long>()
        return mockk<Preferences>(relaxed = true).also {
            every { it.get(any<LongNonPreferenceKey>()) } answers {
                val key = firstArg<LongNonPreferenceKey>()
                longs[key.key] ?: key.defaultValue
            }
            every { it.put(any<LongNonPreferenceKey>(), any<Long>()) } answers {
                longs[firstArg<LongNonPreferenceKey>().key] = secondArg()
            }
        }
    }

    /** Replays [bg] tick by tick, as the loop does, and returns the verdict of every tick. */
    private fun replay(bg: List<Int>, stepMin: Long = 10): List<SecondWaveGate.Verdict> {
        val p = prefs()
        MealKnownGate.arm(p, t0)
        return bg.mapIndexed { i, value ->
            val now = t0 + i * stepMin * min
            MealKnownGate.trackBg(p, value.toDouble())
            SecondWaveGate.evaluate(p, now, declaredCobG = 0.0, bgMgdl = value.toDouble())
        }
    }

    // -----------------------------------------------------------------------------------------
    // The shape: first wave up, then down, then up again
    // -----------------------------------------------------------------------------------------

    /** Peak 80 above the start, 73 down from it, then a small rise: a second wave, written as such. */
    @Test
    fun aRiseAfterTheFirstWaveCameDownIsASecondWave() {
        val v = replay(listOf(100, 120, 150, 180, 170, 150, 130, 115, 107, 110, 120))
        assertThat(v.take(6).none { it.secondWave }).isTrue()
        assertThat(v.drop(6).all { it.secondWave }).isTrue()
        assertThat(v.last().reason).isEqualTo("2nd wave t+100min +13/35 over trough 107 (peak 180)")
    }

    /** The first wave itself, climbing from the declaration to its peak. */
    @Test
    fun theFirstWaveIsNotASecondWave() {
        val v = replay(listOf(120, 120, 122, 117, 131, 159, 181))
        assertThat(v.none { it.secondWave }).isTrue()
    }

    /** A prebolus dip before the carbs arrive is not a descent: there was no peak yet. */
    @Test
    fun aPrebolusDipIsNotADescent() {
        val v = replay(listOf(150, 140, 125, 115, 112, 115, 120, 130, 140, 150))
        assertThat(v.none { it.secondWave }).isTrue()
    }

    /** A dip of 24 from the peak is too small to count as the first wave coming down. */
    @Test
    fun aSmallDipIsNotTheEndOfTheFirstWave() {
        val v = replay(listOf(100, 140, 170, 190, 197, 197, 190, 173, 175, 195, 205))
        assertThat(v.none { it.secondWave }).isTrue()
    }

    /** Pressing "eating" again restarts the meal: the second wave is a first wave again. */
    @Test
    fun aNewDeclarationStartsOver() {
        val p = prefs()
        MealKnownGate.arm(p, t0)
        listOf(120, 180, 140).forEach { MealKnownGate.trackBg(p, it.toDouble()) }
        MealKnownGate.arm(p, t0 + 120 * min)
        MealKnownGate.trackBg(p, 150.0)
        assertThat(SecondWaveGate.evaluate(p, t0 + 200 * min, declaredCobG = 0.0, bgMgdl = 150.0).secondWave).isFalse()
    }

    /**
     * Once the rise is no longer read as a meal (declaration over), the gate stays out.
     */
    @Test
    fun aRiseThatIsNotReadAsAMealIsNotASecondWave() {
        val p = prefs()
        MealKnownGate.arm(p, t0)
        listOf(150, 198, 165).forEach { MealKnownGate.trackBg(p, it.toDouble()) }
        val inMeal = SecondWaveGate.evaluate(p, t0 + 220 * min, declaredCobG = 0.0, bgMgdl = 165.0)
        val afterMeal = SecondWaveGate.evaluate(p, t0 + 250 * min, declaredCobG = 0.0, bgMgdl = 165.0, mealBlocked = true)
        assertThat(inMeal.secondWave).isTrue()
        assertThat(afterMeal.secondWave).isFalse()
    }

    /** Declared carbs give the loop its own memory of the meal: the gate stays out. */
    @Test
    fun declaredCarbsLeaveTheGateOut() {
        val p = prefs()
        MealKnownGate.arm(p, t0)
        listOf(120, 180, 140).forEach { MealKnownGate.trackBg(p, it.toDouble()) }
        assertThat(SecondWaveGate.evaluate(p, t0 + 120 * min, declaredCobG = 30.0, bgMgdl = 150.0).secondWave).isFalse()
    }

    /** A second wave that climbs above the first peak stays a second wave. */
    @Test
    fun aSecondWaveAboveTheFirstPeakKeepsItsShape() {
        val v = replay(listOf(143, 150, 160, 167, 160, 150, 140, 137, 150, 165, 173, 185, 195))
        // 173 is above the first peak 167: still a second wave, not idle.
        assertThat(v[10].secondWave).isTrue()
        assertThat(v[10].reason).isEqualTo("2nd wave proven t+100min +36/35 over trough 137 (peak 167)")
        assertThat(v[12].secondWave).isTrue()
    }

    /** Any tick of a second wave stops adding at 6 U on board, whatever the glucose; below 6 U it is dosed as usual. */
    @Test
    fun aSecondWaveStopsAddingAtSixUnitsOnBoard() {
        val v = replay(listOf(143, 150, 160, 167, 160, 150, 140, 137, 150, 165, 173, 185, 195))
        val early = v[8]
        val proven = v[12]
        assertThat(early.secondWave).isTrue()
        assertThat(SecondWaveGate.iobCapped(early, 6.0)).isTrue()
        assertThat(SecondWaveGate.iobCapped(early, 3.0)).isFalse()
        assertThat(SecondWaveGate.iobCapped(proven, 6.2)).isTrue()
        assertThat(SecondWaveGate.iobCapped(proven, 5.9)).isFalse()
        // The first wave is never capped by this rule.
        assertThat(v[3].secondWave).isFalse()
        assertThat(SecondWaveGate.iobCapped(v[3], 8.0)).isFalse()
    }
}
