package fi.voima.thor.ui

import fi.voima.thor.core.settings.ButtonLook
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.ui.components.FaceButtons
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FaceButtonsTest {
    private fun names(look: ButtonLook, style: ControllerStyle) =
        listOf(FaceButtons.A, FaceButtons.B, FaceButtons.X, FaceButtons.Y).joinToString("") { FaceButtons(look, style).name(it) }

    @Test fun `each button is named by what is printed where it sits`() {
        assertEquals("ABXY", names(ButtonLook.NINTENDO, ControllerStyle.ODIN))
        assertEquals("BAYX", names(ButtonLook.NINTENDO, ControllerStyle.XBOX))
        assertEquals("ABXY", names(ButtonLook.XBOX, ControllerStyle.XBOX))
        assertEquals("BAYX", names(ButtonLook.XBOX, ControllerStyle.ODIN))
        assertEquals("✕○□△", names(ButtonLook.PLAYSTATION, ControllerStyle.XBOX))
        assertEquals("○✕△□", names(ButtonLook.PLAYSTATION, ControllerStyle.ODIN))
    }

    @Test fun `the other buttons keep the Thor's names`() {
        assertEquals("✕ + L1 + Select", FaceButtons(ButtonLook.PLAYSTATION, ControllerStyle.XBOX).label(setOf(314, 310, 304)))
    }
}
