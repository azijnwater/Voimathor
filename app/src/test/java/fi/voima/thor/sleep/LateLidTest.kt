package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class Radio(var on: Boolean) : Switch {
    var failSets = 0
    val sets = mutableListOf<Boolean>()
    /** What happens elsewhere while the switch takes its time. */
    var meanwhile: (() -> Unit)? = null
    override fun read() = on
    override fun set(on: Boolean): Boolean {
        sets += on
        meanwhile?.also { meanwhile = null }?.invoke()
        if (failSets > 0) { failSets--; return false }
        this.on = on
        return true
    }
}

private class Sessions(private val clock: FakeClock) : SessionStore, BatterySource {
    var opened: OpenSession? = null
    var finished = emptyList<SleepSession>()
    override fun loadOpen() = opened
    override fun saveOpen(session: OpenSession?) { opened = session }
    override fun loadHistory() = finished
    override fun saveHistory(sessions: List<SleepSession>) { finished = sessions }
    override fun read() = BatteryNow(percent = 80, charging = false)
    override fun wall() = clock.time
    override fun elapsed() = clock.time
    override fun uptime() = clock.time
}

/**
 * The lid rules, the cycle and the battery sessions together on a fake clock, joined as [SleepHost] joins them. The sleep key
 * turns the screen off [keyMs] later, or does nothing while [keyWorks] is false.
 */
private class Closed(wifiOn: Boolean = true) : SleepDevice {
    val clock = FakeClock()
    val store = MemoryStore()
    val record = CycleRecord(store)
    val settings = SleepSettings(enabled = true, wifiOff = true, bluetoothOff = true, locationOff = false, lidStayAsleep = true)
    val wifi = Radio(wifiOn)
    val bluetooth = Radio(true)
    val log = mutableListOf<Pair<LogKind, List<String>>>()
    val sessions = Sessions(clock).let { BatterySessions(it, it) }
    var screen = true
    var keyWorks = true
    var keyMs = 100L
    var keys = 0
    var realWakes = 0
    var appsGivenBack = 0
    var syncsAfterWake = 0
    /** Steps the cycle's thread has not reached yet, while [cycleBusy]. */
    private val waiting = mutableListOf<() -> Unit>()
    var cycleBusy = false
        set(value) { field = value; if (!value) while (waiting.isNotEmpty()) waiting.removeAt(0)() }

    override fun screenOn() = screen
    override fun pluggedIn() = false

    private val write = SleepLog { kind, steps -> log += kind to steps }
    val lid: LidGuard = LidGuard(
        { settings }, record, null,
        SleepKey { keys++; if (keyWorks) clock.after(keyMs) { off() }; keyWorks }, clock, write, {},
        onReleased = { if (screen) wake(sessions.realWake()) },
    )
    val cycle: SleepCycle = SleepCycle(
        { settings }, this, SleepSwitches(wifi, bluetooth, Radio(false)), record,
        object : DelayTimer {
            override fun schedule(ms: Long, kind: DelayKind) = Unit
            override fun cancel() = Unit
        },
        write, {},
        object : SleepSteps {
            override fun isFalseWake() = lid.isFalseWake()
            override fun onFalseWake() = falseWake()
            override fun giveBack(record: CycleRecord, log: MutableList<String>) { appsGivenBack++ }
            override fun afterWake(log: MutableList<String>) { syncsAfterWake++ }
        },
        retry = clock,
    )

    init {
        cycle.onRealWake = { realWakes++ }
        cycle.start()
        lid.start(closed = false, docked = false, awake = true)
    }

    private fun onCycle(step: () -> Unit) { if (cycleBusy) waiting += step else step() }
    private fun falseWake() { if (sessions.falseWake()) lid.onFalseWake() }
    private fun wake(@Suppress("UNUSED_PARAMETER") slept: Long?) = onCycle { cycle.screenOn() }

    fun off() {
        if (!screen) return
        screen = false
        lid.screenOff()
        sessions.screenOff()
        onCycle { cycle.screenOff() }
    }

    fun on() {
        screen = true
        lid.screenOn()
        wake(if (lid.isFalseWake()) null.also { falseWake() } else sessions.realWake())
    }

    /** Lid closed, asleep, radios off, a minute later. */
    fun closeAndSleep() = apply {
        lid.lidChanged(true)
        clock.advance(60_000)
        assertFalse(screen)
        assertFalse(wifi.on)
        keys = 0
    }

