package fi.voima.thor.lights

import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.core.helper.HelperStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the panel's tile and Lights dialog show for each state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LightsPanelTest {
    private val mine = Look(same = false, left = Rgb.parse("#00E6FF")!!, right = Rgb.parse("#3F6BFF")!!)
    private val myColours = Preset("mine", Presets.MY_COLOURS, mine)
    private val lit = Hardware(sticks = "1,1", colour = "#ff112233,#ff445566", brightness = "0.6")

    private fun state(
        manage: Boolean = true,
        look: Look = mine,
        presets: List<Preset> = listOf(myColours),
        hardware: Hardware = lit,
        charging: Boolean = false,
    ) = LightsState(
        supported = true,
        settings = LightsSettings(manage, look, presets),
        hardware = hardware,
        inEffect = InEffect.of(hardware.sticksOn, manage, charging, look),
        helper = HelperStatus.Up(1),
        problem = null,
    )

    private val LightsPanelState.chipNames get() = chips.map { it.label }

    @Test fun aMatchingPresetIsTheTitleAndTheMarkedChip() {
        val p = LightsPanel.panelOf(state())
        assertEquals("My colours", p.title)
        assertEquals("mine", p.selectedId)
        assertTrue(p.sticksOn)
        assertEquals(60, p.brightness)
        assertEquals(LightDot(0x00E6FF, 0x3F6BFF), p.preview)
        assertEquals(listOf("My colours", "Thor blue", "Ice", "Ember", "White", "Breathe", "Rainbow", "Battery"), p.chipNames)
    }

    @Test fun noMatchIsCustomLeadingAndMarked() {
        val look = Look(left = Rgb.parse("#123456")!!, right = Rgb.parse("#123456")!!)
        val p = LightsPanel.panelOf(state(look = look))
        assertEquals("Custom", p.title)
        assertEquals(LightsPanel.CUSTOM_ID, p.selectedId)
        assertEquals(LightChip(LightsPanel.CUSTOM_ID, "Custom", LightDot(0x123456, 0x123456)), p.chips.first())
        assertEquals(LightsPanelContract.MAX_CHIPS, p.chips.size)
        assertEquals("My colours", p.chips[1].label)
    }

    @Test fun manageOffShowsTheThorsOwnColoursAndMarksNothing() {
        val p = LightsPanel.panelOf(state(manage = false))
        assertEquals("Thor's own colours", p.title)
        assertNull(p.selectedId)
        assertEquals(LightDot(0x112233, 0x445566), p.preview)
        assertFalse(p.chips.any { it.id == LightsPanel.CUSTOM_ID })
        // A look matching no preset doesn't add Custom either: it isn't what the sticks show.
        assertFalse(LightsPanel.panelOf(state(manage = false, look = Look(effect = Effect.CYCLE, speed = Speed.FAST))).chips.any { it.id == LightsPanel.CUSTOM_ID })
    }

    @Test fun sticksOffIsLightsOffAndUnlit() {
        val p = LightsPanel.panelOf(state(hardware = lit.copy(sticks = "0,0")))
        assertEquals("Lights off", p.title)
        assertFalse(p.sticksOn)
        // The preset is still the one the sticks show once they are on.
        assertEquals("mine", p.selectedId)
    }

    @Test fun chargingBeatSaysCharging() {
        val p = LightsPanel.panelOf(state(look = mine.copy(whileCharging = ChargingRule.BEAT), presets = emptyList(), charging = true))
        assertEquals("Charging", p.title)
        assertEquals(LightDot(0xFF0000, 0x00FF00), p.preview)
    }

    @Test fun moreThanEightPresetsShowTheFirstEightAndAlwaysTheSelected() {
        val own = (1..10).map { n -> Preset("p$n", "Preset $n", Look(left = Rgb(n, 0, 0), right = Rgb(n, 0, 0))) }
        val first = LightsPanel.panelOf(state(look = own[0].look, presets = own))
        assertEquals((1..8).map { "Preset $it" }, first.chipNames)

        val tenth = LightsPanel.panelOf(state(look = own[9].look, presets = own))
        assertEquals((1..7).map { "Preset $it" } + "Preset 10", tenth.chipNames)
        assertEquals("p10", tenth.selectedId)

        val custom = LightsPanel.panelOf(state(look = Look(left = Rgb(99, 0, 0), right = Rgb(99, 0, 0)), presets = own))
        assertEquals(listOf("Custom") + (1..7).map { "Preset $it" }, custom.chipNames)
    }

    @Test fun effectsGetTheirOwnDots() {
        assertTrue(LightsPanel.dot(Look(effect = Effect.CYCLE)).rainbow)
        assertEquals(LightDot(0x0050FF, 0xA00000), LightsPanel.dot(Look(effect = Effect.TEMPERATURE)))
        // Same for both puts the left colour on both halves.
        assertEquals(LightDot(0x00E6FF, 0x00E6FF), LightsPanel.dot(mine.copy(same = true)))
    }
}
