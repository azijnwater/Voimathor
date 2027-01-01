package fi.voima.thor.ui.power

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.BatteryManager
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.charge.ChargeCap
import fi.voima.thor.power.charge.ChargeLimiter
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.theme.LocalVoimaColors
import fi.voima.thor.ui.theme.VoimaTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Direct Power Supply in the app's Charging section, with the panel closed. [LitePagesUiTest] has the Lite, without it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h900dp-land-xxhdpi")
class DirectPowerRowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(ctx)
    private var accent = 0

    private fun put(key: String, value: Int) = Settings.System.putInt(ctx.contentResolver, key, value)
    private fun get(key: String) = Settings.System.getInt(ctx.contentResolver, key, -1)

    @After fun asItWas() {
        ChargeLimiter.get(ctx).setCap(ChargeCap.OFF)
    }

    private fun open() {
        rule.setContent {
            VoimaTheme {
                accent = LocalVoimaColors.current.accent.toArgb()
                Column { ChargingSection() }
            }
        }
        settle()
    }

    /** Lets the main thread hear a change, the panel's queue read it and the page draw it. */
    private fun settle() = repeat(2) {
        shadowOf(Looper.getMainLooper()).idle()
        val read = CountDownLatch(1)
        runtime.prefs.writeAsync { read.countDown() }
        assertTrue(read.await(20, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun press() {
        rule.onNodeWithText(ROW).performClick()
        settle()
    }

    @Test fun itRaisesThePowerLevelTo9VAndPutsItBack() {
        put(DIRECT, 0)
        put(LEVEL, 2)
        open()
        press()
        assertEquals(1, get(DIRECT))
        assertEquals(0, get(LEVEL))
        press()
        assertEquals(0, get(DIRECT))
        assertEquals(2, get(LEVEL))
    }

    @Test fun theTileAndTheRowAreOne() {
        put(DIRECT, 0)
        put(LEVEL, 2)
        open()
        press()
        assertTrue("the tile shows it", runtime.controls.state.value.chargingSeparation)
        runtime.pressTile(PanelTile.CHARGING_SEPARATION)
        settle()
        assertEquals(2, get(LEVEL))
        press()
        assertEquals("the row had followed the tile", 1, get(DIRECT))
    }

    /** AYN's settings and the closed lid write it too. */
    @Test fun anOpenPageFollowsAChangeFromOutside() {
        put(DIRECT, 0)
        open()
        put(DIRECT, 1)
        settle()
        assertTrue(runtime.controls.state.value.chargingSeparation)
        press()
        assertEquals(0, get(DIRECT))
    }

    @Test fun itSaysWhatTheLimitAndTheLidDo() {
        open()
        rule.onNodeWithText(PLAIN).assertExists()
        VoimaSleep.setEnabled(ctx, true)
        VoimaSleep.setLidCharge(ctx, true)
        settle()
        rule.onNodeWithText("$PLAIN\n$WITH_LID").assertExists()
        ChargeLimiter.get(ctx).setCap(ChargeCap.P80)
        settle()
        rule.onNodeWithText("$WITH_LIMIT\n$WITH_LIMIT_AND_LID").assertExists()
        VoimaSleep.setEnabled(ctx, false)
        settle()
        rule.onNodeWithText(WITH_LIMIT).assertExists()
    }

    private fun screen(on: Boolean) = shadowOf(ctx.getSystemService(PowerManager::class.java)).setIsInteractive(on)

    private fun chargedTo(level: Int) = battery(level, BatteryManager.BATTERY_PLUGGED_AC)
    private fun unplugged(level: Int) = battery(level, 0)

    private fun battery(level: Int, plugged: Int) {
        @Suppress("DEPRECATION")
        ctx.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PLUGGED, plugged),
        )
        settle()
    }

    /** The row says on or off only by its switch, so this looks for the accent color at its right end. */
    private fun rowShowsOn(): Boolean {
        val row = rule.onNodeWithText(ROW).fetchSemanticsNode().boundsInWindow
        val root = rule.activity.window.decorView
        val picture = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(picture))
        val density = root.resources.displayMetrics.density
        val lit = ((row.right - 60 * density).toInt() until row.right.toInt()).count { x ->
            val pixel = picture.getPixel(x, row.center.y.toInt())
            listOf(16, 8, 0).sumOf { abs((pixel shr it and 0xff) - (accent shr it and 0xff)) } < 60
        }
        return lit > 10 * density
    }

    private fun assertShown(on: Boolean, limit: Int) {
        assertEquals("the Thor's setting", if (on) 1 else 0, get(DIRECT))
        assertEquals("the row", on, rowShowsOn())
        val shown = runtime.controls.state.value
        assertEquals("its tile", on, shown.chargingSeparation)
        assertEquals("the limit's tile", limit, shown.chargeCap)
        assertEquals("the box in Quick Settings", if (limit == 80) 1 else 0, get(BOX))
    }

    /** Reached asleep, turned off here right after waking, asleep again, and back below the limit. */
    @Test fun theRowTheTilesAndTheBoxAgreeAroundTheLimit() {
        put(DIRECT, 0)
        put(BOX, 0)
        open()
        ChargeLimiter.get(ctx).setCap(ChargeCap.P80)
        settle()
        assertShown(on = false, limit = 80)
        try {
            screen(on = false)
            repeat(2) { chargedTo(80) }
            assertShown(on = true, limit = 80)
            screen(on = true)
            press()
            assertShown(on = false, limit = 80)
            screen(on = false)
            chargedTo(81)
            assertShown(on = false, limit = 80)
        } finally {
            screen(on = true)
        }
        chargedTo(75)
        press()
        assertShown(on = true, limit = 80)
        chargedTo(80)
        assertShown(on = true, limit = 80)
        ChargeLimiter.get(ctx).setCap(ChargeCap.P70)
        settle()
        assertShown(on = true, limit = 70)
    }

    /** On by hand above the limit, then off: in the app, on the panel, and on AYN's own tile, which only writes the setting. */
    @Test fun turningItOffAtTheLimitCountsAtTheFirstPress() {
        put(DIRECT, 0)
        put(BOX, 0)
        open()
        val limiter = ChargeLimiter.get(ctx)
        limiter.start()
        val ways = listOf<Pair<String, () -> Unit>>(
            "row" to { press() },
            "tile" to { runtime.pressTile(PanelTile.CHARGING_SEPARATION) },
            "Quick Settings" to { put(DIRECT, 0) },
        )
        for ((way, turnOff) in ways) for (asleepAtOnce in listOf(false, true)) {
            limiter.setCap(ChargeCap.OFF)
            settle()
            put(DIRECT, 1)
            chargedTo(85)
            limiter.setCap(ChargeCap.P80)
            settle()
            assertShown(on = true, limit = 80)
            turnOff()
            settle()
            try {
                if (asleepAtOnce) screen(on = false)
                for (level in listOf(85, 86, 76)) {
                    chargedTo(level)
                    assertEquals("$way, asleep $asleepAtOnce, $level %", 0, get(DIRECT))
                }
                assertShown(on = false, limit = 80)
            } finally {
                screen(on = true)
            }
            chargedTo(75)
            chargedTo(80)
            assertShown(on = true, limit = 80)
        }
    }

    /** Off and on again it is still the player's, and another limit counts after the press. */
    @Test fun afterThePressAnotherLimitHoldsAndOnAgainItIsThePlayers() {
        put(DIRECT, 1)
        put(BOX, 0)
        open()
        val limiter = ChargeLimiter.get(ctx)
        limiter.start()
        chargedTo(85)
        limiter.setCap(ChargeCap.P80)
        settle()
        repeat(2) { press() }
        assertShown(on = true, limit = 80)
        unplugged(85)
        assertShown(on = true, limit = 80)

        chargedTo(85)
        press()
        chargedTo(85)
        assertShown(on = false, limit = 80)
        limiter.setCap(ChargeCap.P85)
        settle()
        assertShown(on = true, limit = 85)
    }

    /** The panel's queue is still waiting when the screen goes off. */
    @Test fun aPressRightBeforeTheScreenGoesOffCounts() {
        put(DIRECT, 1)
        put(BOX, 0)
        open()
        val limiter = ChargeLimiter.get(ctx)
        limiter.start()
        chargedTo(85)
        limiter.setCap(ChargeCap.P80)
        settle()
        val waits = CountDownLatch(1)
        runtime.prefs.writeAsync { waits.await(20, TimeUnit.SECONDS) }
        try {
            runtime.pressTile(PanelTile.CHARGING_SEPARATION)
            screen(on = false)
            waits.countDown()
            settle()
            for (level in listOf(85, 86)) chargedTo(level)
            assertShown(on = false, limit = 80)
        } finally {
            waits.countDown()
            screen(on = true)
        }
    }

    private companion object {
        const val DIRECT = "is_charging_separation"
        const val LEVEL = "charging_limit_power_limit"
        const val ROW = "Direct Power Supply"
        const val PLAIN = "Runs without charging the battery."
        const val WITH_LIMIT = "Also turned on by the charge limit."
        const val WITH_LID = "Paused while the lid is closed."
        const val WITH_LIMIT_AND_LID = "Below it, a closed lid pauses it."
        const val BOX = "percent_80_charge_limit"
    }
}
