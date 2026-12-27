package fi.voima.thor.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val KEYMAPPER = "io.github.sds100.keymapper"

/**
 * A fake Thor with Tailscale and Key Mapper. Tailscale connects [connectTakesMs] after CONNECT; Key Mapper reports each
 * change of its paused state, as 4.7 does. Time moves only when something pauses.
 */
private class VpnRig(
    var settings: SleepSettings = SleepSettings(enabled = true, tailscale = true, keyMapper = true),
    keyMapperVersion: String? = "4.7.3-foss",
) {
    var time = 0L
    private val tasks = mutableListOf<Pair<Long, () -> Unit>>()
    val pause = Pause { ms ->
        time += ms
        tasks.filter { it.first <= time }.forEach { tasks.remove(it); it.second() }
    }

    val installed = mutableMapOf(Tailscale.PACKAGE to PackageFacts("Tailscale", "1.80.0", 1)).apply {
        keyMapperVersion?.let { put(KEYMAPPER, PackageFacts("Key Mapper", it, 1)) }
    }
    val store = MemoryStore()
    var record = CycleRecord(store)
    val sent = mutableListOf<String>()
    var sends = true

    var connected: Boolean? = true
    var connectTakesMs: Long? = 1_000
    var paused = false
    /** What Key Mapper said last, as the receiver heard it; null when nothing was heard since the process started. */
    val states = KeyMapperStates()
    var reports = true

    private val broadcaster = Broadcaster { pkg, action ->
        if (!sends) return@Broadcaster false
        sent += action
        when (action) {
            Tailscale.DISCONNECT -> {
                assertTrue("disconnected before it was recorded", Item.TAILSCALE in store.state.changes)
                connected = false
            }
            Tailscale.CONNECT -> connectTakesMs?.let { ms -> tasks += time + ms to { connected = true } }
            KeyMapper.PAUSE -> {
                assertEquals(KEYMAPPER, pkg)
                assertTrue("paused before it was recorded", Item.KEYMAPPER in store.state.changes)
                if (!paused) { paused = true; if (reports) states.heard(true) }
            }
            KeyMapper.RESUME -> if (paused) { paused = false; if (reports) states.heard(false) }
        }
        true
    }

    val apps = VpnAndKeys({ installed[it] }, broadcaster, { connected }, states, { time }, pause)

    fun sleep(): List<String> = mutableListOf<String>().also { apps.stop(settings, record, it) }
    fun wake(): List<String> = mutableListOf<String>().also { apps.giveBack(record, it) }
    val changes get() = store.state.changes
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VpnAndKeysTest {
    // ---- Tailscale ------------------------------------------------------------------------------------------------

    @Test fun connectedTailscaleIsDisconnectedAndReconnectedAtWake() {
        val r = VpnRig(SleepSettings(enabled = true, tailscale = true))
        assertEquals(listOf("Tailscale disconnected"), r.sleep())
        assertEquals(Change(Tailscale.CONNECTED, Tailscale.DISCONNECTED), r.changes[Item.TAILSCALE])
        assertEquals(false, r.connected)

        assertEquals(listOf("Tailscale reconnected"), r.wake())
        assertEquals(true, r.connected)
        assertTrue(r.changes.isEmpty())
        assertEquals(listOf(Tailscale.DISCONNECT, Tailscale.CONNECT), r.sent)
    }

    @Test fun turningWifiOffPausesTailscaleToo() {
        val r = VpnRig(SleepSettings(enabled = true, wifiOff = true))
        assertEquals(listOf("Tailscale disconnected"), r.sleep())
        assertEquals(listOf("Tailscale reconnected"), r.wake())
        assertEquals(true, r.connected)
    }

    @Test fun turningWifiOffWithoutTailscaleSaysNothingAboutIt() {
        val r = VpnRig(SleepSettings(enabled = true, wifiOff = true))
        r.installed.remove(Tailscale.PACKAGE)
        assertTrue(r.sleep().isEmpty())
        assertTrue(r.sent.isEmpty())
    }

    @Test fun tailscaleThatWasNotConnectedStaysThatWay() {
        val r = VpnRig(SleepSettings(enabled = true, tailscale = true))
        r.connected = false
        assertEquals(listOf("Tailscale not connected"), r.sleep())
        assertTrue(r.changes.isEmpty())
        r.wake()
        assertTrue("never connected by sleep", r.sent.isEmpty())
    }

    @Test fun tailscaleStateUnknownIsLeftAlone() {
        val r = VpnRig(SleepSettings(enabled = true, tailscale = true))
        r.connected = null
        assertEquals(listOf("Tailscale state unknown, left as it was"), r.sleep())
        assertTrue(r.sent.isEmpty())
        assertTrue(r.changes.isEmpty())
    }

    @Test fun aReconnectThatDoesNotConfirmStaysPendingAndTheNextWakeDropsIt() {
        val r = VpnRig(SleepSettings(enabled = true, tailscale = true))
        r.connectTakesMs = null
        r.sleep()
        assertEquals(listOf("Tailscale did not confirm it reconnected"), r.wake())
        assertTrue(Item.TAILSCALE in r.changes)
        assertTrue(r.time >= VpnAndKeys.CONFIRM_MS)

        // It came up later on its own.
        r.connected = true
        assertEquals(listOf("Tailscale already connected"), r.wake())
        assertTrue(r.changes.isEmpty())
    }

    @Test fun nothingIsPausedWhenTheRecordCannotBeSaved() {
        val r = VpnRig(SleepSettings(enabled = true, tailscale = true, keyMapper = true))
        r.store.allowSave = false
        assertEquals(
            listOf("Tailscale not disconnected, could not save recovery record", "Key Mapper not paused, could not save recovery record"),
            r.sleep(),
        )
        assertTrue(r.sent.isEmpty())
    }

    @Test fun aFailedDisconnectIsNotRecorded() {
        val r = VpnRig(SleepSettings(enabled = true, tailscale = true))
        r.sends = false
        assertEquals(listOf("Tailscale could not be disconnected"), r.sleep())
        assertTrue(r.changes.isEmpty())
    }

    @Test fun tailscaleUninstalledWhileAsleepIsDropped() {
        val r = VpnRig(SleepSettings(enabled = true, tailscale = true))
        r.sleep()
        r.installed.remove(Tailscale.PACKAGE)
        assertEquals(listOf("Tailscale not installed, dropped"), r.wake())
        assertTrue(r.changes.isEmpty())
    }

    @Test fun switchingTailscaleOffGivesItBack() {
        val r = VpnRig(SleepSettings(enabled = true, tailscale = true))
        r.sleep()
        val lines = mutableListOf<String>()
        r.apps.settingsChanged(r.settings, r.settings.copy(tailscale = false), r.record, lines)
        assertEquals(listOf("Tailscale switched off", "Tailscale reconnected"), lines)
        assertTrue(r.changes.isEmpty())
    }

    // ---- Key Mapper -----------------------------------------------------------------------------------------------

    @Test fun runningKeyMapperIsPausedAndResumedAtWake() {
        val r = VpnRig(SleepSettings(enabled = true, keyMapper = true))
        r.states.heard(false)
        assertEquals(listOf("Key Mapper paused"), r.sleep())
        assertEquals(Change(KeyMapper.RUNNING, KeyMapper.PAUSED), r.changes[Item.KEYMAPPER])
        assertTrue(r.paused)
        assertEquals(listOf("Key Mapper resumed"), r.wake())
        assertFalse(r.paused)
        assertTrue(r.changes.isEmpty())
    }

    @Test fun keyMapperTheOwnerPausedStaysPaused() {
        val r = VpnRig(SleepSettings(enabled = true, keyMapper = true))
        r.paused = true
        r.states.heard(true)
        assertEquals(listOf("Key Mapper already paused"), r.sleep())
        assertTrue(r.sent.isEmpty())
        r.wake()
        assertTrue(r.paused)
    }

    @Test fun unknownStateRunningIsLearnedFromItsReport() {
        val r = VpnRig(SleepSettings(enabled = true, keyMapper = true))
        assertEquals(listOf("Key Mapper paused"), r.sleep())
        assertTrue(Item.KEYMAPPER in r.changes)
        r.wake()
        assertFalse(r.paused)
    }

    @Test fun unknownStateAlreadyPausedReportsNothingSoItStaysPaused() {
        val r = VpnRig(SleepSettings(enabled = true, keyMapper = true))
        r.paused = true
        assertEquals(listOf("Key Mapper already paused"), r.sleep())
        assertTrue(r.changes.isEmpty())
        assertTrue(r.time >= VpnAndKeys.FRESH_MS)
        r.wake()
        assertTrue("not resumed: sleep did not pause it", r.paused)
    }

    @Test fun olderKeyMapperIsSkipped() {
        val r = VpnRig(SleepSettings(enabled = true, keyMapper = true), keyMapperVersion = "4.6.2")
        assertEquals(listOf("Key Mapper too old, skipped"), r.sleep())
        assertTrue(r.sent.isEmpty())
        assertEquals(VpnAndKeys.KEYMAPPER_NEEDS, r.apps.keyMapperBlocker())
        assertFalse(r.apps.keyMapperStatus().usable)
    }

    @Test fun givingBackTwiceIsANoOp() {
        val r = VpnRig()
        r.states.heard(false)
        r.sleep()
        r.wake()
        r.sent.clear()
        assertTrue(r.wake().isEmpty())
        assertTrue(r.sent.isEmpty())
    }

    @Test fun switchingKeyMapperOffGivesItBack() {
        val r = VpnRig(SleepSettings(enabled = true, keyMapper = true))
        r.states.heard(false)
        r.sleep()
        val lines = mutableListOf<String>()
        r.apps.settingsChanged(r.settings, r.settings.copy(keyMapper = false), r.record, lines)
        assertEquals(listOf("Key Mapper switched off", "Key Mapper resumed"), lines)
        assertFalse(r.paused)
    }

    @Test fun offByDefault() {
        val d = SleepSettings()
        assertFalse(d.tailscale || d.keyMapper)
        val r = VpnRig(d.copy(enabled = true))
        assertTrue(r.sleep().isEmpty())
        assertTrue(r.sent.isEmpty())
    }

    @Test fun versionsRead() {
        assertTrue(KeyMapper.reportsState("4.7.0"))
        assertTrue(KeyMapper.reportsState("4.10.1-foss"))
        assertTrue(KeyMapper.reportsState("5.0"))
        assertFalse(KeyMapper.reportsState("4.6.9"))
        assertFalse(KeyMapper.reportsState(null))
        assertFalse(KeyMapper.reportsState("nightly"))
    }

    @Test fun blockersNameWhatIsMissing() {
        val r = VpnRig(keyMapperVersion = null)
        assertNull(r.apps.tailscaleBlocker())
        assertEquals("Key Mapper is not installed.", r.apps.keyMapperBlocker())
        r.installed.remove(Tailscale.PACKAGE)
        assertEquals("Tailscale is not installed.", r.apps.tailscaleBlocker())
    }

    @Test fun rootProbeReadsTheServiceCount() {
        assertEquals(true, RootTailscaleProbe { Result.success("1") }.connected())
        assertEquals(false, RootTailscaleProbe { Result.success("0") }.connected())
        assertNull(RootTailscaleProbe { Result.failure(Exception()) }.connected())
        assertNull(RootTailscaleProbe { Result.success(null) }.connected())
    }

    @Test fun recordRoundTrips() {
        val state = CycleState(
            active = true,
            changes = mapOf(
                Item.TAILSCALE to Change(Tailscale.CONNECTED, Tailscale.DISCONNECTED),
                Item.KEYMAPPER to Change(KeyMapper.RUNNING, KeyMapper.PAUSED),
                Item.LOCATION to Change(Change.ON, Change.OFF),
            ),
        )
        assertEquals(state, PrefsCycleStore.decode(PrefsCycleStore.encode(state)))
    }
}

/** Location is a switch like the radios: on by default, recorded first, given back only if sleep turned it off. */
class LocationOffTest {
    private class Loc(var on: Boolean?, private val store: MemoryStore) : Switch {
        val sets = mutableListOf<Boolean>()
        override fun read() = on
        override fun set(on: Boolean): Boolean {
            assertTrue("changed before it was recorded", Item.LOCATION in store.state.changes)
            sets += on
            this.on = on
            return true
        }
    }

    private class Rig(var settings: SleepSettings = SleepSettings(enabled = true)) : SleepDevice {
        val store = MemoryStore()
        val location = Loc(true, store)
        var screen = true
        val log = mutableListOf<Pair<LogKind, List<String>>>()
        var cycle = cycle()

        fun cycle() = SleepCycle(
            { settings }, this, SleepSwitches(Fixed(), Fixed(), Fixed(), location), CycleRecord(store),
            object : DelayTimer {
                override fun schedule(ms: Long, kind: DelayKind) {}
                override fun cancel() {}
            },
            { kind, steps -> log += kind to steps }, {},
        )

        override fun screenOn() = screen
        override fun pluggedIn() = false
        fun sleep() { screen = false; cycle.screenOff() }
        fun wake() { screen = true; cycle.screenOn() }
    }

    private class Fixed : Switch {
        override fun read() = false
        override fun set(on: Boolean) = true
    }

    @Test fun onByDefault() = assertTrue(SleepSettings().locationOff)

    @Test fun turnedOffAndBackOn() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        assertEquals(false, r.location.on)
        assertEquals(Change(Change.ON, Change.OFF), r.store.state.changes[Item.LOCATION])
        assertEquals(listOf("Location turned off"), r.log.last().second)
        r.wake()
        assertEquals(true, r.location.on)
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.WAKE to listOf("Location back on"), r.log.last())
    }

    @Test fun alreadyOffIsNotTouched() {
        val r = Rig()
        r.location.on = false
        r.cycle.start()
        r.sleep()
        r.wake()
        assertTrue(r.location.sets.isEmpty())
    }

    @Test fun turnedOnByTheOwnerWhileAsleepIsLeftAlone() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        r.location.on = true
        r.wake()
        assertEquals(listOf(false), r.location.sets)
        assertTrue(r.store.state.changes.isEmpty())
    }

    @Test fun switchedOffMeansLeftAlone() {
        val r = Rig(SleepSettings(enabled = true, locationOff = false))
        r.cycle.start()
        r.sleep()
        assertTrue(r.location.sets.isEmpty())
    }

    @Test fun restartAndManageSleepOffGiveItBack() {
        val r = Rig()
        r.cycle.start()
        r.sleep()
        r.screen = true
        r.cycle = r.cycle()
        r.cycle.start()
        assertEquals(true, r.location.on)

        r.sleep()
        r.cycle.stop()
        assertEquals(true, r.location.on)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun keyMapperReportsStateHandlesOversizedVersionNumbers() {
        assertTrue(KeyMapper.reportsState("4.7.0"))
        assertFalse(KeyMapper.reportsState("4.6.9"))
        assertFalse(KeyMapper.reportsState("999999999999999999999.0"))
        assertFalse(KeyMapper.reportsState("4.999999999999999999999"))
    }
}
