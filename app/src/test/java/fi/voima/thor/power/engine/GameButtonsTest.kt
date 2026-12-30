package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.ControllerStyle.DISABLED
import fi.voima.thor.panel.controls.ControllerStyle.ODIN
import fi.voima.thor.panel.controls.ControllerStyle.XBOX
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** An app's own controller layout, and every way the player's has to come back. */
@RunWith(RobolectricTestRunner::class)
class GameButtonsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE)
    private var store = PowerStore(prefs)
    private val port = FakePort()
    private val loop = FakeLoop()
    private var boot = 1
    private var connection = 0
    private var front: String? = null
    private var shown = true

    private val xboxGame = "com.studio.xbox"
    private val other = "com.studio.other"
    private val nintendoGame = "com.studio.nintendo"

    private var engine = newEngine()

    init {
        store.setManage(true)
        store.setPerGame(true)
        store.saveGame(GameSettings(xboxGame, buttons = XBOX))
        store.saveGame(GameSettings(nintendoGame, buttons = ODIN))
        pick(ODIN)
    }

    private fun newEngine() = PowerEngine(
        store, port, port.fs, { Readings(cpuC = 50, gpuC = 45) }, loop, FakeWakeLock(),
        vendorFanMode = { 4 }, vendorPerfMode = { 0 }, now = { loop.now }, vendorLayout = ::layout, boot = { boot },
    ).also { e ->
        e.addTickListener {
            e.setGame(front)
            e.setGameShown(shown)
        }
        e.addStopListener { e.setGame(null) }
    }

    private fun layout() = ControllerStyle.fromModeValue(port.settings.getValue("temp_abxy_layout_mode").toInt()).also {
        assertEquals("the three settings belong together", it.flipButtonLayout.toString(), port.settings["flip_button_layout"])
        assertEquals(it.noCreateGamepadLayout.toString(), port.settings["no_create_gamepad_button_layout"])
    }

    /** What AYN's settings or the panel's own tile write. */
    private fun pick(style: ControllerStyle) {
        port.settings["temp_abxy_layout_mode"] = style.modeValue.toString()
        port.settings["flip_button_layout"] = style.flipButtonLayout.toString()
        port.settings["no_create_gamepad_button_layout"] = style.noCreateGamepadLayout.toString()
    }

    private fun start(run: Boolean = true, screenOn: Boolean = true) {
        engine.start(run, screenOn)
        loop.runReady()
        if (port.started) port.up(++connection)
        loop.runReady()
    }

    private fun play(pkg: String?) {
        front = pkg
        shown = true
        tick()
    }

    private fun tick() = loop.advance(1_000)

    /** The process is gone and a new one starts, after the helper gave back what it held if [helperLived]. */
    private fun newProcess(helperLived: Boolean) {
        if (helperLived) port.stop() else port.started = false
        port.connected = false
        front = null
        // The old engine's ticks must not go on.
        port.watch { }
        loop.clear()
        store = PowerStore(prefs)
        engine = newEngine()
    }

    @Test fun anAppHasItsOwnLayoutOnlyWhileItIsInFront() {
        start()
        play(other)
        assertEquals(ODIN, layout())
        play(xboxGame)
        assertEquals(XBOX, layout())
        assertEquals(ODIN, engine.ownButtons.value)
        play(other)
        assertEquals(ODIN, layout())
        assertNull(engine.ownButtons.value)
        assertNull(store.ledger.layout)
    }

    @Test fun homeGivesItBackBeforeTheGameCountsAsClosed() {
        start()
        play(xboxGame)
        shown = false
        tick()
        assertEquals(ODIN, layout())
        shown = true
        tick()
        assertEquals(XBOX, layout())
    }

    @Test fun fromOneAppWithALayoutToTheNext() {
        start()
        play(xboxGame)
        play(nintendoGame)
        assertEquals(ODIN, layout())
        assertNull(store.ledger.layout)
        pick(XBOX)
        play(xboxGame)
        assertNull(store.ledger.layout)
        play(nintendoGame)
        assertEquals(ODIN, layout())
        play(null)
        assertEquals(XBOX, layout())
    }

    @Test fun sleepGivesItBackAndWakingTheGameSetsItAgain() {
        start()
        play(xboxGame)
        engine.setScreen(false)
        loop.runReady()
        assertEquals(ODIN, layout())
        engine.setScreen(true)
        tick()
        assertEquals(XBOX, layout())
    }

    @Test fun aLayoutPickedInTheAppStaysAndIsTheUsualOneFromThen() {
        start()
        play(xboxGame)
        pick(ODIN)
        tick()
        tick()
        assertEquals(ODIN, layout())
        play(other)
        assertEquals(ODIN, layout())
        play(xboxGame)
        assertEquals("the app's own again on the next visit", XBOX, layout())

        pick(DISABLED)
        play(other)
        assertEquals(DISABLED, layout())
        play(xboxGame)
        assertEquals("no gamepad stays no gamepad", DISABLED, layout())
    }

    @Test fun theHelperGivesItBackWhenVoimathorGoesAway() {
        start()
        play(xboxGame)
        assertEquals(ODIN, port.pushes.last().layoutBefore)
        newProcess(helperLived = true)
        assertEquals(ODIN, layout())
        start()
        assertEquals(ODIN, layout())
        assertNull(store.ledger.layout)
    }

    @Test fun aPickMadeWhileVoimathorWasAwayIsKept() {
        start()
        play(xboxGame)
        newProcess(helperLived = true)
        pick(XBOX)
        start()
        assertEquals(XBOX, layout())
        assertNull(store.ledger.layout)
    }

    @Test fun afterARestartOfTheThorTheNextStartGivesItBack() {
        start()
        play(xboxGame)
        boot++
        newProcess(helperLived = false)
        assertEquals(XBOX, layout())
        start()
        assertEquals(ODIN, layout())
        assertNull(store.ledger.layout)
    }

    @Test fun andAlsoWithManagePowerOff() {
        for (screenOn in listOf(true, false)) {
            pick(ODIN)
            start()
            play(xboxGame)
            assertEquals(XBOX, layout())
            boot++
            newProcess(helperLived = false)
            start(run = false, screenOn = screenOn)
            assertEquals(ODIN, layout())
            assertNull(store.ledger.layout)
            assertTrue("the helper isn't kept for it", !port.started)
            newProcess(helperLived = false)
        }
    }

    @Test fun managePowerOffAndPerGameSettingsOffGiveItBack() {
        start()
        play(xboxGame)
        store.setPerGame(false)
        engine.settingsChanged()
        loop.runReady()
        assertEquals(ODIN, layout())
        store.setPerGame(true)
        tick()
        assertEquals(XBOX, layout())
        engine.setRun(false)
        loop.runReady()
        assertEquals(ODIN, layout())
        assertNull(store.ledger.layout)
        assertNull(engine.ownButtons.value)
    }

    @Test fun managePowerOffDoesNotUndoAPick() {
        store.saveGame(GameSettings(nintendoGame, buttons = ODIN))
        pick(XBOX)
        start()
        play(nintendoGame)
        pick(DISABLED)
        engine.setRun(false)
        loop.runReady()
        assertEquals(DISABLED, layout())
    }

    @Test fun aLostHelperDoesNotCostTheAppItsLayout() {
        start()
        play(xboxGame)
        // The connection broke, and the helper gave everything back.
        port.status(HelperStatus.NotRunning(""))
        pick(ODIN)
        loop.runReady()
        port.up(++connection)
        loop.runReady()
        tick()
        assertEquals(XBOX, layout())
        assertEquals(ODIN, store.ledger.layout?.before)
    }

    @Test fun aLayoutThatCannotBeSetIsLeftAlone() {
        start()
        port.failing += "settings put system flip_button_layout 1"
        play(xboxGame)
        assertEquals(ODIN, layout())
        val writes = port.commands().size
        tick()
        assertEquals("not again every second", writes, port.commands().size)
        assertNull(store.ledger.layout)
    }
}
