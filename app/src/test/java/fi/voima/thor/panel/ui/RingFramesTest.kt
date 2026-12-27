package fi.voima.thor.panel.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import java.util.Collections
import java.util.IdentityHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What one move of a ring costs: its frames, and what each frame draws with. The test's clock runs at 62.5 frames a second. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class RingFramesTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val fraction = mutableStateOf(0.5f)
    private lateinit var content: View

    /** The value arc in each frame, and every paint an arc used. */
    private val sweeps = mutableListOf<Float>()
    private val paints: MutableSet<Paint> = Collections.newSetFromMap(IdentityHashMap())

    private inner class Counter : Canvas(Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)) {
        override fun drawArc(
            left: Float, top: Float, right: Float, bottom: Float, startAngle: Float, sweepAngle: Float, useCenter: Boolean, paint: Paint,
        ) {
            paints += paint
            if (startAngle == -90f) sweeps += sweepAngle
            super.drawArc(left, top, right, bottom, startAngle, sweepAngle, useCenter, paint)
        }
    }

    private fun frame() {
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.runOnUiThread { content.draw(Counter()) }
    }

    /** Moves the ring and counts the frames that show something new. */
    private fun move(to: Float): Int {
        sweeps.clear()
        paints.clear()
        frame()
        fraction.value = to
        repeat(40) { frame() }
        return sweeps.zipWithNext().count { (a, b) -> a != b }
    }

    @Before fun show() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            content = LocalView.current
            PanelRingGauge("CPU", 1000f, fraction.value, "MHz", Color.Red, Modifier.size((SIZE_PX / 2).dp))
        }
        repeat(40) { frame() }
        assertEquals("the ring stands at its first reading", 180f, sweeps.last(), 0.01f)
    }

    @Test fun aMoveTakesItsFramesAndNoMore() {
        assertTrue(move(0.9f) in 15..20)
        assertEquals(0.9f * 360, sweeps.last(), 0.01f)
        assertTrue(move(0.84f) in 15..20)
    }

    @Test fun aSmallChangeIsOneFrameAndATinyOneNone() {
        assertEquals(1, move(0.53f))
        assertEquals(0, move(0.533f))
    }

    @Test fun everyFrameDrawsWithTheSamePaint() {
        move(0.9f)
        assertEquals(1, paints.size)
    }

    private companion object {
        const val SIZE_PX = 200
    }
}
