package fi.voima.thor.dual

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.core.helper.PipeLink
import fi.voima.thor.core.helper.Wire
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.waitUntil
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Home button with its real threads and client, and a helper that hangs when it is asked to press Home. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HomeButtonHelperTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val goesOn = CountDownLatch(1)
    private val homeKeys = AtomicInteger()
    private val client = HelperClient({ PipeLink().also(::answer) })

    private fun answer(link: PipeLink) {
        thread(isDaemon = true, name = "test-helper") {
            runCatching {
                val out = link.helperOut.bufferedWriter()
                link.helperIn.bufferedReader().forEachLine { line ->
                    val request = Wire.fields(line).first()
                    if (request == "key") {
                        homeKeys.incrementAndGet()
                        goesOn.await()
                    }
                    out.write(if (request == "focused-display") Wire.ok(Thor.BOTTOM_DISPLAY.toString()) else Wire.ok())
                    out.write("\n")
                    out.flush()
                }
            }
        }
    }

    @Before fun setUp() {
        client.start(HelperOwner.INPUT)
        waitUntil("the helper") { client.status(HelperOwner.INPUT).value is HelperStatus.Up }
        runtime.prefs.putString(TOP, "f.frontend")
        ControllerShortcuts(app, supported = true, client)
    }

    @After fun tearDown() {
        goesOn.countDown()
        runtime.prefs.remove(TOP)
        client.stop(HelperOwner.INPUT)
    }

    private fun lock(on: Boolean) = shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(on)

    /** Far shorter than the client's own limit, and long enough for a busy build computer. */
    private fun assertHomeStarts(why: String) {
        var started: Intent? = null
        waitUntil(why, seconds = 5) { shadowOf(app).nextStartedActivity.also { started = it } != null }
        assertEquals(why, setOf(Intent.CATEGORY_HOME), started?.categories)
    }

    @Test fun homeOfAScreenWithoutAPickOpensWhenTheKeyHangs() {
        runtime.buttonGate.goHome()
        assertHomeStarts("a screen without a pick")
        assertEquals("the helper was asked first", 1, homeKeys.get())
    }

    @Test fun homeOnTheLockScreenAndTheNextPressOpenWhenTheKeyHangs() {
        lock(true)
        runtime.buttonGate.goHome()
        assertHomeStarts("the lock screen")
        assertEquals("the helper was asked first", 1, homeKeys.get())
        lock(false)
        runtime.buttonGate.goHome()
        assertHomeStarts("the press after it")
    }

    private companion object {
        const val TOP = "home_app_top"
    }
}
