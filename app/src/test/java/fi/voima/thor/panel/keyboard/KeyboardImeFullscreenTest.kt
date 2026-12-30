package fi.voima.thor.panel.keyboard

import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject

/** AYN's rule in firmware 293 to 492: full screen on every wide screen, whatever the input method says about it. */
@Implements(InputMethodService::class)
class AynInputMethodService {
    @RealObject private lateinit var service: InputMethodService
    private var fullscreen = false

    @Implementation fun updateFullscreenMode() {
        fullscreen = service.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    @Implementation fun isFullscreenMode(): Boolean = fullscreen
}

/** Android's typing box in full screen covers the app that the keys on the bottom screen type into. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [AynInputMethodService::class], qualifiers = "w468dp-h407dp-land")
class KeyboardImeFullscreenTest {
    private fun ime() = Robolectric.buildService(KeyboardIme::class.java).get()

    /** Any other input method, so the test shows that the rule above does what the Thor does. */
    class Other : InputMethodService() {
        override fun onEvaluateFullscreenMode() = false
    }

    @Test fun `ours stays below the app on a wide screen`() {
        val other = Robolectric.buildService(Other::class.java).get()
        other.updateFullscreenMode()
        assertTrue(other.isFullscreenMode)

        val ours = ime()
        repeat(2) {
            ours.updateFullscreenMode()
            assertFalse(ours.isFullscreenMode)
        }
    }

    @Test fun `everything else still sees the screen as it is`() {
        val ours = ime()
        val before = ours.resources
        ours.updateFullscreenMode()
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, ours.resources.configuration.orientation)
        assertEquals(before.displayMetrics.widthPixels, ours.resources.displayMetrics.widthPixels)
        assertTrue(before === ours.resources)
    }
}
