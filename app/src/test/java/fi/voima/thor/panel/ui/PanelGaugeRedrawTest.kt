package fi.voima.thor.panel.ui

import android.graphics.RenderNode
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What keeps moving on the panel must not redraw what stands still around it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class PanelGaugeRedrawTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val window = RenderNode("window")
    private lateinit var content: View

    /** One hardware frame: only layers that changed are recorded again, as on the device. */
    private fun frame() {
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.runOnUiThread {
            // Draw the Compose host directly so the decor's cached display list cannot skip a frame.
            window.setPosition(0, 0, content.width, content.height)
            content.draw(window.beginRecording())
            window.endRecording()
        }
    }

    @Test fun movingRingLeavesTheRestOfItsCardAlone() {
        val fraction = mutableStateOf(0.1f)
        val tint = mutableStateOf(Color.Red)
        var draws = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            content = LocalView.current
            Row(Modifier.graphicsLayer()) {
                PanelRingGauge("CPU", 1000f, fraction.value, "MHz", Color.Red, Modifier.size(120.dp))
                Box(Modifier.size(40.dp).drawBehind { draws++; drawRect(tint.value) })
            }
        }
        repeat(40) { frame() }

        draws = 0
        tint.value = Color.Blue
        repeat(3) { frame() }
        assertNotEquals("the count sees a redraw", 0, draws)

        draws = 0
        fraction.value = 0.9f
        repeat(24) { frame() }
        assertTrue("one redraw for the new reading, none for the ring's frames, but was $draws", draws <= 1)
    }

    @Test fun theMusicWaveLeavesTheRestOfTheIslandAlone() {
        val playing = mutableStateOf(false)
        val tint = mutableStateOf(Color.Red)
        var draws = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            content = LocalView.current
            Row(Modifier.graphicsLayer()) {
                Wave(playing.value, Modifier)
                Box(Modifier.size(40.dp).drawBehind { draws++; drawRect(tint.value) })
            }
        }
        repeat(5) { frame() }
        draws = 0
        tint.value = Color.Blue
        repeat(3) { frame() }
        assertNotEquals("the count sees a redraw", 0, draws)

        draws = 0
        playing.value = true
        repeat(60) { frame() }
        playing.value = false
        assertTrue("one redraw for starting to play, none for the wave's frames, but was $draws", draws <= 1)
    }

    /** At every frame it took most of a core. */
    @Test fun theMusicWaveMovesAtMost25TimesASecond() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            content = LocalView.current
            Wave(true, Modifier)
        }
        repeat(60) { frame() }
        var steps = 0
        val watch = Snapshot.registerApplyObserver { changed, _ -> if (changed.isNotEmpty()) steps++ }
        val from = rule.mainClock.currentTime
        repeat(60) { frame() }
        watch.dispose()
        val most = (rule.mainClock.currentTime - from) / 40 + 1
        assertTrue("it moves, $steps", steps >= 10)
        assertTrue("$steps steps, at most $most", steps <= most)
    }
}
