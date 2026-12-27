package fi.voima.thor.sleep

import fi.voima.thor.core.root.RootClient
import fi.voima.thor.sleep.DeepDoze.Companion.HOLD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Thor's Doze as section 18 measured it. Every command is logged; a change must be recorded first. */
private class FakeDoze(private val store: MemoryStore) : Doze {
    var deepEnabled = false
    var forced = false
    val constants = mutableMapOf<String, String>()
    val commands = mutableListOf<String>()
    var readable = true
    var forceTakes = true
    /** Called after each command, so a test can play the Thor waking or a crash. */
    var after: (String) -> Unit = {}

    override fun read() = if (readable) DozeState(deepEnabled, forced) else null
    override fun enableDeep() = run("enable deep", Item.DEEP_DOZE) { deepEnabled = true }
    override fun disableDeep() = run("disable deep", null) { deepEnabled = false; forced = false }
    override fun force() = run("force-idle deep", Item.DEEP_DOZE) {
        // "Unable to go deep idle; not enabled" otherwise.
        if (deepEnabled && forceTakes) forced = true
    }
    override fun unforce() = run("unforce", null) { forced = false }
    override fun constant(key: String) = if (readable) constants[key] ?: DeepDoze.UNSET else null
    override fun putConstant(key: String, value: String) =
        run("put $key $value", Item.DOZE_WINDOWS.takeIf { value == HOLD }) { constants[key] = value }
    override fun deleteConstant(key: String) = run("delete $key", null) { constants.remove(key) }

    private fun run(command: String, mustBeRecorded: Item?, block: () -> Unit): Boolean {
        if (mustBeRecorded != null) assertTrue("$command before $mustBeRecorded was recorded", mustBeRecorded in store.state.changes)
        commands += command
        block()
        after(command)
        return true
    }

    fun reboot() {
        deepEnabled = false
        forced = false
    }
}

private class AlwaysOn : Switch {
    var on = true
    /** What happens elsewhere while the switch takes its time. */
    var meanwhile: (() -> Unit)? = null
    override fun read() = on
    override fun set(on: Boolean): Boolean {
        meanwhile?.also { meanwhile = null }?.invoke()
        this.on = on
        return true
    }
}

private class DozeRig(var settings: SleepSettings = SleepSettings(enabled = true, wifiOff = true, deepDoze = true)) : SleepDevice {
    val store = MemoryStore()
    val doze = FakeDoze(store)
    val wifi = AlwaysOn()
    var screen = true
    var falseWake = false
    val log = mutableListOf<Pair<LogKind, List<String>>>()
    /** Every Wi-Fi and Doze change, in order. */
    val order = mutableListOf<String>()
    lateinit var cycle: SleepCycle

    init {
        restart()
    }

    override fun screenOn() = screen
    override fun pluggedIn() = false

    fun restart(): SleepCycle {
        val recordedWifi = object : Switch {
            override fun read() = wifi.read()
            override fun set(on: Boolean): Boolean { order += "wifi $on"; return wifi.set(on) }
        }
        val steps = object : SleepSteps {
            override fun isFalseWake() = falseWake
            override fun giveBack(record: CycleRecord, log: MutableList<String>) { order += "apps" }
        }
        doze.after = { order += it }
        cycle = SleepCycle(
            { settings }, this, SleepSwitches(recordedWifi, AlwaysOn(), AlwaysOn()), CycleRecord(store),
            object : DelayTimer {
                override fun schedule(ms: Long, kind: DelayKind) {}
                override fun cancel() {}
            },
            { kind, steps -> log += kind to steps }, {}, steps, DeepDoze(doze),
        )
        return cycle
    }

    fun sleep() { screen = false; cycle.screenOff() }
    fun wake() { screen = true; cycle.screenOn() }
    fun lastLog() = log.last()
    val changes get() = store.state.changes
}

