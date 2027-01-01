package fi.voima.thor.power.store

import fi.voima.thor.core.str
import android.content.Context
import android.content.SharedPreferences
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Power's own store, the SharedPreferences file `voima_power`: every setting, the per-game entries and saved setups
 * (JSON strings), and the ledger. Setters only store; applying is the engine's job.
 */
class PowerStore(private val prefs: SharedPreferences) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<PowerSettings> = _state.asStateFlow()
    val value: PowerSettings get() = _state.value

    @Volatile var ledger: Ledger = PowerJson.ledger(prefs.getString(K_LEDGER, null))
        private set

    /** The state has a value that isn't in the file yet; the next save takes it along. */
    private var unsaved = false

    @Synchronized fun update(save: Boolean = true, transform: (PowerSettings) -> PowerSettings) {
        val next = transform(_state.value).normalized()
        if (next == _state.value && !(save && unsaved)) return
        if (save) write(next)
        unsaved = !save
        _state.value = next
    }

    fun setManage(on: Boolean) = update { it.copy(manage = on) }
    fun setMode(mode: PowerMode) = update { it.copy(mode = mode) }
    fun setMaxGpuTop(on: Boolean) = update { it.copy(maxGpuTop = on) }
    fun setModesShown(modes: Set<PowerMode>) = update { it.copy(modesShown = modes) }
    fun setFrameShare(share: FrameShare) = update { it.copy(frameShare = share) }
    fun setPriority(priority: Priority) = update { it.copy(priority = priority) }
    fun setPark(on: Boolean) = update { it.copy(park = on) }
    fun setWattLimit(watts: Int) = update { it.copy(wattLimit = watts) }
    fun setCustomLimits(limits: Limits) = update { it.copy(customLimits = limits) }
    fun setCustomCpu(policy: Int, khz: Int) = update { it.copy(customLimits = it.customLimits.copy(cpuKhz = it.customLimits.cpuKhz + (policy to khz))) }
    fun setCustomGpu(khz: Int?) = update { it.copy(customLimits = it.customLimits.copy(gpuKhz = khz)) }
    fun setCustomGovernor(governor: CustomGovernor) = update { it.copy(customGovernor = governor) }
    fun setLowerClocksAsleep(on: Boolean) = update { it.copy(lowerClocksAsleep = on) }
    fun setFanMode(mode: FanMode?) = update { it.copy(fanMode = mode, fanSliderOn = false) }
    fun setFanStyle(style: FanStyle) = update { it.copy(fanStyle = style, fanSliderOn = false) }
    fun setFanCurve(points: List<FanPoint>) = update { it.copy(fanCurve = points, fanSliderOn = false) }
    fun setFanShift(percent: Int) = update { it.copy(fanShift = percent, fanSliderOn = false) }
    fun setHoldTemp(tempC: Int) = update { it.copy(holdTempC = tempC, fanSliderOn = false) }
    fun setFanBatteryGuard(on: Boolean) = update { it.copy(fanBatteryGuard = on) }

    /** The panel's slider: Custom with a flat curve at [percent]; the value is kept for the slider. A drag's steps don't [save]. */
    fun setFanSlider(percent: Int, save: Boolean = true) =
        update(save) { it.copy(fanMode = FanMode.CUSTOM, fanSlider = percent, fanSliderOn = true, fanSliderUsed = true) }
    fun setShowThorsOwnFan(on: Boolean) = update { it.copy(showThorsOwnFan = on) }
    fun setPerGame(on: Boolean) = update { it.copy(perGame = on) }
    fun setBanner(on: Boolean) = update { it.copy(banner = on) }
    fun setOverlay(on: Boolean) = update { it.copy(overlay = on) }
    fun setOverlayElements(elements: Set<OverlayElement>) = update { it.copy(overlayElements = elements) }
    fun setOverlayLayout(layout: OverlayLayout) = update { it.copy(overlayLayout = layout) }
    fun setOverlaySize(percent: Int) = update { it.copy(overlaySize = percent) }
    fun setOverlayOpacity(percent: Int) = update { it.copy(overlayOpacity = percent) }
    fun setOverlayPosition(position: OverlayPosition?) = update { it.copy(overlayPosition = position) }
    fun setQuickMenu(on: Boolean) = update { it.copy(quickMenu = on) }
    fun setShortcut(codes: List<Int>) = update { it.copy(shortcut = codes) }

    /** Saves [game] over its package's entry; an entry with every field at Default is removed. A drag's steps don't [save]. */
    fun saveGame(game: GameSettings, save: Boolean = true) = update(save) {
        it.copy(
            games = it.games + (game.pkg to game),
            fanSliderUsed = it.fanSliderUsed || game.fanSpeed != null || game.fan == FanMode.CUSTOM,
        )
    }
    fun removeGame(pkg: String) = update { it.copy(games = it.games - pkg) }

    fun createSetup(name: String, limits: Limits): SavedSetup {
        val setup = SavedSetup(UUID.randomUUID().toString(), name, limits.cpuKhz, limits.gpuKhz)
        update { it.copy(setups = it.setups + setup) }
        return setup
    }

    fun updateSetup(setup: SavedSetup) = update { s -> s.copy(setups = s.setups.map { if (it.id == setup.id) setup else it }) }

    /** Also clears the selection and turns games that used it back to Default. */
    fun deleteSetup(id: String) = update { s -> s.copy(setups = s.setups.filterNot { it.id == id }) }
    fun deleteAllSetups() = update { it.copy(setups = emptyList()) }

    /** Null selects none; an id that isn't saved selects none. */
    fun selectSetup(id: String?) = update { it.copy(selectedSetup = id) }

    /** Changes the ledger and writes it to disk before returning, so it is saved before the change it records. */
    @Synchronized fun editLedger(transform: (Ledger) -> Ledger): Ledger {
        val next = transform(ledger)
        if (next != ledger) {
            prefs.edit().putString(K_LEDGER, PowerJson.ledger(next)).commit()
            ledger = next
        }
        return next
    }

    /** Clears persisted power settings and emits defaults immediately. The Quick Settings tile stays, and so does [tileAdded]. */
    @Synchronized fun reset(clearLedger: Boolean = true) {
        val keepLedger = if (!clearLedger && !ledger.isEmpty) ledger else null
        val keepTile = tileAdded
        val keepRate = rateHeld
        prefs.edit().clear().apply {
            if (keepTile) putBoolean(K_TILE_ADDED, true)
            if (keepRate) putBoolean(K_RATE_HELD, true)
            if (keepLedger != null) putString(K_LEDGER, PowerJson.ledger(keepLedger))
        }.commit()
        if (clearLedger) ledger = Ledger()
        unsaved = false
        _state.value = PowerSettings()
    }

    /**
     * Older builds saved the frame target as a share of the screen's rate now; it is a fixed rate now
     * ([fi.voima.thor.power.auto.FrameTarget]). Once, with the rate at hand, each saved target becomes the one with the
     * fps it ran at, so nothing changes. Waits for a readable rate; a store that never saved a target needs nothing.
     */
    @Synchronized fun migrateFrameTargets(screenHz: Int?) {
        if (prefs.getBoolean(K_FIXED_TARGETS, false)) return
        if (prefs.contains(K_FRAME_SHARE)) {
            if (screenHz == null) return
            fun move(share: FrameShare) = FrameTarget.fromScreenShare(share, screenHz)
            val s = _state.value
            val next = s.copy(
                frameShare = move(s.frameShare),
                games = s.games.mapValues { (_, g) -> g.share?.let { g.copy(share = move(it)) } ?: g },
            ).normalized()
            if (next != s) {
                write(next)
                _state.value = next
            }
        }
        prefs.edit().putBoolean(K_FIXED_TARGETS, true).apply()
    }

    /** Settings restored from a backup are already fixed rates, so [migrateFrameTargets] must not move them again. */
    @Synchronized fun markTargetsFixed() {
        prefs.edit().putBoolean(K_FIXED_TARGETS, true).apply()
    }

    private fun write(s: PowerSettings) {
        // A store's first write is in the fixed-target format; only a store an older build wrote needs moving.
        val fresh = !prefs.contains(K_FRAME_SHARE)
        prefs.edit()
            .apply { if (fresh) putBoolean(K_FIXED_TARGETS, true) }
            .putInt(K_SCHEMA, 1)
            .putBoolean("manage", s.manage)
            .putString("mode", s.mode.name)
            .putBoolean("max_gpu_top", s.maxGpuTop)
            .putString("modes_shown", s.modesShown.sorted().joinToString(",") { it.name })
            .putString(K_FRAME_SHARE, s.frameShare.name)
            .putString("priority", s.priority.name)
            .putBoolean("park", s.park)
            .putInt("watt_limit", s.wattLimit)
            .putString("custom_cpu", s.customLimits.cpuKhz.toSortedMap().entries.joinToString(",") { "${it.key}:${it.value}" })
            .putOrRemove("custom_gpu", s.customLimits.gpuKhz)
            .putString("custom_governor", s.customGovernor.name)
            .putString("selected_setup", s.selectedSetup)
            .putBoolean("lower_clocks_asleep", s.lowerClocksAsleep)
            .putOrRemove("fan_mode", s.fanMode?.value)
            .putString("fan_style", s.fanStyle.name)
            .putString("fan_curve", PowerJson.curve(s.fanCurve))
            .putInt("fan_shift", s.fanShift)
            .putInt("hold_temp", s.holdTempC)
            .putBoolean("fan_battery_guard", s.fanBatteryGuard)
            .putInt("fan_slider", s.fanSlider)
            .putBoolean("fan_slider_on", s.fanSliderOn)
            .putBoolean("fan_slider_used", s.fanSliderUsed)
            .putBoolean("show_thors_own_fan", s.showThorsOwnFan)
            .putBoolean("per_game", s.perGame)
            .putBoolean("banner", s.banner)
            .putBoolean("overlay", s.overlay)
            .putString("overlay_elements", s.overlayElements.joinToString(",") { it.name })
            .putString("overlay_layout", s.overlayLayout.name)
            .putInt("overlay_size", s.overlaySize)
            .putInt("overlay_opacity", s.overlayOpacity)
            .putOrRemove("overlay_x", s.overlayPosition?.x)
            .putOrRemove("overlay_y", s.overlayPosition?.y)
            .putBoolean("quick_menu", s.quickMenu)
            .putString("shortcut", s.shortcut.joinToString(","))
            .putString("games", PowerJson.games(s.games.values))
            .putString("setups", PowerJson.setups(s.setups))
            .apply()
    }

    private fun read(): PowerSettings {
        val d = PowerSettings()
        fun str(key: String) = prefs.getString(key, null)
        fun int(key: String) = if (prefs.contains(key)) prefs.getInt(key, 0) else null
        return PowerSettings(
            manage = prefs.getBoolean("manage", d.manage),
            mode = str("mode")?.let { enumOrNull<PowerMode>(it) } ?: d.mode,
            maxGpuTop = prefs.getBoolean("max_gpu_top", d.maxGpuTop),
            modesShown = str("modes_shown")?.split(',')?.mapNotNull { enumOrNull<PowerMode>(it) }?.toSet() ?: d.modesShown,
            frameShare = str(K_FRAME_SHARE)?.let { enumOrNull<FrameShare>(it) } ?: d.frameShare,
            priority = str("priority")?.let { enumOrNull<Priority>(it) } ?: d.priority,
            park = prefs.getBoolean("park", d.park),
            wattLimit = int("watt_limit") ?: d.wattLimit,
            customLimits = Limits(
                cpuKhz = str("custom_cpu").orEmpty().split(',').mapNotNull { pair ->
                    val id = pair.substringBefore(':').toIntOrNull()
                    val khz = pair.substringAfter(':', "").toIntOrNull()
                    if (id != null && khz != null) id to khz else null
                }.toMap(),
                gpuKhz = int("custom_gpu"),
            ),
            customGovernor = str("custom_governor")?.let { enumOrNull<CustomGovernor>(it) } ?: d.customGovernor,
            selectedSetup = str("selected_setup"),
            lowerClocksAsleep = prefs.getBoolean("lower_clocks_asleep", d.lowerClocksAsleep),
            fanMode = int("fan_mode")?.let { FanMode.of(it) },
            fanStyle = str("fan_style")?.let { enumOrNull<FanStyle>(it) } ?: d.fanStyle,
            fanCurve = str("fan_curve")?.let { PowerJson.curve(it) } ?: d.fanCurve,
            fanShift = int("fan_shift") ?: d.fanShift,
            holdTempC = int("hold_temp") ?: d.holdTempC,
            fanBatteryGuard = prefs.getBoolean("fan_battery_guard", d.fanBatteryGuard),
            fanSlider = int("fan_slider") ?: d.fanSlider,
            fanSliderOn = prefs.getBoolean("fan_slider_on", d.fanSliderOn),
            fanSliderUsed = prefs.getBoolean(
                "fan_slider_used",
                prefs.getBoolean("fan_slider_on", d.fanSliderOn) ||
                    int("fan_mode")?.let { FanMode.of(it) } == FanMode.CUSTOM ||
                    (int("fan_slider") ?: d.fanSlider) != d.fanSlider,
            ),
            showThorsOwnFan = prefs.getBoolean("show_thors_own_fan", d.showThorsOwnFan),
            perGame = prefs.getBoolean("per_game", d.perGame),
            banner = prefs.getBoolean("banner", d.banner),
            overlay = prefs.getBoolean("overlay", d.overlay),
            overlayElements = str("overlay_elements")?.split(',')?.mapNotNull { enumOrNull<OverlayElement>(it) }?.toSet()
                ?: d.overlayElements,
            overlayLayout = str("overlay_layout")?.let { enumOrNull<OverlayLayout>(it) } ?: d.overlayLayout,
            overlaySize = int("overlay_size") ?: d.overlaySize,
            overlayOpacity = int("overlay_opacity") ?: d.overlayOpacity,
            overlayPosition = int("overlay_x")?.let { x -> int("overlay_y")?.let { y -> OverlayPosition(x, y) } },
            quickMenu = prefs.getBoolean("quick_menu", d.quickMenu),
            shortcut = str("shortcut").orEmpty().split(',').mapNotNull { it.toIntOrNull() },
            games = PowerJson.games(str("games")).associateBy { it.pkg },
            setups = PowerJson.setups(str("setups")),
        ).normalized()
    }

    /** The Quick Settings tile is in the owner's tile set (the tile service hears when it is added or removed). */
    var tileAdded: Boolean
        get() = prefs.getBoolean(K_TILE_ADDED, false)
        set(value) {
            prefs.edit().putBoolean(K_TILE_ADDED, value).apply()
        }

    /** Left behind by an earlier build that was killed or updated while holding a per-game refresh rate. */
    var rateHeld: Boolean
        get() = prefs.getBoolean(K_RATE_HELD, false)
        set(value) {
            prefs.edit().putBoolean(K_RATE_HELD, value).commit()
        }

    /** f2fs `lifetime_write_kbytes` of /data when power first started after setup (the Device page's baseline). */
    var writesBaselineKb: Long?
        get() = if (prefs.contains(K_WRITES_BASELINE)) prefs.getLong(K_WRITES_BASELINE, 0) else null
        set(value) {
            prefs.edit().apply { if (value == null) remove(K_WRITES_BASELINE) else putLong(K_WRITES_BASELINE, value) }.apply()
        }

    private fun SharedPreferences.Editor.putOrRemove(key: String, value: Int?) =
        if (value == null) remove(key) else putInt(key, value)

    companion object {
        const val FILE = "voima_power"
        private const val K_FRAME_SHARE = "frame_share"
        /** True once the saved frame targets are fixed rates, not shares of the screen's rate. */
        private const val K_FIXED_TARGETS = "fixed_frame_targets"
        private const val K_SCHEMA = "schema"
        private const val K_LEDGER = "ledger"
        private const val K_TILE_ADDED = "tile_added"
        private const val K_RATE_HELD = "rate_held"
        private const val K_WRITES_BASELINE = "writes_baseline_kb"

        fun open(context: Context): PowerStore =
            PowerStore(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}
