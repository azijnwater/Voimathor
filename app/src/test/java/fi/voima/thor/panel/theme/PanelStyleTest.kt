package fi.voima.thor.panel.theme

import org.junit.Assert.assertEquals
import org.junit.Test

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

    @Test
    fun unknownIdsFallBackToAynStyle() {
        assertEquals(PanelStyle.AYN, PanelStyle.fromId(99))
        assertEquals(PanelStyle.VOIMA, PanelStyle.fromId(PanelStyle.VOIMA.id))
    }
}
