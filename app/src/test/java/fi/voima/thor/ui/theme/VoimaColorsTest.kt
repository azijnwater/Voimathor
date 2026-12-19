package fi.voima.thor.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import fi.voima.thor.core.settings.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG contrast of the pairs each theme draws: text on every surface it sits on, marks on the page and cards. */
class VoimaColorsTest {
    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance().toDouble(), b.luminance().toDouble()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun VoimaColors.surfaces() = mapOf("surface" to surface, "raised" to raised, "sunken" to sunken, "lift" to lift)

    private fun assertAtLeast(min: Double, name: String, fg: Color, bgs: Map<String, Color>) {
        for ((bg, c) in bgs) {
            val ratio = contrast(fg, c)
            assertTrue("$name on $bg is %.2f:1, below %.1f:1".format(ratio, min), ratio >= min)
        }
    }

    @Test fun textAndMutedTextMeetAaOnEverySurfaceInBothThemes() {
        for (c in listOf(VoimaColors.Light, VoimaColors.Dark)) {
            assertAtLeast(4.5, "text", c.text, c.surfaces())
            assertAtLeast(4.5, "muted", c.muted, c.surfaces())
            assertAtLeast(4.5, "on-accent", c.onAccent, mapOf("accent fill" to c.accentFill, "error fill" to c.errorFill))
        }
    }

    @Test fun darkAccentAndStatusColoursReadAsTextOnThePageCardsAndWells() {
        val d = VoimaColors.Dark
        val bgs = d.surfaces() - "lift"
        assertAtLeast(4.5, "accent", d.accent, bgs)
        assertAtLeast(4.5, "error", d.error, bgs)
        assertAtLeast(4.5, "ok", d.ok, bgs)
        assertAtLeast(4.5, "warn", d.warn, bgs)
        for (tint in listOf(d.accent, d.hold, d.ok)) {
            assertAtLeast(4.5, "setup badge", tint, mapOf("tinted card" to tint.copy(alpha = 0.14f).compositeOver(d.raised)))
        }
    }

    @Test fun focusRingStandsOutOfTheCardsInBothThemes() {
        assertAtLeast(3.0, "light accent", VoimaColors.Light.accent, mapOf("raised" to VoimaColors.Light.raised))
        assertAtLeast(3.0, "dark accent", VoimaColors.Dark.accent, VoimaColors.Dark.surfaces())
    }

    @Test fun darkSurfacesAreGreysThatRiseWithElevation() {
        val d = VoimaColors.Dark
        val steps = listOf(d.surface, d.raised, d.sunken, d.lift).map { it.luminance() }
        assertEquals(steps.sorted(), steps)
        assertTrue("the page is not pure black", d.surface != Color.Black)
        assertTrue("text is not pure white", d.text != Color.White)
    }

    @Test fun themeChoiceFollowsTheSystemOnlyWhenAskedTo() {
        assertTrue(AppTheme.DARK.dark(systemDark = false))
        assertFalse(AppTheme.LIGHT.dark(systemDark = true))
        assertTrue(AppTheme.SYSTEM.dark(systemDark = true))
        assertFalse(AppTheme.SYSTEM.dark(systemDark = false))
        assertEquals(AppTheme.SYSTEM, AppTheme.parse(null))
        assertEquals(AppTheme.SYSTEM, AppTheme.parse("bogus"))
        assertEquals(AppTheme.DARK, AppTheme.parse("DARK"))
    }
}
