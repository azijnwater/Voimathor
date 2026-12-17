package fi.voima.thor.panel.service

import android.content.Context
import android.content.SharedPreferences

/**
 * Device-protected-storage onboarding gate (`voima_direct_boot_state`, key `onboarding_done`).
 *
 * Readable during Direct Boot (before first unlock) so `LOCKED_BOOT_COMPLETED` and
 * [AynKeyReceiver] can safely check whether Voimathor onboarding has completed without touching
 * credential-encrypted storage.
 */
object DirectBootOnboarding {
    const val PREFS_NAME: String = "voima_direct_boot_state"
    const val KEY_ONBOARDING_DONE: String = "onboarding_done"

    private fun deviceProtectedPrefs(context: Context): SharedPreferences {
        return context.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isDone(context: Context): Boolean {
        return runCatching {
            deviceProtectedPrefs(context).getBoolean(KEY_ONBOARDING_DONE, false)
        }.getOrDefault(false)
    }

    fun setDone(context: Context, done: Boolean): Boolean {
        return runCatching {
            deviceProtectedPrefs(context)
                .edit()
                .putBoolean(KEY_ONBOARDING_DONE, done)
                .commit()
        }.getOrDefault(false)
    }

    fun clear(context: Context): Boolean {
        return runCatching {
            deviceProtectedPrefs(context)
                .edit()
                .clear()
                .commit()
        }.getOrDefault(false)
    }
}
