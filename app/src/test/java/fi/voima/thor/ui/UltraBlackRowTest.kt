package fi.voima.thor.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.ShotTheme
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.controls.AndroidThorPlatformGateway
import fi.voima.thor.panel.controls.ThorPlatformGateway
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.shown
import fi.voima.thor.ui.components.FocusMarkPreview
import fi.voima.thor.ui.screens.UltraBlackRow
import fi.voima.thor.ui.screens.SystemScreen
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Ultra Black under System: the display driver holds it, and nobody tells when AYN's screen or the panel changed it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h900dp-land-xxhdpi")
class UltraBlackRowTest {
    @get:Rule(order = 0) val onAThor = fi.voima.thor.core.OnAThor()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    /** The driver's file. */
    @Volatile private var driver = false
    private val reads = AtomicInteger()
    private lateinit var runtime: PanelRuntime

    @Before fun aDriver() {
        RootClient.shared.transport = RootTransport { command ->
            if (ThorSystemControls.NODE_ULTRA_BLACK in command) driver = "0x1" in command
            null
        }
        val android = AndroidThorPlatformGateway(ctx)
        runtime = PanelRuntime(
            ctx,
            object : ThorPlatformGateway by android {
                override fun isUltraBlackDirect(): Boolean {
                    reads.incrementAndGet()
                    return driver
                }
            },
        )
    }

    @After fun realRoot() { RootClient.shared.transport = BinderTransport }

    private fun settle() = repeat(2) {
        shadowOf(Looper.getMainLooper()).idle()
        val read = CountDownLatch(1)
        runtime.prefs.writeAsync { read.countDown() }
        assertTrue(read.await(20, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun open() {
        rule.setContent { VoimaTheme { Column { UltraBlackRow(runtime) } } }
        settle()
    }

    private fun press() {
        rule.onNodeWithText("Ultra Black").performClick()
        settle()
    }

    @Test fun theRowSwitchesTheDriver() {
        open()
        press()
        assertTrue(driver)
        assertTrue(runtime.controls.state.value.ultraBlack)
        press()
        assertFalse(driver)
    }

    /** A row that still said Off would write the On that is already there. */
    @Test fun anOpeningPageReadsTheDriver() {
        driver = true
        open()
        assertTrue(runtime.controls.state.value.ultraBlack)
        press()
        assertFalse(driver)
    }

    @Test fun comingBackFromAynsSettingsReadsItAgain() {
        open()
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        driver = true
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        settle()
        assertTrue(runtime.controls.state.value.ultraBlack)
    }

    /** With an app on each screen both are resumed. Only the focus tells that the player is back here. */
    @Test fun theFocusComingBackFromTheOtherScreenReadsItAgain() {
        open()
        val window = rule.activity.window.decorView
        rule.runOnUiThread { window.dispatchWindowFocusChanged(true) }
        settle()
        rule.runOnUiThread { window.dispatchWindowFocusChanged(false) }
        settle()
        driver = true
        rule.runOnUiThread { window.dispatchWindowFocusChanged(true) }
        settle()
        assertTrue(runtime.controls.state.value.ultraBlack)
    }

    @Test fun anOpenPageDoesNotKeepReading() {
        open()
        val before = reads.get()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        rule.mainClock.advanceTimeBy(30_000)
        settle()
        assertEquals(before, reads.get())
    }

    @Test fun theTileAndTheRowAreOne() {
        open()
        runtime.pressTile(PanelTile.ULTRA_BLACK)
        settle()
        assertTrue(driver)
        press()
        assertFalse(driver)
    }

    @Test fun withoutTheDriversSwitchThereIsNoRow() {
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { SystemScreen({}) } } }
        rule.waitForIdle()
        rule.onNodeWithText("Ultra Black").assertDoesNotExist()
        rule.onNodeWithText("Color strength").assertExists()
        rule.onNodeWithText("This Thor").assertExists()
    }
}

/** System from Updates down, where the driver has the switch. Skipped unless VOIMA_SHOTS names a directory. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
open class UltraBlackShotTest {
    @get:Rule(order = 0) val onAThor = fi.voima.thor.core.OnAThor()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()
    protected open val suffix = ""

    @Before fun theme() = ShotTheme.apply()
    @After fun marksOff() { FocusMarkPreview.showAll = false }

    private fun draw(name: String) {
        val shots = System.getenv("VOIMA_SHOTS")
        assumeTrue(shots != null)
        rule.setContent {
            VoimaTheme {
                Column(Modifier.fillMaxSize().background(Voima.Surface).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    SystemScreen({}, hasUltraBlack = true)
                }
            }
        }
        rule.waitForIdle()
        rule.onAllNodesWithText(shown("Permissions")).onFirst().performScrollTo()
        rule.waitForIdle()
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val dir = File(shots!!, "84").also { it.mkdirs() }
        File(dir, "$name$suffix.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun system() = draw("system")

    @Test fun systemWithEveryMark() {
        FocusMarkPreview.showAll = true
        draw("system_focus")
    }
}

@Config(sdk = [33], qualifiers = "w468dp-h500dp-port-369dpi")
class UltraBlackShotBottomTest : UltraBlackShotTest() {
    override val suffix = "_bottom"
}

@Config(sdk = [33], qualifiers = "zh-rCN-w832dp-h420dp-land-369dpi")
class UltraBlackShotChineseTest : UltraBlackShotTest() {
    override val suffix = "_zh"
}

@Config(sdk = [33], qualifiers = "zh-rCN-w468dp-h500dp-port-369dpi")
class UltraBlackShotChineseBottomTest : UltraBlackShotTest() {
    override val suffix = "_zh_bottom"
}
