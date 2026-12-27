package fi.voima.thor

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.lights.FakeLightsSystem
import fi.voima.thor.lights.LightSettings
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.lights.Preset
import fi.voima.thor.lights.Presets
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Scales
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.ui.setup.LightsStep
import fi.voima.thor.ui.setup.StepUndo
import fi.voima.thor.ui.setup.lightsChoice
import fi.voima.thor.ui.setup.stepPresets
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The wizard's Lights step on the lights fakes, before setup is finished. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class LightsStepUiTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val undo = StepUndo()

    @After fun tearDown() {
        LightsUiFakes.uninstall()
        PanelRuntime.get(ctx).setSetupCompanion(SetupCompanionState(active = false))
    }

    /** A fresh setup: lights not started, Manage lights off, the Thor showing its own colours. */
    private fun fresh(manage: Boolean = false, setupDone: Boolean = false, sticks: String = "1,1") =
        LightsUiFakes.install(ctx, started = false, manage = manage, setupDone = setupDone).also {
            it.sys.keys[LightSettings.KEY_ENABLED] = sticks
            it.core.refresh()
        }

    private fun show(dualScreenLive: Boolean = false) {
        rule.setContent { VoimaTheme { LightsStep(undo, dualScreenLive) } }
        rule.waitForIdle()
    }

    private fun tap(text: String) {
        rule.onNodeWithText(text).performClick()
        rule.waitForIdle()
    }

    private val ember = Presets.BUILT_INS.first { it.name == "Ember" }.look

    @Test fun noPresetIsSelectedWhileManageLightsIsOffAndNothingRunsUntilAChange() {
        val lights = fresh()
        show()
        rule.onNodeWithText("My colors").assertIsNotSelected()
        rule.onNodeWithText("Ember").assertIsNotSelected()
        rule.onNodeWithText("Your sticks change as you pick.").assertExists()
        // Sticks were on when the step opened: no Sticks row.
        rule.onNodeWithText("Sticks").assertDoesNotExist()
        rule.runOnIdle {
            assertFalse(lights.core.started)
            assertEquals(emptyList<String>(), lights.sys.log)
        }
    }

    @Test fun aChipTurnsManageLightsOnAndSendsTheLookBeforeSetupIsFinished() {
        val lights = fresh()
        show()
        tap("Ember")
        rule.onNodeWithText("Ember").assertIsSelected()
        rule.runOnIdle {
            assertTrue(lights.settings.manage)
            assertTrue(lights.settings.look.shows(ember))
            assertTrue(lights.sys.log.toString(), lights.sys.log.any { it.startsWith("look STATIC #ffFF5A00,#ffFF1E00") })
            assertEquals("Ember", lightsChoice(lights.core.state.value))
        }
    }

    @Test fun skipPutsBackWhatTheStepFoundAndHandsBackWhenManageLightsWasOff() {
        val lights = fresh()
        show()
        rule.onNodeWithText("Brightness").requestFocus()
        repeat(6) { rule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }; rule.waitForIdle() }
        tap("Ember")
        // The player's frames, as the helper writes them.
        lights.sys.keys[LightSettings.KEY_COLOR] = "#ffFF5A00,#ffFF1E00"
        rule.runOnIdle {
            assertEquals("0.7", lights.sys.keys[LightSettings.KEY_BRIGHTNESS])
            assertEquals(FakeLightsSystem.OWNER, lights.core.store.ledger.colourBefore)
            undo.undo()
        }
        rule.runOnIdle {
            assertFalse(lights.settings.manage)
            assertEquals(LightsUiFakes.MINE, lights.settings.look)
            assertEquals("1.0", lights.sys.keys[LightSettings.KEY_BRIGHTNESS])
            assertEquals(FakeLightsSystem.OWNER, lights.sys.keys[LightSettings.KEY_COLOR])
            assertTrue(lights.core.store.ledger.isEmpty)
        }
    }

    @Test fun skipKeepsManagingWhenManageLightsWasOn() {
        val lights = fresh(manage = true, setupDone = true)
        lights.core.start()
        show()
        rule.onNodeWithText("My colors").assertIsSelected()
        tap("Ember")
        rule.runOnIdle { undo.undo() }
        rule.runOnIdle {
            assertTrue(lights.settings.manage)
            assertEquals(LightsUiFakes.MINE, lights.settings.look)
            assertEquals("My colors", lightsChoice(lights.core.state.value))
            assertTrue(lights.sys.log.last { it.startsWith("look ") }.startsWith("look STATIC #ff00E6FF,#ff3F6BFF"))
        }
    }

    @Test fun aSticksRowShowsOnlyWhenTheSticksWereOffAtTheStart() {
        val lights = fresh(sticks = "0,0")
        show()
        tap("Sticks")
        rule.runOnIdle { assertEquals("1,1", lights.sys.keys[LightSettings.KEY_ENABLED]) }
        // It stays after the sticks come on, so focus never jumps.
        rule.onNodeWithText("Sticks").assertExists()
    }

    /** The colours of the rings on the bottom screen, left and right. */
    private fun rings(): Pair<Rgb, Rgb> =
        PanelRuntime.get(ctx).setupCompanion.value.let { Rgb.of(it.stickLeftArgb) to Rgb.of(it.stickRightArgb) }

    @Suppress("DEPRECATION")
    private fun batteryAt(level: Int) = ctx.sendStickyBroadcast(
        Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100),
    )

    @Test fun theBottomScreenShowsTheColoursOfAPresetWithoutItsOwn() {
        batteryAt(40)
        fresh()
        show(dualScreenLive = true)
        tap("Ember")
        rule.runOnIdle { assertEquals(ember.left to ember.right, rings()) }
        tap("Battery")
        rule.runOnIdle { assertEquals(Scales.battery(40) to Scales.battery(40), rings()) }
        tap("Rainbow")
        rule.runOnIdle { assertEquals(Scales.RED to Scales.RED, rings()) }
    }

    @Test fun theBottomScreenShowsALowBatteryAtFull() {
        batteryAt(10)
        fresh()
        show(dualScreenLive = true)
        tap("Battery")
        rule.runOnIdle { assertEquals(Scales.battery(10) to Scales.battery(10), rings()) }
    }

    @Test fun theBottomScreenShowsOneColourForBothSticks() {
        val lights = fresh(manage = true, setupDone = true)
        lights.core.start()
        lights.core.setLeft(Scales.BLUE)
        lights.core.setRight(Scales.RED)
        lights.core.setColours(same = true)
        show(dualScreenLive = true)
        rule.runOnIdle { assertEquals(Scales.BLUE to Scales.BLUE, rings()) }
    }

    @Test fun aLookTheChipsDontOfferLeadsSelected() {
        val lights = fresh(manage = true, setupDone = true)
        lights.core.start()
        // Breathe animates the preview; hold the clock so Compose can idle.
        rule.mainClock.autoAdvance = false
        lights.core.pick("builtin:breathe")
        show()
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText("Breathe").assertIsSelected()
        lights.core.setLeft(Rgb(1, 2, 3))
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText("Custom").assertIsSelected()
        rule.onNodeWithText("Breathe").assertDoesNotExist()
        rule.runOnIdle { assertEquals("Custom", lightsChoice(lights.core.state.value)) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LightsStepPresetsTest {
    @Test fun ownerPresetsPushBuiltInsOffTheEnd() {
        val all = { own: Int -> Presets.all(List(own) { Preset("o$it", "Mine $it", LightsUiFakes.MINE) }) }
        assertEquals(
            listOf("Mine 0", "Thor blue", "Ice", "Ember", "White", "Rainbow", "Battery"),
            stepPresets(all(1)).map { it.name },
        )
        assertEquals(listOf("Mine 0", "Mine 1", "Mine 2", "Mine 3", "Thor blue", "Ice", "Ember"), stepPresets(all(4)).map { it.name })
        assertEquals(7, stepPresets(all(12)).size)
        assertTrue(stepPresets(all(12)).none { it.builtIn })
    }
}
