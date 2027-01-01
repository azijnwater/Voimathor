package fi.voima.thor.panel.keyboard

import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * The short tick of a key going down, for players who turned on Vibrate on key press. Touch usage, so
 * Android keeps it still while its own vibration or touch feedback is off.
 * Nothing is looked up until the first key, so it costs nothing while the setting is off.
 */
class KeyTap(private val context: Context) {
    private var vibrator: Vibrator? = null
    private var effect: VibrationEffect? = null
    private var none = false

    fun play() {
        if (none) return
        val v = vibrator ?: context.getSystemService(VibratorManager::class.java)?.defaultVibrator?.takeIf { it.hasVibrator() }
        if (v == null) {
            none = true
            return
        }
        vibrator = v
        val e = effect ?: (
            if (v.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)) {
                VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, SCALE).compose()
            } else {
                VibrationEffect.createOneShot(MS, AMPLITUDE)
            }
            ).also { effect = it }
        // A new tick cuts the last one short, so fast typing never queues up behind the motor.
        runCatching { v.vibrate(e, ATTRIBUTES) }
    }

    private companion object {
        val ATTRIBUTES: VibrationAttributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
        const val SCALE = 0.7f
        const val MS = 12L
        const val AMPLITUDE = 90
    }
}
