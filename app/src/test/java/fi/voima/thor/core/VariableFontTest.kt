package fi.voima.thor.core

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.ResourceFont
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.ui.theme.Mono
import fi.voima.thor.ui.theme.Nunito
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VariableFontTest {
    /** The panel's semibold and the app's extra bold are the same Nunito: loaded in a row, the app's came out thin. */
    @OptIn(ExperimentalTextApi::class)
    @Test fun noTwoFontsShareTheirSettings() {
        val settings = (listOf(Nunito, Mono) + PanelFont.entries.mapNotNull { it.family })
            .flatMap { (it as FontListFontFamily).fonts }
            .map { (it as ResourceFont).variationSettings.settings.single().toVariationValue(null) }
        assertEquals("$settings", settings.size, settings.toSet().size)
    }
}
