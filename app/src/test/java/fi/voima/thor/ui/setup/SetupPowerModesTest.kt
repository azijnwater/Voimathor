package fi.voima.thor.ui.setup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Setup's own modes, for a Thor whose bottom panel can't show them. With VOIMA_SHOTS it saves the picture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupPowerModesTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val core = VoimaPower.of(ApplicationProvider.getApplicationContext<Context>())

    @After fun back() {
        core.setMode(PowerMode.AUTO)
        core.setModesShown(PowerMode.PLAIN.toSet())
    }

    private fun shot(name: String) {
        val dir = System.getenv("VOIMA_SHOTS") ?: return
        val root = rule.activity.window.decorView
        rule.runOnUiThread {
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(dir).mkdirs()
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test(timeout = 120_000) fun aPickedUnderclockIsInView() {
        core.setModesShown((PowerMode.PLAIN + PowerMode.UNDERCLOCKS).toSet())
        core.setMode(PowerMode.UNDERCLOCK_LARGE)
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { Column { CoolingStep(StepUndo(), firstRun = false) } } }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(700)
        rule.waitForIdle()
        shot("setup-power-underclocks")
        for (name in listOf("Auto", "Battery saver", "Large")) {
            val chip = rule.onAllNodes(hasText(name) and hasClickAction())[0].assertIsDisplayed()
            assertTrue(name, chip.getUnclippedBoundsInRoot().right.value <= 832)
        }
    }
}
