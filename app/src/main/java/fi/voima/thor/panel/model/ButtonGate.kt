package fi.voima.thor.panel.model

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.games.Banner

/** One shortcut as the gate sees it: the buttons, how they are pressed, and [ms], a hold's length or two presses' gap. */
data class GateShortcut(val codes: Set<Int>, val press: ButtonPress, val ms: Long)

/**
 * What the gate goes by. With [homeNeedsTwo] the Thor itself goes home only on two presses, so one press that no shortcut
 * uses would do nothing anyway. With [homePicked] the player picked a Home app for a screen, so the app answers Home.
 */
data class GateRules(
    val shortcuts: List<GateShortcut> = emptyList(),
    val homeNeedsTwo: Boolean = false,
    val recording: Boolean = false,
    val homePicked: Boolean = false,
) {
    internal val homeInShortcut = shortcuts.any { ButtonGate.HOME in it.codes }
    internal val combinations = shortcuts.map { it.codes }.filter { it.size > 1 }

    internal fun alone(code: Int, press: ButtonPress) = shortcuts.firstOrNull { it.press == press && it.codes.size == 1 && code in it.codes }

    /** The buttons to hear of: every one when it matters what else is pressed, else only Home, which also closes the panel. */
    val heard: Set<Int>
        get() {
            val used = shortcuts.flatMap { it.codes }.filter { it in ButtonGate.NAMES.values }
            return if (recording || used.any { it != ButtonGate.HOME }) ButtonGate.NAMES.values.toSet() else setOf(ButtonGate.HOME)
        }
}

/**
 * Decides which presses the Thor and the game get. AYN's mapping service asks about every press and release of the buttons
 * it is asked for ([NAMES]) before it writes them to the gamepad, so a press kept here reaches nothing else.
 *
 * - A button with a click of its own never reaches the game.
 * - One to hold is kept until it is let go: a short press is then given to the game after all.
 * - One to press twice reaches the game the first time, so it has no delay there. Home waits for the second press.
 * - Select, Start and Home can begin a combination: they are kept until it is clear that they don't. The other buttons of a
 *   combination are held in games all the time, so they always go through at once.
 * - With a Home app picked and no shortcut on Home, the press itself goes home. Where the Thor wants two presses it gets the
 *   first one, and says so, and the second goes home.
 *
 * The press and the release get the same answer: with only the release kept, the button would stay down for everything that
 * reads the gamepad. Every press of a heard button also goes to [report], which times the shortcuts.
 */
class ButtonGate(private val now: () -> Long, private val later: (Long, Runnable) -> Unit, private val cancel: (Runnable) -> Unit) {
    private class Down(val code: Int, val at: Long, val kept: Boolean, val reported: Boolean, var claimed: Boolean) {
        /** The game was told after all, so it must be told of the release too. */
        var passed = false
        /** The second press of Home, where one does nothing. */
        var homeAgain = false
    }

    @Volatile var rules = GateRules()
    @Volatile var report: (code: Int, down: Boolean) -> Unit = { _, _ -> }
    /** Gives the game a kept press or release. With [soon] another press waits for it, which must not arrive first. */
    @Volatile var pass: (code: Int, down: Boolean, soon: Boolean) -> Unit = { _, _, _ -> }
    @Volatile var goHome: () -> Unit = {}
    /** Home needs a second press, within [HOME_AGAIN_MS]. */
    @Volatile var askAgain: () -> Unit = {}

    private val downs = LinkedHashMap<Int, Down>()
    private val tappedAt = HashMap<Int, Long>()
    private var homeAt: Long? = null
    private val homeWait = Runnable { goHome() }
    /** When a press of Home was let go that needs a second one. */
    private var homeOnceAt: Long? = null