    /** Opens the lid, and closes it again while Bluetooth is still coming back on. */
    fun openAndCloseWhileGivingBack() {
        bluetooth.meanwhile = { lid.lidChanged(true) }
        lid.lidChanged(false)
        on()
        assertTrue(screen)
    }

    fun assertGivenBack() {
        assertTrue("Wi-Fi", wifi.on)
        assertTrue("Bluetooth", bluetooth.on)
        assertEquals(CycleState(), record.state)
    }
}

@RunWith(RobolectricTestRunner::class)
class LateLidTest {
    @Test fun theLidEventBeforeTheScreenIsAnOrdinaryWake() {
        val t = Closed().closeAndSleep()
        t.lid.lidChanged(false)
        assertFalse("nothing before the screen is on", t.wifi.on)
        t.on()
        t.assertGivenBack()
        assertEquals(0, t.keys)
        assertEquals(1, t.realWakes)
    }

    @Test fun theLidEventWhileTheSleepKeyWaitsForItsTurn() {
        val t = Closed()
        t.lid.lidChanged(true)
        t.clock.advance(1_700)
        assertFalse(t.screen)
        // Opened again at once: the next key has to wait, and the late event cancels it.
        t.on()
        assertFalse(t.wifi.on)
        t.lid.lidChanged(false)
        t.assertGivenBack()
        t.clock.advance(60_000)
        assertTrue("stays on", t.screen)
        assertEquals(1, t.keys)
    }

    @Test fun theLidEventAfterASleepKeyThatDidNothing() {
        val t = Closed().closeAndSleep()
        t.keyWorks = false
        t.on()
        t.clock.advance(200)
        assertFalse(t.wifi.on)
        t.lid.lidChanged(false)
        t.assertGivenBack()
        assertEquals(1, t.keys)
    }

    @Test fun theLidEventBetweenTheSleepKeyAndTheScreenGoingOff() {
        val t = Closed().closeAndSleep()
        t.on()
        t.clock.advance(50)
        t.lid.lidChanged(false)
        t.clock.advance(1_000)
        assertFalse(t.screen)
        assertFalse("asleep again", t.wifi.on)
        t.on()
        t.assertGivenBack()
    }

    @Test fun theLidEventAfterTheKeyPutItBackToSleep() {
        val t = Closed().closeAndSleep()
        t.on()
        t.clock.advance(1_000)
        t.lid.lidChanged(false)
        assertFalse(t.wifi.on)
        t.on()
        t.assertGivenBack()
    }

    @Test fun theLidEventAfterItGaveUpSendingKeys() {
        val t = Closed().closeAndSleep()
        t.keyWorks = false
        t.on()
        t.clock.advance(30_000)
        assertEquals(LidGuard.MAX_KEYS, t.keys)
        assertFalse("closed: nothing is given back", t.wifi.on)
        t.lid.lidChanged(false)
        t.assertGivenBack()
    }

    @Test fun aFalseWakeThatWasAlreadyCountedSendsNoKey() {
        val t = Closed().closeAndSleep()
        t.sessions.falseWake()
        t.on()
        t.clock.advance(5_000)
        assertEquals(0, t.keys)
        assertTrue(t.screen)
        t.lid.lidChanged(false)
        t.assertGivenBack()
    }

    @Test fun theLidOpensWhileTheCycleIsStillBusy() {
        val t = Closed().closeAndSleep()
        t.keyWorks = false
        t.cycleBusy = true
        t.on()
        t.lid.lidChanged(false)
        t.cycleBusy = false
        t.assertGivenBack()
    }

    @Test fun aDockedThorThatStayedOnGetsItsRadiosBack() {
        val t = Closed().closeAndSleep()
        t.keyWorks = false
        t.on()
        t.lid.displayChanged(docked = true)
        t.assertGivenBack()
    }

    @Test fun openAndClosedQuicklyEndsAsleepAndTheNextWakeGivesBack() {
        for (gap in listOf(50L, 400L, 899L, 1_400L, 1_600L, 3_000L)) {
            val t = Closed().closeAndSleep()
            t.on()
            t.lid.lidChanged(false)
            t.clock.advance(gap)
            t.lid.lidChanged(true)
            t.clock.advance(60_000)
            assertFalse("closed after $gap ms: asleep", t.screen)
            assertFalse("closed after $gap ms: radios off", t.wifi.on)
            t.lid.lidChanged(false)
            t.on()
            t.assertGivenBack()
        }
    }

