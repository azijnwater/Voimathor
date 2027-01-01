package fi.voima.thor.panel.controls

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import fi.voima.thor.panel.model.MinimizeTarget
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.model.TileOrderState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Direct-Boot-safe settings store for the Voimathor bottom-screen panel.
 *
 * - While the user is unlocked (`isUserUnlocked() == true`), reads and writes target credential-encrypted
 *   (CE) [SharedPreferences] and every mutation is mirrored to device-protected (DE) storage.
 * - While locked (Direct Boot), reads and writes target DE storage and record modified keys in a dirty set.
 * - On the first unlocked access (or [onUserUnlocked]), dirty DE keys are merged into CE, the dirty flag
 *   is cleared, and CE is mirrored back to DE.
 * - Provides a single-threaded IO executor/dispatcher so background writes execute strictly in order.
 */
class PanelPrefs(
    private val ceProvider: () -> SharedPreferences,
    private val deProvider: () -> SharedPreferences,
    private val isUserUnlocked: () -> Boolean,
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "voima-panel-prefs-io").apply { isDaemon = true }
    },
) {
    private val lock = Any()

    /** Single-threaded coroutine dispatcher for serialized background preference & system writes. */
    val writeDispatcher: CoroutineDispatcher = ioExecutor.asCoroutineDispatcher()

    private val _revision = MutableStateFlow(0L)
    /** Increments on every mutation so observers can react to changes in-process. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private val _uiRevision = MutableStateFlow(0L)
    /** Increments on preference mutations that affect the panel's rendered UI state. */
    internal val uiRevision: StateFlow<Long> = _uiRevision.asStateFlow()

    private var tileOrderRevision: Long = 0L
    private var tileOrderCacheRevision: Long = -1L
    private var tileOrderCachePrefs: SharedPreferences? = null
    private var tileOrderCacheSupported: Set<String>? = null
    private var tileOrderCacheState: TileOrderState? = null

    constructor(context: Context) : this(AndroidStores(context.applicationContext))

    private constructor(stores: AndroidStores) : this(
        ceProvider = { stores.ce },
        deProvider = { stores.de },
        isUserUnlocked = stores::isUserUnlocked,
    )

    /** Android's stores, looked up once: a panel redraw reads about 30 settings on the main thread. */
    private class AndroidStores(private val app: Context) {
        val ce: SharedPreferences by lazy { app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
        val de: SharedPreferences by lazy {
            app.createDeviceProtectedStorageContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        /** The first unlock lasts until a reboot, so only the locked answer is asked again. */
        @Volatile private var unlocked = false

        fun isUserUnlocked(): Boolean {
            if (!unlocked) {
                unlocked = runCatching { app.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true }
                    .getOrDefault(false)
            }
            return unlocked
        }
    }

    /** Schedules [block] on the single-threaded IO writer. */
    fun writeAsync(block: () -> Unit) {
        ioExecutor.execute(block)
    }

    /**
     * Explicit unlock hook: merges any dirty DE mutations written during Direct Boot into CE
     * and mirrors CE back to DE.
     */
    fun onUserUnlocked() {
        synchronized(lock) {
            if (!isUserUnlocked()) return
            runCatching {
                val ce = ceProvider()
                val de = deProvider()
                mergeDirtyDeIntoCeLocked(ce, de)
            }
        }
    }

    fun getBoolean(key: String, defaultValue: Boolean): Boolean = synchronized(lock) {
        activeReadPrefsLocked().getBoolean(key, defaultValue)
    }

    fun getInt(key: String, defaultValue: Int): Int = synchronized(lock) {
        activeReadPrefsLocked().getInt(key, defaultValue)
    }

    fun getLong(key: String, defaultValue: Long): Long = synchronized(lock) {
        activeReadPrefsLocked().getLong(key, defaultValue)
    }

    fun getFloat(key: String, defaultValue: Float): Float = synchronized(lock) {
        activeReadPrefsLocked().getFloat(key, defaultValue)
    }

    fun getString(key: String, defaultValue: String? = null): String? = synchronized(lock) {
        activeReadPrefsLocked().getString(key, defaultValue)
    }

    fun contains(key: String): Boolean = synchronized(lock) {
        activeReadPrefsLocked().contains(key)
    }

    fun putBoolean(key: String, value: Boolean) = mutateLocked(key) { it.putBoolean(key, value) }
    fun putInt(key: String, value: Int) = mutateLocked(key) { it.putInt(key, value) }
    fun putLong(key: String, value: Long) = mutateLocked(key) { it.putLong(key, value) }
    fun putFloat(key: String, value: Float) = mutateLocked(key) { it.putFloat(key, value) }
    fun putString(key: String, value: String?) = mutateLocked(key) {
        if (value == null) it.remove(key) else it.putString(key, value)
    }

    fun remove(key: String) = mutateLocked(key) { it.remove(key) }

    /**
     * Clears all persisted panel preferences across both CE and DE storage and bumps [revision]. Only what the Thor
     * is still owed stays: these are its own values, and nothing else remembers them.
     */
    fun clearAll() = synchronized(lock) {
        val owed = runCatching { owedToThorLocked() }.getOrDefault(emptyMap())
        fun wipe(store: SharedPreferences) {
            val editor = store.edit().clear()
            for ((key, value) in owed) putAny(editor, key, value)
            editor.commit()
        }
        if (isUserUnlocked()) {
            runCatching { wipe(ceProvider()) }
        }
        runCatching { wipe(deProvider()) }
        tileOrderRevision++
        tileOrderCacheState = null
        _revision.value += 1
        _uiRevision.value += 1
    }

    /** The Thor's own values that Voimathor changed and hasn't put back yet, with the flags that say so. */
    private fun owedToThorLocked(): Map<String, Any?> {
        val all = activeReadPrefsLocked().all
        val keys = buildSet {
            if (all[KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE] == true) {
                add(KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE)
                add(KEY_SAVED_CHARGING_POWER_LIMIT)
            }
            if (all[KEY_CHARGING_SEPARATION_INTERRUPTED] == true) add(KEY_CHARGING_SEPARATION_INTERRUPTED)
            if (all[KEY_SINGLE_SCREEN_FOCUS_OVERRIDE_ACTIVE] == true) {
                add(KEY_SINGLE_SCREEN_FOCUS_OVERRIDE_ACTIVE)
                add(KEY_SAVED_DUAL_SCREEN_FOCUS_LOCK)
                add(KEY_SAVED_ENABLE_SYSTEM_KEY_FOCUS_LOCK)
            }
            if (all[KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE] == true) {
                add(KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE)
                add(KEY_SAVED_RECENTS_FOCUS_LOCK)
                add(KEY_SAVED_RECENTS_ENABLE_SYSTEM_KEY_FOCUS_LOCK)
            }
            for (key in listOf(KEY_SAVED_DUAL_SCREEN_IME_PIN_MODE, KEY_SAVED_UNUSED_TOUCH_LOCK, KEY_KEYGUARD_SAVED_IME_PIN_MODE)) {
                if ((all[key] as? Int ?: -1) >= 0) add(key)
            }
        }
        return all.filterKeys { it in keys }
    }

    // --- Typed accessors for Thor hardware / panel control state ---

    var dualBrightnessActive: Boolean
        get() = getBoolean(KEY_DUAL_BRIGHTNESS_ACTIVE, false)
        set(value) = putBoolean(KEY_DUAL_BRIGHTNESS_ACTIVE, value)

    var dualVolumeActive: Boolean
        get() = getBoolean(KEY_DUAL_VOLUME_ACTIVE, false)
        set(value) = putBoolean(KEY_DUAL_VOLUME_ACTIVE, value)

    /** The player's choice that both screens always have the same volume. */
    var volumesLinked: Boolean
        get() = getBoolean(KEY_LINK_VOLUME, false)
        set(value) = putBoolean(KEY_LINK_VOLUME, value)

    var dualVolumePercent: Int
        get() = getInt(KEY_DUAL_VOLUME_PERCENT, 50)
        set(value) = putInt(KEY_DUAL_VOLUME_PERCENT, value.coerceIn(0, 100))

    /** The top screen's volume step from before its mute, or -1. Stored, so a restart of the app doesn't lose it. */
    var mutedTopStep: Int
        get() = getInt(KEY_MUTED_TOP_STEP, -1)
        set(value) = putInt(KEY_MUTED_TOP_STEP, value)

    /** The bottom screen's volume from before both screens were muted, or -1. Stored, so a restart of the app doesn't lose it. */
    var mutedBottomVolume: Int
        get() = getInt(KEY_MUTED_BOTTOM_VOLUME, -1)
        set(value) = putInt(KEY_MUTED_BOTTOM_VOLUME, value)

    /** The two screens went together before that mute. */
    var mutedTogether: Boolean
        get() = getBoolean(KEY_MUTED_TOGETHER, false)
        set(value) = putBoolean(KEY_MUTED_TOGETHER, value)

    var savedDualScreenFocusLock: Int
        get() = getInt(KEY_SAVED_DUAL_SCREEN_FOCUS_LOCK, 0)
        set(value) = putInt(KEY_SAVED_DUAL_SCREEN_FOCUS_LOCK, value)

    var savedEnableSystemKeyFocusLock: Int
        get() = getInt(KEY_SAVED_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 0)
        set(value) = putInt(KEY_SAVED_ENABLE_SYSTEM_KEY_FOCUS_LOCK, value)

    var singleScreenFocusOverrideActive: Boolean
        get() = getBoolean(KEY_SINGLE_SCREEN_FOCUS_OVERRIDE_ACTIVE, false)
        set(value) = putBoolean(KEY_SINGLE_SCREEN_FOCUS_OVERRIDE_ACTIVE, value)

    val recentsFocusLockOverrideActive: Boolean
        get() = getBoolean(KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE, false)

    val savedRecentsFocusLock: Int
        get() = getInt(KEY_SAVED_RECENTS_FOCUS_LOCK, 0)

    val savedRecentsEnableSystemKeyFocusLock: Int
        get() = getInt(KEY_SAVED_RECENTS_ENABLE_SYSTEM_KEY_FOCUS_LOCK, 0)

    /** Stored before writing the temporary top focus lock so a crash or restart restores the player's lock. */
    fun saveRecentsFocusLockOverride(mode: Int, keyFlag: Int) = mutateLocked(
        KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE,
        KEY_SAVED_RECENTS_FOCUS_LOCK,
        KEY_SAVED_RECENTS_ENABLE_SYSTEM_KEY_FOCUS_LOCK,
    ) {
        it.putBoolean(KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE, true)
            .putInt(KEY_SAVED_RECENTS_FOCUS_LOCK, mode)
            .putInt(KEY_SAVED_RECENTS_ENABLE_SYSTEM_KEY_FOCUS_LOCK, keyFlag)
    }

    fun clearRecentsFocusLockOverride() = mutateLocked(KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE) {
        it.putBoolean(KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE, false)
    }

    var savedWallpaperDim: Float
        get() = getFloat(KEY_SAVED_WALLPAPER_DIM, -1f)
        set(value) = putFloat(KEY_SAVED_WALLPAPER_DIM, value)

    var chargingSeparation9vOverrideActive: Boolean
        get() = getBoolean(KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE, false)
        set(value) = putBoolean(KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE, value)

    /** The setting reads off for a moment, but Direct Power Supply counts as on. Stored, so an end in between is made up for. */
    var chargingSeparationInterrupted: Boolean
        get() = getBoolean(KEY_CHARGING_SEPARATION_INTERRUPTED, false)
        set(value) = putBoolean(KEY_CHARGING_SEPARATION_INTERRUPTED, value)

    var savedChargingPowerLimit: Int
        get() = getInt(KEY_SAVED_CHARGING_POWER_LIMIT, 0)
        set(value) = putInt(KEY_SAVED_CHARGING_POWER_LIMIT, value)

    /** [level] is to be put back. In one edit with its flag: without the flag a reset wipes the level. */
    fun oweChargingPowerLimit(level: Int) = mutateLocked(KEY_SAVED_CHARGING_POWER_LIMIT, KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE) {
        it.putInt(KEY_SAVED_CHARGING_POWER_LIMIT, level).putBoolean(KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE, true)
    }

    var savedDualScreenImePinMode: Int
        get() = getInt(KEY_SAVED_DUAL_SCREEN_IME_PIN_MODE, -1)
        set(value) = putInt(KEY_SAVED_DUAL_SCREEN_IME_PIN_MODE, value)

    /**
     * The touch lock (0 or 1) from before the bottom screen went off by itself, or -1 when it didn't. Stored, because
     * Android keeps Top only when Voimathor ends.
     */
    var savedUnusedTouchLock: Int
        get() = getInt(KEY_SAVED_UNUSED_TOUCH_LOCK, -1)
        set(value) = putInt(KEY_SAVED_UNUSED_TOUCH_LOCK, value)

    var keyguardSavedImePinMode: Int
        get() = getInt(KEY_KEYGUARD_SAVED_IME_PIN_MODE, -1)
        set(value) = putInt(KEY_KEYGUARD_SAVED_IME_PIN_MODE, value)

    var lastUnlockedImePinMode: Int
        get() = getInt(KEY_LAST_UNLOCKED_IME_PIN_MODE, -1)
        set(value) = putInt(KEY_LAST_UNLOCKED_IME_PIN_MODE, value)

    var lastImePinBootCount: Int
        get() = getInt(KEY_LAST_IME_PIN_BOOT_COUNT, -1)
        set(value) = putInt(KEY_LAST_IME_PIN_BOOT_COUNT, value)

    var accurateGameFps: Boolean
        get() = getBoolean(KEY_ACCURATE_GAME_FPS, true)
        set(value) = putBoolean(KEY_ACCURATE_GAME_FPS, value)

    var cpuFreqScalingMode: Boolean
        get() = getBoolean(KEY_CPU_FREQ_SCALING_MODE, false)
        set(value) = putBoolean(KEY_CPU_FREQ_SCALING_MODE, value)

    var tempFahrenheit: Boolean
        get() = getBoolean(KEY_TEMP_FAHRENHEIT, false)
        set(value) = putBoolean(KEY_TEMP_FAHRENHEIT, value)

    var minimizeTarget: MinimizeTarget
        get() = MinimizeTarget.of(getString(KEY_MINIMIZE_TARGET))
        set(value) = putString(KEY_MINIMIZE_TARGET, value.name)

    var screenshotTargetMode: Int
        get() = getInt(KEY_SCREENSHOT_TARGET_MODE, ScreenshotTarget.ASK.value)
        set(value) = putInt(KEY_SCREENSHOT_TARGET_MODE, value)

    var panelStyle: PanelStyle
        get() = PanelStyle.fromId(getInt(KEY_PANEL_STYLE, PanelStyle.AYN.id))
        set(value) = putInt(KEY_PANEL_STYLE, value.id)

    var panelFont: PanelFont
        get() = PanelFont.fromId(getInt(KEY_PANEL_FONT, PanelFont.DEFAULT.id))
        set(value) = putInt(KEY_PANEL_FONT, value.id)

    /** The Custom theme's background, card and text colours, and the one of One color. */
    var customThemeColors: CustomThemeColors
        get() = CustomThemeColors.DEFAULT.let { d ->
            CustomThemeColors(
                background = getInt(KEY_CUSTOM_BACKGROUND_ARGB, d.background),
                card = getInt(KEY_CUSTOM_CARD_ARGB, d.card),
                text = getInt(KEY_CUSTOM_TEXT_ARGB, d.text),
                tint = getInt(KEY_CUSTOM_TINT_ARGB, d.tint),
            )
        }
        set(value) {
            putInt(KEY_CUSTOM_BACKGROUND_ARGB, value.background)
            putInt(KEY_CUSTOM_CARD_ARGB, value.card)
            putInt(KEY_CUSTOM_TEXT_ARGB, value.text)
            putInt(KEY_CUSTOM_TINT_ARGB, value.tint)
        }

    var screenshotCombineBoth: Boolean
        get() = getBoolean(KEY_SCREENSHOT_COMBINE_BOTH, false)
        set(value) = putBoolean(KEY_SCREENSHOT_COMBINE_BOTH, value)

    var oledPixelShift: Boolean
        get() = getBoolean(KEY_OLED_PIXEL_SHIFT, true)
        set(value) = putBoolean(KEY_OLED_PIXEL_SHIFT, value)

    var oledIdleAutoDim: Boolean
        get() = getBoolean(KEY_OLED_IDLE_AUTO_DIM, false)
        set(value) = putBoolean(KEY_OLED_IDLE_AUTO_DIM, value)

    var bottomOffWhenIdle: Boolean
        get() = getBoolean(KEY_BOTTOM_OFF_WHEN_IDLE, false)
        set(value) = putBoolean(KEY_BOTTOM_OFF_WHEN_IDLE, value)

    private fun activeReadPrefsLocked(): SharedPreferences {
        if (isUserUnlocked()) {
            val ce = runCatching { ceProvider() }.getOrNull()
            if (ce != null) {
                runCatching { mergeDirtyDeIntoCeLocked(ce, deProvider()) }
                return ce
            }
        }
        return deProvider()
    }

    internal var tileOrderNormalizeCount: Int = 0
        private set

    fun tileOrder(supported: Set<String>): TileOrderState = synchronized(lock) {
        val prefs = activeReadPrefsLocked()
        val cached = tileOrderCacheState
        if (cached != null &&
            tileOrderCacheRevision == tileOrderRevision &&
            tileOrderCachePrefs === prefs &&
            tileOrderCacheSupported == supported
        ) {
            return@synchronized cached
        }
        tileOrderNormalizeCount++
        TileOrder.normalize(
            prefs.getString(KEY_QUICK_TILE_ORDER, null),
            prefs.getString(KEY_DISABLED_QUICK_TILES, null),
            prefs.getString(KEY_KNOWN_QUICK_TILES, null),
            supported,
            pageStartsCsv = prefs.getString(KEY_QUICK_TILE_PAGE_STARTS, null),
        ).also { normalized ->
            tileOrderCacheRevision = tileOrderRevision
            tileOrderCachePrefs = prefs
            tileOrderCacheSupported = supported.toSet()
            tileOrderCacheState = normalized
        }
    }

    fun updateTiles(supported: Set<String>, change: (TileOrderState) -> TileOrderState): TileOrderState =
        synchronized(lock) {
            val current = tileOrder(supported)
            val state = change(current)
            mutateLocked(KEY_QUICK_TILE_ORDER, KEY_DISABLED_QUICK_TILES, KEY_KNOWN_QUICK_TILES, KEY_QUICK_TILE_PAGE_STARTS) {
                it.putString(KEY_QUICK_TILE_ORDER, state.orderCsv())
                    .putString(KEY_DISABLED_QUICK_TILES, state.disabledCsv())
                    .putString(KEY_KNOWN_QUICK_TILES, state.knownCsv())
                    .putString(KEY_QUICK_TILE_PAGE_STARTS, state.pageStartsCsv())
            }
            state
        }

    private fun mutateLocked(vararg keys: String, applyOp: (SharedPreferences.Editor) -> Unit) = synchronized(lock) {
        if (keys.any { it in TILE_ORDER_KEYS }) {
            tileOrderRevision++
            tileOrderCacheState = null
        }
        val bumpsUiRevision = !keys.all { it in SLIDER_PERSISTENCE_KEYS }
        if (isUserUnlocked()) {
            val ce = runCatching { ceProvider() }.getOrNull()
            if (ce != null) {
                val de = deProvider()
                runCatching { mergeDirtyDeIntoCeLocked(ce, de) }
                ce.edit().apply(applyOp).apply()
                de.edit().apply(applyOp).apply()
                _revision.value += 1
                if (bumpsUiRevision) _uiRevision.value += 1
                return@synchronized
            }
        }
        // Locked / Direct Boot: write to DE and mark key dirty for merge on unlock.
        val de = deProvider()
        val dirtyKeys = de.getStringSet(KEY_DE_DIRTY_KEYS, emptySet()).orEmpty().toMutableSet()
        dirtyKeys.addAll(keys)
        de.edit().apply {
            applyOp(this)
            putBoolean(KEY_DE_DIRTY, true)
            putStringSet(KEY_DE_DIRTY_KEYS, dirtyKeys)
        }.apply()
        _revision.value += 1
        if (bumpsUiRevision) _uiRevision.value += 1
    }

    private fun mergeDirtyDeIntoCeLocked(ce: SharedPreferences, de: SharedPreferences) {
        if (!de.getBoolean(KEY_DE_DIRTY, false)) return
        tileOrderRevision++
        tileOrderCacheState = null
        val dirtyKeys = de.getStringSet(KEY_DE_DIRTY_KEYS, emptySet()).orEmpty()
        val deAll = de.all
        val ceEditor = ce.edit()
        for (key in dirtyKeys) {
            if (key in INTERNAL_KEYS) continue
            if (!deAll.containsKey(key)) {
                ceEditor.remove(key)
            } else {
                putAny(ceEditor, key, deAll[key])
            }
        }
        ceEditor.apply()

        // Clear dirty flags and mirror full CE back to DE so both stores match.
        val deEditor = de.edit()
        deEditor.putBoolean(KEY_DE_DIRTY, false)
        deEditor.remove(KEY_DE_DIRTY_KEYS)
        for ((k, v) in ce.all) {
            if (k in INTERNAL_KEYS) continue
            putAny(deEditor, k, v)
        }
        deEditor.apply()
    }

    @Suppress("UNCHECKED_CAST")
    private fun putAny(editor: SharedPreferences.Editor, key: String, value: Any?): Boolean = when (value) {
        is Boolean -> {
            editor.putBoolean(key, value)
            true
        }
        is Int -> {
            editor.putInt(key, value)
            true
        }
        is Long -> {
            editor.putLong(key, value)
            true
        }
        is Float -> {
            editor.putFloat(key, value)
            true
        }
        is String -> {
            editor.putString(key, value)
            true
        }
        is Set<*> -> {
            val strings = value.filterIsInstance<String>().toSet()
            editor.putStringSet(key, strings)
            true
        }
        else -> false
    }

    companion object {
        const val PREFS_NAME = "voima_panel_prefs"

        private const val KEY_DE_DIRTY = "__de_dirty"
        private const val KEY_DE_DIRTY_KEYS = "__de_dirty_keys"

        private val INTERNAL_KEYS = setOf(KEY_DE_DIRTY, KEY_DE_DIRTY_KEYS)
        private val TILE_ORDER_KEYS = setOf(
            KEY_QUICK_TILE_ORDER,
            KEY_DISABLED_QUICK_TILES,
            KEY_KNOWN_QUICK_TILES,
            KEY_QUICK_TILE_PAGE_STARTS,
        )
        // Persisted mirrors of slider state already emitted by ThorSystemControls.state.
        private val SLIDER_PERSISTENCE_KEYS = setOf(
            KEY_DUAL_BRIGHTNESS_ACTIVE,
            KEY_DUAL_VOLUME_ACTIVE,
            KEY_DUAL_VOLUME_PERCENT,
            KEY_MUTED_TOP_STEP,
            KEY_MUTED_BOTTOM_VOLUME,
            KEY_MUTED_TOGETHER,
        )

        const val KEY_QUICK_TILE_ORDER = "quick_tile_order"
        const val KEY_DISABLED_QUICK_TILES = "disabled_quick_tiles"
        const val KEY_KNOWN_QUICK_TILES = "known_quick_tiles"
        const val KEY_QUICK_TILE_PAGE_STARTS = "quick_tile_page_starts"
        const val KEY_HW_SHORT_PRESS_ENABLED = "hw_short_press_enabled"
        const val KEY_HW_LONG_PRESS_ENABLED = "hw_long_press_enabled"
        const val KEY_HW_PRESS_ACTION = "hw_press_action"
        const val KEY_HW_HOLD_ACTION = "hw_hold_action"
        const val KEY_HW_DOUBLE_PRESS_ACTION = "hw_double_press_action"
        /** The three actions once more, each with the screen picked for it. Empty without one. */
        const val KEY_HW_PRESS_SCREEN = "hw_press_screen"
        const val KEY_HW_HOLD_SCREEN = "hw_hold_screen"
        const val KEY_HW_DOUBLE_PRESS_SCREEN = "hw_double_press_screen"
        const val KEY_REMEMBER_LAST_TAB = "remember_last_tab"
        const val KEY_REMEMBER_LAST_QUICK_TOGGLE_PAGE = "remember_last_quick_toggle_page"
        const val KEY_NO_MORE_CLOSE_TIP = "no_more_close_tip"
        const val KEY_SHOW_LED_BRIGHTNESS_SLIDER = "show_led_brightness_slider"
        const val KEY_SHOW_SWAP_SCREENS_BUTTON = "show_swap_screens_button"
        const val KEY_SWAP_STAY_APPS = "swap_stay_apps"
        const val KEY_HOME_APP_TOP = "home_app_top"
        const val KEY_HOME_APP_BOTTOM = "home_app_bottom"
        const val KEY_REPLACE_ANDROIDS_RECENTS = "replace_androids_recents"
        const val KEY_KEYBOARD_FOR_TEXT_FIELDS = "keyboard_for_text_fields"
        const val KEY_KEYBOARD_LAYOUT = "keyboard_layout"
        const val KEY_KEYBOARD_LATIN = "keyboard_latin"
        const val KEY_KEYBOARD_RUSSIAN = "keyboard_russian"
        const val KEY_KEYBOARD_PLACE = "keyboard_place"
        const val KEY_KEYBOARD_THEME = "keyboard_theme"
        const val KEY_KEYBOARD_ACCENT = "keyboard_accent"
        const val KEY_KEYBOARD_MODES = "keyboard_modes"
        const val KEY_KEYBOARD_VIBRATE = "keyboard_vibrate"
        const val KEY_KEYBOARD_CONTROLLER = "keyboard_controller"
        const val KEY_KEYBOARD_SWIPE = "keyboard_swipe"
        const val KEY_TOUCHPAD_TOUCHES = "touchpad_touches"
        const val KEY_TWO_TOUCHPADS = "two_touchpads"
        const val KEY_SHOW_EDIT_BUTTON = "show_edit_button"
        const val KEY_SHOW_TASKS_BUTTON = "show_tasks_button"
        const val KEY_SHOW_NETWORK_SPEED = "show_network_speed"
        const val KEY_FAN_MENU = "fan_menu"
        const val KEY_SHOW_BATTERY_TIME_LEFT = "show_battery_time_left"
        const val KEY_SHOW_FRAME_TIME_GRAPH = "show_frame_time_graph"
        const val KEY_SHOW_CONNECTION_ICONS = "show_connection_icons"
        const val KEY_ACCURATE_GAME_FPS = "accurate_game_fps"
        const val KEY_CPU_FREQ_SCALING_MODE = "cpu_freq_scaling_mode"
        const val KEY_TEMP_FAHRENHEIT = "temp_fahrenheit"
        const val KEY_MINIMIZE_TARGET = "minimize_target"
        const val KEY_SCREENSHOT_TARGET_MODE = "screenshot_target_mode"
        const val KEY_SCREENSHOT_COMBINE_BOTH = "screenshot_combine_both"
        const val KEY_APP_THEME_MODE = "app_theme_mode"
        const val KEY_PANEL_STYLE = "panel_style"
        const val KEY_CUSTOM_ACCENT_ARGB = "custom_accent_argb"
        const val KEY_PANEL_FONT = "panel_font"
        const val KEY_CUSTOM_BACKGROUND_ARGB = "custom_background_argb"
        const val KEY_CUSTOM_CARD_ARGB = "custom_card_argb"
        const val KEY_CUSTOM_TEXT_ARGB = "custom_text_argb"
        const val KEY_CUSTOM_TINT_ARGB = "custom_tint_argb"
        const val KEY_OVERLAY_TRANSPARENCY_PERCENT = "overlay_transparency_percent"
        const val KEY_OVERLAY_CARD_TRANSPARENCY_PERCENT = "overlay_card_transparency_percent"
        const val KEY_OVERLAY_BLUR_PERCENT = "overlay_blur_percent"
        const val KEY_OLED_PIXEL_SHIFT = "oled_pixel_shift"
        const val KEY_OLED_IDLE_AUTO_DIM = "oled_idle_auto_dim"
        const val KEY_BOTTOM_OFF_WHEN_IDLE = "bottom_off_when_idle"
        const val KEY_DUAL_BRIGHTNESS_ACTIVE = "dual_brightness_active"
        const val KEY_DUAL_VOLUME_ACTIVE = "dual_volume_active"
        const val KEY_LINK_VOLUME = "link_volume"
        const val KEY_DUAL_VOLUME_PERCENT = "dual_volume_percent"
        const val KEY_MUTED_TOP_STEP = "muted_top_step"
        const val KEY_MUTED_BOTTOM_VOLUME = "muted_bottom_volume"
        const val KEY_MUTED_TOGETHER = "muted_together"
        const val KEY_SAVED_DUAL_SCREEN_FOCUS_LOCK = "saved_dual_screen_focus_lock"
        const val KEY_SAVED_ENABLE_SYSTEM_KEY_FOCUS_LOCK = "saved_enable_system_key_focus_lock"
        const val KEY_SINGLE_SCREEN_FOCUS_OVERRIDE_ACTIVE = "single_screen_focus_override_active"
        const val KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE = "recents_focus_lock_override_active"
        const val KEY_SAVED_RECENTS_FOCUS_LOCK = "saved_recents_focus_lock"
        const val KEY_SAVED_RECENTS_ENABLE_SYSTEM_KEY_FOCUS_LOCK = "saved_recents_enable_system_key_focus_lock"
        const val KEY_SAVED_WALLPAPER_DIM = "saved_wallpaper_dim"
        const val KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE = "charging_separation_9v_override_active"
        const val KEY_SAVED_CHARGING_POWER_LIMIT = "saved_charging_power_limit"
        const val KEY_CHARGING_SEPARATION_INTERRUPTED = "charging_separation_interrupted"
        const val KEY_SAVED_DUAL_SCREEN_IME_PIN_MODE = "saved_dual_screen_ime_pin_mode"
        const val KEY_SAVED_UNUSED_TOUCH_LOCK = "saved_unused_touch_lock"
        const val KEY_KEYGUARD_SAVED_IME_PIN_MODE = "keyguard_saved_ime_pin_mode"
        const val KEY_LAST_UNLOCKED_IME_PIN_MODE = "last_unlocked_ime_pin_mode"
        const val KEY_LAST_IME_PIN_BOOT_COUNT = "last_ime_pin_boot_count"
    }
}