    /** True when the system must not get this press. [closesPanel]: it closes the panel, and does nothing else. */
    @Synchronized fun down(code: Int, closesPanel: Boolean = false): Boolean {
        val r = rules
        downs.remove(code)
        val others = downs.values.toList()
        val held = others.mapTo(mutableSetOf(code)) { it.code }
        val reported = r.recording || r.shortcuts.any { code in it.codes }
        if (reported) report(code, true)

        val second = isSecond(r, code)
        val larger = r.combinations.any { it.size > held.size && it.containsAll(held) }
        val complete = held.size > 1 && r.combinations.any { it == held } && others.any { it.kept && !it.passed }
        if (complete) others.forEach { it.claimed = true }
        else if (others.isNotEmpty() && !larger) others.filter { it.kept && !it.claimed }.forEach { giveBack(it, soon = true) }

        val starts = code in STARTERS && r.combinations.any { code in it }
        val click = r.alone(code, ButtonPress.CLICK) != null
        val hold = r.alone(code, ButtonPress.HOLD) != null
        val opensHome = code == HOME && !closesPanel && opensHome(r)
        if (opensHome) goHome()
        val claimed = closesPanel || r.recording || second || complete || click || opensHome
        val kept = claimed || when {
            code == HOME -> starts || hold || r.alone(code, ButtonPress.TWICE) != null
            others.isEmpty() || larger -> starts || hold
            else -> false
        }
        val down = Down(code, now(), kept, reported, claimed)
        downs[code] = down
        if (code == HOME) {
            down.homeAgain = homeOnceAt?.let { now() - it <= HOME_AGAIN_MS } == true
            homeOnceAt = null
        }
        // Some games want Start or Select held.
        if (kept && !claimed && !hold && code != HOME) later(GIVE_BACK_MS, Runnable { stillDown(down) })
        return kept
    }

    /** True when the system must not get this release, which is when it didn't get the press. */
    @Synchronized fun up(code: Int): Boolean {
        val r = rules
        val d = downs.remove(code) ?: return false
        if (d.reported) report(code, false)
        val lasted = now() - d.at
        val twice = r.alone(code, ButtonPress.TWICE)
        if (twice != null && !d.claimed && lasted <= TAP_MS) tappedAt[code] = now()
        if (d.passed) pass(code, false, false)
        if (!d.kept || d.passed || d.claimed) return d.kept
        val hold = r.alone(code, ButtonPress.HOLD)
        when {
            hold != null && lasted >= hold.ms -> Unit
            code != HOME -> {
                pass(code, true, false)
                later(PASSED_TAP_MS, Runnable { pass(code, false, false) })
            }
            twice == null && r.homeNeedsTwo && !d.homeAgain -> {
                homeOnceAt = now()
                askAgain()
            }
            twice == null || lasted > TAP_MS && !r.homeNeedsTwo -> goHome()
            !r.homeNeedsTwo -> later(twice.ms, homeWait)
        }
        return true
    }

    /** A shortcut used these, together with a button that isn't asked about here, such as the AYN button. */
    @Synchronized fun claim(codes: Collection<Int>) = downs.values.filter { it.code in codes }.forEach { it.claimed = true }

    /** The service that asks went away: nothing may stay down for the game. */
    @Synchronized fun reset() {
        downs.values.filter { it.passed }.forEach { pass(it.code, false, false) }
        downs.clear()
        tappedAt.clear()
        homeAt = null
        homeOnceAt = null
    }

    private fun opensHome(r: GateRules): Boolean {
        if (!r.homePicked || r.homeInShortcut || r.recording) return false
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
        if (code == HOME) cancel(homeWait)
        return true
    }

    @Synchronized private fun stillDown(d: Down) {
        if (downs[d.code] === d && !d.claimed) giveBack(d, soon = false)
    }

    private fun giveBack(d: Down, soon: Boolean) {
        if (d.passed || d.code == HOME) return
        d.passed = true
        pass(d.code, true, soon)
    }

    companion object {
        const val HOME = InputDeviceList.KEY_HOME

        /** The buttons AYN's mapping service asks about, by its names for them. It doesn't offer L2, R2 or Back. */
        val NAMES: Map<String, Int> = mapOf(
            "HOME" to HOME, "A" to 304, "B" to 305, "X" to 307, "Y" to 308, "L1" to 310, "R1" to 311, "SELECT" to 314, "START" to 315,
            "L3" to 317, "R3" to 318, "UP" to 544, "DOWN" to 545, "LEFT" to 546, "RIGHT" to 547,
        )

        /** Buttons a game doesn't mind getting a little late. */
        private val STARTERS = setOf(314, 315, HOME)

        /** The longest the first of two presses may last. */
        const val TAP_MS = 300L

        /** How soon the second press of Home must follow: while the message asks for it. The Thor itself takes two that are a second apart. */
        const val HOME_AGAIN_MS = Banner.SHOW_MS

        /** A button kept for a combination is given to the game after this long. */
        const val GIVE_BACK_MS = 250L

        /** How long a press that is given to the game lasts there: a few frames, so no game misses it. */
        const val PASSED_TAP_MS = 50L
    }
}
