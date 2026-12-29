package fi.voima.thor.panel.keyboard

import android.content.Context
import android.provider.Settings
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Nobody may end up without their own keyboard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class InputMethodSwitchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val switch = InputMethodSwitch(context)
    private val gboard = "com.example.board/.Ime"

    private var selected: String?
        get() = Settings.Secure.getString(context.contentResolver, "default_input_method")
        set(v) { Settings.Secure.putString(context.contentResolver, "default_input_method", v) }
    private var enabled: String?
        get() = Settings.Secure.getString(context.contentResolver, "enabled_input_methods")
        set(v) { Settings.Secure.putString(context.contentResolver, "enabled_input_methods", v) }

    private fun installed(vararg ids: String) {
        val imm = shadowOf(context.getSystemService(InputMethodManager::class.java))
        imm.setInputMethodInfoList(ids.map { id ->
            val (pkg, cls) = id.split('/')
            InputMethodInfo(pkg, if (cls.startsWith(".")) pkg + cls else cls, pkg, null)
        })
    }

    @Before fun aThorWithOneKeyboard() {
        installed(gboard, switch.ours)
        selected = gboard
        enabled = gboard
    }

    @Test fun oursComesAndGoesAndLeavesTheSettingsAsTheyWere() {
        assertTrue(switch.useOurs())
        assertEquals(switch.ours, selected)
        assertTrue(switch.usePlayers(keepOurs = false))
        assertEquals(gboard, selected)
        assertEquals(gboard, enabled)
    }

    @Test fun anotherStartOfTheAppStillKnowsThePlayersOwn() {
        switch.useOurs()
        assertTrue(InputMethodSwitch(context).usePlayers(keepOurs = false))
        assertEquals(gboard, selected)
    }

    @Test fun aKeyboardThePlayerPickedMeanwhileStays() {
        switch.useOurs()
        selected = "com.example.other/.Ime"
        assertTrue(switch.usePlayers(keepOurs = false))
        assertEquals("com.example.other/.Ime", selected)
    }

    @Test fun oursIsNeverSelectedWithoutOneToGoBackTo() {
        installed(switch.ours)
        selected = null
        assertFalse(switch.useOurs())
        assertEquals(null, selected)
    }

    @Test fun aKeyboardThatWasRemovedMeanwhileMakesWayForAnother() {
        switch.useOurs()
        installed("com.example.second/.Ime", switch.ours)
        assertTrue(switch.usePlayers(keepOurs = false))
        assertEquals("com.example.second/.Ime", selected)
    }

    @Test fun aCrashGivesThePlayersOwnBack() {
        switch.useOurs()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
            InputMethodSwitch.restoreOnCrash(context)
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException())
            assertEquals(gboard, selected)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test fun usePlayersSkipsRedundantSelectionReadWhenAlreadyTheirs() {
        var reads = 0
        val counting = InputMethodSwitch(
            context,
            readSetting = { key ->
                reads++
                Settings.Secure.getString(context.contentResolver, key)
            },
        )
        assertTrue(counting.usePlayers(keepOurs = false))
        assertTrue(counting.cleanlyInactive)
        assertEquals(2, reads)

        reads = 0
        assertTrue(counting.usePlayers(keepOurs = true))
        assertFalse(counting.cleanlyInactive)
        assertEquals(1, reads)
    }

    @Test fun usePlayersDoesNotMarkCleanlyInactiveWhenDisableWriteFails() {
        enabled = "$gboard:${switch.ours}"
        val failingWrite = InputMethodSwitch(
            context,
            writeSetting = { _, _ -> false },
        )
        assertTrue(failingWrite.usePlayers(keepOurs = false))
        assertFalse(failingWrite.cleanlyInactive)
    }
}
