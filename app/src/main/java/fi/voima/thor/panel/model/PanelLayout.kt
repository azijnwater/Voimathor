package fi.voima.thor.panel.model

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import kotlin.math.min
import kotlin.math.roundToInt

/** Telemetry readout density on the bottom-screen Settings page. */
enum class Readouts {
    FULL,
    LINE,
    OFF,
    ;

    companion object {
        fun fromName(value: String?): Readouts =
            entries.firstOrNull { it.name == value } ?: FULL
    }
}

/** Initial bottom-screen panel tab when "remember last tab" is off. */
enum class StartPage {
    MODE,
    SETTINGS,
    ;

    companion object {
        fun fromName(value: String?): StartPage =
            entries.firstOrNull { it.name == value } ?: SETTINGS
    }
}

/** Something inside a part that can be turned off on its own. */
enum class PanelDetail(val key: String, val part: PanelPart, @StringRes private val titleRes: Int) {
    RATE("rate", PanelPart.FPS, R.string.x60_120_hz),
    CPU("cpu", PanelPart.GAUGES, R.string.cpu),
    GPU("gpu", PanelPart.GAUGES, R.string.gpu),
    POWER("power", PanelPart.GAUGES, R.string.power),
    RAM("ram", PanelPart.GAUGES, R.string.ram),
    BRIGHTNESS_DUAL("brightness_dual", PanelPart.BRIGHTNESS, R.string.both_screens),
    BRIGHTNESS_TOP("brightness_top", PanelPart.BRIGHTNESS, R.string.top_screen),
    BRIGHTNESS_BOTTOM("brightness_bottom", PanelPart.BRIGHTNESS, R.string.bottom_screen),
    VOLUME_DUAL("volume_dual", PanelPart.VOLUME, R.string.both_screens),
    VOLUME_TOP("volume_top", PanelPart.VOLUME, R.string.top_screen),
    VOLUME_BOTTOM("volume_bottom", PanelPart.VOLUME, R.string.bottom_screen),
    ;

    val title: String get() = str(titleRes)
}

/**
 * Persisted layout configuration for the Thor bottom-screen panel (`voima_panel_layout`).
 *
 * Raw [columns] and [rows] are preserved as chosen by the user; draw-time bounds are enforced
 * through [shownColumns] and [shownRows] so toggling the FPS card, labels, or readouts does not
 * destructively overwrite the user's preferred grid size.
 */
