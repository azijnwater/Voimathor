package fi.voima.thor.panel.model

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
) {
    /** Keys currently enabled in [order] order. */
    fun enabledKeys(supportedKeys: Set<String> = PanelTile.allKeys): List<String> =
        order.filter { it in supportedKeys && it !in disabled }

    /** Serialized CSV for `quick_tile_order`. */
    fun orderCsv(): String = TileOrder.toCsv(order)

    /** Serialized CSV for `disabled_quick_tiles`. */
    fun disabledCsv(): String = TileOrder.toCsv(disabled)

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
            normalizedDisabled.addAll(PanelTile.defaultDisabledKeys)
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
