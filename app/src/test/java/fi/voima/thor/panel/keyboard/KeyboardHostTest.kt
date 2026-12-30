package fi.voima.thor.panel.keyboard

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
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
import org.junit.Assert.assertFalse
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
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Opening, closing and idle reconciliation of [KeyboardHost]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardHostTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val transport = RootClient.shared.transport
    private val connect = PanelDaemonClient::class.java.getDeclaredField("connect").apply { isAccessible = true }
    private val realConnect = connect.get(runtime.bridge.daemon)
    @Suppress("UNCHECKED_CAST")
    private val daemonConnection = PanelDaemonClient::class.java.getDeclaredField("_connection").apply { isAccessible = true }
        .get(runtime.bridge.daemon) as MutableStateFlow<Boolean>
    private val realConnected = daemonConnection.value
    private val realForTextFields = runtime.keyboardForTextFields
    private val realOnboardingDone = DirectBootOnboarding.isDone(app)
    private val theirs = "com.example.board/.Ime"
    private val asked = CountDownLatch(1)
    private val answer = CountDownLatch(1)

    private var selected: String?
        get() = Settings.Secure.getString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        set(v) { Settings.Secure.putString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, v) }

    private var enabled: String?
        get() = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_INPUT_METHODS)
        set(v) { Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_INPUT_METHODS, v) }

    private fun fakeDaemon(waitForAnswer: Boolean): DaemonConnection {
        if (waitForAnswer) {
            asked.countDown()
            assertTrue(answer.await(20, TimeUnit.SECONDS))
        }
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
        val slow: (Int) -> DaemonConnection? = { fakeDaemon(waitForAnswer = true) }
        connect.set(runtime.bridge.daemon, slow)
        shadowOf(app.getSystemService(InputMethodManager::class.java)).setInputMethodInfoList(
            listOf(theirs, InputMethodSwitch(app).ours).map { imeId ->
                val (pkg, cls) = imeId.split('/')
                InputMethodInfo(pkg, pkg + cls, pkg, null)
            },
        )
        runtime.keyboardForTextFields = false
        selected = theirs
        enabled = theirs
    }

    @After fun restore() {
        runtime.keyboardForTextFields = realForTextFields
        DirectBootOnboarding.setDone(app, realOnboardingDone)
        daemonConnection.value = realConnected
        connect.set(runtime.bridge.daemon, realConnect)
        RootClient.shared.transport = transport
    }

    private class IoTracker(host: KeyboardHost) {
        private val io = KeyboardHost::class.java.getDeclaredField("io").apply { isAccessible = true }.get(host) as ThreadPoolExecutor
        private var barriers = 0L

        val submissions: Long get() = io.taskCount - barriers

        fun drain() {
            val done = CountDownLatch(1)
            barriers++
            io.execute(done::countDown)
            assertTrue(done.await(20, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun countingSwitch(reads: AtomicInteger) = InputMethodSwitch(
        app,
        readSetting = { key ->
            reads.incrementAndGet()
            Settings.Secure.getString(app.contentResolver, key)
        },
    )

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

    /** The open keyboard in a field that holds [text], as Android tells an input method about it. */
    private inner class OpenField(text: String) {
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        val typist: Typist = ReflectionHelpers.getField(host, "typist")
        private val main = shadowOf(Looper.getMainLooper())
        private val io: ExecutorService = ReflectionHelpers.getField(host, "io")
        private val connection = BaseInputConnection(View(app), true).apply { editable!!.append(text) }
        private val ime = KeyboardIme()

        /** Android starts the input, or starts it again because the app set the text. */
        fun start(cursor: Int, restarting: Boolean) {
            Selection.setSelection(connection.editable, cursor)
            val info = EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT
                initialSelStart = cursor
                initialSelEnd = cursor
                setInitialSurroundingText(connection.editable.toString())
            }
            ReflectionHelpers.setField(ime, "mInputStarted", true)
            ReflectionHelpers.setField(ime, "mInputEditorInfo", info)
            ime.onStartInput(info, restarting)
        }

        fun tapAt(cursor: Int) {
            Selection.setSelection(connection.editable, cursor)
            host.onCursorMoved(cursor, cursor)
            io.submit {}.get(20, TimeUnit.SECONDS)
            main.idle()
        }

        fun use(block: OpenField.() -> Unit) {
            try {
                host.toggle()
                answer.countDown()
                io.submit {}.get(20, TimeUnit.SECONDS)
                main.idle()
                assertTrue("open", host.isOpen)
                ReflectionHelpers.setField(ime, "mInputConnection", connection)
                ReflectionHelpers.setStaticField(KeyboardIme::class.java, "current", ime)
                block()
            } finally {
                ReflectionHelpers.setStaticField(KeyboardIme::class.java, "current", null)
                answer.countDown()
                host.destroy()
                main.idle()
            }
        }
    }

    @Test fun aFieldThatTheAppFillsInAgainKeepsThePageAndCaps() = OpenField("12").use {
        start(2, restarting = false)
        typist.show(TypePage.SYMBOLS)
        start(2, restarting = true)
        assertEquals(TypePage.SYMBOLS, typist.page)
        typist.show(TypePage.LETTERS)
        repeat(2) { typist.shiftDown(10_000L + it * 100); typist.shiftUp() }
        start(2, restarting = true)
        assertEquals(ShiftState.CAPS, typist.shift)
        // Another field starts as always.
        typist.show(TypePage.SYMBOLS)
        start(2, restarting = false)
        assertEquals(TypePage.LETTERS, typist.page)
        assertEquals(ShiftState.OFF, typist.shift)
    }

    @Test fun insideAWordNoWordsAreOffered() = OpenField("recieve it").use {
        fun offered(word: String): List<String> {
            typist.suggest(word, listOf("red"))
            return typist.suggestions
        }
        start(7, restarting = false)
        assertEquals(listOf("red"), offered("recieve"))
        tapAt(3)
        assertEquals("after a tap in it", "rec", typist.word)
        assertEquals(emptyList<String>(), offered("rec"))
        tapAt(7)
        assertEquals("behind it", listOf("red"), offered("recieve"))
        start(3, restarting = false)
        assertEquals("a field that opens there", emptyList<String>(), offered("rec"))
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

    @Test fun idleReconcilesSkipWorkerAndSettingsReadsAfterStartupCheck() {
        val reads = AtomicInteger(0)
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {}, inputMethods = countingSwitch(reads))
        try {
            val tracker = IoTracker(host)
            tracker.drain()
            assertEquals(1L, tracker.submissions)
            assertEquals(2, reads.get())

            repeat(9) {
                host.reconcile()
                tracker.drain()
            }
            assertEquals(1L, tracker.submissions)
            assertEquals(2, reads.get())
        } finally {
            host.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun startupRecoveryStillRestoresPlayersImeWhenOursWasLeftSelected() {
        val reads = AtomicInteger(0)
        val switch = countingSwitch(reads)
        selected = switch.ours
        enabled = "$theirs:${switch.ours}"

        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {}, inputMethods = switch)
        try {
            val tracker = IoTracker(host)
            tracker.drain()
            assertEquals(theirs, selected)
            assertEquals(theirs, enabled)

            // One extra verification after selectionObserver fires on recovery, then idle calls skip.
            host.reconcile()
            tracker.drain()
            val afterSettleSubmissions = tracker.submissions
            val afterSettleReads = reads.get()

            repeat(5) {
                host.reconcile()
                tracker.drain()
            }
            assertEquals(afterSettleSubmissions, tracker.submissions)
            assertEquals(afterSettleReads, reads.get())
        } finally {
            host.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun togglingKeyboardForTextFieldsOnThenOffResetsIdleSkipAndRestoresCleanly() {
        DirectBootOnboarding.setDone(app, true)
        daemonConnection.value = true
        val reads = AtomicInteger(0)
        val switch = countingSwitch(reads)
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {}, inputMethods = switch)
        try {
            val tracker = IoTracker(host)
            tracker.drain()
            assertEquals(1L, tracker.submissions)
            assertEquals(2, reads.get())

            runtime.keyboardForTextFields = true
            host.reconcile()
            tracker.drain()
            assertEquals(switch.ours, selected)
            assertTrue(switch.ours in KeyboardSelection.ids(enabled))

            runtime.keyboardForTextFields = false
            host.reconcile()
            tracker.drain()
            assertEquals(theirs, selected)
            assertEquals(theirs, enabled)

            // Settle any observer notification from restoring theirs, then verify idle skip resumes.
            host.reconcile()
            tracker.drain()
            val settledSubmissions = tracker.submissions
            val settledReads = reads.get()

            repeat(5) {
                host.reconcile()
                tracker.drain()
            }
            assertEquals(settledSubmissions, tracker.submissions)
            assertEquals(settledReads, reads.get())
        } finally {
            host.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun openingAndClosingKeyboardResetsIdleSkipAndRestoresCleanly() {
        val instant: (Int) -> DaemonConnection? = { fakeDaemon(waitForAnswer = false) }
        connect.set(runtime.bridge.daemon, instant)
        val reads = AtomicInteger(0)
        val switch = countingSwitch(reads)
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {}, inputMethods = switch)
        try {
            val tracker = IoTracker(host)
            tracker.drain()
            assertEquals(1L, tracker.submissions)

            host.toggle()
            assertTrue(host.isOpen)
            tracker.drain()
            assertEquals(switch.ours, selected)

            host.toggle()
            assertFalse(host.isOpen)
            tracker.drain()
            assertEquals(theirs, selected)
            assertEquals(theirs, enabled)

            host.reconcile()
            tracker.drain()
            val settledSubmissions = tracker.submissions
            val settledReads = reads.get()

            repeat(5) {
                host.reconcile()
                tracker.drain()
            }
            assertEquals(settledSubmissions, tracker.submissions)
            assertEquals(settledReads, reads.get())
        } finally {
            host.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun imeStartAndSelectionChangeResetIdleSkip() {
        val reads = AtomicInteger(0)
        val switch = countingSwitch(reads)
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {}, inputMethods = switch)
        try {
            val tracker = IoTracker(host)
            tracker.drain()
            assertEquals(1L, tracker.submissions)
            assertEquals(2, reads.get())

            host.onImeStarted()
            host.reconcile()
            tracker.drain()
            assertEquals(2L, tracker.submissions)
            assertEquals(4, reads.get())

            // External selection change notifies selectionObserver and forces next reconcile to restore.
            selected = switch.ours
            shadowOf(Looper.getMainLooper()).idle()
            host.reconcile()
            tracker.drain()
            assertEquals(theirs, selected)
        } finally {
            host.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
