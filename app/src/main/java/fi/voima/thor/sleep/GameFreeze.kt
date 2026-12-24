package fi.voima.thor.sleep

import android.content.Context
import android.os.Process
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.power.games.AndroidAppFacts
import fi.voima.thor.power.games.Neutral
import fi.voima.thor.power.games.ShellTopScreen

/**
 * The cgroup v2 freezer on the Thor. An app's processes live in `/sys/fs/cgroup/uid_<uid>/pid_<pid>`.
 * Reads return null when they can't be read.
 */
interface Freezer {
    /** The package in front on the top screen, nothing excluded. A failure when unknown. */
    fun top(): Result<String?>

    /** A game or other real app, not the launcher, Voimathor or a system surface. */
    fun isRealApp(pkg: String): Boolean
    fun uid(pkg: String): Int?

    /** The uid's processes that are running now. */
    fun pids(uid: Int): List<Int>?

    /** Sets `cgroup.freeze` for each of [pids] still there. Returns whether the call went through. */
    fun write(uid: Int, pids: List<Int>, frozen: Boolean): Boolean

    /** Whether each of [pids] still there is frozen, from `cgroup.events`. A process that has gone is left out. */
    fun frozen(uid: Int, pids: List<Int>): Map<Int, Boolean>?
}

/** What [Item.GAME] records: `<package>:<uid>` before, the frozen pids (`1234,1250`) set. */
data class FrozenGame(val pkg: String, val uid: Int, val pids: List<Int>) {
    fun change() = Change("$pkg:$uid", pids.joinToString(","))

    companion object {
        fun of(change: Change): FrozenGame? {
            val pkg = change.earlier.substringBeforeLast(':', "").takeIf { it.isNotEmpty() } ?: return null
            val uid = change.earlier.substringAfterLast(':').toIntOrNull() ?: return null
            val pids = change.setTo.split(',').mapNotNull { it.toIntOrNull() }
            return if (pids.isEmpty()) null else FrozenGame(pkg, uid, pids)
        }
    }
}

/**
 * Pauses the game in front while asleep by freezing its processes, so an audio player it left open can't hold a wake
 * lock. A frozen game must never see the screen on: the cycle thaws it first thing at every screen-on,
 * false wakes included, and freezes it again when a false wake ends. Nothing here ever blocks sleep.
 */
class GameFreeze(private val freezer: Freezer, private val pause: Pause) {

    fun apply(record: CycleRecord, lines: MutableList<String>) {
        val top = freezer.top().getOrElse { return run { lines += "App in front unknown, no game paused" } }
        val pkg = top?.takeIf(freezer::isRealApp) ?: return run { lines += "No game in front" }
        val uid = freezer.uid(pkg) ?: return run { lines += "Game in front unknown, not paused" }
        val pids = freezer.pids(uid) ?: return run { lines += "Game processes unknown, not paused" }
        if (pids.isEmpty()) return run { lines += "Game not running, not paused" }

        val earlier = record.changes[Item.GAME]?.let(FrozenGame::of)
        if (earlier != null && earlier.pkg != pkg) {
            giveBack(record, lines)
            if (Item.GAME in record.changes) return run { lines += "Game not paused" }
        }
        val all = if (earlier?.pkg == pkg) (earlier.pids + pids).distinct() else pids
        if (!record.put(Item.GAME, FrozenGame(pkg, uid, all).change())) {
            return run { lines += "Game not paused, could not save recovery record" }
        }
        if (!freezer.write(uid, pids, true)) return run { lines += "Game could not be paused" }
        lines += if (waitFor(uid, pids, frozen = true)) "Game paused ($pkg)" else "Game could not be paused fully ($pkg)"
    }

    /** Idempotent: thawing a process that isn't frozen changes nothing, and one that has closed is dropped. */
    fun giveBack(record: CycleRecord, lines: MutableList<String>) {
        val change = record.changes[Item.GAME] ?: return
        val game = FrozenGame.of(change) ?: return run {
            record.remove(Item.GAME)
            lines += "Paused game entry unreadable, dropped"
        }
        repeat(SleepCycle.RESTORE_TRIES) { attempt ->
            freezer.write(game.uid, game.pids, false)
            val states = freezer.frozen(game.uid, game.pids)
            if (states != null && states.values.none { it }) {
                record.remove(Item.GAME)
                lines += if (states.isEmpty()) "Paused game has closed" else "Game resumed"
                return
            }
            if (attempt < SleepCycle.RESTORE_TRIES - 1) pause.ms(SleepCycle.RESTORE_GAP_MS)
        }
        lines += "Game could not be resumed"
    }

    /** Freezing waits for every task to stop, which can take a moment. */
    private fun waitFor(uid: Int, pids: List<Int>, frozen: Boolean): Boolean {
        var waited = 0L
        while (true) {
            val states = freezer.frozen(uid, pids)
            if (states != null && states.values.all { it == frozen }) return true
            if (waited >= SETTLE_MS) return false
            pause.ms(POLL_MS)
            waited += POLL_MS
        }
    }

    companion object {
        const val SETTLE_MS = 2_000L
        const val POLL_MS = 250L
    }
}

/** What [Item.APPS] records: each app's [FrozenGame] entry, joined with `;`. */
internal fun List<FrozenGame>.change() =
    Change(joinToString(";") { it.change().earlier }, joinToString(";") { it.change().setTo })

internal fun frozenApps(change: Change): List<FrozenGame> =
    change.earlier.split(';').zip(change.setTo.split(';')).mapNotNull { (app, pids) -> FrozenGame.of(Change(app, pids)) }

/** Pauses the apps picked on the Sleep page the way [GameFreeze] pauses the game, with the same rule at every screen-on. */
class AppsFreeze(private val freezer: Freezer, private val pause: Pause) {

