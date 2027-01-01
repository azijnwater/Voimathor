package fi.voima.thor.ui.power

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.engine.FanProfiles
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.timeToGoWrong
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.waitUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A stepper waits for a rest before it saves, and L1, R1 and Back leave its page faster than that. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PendingChangeTest {
    @get:Rule val rule = createComposeRule()
    private var stored by mutableStateOf(100)
    private var shown by mutableStateOf(true)
    private val saves = mutableListOf<Int>()
    private lateinit var stepper: MutableState<Int>

    private fun open() {
        rule.mainClock.autoAdvance = false
        rule.setContent { if (shown) stepper = rememberDebounced(stored) { saves += it; stored = it } }
        rule.mainClock.advanceTimeByFrame()
    }

    private fun change(block: () -> Unit) {
        rule.runOnUiThread(block)
        repeat(3) {
            rule.waitForIdle()
            rule.mainClock.advanceTimeByFrame()
        }
    }

    private fun step(to: Int) = change { stepper.value = to }
    private fun leave() = change { shown = false }

    @Test fun leavingBeforeItRestsSavesTheLastStep() {
        open()
        step(110)
        step(120)
        assertEquals(emptyList<Int>(), saves)
        leave()
        assertEquals(listOf(120), saves)
    }

    @Test fun aRestedOrUntouchedValueIsNotSavedAgain() {
        open()
        step(110)
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(110), saves)
        leave()
        assertEquals(listOf(110), saves)

        change { shown = true }
        leave()
        assertEquals(listOf(110), saves)
    }

    @Test fun leavingTheFanPageKeepsTheCurveJustPicked() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        VoimaSettings.get(ctx).update { it.copy(advancedSettings = true) }
        val core = VoimaPower.of(ctx)
        core.setFanMode(FanMode.CUSTOM)
        core.setFanStyle(FanStyle.CURVE)
        core.setFanCurve(FanProfiles.BALANCED_CURVE)
        // The core publishes its state from a thread of its own, with the curve rounded to its steps, so the curves
        // are told apart by where they start: Quiet at 0 %, Balanced at 20 %.
        fun startsAt() = core.state.value.settings.fanCurve.first().percent
        waitUntil("Balanced") { startsAt() == 20 }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val st by core.state.collectAsState()
            VoimaTheme { if (shown) Column(Modifier.verticalScroll(rememberScrollState())) { FanPage(core, st) } }
        }
        change { }
        // The profile chip comes first, then the curve's starting point, then the panel's Fan menu.
        rule.onAllNodesWithText("Quiet")[1].performSemanticsAction(SemanticsActions.OnClick)
        change { }
        timeToGoWrong(100)
        assertEquals("still resting", 20, startsAt())
        leave()

        waitUntil("the curve that was picked") { startsAt() == 0 }
        assertEquals(FanMode.CUSTOM, core.state.value.settings.fanMode)
        core.setFanMode(null)
    }

    /** Cut at 95 °C the preset would end at 45 %. */
    @Test fun customFromBalancedKeepsTheSteepEnd() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        VoimaSettings.get(ctx).update { it.copy(advancedSettings = true) }
        val core = VoimaPower.of(ctx)
        core.setFanCurve(FanProfiles.QUIET_CURVE)
        core.setFanMode(FanMode.BALANCED)
        waitUntil("Balanced") { core.state.value.settings.fanMode == FanMode.BALANCED }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val st by core.state.collectAsState()
            VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { FanPage(core, st) } }
        }
        change { }
        rule.onNodeWithText("Make my own from this").performSemanticsAction(SemanticsActions.OnClick)
        waitUntil("Custom") { core.state.value.settings.fanMode == FanMode.CUSTOM }
        assertEquals(PowerSettings.DEFAULT_CURVE, core.state.value.settings.fanCurve)
        core.setFanMode(null)
    }

    /** The stored curve doesn't change then, so nothing else corrects what the page shows. */
    @Test fun aReadyMadeCurvePickedAgainShowsWhatIsStored() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        VoimaSettings.get(ctx).update { it.copy(advancedSettings = true) }
        val core = VoimaPower.of(ctx)
        core.setFanMode(FanMode.CUSTOM)
        core.setFanStyle(FanStyle.CURVE)
        core.setFanCurve(PowerSettings.DEFAULT_CURVE)
        rule.waitUntil(3_000) { core.state.value.settings.fanCurve.let { it.first().percent == 20 && it.size == 6 } }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val st by core.state.collectAsState()
            VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { FanPage(core, st) } }
        }
        change { }
        rule.onAllNodesWithText("P6 · 95°").assertCountEquals(1)
        rule.onAllNodesWithText("Balanced")[1].performSemanticsAction(SemanticsActions.OnClick)
        change { }
        rule.mainClock.advanceTimeBy(1_000)
        change { }
        rule.onAllNodesWithText("102°", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("P6 · 95°").assertCountEquals(1)
        core.setFanMode(null)
    }
}
