package fi.voima.thor.ui.power

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import fi.voima.thor.ShotTheme
import fi.voima.thor.power.engine.FanProfiles
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.ui.theme.LocalVoimaColors
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every dot of the fan curve lies on its line. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xhdpi")
class FanGraphTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var bounds = Rect.Zero
    private var accent = 0
    private var selected = -1
    private var points by mutableStateOf(emptyList<FanPoint>())

    /** The graph over [curve], with touches changing its points as on the Fan page. */
    private fun show(curve: List<FanPoint>, interactive: Boolean = false, shift: Int = 0) {
        points = curve
        ShotTheme.apply()
        rule.setContent {
            VoimaTheme {
                accent = LocalVoimaColors.current.accent.toArgb()
                Box(Modifier.testTag("graph").onGloballyPositioned { bounds = it.boundsInWindow() }) {
                    InteractiveCurveGraph(
                        points = points, shift = shift, selectedIndex = -1, liveSocC = null, liveFanPercent = null,
                        boostedByBattery = false, interactive = interactive,
                        onSelect = { selected = it },
                        onMove = { i, tempC, percent -> points = FanCurveEdit.move(points, i, tempC, percent) },
                        onInsert = { tempC, percent -> points = FanCurveEdit.insertAt(points, tempC, percent).first },
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    /** A place in the graph: [across] from 0 at the left edge of the plot to 1 at the right one. */
    private fun spot(across: Float, percent: Int): Offset {
        val dp = rule.activity.resources.displayMetrics.density
        return Offset(36 * dp + across * (bounds.width - 50 * dp), 26 * dp + (1 - percent / 100f) * (bounds.height - 52 * dp))
    }

    private fun picture(name: String): Bitmap {
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        System.getenv("VOIMA_SHOTS")?.let { shots ->
            File(shots).mkdirs()
            File(shots, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return bitmap
    }

    private fun Bitmap.hasDot(across: Float, percent: Int): Boolean {
        val at = bounds.topLeft + spot(across, percent)
        val pixel = getPixel(at.x.toInt(), at.y.toInt())
        return listOf(16, 8, 0).sumOf { abs((pixel shr it and 0xff) - (accent shr it and 0xff)) } < 120
    }

    @Test fun aPointAtOffIsDrawnAtOff() {
        show(listOf(FanPoint(40, 0), FanPoint(60, 0), FanPoint(90, 50)))
        val picture = picture("fan_graph_off")
        val at40 = (40 - 25) / 70f
        assertTrue(picture.hasDot(at40, 0))
        assertFalse("a dot at 20 %, over the line", picture.hasDot(at40, 20))
    }

    @Test fun aPointAtOffIsPickedUpWhereItIsDrawn() {
        show(listOf(FanPoint(40, 0), FanPoint(60, 0), FanPoint(90, 50)), interactive = true)
        rule.onNodeWithTag("graph").performTouchInput { click(spot((40 - 25) / 70f, 0)) }
        rule.waitForIdle()
        assertEquals(0, selected)
    }

    private fun at(tempC: Int) = (tempC - 25) / 70f

    private fun drag(from: Offset, to: Offset) {
        rule.onNodeWithTag("graph").performTouchInput {
            down(from)
            moveTo(to)
            up()
        }
        rule.waitForIdle()
    }

    @Test fun aPointDraggedAlongTheBottomStaysOffWithTheCurveShiftedDown() {
        show(listOf(FanPoint(40, 0), FanPoint(60, 40), FanPoint(90, 80)), interactive = true, shift = -30)
        drag(spot(at(40), 0), spot(at(50), 0))
        assertEquals(FanPoint(50, 0), points[0])
    }

    @Test fun aTapAtTheBottomAddsAPointAtOffWithTheCurveShiftedDown() {
        show(listOf(FanPoint(60, 60), FanPoint(90, 80)), interactive = true, shift = -30)
        rule.onNodeWithTag("graph").performTouchInput { click(spot(at(40), 0)) }
        rule.waitForIdle()
        assertEquals(FanPoint(40, 0), points[0])
    }

    @Test fun aPointDraggedOnAShiftedCurveIsDrawnUnderTheFinger() {
        show(listOf(FanPoint(40, 0), FanPoint(60, 60), FanPoint(90, 80)), interactive = true, shift = -30)
        drag(spot(at(60), 30), spot(at(60), 50))
        assertEquals(FanPoint(60, 80), points[1])
    }

    @Test fun aDotDroppedAboveTheBottomStillSpinsTheFanWithTheCurveShiftedUp() {
        show(listOf(FanPoint(40, 40), FanPoint(60, 60), FanPoint(90, 70)), interactive = true, shift = 30)
        drag(spot(at(40), 70), spot(at(40), 30))
        picture("fan_graph_shifted_up")
        assertEquals(FanPoint(40, 20), points[0])
        drag(spot(at(40), 50), spot(at(40), 0))
        assertEquals("the bottom is Off", FanPoint(40, 0), points[0])
    }

    @Test fun aPointDraggedInFromTheLeftEdgeStaysUnderTheFinger() {
        show(listOf(FanPoint(20, 30), FanPoint(60, 50), FanPoint(90, 80)), interactive = true)
        // With a point at 20 degrees the graph goes from 20 to 95.
        fun place(tempC: Int) = spot((tempC - 20) / 75f, 30)
        rule.onNodeWithTag("graph").performTouchInput { down(place(20)) }
        for (tempC in listOf(26, 32, 40)) {
            rule.onNodeWithTag("graph").performTouchInput { moveTo(place(tempC)) }
            rule.waitForIdle()
            assertEquals(FanPoint(tempC, 30), points[0])
        }
        rule.onNodeWithTag("graph").performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(FanPoint(40, 30), points[0])
        assertTrue("the graph fits its points again", picture("fan_graph_dragged_in").hasDot(at(40), 30))
    }

    @Test fun pointsAbove95DegreesGetTheirOwnPlace() {
        show(FanProfiles.QUIET_CURVE)
        val picture = picture("fan_graph_quiet")
        assertTrue("100 °C at the right edge", picture.hasDot(1f, 70))
        assertFalse("96 °C at the right edge too", picture.hasDot(1f, 40))
    }
}
