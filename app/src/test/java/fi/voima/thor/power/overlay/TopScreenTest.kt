package fi.voima.thor.power.overlay

import android.content.Context
import android.content.ContextWrapper
import android.view.Display
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The overlay reads the screen's size with every sample to stay inside it, so during a game about once a second. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w960dp-h540dp-land-xhdpi")
class TopScreenTest {
    private var contexts = 0
    private val app = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
        override fun createDisplayContext(display: Display): Context {
            contexts++
            return super.createDisplayContext(display)
        }
    }

    @Test fun readingTheSizeRegistersNothingWithTheSystem() {
        repeat(60) { assertEquals(IntSize(1920, 1080), PowerOverlays.screenSize(app, 0)) }
        assertEquals(0, contexts)

        ComposeWindowHost.windowContext(app)
        assertEquals("a window context is counted", 1, contexts)
    }

    @Test fun aTurnedScreenIsReadAsItIsNow() {
        assertEquals(IntSize(1920, 1080), PowerOverlays.screenSize(app, 0))
        RuntimeEnvironment.setQualifiers("w540dp-h960dp-port-xhdpi")
        assertEquals(IntSize(1080, 1920), PowerOverlays.screenSize(app, 0))
    }
}