    @Test fun closedAgainWhileGivingBackLeavesTheRestOffUntilTheNextWake() {
        val t = Closed().closeAndSleep()
        t.openAndCloseWhileGivingBack()
        assertFalse("Wi-Fi stays off", t.wifi.on)
        t.clock.advance(60_000)
        assertFalse("asleep", t.screen)
        assertEquals("Wi-Fi never came on", listOf(false), t.wifi.sets)
        assertFalse("Bluetooth is off again", t.bluetooth.on)
        assertEquals("the apps stay stopped", 0, t.appsGivenBack)
        assertEquals("no sync with the lid closed", 0, t.syncsAfterWake)

        t.lid.lidChanged(false)
        t.on()
        t.assertGivenBack()
        assertEquals(1, t.appsGivenBack)
        assertEquals(1, t.syncsAfterWake)
    }

    @Test fun openedAgainBeforeItFellAsleepGivesTheRestBack() {
        val t = Closed().closeAndSleep()
        t.openAndCloseWhileGivingBack()
        t.clock.advance(500)
        t.lid.lidChanged(false)
        t.assertGivenBack()
        assertEquals(1, t.appsGivenBack)
        assertEquals("the sync after a wake still runs", 1, t.syncsAfterWake)
        t.clock.advance(60_000)
        assertTrue("stays on", t.screen)
        assertEquals(0, t.keys)
    }

    @Test fun dockedAfterClosingWhileGivingBackGivesTheRestBack() {
        val t = Closed().closeAndSleep()
        t.openAndCloseWhileGivingBack()
        t.lid.displayChanged(docked = true)
        t.assertGivenBack()
    }

    @Test fun aThorThatIsReallyClosedStaysAsleepWithItsRadiosOff() {
        val t = Closed().closeAndSleep()
        repeat(3) {
            t.on()
            t.clock.advance(60_000)
            assertFalse(t.screen)
        }
        assertEquals(3, t.keys)
        assertEquals(listOf(false), t.wifi.sets)
        assertEquals(0, t.realWakes)
    }

    @Test fun closingAndOpeningWhileAwakeChangesNothing() {
        val t = Closed()
        t.lid.lidChanged(true)
        t.clock.advance(1_000)
        t.lid.lidChanged(false)
        t.clock.advance(60_000)
        assertTrue(t.wifi.sets.isEmpty() && t.log.isEmpty())
    }

    @Test fun aRadioThePlayerTurnedOffStaysOff() {
        val t = Closed(wifiOn = false)
        t.lid.lidChanged(true)
        t.clock.advance(60_000)
        t.keyWorks = false
        t.on()
        t.lid.lidChanged(false)
        t.clock.advance(300_000)
        assertFalse(t.wifi.on)
        assertTrue(t.wifi.sets.isEmpty())
        assertTrue(t.bluetooth.on)
    }

    // ---- A restore that fails -------------------------------------------------------------------------------------

    private fun wokenWithFailures(failures: Int) = Closed().closeAndSleep().also {
        it.lid.lidChanged(false)
        it.wifi.failSets = failures
        it.on()
        assertEquals(listOf(Item.WIFI), it.record.state.pending)
    }

    @Test fun aRadioThatFailedThreeTimesIsTriedAgainWhileAwake() {
        for (failures in listOf(3, 5, 8)) {
            val t = wokenWithFailures(failures)
            t.clock.advance(120_000)
            t.assertGivenBack()
            assertEquals(LogKind.RECOVERY to listOf("Wi-Fi back on"), t.log.last())
        }
    }

    @Test fun itStopsTryingAndTheNextWakeTriesAgain() {
        val t = wokenWithFailures(1_000)
        t.clock.advance(3_600_000)
        val tries = t.wifi.sets.size
        t.clock.advance(3_600_000)
        assertEquals("no endless tries", tries, t.wifi.sets.size)
        t.wifi.failSets = 0
        t.off()
        t.on()
        t.assertGivenBack()
    }

    @Test fun nothingIsTriedAgainOnceAsleep() {
        val t = wokenWithFailures(3)
        t.clock.advance(1_000)
        t.off()
        val tries = t.wifi.sets.size
        t.clock.advance(600_000)
        assertEquals(tries, t.wifi.sets.size)
        assertFalse(t.wifi.on)
    }

    @Test fun aRadioThePlayerTurnedOnMeanwhileIsLeftAlone() {
        val t = wokenWithFailures(3)
        t.wifi.on = true
        t.clock.advance(5_000)
        assertTrue(t.record.state.pending.isEmpty())
        t.wifi.on = false
        t.clock.advance(600_000)
        assertFalse("turned off by hand afterwards", t.wifi.on)
    }
}
