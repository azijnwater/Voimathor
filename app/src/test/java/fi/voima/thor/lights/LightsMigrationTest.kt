package fi.voima.thor.lights

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LightsMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun power(): SharedPreferences = context.getSharedPreferences("voima_power", Context.MODE_PRIVATE)
    private fun store() = LightsStore(context.getSharedPreferences(LightsStore.FILE, Context.MODE_PRIVATE))

    private val ice = Rgb(0, 0xE6, 0xFF)
    private val blue = Rgb(0x3F, 0x6B, 0xFF)
    private val owners = DeviceLights("#ff00E6FF,#ff3F6BFF", "1.0")
    private val ownersLook = Look(same = false, left = ice, right = blue)

    /** `voima_power` as power writes it. */
    private fun powerFile(mode: String, ledger: String? = null) = power().edit()
        .putString("lights", mode)
        .putInt("left_rgb", 0xFF0000)
        .putInt("left_brightness", 50)
        .putInt("right_rgb", 0x00FF00)
        .putInt("right_brightness", 100)
        .putString("mode", "AUTO")
        .apply { if (ledger != null) putString("ledger", ledger) }
        .commit()

    private fun migrate() = store().migrateOnce(power(), owners)!!

    @Test fun stockLeavesManageOffWithTheDevicesColours() {
        powerFile("STOCK")
        val moved = migrate()
        assertFalse(moved.settings.manage)
        assertEquals(ownersLook, moved.settings.look)
        assertTrue(moved.ledger.isEmpty)
        assertNull(moved.writeBrightness)
    }

    @Test fun noPowerFileIsLikeStock() {
        val moved = migrate()
        assertFalse(moved.settings.manage)
        assertEquals(ownersLook, moved.settings.look)
    }

    @Test fun batteryAndHeatBecomeManagedEffects() {
        val battery = LightsMigration.map(PowerLights("BATTERY"), owners).settings
        assertTrue(battery.manage)
        assertEquals(ownersLook.copy(effect = Effect.BATTERY), battery.look)
        val heat = LightsMigration.map(PowerLights("HEAT"), owners).settings
        assertTrue(heat.manage)
        assertEquals(Effect.TEMPERATURE, heat.look.effect)
    }

    @Test fun manualBakesTheOldBrightnessIntoEachColour() {
        powerFile("MANUAL")
        val s = migrate().settings
        assertTrue(s.manage)
        assertEquals(Look(Effect.STATIC, same = false, left = Rgb(128, 0, 0), right = Rgb(0, 255, 0)), s.look)
    }

    @Test fun manualWithEqualColoursIsSameForBoth() {
        val moved = LightsMigration.map(PowerLights("MANUAL", 0xFF0000, 100, 0xFF0000, 100), owners)
        assertEquals(Look(same = true, left = Rgb(255, 0, 0), right = Rgb(255, 0, 0)), moved.settings.look)
        val floor = LightsMigration.map(PowerLights("MANUAL", 0x3F6BFF, 0, null, null), owners)
        assertEquals("floor 10 %, power's default colour", Rgb(6, 11, 26), floor.settings.look.left)
        assertEquals(blue, floor.settings.look.right)
    }

    @Test fun myColoursIsMadeFromTheDeviceAndSelected() {
        powerFile("STOCK")
        val s = migrate().settings
        val mine = s.presets.single()
        assertEquals("My colours", mine.name)
        assertEquals(ownersLook, mine.look)
        assertFalse(mine.builtIn)
        assertEquals(mine, s.selected)
        assertEquals(s, store().value)
    }

    @Test fun myColoursIsTheOldManualLookWhenPowerRanManual() {
        // An older build's hand-back put back white before this start read the key.
        powerFile("MANUAL", """{"lights":{"enabled":"1,1","color":"#ffFFFFFF,#ffFFFFFF","brightness":"1.0"}}""")
        val moved = store().migrateOnce(power(), DeviceLights("#ffFFFFFF,#ffFFFFFF", "1.0"))!!
        val manual = Look(same = false, left = Rgb(128, 0, 0), right = Rgb(0, 255, 0))
        assertEquals(manual, moved.settings.presets.single().look)
        assertEquals(moved.settings.presets.single(), moved.settings.selected)
        assertEquals("the ledger keeps the colour from before power", "#ffFFFFFF,#ffFFFFFF", moved.ledger.colourBefore)
    }

    @Test fun myColoursIsTheColourFromBeforePowerWhenItsLedgerHasOne() {
        // Power's Battery left its green frame on the key.
        val moved = LightsMigration.map(PowerLights("BATTERY", ledger = PowerLightsEntry("#ff112233,#ff445566", "1.0")), DeviceLights("#ff00FF00,#ff00FF00", "1.0"))
        assertEquals(Look(same = false, left = Rgb(0x11, 0x22, 0x33), right = Rgb(0x44, 0x55, 0x66)), moved.settings.presets.single().look)
        assertEquals("#ff112233,#ff445566", moved.ledger.colourBefore)
    }

    @Test fun equalDeviceColoursMakeMyColoursSameForBoth() {
        val moved = LightsMigration.map(PowerLights(), DeviceLights("#ff3F6BFF,#ff3F6BFF", "1.0"))
        assertEquals(Look(same = true, left = blue, right = blue), moved.settings.presets.single().look)
    }

    @Test fun anUnparseableColourKeyGivesThorBlue() {
        for (colour in listOf(null, "", "garbage", "#ff00E6FF")) {
            val moved = LightsMigration.map(PowerLights(), DeviceLights(colour, "1.0"))
            assertEquals(colour.toString(), Look(), moved.settings.look)
            assertEquals(Look(), moved.settings.presets.single().look)
        }
    }

    @Test fun powersLedgerColourBecomesLightsLedgerAndBrightnessIsWrittenBack() {
        powerFile("BATTERY", """{"governors":{},"frames":[],"lights":{"enabled":"1,1","color":"#ffFFFFFF,#ffFFFFFF","brightness":"0.6"},"offline":[]}""")
        val moved = migrate()
        assertEquals(LightsLedger(colourRecorded = true, colourBefore = "#ffFFFFFF,#ffFFFFFF"), moved.ledger)
        assertEquals(moved.ledger, store().ledger)
        assertEquals("0.6", moved.writeBrightness)
        assertTrue(moved.log, moved.log.contains("brightness back to 0.6"))
    }

    @Test fun anEqualBrightnessIsNotWrittenBack() {
        val moved = LightsMigration.map(PowerLights("BATTERY", ledger = PowerLightsEntry("#ff000000,#ff000000", "1")), owners)
        assertNull(moved.writeBrightness)
        assertEquals("#ff000000,#ff000000", moved.ledger.colourBefore)
    }

    @Test fun aPowerLedgerWithoutLightsLeavesLightsLedgerEmpty() {
        powerFile("BATTERY", """{"governors":{"0":"walt"},"frames":[],"fanDriven":true,"offline":[]}""")
        val moved = migrate()
        assertTrue(moved.ledger.isEmpty)
        assertNull(moved.writeBrightness)
    }

    @Test fun itRunsOnceAndNeverWritesPower() {
        powerFile("MANUAL")
        val before = power().all.toMap()
        migrate()
        assertNull(store().migrateOnce(power(), DeviceLights("#ffFFFFFF,#ffFFFFFF", "1.0")))
        assertEquals(before, power().all)
        assertEquals(Effect.STATIC, store().value.look.effect)
        assertEquals(Rgb(128, 0, 0), store().value.look.left)
    }
}
