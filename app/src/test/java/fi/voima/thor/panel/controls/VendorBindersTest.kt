package fi.voima.thor.panel.controls

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The launcher's Recents and the vendor's Home listener, through a reboot, an update and a crash of the other app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VendorBindersTest {
    /** Binds like Android: [installed] is false before the first unlock and while the other app is being replaced. */
    private class Binds(base: Context) : ContextWrapper(base) {
        var installed = true
        var attempts = 0
        var held: ServiceConnection? = null

        override fun getApplicationContext(): Context = this

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            attempts++
            held = conn
            return installed
        }

        override fun unbindService(conn: ServiceConnection) {
            require(held === conn) { "not bound" }
            held = null
        }

        fun connect(service: Binder) = held!!.onServiceConnected(NAME, service)
    }

    private class Remote : Binder() {
        val calls = mutableListOf<Int>()
        var alive = true

        override fun isBinderAlive() = alive

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            calls += code
            reply?.writeNoException()
            return true
        }
    }

    private val binds = Binds(ApplicationProvider.getApplicationContext())
    private val shell = mutableListOf<String>()
    private val recents = OverviewProxyBinder(binds, RootShellControlBackend { shell += it; Result.success(null) })
    private val home = MappingServiceBinder(binds) { true }

    @Test fun recentsRefusedAtBootUsesTheLauncherOnceItIsThere() {
        binds.installed = false
        assertFalse(recents.bind())
        assertNull("a refused binding is given back", binds.held)

        binds.installed = true
        assertTrue(recents.toggleBottomRecents())
        assertEquals(listOf("input -d 4 keyevent 187"), shell)

        val launcher = Remote().also(binds::connect)
        assertTrue(recents.toggleBottomRecents())
        assertEquals(listOf(OverviewProxyBinder.TX_TOGGLE_OVERVIEW_DISPLAY), launcher.calls)
        assertEquals(1, shell.size)
    }

    @Test fun recentsFollowsAnUpdatedLauncher() {
        recents.bind()
        val old = Remote().also(binds::connect)
        old.alive = false
        val conn = binds.held!!
        conn.onServiceDisconnected(NAME)
        conn.onBindingDied(NAME)
        assertEquals("bound again", 2, binds.attempts)

        assertTrue(recents.toggleBottomRecents())
        assertEquals("the key event until the new one answers", 1, shell.size)

        val new = Remote().also(binds::connect)
        assertTrue(recents.toggleBottomRecents())
        assertEquals(listOf(OverviewProxyBinder.TX_TOGGLE_OVERVIEW_DISPLAY), new.calls)
        assertEquals(emptyList<Int>(), old.calls)
        assertEquals(1, shell.size)
    }

    /** Refused while the update is still being installed: the next press asks again. */
    @Test fun recentsRefusedDuringTheUpdateRecoversOnUse() {
        recents.bind()
        Remote().also(binds::connect)
        val conn = binds.held!!
        binds.installed = false
        conn.onBindingDied(NAME)
        assertNull(binds.held)
        binds.installed = true
        recents.toggleBottomRecents()
        val new = Remote().also(binds::connect)
        recents.toggleBottomRecents()
        assertEquals(1, new.calls.size)
    }

    /** Android starts a crashed service again on the same binding. */
    @Test fun aCrashNeedsNoSecondBinding() {
        recents.bind()
        Remote().also(binds::connect)
        binds.held!!.onServiceDisconnected(NAME)
        recents.toggleBottomRecents()
        assertEquals(1, binds.attempts)
        assertEquals(1, shell.size)
        val again = Remote().also(binds::connect)
        recents.toggleBottomRecents()
        assertEquals(1, again.calls.size)
    }

    @Test fun theHomeListenerFollowsAnUpdatedVendorApp() {
        binds.installed = false
        assertFalse(home.connect())
        binds.installed = true
        assertTrue(home.connect())
        val first = Remote().also(binds::connect)
        assertEquals(listOf(MappingServiceBinder.TX_REGISTER_LISTENER), first.calls)

        binds.held!!.onBindingDied(NAME)
        assertEquals("refused, bound, bound again", 3, binds.attempts)
        val second = Remote().also(binds::connect)
        assertEquals(listOf(MappingServiceBinder.TX_REGISTER_LISTENER), second.calls)

        home.disconnect()
        assertEquals(MappingServiceBinder.TX_UNREGISTER_LISTENER, second.calls.last())
        assertNull(binds.held)
    }

    @Test fun nothingBindsAgainAfterTheServiceStopped() {
        recents.bind()
        val conn = binds.held!!
        recents.unbind()
        conn.onBindingDied(NAME)
        assertEquals(1, binds.attempts)
        assertNull(binds.held)
    }

    private companion object {
        val NAME = ComponentName("other", "Service")
    }
}
