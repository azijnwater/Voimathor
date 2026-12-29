package fi.voima.thor.panel.service

import android.util.Log
import fi.voima.thor.R
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.str
import fi.voima.thor.panel.host.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** AYN's lighting HAL exposes each stick as a separate zone. */
internal class ThorOsLights(private val scope: CoroutineScope) : LightsPanelDelegate {
    private val service = "vendor.ayn.hardware.handheld.ILighting/default"
    private val colors = listOf(0xff0000, 0x00ff00, 0x0088ff, 0xffffff)
    private val chips = colors.map { rgb ->
        LightChip(rgb.toString(), "#%06X".format(rgb), LightDot(rgb, rgb))
    }
    private val live = MutableStateFlow(LightsPanelState("Stick lights", false, 60, LightDot(0x00a5b4, 0x00a5b4), chips, null))
    override val state = live
    override val messages = emptyFlow<String>()
    private val mutex = Mutex()
    private var poll: Job? = null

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
        live.value = LightsPanelState(
            str(R.string.stick_lights), enabled != 0, left[2].coerceIn(0, 100),
            LightDot(l, r, left[0] == 3 || right[0] == 3), chips,
            colors.indexOf(l).takeIf { it >= 0 && l == r && left[0] == 1 }?.let { colors[it].toString() },
        )
    }

    fun start() {
        LightsPanelContract.install(this)
        poll = scope.launch(Dispatchers.IO) {
            while (isActive) {
                mutex.withLock { read() }
                delay(15000)
            }
        }
    }

    fun stop() {
        poll?.cancel()
        LightsPanelContract.uninstall(this)
    }

    private fun change(block: () -> Boolean) {
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                if (!runCatching(block).getOrDefault(false)) Log.w("ThorOsLights", "Lighting HAL request failed")
                read()
            }
        }
    }

    override fun refresh() = change { true }
    override fun setSticks(on: Boolean) = change { call("3 i32 ${if (on) 1 else 0}") != null }
    override fun setBrightness(percent: Int) = change {
        val left = config(0)
        val right = config(1)
        left != null && right != null &&
            writeConfig(0, left[0], left[1], percent.coerceIn(0, 100)) &&
            writeConfig(1, right[0], right[1], percent.coerceIn(0, 100))
    }
    override fun pick(chipId: String) = change {
        val color = chipId.toIntOrNull()
        val brightness = live.value.brightness
        color != null && color in colors &&
            writeConfig(0, 1, color, brightness) && writeConfig(1, 1, color, brightness)
    }
}
