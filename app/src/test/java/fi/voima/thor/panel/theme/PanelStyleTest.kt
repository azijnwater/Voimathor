package fi.voima.thor.panel.theme

import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelStyleTest {
    @Test
    fun voimaStyleUsesSentenceCaseButKeepsNamesAcronymsAndUnits() {
        assertEquals("Stick lights", PanelStyle.VOIMA.label("Stick Lights"))
        assertEquals("Turn off screen", PanelStyle.VOIMA.label("Turn Off Screen"))
        assertEquals("60 Hz", PanelStyle.VOIMA.label("60 Hz"))
        assertEquals("Thor's own", PanelStyle.VOIMA.label("Thor's Own"))
        assertEquals("Hold AYN for FPS", PanelStyle.VOIMA.label("Hold AYN For FPS"))
        assertEquals("Wi-Fi", PanelStyle.VOIMA.label("Wi-Fi"))
    }

    @Test
    fun aynStyleLeavesLabelsAlone() {
        assertEquals("Stick Lights", PanelStyle.AYN.label("Stick Lights"))
    }

    /** Capitals inside a sentence are right in German, and a capital on every word is English only. */
    @Test
    fun otherLanguagesKeepTheirCapitals() {
        AppLanguage.pick(ApplicationProvider.getApplicationContext(), AppLanguage.CHINESE)
        try {
            assertEquals("Licht der Sticks", PanelStyle.VOIMA.label("Licht der Sticks"))
            assertEquals("Oscuro clásico", PanelStyle.titleCase("Oscuro clásico"))
        } finally {
            AppLanguage.pick(ApplicationProvider.getApplicationContext(), AppLanguage.SYSTEM)
        }
        assertEquals("Stick lights", PanelStyle.VOIMA.label("Stick Lights"))
        assertEquals("Stock Dark", PanelStyle.titleCase("Stock dark"))
    }

    @Test
    fun unknownIdsFallBackToAynStyle() {
        assertEquals(PanelStyle.AYN, PanelStyle.fromId(99))
        assertEquals(PanelStyle.VOIMA, PanelStyle.fromId(PanelStyle.VOIMA.id))
    }
}