class DeepDozeTest {
    @Test fun appliedAfterTheRadiosAndRecordedBeforeEachChange() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        assertEquals(
            listOf(
                "wifi false",
                "put idle_to $HOLD", "put max_idle_to $HOLD",
                "enable deep", "force-idle deep",
            ),
            r.order,
        )
        assertEquals(Change("unset/unset", HOLD), r.changes[Item.DOZE_WINDOWS])
        assertEquals(Change(Change.OFF, DeepDoze.FORCED), r.changes[Item.DEEP_DOZE])
        assertTrue(r.doze.forced)
        assertEquals(LogKind.SLEEP to listOf("Wi-Fi turned off", "Doze windows held off", "Deep Doze on"), r.lastLog())
    }

    @Test fun offByDefault() {
        val r = DozeRig(SleepSettings(enabled = true, wifiOff = true))
        r.cycle.start()
        r.sleep()
        assertTrue(r.doze.commands.isEmpty())
        assertFalse(Item.DEEP_DOZE in r.changes)
    }

    @Test fun deepAlreadyEnabledIsOnlyForced() {
        val r = DozeRig()
        r.doze.deepEnabled = true
        r.cycle.start()
        r.sleep()
        assertEquals(listOf("put idle_to $HOLD", "put max_idle_to $HOLD", "force-idle deep"), r.doze.commands)
        assertEquals(Change.ON, r.changes[Item.DEEP_DOZE]?.earlier)

        r.wake()
        assertTrue("deep Doze that was on stays on", r.doze.deepEnabled)
        assertFalse(r.doze.forced)
        assertTrue(r.changes.isEmpty())
    }

    @Test fun alreadyInTheWantedStateIsNotChangedOrRecorded() {
        val r = DozeRig()
        r.doze.deepEnabled = true
        r.doze.forced = true
        r.doze.constants += mapOf("idle_to" to HOLD, "max_idle_to" to HOLD)
        r.cycle.start()
        r.sleep()
        assertTrue(r.doze.commands.isEmpty())
        assertFalse(Item.DEEP_DOZE in r.changes || Item.DOZE_WINDOWS in r.changes)
        assertEquals(listOf("Wi-Fi turned off", "Doze windows already held off", "Deep Doze already on"), r.lastLog().second)

        r.wake()
        assertTrue("left as it was", r.doze.forced)
        assertEquals(HOLD, r.doze.constants["idle_to"])
    }

    @Test fun aFailedForceKeepsItsEntryAndWakeDropsIt() {
        val r = DozeRig()
        r.doze.forceTakes = false
        r.cycle.start()
        r.sleep()
        assertEquals("Deep Doze could not be turned on", r.lastLog().second.last())
        assertEquals(Change(Change.OFF, DeepDoze.FORCED), r.changes[Item.DEEP_DOZE])

        r.wake()
        assertFalse("deep Doze it enabled is disabled again", r.doze.deepEnabled)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.lastLog().second.contains("Deep Doze off"))
    }

    @Test fun unreadableStateChangesNothing() {
        val r = DozeRig()
        r.doze.readable = false
        r.cycle.start()
        r.sleep()
        assertTrue(r.doze.commands.isEmpty())
        assertEquals(
            listOf("Wi-Fi turned off", "Doze windows unknown, left as they were", "Deep Doze state unknown, left as it was"),
            r.lastLog().second,
        )
    }

    @Test fun notAppliedWhenTheThorWokeDuringSleep() {
        val r = DozeRig()
        r.cycle.start()
        r.screen = false
        r.doze.after = {}
        // The Thor wakes while Wi-Fi turns off.
        val wifiThenWake = object : Switch {
            override fun read() = r.wifi.read()
            override fun set(on: Boolean): Boolean { r.screen = true; return r.wifi.set(on) }
        }
        r.cycle = SleepCycle(
            { r.settings }, r, SleepSwitches(wifiThenWake, AlwaysOn(), AlwaysOn()), CycleRecord(r.store),
            object : DelayTimer {
                override fun schedule(ms: Long, kind: DelayKind) {}
                override fun cancel() {}
            },
            { kind, steps -> r.log += kind to steps }, {}, SleepSteps.None, DeepDoze(r.doze),
        )
        r.cycle.start()
        assertTrue(r.doze.commands.isEmpty())
        assertEquals(listOf("Wi-Fi turned off", "Woke before everything was changed"), r.lastLog().second)
    }

    @Test fun forcedAfterAllWhenAFalseWakeCameFirst() {
        val r = DozeRig()
        r.cycle.start()
        r.wifi.meanwhile = { r.screen = true; r.falseWake = true }
        r.sleep()
        assertFalse(r.doze.forced)
        r.cycle.screenOn()
        r.sleep()
        assertTrue(r.doze.forced)
        r.falseWake = false
        r.wake()
        assertFalse(r.doze.deepEnabled || r.doze.forced)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun realWakeSendsTheRadiosThenEndsDozeAndClearsTheWindowsBeforeApps() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.order.clear()
        r.wake()
        assertEquals(
            listOf("wifi true", "unforce", "disable deep", "delete idle_to", "delete max_idle_to", "apps"),
            r.order,
        )
        assertFalse(r.doze.deepEnabled || r.doze.forced)
        assertTrue(r.doze.constants.isEmpty())
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.WAKE to listOf("Wi-Fi back on", "Deep Doze off", "Doze windows back"), r.lastLog())
    }

    @Test fun falseWakeDoesNothing() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.doze.commands.clear()
        r.falseWake = true
        r.wake()
        assertTrue(r.doze.commands.isEmpty())
        assertTrue(r.doze.forced)
        assertTrue(r.store.state.active)
        assertEquals(setOf(Item.WIFI, Item.DOZE_WINDOWS, Item.DEEP_DOZE), r.changes.keys)
    }

    @Test fun restartWithTheScreenOnGivesBack() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.screen = true
        r.restart().start()
        assertFalse(r.doze.forced || r.doze.deepEnabled)
        assertTrue(r.doze.constants.isEmpty())
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.RECOVERY, r.lastLog().first)
    }

    @Test fun afterARebootTheForceIsGoneAndTheWindowsAreStillOurs() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.doze.reboot()
        r.wifi.on = true
        r.screen = true
        r.doze.commands.clear()
        r.restart().start()
        assertEquals(listOf("delete idle_to", "delete max_idle_to"), r.doze.commands)
        assertEquals(
            listOf("Restored after a restart", "Wi-Fi already on", "Deep Doze already off", "Doze windows back"),
            r.lastLog().second,
        )
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun manageSleepOffGivesBack() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.cycle.stop()
        assertFalse(r.doze.forced || r.doze.deepEnabled)
        assertTrue(r.doze.constants.isEmpty())
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun someoneElseChangedIdleToSoTheirsStays() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.doze.constants["idle_to"] = "1800000"
        r.doze.constants["max_idle_to"] = "7200000"
        r.wake()
        assertEquals("1800000", r.doze.constants["idle_to"])
        assertEquals("7200000", r.doze.constants["max_idle_to"])
        assertFalse(Item.DOZE_WINDOWS in r.changes)
        assertTrue(r.lastLog().second.contains("Doze windows already changed, left as they were"))
    }

    @Test fun anEarlierValueIsPutBack() {
        val r = DozeRig()
        r.doze.constants["idle_to"] = "1800000"
        r.cycle.start()
        r.sleep()
        assertEquals(Change("1800000/unset", HOLD), r.changes[Item.DOZE_WINDOWS])
        r.wake()
        assertEquals(mapOf("idle_to" to "1800000"), r.doze.constants)
        assertTrue(r.doze.commands.containsAll(listOf("put idle_to 1800000", "delete max_idle_to")))
    }

    @Test fun givingBackTwiceIsANoOp() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.wake()
        r.doze.commands.clear()
        val record = CycleRecord(r.store)
        DeepDoze(r.doze).giveBack(record, mutableListOf())
        r.cycle.stop()
        assertTrue(r.doze.commands.isEmpty())

        // Entries replayed after a crash halfway: the device is already back, so both just drop.
        record.put(Item.DOZE_WINDOWS, Change("unset/unset", HOLD))
        record.put(Item.DEEP_DOZE, Change(Change.OFF, DeepDoze.FORCED))
        val lines = mutableListOf<String>()
        DeepDoze(r.doze).giveBack(record, lines)
        assertTrue(r.doze.commands.isEmpty())
        assertTrue(record.changes.isEmpty())
        assertEquals(listOf("Deep Doze already off", "Doze windows already changed, left as they were"), lines)
    }

    @Test fun aCrashBetweenUnforceAndDisableStillDisables() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.doze.forced = false
        r.screen = true
        r.restart().start()
        assertFalse(r.doze.deepEnabled)
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun whatCantBeGivenBackStaysPendingUnderOneLabel() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.doze.readable = false
        r.wake()
        assertEquals(listOf(Item.DEEP_DOZE, Item.DOZE_WINDOWS), r.store.state.pending)
        assertEquals("Not given back: Deep Doze", r.lastLog().second.last())
        assertEquals("Wi-Fi, Deep Doze", Item.labels(listOf(Item.WIFI, Item.DEEP_DOZE, Item.DOZE_WINDOWS)))
    }

    @Test fun switchingDeepDozeOffGivesAPendingRestoreBack() {
        val r = DozeRig()
        r.cycle.start()
        r.sleep()
        r.doze.readable = false
        r.wake()
        r.doze.readable = true
        r.settings = r.settings.copy(deepDoze = false)
        r.cycle.deepDozeSwitchedOff()
        assertTrue(r.store.state.pending.isEmpty())
        assertFalse(r.doze.forced || r.doze.deepEnabled)
        assertEquals(LogKind.RECOVERY to listOf("Deep Doze switched off", "Deep Doze off", "Doze windows back"), r.lastLog())
    }

    @Test fun switchingDeepDozeOffWithNothingPendingDoesNothing() {
        val r = DozeRig()
        r.cycle.start()
        r.cycle.deepDozeSwitchedOff()
        assertTrue(r.log.isEmpty())
        assertTrue(r.doze.commands.isEmpty())
    }

    @Test fun pluggingInLeavesDozeAlone() {
        val r = DozeRig(SleepSettings(enabled = true, batterySaverOn = true, deepDoze = true))
        r.cycle.start()
        r.sleep()
        r.doze.commands.clear()
        r.cycle.powerConnected()
        r.cycle.powerDisconnected()
        assertTrue(r.doze.commands.isEmpty())
        assertTrue(r.doze.forced)
    }

    @Test fun recordRoundTripsAndOldRecordsStillRead() {
        val state = CycleState(
            active = true,
            changes = mapOf(
                Item.WIFI to Change("on", "off"),
                Item.DOZE_WINDOWS to Change("1800000/unset", HOLD),
                Item.DEEP_DOZE to Change("off", DeepDoze.FORCED),
            ),
        )
        assertEquals(state, PrefsCycleStore.decode(PrefsCycleStore.encode(state)))
        assertEquals(
            CycleState(changes = mapOf(Item.WIFI to Change("on", "off"))),
            PrefsCycleStore.decode("active 0\nWIFI on off"),
        )
    }

    @Test fun earlierWindowsRead() {
        assertEquals(listOf("unset", "unset"), DeepDoze.earlierWindows("unset/unset"))
        assertEquals(listOf("3600000", "3600000"), DeepDoze.earlierWindows("3600000"))
        assertEquals(listOf("unset", "unset"), DeepDoze.earlierWindows(""))
    }

    /** Through the real root client, which reads the bare "null" of an unset key as no output. */
    @Test fun rootDozeParsesTheThorsReplies() {
        val config = mapOf("idle_to" to "null", "max_idle_to" to "21600000")
        val root = RootClient({ command ->
            val key = config.keys.firstOrNull { command.endsWith("device_idle $it)") || command.endsWith("device_idle $it") }
            when {
                key != null && command.startsWith("echo =$(") -> "=${config[key]}\n"
                key != null -> "${config[key]}\n"
                command.startsWith("dumpsys deviceidle |") -> "  mLightEnabled=false  mDeepEnabled=true   mForceIdle=false "
                else -> ""
            }.toByteArray()
        })
        val doze = RootDoze(root)
        assertEquals(DozeState(deepEnabled = true, forced = false), doze.read())
        assertEquals(DeepDoze.UNSET, doze.constant("idle_to"))
        assertEquals("21600000", doze.constant("max_idle_to"))
        assertNull(RootDoze { Result.success("") }.read())
        assertNull("a command that printed nothing is unknown", RootDoze { Result.success("=") }.constant("idle_to"))
        assertNull(RootDoze { Result.success(null) }.constant("idle_to"))
        assertNull(RootDoze { Result.failure(Exception()) }.constant("idle_to"))
    }

    /** Qualcomm's compile pass reads the property as Doze starts; the same root command puts it back. */
    @Test fun forcingSkipsTheVendorsAppCompile() {
        val sent = mutableListOf<String>()
        RootDoze { sent += it; Result.success("Now forced in to deep idle mode") }.force()
        val steps = sent.single().split("; ")
        assertEquals(
            listOf(
                "p=\$(getprop pm.dexopt.bg-dexopt)", "setprop pm.dexopt.bg-dexopt speed",
                "dumpsys deviceidle force-idle deep", "sleep 1", "setprop pm.dexopt.bg-dexopt \"\$p\"",
            ),
            steps,
        )
        assertTrue("fits the root service", sent.single().length < 250)
    }
}
