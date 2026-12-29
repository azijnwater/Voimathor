package fi.voima.thor.lights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LookTest {
    private val red = Rgb(255, 0, 0)
    private val green = Rgb(0, 255, 0)

    @Test fun aTypedColourHasSixDigitsOrThree() {
        val orange = Rgb(0xFF, 0x55, 0x00)
        listOf("#FF5500", "ff5500", " #f50 ", "F50").forEach { assertEquals(it, orange, Rgb.typed(it)) }
        listOf("", "#", "F5", "FF55", "FF550", "FFFF5500", "##F50", "G50", "-50", "orange").forEach { assertNull(it, Rgb.typed(it)) }
    }

    @Test fun rgbParsesBothFormsAndWritesUpperCase() {
        assertEquals(Rgb(0x3F, 0x6B, 0xFF), Rgb.parse("#ff3f6bff"))
        assertEquals(Rgb(0x3F, 0x6B, 0xFF), Rgb.parse("#3F6BFF"))
        assertNull(Rgb.parse("#3F6B"))
        assertNull(Rgb.parse("blue"))
        assertNull(Rgb.parse("#-12345"))
        assertNull(Rgb.parse("#+12345"))
        assertNull(Rgb.parse("#ZZ123456"))
        assertEquals("#3F6BFF", Rgb(0x3F, 0x6B, 0xFF).hex)
        assertEquals("#ff3F6BFF", Rgb(0x3F, 0x6B, 0xFF).argb)
    }

    @Test fun stickPairReadsTheColourKey() {
        assertEquals(StickPair(Rgb(0, 0xE6, 0xFF), Rgb(0x3F, 0x6B, 0xFF)), StickPair.parse("#ff00E6FF,#ff3F6BFF"))
        assertEquals("#ff00E6FF,#ff3F6BFF", StickPair(Rgb(0, 0xE6, 0xFF), Rgb(0x3F, 0x6B, 0xFF)).keyValue)
        assertNull(StickPair.parse("#ff00E6FF"))
        assertNull(StickPair.parse("garbage,#ff3F6BFF"))
        assertNull(StickPair.parse(null))
    }

    @Test fun hsvGivesTheWheel() {
        assertEquals(red, Rgb.hsv(0.0, 1.0, 1.0))
        assertEquals(green, Rgb.hsv(120.0, 1.0, 1.0))
        assertEquals(Rgb(0, 0, 255), Rgb.hsv(240.0, 1.0, 1.0))
        assertEquals(red, Rgb.hsv(360.0, 1.0, 1.0))
        assertEquals(Rgb(255, 255, 255), Rgb.hsv(200.0, 0.0, 1.0))
    }

    @Test fun sameForBothPutsTheLeftColourOnBothAndKeepsTheRight() {
        val look = Look(same = true, left = red, right = green)
        assertEquals(StickPair(red, red), look.colours)
        assertEquals(StickPair(red, green), look.copy(same = false).colours)
    }

    @Test fun matchingIgnoresTheRightColourWhileSame() {
        assertTrue(Look(same = true, left = red, right = green).shows(Look(same = true, left = red, right = red)))
        assertFalse(Look(same = false, left = red, right = green).shows(Look(same = false, left = red, right = red)))
    }

    @Test fun matchingIgnoresTheSpeedWhereItIsNotUsed() {
        for (effect in listOf(Effect.STATIC, Effect.BATTERY, Effect.TEMPERATURE)) {
            assertTrue(effect.name, Look(effect = effect, speed = Speed.SLOW).shows(Look(effect = effect, speed = Speed.FAST)))
        }
        for (effect in listOf(Effect.BREATHE, Effect.CYCLE)) {
            assertFalse(effect.name, Look(effect = effect, speed = Speed.SLOW).shows(Look(effect = effect, speed = Speed.FAST)))
        }
    }

    @Test fun matchingIgnoresTheColoursWhereTheyAreNotShown() {
        for (effect in listOf(Effect.CYCLE, Effect.BATTERY, Effect.TEMPERATURE)) {
            assertTrue(effect.name, Look(effect = effect, same = false, left = red, right = green).shows(Look(effect = effect)))
        }
        assertFalse(Look(effect = Effect.BREATHE, left = red, right = red).shows(Look(effect = Effect.BREATHE)))
    }

    @Test fun matchingComparesWhileCharging() {
        assertFalse(Look().shows(Look(whileCharging = ChargingRule.BEAT)))
    }

    @Test fun selectedIsTheFirstMatchOwnerPresetsFirstAndNullIsCustom() {
        val mine = Preset("a", "Mine", Look(left = Look.THOR_BLUE, right = Look.THOR_BLUE))
        assertEquals(mine, Presets.selected(listOf(mine), Look()))
        assertEquals("Thor blue", Presets.selected(emptyList(), Look())?.name)
        assertEquals("Rainbow", Presets.selected(emptyList(), Look(effect = Effect.CYCLE, left = red, speed = Speed.MEDIUM))?.name)
        assertNull(Presets.selected(emptyList(), Look(effect = Effect.CYCLE, speed = Speed.FAST)))
        assertNull(Presets.selected(emptyList(), Look(left = red, right = red)))
    }

    @Test fun builtInsAreInTheSpecsOrderAndKeepTheLook() {
        assertEquals(
            listOf("Thor blue", "Ice", "Ember", "White", "Breathe", "Rainbow", "Battery", "Temperature"),
            Presets.BUILT_INS.map { it.name },
        )
        assertTrue(Presets.BUILT_INS.all { it.builtIn && it.look.whileCharging == ChargingRule.KEEP })
        assertEquals(StickPair(Rgb(0xFF, 0x5A, 0), Rgb(0xFF, 0x1E, 0)), Presets.BUILT_INS[2].look.colours)
    }

    @Test fun pickingAnEffectWithoutColoursKeepsTheColours() {
        val mine = Look(same = false, left = red, right = green)
        val rainbow = Presets.BUILT_INS.first { it.name == "Rainbow" }.look
        assertEquals(Look(effect = Effect.CYCLE, same = false, left = red, right = green), mine.picking(rainbow))
        val ember = Presets.BUILT_INS.first { it.name == "Ember" }.look
        assertEquals(ember, mine.picking(ember))
    }

    @Test fun nextNameTakesTheLowestFreeNumber() {
        assertEquals("Preset 1", Presets.nextName(emptyList()))
        val own = listOf(Preset("a", "Preset 1", Look()), Preset("b", "Preset 3", Look()))
        assertEquals("Preset 2", Presets.nextName(own))
    }
}
