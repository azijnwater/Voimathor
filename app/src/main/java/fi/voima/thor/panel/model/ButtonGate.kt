package fi.voima.thor.panel.model

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.games.Banner

/**
 * One shortcut as the gate sees it: the buttons, how they are pressed, and [ms], a hold's length or two presses' gap.
 * [left]: this way to press it is for other apps.
 */
data class GateShortcut(val codes: Set<Int>, val press: ButtonPress, val ms: Long, val left: Boolean = false)

/**
 * What the gate goes by. With [homeNeedsTwo] the Thor itself goes home only on two presses, so one press that no shortcut
 * uses would do nothing anyway. With [homePicked] the player picked a Home app for a screen, so the app answers Home.
 * With [homeLeft] a press of Home is for other apps, and closes no panel either.
 */
data class GateRules(
    val shortcuts: List<GateShortcut> = emptyList(),
    val homeNeedsTwo: Boolean = false,
    val recording: Boolean = false,
    val homePicked: Boolean = false,
    val homeLeft: Boolean = false,
) {
    internal val homeInShortcut = shortcuts.any { ButtonGate.HOME in it.codes }
    /** The Thor's own Home Lock is on, and asks for the second press itself. */
    internal val thorAsksAgain = homeNeedsTwo && shortcuts.any { it.left && ButtonGate.HOME in it.codes }
    internal val combinations = shortcuts.map { it.codes }.filter { it.size > 1 }

    /** How long the buttons [codes] together are held for a shortcut, or null when a press of them is one too or nothing is. */
    internal fun onlyHeld(codes: Set<Int>): Long? =
        shortcuts.filter { it.codes == codes }.let { s -> if (s.any { it.press != ButtonPress.HOLD }) null else s.firstOrNull()?.ms }

    internal fun alone(code: Int, press: ButtonPress) = shortcuts.firstOrNull { it.press == press && it.codes.size == 1 && code in it.codes }

    /**
     * The buttons to hear of: every one when it matters what else is pressed, else only Home, which also closes the panel. Back
     * only when a shortcut uses it, so it is otherwise as it was, and the same for a Home that is left to other apps.
     */
    val heard: Set<Int>
        get() {
            val used = shortcuts.flatMap { it.codes }.filter { it in ButtonGate.NAMES.values }
            val all = if (recording || used.any { it != ButtonGate.HOME }) ButtonGate.NAMES.values.toSet() else setOf(ButtonGate.HOME)
            val untouched = setOfNotNull(ButtonGate.BACK, ButtonGate.HOME.takeIf { homeLeft && !recording }) - used.toSet()
            return all - untouched
        }
}

/**
 * Decides which presses the Thor and the game get. AYN's mapping service asks about every press and release of the buttons
 * it is asked for ([NAMES]) before it writes them to the gamepad, so a press kept here reaches nothing else.
 *
 * - A button with a click of its own never reaches the game.
 * - One to hold is kept until it is let go: a short press is then given to the game after all.
 * - One to press twice reaches the game the first time, so it has no delay there. Home and Back wait for the second press.
 * - Select, Start, Home and Back can begin a combination: they are kept until it is clear that they don't. The other buttons
 *   of a combination are held in games all the time, so they always go through at once.
 * - The button that completes a combination after one of those is kept, press and release, also when the first was given to the
 *   game by then. With Back and a d-pad direction down, a second direction is kept too. A button that came before them is
 *   already with the game.
 * - Back is also kept when it completes a combination, because the app would act on it. Where that is only a hold, a shorter
 *   press goes to the app after all. Buttons that no shortcut uses don't count next to Back, for the helper neither.
 *   Without [canReturnBack] Back always goes through.
 * - A hold or two presses that are left to other apps, on a button whose single press isn't: the hold goes down once it lasted
 *   long enough, and the two presses follow each other after the second one.
 * - With a Home app picked and no shortcut on Home, the press itself goes home. Where the Thor wants two presses it gets the
 *   first one, and says so, and the second goes home.
 *
 * The press and the release get the same answer: with only the release kept, the button would stay down for everything that
 * reads the gamepad. Every press of a heard button also goes to [report], which times the shortcuts. One that types goes there only
 * once a button that doesn't is down with it: on its own it is no shortcut, also not a moment later when the keyboard is gone. With a
 * shortcut that has one of [UNHEARD] it goes there at once, and the app drops what the helper then makes of that press alone.
 */
