package fi.voima.thor.panel.keyboard

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import fi.voima.thor.core.root.RootClient

/**
 * Selects our input method and gives the player's back. Which one is theirs is kept in storage that is readable before
 * the first unlock, so it survives a crash, a reboot and an update.
 */
internal class InputMethodSwitch(
    context: Context,
    private val readSetting: ((String) -> String?)? = null,
    private val writeSetting: ((String, String) -> Boolean)? = null,
) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val prefs = app.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val ours: String = ComponentName(app, KeyboardIme::class.java).flattenToShortString()

    /** True after [usePlayers] with `keepOurs = false` confirmed another input method is selected and ours isn't enabled. */
    @Volatile var cleanlyInactive: Boolean = false
        private set

    fun selected(): String? = read(Settings.Secure.DEFAULT_INPUT_METHOD)

    /** The input method the player types with when ours isn't selected. */
    fun players(): String? = KeyboardSelection.playersOwn(prefs.getString(KEY_PLAYERS, null), installed(), ours)

    fun remember(id: String) {
        if (id != ours && id.isNotBlank()) prefs.edit().putString(KEY_PLAYERS, id).commit()
    }

    /** False when ours isn't the selected one afterwards. The player's own is remembered first. */
    @Synchronized fun useOurs(): Boolean {
        cleanlyInactive = false
        val now = selected()
        if (now == ours) return true
        // Without something to go back to, ours must not be selected.
        if (!now.isNullOrBlank()) remember(now)
        if (players() == null) return false
        prefs.edit().putString(KEY_SUBTYPE, read(SUBTYPE)).commit()
        write(Settings.Secure.ENABLED_INPUT_METHODS, KeyboardSelection.withEnabled(read(Settings.Secure.ENABLED_INPUT_METHODS), ours))
        write(Settings.Secure.DEFAULT_INPUT_METHOD, ours)
        return selected() == ours
    }

    /**
     * Gives the player's own back unless another one is selected already. [keepOurs] leaves ours switched on, for when
     * it comes back by itself. False when ours is still selected.
     */
    @Synchronized fun usePlayers(keepOurs: Boolean): Boolean {
        cleanlyInactive = false
        val now = selected()
        val switched = now == ours || now.isNullOrBlank()
        if (switched) {
            val target = players() ?: return false
            write(Settings.Secure.ENABLED_INPUT_METHODS, KeyboardSelection.withEnabled(read(Settings.Secure.ENABLED_INPUT_METHODS), target))
            prefs.getString(KEY_SUBTYPE, null)?.let { write(SUBTYPE, it) }
            write(Settings.Secure.DEFAULT_INPUT_METHOD, target)
            if (selected() != target) RootClient.shared.exec("ime enable $target; ime set $target")
        }
        var oursRemoved = !keepOurs
        if (!keepOurs) {
            val enabled = read(Settings.Secure.ENABLED_INPUT_METHODS)
            if (ours in KeyboardSelection.ids(enabled)) {
                oursRemoved = write(Settings.Secure.ENABLED_INPUT_METHODS, KeyboardSelection.withoutEnabled(enabled, ours))
            }
        }
        val after = if (switched) selected() else now
        val playersSelected = after != ours
        cleanlyInactive = !after.isNullOrBlank() && playersSelected && oursRemoved
        return playersSelected
    }

    private fun installed(): List<InputMethodEntry> = runCatching {
        val imm = app.getSystemService(InputMethodManager::class.java)
        val enabled = imm.enabledInputMethodList.map { it.id }.toSet() + KeyboardSelection.ids(read(Settings.Secure.ENABLED_INPUT_METHODS))
        imm.inputMethodList.map {
            InputMethodEntry(it.id, it.serviceInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0, it.id in enabled)
        }
    }.getOrDefault(emptyList())

    private fun read(key: String): String? =
        readSetting?.invoke(key) ?: runCatching { Settings.Secure.getString(resolver, key) }.getOrNull()

    private fun write(key: String, value: String): Boolean =
        writeSetting?.invoke(key, value) ?: runCatching { Settings.Secure.putString(resolver, key, value) }.getOrDefault(false)

    companion object {
        private const val PREFS = "voima_keyboard"
        private const val KEY_PLAYERS = "players_input_method"
        private const val KEY_SUBTYPE = "players_subtype"
        private const val SUBTYPE = "selected_input_method_subtype"

        /**
         * A crash that comes back at every start would leave a selected input method that never runs. So a crash gives
         * the player's own back first; the panel service selects ours again once it runs.
         */
        fun restoreOnCrash(context: Context) {
            val app = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching {
                    val switch = InputMethodSwitch(app)
                    if (switch.selected() == switch.ours) switch.usePlayers(keepOurs = true)
                }
                previous?.uncaughtException(thread, error)
            }
        }
    }
}
