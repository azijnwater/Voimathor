package fi.voima.thor.sleep

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import fi.voima.thor.core.root.RootExec
import java.util.concurrent.atomic.AtomicInteger

/** Whether Tailscale's VPN is up. Null when it can't be read. */
fun interface TailscaleProbe {
    fun connected(): Boolean?
}

/** Tailscale's public intents, sent to `com.tailscale.ipn/.IPNReceiver`. */
object Tailscale {
    const val PACKAGE = "com.tailscale.ipn"
    const val CONNECT = "$PACKAGE.CONNECT_VPN"
    const val DISCONNECT = "$PACKAGE.DISCONNECT_VPN"
    const val CONNECTED = "connected"
    const val DISCONNECTED = "disconnected"
}

/** Connects and disconnects Tailscale and waits until it did, for sleep and for the panel's tile. */
class TailscaleSwitch(
    private val broadcaster: Broadcaster,
    private val probe: TailscaleProbe,
    private val now: () -> Long,
    private val pause: Pause,
) {
    fun connected(): Boolean? = probe.connected()

    /** False when it could not be sent. Tailscale doesn't answer: [confirm] looks whether it worked. */
    fun send(on: Boolean): Boolean = broadcaster.send(Tailscale.PACKAGE, if (on) Tailscale.CONNECT else Tailscale.DISCONNECT)

    /** Blocks for up to [VpnAndKeys.CONFIRM_MS]. */
    fun confirm(on: Boolean): Boolean {
        val start = now()
        while (now() - start < VpnAndKeys.CONFIRM_MS) {
            pause.ms(VpnAndKeys.POLL_MS)
            if (probe.connected() == on) return true
        }
        return false
    }
}

/** Key Mapper's intent API. The actions keep the release package's name in every build. */
object KeyMapper {
    val PACKAGES = listOf("io.github.sds100.keymapper", "io.github.sds100.keymapper.debug", "io.github.sds100.keymapper.ci")
    private const val API = "io.github.sds100.keymapper"
    const val PAUSE = "$API.ACTION_PAUSE_MAPPINGS"
    const val RESUME = "$API.ACTION_RESUME_MAPPINGS"
    /** 4.7.0 and newer report each change, with [EXTRA_PAUSED]. */
    const val STATE_CHANGED = "$API.ACTION_MAPPINGS_STATE_CHANGED"
    const val EXTRA_PAUSED = "$API.EXTRA_MAPPINGS_PAUSED"
    const val RUNNING = "running"
    const val PAUSED = "paused"

    private val VERSION_PREFIX = Regex("""^(\d+)\.(\d+)""")

    /** "4.7.3-foss" and newer. Without the report there is no telling whether the owner had paused it. */
    fun reportsState(versionName: String?): Boolean {
        val (majorStr, minorStr) = VERSION_PREFIX.find(versionName.orEmpty())?.destructured ?: return false
        val major = majorStr.toLongOrNull() ?: return false
        val minor = minorStr.toLongOrNull() ?: return false
        return major > 4L || (major == 4L && minor >= 7L)
    }
}

/** The last paused state Key Mapper reported, numbered like [BasicSyncStates]. */
class KeyMapperStates {
    private class Heard(val seq: Int, val paused: Boolean)

    private val counter = AtomicInteger()
    @Volatile private var last: Heard? = null

    fun heard(paused: Boolean) {
        last = Heard(counter.incrementAndGet(), paused)
    }

    fun mark(): Int = counter.get()
    fun since(mark: Int): Boolean? = last?.takeIf { it.seq > mark }?.paused
    val latest: Boolean? get() = last?.paused

    /** Nobody listens from now on, and only changes are reported: what was heard last may be wrong later. */
    fun clear() {
        last = null
    }
}

/**
 * Tailscale and Key Mapper in the apps step. Both are recorded before their command is sent and given
 * back only when sleep changed them: Tailscale reconnects only if it was connected, Key Mapper resumes only if it was
 * running.
 */
