package fi.voima.thor.sleep

import android.bluetooth.BluetoothManager
import android.content.Context
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.PowerManager
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.sleep.Change.Companion.ON
import fi.voima.thor.sleep.Change.Companion.state

/** Blocks the calling (sleep) thread. Tests pass one that only advances a fake clock. */
fun interface Pause {
    fun ms(ms: Long)

    companion object {
        val REAL = Pause { Thread.sleep(it) }
    }
}

/**
 * An on/off thing sleep changes. [read] is null when the state can't be read. [set] returns whether it took: it is [send],
 * which returns once the command is out, and then [took], which waits for the change to show.
 */
interface Switch {
    fun read(): Boolean?
    fun set(on: Boolean): Boolean
    fun send(on: Boolean): Boolean = set(on)
    fun took(on: Boolean): Boolean = true
}

/**
 * A switch written through root. A change takes a few seconds on the Thor, so [set] polls [confirm] for up to
 * [CONFIRM_MS] before calling it failed.
 */
class RootSwitch(
    private val shell: RootExec,
    private val reader: () -> Boolean?,
    private val command: (Boolean) -> String,
    private val pause: Pause,
    private val confirm: () -> Boolean? = reader,
) : Switch {
    override fun read(): Boolean? = runCatching(reader).getOrNull()

    override fun set(on: Boolean): Boolean = send(on) && took(on)

    override fun send(on: Boolean): Boolean = shell.exec(command(on)).isSuccess

    override fun took(on: Boolean): Boolean {
        var waited = 0L
        while (true) {
            if (runCatching(confirm).getOrNull() == on) return true
            if (waited >= CONFIRM_MS) return false
            pause.ms(POLL_MS)
            waited += POLL_MS
        }
    }

    companion object {
        const val CONFIRM_MS = 5_000L
        const val POLL_MS = 250L
    }
}

/** A `settings get` reply of "1" or "0" as a boolean; anything else is unreadable. */
internal fun RootExec.readFlag(command: String): Boolean? = when (exec(command).getOrNull()?.trim()) {
    "1" -> true
    "0" -> false
    else -> null
}

private const val BLUETOOTH_SCAN = "ble_scan_always_enabled"
private const val SAVER = "battery_saver_constants"
private const val SAVER_KEEPS_THEME = "enable_night_mode=false"

/** A global on/off setting. One that was never set is off, and has to be told apart from a reply that didn't come. */
internal fun RootExec.readSetting(name: String): Boolean? = when (exec("echo =\$(settings get global $name)").getOrNull()?.trim()) {
    "=1" -> true
    "=0", "=null" -> false
    else -> null
}

/**
 * Sets [item] to [on] through [switch], recording it first. A thing already as wanted is neither changed nor recorded.
 * An entry already in the record (a pending restore riding along) keeps its earlier state.
 *
 * A change that wasn't confirmed keeps its entry: a timed-out root call or a slow radio can still land later. Restore
 * gives it back only if it is still in the state sleep set, so an entry for a change that never happened just drops.
 */
internal fun CycleRecord.change(item: Item, switch: Switch, on: Boolean, lines: MutableList<String>) {
    when (switch.read()) {
        null -> lines += "${item.label} state unknown, left as it was"
        on -> lines += "${item.label} already ${state(on)}"
        else -> {
            if (item !in changes && !put(item, Change(state(!on), state(on)))) {
                lines += "${item.label} not changed, could not save recovery record"
                return
            }
            lines += if (switch.set(on)) "${item.label} turned ${state(on)}" else "${item.label} could not be turned ${state(on)}"
        }
    }
}

/**
 * Gives [item] back to its earlier state and drops its entry. Idempotent: a thing no longer in the state sleep set was
 * changed by the owner (or a reboot) and is left alone. Tried [SleepCycle.RESTORE_TRIES] times,
 * [SleepCycle.RESTORE_GAP_MS] apart; an entry that still can't be given back stays in the record.
 */
internal fun CycleRecord.restore(item: Item, change: Change, switch: Switch, pause: Pause, lines: MutableList<String>) =
    startRestore(item, change, switch, pause, lines)()

/**
 * The first command of [restore]. The function it returns does the rest: it waits for the change to show, and tries again.
 * The entry stays in the record until then.
 */
