package fi.voima.thor.panel.model

import fi.voima.thor.core.Thor

/**
 * Normalized quick-toggle order, disabled set, and known-tile migration snapshot.
 *
 * Maps directly to the persisted CSV preferences `quick_tile_order`, `disabled_quick_tiles`,
 * and `known_quick_tiles`.
 */
data class TileOrderState(
    val order: List<String>,
    val disabled: Set<String>,
    val known: Set<String>,
    /** Tiles that start a new page even when the page before them has room. */
    val pageStarts: Set<String> = emptySet(),
) {
    /** Keys currently enabled in [order] order. */
    fun enabledKeys(supportedKeys: Set<String> = PanelTile.allKeys): List<String> =
        order.filter { it in supportedKeys && it !in disabled }

    /** Serialized CSV for `quick_tile_order`. */
    fun orderCsv(): String = TileOrder.toCsv(order)

    /** Serialized CSV for `disabled_quick_tiles`. */
    fun disabledCsv(): String = TileOrder.toCsv(disabled)

    /** Serialized CSV for `quick_tile_page_starts`. */
    fun pageStartsCsv(): String = TileOrder.toCsv(order.filter { it in pageStarts })

    /** Serialized CSV for `known_quick_tiles`. */
    fun knownCsv(): String = TileOrder.toCsv(known)
}

/**
 * Pure normalization, upgrade migration, and pagination rules for quick-toggle tiles.
 */
object TileOrder {
    const val KEY_ORDER: String = "quick_tile_order"
    const val KEY_DISABLED: String = "disabled_quick_tiles"
    const val KEY_KNOWN: String = "known_quick_tiles"

