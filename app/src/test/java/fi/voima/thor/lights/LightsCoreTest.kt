package fi.voima.thor.lights

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.PriorityQueue

/** The device's three keys, shared by the fakes below; every write is logged in [log]. */
class FakeLightsSystem {
    val keys = mutableMapOf(
        LightSettings.KEY_ENABLED to "1,1",
        LightSettings.KEY_COLOR to OWNER,
        LightSettings.KEY_BRIGHTNESS to "1.0",
    )
    val log = mutableListOf<String>()

    fun write(via: String, key: String, value: String?) {
        log += "$via $key=$value"
        if (value == null) keys.remove(key) else keys[key] = value
    }

    companion object {
        const val OWNER = "#ff00E6FF,#ff3F6BFF"
    }
}

class FakeLightsDevice(private val sys: FakeLightsSystem) : LightsDevice {
    var watching = false
    var reads = 0

    override fun read(): Hardware {
        reads++
        return Hardware(sys.keys[LightSettings.KEY_ENABLED], sys.keys[LightSettings.KEY_COLOR], sys.keys[LightSettings.KEY_BRIGHTNESS])
    }

    /** Android registers the observer later, on the main thread; a test calls this for that moment. */
    var begun: () -> Unit = {}

    override fun watchColour(on: Boolean, begun: () -> Unit) {
        sys.log += "watch colour $on"
        watching = on
        this.begun = begun
    }
}

class FakeLightsHelper(private val sys: FakeLightsSystem) : LightsHelper {
    var connected = false
    var holding = false
    var failPuts = false
    var failLook = false
    var looks = mutableListOf<Triple<Look, Long, Boolean>>()

    override fun start() {
        holding = true
        sys.log += "helper start"
    }

    override fun stop() {
        holding = false
        sys.log += "helper stop"
    }

    override fun connected() = connected
    override fun look(look: Look, startMs: Long, beat: Boolean) =
        if (failLook) Result.failure(Exception("look failed"))
        else call("look ${look.effect} ${look.colours.keyValue} start=$startMs beat=$beat") {
            looks += Triple(look, startMs, beat)
        }
    override fun inputs(batteryPercent: Int, charging: Boolean, brightness: String?, sticks: String?, bottomOnly: Boolean) = call("inputs $batteryPercent $charging" + if (sticks == Hardware.STICKS_OFF) " sticks off" else "")
    override fun stopPlaying() = call("stop")
    /** Like the real client, which takes a write only from lights that hold the helper, also when power keeps it connected. */
    override fun put(key: String, value: String?) =
        if (connected && holding && !failPuts) Result.success(sys.write("helper", key, value)) else Result.failure(Exception("down"))
    override fun ledger(ledger: LightsLedger) = call("ledger ${ledger.colourBefore}")

    private fun call(line: String, then: () -> Unit = {}): Result<Unit> {
        if (!connected) return Result.failure(Exception("down"))
        sys.log += line
        then()
        return Result.success(Unit)
    }
}

class FakeLightsLoop(private val clock: () -> Long, private val advanceTo: (Long) -> Unit) : LightsLoop {
    private var seq = 0L
    private class Task(val at: Long, val seq: Long, val run: () -> Unit)
    private val tasks = PriorityQueue<Task>(compareBy<Task>({ it.at }, { it.seq }))

    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val t = Task(clock() + delayMs, seq++, task)
        tasks += t
        return { tasks.remove(t) }
    }

    /** Runs every task due by [untilMs], moving the clock to each. */
    fun runUntil(untilMs: Long) {
        while (true) {
            val t = tasks.peek() ?: break
            if (t.at > untilMs) break
            tasks.poll()
            advanceTo(maxOf(t.at, clock()))
            t.run()
        }
        advanceTo(maxOf(untilMs, clock()))
    }
}

