package fi.voima.thor.dual

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.sleep.Change
import fi.voima.thor.sleep.Item
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.waitUntil
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Manage sleep tile and shortcut are the switch on the Sleep page, not a second way to sleep. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ManageSleepTileTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val wifi = app.getSystemService(WifiManager::class.java)

    @Before fun install() {
        RootClient.shared.transport = RootTransport { command ->
            @Suppress("DEPRECATION")
            if (command == "cmd wifi set-wifi-enabled enabled") wifi.isWifiEnabled = true
            null
        }
        VoimaSettings.resetForTest()
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        HostTilesContract.delegate = null
        HostPanelTiles.install(app)
        VoimaSleep.setEnabled(app, false)
    }

    @After fun reset() {
        HostTilesContract.delegate = null
        RootClient.shared.transport = BinderTransport
        VoimaSettings.resetForTest()
    }

    private val tile get() = checkNotNull(PanelTile.fromKey(KEY)) { "no such tile" }
    private fun lit() = HostTilesContract.delegate!!.tiles.value[HostTileId.fromKey(KEY)]?.active
    private fun enabled() = VoimaSleep.settings(app).value.enabled
    private fun offered() = KEY in runtime.computeSupportedTileKeys()

    private fun until(what: String, done: () -> Boolean) =
        waitUntil(what, between = { shadowOf(Looper.getMainLooper()).idle() }, done = done)

    @Test fun aTapTurnsManageSleepOnAndOff() {
        until("off") { lit() == false }
        runtime.pressTile(tile)
        assertTrue(enabled())
        until("lit") { lit() == true }
        runtime.pressTile(tile)
        assertFalse(enabled())
        until("off again") { lit() == false }
    }

    @Test fun theSwitchInTheAppLightsIt() {
        VoimaSleep.setEnabled(app, true)
        until("lit") { lit() == true }
    }

    @Test fun turningItOffGivesBackWhatSleepChanged() {
        VoimaSettings.get(app).update { it.copy(onboardingDone = true) }
        val record = VoimaSleep.host(app).record
        runtime.pressTile(tile)
        assertTrue(enabled())
        @Suppress("DEPRECATION")
        wifi.isWifiEnabled = false
        record.put(Item.WIFI, Change(Change.ON, Change.OFF))
        runtime.pressTile(tile)
        until("Wi-Fi back on") { wifi.isWifiEnabled && record.changes.isEmpty() }
    }

    @Test fun itLeavesWhenAnotherSleepAppArrives() {
        assertTrue(offered())
        val other = Conflict.SLEEP.pkg
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = other
                applicationInfo = ApplicationInfo().apply { packageName = other; enabled = true }
            },
        )
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:$other")))
        until("gone") { !offered() }
        VoimaSleep.setEnabled(app, true)
        assertEquals("Off: another sleep app is installed", said { shortcut() })
        assertTrue("left as it was", enabled())
    }

    @Test fun anOldLayoutKeepsItsTilesAndDoesNotGetIt() {
        val known = PanelTile.allKeys - KEY
        val order = listOf("sleep", "wifi") + (known - setOf("sleep", "wifi"))
        val disabled = known - setOf("sleep", "wifi")
        val after = TileOrder.normalize(TileOrder.toCsv(order), TileOrder.toCsv(disabled), TileOrder.toCsv(known))
        assertTrue(KEY in after.order)
        assertEquals(listOf("sleep", "wifi"), after.enabledKeys())
        assertFalse(tile.defaultOn)
    }

    @Test fun theShortcutDoesTheSameAndSaysIt() {
        assertEquals("Manage sleep: on", said { shortcut() })
        assertTrue(enabled())
        assertEquals("Manage sleep: off", said { shortcut() })
        assertFalse(enabled())
    }

    @Test fun itsNameIsNotThatOfSleepNow() {
        assertEquals("Manage sleep", tile.defaultLabel)
        assertEquals("Manage sleep", ShortcutAction.of("MANAGE_SLEEP")?.label)
        assertEquals("Sleep Now", ShortcutAction.SLEEP.label)
        assertNotEquals(PanelTile.SLEEP.defaultLabel, tile.defaultLabel)
    }

    private fun shortcut() = ShortcutActions.run(app as Context, ShortcutPick(checkNotNull(ShortcutAction.of("MANAGE_SLEEP")) { "no such shortcut" }))

    private fun said(doing: () -> Unit): String = runBlocking {
        val toast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
        doing()
        toast.await()
    }

    private companion object {
        const val KEY = "manage_sleep"
    }
}