data class PanelLayout(
    val columns: Int = DEFAULT_COLUMNS,
    val rows: Int = DEFAULT_ROWS,
    val toggleNames: Boolean = true,
    val fpsCard: Boolean = true,
    val readouts: Readouts = Readouts.FULL,
    val displayModes: Boolean = true,
    val brightness: Boolean = true,
    val volume: Boolean = true,
    val startPage: StartPage = StartPage.SETTINGS,
    /**
     * Where the player put each part: the Mode page, then the Settings page. Null until something was moved. The fields
     * above then say what is shown, at the places [PanelGrid.fixed] gives; [withPages] keeps them in step, because
     * versions from before this one read only them.
     */
    val pages: List<PartPage>? = null,
    /** What the player turned off inside parts, by [PanelDetail.key]. */
    val hidden: Set<String> = emptySet(),
) {
    /** The parts on each page, the Mode page first. */
    val parts: List<PartPage> by lazy(LazyThreadSafetyMode.PUBLICATION) { pages ?: PanelGrid.fixed(this) }

    fun pageOf(part: PanelPart): Int? = parts.indexOfFirst { page -> page.any { it.part == part } }.takeIf { it >= 0 }

    operator fun contains(part: PanelPart): Boolean = pageOf(part) != null

    fun placed(part: PanelPart): PlacedPart? = parts.firstNotNullOfOrNull { page -> page.firstOrNull { it.part == part } }

    fun shows(detail: PanelDetail): Boolean = detail.key !in hidden

    /** Moves the parts to [next]. The tile grid keeps its tiles at about the same size when their box changes. */
    fun withPages(next: List<PartPage>): PanelLayout {
        val was = placed(PanelPart.TILES)
        val moved = copy(
            pages = next,
            toggleNames = namesShown,
            fpsCard = next.any { page -> page.any { it.part == PanelPart.FPS } },
            readouts = next.flatten().map { it.part }.let { shown ->
                when {
                    PanelPart.GAUGES in shown || PanelPart.TEMP in shown || PanelPart.FAN in shown -> Readouts.FULL
                    PanelPart.LINE in shown -> Readouts.LINE
                    else -> Readouts.OFF
                }
            },
            displayModes = next.any { page -> page.any { it.part == PanelPart.SCREENS } },
            brightness = next.any { page -> page.any { it.part == PanelPart.BRIGHTNESS } },
            volume = next.any { page -> page.any { it.part == PanelPart.VOLUME } },
        )
        val now = moved.placed(PanelPart.TILES)
        if (was == null || now == null || was.w == now.w && was.h == now.h) return moved
        return moved.copy(
            columns = (shownColumns.toFloat() * now.w / was.w).roundToInt().coerceIn(1, moved.maxColumns),
            rows = (shownRows.toFloat() * now.h / was.h).roundToInt().coerceIn(1, moved.maxRows),
        )
    }

    /** Without [missing], with the other parts grown into their places. The same layout when none of them is in it. */
    fun without(missing: Set<PanelPart>): PanelLayout =
        if (missing.none { it in this }) this
        else withPages(parts.map { page -> PanelGrid.fillGaps(page.filterNot { it.part in missing }) })

    /** The most columns the tile box holds. */
    val maxColumns: Int
        get() = if (pages != null) (placed(PanelPart.TILES)?.w ?: 0) / 2 + (if (toggleNames) 1 else 2) else when {
            fpsCard && toggleNames -> 4
            fpsCard -> 5
            toggleNames -> 6
            else -> 7
        }

    /**
     * Whether tiles show their names. Icons-only tiles are hard to tell apart, so they are drawn only from
     * [ICONS_ONLY_MIN_COLUMNS] columns; below that names show even when [toggleNames] is off.
     */
    val namesShown: Boolean
        get() = toggleNames || pages == null && shownColumns < ICONS_ONLY_MIN_COLUMNS

    /** Maximum rows allowed for the current [readouts] and [namesShown] combination. */
    val maxRows: Int
        get() = if (pages != null) {
            (((placed(PanelPart.TILES)?.h ?: 0) + if (toggleNames) 0 else 2) / 3).coerceIn(1, 4)
        } else when (readouts) {
            Readouts.FULL -> if (namesShown) 2 else 3
            Readouts.LINE -> 3
            Readouts.OFF -> if (namesShown) 3 else 4
        }

    /** Draw-time column count clamped to `[MIN_COLUMNS, maxColumns]`. */
    val shownColumns: Int
        get() = columns.coerceIn(if (pages != null) 1 else MIN_COLUMNS, maxColumns)

    /** Draw-time row count clamped to `[MIN_ROWS, maxRows]`. */
    val shownRows: Int
        get() = rows.coerceIn(MIN_ROWS, maxRows)

    /** Whether the Mode page has at least one visible section. */
    val modePageShown: Boolean
        get() = parts[PanelGrid.MODE_PAGE].isNotEmpty()

    /** Number of quick-toggle tiles rendered per carousel page. */
    val perPage: Int
        get() = shownColumns * shownRows

    companion object {
        const val MIN_COLUMNS: Int = 3
        const val ICONS_ONLY_MIN_COLUMNS: Int = 5
        const val MIN_ROWS: Int = 1
        const val DEFAULT_COLUMNS: Int = 4
        const val DEFAULT_ROWS: Int = 2

        const val MIN_TILE_SCALE: Float = 0.60f
        const val MAX_TILE_SCALE: Float = 1.25f
        const val MAX_TEXT_SCALE: Float = 1.10f
        const val CELL_HEIGHT_FIT_RATIO: Float = 0.92f
        const val CELL_WIDTH_FIT_RATIO: Float = 0.80f

        /** Setup wizard preset: 4×2, names on, FPS card on, full readouts. */
        val STANDARD: PanelLayout = PanelLayout(
            columns = 4,
            rows = 2,
            toggleNames = true,
            fpsCard = true,
            readouts = Readouts.FULL,
        )

        /** Setup wizard preset: 6×3, names on, FPS card off, one-line readouts. */
        val MORE: PanelLayout = PanelLayout(
            columns = 6,
            rows = 3,
            toggleNames = true,
            fpsCard = false,
            readouts = Readouts.LINE,
        )

        /** Setup wizard preset: 7×4, names off, FPS card off, readouts off. */
        val MOST: PanelLayout = PanelLayout(
            columns = 7,
            rows = 4,
            toggleNames = false,
            fpsCard = false,
            readouts = Readouts.OFF,
        )

        /**
         * Base unscaled quick-toggle height in canonical dp before applying [tileScale].
         */
        fun baseTileHeight(
            topGap: Float,
            qsTileSize: Float,
            showLabels: Boolean,
            qsLabelTopGap: Float = 0f,
            qsTitleHeight: Float = 0f,
        ): Float = topGap + qsTileSize + if (showLabels) qsLabelTopGap + qsTitleHeight else 0f

        /**
         * Dynamic quick-toggle scale factor for a grid cell of `(cellW, cellH)` and unscaled tile
         * bounds `(tileW, tileH)`:
         * `min(cellH * 0.92 / tileH, cellW * 0.80 / tileW).coerceIn(0.60, 1.25)`.
         */
        fun tileScale(
            cellW: Float,
            cellH: Float,
            tileW: Float,
            tileH: Float,
        ): Float {
            if (tileW <= 0f || tileH <= 0f || cellW <= 0f || cellH <= 0f) {
                return MIN_TILE_SCALE
            }
            val heightRatio = (cellH * CELL_HEIGHT_FIT_RATIO) / tileH
            val widthRatio = (cellW * CELL_WIDTH_FIT_RATIO) / tileW
            return min(heightRatio, widthRatio).coerceIn(MIN_TILE_SCALE, MAX_TILE_SCALE)
        }

        /** Label text scale derived from [tileScale], capped at `1.10`. */
        fun textScale(tileScale: Float): Float = min(tileScale, MAX_TEXT_SCALE)

        /** Convenience overload computing [textScale] directly from cell and tile dimensions. */
        fun textScale(
            cellW: Float,
            cellH: Float,
            tileW: Float,
            tileH: Float,
        ): Float = textScale(tileScale(cellW, cellH, tileW, tileH))
    }
}
