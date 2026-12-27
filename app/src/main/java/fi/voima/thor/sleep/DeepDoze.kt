package fi.voima.thor.sleep

import fi.voima.thor.core.root.RootExec

/** Doze as `dumpsys deviceidle` reports it. */
data class DozeState(val deepEnabled: Boolean, val forced: Boolean)

/**
 * Android's Doze on the Thor. Reads return null when they can't be read; commands return whether the
 * call went through, so callers confirm by reading back. A Doze constant reads [DeepDoze.UNSET] when it has no value.
 */
interface Doze {
    fun read(): DozeState?
    fun enableDeep(): Boolean
    fun disableDeep(): Boolean
    fun force(): Boolean
    fun unforce(): Boolean
    fun constant(key: String): String?
    fun putConstant(key: String, value: String): Boolean
    fun deleteConstant(key: String): Boolean
}

/**
 * Forces deep Doze while asleep and holds the maintenance windows off, recording each change first.
 * Two entries: [Item.DOZE_WINDOWS] (`<idle_to>/<max_idle_to>` before, [HOLD] set) and [Item.DEEP_DOZE] (`on`/`off`
 * for deep Doze before, [FORCED] set). Give back runs in the other order.
 */
class DeepDoze(private val doze: Doze) {

    fun apply(record: CycleRecord, lines: MutableList<String>) {
        holdWindows(record, lines)
        force(record, lines)
    }

    /** Idempotent: what is no longer as sleep set it was changed by someone else (or a reboot) and is left alone. */
    fun giveBack(record: CycleRecord, lines: MutableList<String>) {
        giveBackDoze(record, lines)
        giveBackWindows(record, lines)
    }

    /** The part of [giveBack] that apps wait for. The windows mean nothing once Doze is over. */
    fun giveBackDoze(record: CycleRecord, lines: MutableList<String>) {
        record.changes[Item.DEEP_DOZE]?.let { unforce(record, it, lines) }
    }

    fun giveBackWindows(record: CycleRecord, lines: MutableList<String>) {
        record.changes[Item.DOZE_WINDOWS]?.let { releaseWindows(record, it, lines) }
    }

    /** Diagnostics: Doze state and the two constants, as read now. */
    fun now(): String {
        val s = doze.read()
        val state = s?.let { "deep ${if (it.deepEnabled) "enabled" else "disabled"}, ${if (it.forced) "forced" else "not forced"}" }
        return "${state ?: "unknown"}; " + KEYS.joinToString { "$it ${doze.constant(it) ?: "unknown"}" }
    }

    private fun holdWindows(record: CycleRecord, lines: MutableList<String>) {
        val now = KEYS.map(doze::constant)
        if (now.any { it == null }) return run { lines += "Doze windows unknown, left as they were" }
        if (now.all { it == HOLD }) return run { lines += "Doze windows already held off" }
        if (Item.DOZE_WINDOWS !in record.changes && !record.put(Item.DOZE_WINDOWS, Change(now.joinToString("/"), HOLD))) {
            return run { lines += "Doze windows not held off, could not save recovery record" }
        }
        val held = KEYS.all { doze.putConstant(it, HOLD) && doze.constant(it) == HOLD }
        lines += if (held) "Doze windows held off" else "Doze windows could not be held off"
    }

    private fun force(record: CycleRecord, lines: MutableList<String>) {
        val s = doze.read() ?: return run { lines += "Deep Doze state unknown, left as it was" }
        if (s.forced) return run { lines += "Deep Doze already on" }
        if (Item.DEEP_DOZE !in record.changes && !record.put(Item.DEEP_DOZE, Change(Change.state(s.deepEnabled), FORCED))) {
            return run { lines += "Deep Doze not turned on, could not save recovery record" }
        }
        if (!s.deepEnabled) doze.enableDeep()
        doze.force()
        lines += if (doze.read()?.forced == true) "Deep Doze on" else "Deep Doze could not be turned on"
    }

