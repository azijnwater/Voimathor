package fi.voima.thor.power.gyro

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str

/** When gyro aiming moves the right stick for a game. */
enum class GyroMode(@StringRes private val labelRes: Int) {
    OFF(R.string.off),
    ALWAYS(R.string.always),
    WHILE_HELD(R.string.while_held);

    val label: String get() = str(labelRes)
}

/** Gamepad buttons that can activate gyro aiming while held (Linux evdev key codes). */
enum class GyroHoldButton(val code: Int, val label: String) {
    L2(312, "L2"),
    L1(310, "L1"),
    R2(313, "R2"),
    R1(311, "R1"),
    L3(317, "L3"),
    R3(318, "R3");

    companion object {
        fun of(name: String?): GyroHoldButton? = entries.firstOrNull { it.name == name }
    }
}

/** Per-game gyro aiming settings. */
data class GyroConfig(
    val mode: GyroMode = GyroMode.OFF,
    val hold: GyroHoldButton = GyroHoldButton.L2,
    val sensitivity: Int = DEFAULT_SENSITIVITY,
    val invertY: Boolean = false,
) : java.io.Serializable {
    val active: Boolean get() = mode != GyroMode.OFF

    fun normalized(): GyroConfig = if (!active) GyroConfig() else copy(
        sensitivity = sensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
    )

    companion object {
        const val MIN_SENSITIVITY = 1
        const val MAX_SENSITIVITY = 10
        const val DEFAULT_SENSITIVITY = 5
    }
}
