package fi.voima.thor.panel.controls

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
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
        var refuses = emptySet<String>()

        private val deaths = mutableListOf<IBinder.DeathRecipient>()

        override fun isBinderAlive() = alive

        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
            deaths += recipient
        }

        fun die() {
            alive = false
            deaths.forEach { it.binderDied() }
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            calls += code
            if (code == MappingServiceBinder.TX_REGISTER_LISTENER) {
                data.enforceInterface(MappingServiceBinder.DESCRIPTOR_SERVER_API)
                data.readStrongBinder()
                if (data.createStringArray()!!.any { it in refuses }) return false
            }
            reply?.writeNoException()
            return true
        }
    }

    private val binds = Binds(ApplicationProvider.getApplicationContext())
    private val shell = mutableListOf<String>()
    private val recents = OverviewProxyBinder(binds, RootShellControlBackend { shell += it; Result.success(null) })
    private val home = MappingServiceBinder(binds) { _, _ -> true }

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

    /** As the Thor sends it: a 1, the button's name, 1 for down or 0 for up, and five more numbers. */
    private fun buttonEvent(name: String, down: Boolean, answer: Boolean): Pair<List<Pair<String, Boolean>>, Int> {
        val asked = mutableListOf<Pair<String, Boolean>>()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        data.writeInterfaceToken(MappingServiceBinder.DESCRIPTOR_INPUT_LISTENER)
        data.writeInt(1)
        data.writeString(name)
        data.writeInt(if (down) 1 else 0)
        repeat(5) { data.writeInt(0) }
        data.setDataPosition(0)
        assertTrue(MappingServiceBinder.handleInputEventParcel(data, reply) { n, d -> asked += n to d; answer })
        reply.setDataPosition(0)
        reply.readException()
        return asked to reply.readInt()
    }

    @Test fun aButtonIsReadAndAnsweredAsTheMappingServiceSendsIt() {
        assertEquals(listOf("HOME" to true) to 0, buttonEvent("HOME", down = true, answer = false))
        assertEquals(listOf("SELECT" to false) to 1, buttonEvent("SELECT", down = false, answer = true))
    }

    @Test fun theServiceIsAskedAgainWhenTheButtonsChange() {
        val heard = mutableListOf<Set<String>>()
        val buttons = MappingServiceBinder(binds, onListening = { heard += it }) { _, _ -> true }
        buttons.connect()
        val service = Remote().also(binds::connect)
        assertEquals(listOf(setOf("HOME")), heard)
        buttons.listen(setOf("HOME"))
        assertEquals("nothing new to ask", 1, service.calls.size)
        buttons.listen(setOf("HOME", "SELECT"))
        assertEquals(
            listOf(MappingServiceBinder.TX_REGISTER_LISTENER, MappingServiceBinder.TX_UNREGISTER_LISTENER, MappingServiceBinder.TX_REGISTER_LISTENER),
            service.calls,
        )
        assertEquals(setOf("HOME", "SELECT"), heard.last())
        binds.held!!.onServiceDisconnected(NAME)
        assertEquals("gone, so nothing is asked", emptySet<String>(), heard.last())
    }

    @Test fun aServiceThatRefusesBackStillGivesTheOtherButtons() {
        val heard = mutableListOf<Set<String>>()
        val buttons = MappingServiceBinder(binds, onListening = { heard += it }) { _, _ -> true }
        buttons.connect()
        Remote().also { it.refuses = setOf("BACK") }.also(binds::connect)
        buttons.listen(setOf("HOME", "SELECT", "BACK"))
        assertEquals(setOf("HOME", "SELECT"), heard.last())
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

        assertTrue("again, after AYN's panel registered its own", home.connect())
        assertEquals(MappingServiceBinder.TX_REGISTER_LISTENER, second.calls.last())
        assertEquals("on the same binding", 3, binds.attempts)

        home.disconnect()
        assertEquals(MappingServiceBinder.TX_UNREGISTER_LISTENER, second.calls.last())
        assertNull(binds.held)
    }

    @Test fun aServiceClosedToAppsComesFromRoot() {
        binds.installed = false
        val waiting = mutableListOf<Pair<Long, () -> Unit>>()
        val heard = mutableListOf<Set<String>>()
        var running: Remote? = null
        val buttons = MappingServiceBinder(binds, { heard += it }, { running }, { ms, block -> waiting += ms to block }) { _, _ -> true }
        fun next() = waiting.removeAt(0).also { it.second() }.first

        assertFalse(buttons.connect())
        buttons.connect()
        assertEquals("asked once at a time, and never on the caller's thread", 1, waiting.size)
        next()
        assertTrue("not running yet, so it asks again later", waiting.single().first > 0)

        val first = Remote().also { running = it }
        next()
        assertEquals(listOf(MappingServiceBinder.TX_REGISTER_LISTENER), first.calls)
        assertEquals(setOf("HOME"), heard.last())
        buttons.listen(setOf("HOME", "SELECT"))
        assertEquals(setOf("HOME", "SELECT"), heard.last())
        assertTrue(waiting.isEmpty())

        val second = Remote().also { running = it }
        first.die()
        assertEquals("gone, so nothing is asked", emptySet<String>(), heard.last())
        next()
        assertEquals("the new one gets the same buttons", setOf("HOME", "SELECT"), heard.last())

        buttons.disconnect()
        assertEquals(MappingServiceBinder.TX_UNREGISTER_LISTENER, second.calls.last())
        second.die()
        assertTrue("stopped, so nobody asks", waiting.isEmpty())
    }

    @Test fun rootIsNotAskedForAServiceThatIsOpen() {
        val buttons = MappingServiceBinder(binds, fromRoot = { error("asked") }, later = { _, block -> block() }) { _, _ -> true }
        assertTrue(buttons.connect())
        Remote().also(binds::connect)
        assertTrue(buttons.connect())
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