class VpnAndKeys(
    private val packages: Packages,
    private val broadcaster: Broadcaster,
    tailscale: TailscaleProbe,
    val keyMapperStates: KeyMapperStates,
    private val now: () -> Long,
    private val pause: Pause,
) {
    private val tailscale = TailscaleSwitch(broadcaster, tailscale, now, pause)

    private fun keyMapperPackage(): Pair<String, PackageFacts>? =
        KeyMapper.PACKAGES.firstNotNullOfOrNull { pkg -> packages.find(pkg)?.let { pkg to it } }

    fun stop(s: SleepSettings, record: CycleRecord, log: MutableList<String>) {
        if (s.tailscale || s.pausesTailscale && packages.find(Tailscale.PACKAGE) != null) stopTailscale(record, log)
        if (s.keyMapper) stopKeyMapper(record, log)
    }

    fun giveBack(record: CycleRecord, log: MutableList<String>) {
        if (Item.TAILSCALE in record.changes) giveBackTailscale(record, log)
        if (Item.KEYMAPPER in record.changes) giveBackKeyMapper(record, log)
    }

    /** An app switched off while it has an entry is given back now. */
    fun settingsChanged(before: SleepSettings, after: SleepSettings, record: CycleRecord, log: MutableList<String>) {
        if (before.pausesTailscale && !after.pausesTailscale && Item.TAILSCALE in record.changes) {
            log += "Tailscale switched off"
            giveBackTailscale(record, log)
        }
        if (before.keyMapper && !after.keyMapper && Item.KEYMAPPER in record.changes) {
            log += "Key Mapper switched off"
            giveBackKeyMapper(record, log)
        }
    }

    // ---- Tailscale ------------------------------------------------------------------------------------------------

    private fun stopTailscale(record: CycleRecord, log: MutableList<String>) {
        if (packages.find(Tailscale.PACKAGE) == null) return run { log += "Tailscale not installed, skipped" }
        when (tailscale.connected()) {
            null -> log += "Tailscale state unknown, left as it was"
            false -> log += "Tailscale not connected"
            true -> {
                val carried = Item.TAILSCALE in record.changes
                if (!carried && !record.put(Item.TAILSCALE, Change(Tailscale.CONNECTED, Tailscale.DISCONNECTED))) {
                    return run { log += "Tailscale not disconnected, could not save recovery record" }
                }
                if (tailscale.send(false)) {
                    log += "Tailscale disconnected"
                } else {
                    if (!carried) record.remove(Item.TAILSCALE)
                    log += "Tailscale could not be disconnected"
                }
            }
        }
    }

    /** Reconnects and waits up to [CONFIRM_MS]. Not confirmed stays a pending restore, shown on the page. */
    private fun giveBackTailscale(record: CycleRecord, log: MutableList<String>) {
        if (packages.find(Tailscale.PACKAGE) == null) {
            record.remove(Item.TAILSCALE)
            return run { log += "Tailscale not installed, dropped" }
        }
        if (tailscale.connected() == true) {
            record.remove(Item.TAILSCALE)
            return run { log += "Tailscale already connected" }
        }
        if (!tailscale.send(true)) return run { log += "Tailscale could not be reconnected" }
        if (tailscale.confirm(true)) {
            record.remove(Item.TAILSCALE)
            log += "Tailscale reconnected"
        } else {
            log += "Tailscale did not confirm it reconnected"
        }
    }

    // ---- Key Mapper -----------------------------------------------------------------------------------------------

    private fun stopKeyMapper(record: CycleRecord, log: MutableList<String>) {
        val (pkg, facts) = keyMapperPackage() ?: return run { log += "Key Mapper not installed, skipped" }
        if (!KeyMapper.reportsState(facts.versionName)) return run { log += "Key Mapper too old, skipped" }
        val known = keyMapperStates.latest
        if (known == true) return run { log += "Key Mapper already paused" }
        val carried = Item.KEYMAPPER in record.changes
        if (!carried && !record.put(Item.KEYMAPPER, Change(KeyMapper.RUNNING, KeyMapper.PAUSED))) {
            return run { log += "Key Mapper not paused, could not save recovery record" }
        }
        val mark = keyMapperStates.mark()
        if (!broadcaster.send(pkg, KeyMapper.PAUSE)) {
            if (!carried) record.remove(Item.KEYMAPPER)
            return run { log += "Key Mapper could not be paused" }
        }
        // State unknown: Key Mapper reports only a change, so silence means it was paused already.
        if (known == null && !carried && !heardPaused(mark)) {
            record.remove(Item.KEYMAPPER)
            return run { log += "Key Mapper already paused" }
        }
        log += "Key Mapper paused"
    }

    private fun heardPaused(mark: Int): Boolean {
        val start = now()
        while (true) {
            if (keyMapperStates.since(mark) == true) return true
            if (now() - start >= FRESH_MS) return false
            pause.ms(POLL_MS)
        }
    }

    /** RESUME is harmless when Key Mapper already runs, so this is idempotent. */
    private fun giveBackKeyMapper(record: CycleRecord, log: MutableList<String>) {
        val (pkg, _) = keyMapperPackage() ?: return run {
            record.remove(Item.KEYMAPPER)
            log += "Key Mapper not installed, dropped"
        }
        if (broadcaster.send(pkg, KeyMapper.RESUME)) {
            record.remove(Item.KEYMAPPER)
            log += "Key Mapper resumed"
        } else {
            log += "Key Mapper could not be resumed"
        }
    }

    // ---- The page -------------------------------------------------------------------------------------------------

    fun tailscaleStatus(): AppStatus {
        val facts = packages.find(Tailscale.PACKAGE) ?: return AppStatus(false, null, null, false)
        val state = when (tailscale.connected()) {
            true -> str(R.string.connected)
            false -> str(R.string.not_connected)
            null -> null
        }
        return AppStatus(true, facts.versionName, state, true)
    }

    fun keyMapperStatus(): AppStatus {
        val (_, facts) = keyMapperPackage() ?: return AppStatus(false, null, null, false)
        if (!KeyMapper.reportsState(facts.versionName)) return AppStatus(true, facts.versionName, KEYMAPPER_NEEDS, false)
        val state = when (keyMapperStates.latest) {
            true -> str(R.string.paused)
            false -> str(R.string.running)
            null -> null
        }
        return AppStatus(true, facts.versionName, state, true)
    }

    fun tailscaleBlocker(): String? = if (packages.find(Tailscale.PACKAGE) == null) str(R.string.tailscale_is_not_installed) else null

    fun keyMapperBlocker(): String? {
        val (_, facts) = keyMapperPackage() ?: return str(R.string.key_mapper_is_not_installed)
        return if (KeyMapper.reportsState(facts.versionName)) null else KEYMAPPER_NEEDS
    }

    companion object {
        const val CONFIRM_MS = 5_000L
        const val FRESH_MS = 1_500L
        const val POLL_MS = 250L
        val KEYMAPPER_NEEDS: String get() = str(R.string.needs_key_mapper_4_7_or_newer)
    }
}

/** Tailscale's VPN runs in its `IPNService`, which stops itself on disconnect. Prints the count of running records. */
class RootTailscaleProbe(private val shell: RootExec) : TailscaleProbe {
    override fun connected(): Boolean? {
        val out = shell.exec("dumpsys activity services ${Tailscale.PACKAGE} | grep -c 'ServiceRecord{.*IPNService'")
            .getOrNull()?.trim()?.toIntOrNull() ?: return null
        return out > 0
    }
}

/** Key Mapper's state report, registered at runtime and exported because Key Mapper sends it. */
object KeyMapperReceiver {
    fun register(context: Context, states: KeyMapperStates): Cancel {
        val app = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action != KeyMapper.STATE_CHANGED || !intent.hasExtra(KeyMapper.EXTRA_PAUSED)) return
                states.heard(intent.getBooleanExtra(KeyMapper.EXTRA_PAUSED, false))
            }
        }
        app.registerReceiver(receiver, IntentFilter(KeyMapper.STATE_CHANGED), Context.RECEIVER_EXPORTED)
        return Cancel { runCatching { app.unregisterReceiver(receiver) } }
    }
}
