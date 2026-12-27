package fi.voima.thor.ui.components

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.unit.DpSize
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** On the app's own dispatcher: a compose test rule starts an animation at once, and a Thor only when the main thread is free. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PressMarkTest {
    private val presses = MutableInteractionSource()
    private val node = PressMarkNode(PressMark(presses, RectangleShape, DpSize.Zero, Color.Black))
    private lateinit var window: View

    private data class Holder(val node: PressMarkNode) : ModifierNodeElement<PressMarkNode>() {
        override fun create() = node
        override fun update(node: PressMarkNode) = Unit
    }

    @Before fun show() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { Box(Modifier.fillMaxSize().then(Holder(node))) }
        window = activity.window.decorView
        settle()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun touch(action: Int) {
        val now = SystemClock.uptimeMillis()
        window.dispatchTouchEvent(MotionEvent.obtain(now, now, action, window.width / 2f, window.height / 2f, 0))
    }

    @Test fun theTintShowsUnderAFingerAndGoesWithIt() {
        touch(MotionEvent.ACTION_DOWN)
        settle()
        assertEquals(1f, node.level)
        touch(MotionEvent.ACTION_UP)
        settle()
        assertEquals(0f, node.level)
    }

    @Test fun aTapThatIsOverAtOnceLeavesNoTint() {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        settle()
        assertEquals(0f, node.level)
    }

    @Test fun aQuickPressOfTheButtonLeavesNoTint() {
        val press = PressInteraction.Press(Offset.Zero)
        presses.tryEmit(press)
        presses.tryEmit(PressInteraction.Release(press))
        settle()
        assertEquals(0f, node.level)
    }

    /** The release then goes to the element that got the focus, and this one never hears of it. */
    @Test fun theTintGoesWhenTheFocusLeavesWhileTheButtonIsHeld() {
        val focus = FocusInteraction.Focus()
        presses.tryEmit(focus)
        presses.tryEmit(PressInteraction.Press(Offset.Zero))
        settle()
        assertEquals(1f, node.level)
        presses.tryEmit(FocusInteraction.Unfocus(focus))
        settle()
        assertEquals(0f, node.level)
    }

    /** The first touch after the D-pad takes the focus away. */
    @Test fun aFingerKeepsItsTintWhenTheFocusLeaves() {
        val focus = FocusInteraction.Focus()
        presses.tryEmit(focus)
        touch(MotionEvent.ACTION_DOWN)
        presses.tryEmit(FocusInteraction.Unfocus(focus))
        settle()
        assertEquals(1f, node.level)
        touch(MotionEvent.ACTION_UP)
        settle()
        assertEquals(0f, node.level)
    }
}
