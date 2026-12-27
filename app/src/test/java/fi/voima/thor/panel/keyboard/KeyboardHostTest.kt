package fi.voima.thor.panel.keyboard

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.root.DaemonConnection
import fi.voima.thor.panel.root.DaemonStatus
import fi.voima.thor.panel.root.PanelDaemonClient
import fi.voima.thor.panel.root.PayloadWriter
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Opening and closing the keyboard while the daemon is still making the virtual one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardHostTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val transport = RootClient.shared.transport
    private val connect = PanelDaemonClient::class.java.getDeclaredField("connect").apply { isAccessible = true }
    private val realConnect = connect.get(runtime.bridge.daemon)
    private val theirs = "com.example.board/.Ime"
    private val asked = CountDownLatch(1)
    private val answer = CountDownLatch(1)

    private var selected: String?
        get() = Settings.Secure.getString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        set(v) { Settings.Secure.putString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, v) }

    /** A daemon that takes its time and then makes the keyboard. */
    private fun slowDaemon(): DaemonConnection {
        asked.countDown()
        assertTrue(answer.await(20, TimeUnit.SECONDS))
        val replies = LinkedBlockingQueue<Int>()
        return DaemonConnection(
            object : InputStream() {
                override fun read() = replies.take()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val first = read()
                    if (first < 0) return -1
                    b[off] = first.toByte()
                    return 1
                }
            },
            object : OutputStream() {
                private var answered = false
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (answered) return
                    answered = true
                    val id = ByteBuffer.wrap(b, off, len).order(ByteOrder.LITTLE_ENDIAN).getInt(off + 4)
                    PayloadWriter().writeI32(id).writeI32(DaemonStatus.OK).writeI32(0).toByteArray().forEach { replies.add(it.toInt() and 0xff) }
                }
            },
        ) { replies.add(-1) }
    }

    @Before fun aThorWithBothScreens() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        RootClient.shared.transport = RootTransport { throw IllegalStateException("no root in this test") }
        val slow: (Int) -> DaemonConnection? = { slowDaemon() }
        connect.set(runtime.bridge.daemon, slow)
        shadowOf(app.getSystemService(InputMethodManager::class.java)).setInputMethodInfoList(
            listOf(theirs, InputMethodSwitch(app).ours).map { id ->
                val (pkg, cls) = id.split('/')
                InputMethodInfo(pkg, pkg + cls, pkg, null)
            },
        )
        selected = theirs
    }

    @After fun restore() {
        connect.set(runtime.bridge.daemon, realConnect)
        RootClient.shared.transport = transport
    }

    @Test fun closedBeforeTheDaemonAnswersThePlayersOwnComesBack() {
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        try {
            host.toggle()
            assertTrue("opened", host.isOpen)
            assertTrue(asked.await(20, TimeUnit.SECONDS))
            host.toggle()
            assertTrue("closed", !host.isOpen)
            answer.countDown()

            val io = KeyboardHost::class.java.getDeclaredField("io").apply { isAccessible = true }.get(host) as ExecutorService
            val done = CountDownLatch(1)
            io.execute(done::countDown)
            assertTrue(done.await(20, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(theirs, selected)
        } finally {
            host.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun openedAgainAtOnceATextFieldStillSwitchesItToType() {
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        val main = shadowOf(Looper.getMainLooper())
        fun mode() = ReflectionHelpers.getField<KeyboardView>(host, "view").mode
        try {
            host.toggle()
            main.idleFor(Duration.ofMillis(300))
            host.toggle()
            host.toggle()
            // The first opening's half second is over, the second one's isn't.
            main.idleFor(Duration.ofMillis(300))
            assertEquals(KeyboardMode.TOUCHPAD, mode())

            val ime = KeyboardIme()
            ReflectionHelpers.setField(ime, "mInputStarted", true)
            ReflectionHelpers.setField(ime, "mInputEditorInfo", EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT })
            host.onFieldChanged(ime)
            assertEquals(KeyboardMode.TYPE, mode())
        } finally {
            answer.countDown()
            host.destroy()
            main.idle()
        }
    }

    /** Asks for a keyboard in a field that the player's own then takes, and counts the root calls that wait for its end. */
    private fun lent(minutes: Long, whileLent: (host: KeyboardHost) -> Unit = {}): List<Long> {
        val asks = Collections.synchronizedList(mutableListOf<Long>())
        val showing = AtomicBoolean(true)
        RootClient.shared.transport = RootTransport { command ->
            if ("dumpsys input_method" !in command) return@RootTransport null
            asks += SystemClock.uptimeMillis()
            (if (showing.get()) "1" else "0").toByteArray()
        }
        DirectBootOnboarding.setDone(app, true)
        runtime.keyboardForTextFields = true
        daemonConnected(true)
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        val main = shadowOf(Looper.getMainLooper())
        val io = KeyboardHost::class.java.getDeclaredField("io").apply { isAccessible = true }.get(host) as ExecutorService
        fun pass(seconds: Long) = repeat(seconds.toInt()) {
            main.idleFor(Duration.ofSeconds(1))
            io.submit {}.get(20, TimeUnit.SECONDS)
            main.idle()
        }
        try {
            pass(1)
            assertEquals("the player types with their own", theirs, selected)
            whileLent(host)
            pass(minutes * 60)
            val counted = asks.toList()
            showing.set(false)
            // One wait of 5 s, and a moment to select it.
            pass(7)
            if (runtime.bridge.isDaemonConnected) assertEquals("ours is back", InputMethodSwitch(app).ours, selected)
            return counted
        } finally {
            host.destroy()
            main.idle()
            runtime.keyboardForTextFields = false
            daemonConnected(false)
            DirectBootOnboarding.clear(app)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun daemonConnected(on: Boolean) {
        val field = PanelDaemonClient::class.java.getDeclaredField("_connection").apply { isAccessible = true }
        (field.get(runtime.bridge.daemon) as MutableStateFlow<Boolean>).value = on
    }

    @Test fun aKeyboardThatStaysOpenIsAskedAboutLessOften() {
        val asks = lent(minutes = 10)
        val first = asks.count { it - asks.first() < 60_000 }
        assertTrue("every 2 s in the first minute, was $first", first in 29..31)
        assertTrue("in ten minutes ${asks.size}", asks.size <= 31 + 9 * 60 / 5 + 1)
    }

    @Test fun nothingIsAskedWhileOursCouldNotOpenAnyway() {
        val asks = lent(minutes = 1) { daemonConnected(false) }
        assertTrue("asked ${asks.size} times", asks.size <= 1)
    }
}
