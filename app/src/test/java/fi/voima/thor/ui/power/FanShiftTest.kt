package fi.voima.thor.ui.power

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import fi.voima.thor.ShotTheme
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** With Shift curve set, the Fan page says about the picked point what the fan does there. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h1400dp-xhdpi")
class FanShiftTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** The page with its second point picked, as it opens. */
    private fun show(shift: Int, vararg curve: FanPoint) {
        ShotTheme.apply()
        val core = VoimaPower.of(rule.activity)
        val state = core.state.value.copy(
            settings = PowerSettings(fanMode = FanMode.CUSTOM, fanStyle = FanStyle.CURVE, fanCurve = curve.toList(), fanShift = shift),
        )
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { FanPage(core, state) } } }
        settle()
    }

    private fun settle() = repeat(3) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
    }

    private fun press(text: String) {
        rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    private fun picture(name: String) {
        val shots = System.getenv("VOIMA_SHOTS") ?: return
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        File(shots).mkdirs()
        File(shots, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val stop = hasText("Stop", substring = true)

    @Test fun aPointAtOffStaysOffWithTheCurveShiftedUp() {
        show(30, FanPoint(40, 0), FanPoint(60, 0), FanPoint(90, 50))
        picture("fan_shift_off")
        rule.onNodeWithText("Point 2: 60°C → 0%").assertExists()
        press("Test 0%")
        rule.onNode(stop).assertDoesNotExist()
    }

    @Test fun aPointAtOffStaysOffWithTheCurveShiftedDown() {
        show(-10, FanPoint(40, 0), FanPoint(60, 0), FanPoint(90, 50))
        rule.onNodeWithText("Point 2: 60°C → 0%").assertExists()
        rule.onNodeWithText("Test 0%").assertExists()
    }

    @Test fun theTestOfAPointAtOffDoesNotSpinTheFanWithoutAShift() {
        show(0, FanPoint(40, 0), FanPoint(60, 0), FanPoint(90, 50))
        rule.onNodeWithText("Test 0%").assertExists()
    }

    @Test fun aPointThatSpinsTheFanIsTestedAtItsShiftedSpeedAndStopsFromAnyPoint() {
        show(10, FanPoint(40, 0), FanPoint(60, 50), FanPoint(90, 80))
        rule.onNodeWithText("Point 2: 60°C → 50% (shifted 60%)").assertExists()
        press("Test 60%")
        rule.onNode(stop).assertExists()
        press("P1 · 40°")
        rule.onNode(stop).performSemanticsAction(SemanticsActions.OnClick)
        settle()
        rule.onNode(stop).assertDoesNotExist()
    }
}
