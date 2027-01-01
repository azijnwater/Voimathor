package fi.voima.thor.panel.model

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ButtonPress.CLICK
import fi.voima.thor.core.ButtonPress.HOLD
import fi.voima.thor.core.ButtonPress.TWICE
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.dual.ShortcutsStatus
import fi.voima.thor.dual.gateRules
import fi.voima.thor.power.device.InputRecord
import fi.voima.thor.power.helper.ComboHolds
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ControllerShortcut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ButtonGateTest {
    private var ms = 10_000L
    private val log = mutableListOf<String>()
    private var due = mutableListOf<Pair<Long, Runnable>>()
    private val gate = ButtonGate(now = { ms }, later = { after, r -> due += ms + after to r }, cancel = { r -> due.removeAll { it.second === r } }).apply {
        report = { code, down -> log += "heard $code ${if (down) "down" else "up"}" }
        pass = { code, down, _ -> log += "game $code ${if (down) "down" else "up"}" }
        goHome = { log += "home" }
        askAgain = { log += "again" }
    }
    private val asked get() = log.count { it == "again" }
    private val game get() = log.filter { it.startsWith("game") }
    private val homes get() = log.count { it == "home" }

    private fun rules(vararg shortcuts: Pair<Set<Int>, ButtonPress>, guard: Boolean = false, picked: Boolean = false) {
        gate.rules = GateRules(shortcuts.map { (codes, press) -> GateShortcut(codes, press, if (press == HOLD) 600 else 300) }, guard, homePicked = picked)
    }

    private fun pass(by: Long) {
        ms += by
        val ready = due.filter { it.first <= ms }
        due.removeAll(ready)
        ready.forEach { it.second.run() }
    }

    /** What the system was kept from: the press and the release. */
    private fun press(code: Int, length: Long = 80, closesPanel: Boolean = false): Pair<Boolean, Boolean> {
        val down = gate.down(code, closesPanel)
        pass(length)
        return down to gate.up(code)
    }

    private val home = ButtonGate.HOME
    private val kept = true to true
    private val let = false to false

    @Test fun withoutAShortcutEverythingGoesThrough() {
        assertEquals(let, press(home))
        assertEquals(let, press(home, 2_000))
        assertEquals(let, press(304))
        assertEquals(emptyList<String>(), log)
        assertEquals("only Home is asked for", setOf(home), gate.rules.heard)
    }

    @Test fun aPressThatClosesThePanelDoesNothingElse() {
        assertEquals(kept, press(home, closesPanel = true))
        assertEquals(0, homes)
        assertEquals(let, press(home))
    }

    @Test fun aClickTakesTheButtonOver() {
        rules(setOf(317) to CLICK, setOf(home) to CLICK)
        assertEquals(kept, press(317))
        assertEquals(kept, press(home))
        pass(5_000)
        assertEquals(listOf("heard 317 down", "heard 317 up", "heard 102 down", "heard 102 up"), log)
    }

    /** The shortcuts that ran or began, but for those of typing buttons only, the presses of Home, and a press that was left down or halved. */
    private data class Ran(val held: List<Int>, val began: List<Int>, val homes: Int, val wrong: String?)

    /**
     * Each of [buttons] goes down, or up when it is down, with the helper's own timing. L1 and A type until step [end]. Of
     * [unheard] only the helper hears.
     */
    private fun play(shortcuts: List<Pair<Set<Int>, ButtonPress>>, buttons: List<Int>, end: Int, unheard: Set<Int> = emptySet()): Ran {
        val typing = setOf(304, 310)
        val combos = shortcuts.mapIndexed { i, (codes, press) -> HoldCombo(i, codes, if (press == HOLD) 600 else 300, press) }
        val holds = ComboHolds { ms }.apply { watch(combos) }
        val held = mutableListOf<Int>()
        val began = mutableListOf<Int>()
        val told = mutableSetOf<Int>()
        val inGame = mutableSetOf<Int>()
        var wrong: String? = null
        fun got(pushes: List<HelperPush>) = pushes.forEach { p ->
            if (p is HelperPush.Began) {
                began += p.id
                gate.began(combos[p.id].codes)
            } else if (p is HelperPush.Held && !typing.containsAll(combos[p.id].codes)) {
                held += p.id
                gate.claim(combos[p.id].codes)
            }
        }
        log.clear()
        rules(*shortcuts.toTypedArray())
        gate.pass = { code, down, _ -> if (down) inGame += code else inGame -= code }
        gate.report = { code, down ->
            if (!(if (down) told.add(code) else told.remove(code))) wrong = "$code told twice"
            got(holds.onRecord(InputRecord.key(code, down), ms))
        }
        val down = mutableMapOf<Int, Boolean>()
        fun toggle(code: Int, step: Int) {
            if (code in unheard) {
                val goesDown = down.remove(code) == null
                if (goesDown) down[code] = false
                got(holds.onRecord(InputRecord.key(code, goesDown), ms))
            } else if (code in down) {
                if (gate.up(code) != down.remove(code)) wrong = "half a press of $code"
            } else {
                down[code] = gate.down(code, types = code in typing && step < end)
            }
            pass(250)
            got(listOfNotNull(holds.tick()))
        }
        buttons.forEachIndexed { step, code -> toggle(code, step) }
        down.keys.toList().forEachIndexed { i, code -> toggle(code, buttons.size + i) }
        pass(5_000)
        got(listOfNotNull(holds.tick()))
        if (told.isNotEmpty()) wrong = "$told stays down for the helper"
        if (inGame.isNotEmpty()) wrong = "$inGame stays down in the game"
        return Ran(held, began, homes, wrong)
    }

    @Test fun typingChangesNothingForShortcutsWithAnotherButtonInAnyOrder() {
        val length = 6
        for ((buttons, shortcuts) in listOf(
            listOf(310, 311, 304, 314) to listOf(setOf(310, 311) to CLICK, setOf(314, 304) to CLICK, setOf(304, 311) to HOLD),
            listOf(home, 304, 310, 311) to listOf(setOf(home, 304) to CLICK, setOf(310, 311) to CLICK),
        )) repeat(1 shl 2 * length) { nr ->
            val order = List(length) { buttons[nr shr 2 * it and 3] }
            val plain = play(shortcuts, order, 0)
            for (end in 1..length + 4) assertEquals("$order, typing ends before step $end", plain, play(shortcuts, order, end))
        }
    }

    @Test fun whatTypesIsHeardAtOnceForAShortcutWithAButtonTheGateNeverHears() {
        for (other in listOf(313, CaptureShortcuts.KEY_AYN)) for (order in listOf(listOf(other, 304), listOf(304, other))) {
            val shortcut = listOf(setOf(other, 304) to CLICK)
            val typed = play(shortcut, order, 10, setOf(other))
            assertEquals("$order", listOf(0), typed.held)
            assertEquals("$order: a press of the AYN button is no plain one", play(shortcut, order, 0, setOf(other)), typed)
        }
    }

    @Test fun whatTypesStillTypesWithSuchAShortcut() {
        rules(setOf(313, 304) to CLICK, setOf(304) to CLICK, setOf(312, 310) to CLICK)
        assertFalse(gate.down(304, types = true))
        assertFalse(gate.up(304))
        assertFalse(gate.down(310, types = true))
        assertFalse(gate.up(310))
        assertEquals("L2 types too", listOf("heard 304 down", "heard 304 up"), log)
    }

    @Test fun whatTypesIsHeardOnlyWithAButtonThatDoesNot() {
        rules(setOf(315) to CLICK, setOf(310, 311) to CLICK, setOf(304) to TWICE)
        assertFalse(gate.down(315, types = true))
        assertFalse(gate.up(315))
        assertFalse(gate.down(310, types = true))
        assertFalse(gate.down(304, types = true))
        assertFalse(gate.up(304))
        assertEquals(emptyList<String>(), log)
        assertFalse(gate.down(311))
        assertFalse(gate.up(311))
        assertFalse(gate.up(310))
        assertEquals(listOf("heard 310 down", "heard 311 down", "heard 311 up", "heard 310 up"), log)
        assertEquals("the one that typed is no first press", let, press(304))
    }

    @Test fun homeWithAButtonThatTypesIsNoPlainHome() {
        rules(setOf(home, 304) to CLICK)
        assertTrue(gate.down(home))
        assertTrue("it completes the shortcut", gate.down(304, types = true))
        assertTrue(gate.up(304))
        assertTrue(gate.up(home))
        pass(5_000)
        assertEquals(0, homes)
        assertEquals(listOf("heard 102 down", "heard 304 down", "heard 304 up", "heard 102 up"), log)

        log.clear()
        assertFalse(gate.down(304, types = true))
        assertTrue(gate.down(home))
        assertEquals("the letter went first", listOf("heard 304 down", "heard 102 down"), log)
        gate.reset()
        assertEquals(listOf("heard 304 up", "heard 102 up"), log.drop(2))
    }

    @Test fun aShortPressOfAButtonToHoldReachesTheGameAndAHoldDoesNot() {
        rules(setOf(314) to HOLD)
        assertEquals(kept, press(314))
        assertEquals(listOf("game 314 down"), game)
        pass(ButtonGate.PASSED_TAP_MS)
        assertEquals(listOf("game 314 down", "game 314 up"), game)
        log.clear()
        assertEquals(kept, press(314, 700))
        pass(5_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aButtonToHoldStillWorksWithOthersInTheGame() {
        rules(setOf(314) to HOLD)
        assertTrue(gate.down(314))
        assertFalse(gate.down(304))
        assertEquals("the game has Select before A", listOf("game 314 down"), game)
        assertFalse(gate.up(304))
        assertTrue(gate.up(314))
        assertEquals(listOf("game 314 down", "game 314 up"), game)
    }

    @Test fun twoPressesReachTheGameOnce() {
        rules(setOf(317) to TWICE)
        assertEquals(let, press(317))
        pass(100)
        assertEquals(kept, press(317))
        pass(100)
        assertEquals("a third one starts over", let, press(317))
        pass(400)
        assertEquals("too late", let, press(317))
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aCombinationThatStartsWithSelectOrStartStaysOutOfTheGame() {
        rules(setOf(314, 315) to HOLD)
        assertTrue(gate.down(314))
        pass(100)
        assertTrue(gate.down(315))
        pass(900)
        assertTrue(gate.up(315))
        assertTrue(gate.up(314))
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun selectAloneStillWorksWhenItCanBeginACombination() {
        rules(setOf(314, 315) to HOLD)
        press(314)
        pass(100)
        assertEquals(listOf("game 314 down", "game 314 up"), game)
        log.clear()
        gate.down(314)
        pass(ButtonGate.GIVE_BACK_MS)
        assertEquals("held on", listOf("game 314 down"), game)
        gate.up(314)
        assertEquals(listOf("game 314 down", "game 314 up"), game)
    }

    @Test fun startAloneWorksWithStartPlusUpComboAndPassesStraightThroughWithoutVirtualPad() {
        for (pressKind in listOf(HOLD, CLICK)) {
            log.clear()
            gate.canReturnPad = true
            rules(setOf(315, 544) to pressKind)
            assertEquals(kept, press(315))
            pass(ButtonGate.PASSED_TAP_MS)
            assertEquals(listOf("game 315 down", "game 315 up"), game)

            // When the Thor's virtual gamepad is unavailable, Start is not held back at all so it can never be swallowed.
            log.clear()
            gate.canReturnPad = false
            assertEquals(let, press(315))
            assertEquals(emptyList<String>(), game)
        }
        gate.canReturnPad = true
    }

    @Test fun theButtonsOfAGameNeverWait() {
        rules(setOf(310, 311) to HOLD)
        assertFalse(gate.down(310))
        assertFalse(gate.down(311))
        assertFalse(gate.up(310))
        assertFalse(gate.up(311))
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aHomePressNoShortcutUsedGoesHomeOnTheRelease() {
        rules(setOf(home) to HOLD)
        assertEquals(kept, press(home))
        assertEquals(1, homes)
        press(home, 700)
        assertEquals("the hold was the shortcut's", 1, homes)
    }

    /** The helper switched AYN's lock off for the shortcut, so nobody else asks for the second press. */
    @Test fun withHomeLockOnAnUnusedPressGoesHomeOnlyTheSecondTime() {
        for (buttons in listOf(setOf(home), setOf(home, 194), setOf(home, 304))) {
            log.clear()
            rules(buttons to HOLD, guard = true)
            assertEquals(kept, press(home))
            pass(1_000)
            assertEquals("one press with $buttons", 0, homes)
            assertEquals(kept, press(home))
            assertEquals("two presses with $buttons", 1, homes)
            press(home)
            assertEquals("a third one starts over", 1, homes)
            pass(10_000)
            press(home)
            assertEquals("too late", 1, homes)
            press(home)
            assertEquals("the late one was a first one", 2, homes)
            pass(10_000)
        }
    }

    @Test fun withHomeLockOnAPressSomethingElseUsedIsNotOneOfTheTwo() {
        rules(setOf(home) to HOLD, setOf(home, 194) to HOLD, guard = true)
        press(home)
        press(home, 700)
        press(home)
        assertEquals("a hold came between", 0, homes)
        press(home, closesPanel = true)
        press(home)
        assertEquals("the panel closed between", 0, homes)
        gate.down(home)
        gate.claim(setOf(home, 194))
        gate.up(home)
        press(home)
        assertEquals("a combination came between", 0, homes)
        press(home)
        assertEquals(1, homes)
    }

    @Test fun theFirstPressAsksForTheSecondWhileThatStillCounts() {
        rules(setOf(home) to HOLD, guard = true)
        press(home)
        assertEquals(1, asked)
        pass(ButtonGate.HOME_AGAIN_MS)
        press(home)
        assertEquals("the second goes home and asks nothing", 1 to 1, asked to homes)
        press(home)
        pass(ButtonGate.HOME_AGAIN_MS + 1)
        press(home)
        assertEquals("too late, so it asks again", 3 to 1, asked to homes)
    }

    @Test fun nothingAsksForASecondPressThatWouldNotGoHome() {
        rules(setOf(home) to HOLD, guard = true)
        press(home, 700)
        press(home, closesPanel = true)
        rules(setOf(home) to HOLD)
        press(home)
        for (kind in listOf(CLICK, TWICE)) for (guard in listOf(false, true)) {
            rules(setOf(home) to kind, guard = guard)
            press(home)
            pass(5_000)
        }
        rules(guard = true)
        press(home)
        assertEquals(0, asked)
    }

    @Test fun whenTheHelperStopsAKeptPressStillGoesHome() {
        rules(setOf(home) to HOLD, guard = true)
        gate.down(home)
        gate.rules = GateRules()
        assertTrue(gate.up(home))
        assertEquals(1, homes)
        assertEquals("from now on the Thor gets it", let, press(home))
    }

    @Test fun homeInACombinationWithTheAynButtonDoesNotGoHome() {
        rules(setOf(home, 194) to HOLD)
        gate.down(home)
        gate.claim(setOf(home, 194))
        gate.up(home)
        pass(5_000)
        assertEquals(0, homes)
    }

    @Test fun withHomeTwiceASinglePressGoesHomeALittleLater() {
        rules(setOf(home) to TWICE)
        press(home)
        assertEquals(0, homes)
        pass(300)
        assertEquals(1, homes)
    }

    @Test fun homeTwiceNeverGoesHome() {
        for (guard in listOf(false, true)) {
            rules(setOf(home) to TWICE, guard = guard)
            press(home)
            pass(100)
            assertEquals(kept, press(home))
            pass(5_000)
            assertEquals(0, homes)
        }
    }

    /** The Thor goes home on two presses a second apart. A shortcut on two presses replaces that, also when they are slow. */
    @Test fun whereTheThorWantsTwoPressesSlowOnesDoNotGoHomeEither() {
        rules(setOf(home) to TWICE, guard = true)
        press(home)
        pass(800)
        assertEquals(kept, press(home))
        pass(5_000)
        assertEquals(0, homes)
    }

    @Test fun withAHomeAppPickedThePressItselfGoesHome() {
        rules(picked = true)
        assertTrue(gate.down(home))
        assertEquals("nothing waits for the release", 1, homes)
        pass(2_000)
        assertTrue(gate.up(home))
        assertEquals(1, homes)
        assertEquals("other buttons are the game's", let, press(304))
    }

    @Test fun whereTheThorWantsTwoPressesTheSecondOpensTheHomeApp() {
        rules(guard = true, picked = true)
        assertEquals("the Thor says to press again", let, press(home))
        assertEquals(0, homes)
        pass(900)
        assertEquals(kept, press(home))
        assertEquals(1, homes)
        pass(300)
        assertEquals("the Thor would go to its own home on this one", kept, press(home))
        pass(ButtonGate.HOME_AGAIN_MS)
        assertEquals("too late", let, press(home))
        assertEquals(2, homes)
    }

    @Test fun aPressThatClosesThePanelIsNotOneOfTheTwo() {
        rules(guard = true, picked = true)
        assertEquals(kept, press(home, closesPanel = true))
        assertEquals(let, press(home))
        assertEquals(0, homes)
    }

    @Test fun aHoldOnHomeWithHomeLockStillNeedsTwoPressesForTheHomeApp() {
        rules(setOf(home) to HOLD, guard = true, picked = true)
        assertEquals(kept, press(home))
        assertEquals(1 to 0, asked to homes)
        pass(500)
        assertEquals(kept, press(home))
        assertEquals(1 to 1, asked to homes)
    }

    @Test fun aShortcutOnHomeGoesBeforeTheHomeApp() {
        rules(setOf(home) to CLICK, picked = true)
        press(home)
        rules(setOf(home) to HOLD, picked = true)
        press(home, 700)
        rules(setOf(home) to TWICE, picked = true)
        press(home)
        pass(100)
        press(home)
        pass(5_000)
        assertEquals(0, homes)

        rules(setOf(home) to HOLD, picked = true)
        press(home)
        assertEquals("a short press is left for the Home app", 1, homes)
    }

    @Test fun whenTheHelperStopsHomeIsTheThorsAgain() {
        rules(picked = true)
        press(home)
        gate.rules = GateRules()
        assertEquals(let, press(home))
        assertEquals(1, homes)
    }

    @Test fun theReleaseGetsTheAnswerOfItsPress() {
        rules(setOf(home) to CLICK)
        assertTrue(gate.down(home))
        rules()
        assertTrue(gate.up(home))
        assertFalse(gate.down(home))
        rules(setOf(home) to CLICK)
        assertFalse(gate.up(home))
    }

    /** Rules as the app makes them from what the player picked. */
    private fun picks(vararg picks: Triple<Int, ButtonPress, ShortcutAction>, guard: Boolean = false, picked: Boolean = false, status: ShortcutsStatus = ShortcutsStatus.Ready) {
        log.clear()
        due.clear()
        gate.reset()
        val list = picks.mapIndexed { i, (code, press, action) -> ControllerShortcut(i + 1, ShortcutPick(action), setOf(code), press) }
        gate.rules = gateRules(status, list, guard, recording = false, homePicked = picked)
    }

    private val leave = ShortcutAction.LEAVE
    private val shot = ShortcutAction.SCREENSHOT
    private val tap = listOf("game 102 down", "game 102 up")

    @Test fun aHomeThatIsLeftIsNotEvenAskedFor() {
        for (picked in listOf(false, true)) for (status in listOf(ShortcutsStatus.Idle, ShortcutsStatus.Ready)) {
            picks(Triple(home, CLICK, leave), Triple(home, HOLD, leave), Triple(home, TWICE, leave), picked = picked, status = status)
            assertEquals(emptySet<Int>(), gate.rules.heard)
            assertEquals(let, press(home))
            assertEquals(let, press(home, 900))
            assertEquals(emptyList<String>(), log)
        }
        picks(Triple(home, CLICK, leave), Triple(314, HOLD, shot))
        assertFalse("nor next to another shortcut", home in gate.rules.heard)
        assertTrue(314 in gate.rules.heard)
    }

    @Test fun aHomeWhosePressIsLeftKeepsItsHold() {
        for (guard in listOf(false, true)) for (picked in listOf(false, true)) {
            picks(Triple(home, CLICK, leave), Triple(home, HOLD, shot), guard = guard, picked = picked)
            assertEquals(kept, press(home))
            pass(ButtonGate.PASSED_TAP_MS)
            assertEquals("given on as the gamepad's own press", tap, game)
            press(home, 700)
            pass(5_000)
            assertEquals("the hold was the shortcut's", tap, game)
            assertEquals("Voimathor never goes home itself", 0 to 0, homes to asked)
        }
    }

    @Test fun aHomeWhosePressIsLeftWaitsOnlyForItsSecond() {
        for (guard in listOf(false, true)) {
            picks(Triple(home, CLICK, leave), Triple(home, TWICE, shot), guard = guard)
            press(home)
            assertEquals(emptyList<String>(), game)
            pass(300)
            pass(ButtonGate.PASSED_TAP_MS)
            assertEquals(tap, game)
            press(home)
            pass(100)
            press(home)
            pass(5_000)
            assertEquals("two are the shortcut's", tap, game)
            assertEquals(0, homes)
        }
    }

    @Test fun aHoldThatIsLeftGoesDownOnceItIsOneAndStaysDown() {
        for (code in listOf(home, 304)) {
            picks(Triple(code, CLICK, shot), Triple(code, HOLD, leave))
            press(code)
            pass(5_000)
            assertEquals("a press is the shortcut's", emptyList<String>(), game)
            assertTrue(gate.down(code))
            pass(599)
            assertEquals(emptyList<String>(), game)
            pass(1)
            assertEquals(listOf("game $code down"), game)
            pass(2_000)
            assertTrue(gate.up(code))
            pass(5_000)
            assertEquals(listOf("game $code down", "game $code up"), game)
            assertEquals(0, homes)
        }
    }

    @Test fun twoPressesThatAreLeftBothArrive() {
        for (code in listOf(home, 304)) {
            picks(Triple(code, CLICK, shot), Triple(code, TWICE, leave))
            press(code)
            pass(5_000)
            assertEquals("one is the shortcut's", emptyList<String>(), game)
            press(code)
            pass(100)
            assertEquals(kept, press(code))
            repeat(4) { pass(ButtonGate.PASSED_TAP_MS) }
            assertEquals(listOf("down", "up", "down", "up").map { "game $code $it" }, game)
            assertEquals(0, homes)
        }
    }

    /** AYN's Home Lock stays on then, so it has to see the first press. */
    @Test fun withAHoldThatIsLeftTheThorAsksForTheSecondPressItself() {
        picks(Triple(home, HOLD, leave), Triple(home, TWICE, ShortcutAction.NOTHING), guard = true)
        assertEquals("two presses do nothing", 0, homes)
        picks(Triple(home, HOLD, leave), guard = true)
        press(home)
        pass(ButtonGate.PASSED_TAP_MS)
        assertEquals(tap to 0, game to homes)
        press(home)
        assertEquals(1 to 0, homes to asked)
    }

    @Test fun aCombinationTakesAButtonWhoseHoldIsLeft() {
        val list = listOf(
            ControllerShortcut(1, ShortcutPick(shot), setOf(314), CLICK), ControllerShortcut(2, ShortcutPick(leave), setOf(314), HOLD),
            ControllerShortcut(3, ShortcutPick(shot), setOf(314, 315), HOLD),
        )
        gate.rules = gateRules(ShortcutsStatus.Ready, list, homeNeedsTwo = false, recording = false, homePicked = false)
        assertTrue(gate.down(314))
        assertTrue(gate.down(315))
        pass(900)
        assertTrue(gate.up(315))
        assertTrue(gate.up(314))
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun whileRecordingNothingElseHappens() {
        gate.rules = GateRules(recording = true)
        assertEquals(ButtonGate.NAMES.values.toSet() - back, gate.rules.heard)
        assertEquals(kept, press(305))
        assertEquals(kept, press(home))
        pass(5_000)
        assertEquals(listOf("heard 305 down", "heard 305 up", "heard 102 down", "heard 102 up"), log)
    }

    @Test fun nothingStaysDownWhenTheServiceGoesAway() {
        rules(setOf(314) to HOLD)
        gate.down(314)
        gate.down(304)
        gate.reset()
        assertEquals(listOf("game 314 down", "game 314 up"), game)
        assertFalse(gate.up(314))
    }

    private val back = ButtonGate.BACK
    private val up = 544
    private val left = 546
    private val l1 = 310

    /** Back + Up is a press, Back + Left a hold. */
    private fun backRules(vararg more: Pair<Set<Int>, ButtonPress>, returns: Boolean = true) {
        rules(setOf(back, up) to CLICK, setOf(back, left) to HOLD, *more)
        gate.canReturnBack = returns
    }

    @Test fun backIsAskedForOnlyWhenAShortcutUsesIt() {
        rules(setOf(314, 315) to HOLD)
        assertEquals(ButtonGate.NAMES.values.toSet() - back, gate.rules.heard)
        gate.rules = GateRules(recording = true)
        assertFalse(back in gate.rules.heard)
        backRules()
        assertEquals(ButtonGate.NAMES.values.toSet(), gate.rules.heard)
    }

    @Test fun withoutAShortcutOnItBackGoesStraightThrough() {
        rules(setOf(314, 315) to HOLD)
        gate.canReturnBack = true
        assertEquals(let, press(back))
        assertEquals(emptyList<String>(), log)
    }

    @Test fun aShortPressOfBackArrivesOnTheRelease() {
        backRules()
        assertTrue(gate.down(back))
        pass(400)
        assertEquals("later than Select, so there is time for the d-pad", emptyList<String>(), game)
        assertTrue(gate.up(back))
        pass(ButtonGate.PASSED_TAP_MS)
        assertEquals(listOf("game 158 down", "game 158 up"), game)
    }

    @Test fun aLongPressOfBackIsHeldForTheAppAndTheServiceLetsGoOfItToo() {
        backRules()
        gate.down(back)
        pass(ButtonGate.GIVE_BACK_LATE_MS)
        assertEquals(listOf("game 158 down"), game)
        pass(1_000)
        assertFalse("without the helper only the service can let go", gate.up(back))
        assertEquals(listOf("game 158 down", "game 158 up"), game)
    }

    @Test fun backWithTheDpadStaysOutOfTheGameInEitherOrder() {
        backRules()
        for (direction in listOf(up, left)) {
            assertTrue(gate.down(back))
            pass(300)
            assertTrue(gate.down(direction))
            pass(900)
            assertTrue(gate.up(direction))
            assertTrue(gate.up(back))
            pass(1_000)
        }
        assertFalse(gate.down(up))
        assertTrue(gate.down(back))
        gate.up(back)
        gate.up(up)
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun backAfterL1IsKept() {
        backRules(setOf(l1, back) to CLICK)
        assertFalse("games hold L1 all the time", gate.down(l1))
        assertTrue(gate.down(back))
        pass(2_000)
        assertTrue(gate.up(back))
        assertFalse(gate.up(l1))
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aShortPressOfBackWithL1HeldIsTheAppsWhenTheShortcutIsAHold() {
        backRules(setOf(l1, back) to HOLD)
        gate.down(l1)
        assertEquals(kept, press(back))
        pass(100)
        assertEquals(listOf("game 158 down", "game 158 up"), game)
        log.clear()
        assertEquals("the hold is the shortcut's", kept, press(back, 700))
        gate.down(back)
        pass(200)
        assertEquals(emptyList<String>(), game)
        gate.up(l1)
        pass(1_000)
        assertEquals("L1 was let go too early, so no shortcut ran", listOf("game 158 down"), game)
        gate.up(back)
        assertEquals(listOf("game 158 down", "game 158 up"), game)
    }

    @Test fun selectThenBackHeldStaysOutOfTheGame() {
        rules(setOf(314, back) to HOLD)
        gate.canReturnBack = true
        assertTrue(gate.down(314))
        pass(100)
        assertTrue(gate.down(back))
        pass(900)
        assertTrue(gate.up(back))
        assertTrue(gate.up(314))
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun buttonsNoShortcutUsesDoNotCountNextToBack() {
        backRules()
        assertFalse(gate.down(304))
        assertTrue(gate.down(back))
        assertFalse(gate.down(305))
        assertTrue(gate.down(up))
        listOf(up, 305, back, 304).forEach(gate::up)
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun anotherShortcutsButtonGivesBackToTheAppFirst() {
        backRules(setOf(317) to TWICE)
        gate.down(back)
        assertFalse(gate.down(317))
        assertEquals(listOf("game 158 down"), game)
    }

    @Test fun backThatCannotBeGivenBackIsNeverKept() {
        backRules(setOf(back) to HOLD, setOf(l1, back) to CLICK, returns = false)
        assertEquals(let, press(back))
        assertEquals(let, press(back, 2_000))
        gate.down(l1)
        assertEquals(let, press(back))
        gate.up(l1)
        gate.down(back)
        assertFalse(gate.down(up))
        gate.up(up)
        assertFalse(gate.up(back))
        assertEquals(emptyList<String>(), game)
    }

    @Test fun backTwiceWaitsBeforeGoingBackAndDoublePressNeverGoesBack() {
        // Alone and next to combinations: a single tap waits 300 ms, a double tap never sends Back to the app.
        for (withCombo in listOf(false, true)) {
            log.clear()
            if (withCombo) backRules(setOf(back) to TWICE) else {
                rules(setOf(back) to TWICE)
                gate.canReturnBack = true
            }
            assertEquals(kept, press(back))
            pass(100)
            assertEquals("first press waits for a second", emptyList<String>(), game)
            assertEquals(kept, press(back))
            pass(1_000)
            assertEquals("double press never goes back", emptyList<String>(), game)

            // A single tap goes back after the double-press window.
            assertEquals(kept, press(back))
            pass(299)
            assertEquals(emptyList<String>(), game)
            pass(1)
            assertEquals(listOf("game 158 down"), game)
            pass(50)
            assertEquals(listOf("game 158 down", "game 158 up"), game)
        }
    }

    @Test fun aHoldWithATriggerLeavesAShortPressOfBackToTheApp() {
        rules(setOf(312, back) to HOLD)
        gate.canReturnBack = true
        gate.down(back)
        gate.began(setOf(312, back))
        pass(200)
        gate.up(back)
        pass(100)
        assertEquals(listOf("game 158 down", "game 158 up"), game)
        log.clear()
        gate.down(back)
        gate.began(setOf(312, back))
        pass(700)
        gate.up(back)
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun backIsNotLostWhenShortcutsTheServiceOrTheHelperGo() {
        backRules()
        gate.down(back)
        gate.rules = GateRules()
        gate.canReturnBack = false
        assertTrue(gate.up(back))
        pass(100)
        assertEquals("the helper went", listOf("game 158 down", "game 158 up"), game)
        for (end in listOf<() -> Unit>({ gate.reset() }, { gate.listening(setOf(home)) })) {
            log.clear()
            backRules()
            gate.down(back)
            end()
            pass(100)
            assertEquals(listOf("game 158 down", "game 158 up"), game)
            assertFalse(gate.up(back))
            log.clear()
            gate.down(back)
            pass(ButtonGate.GIVE_BACK_LATE_MS)
            end()
            assertEquals("held for the app", listOf("game 158 down", "game 158 up"), game)
        }
    }

    /** Asked about fewer buttons, the service doesn't tell of their release, and they would count as held forever. */
    @Test fun aButtonThatIsNoLongerAskedAboutIsForgotten() {
        gate.rules = GateRules(recording = true)
        gate.down(304)
        gate.listening(setOf(home))
        rules(setOf(314, 315) to HOLD)
        gate.down(314)
        gate.down(315)
        pass(900)
        assertEquals(emptyList<String>(), game)
    }

    /** The starter is with the game by then, but the shortcut still runs on this press. */
    @Test fun aButtonThatCompletesAShortcutIsKeptAfterItsStarterWasGivenBack() {
        for (starter in listOf(back, 314, 315, home)) for (second in listOf(up, 304)) for (kind in listOf(CLICK, HOLD)) {
            log.clear()
            rules(setOf(starter, second) to kind)
            gate.canReturnBack = true
            val what = "$starter + $second, $kind"
            assertTrue(what, gate.down(starter))
            pass(900)
            assertTrue(what, gate.down(second))
            pass(700)
            assertTrue("$what: the release too", gate.up(second))
            gate.up(starter)
            pass(1_000)
            val given = if (starter == home) emptyList() else listOf("game $starter down", "game $starter up")
            assertEquals(what, given, game)
        }
    }

    @Test fun theReleaseOfAKeptButtonIsKeptWhenItsStarterGoesFirst() {
        backRules()
        gate.down(back)
        gate.down(up)
        assertTrue(gate.up(back))
        assertTrue(gate.up(up))
        assertEquals("on its own it is the game's again", let, press(up))
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aThumbThatRollsToASecondDirectionKeepsThatFromTheGameToo() {
        backRules()
        gate.down(back)
        gate.down(up)
        assertEquals("no shortcut has this one", kept, press(547))
        assertEquals(kept, press(left))
        gate.up(up)
        gate.up(back)
        assertEquals(let, press(547))
        pass(1_000)
        assertEquals(emptyList<String>(), game)
    }

    @Test fun aButtonThatIsNoPartOfTheShortcutStillReachesTheGame() {
        backRules()
        gate.down(back)
        gate.down(up)
        assertEquals(let, press(304))
        rules(setOf(314, up) to CLICK)
        gate.reset()
        gate.down(314)
        pass(900)
        assertEquals(let, press(left))
    }

    /** It was down before anything said that a shortcut would follow, and the game gets both its press and its release. */
    @Test fun aDirectionPressedBeforeBackIsAlreadyWithTheGame() {
        backRules()
        assertFalse(gate.down(up))
        pass(10)
        assertTrue(gate.down(back))
        assertFalse(gate.up(up))
        assertTrue(gate.up(back))
    }

    @Test fun theOrderOfAShortcutWithBackIsTold() {
        val told = mutableListOf<String>()
        gate.trace = { told += it }
        backRules()
        gate.down(back)
        gate.down(up)
        gate.up(up)
        gate.up(back)
        gate.down(up)
        pass(20)
        gate.down(back)
        assertEquals(listOf("second button after Back, kept", "Back came last, 20 ms after the other button"), told)
    }
}
