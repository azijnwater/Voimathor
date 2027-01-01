package fi.voima.thor.panel.keyboard

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.panel.keyboard.KeyboardLayouts.EDGE
import fi.voima.thor.panel.keyboard.KeyboardLayouts.ROWS_TOP
import fi.voima.thor.panel.keyboard.KeyboardLayouts.ROW_HEIGHT
import fi.voima.thor.panel.keyboard.KeyboardLayouts.STRIP_ABOVE

/** Where Type's keys sit over the signs along the lower edge. */
enum class KeyPlace(val id: String, @StringRes private val labelRes: Int, internal val fit: KeyFit) {
    /** As [KeyboardLayouts] draws them: between the sticks, where the thumbs rest. */
    MIDDLE("middle", R.string.keys_in_the_middle, KeyFit(ROWS_TOP, ROWS_TOP + 4 * ROW_HEIGHT)),
    BOTTOM("bottom", R.string.keys_at_the_bottom, KeyFit(KEYS_BOTTOM - 4 * ROW_HEIGHT, KEYS_BOTTOM)),
    FULL("full", R.string.keys_on_the_whole_screen, KeyFit(STRIP_ABOVE + 4f, KEYS_BOTTOM)),
    ;

    val label: String get() = str(labelRes)

    companion object {
        fun fromId(id: String?): KeyPlace = entries.firstOrNull { it.id == id } ?: MIDDLE
    }
}

private const val KEYS_BOTTOM = 996f

/** Puts Type's four rows between [rowsTop] and [bottom], with everything over them as high as ever. */
internal data class KeyFit(val rowsTop: Float, val bottom: Float) {
    private val stretch = (bottom - rowsTop) / (4 * ROW_HEIGHT)

    private fun y(y: Float) = rowsTop + (y - ROWS_TOP) * if (y < ROWS_TOP) 1f else stretch

    fun of(layout: KeyboardLayout) = KeyboardLayout(
        layout.bar,
        layout.keys.map { k -> k.copy(y = y(k.y), h = if (k.y < ROWS_TOP) k.h else k.h * stretch) },
        surfaces = layout.surfaces.map { s -> s.copy(y = y(s.y), h = if (s.y < ROWS_TOP) s.h else s.h * stretch) },
        inRows = true,
    )

    /** As [KeyboardLayouts.emojiGrid]. */
    val emojiGrid: FloatArray get() = floatArrayOf(EDGE, rowsTop, KeyboardLayouts.WIDTH - EDGE, y(ROWS_TOP + 3 * ROW_HEIGHT))

    companion object {
        /** Where the typed line ends that shows over the keys while they cover the app. */
        const val LINE_BOTTOM = 112f

        /** For a field on the bottom screen, on [height] units of it. */
        fun overTheApp(height: Float) = KeyFit(LINE_BOTTOM + STRIP_ABOVE, height - EDGE)
    }
}
