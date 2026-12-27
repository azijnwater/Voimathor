package fi.voima.thor.dual

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.sleep.Change
import fi.voima.thor.sleep.Item
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.Tailscale
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.waitUntil
import java.net.InetAddress
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock

/** The Tailscale tile against a Tailscale that answers its public intents as the real one does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TailscaleTileTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val networks = shadowOf(app.getSystemService(ConnectivityManager::class.java))
    private val vpn: Network = ShadowNetwork.newInstance(77)
    private val power = shadowOf(app.getSystemService(PowerManager::class.java))

    /** Every question to root about Tailscale. */
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val said: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var listening: Job? = null
    /** Whether Tailscale's own service runs. It can while it waits for a login. */
    @Volatile private var service = false
    /** Whether CONNECT leads to a connection. */
    private var connects = true
    private var answered = 0

    @Before fun setUp() {
        RootClient.shared.transport = RootTransport { command ->
            if (Tailscale.PACKAGE !in command) return@RootTransport null
            asked += command
            (if (service) "1\n" else "0\n").toByteArray()
        }
        HostTilesContract.delegate = null
        VoimaSettings.resetForTest()
        VoimaSettings.get(app).update { it.copy(onboardingDone = true) }
        power.setIsInteractive(true)
    }

    @After fun reset() {
        listening?.cancel()
        runtime.onOverlayVisibilityChanged(false)
        runtime.resetTileOrder()
        HostTilesContract.delegate = null
        VoimaSleep.setEnabled(app, false)
        RootClient.shared.transport = BinderTransport
        VoimaSettings.resetForTest()
    }

    private fun installTailscale() {
        val pm = shadowOf(app.packageManager)
        pm.installPackage(
            PackageInfo().apply {
                packageName = Tailscale.PACKAGE
                applicationInfo = ApplicationInfo().apply { packageName = Tailscale.PACKAGE; enabled = true }
            },
        )
        val main = ComponentName(Tailscale.PACKAGE, "${Tailscale.PACKAGE}.MainActivity")
        pm.addActivityIfNotPresent(main)
        pm.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }

    /** The app with its tiles, and Tailscale's on the open panel. */
    private fun open() {
        HostPanelTiles.install(app)
        val messages = HostTilesContract.delegate!!.messages
        listening = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) { messages.collect { said += it } }
        if (offered()) runtime.setTileEnabled(KEY, true)
        runtime.onOverlayVisibilityChanged(true)
        runtime.selectTab(1)
    }

    private fun tailscaleChanges(connected: Boolean) {
        service = connected
        vpnChanges(connected, "fd7a:115c:a1e0::1234")
    }

    private fun vpnChanges(up: Boolean, address: String) {
        if (up) {
            val caps = ShadowNetworkCapabilities.newInstance()
            shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            networks.addNetwork(vpn, null)
            networks.setNetworkCapabilities(vpn, caps)
            val link = LinkAddress::class.java.getDeclaredConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.newInstance(InetAddress.getByName(address), 32)
            networks.setLinkProperties(vpn, LinkProperties().apply { setLinkAddresses(listOf(link)) })
        } else {
            networks.removeNetwork(vpn)
        }
        networks.networkCallbacks.toList().forEach { if (up) it.onAvailable(vpn) else it.onLost(vpn) }
    }

    /** Answers what was sent to Tailscale since the last time. */
    private fun tailscaleAnswers() {
        val sent = sent()
        while (answered < sent.size) {
            when (sent[answered++]) {
                Tailscale.CONNECT -> if (connects) tailscaleChanges(true) else service = true
                Tailscale.DISCONNECT -> tailscaleChanges(false)
            }
        }
    }

    private fun sent() = shadowOf(app).broadcastIntents.toList()
        .filter { it.`package` == Tailscale.PACKAGE }.mapNotNull { it.action }

    private fun until(what: String, clock: Long = 0, done: () -> Boolean) = waitUntil(
        what,
        between = {
            tailscaleAnswers()
            if (clock > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(clock))
            shadowOf(Looper.getMainLooper()).idle()
        },
        done = done,
    )

    private val tile get() = checkNotNull(PanelTile.fromKey(KEY)) { "no such tile" }
    private fun shown() = HostTilesContract.delegate!!.tiles.value[HostTileId.fromKey(KEY)]
    private fun lit() = shown()?.active
    private fun offered() = KEY in runtime.computeSupportedTileKeys()

    @Test fun itIsOfferedOnlyWhileTailscaleIsInstalled() {
        assertFalse(tile.defaultOn)
        open()
        assertFalse(offered())
        installTailscale()
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:${Tailscale.PACKAGE}")))
        until("offered") { offered() }
        shadowOf(app.packageManager).removePackage(Tailscale.PACKAGE)
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_REMOVED, Uri.parse("package:${Tailscale.PACKAGE}")))
        until("gone") { !offered() }
    }

    @Test fun aTapConnectsAndTheNextDisconnects() {
        installTailscale()
        open()
        until("off") { lit() == false }
        runtime.pressTile(tile)
        until("lit") { lit() == true }
        until("done") { shown()?.label == "Tailscale" }
        runtime.pressTile(tile)
        until("off again") { lit() == false }
        assertEquals(listOf(Tailscale.CONNECT, Tailscale.DISCONNECT), sent())
    }

    @Test fun itFollowsWhatWasDoneInTailscaleWhileThePanelIsOpen() {
        installTailscale()
        open()
        until("off") { lit() == false }
        tailscaleChanges(true)
        until("lit") { lit() == true }
        tailscaleChanges(false)
        until("off again") { lit() == false }
        assertEquals(emptyList<String>(), sent())
    }

    @Test fun openingThePanelLooksAndAClosedPanelHearsNothing() {
        installTailscale()
        open()
        until("off") { lit() == false }
        runtime.onOverlayVisibilityChanged(false)
        assertEquals(0, networks.networkCallbacks.size)
        tailscaleChanges(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, lit())
        runtime.onOverlayVisibilityChanged(true)
        runtime.selectTab(1)
        until("lit") { lit() == true }
    }

    /** Tailscale's service runs meanwhile, and waits for a login. */
    @Test fun anotherVpnDoesNotLightIt() {
        installTailscale()
        connects = false
        service = true
        vpnChanges(true, "10.8.0.2")
        open()
        until("off") { lit() == false }
        runtime.pressTile(tile)
        until("the message", clock = 200) { said.isNotEmpty() }
        until("the name again") { shown()?.label == "Tailscale" }
        assertEquals(false, lit())
        assertEquals(listOf(Tailscale.CONNECT), sent())
    }

    @Test fun withoutAVpnOrWithoutTheTileRootIsNotAsked() {
        installTailscale()
        open()
        until("off") { lit() == false }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<String>(), asked.toList())
        runtime.setTileEnabled(KEY, false)
        tailscaleChanges(true)
        runtime.selectTab(1)
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals(emptyList<String>(), asked.toList())
    }

    @Test fun aTileJustAddedIsReadWhenEditingEnds() {
        installTailscale()
        open()
        runtime.setTileEnabled(KEY, false)
        tailscaleChanges(true)
        runtime.setEditing(true, onPanel = false)
        runtime.setTileEnabled(KEY, true)
        runtime.setEditing(false)
        until("lit") { lit() == true }
    }

    @Test fun aNeededLoginSaysSoAndLeavesTheTileOff() {
        installTailscale()
        connects = false
        open()
        runtime.pressTile(tile)
        until("it tries") { shown()?.label == "Connecting…" }
        assertEquals("not lit before it is connected", false, lit())
        runtime.pressTile(tile) // Impatient: it doesn't turn into a disconnect.
        until("the message", clock = 200) { said.isNotEmpty() }
        assertEquals(listOf("Tailscale didn't connect. Open it to see if you need to log in."), said.toList())
        until("the name again") { shown()?.label == "Tailscale" }
        assertEquals(false, lit())
        assertEquals(listOf(Tailscale.CONNECT), sent())
    }

    @Test fun aHoldOpensTailscale() {
        installTailscale()
        open()
        runtime.callbacks.onQuickTileLongClick(tile)
        until("Tailscale") { shadowOf(app).peekNextStartedActivity()?.component?.packageName == Tailscale.PACKAGE }
    }

    /** Sleep couldn't bring it back in time, it came later, and then the player disconnected it. */
    @Test fun disconnectingWithTheTileIsNotUndoneByTheNextWake() {
        installTailscale()
        val record = VoimaSleep.host(app).record
        record.put(Item.TAILSCALE, Change(Tailscale.CONNECTED, Tailscale.DISCONNECTED))
        tailscaleChanges(true)
        open()
        until("lit") { lit() == true }
        // The wake is still busy with something before Tailscale.
        val busy = CountDownLatch(1)
        Handler(VoimaSleep.host(app).cycleLooper).post { busy.await() }
        try {
            runtime.pressTile(tile)
            until("off") { lit() == false }
            until("nothing left to reconnect") { Item.TAILSCALE !in record.changes }
        } finally {
            busy.countDown()
        }
    }

    /** The power button before Tailscale has acted on the tap: sleep still finds it connected. */
    @Test fun aDisconnectJustBeforeSleepStays() {
        installTailscale()
        tailscaleChanges(true)
        open()
        VoimaSleep.replaceSettings(app, SleepSettings(enabled = true, locationOff = false, tailscale = true))
        sleepIsDone()
        until("lit") { lit() == true }
        runtime.pressTile(tile)
        val idle = { shadowOf(Looper.getMainLooper()).idle() }
        waitUntil("the disconnect", between = idle) { Tailscale.DISCONNECT in sent() }
        screen(false)
        waitUntil("sleep finds it connected", between = idle) { Item.TAILSCALE in VoimaSleep.host(app).record.changes }
        until("off") { lit() == false && shown()?.label == "Tailscale" }
        sleepIsDone()
        screen(true)
        sleepIsDone()
        assertFalse(Tailscale.CONNECT in sent())
    }

    private fun screen(on: Boolean) {
        power.setIsInteractive(on)
        app.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The lid's thread hands work to the cycle's, and back. */
    private fun sleepIsDone() = repeat(2) {
        val done = CountDownLatch(1)
        val host = VoimaSleep.host(app)
        Handler(host.lidLooper).post { Handler(host.cycleLooper).post { done.countDown() } }
        until("the sleep threads") { done.count == 0L }
    }

    @Test fun theShortcutDoesTheSameAndSaysItWithThePanelClosed() {
        installTailscale()
        open()
        runtime.onOverlayVisibilityChanged(false)
        val action = checkNotNull(ShortcutAction.of("TAILSCALE")) { "no such shortcut" }
        ShortcutActions.run(app, ShortcutPick(action))
        until("on") { said.toList() == listOf("Tailscale: on") }
        ShortcutActions.run(app, ShortcutPick(action))
        until("off") { said.toList() == listOf("Tailscale: on", "Tailscale: off") }
        assertTrue(lit() == false)
    }

    private companion object {
        const val KEY = "tailscale"
    }
}
