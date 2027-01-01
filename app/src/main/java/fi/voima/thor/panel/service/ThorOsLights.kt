package fi.voima.thor.panel.service

import android.util.Log
import fi.voima.thor.R
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.str
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelDelegate
import fi.voima.thor.panel.host.LightsPanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** AYN's lighting HAL exposes each stick as a separate zone. */
internal class ThorOsLights(private val scope: CoroutineScope) : LightsPanelDelegate {
    private val service = "vendor.ayn.hardware.handheld.ILighting/default"
    private val colors = mapOf(0xff0000 to R.string.red, 0x00ff00 to R.string.green, 0x0088ff to R.string.blue, 0xffffff to R.string.white)
    private val chips get() = colors.map { (rgb, name) -> LightChip(rgb.toString(), str(name), LightDot(rgb, rgb)) }
    private val live = MutableStateFlow(LightsPanelState(str(R.string.stick_lights), Sticks.OFF, 60, LightDot(0x00a5b4, 0x00a5b4), chips, null))
    override val state = live
    override val messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private val mutex = Mutex()
    private val brightnessVersion = AtomicLong()
    /** What the sticks were last known to have, for when a change is refused and can't be read back either. */
    private var known = live.value

    private fun call(args: String): List<Int>? {
        val out = RootClient.shared.exec("service call $service $args").getOrNull() ?: return null
        if (!out.contains("Parcel(")) return null
        val words = Regex("[0-9a-fA-F]{8}").findAll(out.substringAfter("Parcel(").replace(Regex("0x[0-9a-fA-F]+:"), ""))
            .mapNotNull { it.value.toLongOrNull(16)?.toInt() }.toList()
        return words.takeIf { it.firstOrNull() == 0 }
    }

    private fun config(zone: Int): List<Int>? {
        val words = call("4 i32 $zone") ?: return null
        return if (words.size >= 6 && words[1] == 1 && words[2] >= 16) words.subList(3, 6) else null
    }

    private fun writeConfig(zone: Int, effect: Int, color: Int, brightness: Int): Boolean =
        call("5 i32 $zone i32 1 i32 16 i32 $effect i32 $color i32 $brightness") != null

    private fun read() {
        val enabled = call("2")?.getOrNull(1) ?: return
        val left = config(0) ?: return
        val right = config(1) ?: return
        val l = left[1] and 0xffffff
        val r = right[1] and 0xffffff
        known = LightsPanelState(
            str(R.string.stick_lights), if (enabled != 0) Sticks.BOTH else Sticks.OFF, left[2].coerceIn(0, 100),
            LightDot(l, r, left[0] == 3 || right[0] == 3), chips,
            l.takeIf { it in colors && l == r && left[0] == 1 }?.toString(),
        )
        live.value = known
    }

    fun start() {
        LightsPanelContract.install(this)
    }

    fun stop() {
        LightsPanelContract.uninstall(this)
    }

    /** The panel shows [next] at once; the reading after [block] corrects it. */
    private fun change(next: LightsPanelState, block: () -> Boolean) {
        live.value = next
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                if (runCatching(block).getOrDefault(false)) known = next
                else {
                    Log.w("ThorOsLights", "Lighting HAL request failed")
                    live.value = known
                    messages.tryEmit(str(R.string.couldnt_change_stick_lights))
                }
                read()
            }
        }
    }

    override fun refresh() {
        scope.launch(Dispatchers.IO) { mutex.withLock { read() } }
    }
    override fun setSticks(sticks: Sticks) = setSticks(sticks != Sticks.OFF)
    override fun setSticks(on: Boolean) = change(live.value.copy(sticks = if (on) Sticks.BOTH else Sticks.OFF)) { call("3 i32 ${if (on) 1 else 0}") != null }

    /** Nothing follows the lights while the panel is closed, so it asks before it decides. */
    override fun toggleSticks(say: (Boolean) -> Unit) {
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                val on = call("2")?.getOrNull(1)?.let { it == 0 }
                if (on != null && call("3 i32 ${if (on) 1 else 0}") != null) say(on)
                else messages.tryEmit(str(R.string.couldnt_change_stick_lights))
                read()
            }
        }
    }

    override fun setBrightness(percent: Int) {
        val value = percent.coerceIn(0, 100)
        val version = brightnessVersion.incrementAndGet()
        live.update { it.copy(brightness = value) }
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                // Each step of a drag takes several root calls, so only the newest runs.
                if (version != brightnessVersion.get()) return@withLock
                val left = config(0)
                val right = config(1)
                if (left == null || right == null || !writeConfig(0, left[0], left[1], value) || !writeConfig(1, right[0], right[1], value)) {
                    if (version == brightnessVersion.get()) live.update { it.copy(brightness = known.brightness) }
                    messages.tryEmit(str(R.string.couldnt_change_stick_lights))
                } else known = known.copy(brightness = value)
                if (version == brightnessVersion.get()) read()
            }
        }
    }

    override fun pick(chipId: String) {
        val color = chipId.toIntOrNull()?.takeIf { it in colors } ?: return
        val now = live.value
        change(now.copy(preview = LightDot(color, color), selectedId = chipId)) {
            writeConfig(0, 1, color, now.brightness) && writeConfig(1, 1, color, now.brightness)
        }
    }

    // Without the state's colours the panel has no picker to call these.
    override fun setSameColour(same: Boolean) = Unit
    override fun pickColour(right: Boolean, colour: Rgb) = Unit
}