    fun apply(record: CycleRecord, picked: Set<String>, lines: MutableList<String>) {
        giveBack(record, lines)
        if (Item.APPS in record.changes) return run { lines += "Apps not paused" }
        val game = record.changes[Item.GAME]?.let(FrozenGame::of)?.pkg
        val apps = picked.sorted().filter { it != game && freezer.isRealApp(it) }.mapNotNull { pkg ->
            val uid = freezer.uid(pkg) ?: return@mapNotNull null
            val pids = freezer.pids(uid).orEmpty()
            if (pids.isEmpty()) null else FrozenGame(pkg, uid, pids)
        }
        if (apps.isEmpty()) return
        if (!record.put(Item.APPS, apps.change())) return run { lines += "Apps not paused, could not save recovery record" }
        val (paused, failed) = apps.partition { freezer.write(it.uid, it.pids, true) }
        if (paused.isNotEmpty()) lines += "Apps paused (${paused.joinToString { it.pkg }})"
        if (failed.isNotEmpty()) lines += "Apps could not be paused (${failed.joinToString { it.pkg }})"
    }

    /** Idempotent, like [GameFreeze.giveBack]. */
    fun giveBack(record: CycleRecord, lines: MutableList<String>) {
        val apps = frozenApps(record.changes[Item.APPS] ?: return)
        repeat(SleepCycle.RESTORE_TRIES) { attempt ->
            // Every app gets its thaw before any of them is checked.
            apps.forEach { freezer.write(it.uid, it.pids, false) }
            if (apps.all { app -> freezer.frozen(app.uid, app.pids)?.values?.none { it } == true }) {
                record.remove(Item.APPS)
                lines += "Apps resumed"
                return
            }
            if (attempt < SleepCycle.RESTORE_TRIES - 1) pause.ms(SleepCycle.RESTORE_GAP_MS)
        }
        lines += "Apps could not be resumed"
    }
}

/** [Freezer] through root. Every command is short and prints one line, so it fits the root service. */
class RootFreezer(context: Context, private val shell: RootExec) : Freezer {
    private val app = context.applicationContext
    private val facts by lazy { AndroidAppFacts(app) }

    override fun top(): Result<String?> = ShellTopScreen(shell::exec).top()

    override fun isRealApp(pkg: String) = !Neutral.isNeutral(pkg, facts)

    /** Null for an app that shares its processes' uid with Android or with Google Play services: those must keep running. */
    override fun uid(pkg: String): Int? = runCatching { app.packageManager.getApplicationInfo(pkg, 0).uid }.getOrNull()?.takeIf {
        it >= Process.FIRST_APPLICATION_UID && PLAY_SERVICES !in app.packageManager.getPackagesForUid(it).orEmpty()
    }

    override fun pids(uid: Int) = discoverPids(shell, "$ROOT/uid_$uid")

    override fun write(uid: Int, pids: List<Int>, frozen: Boolean) =
        pids.chunked(CHUNK).all { shell.exec(writeCommand(uid, it, frozen)).isSuccess }

    override fun frozen(uid: Int, pids: List<Int>): Map<Int, Boolean>? = pids.chunked(CHUNK).fold(emptyMap()) { all, some ->
        val out = shell.exec(frozenCommand(uid, some)).getOrElse { return null }
        all + (parseFrozen(out.orEmpty()) ?: return null)
    }

    companion object {
        const val ROOT = "/sys/fs/cgroup"
        private const val PLAY_SERVICES = "com.google.android.gms"
        /** Pids per command, so each stays well under the root service's 256 characters. */
        const val CHUNK = 6

        internal fun discoverPids(shell: RootExec, dir: String): List<Int>? {
            // cgroup.procs has size zero even for live processes. Only accept a complete scan.
            val out = shell.exec(
                "cd ${RootClient.quote(dir)} 2>/dev/null && { for d in pid_*; do [ -d \"\$d\" ] || continue; " +
                    "case \"\$(grep '^populated ' \"\$d/cgroup.events\")\" in " +
                    "'populated 1') printf '%s ' \"\${d#pid_}\";; 'populated 0') ;; *) exit 1;; esac; done; echo ok; }",
            ).getOrNull()?.trim() ?: return null
            val parts = out.split(' ')
            if (parts.last() != "ok") return null
            return parts.dropLast(1).map { it.toIntOrNull() ?: return null }
        }

        internal fun writeCommand(uid: Int, pids: List<Int>, frozen: Boolean) =
            "cd $ROOT/uid_$uid 2>/dev/null && for p in ${pids.joinToString(" ")}; do " +
                "[ -e pid_\$p ] && echo ${if (frozen) 1 else 0} > pid_\$p/cgroup.freeze; done; echo ok"

        /** Prints `1234 1 1250 0` (pid, frozen) for each process still there. */
        internal fun frozenCommand(uid: Int, pids: List<Int>) =
            "cd $ROOT/uid_$uid 2>/dev/null && for p in ${pids.joinToString(" ")}; do " +
                "[ -e pid_\$p ] && echo \$p \$(grep frozen pid_\$p/cgroup.events | cut -d' ' -f2); done | tr '\\n' ' '"

        /** `1234 1 1250 0` to {1234=true, 1250=false}. Null when a state isn't 0 or 1. */
        internal fun parseFrozen(text: String): Map<Int, Boolean>? {
            val parts = text.trim().split(' ').filter { it.isNotEmpty() }
            if (parts.size % 2 != 0) return null
            return parts.chunked(2).associate { (pid, state) ->
                val p = pid.toIntOrNull() ?: return null
                p to when (state) {
                    "1" -> true
                    "0" -> false
                    else -> return null
                }
            }
        }
    }
}