    /** Splits a comma-separated tile list into trimmed, non-blank, deduplicated keys. */
    fun parseCsv(csv: String?): List<String> {
        if (csv.isNullOrBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        for (part in csv.split(',')) {
            val trimmed = part.trim()
            if (trimmed.isNotEmpty()) {
                seen.add(trimmed)
            }
        }
        return seen.toList()
    }

    /** Joins tile keys into a canonical comma-separated string. */
    fun toCsv(keys: Iterable<String>): String = keys.joinToString(",")

    /**
     * Normalizes persisted CSV strings against the Thor tile catalogue and optional runtime
     * [supportedKeys] (e.g. omitting power's tiles while another power app is installed).
     *
     * Guarantees:
     * 1. [TileOrderState.order] has no duplicates, preserves user ordering for existing keys, and
     *    appends any missing built-in tiles in enum order.
     * 2. On upgrade (when [knownCsv] is non-null), any newly introduced tile with
     *    `defaultOn == false` is automatically added to [TileOrderState.disabled] so upgrades do
     *    not silently enable new opt-in tiles.
     * 3. At least one tile in [supportedKeys] remains enabled whenever [supportedKeys] is non-empty.
     */
    fun normalize(
        orderCsv: String?,
        disabledCsv: String?,
        knownCsv: String?,
        supportedKeys: Set<String> = PanelTile.allKeys,
        extraSupportedKeys: Set<String> = emptySet(),
        pageStartsCsv: String? = null,
    ): TileOrderState {
        val allSupported = LinkedHashSet<String>(supportedKeys.size + extraSupportedKeys.size).apply {
            addAll(supportedKeys)
            addAll(extraSupportedKeys)
        }
        val knownRecognized = PanelTile.allKeys + extraSupportedKeys

        // 1. Order: keep recognized keys in saved order, then append any missing catalogue/extra keys.
        val normalizedOrder = LinkedHashSet<String>()
        for (key in parseCsv(orderCsv)) {
            if (key in knownRecognized) {
                normalizedOrder.add(key)
            }
        }
        for (tile in PanelTile.entries) {
            normalizedOrder.add(tile.key)
        }
        for (extra in extraSupportedKeys) {
            normalizedOrder.add(extra)
        }

        // 2. Disabled + upgrade migration via known_quick_tiles.
        val normalizedDisabled = LinkedHashSet<String>()
        if (disabledCsv == null) {
            // A device with a short list of tiles starts with all of them.
            normalizedDisabled.addAll(PanelTile.defaultDisabledKeys - Thor.profile.tiles.orEmpty().map { it.key }.toSet())
        } else {
            for (key in parseCsv(disabledCsv)) {
                if (key in knownRecognized) {
                    normalizedDisabled.add(key)
                }
            }
        }

        val previousKnown = if (knownCsv == null) null else parseCsv(knownCsv).toSet()
        if (previousKnown != null) {
            for (tile in PanelTile.entries) {
                if (tile.key !in previousKnown && !tile.defaultOn) {
                    normalizedDisabled.add(tile.key)
                }
            }
        }

        val updatedKnown = LinkedHashSet<String>().apply {
            if (previousKnown != null) {
                addAll(previousKnown.filter { it in knownRecognized })
            }
            addAll(PanelTile.allKeys)
        }

        // 3. Enforce invariant: at least 1 supported tile stays enabled.
        val orderedList = normalizedOrder.toList()
        ensureAtLeastOneEnabled(orderedList, normalizedDisabled, allSupported)

        return TileOrderState(
            order = orderedList,
            disabled = normalizedDisabled.toSet(),
            known = updatedKnown.toSet(),
            pageStarts = parseCsv(pageStartsCsv).filterTo(LinkedHashSet()) { it in knownRecognized },
        )
    }

    /**
     * Enables or disables [key] while preserving the at-least-one-supported-tile-enabled invariant.
     */
    fun toggleEnabled(
        state: TileOrderState,
        key: String,
        enabled: Boolean,
        supportedKeys: Set<String> = PanelTile.allKeys,
    ): TileOrderState {
        if (key !in state.order) return state
        val nextDisabled = LinkedHashSet(state.disabled)
        if (enabled) {
            nextDisabled.remove(key)
        } else {
            val currentlyEnabledSupported = state.order.count { it in supportedKeys && it !in nextDisabled }
            val isTargetSupportedAndEnabled = key in supportedKeys && key !in nextDisabled
            if (isTargetSupportedAndEnabled && currentlyEnabledSupported <= 1) {
                // Refuse to disable the last remaining enabled supported tile.
                return state
            }
            nextDisabled.add(key)
        }
        return state.copy(disabled = nextDisabled.toSet())
    }

    /** Puts a tile that isn't on the panel behind the others, so no tile the player knows moves for it. */
    fun addLast(state: TileOrderState, key: String): TileOrderState {
        if (key !in state.order || key !in state.disabled) return state
        return state.copy(order = state.order - key + key, disabled = state.disabled - key, pageStarts = state.pageStarts - key)
    }

    /** Place at a final visible index without disturbing hidden keys relative to other unaffected keys. */
    fun place(state: TileOrderState, key: String, index: Int, supported: Set<String>): TileOrderState {
        if (key !in supported || key !in state.order) return state
        val enabled = state.copy(disabled = state.disabled - key)
        val active = enabled.enabledKeys(supported)
        val anchor = active[index.coerceIn(0, active.lastIndex)]
        return move(enabled, state.order.indexOf(key), state.order.indexOf(anchor))
    }

    /** Moves a tile within [TileOrderState.order] from [fromIndex] to [toIndex]. */
    fun move(state: TileOrderState, fromIndex: Int, toIndex: Int): TileOrderState {
        if (fromIndex == toIndex) return state
        if (fromIndex !in state.order.indices || toIndex !in state.order.indices) return state
        val mutable = state.order.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return state.copy(order = mutable.toList())
    }

    /**
     * Returns the visible tiles for the Settings carousel given current [dualScreenMode] and
     * [availableKeys]. Hides `dualScreenOnly` tiles (such as `focus_lock`) in single-screen modes.
     */
    fun visibleTiles(
        state: TileOrderState,
        dualScreenMode: Boolean,
        availableKeys: Set<String> = PanelTile.allKeys,
    ): List<String> = state.order.filter { key ->
        if (key !in availableKeys || key in state.disabled) return@filter false
        val tile = PanelTile.fromKey(key)
        if (tile != null && tile.dualScreenOnly && !dualScreenMode) return@filter false
        true
    }

    /**
     * The [visible] tiles in pages of at most [perPage]. A page starts where the last one is full or at one of
     * [TileOrderState.pageStarts]; when that tile isn't shown now, at the next one that is.
     */
    fun pages(state: TileOrderState, visible: List<String>, perPage: Int): List<List<String>> {
        val shown = visible.toSet()
        val out = mutableListOf(mutableListOf<String>())
        var start = false
        for (key in state.order) {
            if (key in state.pageStarts && key !in state.disabled) start = true
            if (key !in shown) continue
            if (out.last().isNotEmpty() && (start || out.last().size >= perPage.coerceAtLeast(1))) out += mutableListOf<String>()
            start = false
            out.last() += key
        }
        return out
    }

    /**
     * [state] with exactly the tiles of [pages] on the panel, of the [visible] ones. Tiles that aren't shown now, such as
     * one that needs both screens, keep their setting and follow behind. A page that is full needs no mark for the next.
     */
    fun withPages(state: TileOrderState, pages: List<List<String>>, visible: Set<String>, perPage: Int): TileOrderState {
        val filled = pages.filter { it.isNotEmpty() }
        val placed = filled.flatten()
        if (placed.isEmpty()) return state
        val starts = filled.zipWithNext { a, b -> b.first().takeIf { a.size < perPage } }.filterNotNull().toSet()
        return state.copy(
            order = placed + state.order.filter { it !in placed },
            disabled = state.disabled - placed.toSet() + (visible - placed.toSet()),
            pageStarts = starts,
        )
    }

    /** Number of carousel pages needed for [tileCount] tiles at [perPage] tiles per page (minimum 1). */
    fun pageCount(tileCount: Int, perPage: Int): Int {
        if (tileCount <= 0 || perPage <= 0) return 1
        return (tileCount + perPage - 1) / perPage
    }

    /** Clamps a remembered page index safely into `0 until pageCount`. */
    fun clampPage(page: Int, pageCount: Int): Int =
        if (pageCount <= 1) 0 else page.coerceIn(0, pageCount - 1)

    private fun ensureAtLeastOneEnabled(
        order: List<String>,
        disabled: MutableSet<String>,
        supportedKeys: Set<String>,
    ) {
        if (supportedKeys.isEmpty()) return
        val hasEnabled = order.any { it in supportedKeys && it !in disabled }
        if (hasEnabled) return

        val candidate = order.firstOrNull { key ->
            key in supportedKeys && PanelTile.fromKey(key)?.defaultOn == true
        } ?: order.firstOrNull { it in supportedKeys }

        if (candidate != null) {
            disabled.remove(candidate)
        }
    }
}