@RunWith(RobolectricTestRunner::class)
class LightsCoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sys = FakeLightsSystem()
    private val device = FakeLightsDevice(sys)
    private val helper = FakeLightsHelper(sys)
    private var rootWorks = true
    private var ms = 10_000L
    private var setupDone = true
    private val loop = FakeLightsLoop({ ms }, { ms = it })
    private lateinit var store: LightsStore
    private lateinit var core: LightsCore
    private var connection = 0
    private val rootAt = mutableListOf<Long>()

    private val cycle = Look(effect = Effect.CYCLE)
    private val ember = Look(same = false, left = Rgb(0xFF, 0x5A, 0), right = Rgb(0xFF, 0x1E, 0))

    @Before fun setUp() {
        store = LightsStore(context.getSharedPreferences(LightsStore.FILE, Context.MODE_PRIVATE))
        core = newCore()
    }

    private fun newCore() = LightsCore(
        store, device, helper,
        root = { key, value -> if (rootWorks) { rootAt += ms; sys.write("root", key, value); true } else false },
        loop = loop, now = { ms }, supported = true, setupDone = { setupDone }, wallClock = { ms },
    )

    private fun run(forMs: Long = 0) = loop.runUntil(ms + forMs)

    /** The helper connects, as [fi.voima.thor.core.helper.HelperClient] reports it. */
    private fun up() {
        helper.connected = true
        core.helperChanged(HelperStatus.Up(++connection))
        run()
    }

    private fun managed(look: Look = ember) {
        store.update { it.copy(manage = true, look = look) }
        core.start()
        run()
        up()
        sys.log.clear()
    }

    private fun index(line: String) = sys.log.indexOf(line).also { assertTrue("$line in ${sys.log}", it >= 0) }

    // ---- Starting --------------------------------------------------------------------------------------------------

    @Test fun moveOverTakesPowersLightsOnceAndPutsTheOwnersBrightnessBack() {
        // Power ran Battery: it wrote 0.2 over the owner's 0.6 and kept the colour from before in its ledger.
        sys.keys[LightSettings.KEY_BRIGHTNESS] = "0.2"
        val power = context.getSharedPreferences("voima_power", Context.MODE_PRIVATE)
        power.edit()
            .putString("lights", "BATTERY")
            .putString("ledger", """{"lights":{"enabled":"1,1","color":"#ff112233,#ff112233","brightness":"0.6"}}""")
            .commit()
        val moved = core.moveOver(power)!!
        assertTrue(store.value.manage)
        assertEquals(Effect.BATTERY, store.value.look.effect)
        assertEquals(listOf("My colors"), store.value.presets.map { it.name })
        assertEquals("#ff112233,#ff112233", store.ledger.colourBefore)
        assertEquals("0.6", moved.writeBrightness)
        run()
        assertEquals(listOf("root ${LightSettings.KEY_BRIGHTNESS}=0.6"), sys.log)

        sys.log.clear()
        assertNull(core.moveOver(power))
        run()
        assertEquals(emptyList<String>(), sys.log)
    }

    private fun powerRanBattery() = context.getSharedPreferences("voima_power", Context.MODE_PRIVATE).apply {
        sys.keys[LightSettings.KEY_BRIGHTNESS] = "0.2"
        edit().putString("lights", "BATTERY")
            .putString("ledger", """{"lights":{"enabled":"1,1","color":"#ff112233,#ff112233","brightness":"0.6"}}""")
            .commit()
    }

    @Test fun aFailedBrightnessWriteBackIsTriedAgainAtTheNextStart() {
        rootWorks = false
        core.moveOver(powerRanBattery())
        run()
        assertEquals("0.2", sys.keys[LightSettings.KEY_BRIGHTNESS])

        rootWorks = true
        core = newCore()
        core.start()
        run()
        assertEquals("0.6", sys.keys[LightSettings.KEY_BRIGHTNESS])
        assertNull(store.brightnessBack)
        assertNull(LightsStore(context.getSharedPreferences(LightsStore.FILE, Context.MODE_PRIVATE)).brightnessBack)
    }

    @Test fun aBrightnessTheOwnerSetSinceIsNotWrittenBack() {
        rootWorks = false
        core.moveOver(powerRanBattery())
        run()
        sys.keys[LightSettings.KEY_BRIGHTNESS] = "0.9"
        rootWorks = true
        core = newCore()
        core.start()
        run()
        assertEquals("0.9", sys.keys[LightSettings.KEY_BRIGHTNESS])
        assertNull(store.brightnessBack)
    }

    @Test fun moveOverDoesNothingOffAThor() {
        val off = LightsCore(store, device, helper, { _, _ -> true }, loop, { ms }, supported = false, setupDone = { true })
        assertNull(off.moveOver(context.getSharedPreferences("voima_power", Context.MODE_PRIVATE)))
    }


    @Test fun nothingRunsBeforeStart() {
        core.setManage(true)
        core.setEffect(Effect.CYCLE)
        run()
        assertTrue(store.value.manage)
        assertEquals(emptyList<String>(), sys.log)
    }

    @Test fun beforeSetupIsFinishedStartRunsNothingButAPendingHandBack() {
        setupDone = false
        store.update { it.copy(manage = true) }
        core.start()
        run()
        assertEquals(emptyList<String>(), sys.log)

        store.editLedger { it.colour("#ff112233,#ff445566") }
        // Nothing handed back: the key still shows the look.
        sys.keys[LightSettings.KEY_COLOR] = store.value.look.colours.keyValue
        core = newCore()
        core.start()
        run()
        assertEquals(listOf("root ${LightSettings.KEY_COLOR}=#ff112233,#ff445566"), sys.log)
        assertTrue(store.ledger.isEmpty)
        assertFalse(helper.holding)
    }

    @Test fun aLedgerLeftFromADeadProcessIsHandedBackBeforeTheStateApplies() {
        store.editLedger { it.colour("#ff112233,#ff445566") }
        store.update { it.copy(manage = true, look = ember) }
        // The app and the helper died together: the key still shows the look.
        sys.keys[LightSettings.KEY_COLOR] = ember.colours.keyValue
        core.start()
        run()
        up()
        assertTrue(index("root ${LightSettings.KEY_COLOR}=#ff112233,#ff445566") < index("helper start"))
        // The new managed period records the colour the hand-back put back.
        assertEquals("#ff112233,#ff445566", store.ledger.colourBefore)
        assertTrue(sys.log.any { it.startsWith("look STATIC") })
    }

    @Test fun aColourTheOwnerPickedWhileStoppedIsNotWrittenOver() {
        // The helper handed back when the app died, then the owner picked green in AYN's dialog.
        store.editLedger { it.colour("#ff112233,#ff445566") }
        store.update { it.copy(manage = true, look = ember) }
        sys.keys[LightSettings.KEY_COLOR] = "#ff00FF00,#ff00FF00"
        core.start()
        run()
        up()
        assertFalse(sys.log.toString(), sys.log.any { it.contains("#ff112233") })
        // The new managed period records the owner's green, so a later hand-back gives it back.
        assertEquals("#ff00FF00,#ff00FF00", store.ledger.colourBefore)
        assertTrue(sys.log.any { it.startsWith("look STATIC") })
    }

    @Test fun aLedgerTheHelperHandedBackIsClearedWithoutAWrite() {
        store.editLedger { it.colour("#ff112233,#ff445566") }
        sys.keys[LightSettings.KEY_COLOR] = "#FF112233,#FF445566"
        core.start()
        run()
        assertEquals(emptyList<String>(), sys.log)
        assertTrue(store.ledger.isEmpty)
    }

    @Test fun aMovingLooksLastFrameIsUnknownSoItIsHandedBack() {
        store.editLedger { it.colour("#ff112233,#ff445566") }
        store.update { it.copy(look = cycle) }
        sys.keys[LightSettings.KEY_COLOR] = "#ffFF8000,#ffFF8000"
        core.start()
        run()
        assertEquals(listOf("root ${LightSettings.KEY_COLOR}=#ff112233,#ff445566"), sys.log)
    }

    /** The Thor stopped with [key] on the sticks and [look] chosen, and starts at 100 % off the charger: what is then kept as its own colour. */
    private fun keptAfterAHardStop(look: Look, key: String?): String? {
        store.editLedger { it.clearColour().colour("#ff112233,#ff445566") }
        store.update { it.copy(manage = true, look = look) }
        if (key == null) sys.keys.remove(LightSettings.KEY_COLOR) else sys.keys[LightSettings.KEY_COLOR] = key
        helper.connected = false
        core = newCore()
        core.setBattery(100, plugged = false)
        core.start()
        run()
        up()
        return store.ledger.colourBefore
    }

    @Test fun aBatteryColourFromAnotherLevelIsHandedBack() {
        val look = Look(effect = Effect.BATTERY)
        for (level in 0..100) {
            assertEquals("$level %", "#ff112233,#ff445566", keptAfterAHardStop(look, StickPair.both(Scales.battery(level)).keyValue))
        }
        val breath = Effects.frame(look, Inputs(10, charging = false, Heat.steady(0.0)), 1_300)
        assertEquals("#ff112233,#ff445566", keptAfterAHardStop(look, breath.keyValue))
    }

    @Test fun aFrameOfTheChargingBeatIsHandedBackOffTheCharger() {
        for (effect in Effect.entries) {
            val look = ember.copy(effect = effect, whileCharging = ChargingRule.BEAT)
            for (ms in 0L until Effects.BEAT_MS step 200) {
                val beat = Effects.frame(look, Inputs(60, charging = true, Heat.steady(0.0)), ms, beat = true)
                assertEquals("$effect at $ms ms", "#ff112233,#ff445566", keptAfterAHardStop(look, beat.keyValue))
            }
        }
    }

    @Test fun everyLooksOwnColourIsHandedBack() {
        for (effect in Effect.entries) for (rule in ChargingRule.entries) {
            val look = ember.copy(effect = effect, whileCharging = rule)
            val frame = Effects.frame(look, Inputs(80, charging = false, Heat.steady(50.0)), 700)
            assertEquals("$effect $rule", "#ff112233,#ff445566", keptAfterAHardStop(look, frame.keyValue))
        }
    }

    @Test fun aMissingColourIsNotAPickedOne() {
        for (effect in Effect.entries) {
            assertEquals("$effect", "#ff112233,#ff445566", keptAfterAHardStop(ember.copy(effect = effect), key = null))
        }
    }

    @Test fun aPickedColourTheBatteryNeverShowsStays() {
        val looks = listOf(
            ember,
            ember.copy(whileCharging = ChargingRule.BEAT),
            Look(effect = Effect.BATTERY),
            Look(effect = Effect.BATTERY, whileCharging = ChargingRule.BEAT),
        )
        // One with blue in it, and one that differs from stick to stick.
        for (look in looks) for (picked in listOf("#ffFF00AA,#ffFF00AA", "#ffFF0000,#ff00FF00")) {
            assertEquals("$look", picked, keptAfterAHardStop(look, picked))
        }
        // Without the charging rule a still look never shows the battery.
        assertEquals("#ff00FF00,#ff00FF00", keptAfterAHardStop(ember, "#ff00FF00,#ff00FF00"))
    }

    @Test fun startForSetupRunsLightsBeforeSetupIsFinished() {
        setupDone = false
        store.update { it.copy(manage = true, look = ember) }
        core.startForSetup()
        run()
        assertTrue(helper.holding)
        up()
        assertEquals(1, helper.looks.size)
    }

    @Test fun beforeSetupIsFinishedChangesOnlyStoreUntilStartForSetup() {
        setupDone = false
        core.start()
        run()
        core.pick("builtin:ember")
        core.setManage(true)
        run()
        assertTrue(store.value.manage)
        assertEquals(emptyList<String>(), sys.log)
        assertFalse(helper.holding)

        core.startForSetup()
        run()
        up()
        assertTrue(helper.holding)
        assertTrue(sys.log.toString(), sys.log.any { it.startsWith("look STATIC #ffFF5A00,#ffFF1E00") })
    }

    @Test fun theWizardsSkipPutsBackTheLookAndHandsBack() {
        setupDone = false
        core.startForSetup()
        run()
        val found = core.state.value
        up()
        core.pick("builtin:rainbow")
        run()
        assertTrue(sys.log.any { it.startsWith("look CYCLE") })
        sys.keys[LightSettings.KEY_COLOR] = "#ffFF0000,#ffFF0000"

        core.restore(found)
        run()
        assertEquals(found.settings, store.value)
        assertEquals(FakeLightsSystem.OWNER, sys.keys[LightSettings.KEY_COLOR])
        assertTrue(store.ledger.isEmpty)
        assertFalse(helper.holding)
    }

    @Test fun offAThorNothingRuns() {
        core = LightsCore(store, device, helper, { _, _ -> true }, loop, { ms }, supported = false, setupDone = { true })
        store.update { it.copy(manage = true) }
        store.editLedger { it.colour("#ff112233,#ff445566") }
        core.start()
        run()
        assertEquals(emptyList<String>(), sys.log)
    }

    // ---- Playing ---------------------------------------------------------------------------------------------------

    @Test fun theLedgerRecordsTheColourBeforeTheFirstLookIsSent() {
        store.update { it.copy(manage = true, look = ember) }
        core.start()
        run()
        assertTrue(helper.holding)
        assertEquals("nothing is sent before the helper is up", emptyList<Triple<Look, Long, Boolean>>(), helper.looks)
        up()
        assertEquals(FakeLightsSystem.OWNER, store.ledger.colourBefore)
        assertTrue(index("ledger ${FakeLightsSystem.OWNER}") < index("look STATIC #ffFF5A00,#ffFF1E00 start=$ms beat=false"))
        assertTrue(index("inputs 100 false") >= 0)
    }

    @Test fun aStaticLookIsWatchedAndAForeignColourIsWrittenOverAfter300Ms() {
        managed()
        assertTrue(device.watching)
        sys.keys[LightSettings.KEY_COLOR] = "#ffFF0000,#ffFF0000"
        core.keyChanged(LightSettings.KEY_COLOR)
        run(LightsCore.REWRITE_MS - 1)
        assertEquals(1, helper.looks.size)
        run(1)
        assertEquals(2, helper.looks.size)
        assertEquals(ember, helper.looks.last().first)
    }

    @Test fun aColourPutBackBeforeWatchingBeginsIsWrittenOver() {
        managed()
        sys.keys[LightSettings.KEY_COLOR] = FakeLightsSystem.OWNER
        device.begun()
        run(LightsCore.REWRITE_MS)
        assertEquals(2, helper.looks.size)
        assertEquals(ember, helper.looks.last().first)
    }

    @Test fun theLooksOwnColourIsNotWrittenAgain() {
        managed()
        sys.keys[LightSettings.KEY_COLOR] = "#ffff5a00,#ffff1e00"
        core.keyChanged(LightSettings.KEY_COLOR)
        run(1_000)
        assertEquals(1, helper.looks.size)
    }

    @Test fun anAnimatedLookUnregistersTheObserverAndAStaticOneRegistersItAgain() {
        managed()
        core.setEffect(Effect.CYCLE)
        run()
        assertFalse(device.watching)
        sys.keys[LightSettings.KEY_COLOR] = "#ffFF0000,#ffFF0000"
        core.keyChanged(LightSettings.KEY_COLOR)
        run(1_000)
        assertEquals("the player keeps an animated look", 2, helper.looks.size)
        core.setEffect(Effect.STATIC)
        run()
        assertTrue(device.watching)
    }

    @Test fun batteryIsWatchedWithItsColourUntilItBreathes() {
        managed(Look(effect = Effect.BATTERY))
        assertTrue(device.watching)
        sys.keys[LightSettings.KEY_COLOR] = StickPair.both(Scales.battery(100)).keyValue
        core.keyChanged(LightSettings.KEY_COLOR)
        run(1_000)
        assertEquals(1, helper.looks.size)

        core.setBattery(10, plugged = false)
        run()
        assertFalse("under 15 % it breathes", device.watching)
        assertTrue(index("inputs 10 false") >= 0)
        assertEquals("the inputs change the frame, not the look", 1, helper.looks.size)
    }

    @Test fun temperatureIsNotWatched() {
        managed(Look(effect = Effect.TEMPERATURE))
        assertFalse(device.watching)
    }

    @Test fun inputsAreSentOnlyWhenTheyChange() {
        managed()
        core.setBattery(100, plugged = false)
        core.setBattery(80, plugged = false)
        core.setBattery(80, plugged = false)
        run()
        assertEquals(listOf("inputs 80 false"), sys.log.filter { it.startsWith("inputs") })
    }

    @Test fun batteryUpdatesWhileUnmanagedDoNotReadHardware() {
        core.start()
        run()
        val beforeReads = device.reads
        for (pct in 99 downTo 90) core.setBattery(pct, plugged = false)
        run()
        assertEquals(beforeReads, device.reads)

        // Turning manage on later still sends the latest battery level (90%).
        core.setManage(true)
        run()
        up()
        assertTrue(sys.log.contains("inputs 90 false"))
    }

    @Test fun chargingWithBeatStartsTheBatteryBeatAndUnpluggingStopsIt() {
        managed(ember.copy(whileCharging = ChargingRule.BEAT))
        core.setBattery(60, plugged = true)
        run()
        assertEquals(true, helper.looks.last().third)
        assertFalse(device.watching)
        core.setBattery(60, plugged = false)
        run()
        assertEquals(false, helper.looks.last().third)
        assertTrue(device.watching)
    }

    @Test fun aColourChangeKeepsThePhaseAndANewEffectStartsItAgain() {
        managed(Look(effect = Effect.BREATHE))
        val start = helper.looks.last().second
        ms += 1_234
        core.setLeft(Rgb(255, 0, 0))
        run()
        assertEquals(start, helper.looks.last().second)
        core.setEffect(Effect.CYCLE)
        run()
        assertEquals(ms, helper.looks.last().second)
    }

    @Test fun sticksSwitchedOffStopThePlayer() {
        managed()
        sys.keys[LightSettings.KEY_ENABLED] = "0,0"
        core.keyChanged(LightSettings.KEY_ENABLED)
        run()
        assertEquals(listOf("inputs 100 false sticks off", "stop", "watch colour false"), sys.log)
        assertEquals(InEffect.SticksOff, core.state.value.inEffect)
    }

    @Test fun aNewHelperGetsTheLedgerInputsAndLookAgain() {
        managed()
        helper.connected = false
        core.helperChanged(HelperStatus.Starting)
        run()
        up()
        assertTrue(sys.log.any { it.startsWith("ledger ") })
        assertTrue(sys.log.any { it.startsWith("inputs ") })
        assertEquals(2, helper.looks.size)
    }

    // ---- Screen off and on -----------------------------------------------------------------------------------------

    @Test fun screenOffPausesAMovingLookAndWritesNothing() {
        managed(cycle)
        core.setScreen(false)
        run()
        assertEquals("the firmware turns the sticks off; lights only stop the player", listOf("stop"), sys.log)
        sys.log.clear()
        core.setScreen(true)
        run()
        assertEquals(2, helper.looks.size)
        assertFalse(sys.log.toString(), sys.log.any { it.startsWith("helper ") || it.startsWith("root ") })
    }

    @Test fun screenOffAndOnLeaveAStillLookAlone() {
        managed()
        core.setScreen(false)
        core.setScreen(true)
        run()
        assertEquals(emptyList<String>(), sys.log)
        assertEquals(1, helper.looks.size)
    }

    @Test fun screenOffWithManageOffTouchesNothing() {
        core.start()
        run()
        core.setScreen(false)
        core.setScreen(true)
        run()
        assertEquals(emptyList<String>(), sys.log)
    }

    // ---- Hand-back -------------------------------------------------------------------------------------------------

    @Test fun manageOffStopsThenPutsBackTheColourAndLetsGo() {
        managed(cycle)
        core.setManage(false)
        run()
        assertTrue(index("stop") < index("helper ${LightSettings.KEY_COLOR}=${FakeLightsSystem.OWNER}"))
        assertTrue(index("helper ${LightSettings.KEY_COLOR}=${FakeLightsSystem.OWNER}") < index("helper stop"))
        assertTrue(store.ledger.isEmpty)
        assertFalse(helper.holding)
        assertEquals(InEffect.ThorsOwn, core.state.value.inEffect)
    }

    @Test fun aNewManagedPeriodRecordsTheColourAgain() {
        managed()
        core.setManage(false)
        run()
        helper.connected = false
        core.helperChanged(HelperStatus.Stopped)
        sys.keys[LightSettings.KEY_COLOR] = "#ff00FF00,#ff00FF00"
        core.setManage(true)
        run()
        up()
        assertEquals("#ff00FF00,#ff00FF00", store.ledger.colourBefore)
    }

    @Test fun aFailedHandBackKeepsTheLedger() {
        managed()
        helper.connected = false
        rootWorks = false
        core.setManage(false)
        run()
        assertEquals(FakeLightsSystem.OWNER, store.ledger.colourBefore)
        assertEquals("Could not put back the Thor's colors", core.state.value.problem)
    }

    @Test fun theColourAResetCouldNotPutBackIsPutBackAfterARestart() {
        managed()
        sys.keys[LightSettings.KEY_COLOR] = ember.colours.keyValue
        helper.connected = false
        rootWorks = false
        core.reset()
        run()
        assertEquals(ember.colours.keyValue, sys.keys[LightSettings.KEY_COLOR])

        rootWorks = true
        store = LightsStore(context.getSharedPreferences(LightsStore.FILE, Context.MODE_PRIVATE))
        core = newCore()
        core.moveOver(context.getSharedPreferences("voima_power", Context.MODE_PRIVATE))
        core.start()
        run()
        assertEquals(FakeLightsSystem.OWNER, sys.keys[LightSettings.KEY_COLOR])
        assertTrue(store.ledger.isEmpty)
        assertFalse(store.value.manage)
    }

    /**
     * A hand-back whose root failed, then a setting stored with Manage lights off and a restart with root. [shown] is on the
     * sticks at the hand-back, [picked] is set in AYN's settings after it.
     */
    private fun colourAfterAFailedReset(
        shown: String = ember.colours.keyValue,
        picked: String? = null,
        startWithoutRoot: Boolean = false,
        handBack: () -> Unit = { core.reset() },
    ): String? {
        managed()
        sys.keys[LightSettings.KEY_COLOR] = shown
        helper.connected = false
        rootWorks = false
        handBack()
        core.setFlashOnReplaySave(false)
        run()
        assertEquals(shown, sys.keys[LightSettings.KEY_COLOR])
        if (picked != null) sys.keys[LightSettings.KEY_COLOR] = picked
        if (startWithoutRoot) {
            core = newCore()
            core.start()
            run()
        }

        rootWorks = true
        store = LightsStore(context.getSharedPreferences(LightsStore.FILE, Context.MODE_PRIVATE))
        core = newCore()
        core.moveOver(context.getSharedPreferences("voima_power", Context.MODE_PRIVATE))
        core.start()
        run()
        assertTrue(store.ledger.isEmpty)
        return sys.keys[LightSettings.KEY_COLOR]
    }

    @Test fun theColourAResetCouldNotPutBackIsPutBackAlsoAfterASettingWasStored() {
        assertEquals(FakeLightsSystem.OWNER, colourAfterAFailedReset())
    }

    @Test fun aColourPickedAfterAFailedResetStays() {
        assertEquals("#ff00FF00,#ff00FF00", colourAfterAFailedReset(picked = "#ff00FF00,#ff00FF00"))
    }

    @Test fun aColourPickedBeforeAFailedResetStays() {
        assertEquals("#ff00FF00,#ff00FF00", colourAfterAFailedReset(shown = "#ff00FF00,#ff00FF00"))
    }

    @Test fun aColourPickedBeforeAFailedManageOffStays() {
        assertEquals("#ff00FF00,#ff00FF00", colourAfterAFailedReset(shown = "#ff00FF00,#ff00FF00") { core.setManage(false) })
    }

    @Test fun aStartWithoutRootKeepsWhatAFailedResetNoted() {
        assertEquals(FakeLightsSystem.OWNER, colourAfterAFailedReset(startWithoutRoot = true))
    }

    @Test fun aColourPickedAfterAResetThatWorkedStays() {
        managed()
        core.reset()
        run()
        core.setFlashOnReplaySave(false)
        sys.keys[LightSettings.KEY_COLOR] = "#ff00FF00,#ff00FF00"
        core = newCore()
        core.start()
        run()
        assertEquals("#ff00FF00,#ff00FF00", sys.keys[LightSettings.KEY_COLOR])
    }

    // ---- Problems --------------------------------------------------------------------------------------------------

    @Test fun aFailedWriteIsShownUntilThatWriteWorks() {
        core.start()
        run()
        rootWorks = false
        core.setSticks(false)
        run()
        val problem = "Could not write ${LightSettings.KEY_ENABLED}"
        assertEquals(problem, core.state.value.problem)
        rootWorks = true
        core.setBrightness(50)
        run()
        assertEquals("another write solves nothing", problem, core.state.value.problem)
        core.setSticks(false)
        run()
        assertNull(core.state.value.problem)
        assertEquals("the log keeps it", listOf(problem), core.problems.all().map { it.text })
    }

    @Test fun aMissingHelperIsNoProblemOnceNothingNeedsIt() {
        managed()
        helper.connected = false
        core.helperChanged(HelperStatus.NotRunning("not running"))
        run()
        assertTrue(core.state.value.problem != null)
        core.setManage(false)
        run()
        assertNull(core.state.value.problem)
    }

    @Test fun aMissingHelperIsShownAgainOnceAFailedWriteWorks() {
        managed()
        helper.connected = false
        core.helperChanged(HelperStatus.NotRunning("not running"))
        run()
        val missing = core.state.value.problem
        assertTrue(missing != null)
        rootWorks = false
        core.setBrightness(50)
        run()
        assertEquals("Could not write ${LightSettings.KEY_BRIGHTNESS}", core.state.value.problem)
        rootWorks = true
        core.setBrightness(60)
        run(forMs = 1_000)
        assertEquals(missing, core.state.value.problem)
        assertEquals("shown again, not logged again", 2, core.problems.all().size)
        core.setManage(false)
        run()
        assertNull(core.state.value.problem)
    }

    @Test fun aHelperThatIsBackSolvesItsProblemWithTheSticksOffToo() {
        managed()
        sys.keys[LightSettings.KEY_ENABLED] = "0,0"
        helper.connected = false
        core.helperChanged(HelperStatus.NotRunning("not running"))
        run()
        assertTrue(core.state.value.problem != null)
        up()
        assertNull(core.state.value.problem)
    }

    @Test fun aResetForgetsAnOlderProblem() {
        core.start()
        run()
        rootWorks = false
        core.setSticks(false)
        run()
        core.reset()
        run()
        assertNull(core.state.value.problem)
    }

    @Test fun sendingALookDoesNotClearAFailedWriteOfAnotherKey() {
        managed()
        up()
        helper.failPuts = true
        rootWorks = false
        core.setBrightness(50)
        run()
        val problem = "Could not write ${LightSettings.KEY_BRIGHTNESS}"
        assertEquals(problem, core.state.value.problem)

        core.setEffect(Effect.BREATHE)
        run()
        assertEquals("a look succeeding must not clear a brightness write error", problem, core.state.value.problem)
    }

    @Test fun aFailedColourRewritePublishesItsProblem() {
        managed()
        up()
        helper.failLook = true
        sys.keys[LightSettings.KEY_COLOR] = "111111,111111"
        core.keyChanged(LightSettings.KEY_COLOR)
        run(forMs = LightsCore.REWRITE_MS + 50)
        assertTrue("rewrite failure should be published", core.state.value.problem != null)
    }

    // ---- Shared hardware values ------------------------------------------------------------------------------------

    @Test fun sharedValuesGoThroughTheHelperWhenItIsUpAndRootWhenNot() {
        core.start()
        run()
        core.setSticks(false)
        run()
        assertEquals(listOf("root ${LightSettings.KEY_ENABLED}=0,0"), sys.log)
        assertFalse(core.state.value.sticksOn)

        managed()
        core.setSticks(true)
        run()
        assertEquals("helper ${LightSettings.KEY_ENABLED}=1,1", sys.log.first())
    }

    @Test fun brightnessWithoutTheHelperWritesAtMostFourTimesASecondAndTheLastValueLands() {
        core.start()
        run()
        dragBrightness()
    }

    @Test fun brightnessWithAHelperOnlyPowerHoldsIsLimitedToo() {
        core.start()
        run()
        helper.connected = true
        dragBrightness()
    }

    private fun dragBrightness() {
        for (p in 10..100 step 5) {
            core.setBrightness(p)
            run(50)
        }
        run(1_000)
        val writes = sys.log.filter { it.startsWith("root ${LightSettings.KEY_BRIGHTNESS}=") }
        assertTrue("$rootAt", rootAt.zipWithNext().all { (a, b) -> b - a >= LightsCore.BRIGHTNESS_GAP_MS })
        assertTrue("$writes", writes.size in 4..5)
        assertEquals("root ${LightSettings.KEY_BRIGHTNESS}=1.0", writes.last())
        assertEquals(100, core.state.value.brightness)
    }

    @Test fun brightnessThroughTheHelperIsNotHeldBack() {
        managed()
        for (p in listOf(30, 40, 50)) core.setBrightness(p)
        run()
        assertEquals(
            listOf("0.3", "0.4", "0.5").map { "helper ${LightSettings.KEY_BRIGHTNESS}=$it" },
            sys.log.filter { it.contains(LightSettings.KEY_BRIGHTNESS) },
        )
    }

    @Test fun restoreLandsAfterBrightnessWritesStillWaiting() {
        core.start()
        run()
        val was = core.state.value
        core.setBrightness(50)
        core.setBrightness(40)
        // What the wizard's Skip used to compare: the published state hasn't moved yet, so it put nothing back.
        assertEquals(100, core.state.value.brightness)
        core.restore(was)
        run(1_000)
        assertEquals(
            listOf("0.5", "1.0").map { "root ${LightSettings.KEY_BRIGHTNESS}=$it" },
            sys.log.filter { it.contains(LightSettings.KEY_BRIGHTNESS) },
        )
        assertEquals(100, core.state.value.brightness)
    }

    @Test fun restoreDropsABrightnessWriteWaitingForItsTurn() {
        core.start()
        run()
        core.setBrightness(90)
        run()
        val was = core.state.value
        // Within the rate limit: this one waits, and the key still reads 0.9 when Skip comes.
        core.setBrightness(40)
        core.restore(was)
        run(1_000)
        assertEquals("0.9", sys.keys[LightSettings.KEY_BRIGHTNESS])
        assertEquals(listOf("root ${LightSettings.KEY_BRIGHTNESS}=0.9"), sys.log.filter { it.contains(LightSettings.KEY_BRIGHTNESS) })
    }

    @Test fun restorePutsBackTheSwitchManageAndTheLook() {
        core.start()
        run()
        val was = core.state.value
        core.pick("builtin:ember")
        core.setSticks(false)
        core.restore(was)
        run()
        assertEquals(was.settings, store.value)
        assertEquals("1,1", sys.keys[LightSettings.KEY_ENABLED])
    }

    @Test fun theStateCarriesThePlayingLooksStartForThePreview() {
        managed(cycle)
        assertEquals(helper.looks.last().second, core.state.value.lookStartMs)
        core.setManage(false)
        run()
        assertNull(core.state.value.lookStartMs)
    }

    @Test fun theStateShowsWhatIsInEffectAndWhy() {
        managed(ember.copy(whileCharging = ChargingRule.BEAT))
        core.setBattery(50, plugged = true)
        run()
        val st = core.state.value
        assertTrue(st.helperUp)
        assertEquals("Battery color while charging", st.inEffect.line)
        assertEquals(InEffect.Playing(ember.copy(whileCharging = ChargingRule.BEAT), beat = true), st.inEffect)
    }

    @Test fun changingLightsSettingsRetriesHelperAfterGiveUp() {
        managed(ember)
        val startsBefore = sys.log.count { it == "helper start" }
        core.helperChanged(HelperStatus.NotRunning("not running"))
        run()
        assertFalse(core.state.value.helperUp)

        core.setEffect(Effect.CYCLE)
        run()
        assertEquals(startsBefore + 1, sys.log.count { it == "helper start" })
    }

    @Test fun hardwareBrightnessPercentIgnoresNonFiniteValues() {
        assertEquals(100, Hardware(brightness = "NaN").brightnessPercent)
        assertEquals(100, Hardware(brightness = "Infinity").brightnessPercent)
        assertEquals(100, Hardware(brightness = "-Infinity").brightnessPercent)
        assertEquals(50, Hardware(brightness = "0.5").brightnessPercent)
    }
}
