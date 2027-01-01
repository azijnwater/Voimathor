package fi.voima.thor.panel.model

import fi.voima.thor.core.Thor
import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process reactive store for [PanelLayout] backed by `SharedPreferences("voima_panel_layout")`.
 *
 * Both the bottom-screen panel and Voimathor's settings pages observe [layout] directly so layout
 * edits reflect immediately without cross-process IPC.
 *
 * [create] keeps the file in device-protected storage: the panel service starts before first unlock
 * (Direct Boot), where credential-protected preferences throw, and the layout holds nothing private.
 */
class PanelLayoutStore(
    private val prefs: SharedPreferences,
) {
    private val _layout = MutableStateFlow(readFrom(prefs))
    val layout: StateFlow<PanelLayout> = _layout.asStateFlow()

    /** Also with the parts this device doesn't have, for a backup: the device it is loaded on may have them. */
    val stored: PanelLayout get() = storedIn(prefs)

    // Hold a strong reference: SharedPreferences stores listeners in a WeakHashMap.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        _layout.value = readFrom(prefs)
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    /** Replaces the persisted layout and emits the new value. */
    fun set(next: PanelLayout) {
        val shown = next.without(Thor.profile.missingParts)
        writeTo(prefs, shown)
        _layout.value = shown
    }

    /** Atomically transforms the current layout, persists it, and emits the updated value. */
    fun update(transform: (PanelLayout) -> PanelLayout): PanelLayout {
        val next = transform(_layout.value)
        set(next)
        return next
    }

    /** Clears both device-protected and legacy credential-protected layout stores and emits defaults. */
    fun clearAll(context: Context): PanelLayout {
        val app = context.applicationContext
        runCatching { prefs.edit().clear().commit() }
        runCatching {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        }
        val defaults = PanelLayout().without(Thor.profile.missingParts)
        _layout.value = defaults
        return defaults
    }

    /** Re-reads [PanelLayout] from [prefs] and updates [layout]. */
    fun reload(): PanelLayout {
        val current = readFrom(prefs)
        _layout.value = current
        return current
    }

    /**
     * One-time import of a layout saved by builds that kept it in credential-protected storage. Emits
     * through [layout] and the existing listener, so open screens update in place.
     */
    fun importLegacy(legacy: SharedPreferences) {
        if (prefs.getBoolean(KEY_IMPORTED_LEGACY, false)) return
        if (legacy.all.keys.any { it != KEY_IMPORTED_LEGACY }) set(readFrom(legacy))
        prefs.edit().putBoolean(KEY_IMPORTED_LEGACY, true).apply()
    }

    /** Runs [importLegacy] from the credential-protected copy once the user has unlocked; no-op while locked. */
    fun importLegacyIfUnlocked(context: Context) {
        val app = context.applicationContext
        val unlocked = runCatching {
            app.getSystemService(UserManager::class.java)?.isUserUnlocked != false
        }.getOrDefault(false)
        if (!unlocked) return
        importLegacy(app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }

    /** Unregisters the underlying [SharedPreferences] change listener. */
    fun close() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        const val PREFS_NAME: String = "voima_panel_layout"

        const val KEY_COLUMNS: String = "columns"
        const val KEY_ROWS: String = "rows"
        const val KEY_TOGGLE_NAMES: String = "toggleNames"
        const val KEY_FPS_CARD: String = "fpsCard"
        const val KEY_READOUTS: String = "readouts"
        const val KEY_DISPLAY_MODES: String = "displayModes"
        const val KEY_BRIGHTNESS: String = "brightness"
        const val KEY_VOLUME: String = "volume"
        const val KEY_START_PAGE: String = "startPage"
        const val KEY_PAGES: String = "pages"
        const val KEY_HIDDEN: String = "hidden"
        const val KEY_IMPORTED_LEGACY: String = "importedLegacy"

        fun create(context: Context): PanelLayoutStore {
            val app = context.applicationContext
            val store = PanelLayoutStore(
                app.createDeviceProtectedStorageContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            )
            store.importLegacyIfUnlocked(app)
            return store
        }

        fun readFrom(prefs: SharedPreferences): PanelLayout = storedIn(prefs).without(Thor.profile.missingParts)

        private fun storedIn(prefs: SharedPreferences): PanelLayout {
            val defaults = PanelLayout()
            return PanelLayout(
                columns = prefs.getInt(KEY_COLUMNS, defaults.columns),
                rows = prefs.getInt(KEY_ROWS, defaults.rows),
                toggleNames = prefs.getBoolean(KEY_TOGGLE_NAMES, defaults.toggleNames),
                fpsCard = prefs.getBoolean(KEY_FPS_CARD, defaults.fpsCard),
                readouts = Readouts.fromName(prefs.getString(KEY_READOUTS, defaults.readouts.name)),
                displayModes = prefs.getBoolean(KEY_DISPLAY_MODES, defaults.displayModes),
                brightness = prefs.getBoolean(KEY_BRIGHTNESS, defaults.brightness),
                volume = prefs.getBoolean(KEY_VOLUME, defaults.volume),
                startPage = StartPage.fromName(prefs.getString(KEY_START_PAGE, defaults.startPage.name)),
                pages = PanelGrid.decode(prefs.getString(KEY_PAGES, null)),
                hidden = TileOrder.parseCsv(prefs.getString(KEY_HIDDEN, null)).toSet(),
            )
        }

        fun writeTo(prefs: SharedPreferences, layout: PanelLayout) {
            prefs.edit()
                .putInt(KEY_COLUMNS, layout.columns)
                .putInt(KEY_ROWS, layout.rows)
                .putBoolean(KEY_TOGGLE_NAMES, layout.toggleNames)
                .putBoolean(KEY_FPS_CARD, layout.fpsCard)
                .putString(KEY_READOUTS, layout.readouts.name)
                .putBoolean(KEY_DISPLAY_MODES, layout.displayModes)
                .putBoolean(KEY_BRIGHTNESS, layout.brightness)
                .putBoolean(KEY_VOLUME, layout.volume)
                .putString(KEY_START_PAGE, layout.startPage.name)
                .putString(KEY_PAGES, layout.pages?.let(PanelGrid::encode))
                .putString(KEY_HIDDEN, TileOrder.toCsv(layout.hidden.sorted()))
                .apply()
        }
    }
}