    /** Unforced first; deep Doze is turned off again only when it was off before, forced or not (a crash between the two). */
    private fun unforce(record: CycleRecord, change: Change, lines: MutableList<String>) {
        val s = doze.read() ?: return run { lines += "Deep Doze state unknown, not given back" }
        val wasForced = s.forced
        if (wasForced && (!doze.unforce() || doze.read()?.forced != false)) return run { lines += "Deep Doze could not be turned off" }
        val disable = change.earlier == Change.OFF && s.deepEnabled
        if (disable && (!doze.disableDeep() || doze.read()?.deepEnabled != false)) {
            return run { lines += "Deep Doze could not be turned off" }
        }
        record.remove(Item.DEEP_DOZE)
        lines += if (wasForced || disable) "Deep Doze off" else "Deep Doze already off"
    }

    private fun releaseWindows(record: CycleRecord, change: Change, lines: MutableList<String>) {
        val earlier = earlierWindows(change.earlier)
        var ours = false
        for ((key, before) in KEYS.zip(earlier)) {
            val now = doze.constant(key) ?: return run { lines += "Doze windows unknown, not given back" }
            if (now != HOLD || before == HOLD) continue
            ours = true
            val done = if (before == UNSET) doze.deleteConstant(key) else doze.putConstant(key, before)
            if (!done || doze.constant(key) != before) return run { lines += "Doze windows could not be given back" }
        }
        record.remove(Item.DOZE_WINDOWS)
        lines += if (ours) "Doze windows back" else "Doze windows already changed, left as they were"
    }

    companion object {
        const val IDLE_TO = "idle_to"
        const val MAX_IDLE_TO = "max_idle_to"
        val KEYS = listOf(IDLE_TO, MAX_IDLE_TO)
        /** 24 h: the first maintenance window comes after the wake. */
        const val HOLD = "86400000"
        const val UNSET = "unset"
        const val FORCED = "forced"

        /** `<idle_to>/<max_idle_to>`; one value stands for both. Anything unreadable counts as unset. */
        internal fun earlierWindows(text: String): List<String> {
            val parts = text.split('/').filter { it.isNotEmpty() }
            return when (parts.size) {
                2 -> parts
                1 -> listOf(parts[0], parts[0])
                else -> listOf(UNSET, UNSET)
            }
        }
    }
}

/** [Doze] through root. Every command prints one line, so it fits the root service. */
class RootDoze(private val shell: RootExec) : Doze {
    override fun read(): DozeState? {
        val text = shell.exec("dumpsys deviceidle | grep -E 'mDeepEnabled|mForceIdle' | tr '\\n' ' '").getOrNull() ?: return null
        val deep = FLAG.find(text.substringAfter("mDeepEnabled=", ""))?.value ?: return null
        val forced = FLAG.find(text.substringAfter("mForceIdle=", ""))?.value ?: return null
        return DozeState(deep == "true", forced == "true")
    }

    override fun enableDeep() = ok("dumpsys deviceidle enable deep")
    override fun disableDeep() = ok("dumpsys deviceidle disable deep")
    override fun force() = ok(FORCE)
    override fun unforce() = ok("dumpsys deviceidle unforce")

    /** The value comes back as `=<value>`: the root client reads a bare "null", which an unset key prints, as no output. */
    override fun constant(key: String): String? {
        val out = shell.exec("echo =\$(device_config get device_idle $key)").getOrNull()?.trim() ?: return null
        if (!out.startsWith('=')) return null
        val v = out.substring(1)
        return when {
            v == "null" -> DeepDoze.UNSET
            v.isEmpty() || v.any(Char::isWhitespace) || '/' in v -> null
            else -> v
        }
    }

    override fun putConstant(key: String, value: String) = ok("device_config put device_idle $key $value")
    override fun deleteConstant(key: String) = ok("device_config delete device_idle $key")

    private fun ok(command: String) = shell.exec(command).isSuccess

    internal companion object {
        private val FLAG = Regex("^(true|false)")

        /**
         * Entering deep Doze with the screen off starts Qualcomm's `UxPerformance`, which recompiles the most used apps
         * on every core for about a minute, every time (AYN ships Doze off, so the stock Thor never does this). It
         * skips that until the next screen-on when it finds `pm.dexopt.bg-dexopt` at `speed`, so the property reads
         * that for the second in which Doze starts. One command, so the value is back even when Voimathor dies.
         */
        const val FORCE = "p=\$(getprop pm.dexopt.bg-dexopt); setprop pm.dexopt.bg-dexopt speed; " +
            "dumpsys deviceidle force-idle deep; sleep 1; setprop pm.dexopt.bg-dexopt \"\$p\""
    }
}
