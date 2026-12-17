package fi.voima.thor.panel.model

import kotlin.math.min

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
) {
    /** Maximum columns allowed for the current [fpsCard] and [toggleNames] combination. */
    val maxColumns: Int
        get() = when {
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
        get() = toggleNames || shownColumns < ICONS_ONLY_MIN_COLUMNS

    /** Maximum rows allowed for the current [readouts] and [namesShown] combination. */
    val maxRows: Int
        get() = when (readouts) {
            Readouts.FULL -> if (namesShown) 2 else 3
            Readouts.LINE -> 3
            Readouts.OFF -> if (namesShown) 3 else 4
        }

    /** Draw-time column count clamped to `[MIN_COLUMNS, maxColumns]`. */
    val shownColumns: Int
        get() = columns.coerceIn(MIN_COLUMNS, maxColumns)

    /** Draw-time row count clamped to `[MIN_ROWS, maxRows]`. */
    val shownRows: Int
        get() = rows.coerceIn(MIN_ROWS, maxRows)

    /** Whether the Mode page has at least one visible section. */
    val modePageShown: Boolean
        get() = displayModes || brightness || volume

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
