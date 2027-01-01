package fi.voima.thor.panel.keyboard

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.Selection
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.model.GateRules
import fi.voima.thor.panel.model.GateShortcut
import fi.voima.thor.panel.root.DaemonConnection
import fi.voima.thor.panel.root.DaemonStatus
import fi.voima.thor.panel.root.KeyboardRecord
import fi.voima.thor.panel.root.PanelDaemonClient
import fi.voima.thor.panel.root.PayloadWriter
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.service.ThorPanelService
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.GameSettings
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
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

    /** The records the daemon got from the open keyboard. */
    private val records = Collections.synchronizedList(mutableListOf<List<Int>>())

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
                    if (answered) {
                        for (at in off until off + len step KeyboardRecord.SIZE) {
                            val r = ByteBuffer.wrap(b, at, KeyboardRecord.SIZE).order(ByteOrder.LITTLE_ENDIAN)
                            records += listOf(r.get().toInt(), r.getShort().toInt(), r.getShort().toInt())
                        }
                        return
                    }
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
        runtime.touchpadTouches = false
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

    @Test fun hidingTypeWhileItIsOpenGivesTextFieldsBackToThePlayersOwn() {
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        val main = shadowOf(Looper.getMainLooper())
        fun mode() = ReflectionHelpers.getField<KeyboardView>(host, "view").mode
        val before = runtime.keyboardModes
        try {
            host.toggle()
            main.idle()
            val ime = KeyboardIme()
            assertTrue(host.onKeyboardAsked(ime))
            assertEquals(KeyboardMode.TYPE, mode())

            runtime.keyboardModes = listOf(KeyboardMode.GAME, KeyboardMode.TOUCHPAD)
            main.idle()
            assertEquals(KeyboardMode.GAME, mode())
            assertTrue(!host.onKeyboardAsked(ime))
            assertTrue("Game stays open", host.isOpen)
            assertEquals(KeyboardMode.GAME, mode())
        } finally {
            runtime.keyboardModes = before
            answer.countDown()
            host.destroy()
            main.idle()
        }
    }

    @Test fun aNewPlaceShowsWhileItIsOpen() {
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        val main = shadowOf(Looper.getMainLooper())
        fun view() = ReflectionHelpers.getField<KeyboardView>(host, "view")
        val before = runtime.keyboardPlace
        try {
            runtime.keyboardPlace = KeyPlace.BOTTOM
            host.toggle()
            main.idle()
            assertEquals(KeyPlace.BOTTOM, view().place)
            runtime.keyboardPlace = KeyPlace.FULL
            main.idle()
            assertEquals(KeyPlace.FULL, view().place)
        } finally {
            runtime.keyboardPlace = before
            answer.countDown()
            host.destroy()
            main.idle()
        }
    }

    @Test fun itsOwnThemeAndAccentShowWhileItIsOpenAndThePanelsWithoutThem() {
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        val main = shadowOf(Looper.getMainLooper())
        fun look() = ReflectionHelpers.getField<KeyboardView>(host, "view").look
        val before = runtime.keyboardColours
        val panel = runtime.uiState.value.palette
        try {
            host.toggle()
            main.idle()
            assertEquals(panel.primaryBackground.toArgb(), look().background)
            assertEquals(panel.accent.toArgb(), look().accent)

            val pink = 0xFFEC407A.toInt()
            runtime.keyboardColours = KeyboardColours(PanelThemeId.PAPER, pink)
            main.idle()
            assertEquals(PanelThemes.resolve(PanelThemeId.PAPER).primaryBackground.toArgb(), look().background)
            assertEquals(pink, look().accent)

            runtime.keyboardColours = KeyboardColours(accent = pink)
            main.idle()
            assertEquals(panel.primaryBackground.toArgb(), look().background)
            assertEquals(pink, look().accent)
            assertEquals("the panel keeps its own", panel, runtime.uiState.value.palette)
        } finally {
            runtime.keyboardColours = before
            answer.countDown()
            host.destroy()
            main.idle()
        }
    }

    @Test fun aModeHiddenDuringATextFieldIsNotWhereItGoesBackTo() {
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        val main = shadowOf(Looper.getMainLooper())
        fun mode() = ReflectionHelpers.getField<KeyboardView>(host, "view").mode
        val before = runtime.keyboardModes
        try {
            host.toggle()
            main.idle()
            assertEquals(KeyboardMode.TOUCHPAD, mode())
            assertTrue(host.onKeyboardAsked(KeyboardIme()))

            runtime.keyboardModes = listOf(KeyboardMode.TYPE, KeyboardMode.GAME)
            main.idle()
            host.onKeyboardDone()
            main.idleFor(Duration.ofSeconds(2))
            assertEquals(KeyboardMode.TYPE, mode())
        } finally {
            runtime.keyboardModes = before
            answer.countDown()
            host.destroy()
            main.idle()
        }
    }

    /** What the tile opens over [pkg] on the top screen. As on a Thor, only the selected input method hears which app that is. */
    private fun openedOver(pkg: String, modes: List<KeyboardMode>, oursSelected: Boolean): KeyboardMode {
        RootClient.shared.transport = RootTransport { command ->
            if ("cmd activity stack list" !in command) return@RootTransport null
            "RootTask id=9 bounds=[0,0][1920,1080] displayId=0 userId=0|  taskId=9: $pkg/.Main visible=true topActivity=ComponentInfo{$pkg/$pkg.Main}|"
                .toByteArray()
        }
        val before = runtime.keyboardModes
        val games = VoimaPower.of(app).store
        games.saveGame(GameSettings("com.example.game", park = true))
        runtime.keyboardModes = modes
        answer.countDown()
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        try {
            assertNull("the power features are off", VoimaPower.gameOpen(app))
            host.toggle()
            IoTracker(host).drain()
            assertEquals(oursSelected, selected == InputMethodSwitch(app).ours)
            if (oursSelected) {
                val ime = KeyboardIme()
                ReflectionHelpers.setField(ime, "mInputStarted", true)
                ReflectionHelpers.setField(ime, "mInputEditorInfo", EditorInfo().apply { packageName = pkg })
                host.onFieldChanged(ime)
            }
            return ReflectionHelpers.getField<KeyboardView>(host, "view").mode
        } finally {
            host.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            runtime.keyboardModes = before
            games.removeGame("com.example.game")
        }
    }

    @Test fun overAGameItOpensAsGame() {
        assertEquals(KeyboardMode.GAME, openedOver("com.example.game", KeyboardMode.entries, oursSelected = true))
        assertEquals(KeyboardMode.TOUCHPAD, openedOver("com.example.browser", KeyboardMode.entries, oursSelected = true))
    }

    @Test fun overAGameItOpensAsGameAlsoWithTypeHidden() {
        val noType = listOf(KeyboardMode.GAME, KeyboardMode.TOUCHPAD)
        assertEquals(KeyboardMode.TOUCHPAD, openedOver("com.example.browser", noType, oursSelected = false))
        assertEquals(KeyboardMode.GAME, openedOver("com.example.game", noType, oursSelected = false))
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
        var copies = 0
        val connection: BaseInputConnection = object : BaseInputConnection(View(app), true) {
            override fun performContextMenuAction(id: Int): Boolean {
                if (id == android.R.id.copy) copies++
                return true
            }
        }.apply { editable!!.append(text) }
        val ime = KeyboardIme()

        /** Android starts the input, or starts it again because the app set the text. */
        fun start(cursor: Int, restarting: Boolean, type: Int = InputType.TYPE_CLASS_TEXT) {
            Selection.setSelection(connection.editable, cursor)
            val info = EditorInfo().apply {
                inputType = type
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
            settle()
        }

        fun settle() {
            io.submit {}.get(20, TimeUnit.SECONDS)
            main.idle()
        }

        fun use(connectsAfterMs: Long = 0, block: OpenField.() -> Unit) {
            try {
                host.toggle()
                main.idleFor(Duration.ofMillis(connectsAfterMs))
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

    private fun OpenField.button(code: Int, down: Boolean): Boolean {
        val t = SystemClock.uptimeMillis()
        val e = KeyEvent(t, t, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, 0, 1, 0, 0, InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_GAMEPAD)
        return if (down) ime.onKeyDown(code, e) else ime.onKeyUp(code, e)
    }

    private fun OpenField.controller(): Any? = ReflectionHelpers.getField(host, "controller")

    private fun withController(block: OpenField.() -> Unit) {
        runtime.keyboardController = true
        try {
            OpenField("").use {
                start(0, restarting = false)
                assertEquals(KeyboardMode.TYPE, ReflectionHelpers.getField<KeyboardView>(host, "view").mode)
                block()
            }
        } finally {
            runtime.keyboardController = false
        }
    }

    @Test fun withTheSwitchOffTheControllerIsTheGamesAndNothingIsMade() = OpenField("").use {
        assertFalse(runtime.keyboardController)
        start(0, restarting = false)
        assertFalse(button(KeyEvent.KEYCODE_BUTTON_A, down = true))
        assertFalse(button(KeyEvent.KEYCODE_BUTTON_A, down = false))
        assertNull(controller())
        assertFalse(host.typesWith(listOf(304)))
    }

    @Test fun theControllerTypesOnlyInATextFieldInType() = withController {
        assertTrue(button(KeyEvent.KEYCODE_BUTTON_Y, down = true))
        assertTrue(button(KeyEvent.KEYCODE_BUTTON_Y, down = false))
        assertEquals(" ", connection.editable.toString())
        assertTrue("no shortcut meanwhile", host.typesWith(listOf(308)))
        assertFalse("but one with another button", host.typesWith(listOf(308, 311)))

        ReflectionHelpers.callInstanceMethod<Any?>(
            host, "show", ReflectionHelpers.ClassParameter.from(KeyboardMode::class.java, KeyboardMode.GAME), ReflectionHelpers.ClassParameter.from(Boolean::class.java, false),
        )
        assertFalse(button(KeyEvent.KEYCODE_BUTTON_Y, down = true))
        assertFalse(host.typesWith(listOf(308)))
        assertNull(controller())
    }

    @Test fun aFieldThatIsGoneGivesTheButtonsBackAtOnce() = withController {
        ReflectionHelpers.setField(ime, "mInputStarted", false)
        assertFalse(button(KeyEvent.KEYCODE_BUTTON_B, down = true))
        assertFalse(host.typesWith(listOf(305)))
    }

    @Test fun closedWithAButtonDownThePlayersOwnComesBackAfterItsRelease() = withController {
        val tracker = IoTracker(host)
        assertEquals(InputMethodSwitch(app).ours, selected)
        assertTrue(button(KeyEvent.KEYCODE_BUTTON_B, down = true))
        host.close("test", animate = false)
        tracker.drain()
        assertEquals("not yet", InputMethodSwitch(app).ours, selected)
        assertFalse("a new press is the game's", button(KeyEvent.KEYCODE_BUTTON_A, down = true))
        assertTrue("the end of the old one isn't", button(KeyEvent.KEYCODE_BUTTON_B, down = false))
        tracker.drain()
        assertEquals(theirs, selected)
        assertNull(controller())
    }

    @Test fun aButtonThatNeverComesUpKeepsThePlayersOwnAwayForASecondAtMost() = withController {
        val tracker = IoTracker(host)
        assertTrue(button(KeyEvent.KEYCODE_BUTTON_B, down = true))
        host.close("test", animate = false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ControllerTyping.HELD_MS))
        tracker.drain()
        assertEquals(theirs, selected)
        assertNull(controller())
        assertFalse(host.typesWith(listOf(305)))
    }

    @Test fun aShutdownWaitsForNoButton() = withController {
        assertTrue(button(KeyEvent.KEYCODE_BUTTON_B, down = true))
        host.beforeShutdown()
        assertEquals(theirs, selected)
        assertNull(controller())
    }

    /** The helper gets a click late when a second press could follow, and the field Start confirmed is gone by then. */
    @Test fun whatClosedTheFieldRunsNoShortcutOfItsOwn() = withController {
        assertTrue(button(KeyEvent.KEYCODE_BUTTON_START, down = true))
        assertTrue(button(KeyEvent.KEYCODE_BUTTON_START, down = false))
        host.close("test", animate = false)
        assertTrue(host.typesWith(listOf(315)))
        assertFalse("another button's does", host.typesWith(listOf(304)))
        assertFalse("and one with a button that doesn't type", host.typesWith(listOf(315, 314)))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertFalse(host.typesWith(listOf(315)))
    }

    @Test fun aTouchHidesTheHighlightAndTheSigns() = withController {
        val v = ReflectionHelpers.getField<KeyboardView>(host, "view")
        assertTrue(button(KeyEvent.KEYCODE_DPAD_RIGHT, down = true))
        assertTrue(button(KeyEvent.KEYCODE_DPAD_RIGHT, down = false))
        assertTrue(v.marks.signs)
        assertNotNull(v.marks.key)
        host.touch(MotionEvent.ACTION_DOWN, 560f, 570f)
        assertEquals(KeyMarks(), v.marks)
        assertNull(v.padMark)
        host.touch(MotionEvent.ACTION_CANCEL, 560f, 570f)
    }

    @Test fun eachControllersReleaseGoesWhereItsPressWent() = withController {
        fun b(device: Int, down: Boolean): Boolean {
            val t = SystemClock.uptimeMillis()
            val e = KeyEvent(t, t, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, 0, 0, device, 0, 0, InputDevice.SOURCE_GAMEPAD)
            return if (down) ime.onKeyDown(e.keyCode, e) else ime.onKeyUp(e.keyCode, e)
        }
        ReflectionHelpers.setField(ime, "mInputStarted", false)
        assertFalse("the app has the press of 2", b(2, true))
        ReflectionHelpers.setField(ime, "mInputStarted", true)
        assertTrue("1 types", b(1, true))
        assertFalse("the app gets the release of 2", b(2, false))
        assertTrue(b(1, false))
    }

    /** Asks the service as AYN's does, with the real gate and one shortcut, and gives what the helper is told. */
    private fun asked(vararg shortcut: Int, block: ((String, Boolean) -> Boolean) -> Unit): List<String> {
        val service = Robolectric.buildService(ThorPanelService::class.java).get()
        ReflectionHelpers.setField(service, "runtime", runtime)
        val onButton = ThorPanelService::class.java.getDeclaredMethod("onButton", String::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        val gate = runtime.buttonGate
        val rules = gate.rules
        val report = gate.report
        val told = Collections.synchronizedList(mutableListOf<String>())
        gate.rules = GateRules(listOf(GateShortcut(shortcut.toSet(), ButtonPress.CLICK, 300)))
        gate.report = { code, down -> told += "$code ${if (down) "down" else "up"}" }
        try {
            block { name, down -> onButton.invoke(service, name, down) as Boolean }
        } finally {
            gate.reset()
            gate.rules = rules
            gate.report = report
        }
        return told.toList()
    }

    @Test fun aShortcutWithAButtonThatDoesNotTypeStillRuns() = withController {
        val told = asked(310, 311) { ask ->
            assertFalse(ask("L1", true))
            assertFalse(ask("R1", true))
            assertFalse(ask("R1", false))
            assertFalse(ask("L1", false))
        }
        assertEquals(listOf("310 down", "311 down", "311 up", "310 up"), told)

        val begun = asked(314, 304) { ask ->
            assertTrue(ask("SELECT", true))
            assertTrue("A completes it and doesn't type", ask("A", true))
            assertTrue(ask("A", false))
            assertTrue(ask("SELECT", false))
        }
        assertEquals(listOf("314 down", "304 down", "304 up", "314 up"), begun)
    }

    @Test fun whatTypesIsNoShortcut() = withController {
        val told = asked(315) { ask ->
            assertFalse(ask("START", true))
            assertFalse(ask("START", false))
        }
        assertEquals(emptyList<String>(), told)
        // Not with Type open: then it is the shortcut's.
        ReflectionHelpers.setField(ime, "mInputStarted", false)
        assertEquals(listOf("315 down", "315 up"), asked(315) { ask -> assertTrue(ask("START", true)); assertTrue(ask("START", false)) })
    }

    private fun KeyboardHost.touch(action: Int, x: Float, y: Float) {
        val v = ReflectionHelpers.getField<KeyboardView>(this, "view")
        v.layout(0, 0, 1240, 1080)
        val t = SystemClock.uptimeMillis()
        v.onTouchEvent(MotionEvent.obtain(t, t, action, x, y, 0))
    }

    /** What the daemon got but for the last goodbye, once [last] has arrived. */
    private fun recordsUpTo(last: Int): List<List<Int>> {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (records.toList().none { it[0] == last } && System.nanoTime() < until) Thread.sleep(5)
        return records.toList().takeWhile { it[0] != last }
    }

    /** Ours only hears of the field once it is selected, which can take a while when the bottom screen has to come on first. */
    @Test fun aSlowOpeningStillGoesToTypeForTheFieldThatWasThere() = OpenField("").use(connectsAfterMs = 700) {
        assertEquals(KeyboardMode.TOUCHPAD, ReflectionHelpers.getField<KeyboardView>(host, "view").mode)
        start(0, restarting = false)
        assertEquals(KeyboardMode.TYPE, ReflectionHelpers.getField<KeyboardView>(host, "view").mode)
    }

    @Test fun theTouchpadIsAMouseByDefault() = OpenField("").use {
        host.touch(MotionEvent.ACTION_DOWN, 300f, 870f)
        host.close("test", animate = false)
        assertEquals(listOf(listOf(KeyboardRecord.BUTTON, 0, 1), listOf(KeyboardRecord.BUTTON, 0, 0)), recordsUpTo(KeyboardRecord.RELEASE_ALL))
    }

    @Test fun inTouchModeTheFingerGoesUpWhenTheKeyboardCloses() {
        runtime.touchpadTouches = true
        OpenField("").use {
            host.touch(MotionEvent.ACTION_DOWN, 300f, 870f)
            host.close("test", animate = false)
            assertEquals(
                listOf(KeyboardRecord.TOUCH_SCREEN to 1, KeyboardRecord.TOUCH to 16384, KeyboardRecord.TOUCH_UP to 0, KeyboardRecord.TOUCH_SCREEN to 0),
                recordsUpTo(KeyboardRecord.RELEASE_ALL).map { it[0] to it[1] },
            )
            assertNull(ReflectionHelpers.getField<Any?>(host, "pointerWindow"))
        }
    }

    @Test fun onlyTheTouchpadPageHasTheFingerAndTheChoiceCountsAtOnce() = OpenField("").use {
        fun touching() = ReflectionHelpers.getField<Any?>(host, "pointerWindow") != null
        fun press(x: Float) { host.touch(MotionEvent.ACTION_DOWN, x, 1040f); host.touch(MotionEvent.ACTION_UP, x, 1040f) }
        val main = shadowOf(Looper.getMainLooper())
        assertFalse(touching())
        runtime.touchpadTouches = true
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!touching() && System.nanoTime() < until) { main.idle(); Thread.sleep(5) }
        assertTrue(touching())
        press(620f)  // Game.
        assertFalse(touching())
        press(740f)  // Touchpad.
        assertTrue(touching())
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

    /** Android's own text field empties the clipboard when nothing is selected, and copies a password as dots. */
    @Test fun copyAsksTheAppOnlyForWhatIsSelectedAndNeverForAPassword() = OpenField("knight").use {
        val v = ReflectionHelpers.getField<KeyboardView>(host, "view")
        fun copied(): Int {
            val before = copies
            typist.switchSelecting()
            val copy = v.keys.first { it.act == KeyAct.Copy }
            host.touch(MotionEvent.ACTION_DOWN, copy.centerX, copy.centerY)
            host.touch(MotionEvent.ACTION_UP, copy.centerX, copy.centerY)
            assertFalse(typist.selecting)
            return copies - before
        }
        start(6, restarting = false)
        v.show(KeyboardMode.TYPE, animate = false)
        assertEquals("nothing selected", 0, copied())
        host.onCursorMoved(0, 6)
        assertEquals(1, copied())
        host.onCursorMoved(-1, -1)
        assertEquals("an app that doesn't tell", 1, copied())
        start(6, restarting = false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        host.onCursorMoved(0, 6)
        assertEquals("a password", 0, copied())
    }

    /** Some apps start the field again after each letter, and the languages come from Android's system process. */
    @Test fun aFieldThatTheAppFillsInAgainDoesNotAskForTheLanguages() {
        val chosen = runtime.keyboardLayout
        runtime.keyboardLayout = TypeLayout.QWERTY
        try {
            OpenField("").use {
                start(0, restarting = false)
                runtime.keyboardLayout = TypeLayout.QWERTZ
                start(0, restarting = true)
                assertEquals("not looked up", TypeLayout.QWERTY, typist.typingLayout)
                start(0, restarting = false)
                assertEquals(TypeLayout.QWERTZ, typist.typingLayout)
            }
        } finally {
            runtime.keyboardLayout = chosen
        }
    }

    /** Runs [block] on a Thor with these languages in Android's settings. */
    private fun withLanguages(tags: String, block: () -> Unit) {
        val system = Resources.getSystem()
        val real = Configuration(system.configuration)
        val chosen = runtime.keyboardLayout
        try {
            @Suppress("DEPRECATION")
            system.updateConfiguration(Configuration(real).apply { setLocales(LocaleList.forLanguageTags(tags)) }, system.displayMetrics)
            block()
        } finally {
            @Suppress("DEPRECATION")
            system.updateConfiguration(real, system.displayMetrics)
            runtime.keyboardLayout = chosen
        }
    }

    @Test fun theLanguageKeyLeavesTheLayoutSettingAlone() = withLanguages("en-US,ru-RU") {
        for (layout in listOf(TypeLayout.AUTO, TypeLayout.AZERTY)) {
            runtime.keyboardLayout = layout
            OpenField("").use {
                val before = typist.typingLayout
                typist.switchLayout()
                assertEquals(TypeLayout.RUSSIAN, typist.typingLayout)
                assertEquals("the setting", layout, runtime.keyboardLayout)
                // Voimathor starts again meanwhile.
                val again = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
                val restarted: Typist = ReflectionHelpers.getField(again, "typist")
                assertEquals(TypeLayout.RUSSIAN, restarted.typingLayout)
                restarted.switchLayout()
                assertEquals("its own Latin letters", before, restarted.typingLayout)
                assertEquals(null, runtime.keyboardRussian)
                again.destroy()
            }
        }
    }

    @Test fun russianChosenInLayoutGoesBackToTheLettersChosenBefore() = withLanguages("en-US") {
        runtime.keyboardLayout = TypeLayout.AZERTY
        runtime.keyboardLayout = TypeLayout.RUSSIAN
        OpenField("").use {
            assertEquals(TypeLayout.RUSSIAN, typist.typingLayout)
            typist.switchLayout()
            assertEquals(TypeLayout.AZERTY, typist.typingLayout)
        }
        runtime.keyboardLayout = TypeLayout.QWERTZ
        OpenField("").use {
            assertEquals(TypeLayout.QWERTZ, typist.typingLayout)
            assertEquals("no key left without Russian", null, typist.languageLabel)
        }
    }

    @Test fun russianReachesAnAppWithoutATextFieldOnTheBottomScreen() = withLanguages("ru-RU") {
        runtime.keyboardLayout = TypeLayout.AUTO
        OpenField("").use {
            host.close("closed: the text field is on the bottom screen", animate = false)
            ReflectionHelpers.callInstanceMethod<Any>(ime, "attachBaseContext", ReflectionHelpers.ClassParameter.from(Context::class.java, app))
            val low = host.keysFor(ime)
            host.onKeysShown(ime, low)
            typist.start(TextFieldInfo(), "")
            assertEquals(null, typist.hold("й"))
            typist.type("й")
            typist.shiftDown(0); typist.shiftUp()
            typist.type("б")
            typist.type("1")
            host.onKeysGone(low)
            assertEquals("the digit is a key", "йБ", connection.editable.toString().filter(Char::isLetter))
        }
    }

    private val KeyboardHost.wordsLoaded: Boolean get() = ReflectionHelpers.getField<Any?>(this, "swiper") != null

    /** Whether a finger can swipe. Nobody has yet, so the words aren't loaded. */
    private val KeyboardHost.swipes: Boolean
        get() {
            assertFalse("loaded for nothing", wordsLoaded)
            return ReflectionHelpers.getField<KeyTouches>(this, "touches").swipeable
        }

    @Test fun swipingWorksOnlyWhereTypeTakesWords() = withLanguages("en-US,nl-NL") {
        runtime.keyboardLayout = TypeLayout.AUTO
        OpenField("").use {
            val text = TextFieldInfo(FieldKind.TEXT, suggest = true)
            assertFalse("on the touchpad", host.swipes)
            start(0, restarting = false)
            assertTrue(host.swipes)
            for ((name, type) in listOf(
                "no field" to InputType.TYPE_NULL,
                "password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
                "password in sight" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
                "email" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
                "number" to InputType.TYPE_CLASS_NUMBER,
            )) {
                typist.start(TextFields.of(type, 0), "")
                assertFalse(name, host.swipes)
                typist.start(text, "")
                assertTrue(host.swipes)
            }
            for ((name, type) in listOf(
                "web address" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI),
                "no suggestions" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
                "a list to search" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER),
            )) {
                typist.start(TextFields.of(type, 0), "")
                assertTrue(name, host.swipes)
            }
            typist.start(text, "")
            for (mode in listOf(KeyboardMode.GAME, KeyboardMode.TOUCHPAD)) {
                fun show(m: KeyboardMode) = ReflectionHelpers.callInstanceMethod<Any?>(
                    host, "show", ReflectionHelpers.ClassParameter.from(KeyboardMode::class.java, m), ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                )
                show(mode)
                assertFalse("$mode", host.swipes)
                show(KeyboardMode.TYPE)
                assertTrue(host.swipes)
            }
            runtime.keyboardSwipe = false
            typist.start(text, "")
            assertFalse("switched off", host.swipes)
            runtime.keyboardSwipe = true
            typist.start(text, "")
            assertTrue(host.swipes)
            host.close("test", animate = false)
            assertFalse("closed", host.swipes)
        }
    }

    @Test fun swipingIsForEnglish() {
        for ((languages, layout, on) in listOf(
            Triple("en-US", TypeLayout.AUTO, true),
            Triple("en-US", TypeLayout.AZERTY, false),
            Triple("nl-NL,en-US", TypeLayout.AUTO, false),
            Triple("de-DE", TypeLayout.QWERTY, false),
            // Nobody types these with Latin letters, so those are for English.
            Triple("zh-CN", TypeLayout.AUTO, true),
            Triple("ja-JP,en-US", TypeLayout.AUTO, true),
        )) withLanguages(languages) {
            runtime.keyboardLayout = layout
            OpenField("").use {
                start(0, restarting = false)
                assertEquals("$languages $layout", on, host.swipes)
            }
        }
        withLanguages("en-US,ru-RU") {
            runtime.keyboardLayout = TypeLayout.AUTO
            OpenField("").use {
                start(0, restarting = false)
                typist.switchLayout()
                assertFalse("Russian", host.swipes)
                typist.switchLayout()
                assertTrue(host.swipes)
            }
        }
    }

    @Test fun aSwipeOverTheKeysPutsAWordInTheField() = withLanguages("en-US") {
        runtime.keyboardLayout = TypeLayout.AUTO
        OpenField("").use {
            start(0, restarting = false)
            val v = ReflectionHelpers.getField<KeyboardView>(host, "view")
            val word = "hello".map { c -> v.keys.first { it.label == "$c" } }
            host.touch(MotionEvent.ACTION_DOWN, word[0].centerX, word[0].centerY)
            assertFalse("a tap needs no words", host.wordsLoaded)
            for ((a, b) in word.zipWithNext()) for (i in 1..10) {
                host.touch(MotionEvent.ACTION_MOVE, a.centerX + (b.centerX - a.centerX) * i / 10, a.centerY + (b.centerY - a.centerY) * i / 10)
            }
            assertTrue("they load while the finger moves", host.wordsLoaded)
            host.touch(MotionEvent.ACTION_UP, word.last().centerX, word.last().centerY)
            typist.type(".")
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!connection.editable!!.endsWith('.') && System.nanoTime() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
            assertEquals("hello.", connection.editable.toString())
            host.close("test", animate = false)
            assertFalse("closed", host.wordsLoaded)
        }
    }

    private fun OpenField.swipedWord() {
        start(0, restarting = false)
        typist.awaitSwiped()(listOf("hello", "help"))
        assertEquals("hello world", connection.editable.toString())
        assertEquals(listOf("help"), typist.suggestions)
    }

    /** As the arrows do while Select is on, or a finger on the top screen. */
    private fun OpenField.select(from: Int, to: Int) {
        Selection.setSelection(connection.editable, from, to)
        host.onCursorMoved(from, to)
    }

    @Test fun backspaceDeletesWhatIsSelectedBehindASwipedWord() = OpenField(" world").use {
        swipedWord()
        // The app may take its time to tell the text, so this doesn't wait for it.
        select(5, 11)
        typist.backspace()
        assertEquals("hello", connection.editable.toString())
    }

    @Test fun nothingIsOfferedInPlaceOfWhatIsSelectedBehindASwipedWord() = OpenField(" world").use {
        swipedWord()
        select(5, 11)
        typist.pick(0)
        settle()
        assertEquals("hello world", connection.editable.toString())
        assertEquals(emptyList<String>(), typist.suggestions)
        assertNull("nor asked for", ReflectionHelpers.getField<Any?>(host, "suggester"))
    }

    @Test fun aSwipedWordStaysOneWhenTheAppSetsTheTextAgain() = OpenField(" world").use {
        swipedWord()
        start(5, restarting = true)
        assertTrue(typist.swiped)
        tapAt(11)
        tapAt(5)
        assertFalse("the cursor was elsewhere", typist.swiped)
    }

    @Test fun aFieldThatBecomesAPasswordEndsTheSwipeAtOnce() = withLanguages("en-US") {
        runtime.keyboardLayout = TypeLayout.AUTO
        OpenField("").use {
            start(0, restarting = false)
            val touches = ReflectionHelpers.getField<KeyTouches>(host, "touches")
            val trail = ReflectionHelpers.getField<View>(ReflectionHelpers.getField<KeyboardView>(host, "view"), "trail")
            host.touch(MotionEvent.ACTION_DOWN, 150f, 570f)
            for (i in 1..12) host.touch(MotionEvent.ACTION_MOVE, 150f + 50 * i, 570f)
            assertTrue(touches.swiping)
            assertNotNull(ReflectionHelpers.getField<Any?>(trail, "path"))
            start(0, restarting = false, type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            assertNull("the line", ReflectionHelpers.getField<Any?>(trail, "path"))
            for (i in 1..12) host.touch(MotionEvent.ACTION_MOVE, 750f - 50 * i, 700f)
            assertEquals("the path", 1, touches.path.size)
            host.touch(MotionEvent.ACTION_UP, 150f, 700f)
            assertEquals("", connection.editable.toString())
        }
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

    /** As Android's text field does after each change and each move. */
    private fun OpenField.told(from: Int, to: Int = from) {
        host.onCursorMoved(from, to)
        settle()
    }

    private fun OpenField.wordStaysSwiped(text: String) {
        assertEquals(text, connection.editable.toString())
        assertEquals("$text, offered", listOf("help"), typist.suggestions)
        assertTrue("$text, swiped", typist.swiped)
    }

    @Test fun theAppsEchoOfASwipedWordLeavesItSwiped() {
        for (each in listOf(false, true)) OpenField("one two").use {
            start(3, restarting = false)
            typist.awaitSwiped()(listOf("hello", "help"))
            if (each) told(4)
            told(9)
            wordStaysSwiped("one hello two")
            typist.backspace()
            settle()
            assertEquals("one  two", connection.editable.toString())
        }
    }

    @Test fun anotherWordStaysSwipedAfterItsEcho() = OpenField("one ").use {
        start(4, restarting = false)
        typist.awaitSwiped()(listOf("hello", "help"))
        told(9)
        typist.pick(0)
        settle()
        told(4)
        told(8)
        assertEquals("one help", connection.editable.toString())
        assertTrue(typist.swiped)
    }

    @Test fun aWordSwipedOverASelectedOneStaysSwipedAfterItsEcho() = OpenField("one two three").use {
        start(3, restarting = false)
        Selection.setSelection(connection.editable, 4, 7)
        told(4, 7)
        typist.awaitSwiped()(listOf("hello", "help"))
        told(9)
        wordStaysSwiped("one hello three")
        typist.backspace()
        settle()
        assertEquals("one  three", connection.editable.toString())
    }

    @Test fun aSwipedWordStaysOneInAnAppThatTellsItsCursorLate() = OpenField("").use {
        start(0, restarting = false)
        ReflectionHelpers.setField(host, "cursor", -1)
        typist.awaitSwiped()(listOf("hello", "help"))
        told(5)
        wordStaysSwiped("hello")
    }

    private val sentences = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

    /** Selected, and then the cursor at its right end: after Copy, the right arrow or a tap there. */
    private fun OpenField.selectedBefore(from: Int, to: Int) {
        Selection.setSelection(connection.editable, from, to)
        told(from, to)
        tapAt(to)
    }

    @Test fun behindAWordThatWasSelectedItKnowsTheText() {
        OpenField("Hello. world").use {
            start(12, restarting = false, type = sentences)
            selectedBefore(7, 12)
            typist.type("s")
            assertEquals("Hello. worlds", connection.editable.toString())
        }
        OpenField("\uD83D\uDE00abcd").use {
            start(6, restarting = false)
            selectedBefore(2, 6)
            typist.backspace()
            assertEquals("\uD83D\uDE00abc", connection.editable.toString())
        }
        OpenField("hello").use {
            start(5, restarting = false)
            selectedBefore(0, 5)
            typist.awaitSwiped()(listOf("world"))
            assertEquals("hello world", connection.editable.toString())
        }
    }

    @Test fun aSentenceStartsWithACapitalWhereASelectionToTheLeftWasDeleted() = OpenField("One. two").use {
        start(8, restarting = false, type = sentences)
        Selection.setSelection(connection.editable, 8, 5)
        told(8, 5)
        typist.backspace()
        assertEquals("One. ", connection.editable.toString())
        told(5)
        typist.type("t")
        assertEquals("One. T", connection.editable.toString())
    }

    /** Android doesn't start the input again for a field that kept the focus. */
    @Test fun openedAgainOnTheSameFieldItKnowsTheText() {
        OpenField("").use {
            DirectBootOnboarding.setDone(app, true)
            runtime.keyboardForTextFields = true
            daemonConnected(true)
            start(0, restarting = false, type = sentences)
            "hello".forEach { typist.type("$it") }
            told(5)
            host.close("closed with the arrow")
            settle()
            assertTrue("ours takes it", host.onKeyboardAsked(ime))
            settle()
            typist.type("a")
            assertEquals("Helloa", connection.editable.toString())
        }
    }

    @Test fun openedAgainASwipedWordGetsItsSpace() = OpenField("").use {
        start(0, restarting = false)
        "hello".forEach { typist.type("$it") }
        told(5)
        host.toggle()
        settle()
        host.toggle()
        settle()
        typist.awaitSwiped()(listOf("world"))
        assertEquals("hello world", connection.editable.toString())
    }

    /** It takes ten characters, and drops the rest without a word. */
    private fun limited(text: String, block: OpenField.() -> Unit) = OpenField(text).use {
        connection.editable!!.filters = arrayOf(android.text.InputFilter.LengthFilter(10))
        start(text.length, restarting = false)
        block()
    }

    private fun OpenField.leaves(text: String, act: () -> Unit) {
        act()
        settle()
        assertEquals(text, connection.editable.toString())
    }

    @Test fun afterASwipeThatAFullFieldRefusedBackspaceTakesOneLetter() {
        limited("abcdefghij") {
            typist.awaitSwiped()(listOf("hello", "help"))
            leaves("abcdefghi") { typist.backspace() }
            leaves("abcdefgh") { typist.backspace() }
        }
        limited("abcdefghi") {
            typist.awaitSwiped()(listOf("hello", "help"))
            told(10)
            leaves("abcdefghi") { typist.backspace() }
        }
        limited("abcdefg") {
            typist.awaitSwiped()(listOf("hello", "help"))
            told(8)
            told(10)
            leaves("abcdefg h") { typist.backspace() }
        }
    }

    @Test fun anotherWordForASwipeThatAFullFieldRefusedTakesNothing() = limited("abcdefghij") {
        typist.awaitSwiped()(listOf("hello", "help"))
        leaves("abcdefghij") { typist.pick(0) }
        leaves("abcdefghi") { typist.backspace() }
    }

    @Test fun afterAnEmojiThatAFullFieldRefusedBackspaceTakesOneLetter() = limited("abcdefghij") {
        typist.emoji("\uD83D\uDE00")
        leaves("abcdefghi") { typist.backspace() }
    }

    /** An app that answers at once: the letter only has to come before the keyboard's own thread has handed the answer over. */
    @Test fun aLetterRightAfterAPickedWordComesBehindIt() = OpenField("").use {
        start(0, restarting = false)
        "helo".forEach { typist.type("$it") }
        told(4)
        typist.suggest("helo", listOf("hello"))
        leaves("hello w") { typist.pick(0); typist.type("w") }
    }

    @Test fun aButtonHeldWhileTheHelperIsSlowComesUp() {
        val host = KeyboardHost(app, runtime, isTouchLocked = { false }, panelShowing = { false }, onOpened = {})
        val main = shadowOf(Looper.getMainLooper())
        try {
            host.toggle()
            main.idle()
            assertTrue(asked.await(20, TimeUnit.SECONDS))
            val pad = ReflectionHelpers.getField<TouchpadGestures>(host, "pad")
            pad.down(1, 300f, 300f, 1000)
            pad.up(1, 1050)
            pad.down(1, 300f, 300f, 1100)
            for (i in 1..240) pad.move(1, 300f + 2 * i, 300f)
            pad.up(1, 3100)
            answer.countDown()
            IoTracker(host).drain()
            host.close("test", animate = false)
            assertEquals(0, recordsUpTo(KeyboardRecord.RELEASE_ALL).last { it[0] == KeyboardRecord.BUTTON }[2])
        } finally {
            answer.countDown()
            host.destroy()
            main.idle()
        }
    }

    @Test fun wordsStayWhenTheAppSetsTheSameTextAgain() = OpenField("rec").use {
        start(3, restarting = false)
        typist.suggest("rec", listOf("red"))
        start(3, restarting = true)
        assertEquals(listOf("red"), typist.suggestions)
        assertFalse(typist.swiped)
    }

    /** The keys of the input method's own window, for a field on the bottom screen. */
    private fun OpenField.lowKeys(at: Int): KeyboardView {
        host.close("closed: the text field is on the bottom screen", animate = false)
        ReflectionHelpers.callInstanceMethod<Any>(ime, "attachBaseContext", ReflectionHelpers.ClassParameter.from(Context::class.java, app))
        start(at, restarting = false)
        return host.keysFor(ime).also { host.onKeysShown(ime, it) }
    }

    @Test fun theLowKeysKeepNoTextOnceTheFieldIsDone() = OpenField("my plan").use {
        val low = lowKeys(7)
        typist.type("s")
        assertEquals("my plans", ReflectionHelpers.getField<String>(low, "line"))
        host.onKeysGone(low)
        assertEquals("", ReflectionHelpers.getField<String>(low, "line"))
    }

    @Test fun anArrowHeldOnTheLowKeysGoesOnUntilItIsLetGo() = OpenField("my plan").use {
        val low = lowKeys(7)
        val sent = mutableListOf<Int>()
        ReflectionHelpers.setField(ime, "mInputConnection", object : BaseInputConnection(View(app), true) {
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) sent += event.keyCode
                return true
            }
        })
        settle()
        typist.show(TypePage.SYMBOLS)
        val key = low.keys.first { it.act == KeyAct.Code(Scan.LEFT) }
        touch(low, MotionEvent.ACTION_DOWN, key.centerX, key.centerY)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(KeyTouches.REPEAT_AFTER_MS + 2 * KeyTouches.REPEAT_EVERY_MS + 10))
        assertEquals(List(4) { KeyEvent.KEYCODE_DPAD_LEFT }, sent)
        touch(low, MotionEvent.ACTION_UP, key.centerX, key.centerY)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(4, sent.size)
        host.onKeysGone(low)
    }

    private fun touch(v: KeyboardView, action: Int, x: Float, y: Float) {
        v.layout(0, 0, 1240, 1080)
        val t = SystemClock.uptimeMillis()
        v.onTouchEvent(MotionEvent.obtain(t, t, action, x, y, 0))
    }

    /** It is still down as the window goes, so no release comes. */
    @Test fun aFingerThatLandsOnBackspaceAsTheKeysSlideAwayDeletesNothing() = OpenField("see you at the lake").use {
        start(19, restarting = false)
        val v = ReflectionHelpers.getField<KeyboardView>(host, "view")
        val key = v.keys.first { it.act == KeyAct.Backspace }
        host.close("closed with the arrow")
        assertTrue("slides away", ReflectionHelpers.getField<Any?>(host, "leaving") === v)
        touch(v, MotionEvent.ACTION_DOWN, key.centerX, key.centerY)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals("see you at the lake", connection.editable.toString())
    }

    @Test fun aFingerThatLandsOnTheTouchpadAsItSlidesAwayHoldsNoButton() = OpenField("").use {
        val v = ReflectionHelpers.getField<KeyboardView>(host, "view")
        assertEquals(KeyboardMode.TOUCHPAD, v.mode)
        host.close("closed with the AYN button")
        touch(v, MotionEvent.ACTION_DOWN, 300f, 870f)
        assertFalse(ReflectionHelpers.getField<KeyTouches>(host, "touches").isHeld(KeyAct.Mouse(0)))
    }

    @Test fun aSwipedWordStaysOutOfTheNextFieldAlsoWithAFingerOnTheKeys() = OpenField("").use {
        start(0, restarting = false)
        val late = typist.awaitSwiped()
        val v = ReflectionHelpers.getField<KeyboardView>(host, "view")
        val key = v.keys.first { it.act == KeyAct.Select }
        touch(v, MotionEvent.ACTION_DOWN, key.centerX, key.centerY)
        start(0, restarting = false)
        late(listOf("peter"))
        assertEquals("", connection.editable.toString())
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
