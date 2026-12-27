package fi.voima.thor.sleep

import fi.voima.thor.core.root.RootExec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val GAME = "dev.eden.eden_emulator"
private const val UID = 10234

/**
 * The Thor's cgroup freezer as measured on a Thor: one cgroup per process under the app's uid. A freeze must be
 * recorded first; every write is logged in [commands].
 */
private class FakeFreezer(private val store: MemoryStore) : Freezer {
    var top: Result<String?> = Result.success(GAME)
    val realApps = mutableSetOf(GAME, "other.game")
    val uids = mutableMapOf(GAME to UID, "other.game" to 10300)
    /** pid to frozen, per uid. A pid that is missing has closed. */
    val procs = mutableMapOf(UID to mutableMapOf(4100 to false, 4180 to false), 10300 to mutableMapOf(5000 to false))
    var readable = true
    var writes = true
    var freezeTakes = true
    var thawTakes = true
    val commands = mutableListOf<String>()
    var after: (String) -> Unit = {}

    override fun top() = top
    override fun isRealApp(pkg: String) = pkg in realApps
    override fun uid(pkg: String) = uids[pkg]
    override fun pids(uid: Int) = if (readable) procs[uid]?.keys?.toList().orEmpty() else null

    override fun write(uid: Int, pids: List<Int>, frozen: Boolean): Boolean {
        if (frozen) {
            val recorded = listOfNotNull(store.state.changes[Item.GAME], store.state.changes[Item.APPS]).flatMap(::frozenApps)
            assertTrue("frozen before it was recorded", recorded.any { it.uid == uid && it.pids.containsAll(pids) })
        }
        val command = "${if (frozen) "freeze" else "thaw"} $uid ${pids.joinToString(",")}"
        commands += command
        if (!writes) return false
        val takes = if (frozen) freezeTakes else thawTakes
        if (takes) procs[uid]?.let { live -> pids.filter { it in live }.forEach { live[it] = frozen } }
        after(command)
        return true
    }

    override fun frozen(uid: Int, pids: List<Int>): Map<Int, Boolean>? {
        if (!readable) return null
        val live = procs[uid].orEmpty()
        return pids.filter { it in live }.associateWith { live.getValue(it) }
    }

    fun anyFrozen() = procs.values.any { m -> m.values.any { it } }
    fun allFrozen(uid: Int = UID) = procs.getValue(uid).values.all { it }
}

private class Off : Switch {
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

private class FreezeRig(var settings: SleepSettings = SleepSettings(enabled = true, wifiOff = true, pauseGame = true)) : SleepDevice {
    val store = MemoryStore()
    val freezer = FakeFreezer(store)
    val wifi = Off()
    var screen = true
    var falseWake = false
    var falseWakeCalls = 0
    val log = mutableListOf<Pair<LogKind, List<String>>>()
    /** Every Wi-Fi change and freezer write, in order. */
    val order = mutableListOf<String>()
    var pausedMs = 0L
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
            override fun onFalseWake() { falseWakeCalls++ }
            override fun giveBack(record: CycleRecord, log: MutableList<String>) { order += "apps" }
        }
        freezer.after = { order += it }
        cycle = SleepCycle(
            { settings }, this, SleepSwitches(recordedWifi, Off(), Off()), CycleRecord(store),
            object : DelayTimer {
                override fun schedule(ms: Long, kind: DelayKind) {}
                override fun cancel() {}
            },
            { kind, steps -> log += kind to steps }, {}, steps, null, GameFreeze(freezer) { pausedMs += it },
            AppsFreeze(freezer) { pausedMs += it },
        )
        return cycle
    }

    fun sleep() { screen = false; cycle.screenOff() }
    fun wake() { screen = true; cycle.screenOn() }
    fun lastLog() = log.last()
    val changes get() = store.state.changes
}

