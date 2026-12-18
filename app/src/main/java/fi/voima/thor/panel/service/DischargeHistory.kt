package fi.voima.thor.panel.service

import kotlin.math.exp
import kotlin.math.roundToInt

internal fun batteryMinutesLeft(chargeUah: Int, currentUa: Int): Int? {
    if (chargeUah <= 0 || currentUa == Int.MIN_VALUE || currentUa >= 0) return null
    val minutes = chargeUah * 60.0 / -currentUa
    if (minutes !in 1.0..1440.0) return null
    return if (minutes < 5) minutes.toInt() else (minutes / 5).roundToInt() * 5
}

/**
 * Time left on battery. The first reading gives an estimate at once; later readings move the averaged current
 * towards the reading with a time constant of [SETTLE_MS], so the line settles without jumping. It lives as long as
 * the panel runtime and is only fed while the panel is open with the line switched on, so reopening the panel, or
 * turning the line back on, shows the last estimate straight away. Charging starts over: seen directly while open, or
 * afterwards from a charge counter that went up.
 */
internal class DischargeHistory(private val clock: () -> Long) {
    private var averageUa = 0.0
    /** Clock time of the last reading; 0 when there is none to build on. */
    private var lastMs = 0L
    private var lastChargeUah = 0

    @Synchronized fun clear() {
        lastMs = 0L
    }

    @Synchronized fun sample(chargeUah: Int, currentUa: Int): Int? {
        if (chargeUah <= 0 || currentUa == Int.MIN_VALUE || currentUa >= 0) {
            clear()
            return null
        }
        val now = clock()
        val chargedMeanwhile = chargeUah > lastChargeUah + CHARGED_UAH
        averageUa = if (lastMs == 0L || chargedMeanwhile) {
            currentUa.toDouble()
        } else {
            // A gap while the panel was closed counts as one reading, so the last estimate carries over.
            val dt = (now - lastMs).coerceIn(0L, MAX_STEP_MS)
            averageUa + (currentUa - averageUa) * (1 - exp(-dt.toDouble() / SETTLE_MS))
        }
        lastMs = now
        lastChargeUah = chargeUah
        return batteryMinutesLeft(chargeUah, averageUa.roundToInt())
    }

    companion object {
        const val SETTLE_MS = 60_000.0
        /** Twice the panel's poll interval: a longer gap is the panel being closed, not a slow reading. */
        const val MAX_STEP_MS = 2 * PanelRuntime.STATUS_POLL_INTERVAL_MS
        /** More charge than this since the last reading means it was charged in between (about 0.4% of a Thor battery). */
        const val CHARGED_UAH = 25_000
    }
}