internal fun CycleRecord.startRestore(
    item: Item, change: Change, switch: Switch, pause: Pause, lines: MutableList<String>,
): () -> Unit {
    val on = change.earlier == ON
    fun changedSince(): Boolean {
        val now = switch.read()
        if (now == null || state(now) == change.setTo) return false
        remove(item)
        lines += "${item.label} already ${state(now)}"
        return true
    }
    if (changedSince()) return {}
    val firstSent = switch.send(on)
    return finish@{
        var sent = firstSent
        repeat(SleepCycle.RESTORE_TRIES) { attempt ->
            if (attempt > 0) {
                pause.ms(SleepCycle.RESTORE_GAP_MS)
                if (changedSince()) return@finish
                sent = switch.send(on)
            }
            if (sent && switch.took(on)) {
                remove(item)
                lines += "${item.label} back ${change.earlier}"
                return@finish
            }
        }
    }
}

/** Wi-Fi, Bluetooth, Battery Saver, location and background scanning on the Thor. */
class SleepSwitches(
    val wifi: Switch,
    val bluetooth: Switch,
    val batterySaver: Switch,
    val location: Switch? = null,
    val wifiScan: Switch? = null,
    val bluetoothScan: Switch? = null,
    val saverTheme: Switch? = null,
) {
    operator fun get(item: Item): Switch? = when (item) {
        Item.WIFI -> wifi
        Item.LOCATION -> location
        Item.WIFI_SCAN -> wifiScan
        Item.BLUETOOTH_SCAN -> bluetoothScan
        Item.SAVER_THEME -> saverTheme
        Item.BLUETOOTH -> bluetooth
        Item.BATTERY_SAVER -> batterySaver
        else -> null
    }

    companion object {
        @Suppress("DEPRECATION")
        fun android(context: Context, shell: RootExec = RootClient.shared, pause: Pause = Pause.REAL): SleepSwitches {
            val app = context.applicationContext
            val wifiManager = app.getSystemService(WifiManager::class.java)
            val bluetoothManager = app.getSystemService(BluetoothManager::class.java)
            val power = app.getSystemService(PowerManager::class.java)
            val locationManager = app.getSystemService(LocationManager::class.java)
            val bluetoothRead = {
                runCatching { bluetoothManager.adapter.isEnabled }.getOrNull()
                    ?: shell.readFlag("settings get global bluetooth_on")
            }
            return SleepSwitches(
                wifi = RootSwitch(shell, { wifiManager.isWifiEnabled }, {
                    "cmd wifi set-wifi-enabled ${if (it) "enabled" else "disabled"}"
                }, pause),
                bluetooth = RootSwitch(shell, bluetoothRead, {
                    "cmd bluetooth_manager ${if (it) "enable" else "disable"}"
                }, pause),
                batterySaver = RootSwitch(
                    shell, { power.isPowerSaveMode }, { "cmd power set-mode ${if (it) 1 else 0}" }, pause,
                    confirm = { shell.readFlag("settings get global low_power") },
                ),
                // `cmd location` (Android 12 on) goes through LocationManager, which tells apps; the setting is the fallback.
                location = RootSwitch(shell, { locationManager.isLocationEnabled }, {
                    "cmd location set-location-enabled $it || settings put secure location_mode ${if (it) 3 else 0}"
                }, pause),
                // Android keeps the Wi-Fi one in a store of its own; the global setting of that name is only a copy.
                wifiScan = RootSwitch(shell, { wifiManager.isScanAlwaysAvailable }, {
                    "cmd wifi set-scan-always-available ${if (it) "enabled" else "disabled"}"
                }, pause),
                bluetoothScan = RootSwitch(shell, { shell.readSetting(BLUETOOTH_SCAN) }, {
                    "settings put global $BLUETOOTH_SCAN ${if (it) 1 else 0}"
                }, pause),
                // Battery Saver makes Android dark, which rebuilds the apps that are open, the game included, and once
                // more at the wake. Values of the player's own in this setting are left alone: they read as unknown.
                saverTheme = RootSwitch(shell, {
                    when (shell.exec("echo =\$(settings get global $SAVER)").getOrNull()?.trim()) {
                        "=null" -> true
                        "=$SAVER_KEEPS_THEME" -> false
                        else -> null
                    }
                }, {
                    if (it) "settings delete global $SAVER" else "settings put global $SAVER $SAVER_KEEPS_THEME"
                }, pause),
            )
        }
    }
}