class ButtonGate(private val now: () -> Long, private val later: (Long, Runnable) -> Unit, private val cancel: (Runnable) -> Unit) {
    private class Down(val code: Int, val at: Long, val kept: Boolean, var reported: Boolean, var claimed: Boolean, val typed: Boolean = false) {
        /** The game was told after all, so it must be told of the release too. */
        var passed = false
        /** The second press of Home, where one does nothing. */
        var homeAgain = false
        /** Back completes a combination that is held this long, counted from its press. Shorter, it is the app's. */
        var holdMs: Long? = null
        /** Kept for the button's own click, which a hold or a second press that is left to other apps can still replace. */
        var clicks = false
        /** The second of two presses that are left to other apps. */
        var bothLeft = false

        fun claim() {
            claimed = true
            clicks = false
        }
    }

    @Volatile var rules = GateRules()
    @Volatile var report: (code: Int, down: Boolean) -> Unit = { _, _ -> }
    /** Gives the game a kept press or release. With [soon] another press waits for it, which must not arrive first. */
    @Volatile var pass: (code: Int, down: Boolean, soon: Boolean) -> Unit = { _, _, _ -> }
    @Volatile var goHome: () -> Unit = {}
    /** Home needs a second press, within [HOME_AGAIN_MS]. */
    @Volatile var askAgain: () -> Unit = {}

    /** Hears in what order the buttons of a shortcut with Back came, without naming them. */
    @Volatile var trace: (String) -> Unit = {}

    /** Notified on button down with whether this is a second press (TWICE) and how many buttons are held. */
    @Volatile var onDown: (code: Int, secondPress: Boolean, heldCount: Int) -> Unit = { _, _, _ -> }

    /** A kept press of Back can be given to the app after all. */
    @Volatile var canReturnBack = false

    /** A kept gamepad button press (e.g. Start/Select) can be written back to the Thor's virtual gamepad. */
    @Volatile var canReturnPad = true

    private val downs = LinkedHashMap<Int, Down>()
    private val tappedAt = HashMap<Int, Long>()
    private var homeAt: Long? = null
    private var homeWaiting = false
    private var backWaiting = false
    private val homeWait = Runnable { fireHomeWait() }
    private val backWait = Runnable { fireBackWait() }
    /** When a press of Home was let go that needs a second one. */
    private var homeOnceAt: Long? = null

    /**
     * True when the system must not get this press. [closesPanel]: it closes the panel, and does nothing else. [types]: the keyboard
     * uses it, unless a button that doesn't type is down too.
     */
    @Synchronized fun down(code: Int, closesPanel: Boolean = false, types: Boolean = false): Boolean {
        val r = rules
        downs.remove(code)
        if (types && !r.recording && downs.values.all { it.typed }) {
            val withUnheard = r.shortcuts.any { s -> code in s.codes && s.codes.any { it in UNHEARD } }
            downs[code] = Down(code, now(), kept = false, reported = withUnheard, claimed = false, typed = true)
            if (withUnheard) report(code, true)
            return false
        }
        // What typed until now can be the first part of a combination.
        downs.values.filter { d -> d.typed && !d.reported && r.shortcuts.any { d.code in it.codes } }.forEach {
            it.reported = true
            report(it.code, true)
        }
        val reported = r.recording || r.shortcuts.any { code in it.codes }
        val withBack = code == BACK || downs[BACK]?.kept == true
        val others = downs.values.filter { it.reported || !withBack }
        val held = others.mapTo(mutableSetOf(code)) { it.code }
        if (reported) report(code, true)

        val second = isSecond(r, code)
        val larger = r.combinations.any { it.size > held.size && it.containsAll(held) }
        val matches = held.size > 1 && r.combinations.any { it == held }
        val holdMs = if (matches && code == BACK && others.none { it.kept && !it.passed }) r.onlyHeld(held) else null
        // Also when the first button was given back by now: the shortcut runs all the same, so this press is its own.
        val complete = matches && holdMs == null && (code == BACK || others.any { it.kept })
        // A thumb on the d-pad that touches a second direction. The helper leaves that one out too.
        val rolled = code in DPAD && !larger && others.any { it.code == BACK && it.kept } && others.any { it.code in DPAD && it.claimed }
        if (matches && BACK in held) {
            trace(if (code != BACK) "second button after Back, ${if (complete) "kept" else "let through"}" else "Back came last, ${now() - others.last().at} ms after the other button")
        }
        if (complete) others.forEach { it.claim() }
        else if (others.isNotEmpty() && !larger) others.filter { it.kept && !it.claimed && (reported || it.code != BACK) }.forEach { giveBack(it, soon = true) }

        val starts = code in STARTERS && r.combinations.any { code in it }
        val click = r.alone(code, ButtonPress.CLICK) != null
        val heldFor = r.alone(code, ButtonPress.HOLD)
        val hold = heldFor != null
        val twice = r.alone(code, ButtonPress.TWICE)
        val opensHome = code == HOME && !closesPanel && opensHome(r)
        if (opensHome) goHome()
        val taken = closesPanel || r.recording || second || complete || rolled || opensHome
        val claimed = taken || click
        val kept = if (code == BACK && !canReturnBack) false else claimed || holdMs != null || when {
            code == HOME || code == BACK -> starts || hold || twice != null
            !canReturnPad -> false
            others.isEmpty() || larger -> starts || hold
            else -> false
        }
        val down = Down(code, now(), kept, reported, claimed)
        down.holdMs = holdMs
        down.clicks = click && !taken
        down.bothLeft = second && twice?.left == true
        downs[code] = down
        if (!r.recording && !closesPanel) onDown(code, second, held.size)
        if (heldFor?.left == true && kept && !taken) later(heldFor.ms, Runnable { heldOn(down) })
        if (code == HOME) {
            down.homeAgain = homeOnceAt?.let { now() - it <= HOME_AGAIN_MS } == true
            homeOnceAt = null
        }
        // Some games want Start or Select held.
        if (kept && !claimed && !hold && code != HOME) later(if (code == BACK) GIVE_BACK_LATE_MS else GIVE_BACK_MS, Runnable { stillDown(down) })
        return kept
    }

