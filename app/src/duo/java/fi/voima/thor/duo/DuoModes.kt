package fi.voima.thor.duo

import android.content.Context
import android.provider.Settings
import fi.voima.thor.R
import fi.voima.thor.core.str

/** Read-only snapshot of the Duo's hardware mode settings, displayed on the panel without writing anything. */
data class DuoModes(
    val fanMode: Int? = null,
    val performanceMode: Int? = null,
    val chargingSeparation: Int? = null,
    val chargeLimit80: Int? = null,
    val abxyLayout: Int? = null,
) {
    fun fanLabel(): String = when (fanMode) {
        null -> "–"
        0 -> str(R.string.duo_fan_off)
        1 -> str(R.string.duo_fan_quiet)
        4 -> str(R.string.duo_fan_smart)
        5 -> str(R.string.duo_fan_sport)
        6 -> str(R.string.duo_fan_custom)
        else -> "#$fanMode"
    }

    fun powerLabel(): String = when (performanceMode) {
        null -> "–"
        0 -> str(R.string.duo_power_standard)
        1 -> str(R.string.duo_power_perf)
        2 -> str(R.string.duo_power_high)
        else -> "#$performanceMode"
    }

    fun chargeLabel(): String = when {
        chargingSeparation == 1 -> str(R.string.duo_charge_direct)
        chargeLimit80 == 1 -> str(R.string.duo_charge_limit)
        chargingSeparation == 0 || chargeLimit80 == 0 -> str(R.string.duo_charge_normal)
        else -> "–"
    }

    fun layoutLabel(): String = when (abxyLayout) {
        null -> "–"
        0 -> str(R.string.duo_layout_retro)
        1 -> str(R.string.duo_layout_xbox)
        else -> "#$abxyLayout"
    }

    companion object {
        fun read(context: Context): DuoModes {
            val cr = context.contentResolver
            fun intOf(key: String) = runCatching { Settings.System.getString(cr, key)?.toIntOrNull() }.getOrNull()
            return DuoModes(
                fanMode = intOf("fan_mode"),
                performanceMode = intOf("performance_mode"),
                chargingSeparation = intOf("is_charging_separation"),
                chargeLimit80 = intOf("percent_80_charge_limit"),
                abxyLayout = intOf("temp_abxy_layout_mode"),
            )
        }

        /** Keeps only the maker's own package names; every other app becomes "another app" for privacy. */
        fun sanitizePackageName(pkg: String?): String = when {
            pkg.isNullOrBlank() -> "unknown"
            pkg in DuoReport.MAKER_APPS -> pkg
            pkg == "fi.voima.duo" -> pkg
            else -> "another app"
        }
    }
}