class GameFreezeTest {
    @Test fun everyProcessIsFrozenAfterTheRadiosAndRecordedFirst() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        assertEquals(listOf("wifi false", "freeze $UID 4100,4180"), r.order)
        assertTrue(r.freezer.allFrozen())
        assertEquals(Change("$GAME:$UID", "4100,4180"), r.changes[Item.GAME])
        assertEquals(LogKind.SLEEP to listOf("Wi-Fi turned off", "Game paused ($GAME)"), r.lastLog())
    }

    @Test fun offByDefault() {
        val r = FreezeRig(SleepSettings(enabled = true, wifiOff = true))
        r.cycle.start()
        r.sleep()
        assertTrue(r.freezer.commands.isEmpty())
        assertFalse(Item.GAME in r.changes)
    }

    @Test fun realWakeThawsBeforeAnythingElse() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.order.clear()
        r.wake()
        assertEquals(listOf("thaw $UID 4100,4180", "wifi true", "apps"), r.order)
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.WAKE to listOf("Game resumed", "Wi-Fi back on"), r.lastLog())
    }

    @Test fun falseWakeThawsAndTheScreenOffAfterItFreezesAgain() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.falseWake = true
        r.wake()
        assertFalse("a frozen game must never see the screen on", r.freezer.anyFrozen())
        assertEquals(1, r.falseWakeCalls)
        assertTrue("the cycle goes on", r.store.state.active)
        assertFalse(Item.GAME in r.changes)
        assertEquals(LogKind.LID to listOf("Screen on with the lid closed", "Game resumed"), r.lastLog())
        assertEquals(Change.OFF, Change.state(r.wifi.on))

        r.sleep()
        assertTrue(r.freezer.allFrozen())
        assertEquals(Change("$GAME:$UID", "4100,4180"), r.changes[Item.GAME])
        assertEquals(LogKind.SLEEP to listOf("Back to sleep", "Game paused ($GAME)"), r.lastLog())

        r.falseWake = false
        r.wake()
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun aScreenOffWithoutAFalseWakeThawLeavesTheFreezerAlone() {
        val r = FreezeRig(SleepSettings(enabled = true, wifiOff = true))
        r.cycle.start()
        r.sleep()
        r.falseWake = true
        r.wake()
        r.sleep()
        assertTrue(r.freezer.commands.isEmpty())
    }

    @Test fun switchedOffDuringAFalseWakeIsNotFrozenAgain() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.falseWake = true
        r.wake()
        r.settings = r.settings.copy(pauseGame = false)
        r.sleep()
        assertFalse(r.freezer.anyFrozen())
    }

    @Test fun noGameInFrontPausesNothing() {
        for ((top, line) in listOf(
            Result.success<String?>("com.android.launcher3") to "No game in front",
            Result.success<String?>(null) to "No game in front",
            Result.failure<String?>(Exception("root")) to "App in front unknown, no game paused",
        )) {
            val r = FreezeRig()
            r.freezer.top = top
            r.cycle.start()
            r.sleep()
            assertTrue(r.freezer.commands.isEmpty())
            assertFalse(Item.GAME in r.changes)
            assertEquals(line, r.lastLog().second.last())
        }
    }

    @Test fun aGameWithNoRunningProcessIsLeftAlone() {
        val r = FreezeRig()
        r.freezer.procs[UID]!!.clear()
        r.cycle.start()
        r.sleep()
        assertTrue(r.freezer.commands.isEmpty())
        assertEquals("Game not running, not paused", r.lastLog().second.last())
    }

    @Test fun aFailedFreezeNeverBlocksSleepAndWakeStillThaws() {
        val r = FreezeRig()
        r.freezer.writes = false
        r.cycle.start()
        r.sleep()
        assertTrue(r.store.state.active)
        assertEquals("Game could not be paused", r.lastLog().second.last())

        r.freezer.writes = true
        r.wake()
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun aFreezeThatDoesNotSettleIsLoggedAndKept() {
        val r = FreezeRig()
        r.freezer.freezeTakes = false
        r.cycle.start()
        r.sleep()
        assertEquals("Game could not be paused fully ($GAME)", r.lastLog().second.last())
        assertTrue(Item.GAME in r.changes)
        assertEquals(GameFreeze.SETTLE_MS, r.pausedMs)
    }

    @Test fun aProcessThatClosedWhileAsleepIsDropped() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.freezer.procs[UID]!!.remove(4180)
        r.wake()
        assertEquals(listOf("thaw $UID 4100,4180"), r.freezer.commands.drop(1))
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun aGameThatClosedEntirelyIsDropped() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.freezer.procs[UID]!!.clear()
        r.wake()
        assertEquals(CycleState(), r.store.state)
        assertEquals("Paused game has closed", r.lastLog().second.first())
    }

    @Test fun aThawThatFailsIsTriedAgainThenStaysPending() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.freezer.thawTakes = false
        r.wake()
        assertEquals(SleepCycle.RESTORE_TRIES, r.freezer.commands.count { it.startsWith("thaw") })
        assertEquals(listOf(Item.GAME), r.store.state.pending)
        assertEquals("Not given back: Paused game", r.lastLog().second.last())

        // The next screen-on tries again first.
        r.freezer.thawTakes = true
        r.sleep()
        r.wake()
        assertFalse(r.freezer.anyFrozen())
        assertTrue(r.store.state.pending.isEmpty())
    }

    @Test fun aPendingThawAloneIsLoggedAtTheNextScreenOn() {
        val r = FreezeRig(SleepSettings(enabled = true, pauseGame = true))
        r.cycle.start()
        r.sleep()
        r.freezer.thawTakes = false
        r.wake()
        r.freezer.thawTakes = true
        r.cycle.screenOn()
        assertFalse(r.freezer.anyFrozen())
        assertEquals(LogKind.WAKE to listOf("Game resumed"), r.lastLog())
    }

    @Test fun switchingPauseOffThawsAPendingRestore() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.freezer.thawTakes = false
        r.wake()
        r.freezer.thawTakes = true
        r.settings = r.settings.copy(pauseGame = false)
        r.cycle.pauseGameSwitchedOff()
        assertFalse(r.freezer.anyFrozen())
        assertEquals(LogKind.RECOVERY to listOf("Pause the game switched off", "Game resumed"), r.lastLog())
    }

    @Test fun switchingPauseOffWithNothingPendingDoesNothing() {
        val r = FreezeRig()
        r.cycle.start()
        r.cycle.pauseGameSwitchedOff()
        assertTrue(r.log.isEmpty())
    }

    @Test fun restartWithTheScreenOnThawsFirst() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.screen = true
        r.order.clear()
        r.restart().start()
        assertEquals("thaw $UID 4100,4180", r.order.first())
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
        assertEquals(listOf("Restored after a restart", "Game resumed", "Wi-Fi back on"), r.lastLog().second)
    }

    @Test fun restartWhileAsleepKeepsTheGameFrozenUntilWake() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.restart().start()
        assertTrue(r.freezer.allFrozen())
        r.wake()
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun manageSleepOffThaws() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.cycle.stop()
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun givingBackTwiceIsANoOp() {
        val r = FreezeRig()
        r.cycle.start()
        r.sleep()
        r.wake()
        r.freezer.commands.clear()
        val record = CycleRecord(r.store)
        GameFreeze(r.freezer) {}.giveBack(record, mutableListOf())
        r.cycle.stop()
        assertTrue(r.freezer.commands.isEmpty())

        // Replayed after a crash: the game is already running, so the thaw changes nothing and the entry drops.
        record.put(Item.GAME, Change("$GAME:$UID", "4100,4180"))
        val lines = mutableListOf<String>()
        GameFreeze(r.freezer) {}.giveBack(record, lines)
        assertTrue(record.changes.isEmpty())
        assertFalse(r.freezer.anyFrozen())
        assertEquals(listOf("Game resumed"), lines)
    }

    @Test fun anUnreadableEntryIsDropped() {
        val record = CycleRecord(MemoryStore())
        record.put(Item.GAME, Change("garbage", "x"))
        val lines = mutableListOf<String>()
        GameFreeze(FakeFreezer(MemoryStore())) {}.giveBack(record, lines)
        assertTrue(record.changes.isEmpty())
        assertEquals(listOf("Paused game entry unreadable, dropped"), lines)
    }

    @Test fun aDifferentGameLeftFromBeforeIsThawedFirst() {
        val r = FreezeRig()
        r.freezer.procs.getValue(10300)[5000] = true
        r.store.state = CycleState(changes = mapOf(Item.GAME to Change("other.game:10300", "5000")))
        r.screen = false
        r.restart().start()
        assertFalse(r.freezer.procs.getValue(10300).getValue(5000))
        assertTrue(r.freezer.allFrozen())
        assertEquals(Change("$GAME:$UID", "4100,4180"), r.changes[Item.GAME])
    }

    @Test fun notFrozenWhenTheThorWokeDuringSleep() {
        val r = FreezeRig()
        r.cycle.start()
        val wifiThenWake = object : Switch {
            override fun read() = r.wifi.read()
            override fun set(on: Boolean): Boolean { r.screen = true; return r.wifi.set(on) }
        }
        r.screen = false
        r.cycle = SleepCycle(
            { r.settings }, r, SleepSwitches(wifiThenWake, Off(), Off()), CycleRecord(r.store),
            object : DelayTimer {
                override fun schedule(ms: Long, kind: DelayKind) {}
                override fun cancel() {}
            },
            { kind, steps -> r.log += kind to steps }, {}, SleepSteps.None, null, GameFreeze(r.freezer) {},
        )
        r.cycle.start()
        assertTrue(r.freezer.commands.isEmpty())
        assertEquals(listOf("Wi-Fi turned off", "Woke before everything was changed"), r.lastLog().second)
    }

    @Test fun frozenAfterAllWhenAFalseWakeCameFirst() {
        val r = FreezeRig()
        r.cycle.start()
        r.wifi.meanwhile = { r.screen = true; r.falseWake = true }
        r.sleep()
        assertFalse(r.freezer.anyFrozen())
        r.cycle.screenOn()
        r.sleep()
        assertTrue(r.freezer.allFrozen())
        r.falseWake = false
        r.wake()
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
    }

    private val chat = "chat.app"

    private fun chatRig(vararg picked: String) = FreezeRig(SleepSettings(enabled = true, wifiOff = true, pausedApps = picked.toSet())).apply {
        freezer.realApps += chat
        freezer.uids[chat] = 10400
        freezer.procs[10400] = mutableMapOf(6000 to false, 6001 to false)
    }

    @Test fun pickedAppsArePausedAndResumedBeforeAnythingElse() {
        val r = chatRig(chat, "other.game")
        r.cycle.start()
        r.sleep()
        assertEquals(listOf("wifi false", "freeze 10400 6000,6001", "freeze 10300 5000"), r.order)
        assertEquals(Change("$chat:10400;other.game:10300", "6000,6001;5000"), r.changes[Item.APPS])
        assertFalse("the game in front isn't picked", r.freezer.allFrozen())
        r.order.clear()
        r.wake()
        assertEquals(listOf("thaw 10400 6000,6001", "thaw 10300 5000", "wifi true", "apps"), r.order)
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
        assertEquals(LogKind.WAKE to listOf("Apps resumed", "Wi-Fi back on"), r.lastLog())
    }

    @Test fun aPickedGameInFrontIsPausedOnce() {
        val r = chatRig(GAME, chat)
        r.settings = r.settings.copy(pauseGame = true)
        r.cycle.start()
        r.sleep()
        assertEquals(listOf("freeze $UID 4100,4180", "freeze 10400 6000,6001"), r.freezer.commands)
    }

    @Test fun pickedAppsThatDoNotRunOrMayNotBePausedAreLeftOut() {
        val r = chatRig(chat, "gone.app", "a.launcher")
        r.freezer.procs[10400]!!.clear()
        r.cycle.start()
        r.sleep()
        assertTrue(r.freezer.commands.isEmpty())
        assertFalse(Item.APPS in r.changes)
        assertEquals(listOf("Wi-Fi turned off"), r.lastLog().second)
    }

    @Test fun aFalseWakeResumesPickedAppsUntilTheScreenGoesOffAgain() {
        val r = chatRig(chat)
        r.cycle.start()
        r.sleep()
        r.falseWake = true
        r.wake()
        assertFalse(r.freezer.anyFrozen())
        r.sleep()
        assertTrue(r.freezer.allFrozen(10400))
        assertEquals(LogKind.SLEEP to listOf("Back to sleep", "Apps paused ($chat)"), r.lastLog())
    }

    @Test fun anAppThatCouldNotBeResumedIsAPendingRestoreUntilItIs() {
        val r = chatRig(chat)
        r.cycle.start()
        r.sleep()
        r.freezer.thawTakes = false
        r.wake()
        assertEquals(listOf(Item.APPS), r.store.state.pending)
        r.freezer.thawTakes = true
        r.cycle.pausedAppsChanged()
        assertFalse(r.freezer.anyFrozen())
        assertEquals(CycleState(), r.store.state)
    }

    @Test fun entryRoundTrips() {
        val game = FrozenGame(GAME, UID, listOf(4100, 4180))
        assertEquals(game, FrozenGame.of(game.change()))
        val state = CycleState(active = true, changes = mapOf(Item.GAME to game.change()))
        assertEquals(state, PrefsCycleStore.decode(PrefsCycleStore.encode(state)))
        assertNull(FrozenGame.of(Change("$GAME:$UID", "")))
        assertNull(FrozenGame.of(Change(GAME, "4100")))
    }

    @Test fun discoveryUsesMembershipEvenWhenTheProcessFileReportsZeroBytes() {
        // On Windows the shell that comes with Git.
        val sh = listOf("/bin/sh", "C:/Program Files/Git/bin/sh.exe").firstOrNull { java.io.File(it).exists() }
        org.junit.Assume.assumeTrue("no shell here", sh != null)
        val dir = java.nio.file.Files.createTempDirectory("game-freeze").toFile()
        val shell = RootExec { command ->
            assertTrue(command.replace(dir.invariantSeparatorsPath, "${RootFreezer.ROOT}/uid_1099999").length < 256)
            // Through standard input: Windows loses the double quotes in an argument.
            val run = ProcessBuilder(sh).start()
            run.outputStream.use { it.write(command.toByteArray()) }
            Result.success(run.inputStream.bufferedReader().use { it.readText() })
        }
        try {
            fun group(pid: Int, populated: Int) {
                val group = dir.resolve("pid_$pid").apply { mkdir() }
                group.resolve("cgroup.procs").createNewFile()
                group.resolve("cgroup.events").writeText("populated $populated\nfrozen 0\n")
            }
            assertEquals(emptyList<Int>(), RootFreezer.discoverPids(shell, dir.invariantSeparatorsPath))
            group(4100, 1)
            group(4120, 0)
            group(4180, 1)
            assertEquals(listOf(4100, 4180), RootFreezer.discoverPids(shell, dir.invariantSeparatorsPath))
            dir.resolve("pid_4100/cgroup.events").delete()
            assertNull(RootFreezer.discoverPids(shell, dir.invariantSeparatorsPath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rootFreezerParsesAndKeepsCommandsShort() {
        assertEquals(mapOf(4100 to true, 4180 to false), RootFreezer.parseFrozen("4100 1 4180 0 "))
        assertEquals(emptyMap<Int, Boolean>(), RootFreezer.parseFrozen(""))
        assertNull(RootFreezer.parseFrozen("4100"))
        assertNull(RootFreezer.parseFrozen("4100 x"))
        val most = List(RootFreezer.CHUNK) { 999_990 + it }
        assertTrue(RootFreezer.writeCommand(1_099_999, most, true).length < 256)
        assertTrue(RootFreezer.frozenCommand(1_099_999, most).length < 256)
        assertEquals(
            "cd /sys/fs/cgroup/uid_10234 2>/dev/null && for p in 4100 4180; do [ -e pid_\$p ] && echo 1 > pid_\$p/cgroup.freeze; done; echo ok",
            RootFreezer.writeCommand(UID, listOf(4100, 4180), true),
        )
    }
}