    /** True when the system must not get this release, which is when it didn't get the press. */
    @Synchronized fun up(code: Int): Boolean {
        val r = rules
        val d = downs.remove(code) ?: return false
        if (d.reported) report(code, false)
        val lasted = now() - d.at
        // The combination ended before its time, so Back is the app's after all.
        downs[BACK]?.let { back -> if (d.reported && back.holdMs?.let { now() - back.at < it } == true) back.holdMs = null }
        val twice = r.alone(code, ButtonPress.TWICE)
        if (twice != null && !d.typed && (!d.claimed || d.clicks) && lasted <= TAP_MS) tappedAt[code] = now()
        if (d.passed) pass(code, false, false)
        // The service lets go of it as well, so Back can't stay down when the helper is gone.
        if (d.passed && code == BACK) return false
        if (d.kept && d.bothLeft) {
            tap(code)
            later(2 * PASSED_TAP_MS, Runnable { tap(code) })
        }
        if (!d.kept || d.passed || d.claimed && !d.clicks) return d.kept
        val hold = r.alone(code, ButtonPress.HOLD)
        val holdMs = d.holdMs ?: hold?.ms
        // Of a press that is left, the Thor counts to two itself.
        val counts = r.homeNeedsTwo && !r.homeLeft
        when {
            holdMs != null && lasted >= holdMs -> if (hold?.left == true) tap(code)
            d.clicks -> Unit
            code == BACK && twice != null && lasted <= TAP_MS -> {
                backWaiting = true
                later(twice.ms, backWait)
            }
            code != HOME -> tap(code)
            twice == null && counts && !d.homeAgain -> {
                homeOnceAt = now()
                if (r.thorAsksAgain) tap(HOME) else askAgain()
            }
            twice == null || lasted > TAP_MS && !counts -> plainHome()
            !counts -> {
                homeWaiting = true
                later(twice.ms, homeWait)
            }
        }
        return true
    }

    /** A shortcut used these, together with a button that isn't asked about here, such as the AYN button. */
    @Synchronized fun claim(codes: Collection<Int>) = downs.values.filter { it.code in codes }.forEach { it.claim() }

    /** The helper saw a combination begin with a button that isn't asked about here. A hold with Back still leaves it a short press. */
    @Synchronized fun began(codes: Set<Int>) {
        val holdMs = if (BACK in codes && InputDeviceList.KEY_F24 !in codes) rules.onlyHeld(codes) else null
        if (holdMs == null) return claim(codes)
        downs[BACK]?.let { it.holdMs = now() - it.at + holdMs }
    }

