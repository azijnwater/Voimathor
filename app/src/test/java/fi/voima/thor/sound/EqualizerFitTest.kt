package fi.voima.thor.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class EqualizerFitTest {
    private val ten = EqualizerFit(EQUALIZER_HZ)
    private val five = EqualizerFit(listOf(60, 230, 910, 3_600, 14_000))
    private val sliders = EQUALIZER_HZ.map { it.toDouble() }
    private val all = List(200) { 20 * 2.0.pow(it / 20.0) }

    /** How far what is heard lies from the curve, at the worst slider. */
    private fun EqualizerFit.worst(curve: List<Int>) =
        heard(levels(curve), sliders).zip(curve) { heard, db -> abs(heard - (db - curve.max())) }.max()

    @Test fun theOwnPresetsAreHeardAsTheyAreDrawn() {
        for (preset in EqualizerPreset.entries) {
            val curve = preset.curve ?: continue
            assertTrue("$preset is off by ${ten.worst(curve)}", ten.worst(curve) < 1.0)
        }
    }

    /** A boost above full level would crackle, whatever the engine does about it. */
    @Test fun noCurveGoesAboveFullLevel() {
        val spikes = EQUALIZER_HZ.indices.flatMap { at -> listOf(10, -10).map { db -> FLAT.toMutableList().also { it[at] = db } } }
        val zigzag = EQUALIZER_HZ.indices.map { if (it % 2 == 0) 10 else -10 }
        for (curve in EqualizerPreset.entries.mapNotNull { it.curve } + spikes + listOf(zigzag, FLAT.map { 10 }, FLAT.map { -10 })) {
            for (fit in listOf(ten, five)) {
                val levels = fit.levels(curve)
                assertTrue("$curve: $levels", levels.all { it in -15..0 })
                assertTrue("$curve", fit.heard(levels, all).max() < 0.01)
            }
        }
    }

    /** All sliders at the same height change nothing: the volume keys are for that. */
    @Test fun aLevelCurveIsFlat() {
        for (db in listOf(-10, 0, 10)) assertEquals(FLAT, ten.levels(FLAT.map { db }))
    }

    @Test fun aHigherSliderIsNeverSofterThanTheRest() {
        for (at in EQUALIZER_HZ.indices) {
            val heard = ten.heard(ten.levels(FLAT.toMutableList().also { it[at] = 10 }), sliders)
            assertTrue("${EQUALIZER_HZ[at]} Hz: $heard", heard[at] >= heard.max() - 0.01 && heard[at] - heard.min() > 3)
        }
    }

    @Test fun fiveBandsFollowThePresetsRoughly() {
        for (preset in EqualizerPreset.entries) preset.curve?.let { assertTrue("$preset ${five.worst(it)}", five.worst(it) < 3.0) }
    }

    @Test fun levelsOfAynsEqualizerBecomeACurve() {
        assertEquals(FLAT, ten.curve(FLAT))
        val curve = ten.curve(listOf(6, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        assertEquals(6, curve[0])
        assertEquals(curve[0], curve.max())
        assertTrue(ten.curve(FLAT.map { 15 }).all { it in -EQUALIZER_DB..EQUALIZER_DB })
        assertTrue(ten.curve(FLAT.map { -15 }).all { it in -EQUALIZER_DB..EQUALIZER_DB })
    }

    @Test fun onlyTenValuesWithinReachAreACurve() {
        assertEquals(listOf(1, -2, 3, 4, 5, 6, 7, 8, 9, 10), parseCurve("1,-2,3,4,5,6,7,8,9,10"))
        for (bad in listOf(null, "", "1,2", "1,2,3,4,5,6,7,8,9,11", "1,2,3,4,5,6,7,8,9,x")) assertNull(parseCurve(bad))
    }
}
