package fi.voima.thor.lights

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LightsStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun prefs() = context.getSharedPreferences(LightsStore.FILE, Context.MODE_PRIVATE)
    private fun store() = LightsStore(prefs())
    private val red = Rgb(255, 0, 0)
    private val green = Rgb(0, 255, 0)

    @Test fun freshStoreHasSectionThreesDefaults() {
        val s = store().value
        assertEquals(LightsSettings(), s)
        assertFalse(s.manage)
        assertEquals(Look(Effect.STATIC, same = true, speed = Speed.MEDIUM, whileCharging = ChargingRule.KEEP), s.look)
        assertTrue(store().ledger.isEmpty)
    }

    @Test fun everySetterPersists() {
        val store = store()
        store.setManage(true)
        store.setEffect(Effect.BREATHE)
        store.setColours(same = false)
        store.setLeft(red)
        store.setRight(green)
        store.setSpeed(Speed.FAST)
        store.setWhileCharging(ChargingRule.BEAT)
        val saved = store.saveAsPreset()!!
        val expected = LightsSettings(
            manage = true,
            look = Look(Effect.BREATHE, same = false, left = red, right = green, speed = Speed.FAST, whileCharging = ChargingRule.BEAT),
            presets = listOf(saved),
        )
        assertEquals(expected, store.value)
        assertEquals(expected, store().value)
    }

    @Test fun schemaOnesOtherChargingRuleBecomesBeatOnce() {
        val earlierName = "EARLIER_NAME"
        val presets = """[{"id":"a","name":"A","effect":"CYCLE","while_charging":"$earlierName"},""" +
            """{"id":"b","name":"B","effect":"STATIC","while_charging":"KEEP"}]"""
        prefs().edit().putInt("schema", 1).putString("while_charging", earlierName).putString("presets", presets).commit()

        val s = store().value
        assertEquals(ChargingRule.BEAT, s.look.whileCharging)
        assertEquals(listOf(ChargingRule.BEAT, ChargingRule.KEEP), s.presets.map { it.look.whileCharging })
        assertEquals(ChargingRule.BEAT.name, prefs().getString("while_charging", null))
        assertFalse(earlierName in prefs().getString("presets", null)!!)
        assertEquals(2, prefs().getInt("schema", 0))

        // Once: a later rule is kept as stored.
        store().setWhileCharging(ChargingRule.KEEP)
        assertEquals(ChargingRule.KEEP, store().value.look.whileCharging)
    }

    @Test fun dynamicStaysAndABuildFromBeforeItReadsAuto() {
        val s = store()
        s.setEffect(Effect.SCREEN)
        s.setScreenArea(ScreenArea.DYNAMIC)
        val saved = s.saveAsPreset()!!
        assertEquals(ScreenArea.DYNAMIC, store().value.look.screenArea)
        assertEquals(ScreenArea.DYNAMIC, store().value.presets.first { it.id == saved.id }.look.screenArea)
        assertFalse(prefs().getBoolean("screen_custom", true))
        // What that build writes when the player picks Custom there.
        prefs().edit().putBoolean("screen_custom", true).commit()
        assertEquals(ScreenArea.CUSTOM, store().value.look.screenArea)
    }

    @Test fun aFreshStoreStaysUnwrittenSoPowersLightsCanMoveOver() {
        store()
        assertFalse(prefs().contains("schema"))
    }

    @Test fun sameForBothKeepsTheRightColour() {
        val store = store()
        store.setColours(same = false)
        store.setRight(green)
        store.setColours(same = true)
        assertEquals(StickPair(Look.THOR_BLUE, Look.THOR_BLUE), store.value.look.colours)
        store.setColours(same = false)
        assertEquals(green, store.value.look.colours.right)
    }

    @Test fun pickingAPresetCopiesItsLookAndTurnsManageOn() {
        val store = store()
        assertTrue(store.pick("builtin:ember"))
        assertTrue(store.value.manage)
        assertEquals("Ember", store.value.selected?.name)
        assertFalse(store.pick("nope"))
    }

    @Test fun editingAfterAPickChangesOnlyTheGlobalLookAndShowsCustom() {
        val store = store()
        store.pick("builtin:ice")
        store.setLeft(red)
        assertNull(store.value.selected)
        assertEquals(Rgb(0, 0xE6, 0xFF), Presets.BUILT_INS.first { it.name == "Ice" }.look.left)
    }

    @Test fun saveAsPresetStopsAtTwelve() {
        val store = store()
        repeat(Presets.MAX_OWN) { i ->
            store.setLeft(Rgb(i, 0, 0))
            assertNotNull(store.saveAsPreset())
        }
        assertNull(store.saveAsPreset())
        assertEquals(Presets.MAX_OWN, store.value.presets.size)
        assertEquals((1..12).map { "Preset $it" }, store.value.presets.map { it.name })
        store.delete(store.value.presets[4].id)
        assertEquals("Preset 5", store.saveAsPreset()?.name)
    }

    @Test fun ownerPresetsRenameAndDeleteButBuiltInsDont() {
        val store = store()
        val mine = store.saveAsPreset()!!
        store.rename(mine.id, "  Night  ")
        store.rename(mine.id, "   ")
        assertEquals("Night", store.value.presets.single().name)
        store.rename("builtin:ice", "Frost")
        store.delete("builtin:ice")
        assertEquals("Ice", Presets.all(store.value.presets)[2].name)
        store.delete(mine.id)
        assertTrue(store().value.presets.isEmpty())
    }

    @Test fun ownerPresetsComeFirstAndMatchFirst() {
        val store = store()
        val mine = store.saveAsPreset()!!
        assertEquals(mine, store.value.selected)
        assertEquals(mine, Presets.all(store.value.presets).first())
    }

    @Test fun theLedgerPersistsAndTheFirstRecordWins() {
        val store = store()
        store.editLedger { it.colour("#ff00E6FF,#ff3F6BFF") }
        store.editLedger { it.colour("#ffFFFFFF,#ffFFFFFF") }
        assertEquals(LightsLedger(true, "#ff00E6FF,#ff3F6BFF"), store().ledger)
        store.editLedger { it.handedBack() }
        assertTrue(store().ledger.isEmpty)
    }

    @Test fun anAbsentColourKeyIsRecordedAsAbsent() {
        val store = store()
        store.editLedger { it.colour(null) }
        assertEquals(LightsLedger(colourRecorded = true, colourBefore = null), store().ledger)
        assertFalse(store().ledger.isEmpty)
    }

    @Test fun unreadablePresetsAreSkipped() {
        assertEquals(emptyList<Preset>(), LightsStore.presets("not json"))
        val presets = listOf(Preset("a", "A", Look(effect = Effect.CYCLE, speed = Speed.SLOW)), Preset("b", "B", Look(same = false, left = red, right = green)))
        assertEquals(presets, LightsStore.presets(LightsStore.presetsJson(presets)))
        assertEquals(presets.take(1), LightsStore.presets("""[{"name":"no id"},${LightsStore.presetsJson(presets.take(1)).trim('[', ']')}]"""))
    }

    /** Stored in English on every install since the first one; shown in the app's language, and never stored in it. */
    @Test fun theMovedColoursAreNamedInTheAppsLanguage() {
        val own = listOf(Preset("a", "My colours", Look()), Preset("b", "Mine", Look()))
        androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.RuntimeEnvironment.setQualifiers("+zh-rCN")
        fi.voima.thor.core.Words.recheck()
        assertEquals(listOf("我的颜色", "Mine"), own.map { it.name })
        assertEquals(own, LightsStore.presets(LightsStore.presetsJson(own)))
        org.robolectric.RuntimeEnvironment.setQualifiers("+en")
        fi.voima.thor.core.Words.recheck()
        assertEquals(listOf("My colors", "Mine"), LightsStore.presets(LightsStore.presetsJson(own)).map { it.name })
    }
}