    /** The service asks only about [codes] from now on, so no release comes of the others. */
    @Synchronized fun listening(codes: Set<Int>) {
        if (codes.isEmpty()) return reset()
        downs.values.filter { it.code !in codes }.forEach { drop(it) }
    }

    private fun drop(d: Down) {
        downs.remove(d.code)
        // Without it the shortcuts go on thinking that the button is down, and none with other buttons fits.
        if (d.reported) report(d.code, false)
        if (d.passed) pass(d.code, false, false)
        else if (d.code == BACK && d.kept && !d.claimed) tap(BACK)
    }

    /** A press of Home that nothing used. */
    private fun plainHome() = if (rules.homeLeft) tap(HOME) else goHome()

    @Synchronized private fun fireHomeWait() {
        if (!homeWaiting) return
        homeWaiting = false
        plainHome()
    }

    @Synchronized private fun fireBackWait() {
        if (!backWaiting) return
        backWaiting = false
        tap(BACK)
    }

    private fun tap(code: Int) {
        pass(code, true, false)
        later(PASSED_TAP_MS, Runnable { pass(code, false, false) })
    }

    /** The service that asks went away: nothing may stay down for the game. */
    @Synchronized fun reset() {
        downs.values.toList().forEach { drop(it) }
        tappedAt.clear()
        homeAt = null
        homeOnceAt = null
        homeWaiting = false
        backWaiting = false
        cancel(homeWait)
        cancel(backWait)
    }

    private fun opensHome(r: GateRules): Boolean {
        if (!r.homePicked || r.homeLeft || r.homeInShortcut || r.recording) return false
        if (!r.homeNeedsTwo) return true
        val before = homeAt
        // Also after the second: the Thor still waits for one, and would go to its own home on a third.
        homeAt = now()
        return before != null && now() - before <= HOME_AGAIN_MS
    }

    private fun isSecond(r: GateRules, code: Int): Boolean {
        val twice = r.alone(code, ButtonPress.TWICE) ?: return false
        val at = tappedAt.remove(code) ?: return false
        if (now() - at > twice.ms) return false
        if (code == HOME) {
            homeWaiting = false
            cancel(homeWait)
        } else if (code == BACK) {
            backWaiting = false
            cancel(backWait)
        }
        return true
    }

    @Synchronized private fun stillDown(d: Down) {
        if (downs[d.code] === d && !d.claimed && d.holdMs == null) giveBack(d, soon = false)
    }

    /** Held long enough for a hold that is left to other apps. */
    @Synchronized private fun heldOn(d: Down) {
        if (downs[d.code] !== d || d.passed || d.claimed && !d.clicks) return
        d.passed = true
        pass(d.code, true, false)
    }

    private fun giveBack(d: Down, soon: Boolean) {
        if (d.passed || d.code == HOME) return
        d.passed = true
        pass(d.code, true, soon)
    }

    companion object {
        const val HOME = InputDeviceList.KEY_HOME
        const val BACK = InputDeviceList.KEY_BACK

        /** The buttons AYN's mapping service asks about, by its names for them. It doesn't offer L2 or R2. */
        val NAMES: Map<String, Int> = mapOf(
            "HOME" to HOME, "A" to 304, "B" to 305, "X" to 307, "Y" to 308, "L1" to 310, "R1" to 311, "SELECT" to 314, "START" to 315,
            "L3" to 317, "R3" to 318, "UP" to 544, "DOWN" to 545, "LEFT" to 546, "RIGHT" to 547, "BACK" to BACK,
        )

        /** R2 and the AYN button: only the helper knows when they are down. L2 isn't here because it types. */
        private val UNHEARD = setOf(313, InputDeviceList.KEY_F24)

        /** Buttons a game doesn't mind getting a little late. */
        private val STARTERS = setOf(314, 315, HOME, BACK)

        private val DPAD = 544..547

        /** The longest the first of two presses may last. */
        const val TAP_MS = 300L

        /** How soon the second press of Home must follow: while the message asks for it. The Thor itself takes two that are a second apart. */
        const val HOME_AGAIN_MS = Banner.SHOW_MS

        /** A button kept for a combination is given to the game after this long. */
        const val GIVE_BACK_MS = 250L

        /** The same for Back: nothing is lost while it waits, and the app acts on it as soon as it has it. */
        const val GIVE_BACK_LATE_MS = 500L

        /** How long a press that is given to the game lasts there: a few frames, so no game misses it. */
        const val PASSED_TAP_MS = 50L
    }
}
