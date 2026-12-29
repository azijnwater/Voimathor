package fi.voima.thor.duo

import android.os.SystemClock
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What happened when the panel was tried, for the report. Accumulates across opens until the app closes. */
data class PanelTrial(
    val opens: Int = 0,
    val asked: Int? = null,
    val shownOn: Int? = null,
    val window: String? = null,
    val refused: String? = null,
    val taps: Int = 0,
    val minX: Int? = null,
    val maxX: Int? = null,
    val minY: Int? = null,
    val maxY: Int? = null,
    val recentTouches: List<String> = emptyList(),
    val tileActions: Int = 0,
    val brightness: Int? = null,
    val brightnessOnlyBottom: Boolean? = null,
    val gameKeptRunning: Boolean? = null,
    val gameKeptController: Boolean? = null,
    val volume: Int? = null,
    val focusEvents: List<String> = emptyList(),
    val buttonBroadcasts: List<String> = emptyList(),
    val lidEvents: List<String> = emptyList(),
    val gamepadKeys: List<String> = emptyList(),
    val gamepadAxes: Map<String, Pair<Float, Float>> = emptyMap(),
) {
    fun lines(): List<String> = when {
        asked == null -> listOf("Not tried yet")
        refused != null && shownOn == null -> listOf("Asked for screen $asked, Android refused: $refused")
        shownOn == null -> listOf("Asked for screen $asked, the panel never showed")
        else -> buildList {
            add("Asked for screen $asked, shown on screen $shownOn (opened $opens time(s))")
            window?.let { add("Window: $it") }
            val bounds = if (minX != null && maxX != null && minY != null && maxY != null) " (x $minX..$maxX, y $minY..$maxY)" else ""
            add("Touches on the panel: $taps$bounds, control actions: $tileActions")
            if (recentTouches.isNotEmpty()) add("Touch samples: ${recentTouches.joinToString("; ")}")
            brightness?.let { add("Brightness slider moved to $it%") }
            add("Brightness slider changed only bottom screen: ${yesNo(brightnessOnlyBottom)}")
            add("Game on top kept running while touching panel: ${yesNo(gameKeptRunning)}")
            add("Game kept controller after touching panel: ${yesNo(gameKeptController)}")
            volume?.let { add("Volume slider moved to $it%") }
            if (focusEvents.isNotEmpty()) add("Window focus & overlays: ${focusEvents.joinToString("; ")}")
            if (buttonBroadcasts.isNotEmpty()) add("Bottom-screen button broadcasts: ${buttonBroadcasts.joinToString("; ")}")
            if (lidEvents.isNotEmpty()) add("Lid / hall events: ${lidEvents.joinToString("; ")}")
            if (gamepadKeys.isNotEmpty()) add("Gamepad keys while panel open: ${gamepadKeys.joinToString("; ")}")
            if (gamepadAxes.isNotEmpty()) {
                val summary = gamepadAxes.entries.sortedBy { it.key }.joinToString(", ") { (k, v) ->
                    "$k ${String.format(Locale.US, "%.2f..%.2f", v.first, v.second)}"
                }
                add("Gamepad axes while panel open: $summary")
            }
        }
    }

    companion object {
        private const val MAX_TOUCHES = 10
        private const val MAX_EVENTS = 20
        private const val MAX_KEYS = 24
        private var openedAtMs = 0L

        val state = MutableStateFlow(PanelTrial())

        /** The panel while it is on screen. */
        val open = MutableStateFlow<DuoPanelActivity?>(null)

        /** Current panel style shared between DuoActivity and DuoPanelActivity. */
        val style = MutableStateFlow(PanelStyle.VOIMA)

        /** Current panel font shared between DuoActivity and DuoPanelActivity. */
        val font = MutableStateFlow(PanelFont.DEFAULT)

        private fun elapsedTag(): String {
            val base = openedAtMs
            if (base == 0L) return "+0s"
            return "+${((SystemClock.elapsedRealtime() - base) / 1000L).coerceAtLeast(0L)}s"
        }

        /** Records an open attempt without wiping touches or events from earlier opens. */
        fun recordOpen(asked: Int, refused: String?) {
            if (openedAtMs == 0L) openedAtMs = SystemClock.elapsedRealtime()
            Timeline.add("panel", if (refused == null) "open requested on screen $asked" else "open refused on screen $asked: $refused")
            state.update {
                it.copy(
                    opens = if (refused == null) it.opens + 1 else it.opens,
                    asked = asked,
                    refused = refused,
                )
            }
        }

        fun recordShown(displayId: Int?, window: String) {
            Timeline.add("panel", "shown on screen $displayId ($window)")
            state.update { it.copy(shownOn = displayId, window = window) }
        }

        fun recordTouch(x: Int, y: Int, tool: String, deviceLabel: String) {
            state.update { cur ->
                val sample = "($x,$y) $tool [$deviceLabel]"
                val next = (cur.recentTouches + sample).takeLast(MAX_TOUCHES)
                cur.copy(
                    taps = cur.taps + 1,
                    minX = cur.minX?.let { minOf(it, x) } ?: x,
                    maxX = cur.maxX?.let { maxOf(it, x) } ?: x,
                    minY = cur.minY?.let { minOf(it, y) } ?: y,
                    maxY = cur.maxY?.let { maxOf(it, y) } ?: y,
                    recentTouches = next,
                )
            }
        }

        fun recordTileAction() {
            state.update { it.copy(tileActions = it.tileActions + 1) }
        }

        fun recordFocus(event: String) {
            Timeline.add("focus", event)
            state.update { cur ->
                if (cur.focusEvents.size >= MAX_EVENTS) cur
                else cur.copy(focusEvents = cur.focusEvents + "${elapsedTag()}: $event")
            }
        }

        fun recordBroadcast(summary: String) {
            Timeline.add("broadcast", summary)
            state.update { cur ->
                if (cur.buttonBroadcasts.size >= MAX_EVENTS) cur
                else cur.copy(buttonBroadcasts = cur.buttonBroadcasts + "${elapsedTag()}: $summary")
            }
        }

        fun recordLid(summary: String) {
            Timeline.add("lid", summary)
            state.update { cur ->
                if (cur.lidEvents.size >= MAX_EVENTS) cur
                else cur.copy(lidEvents = cur.lidEvents + "${elapsedTag()}: $summary")
            }
        }

        fun recordGamepadKey(summary: String) {
            Timeline.add("key", summary)
            state.update { cur ->
                if (cur.gamepadKeys.size >= MAX_KEYS) cur
                else cur.copy(gamepadKeys = cur.gamepadKeys + "${elapsedTag()}: $summary")
            }
        }

        fun recordGamepadAxis(axis: String, value: Float) {
            state.update { cur ->
                val prev = cur.gamepadAxes[axis]
                val next = if (prev == null) value to value else minOf(prev.first, value) to maxOf(prev.second, value)
                if (prev == next) cur else cur.copy(gamepadAxes = cur.gamepadAxes + (axis to next))
            }
        }

        fun setBrightnessOnlyBottom(onlyBottom: Boolean) {
            state.update { it.copy(brightnessOnlyBottom = onlyBottom) }
        }

        fun setGameKeptRunning(kept: Boolean) {
            state.update { it.copy(gameKeptRunning = kept) }
        }

        fun setGameKeptController(kept: Boolean) {
            state.update { it.copy(gameKeptController = kept) }
        }

        internal fun yesNo(v: Boolean?): String = when (v) {
            true -> "yes"
            false -> "no"
            null -> "not answered"
        }
    }
}
