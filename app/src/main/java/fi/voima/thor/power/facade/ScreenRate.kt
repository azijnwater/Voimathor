package fi.voima.thor.power.facade

import android.content.Context
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Handler
import android.provider.Settings
import fi.voima.thor.core.Thor
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.auto.MainDisplay
import fi.voima.thor.power.auto.RefreshReader
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.RefreshRates

/** The top screen's rate, kept for a few seconds between reads and dropped as soon as Android announces a change. */
class ScreenRate(context: Context, private val now: () -> Long) {
    private val resolver = context.contentResolver
    private val displays = context.getSystemService(DisplayManager::class.java)

    val settings = RefreshReader { RefreshRates(system(PowerPlans.REFRESH_PEAK), system(PowerPlans.REFRESH_MIN)) }

    val display = object : MainDisplay {
        override fun modesHz(): List<Float> = cachedModesHz
            ?: displays.getDisplay(Thor.TOP_DISPLAY)?.supportedModes?.map { it.refreshRate }?.also { cachedModesHz = it }.orEmpty()
        override fun currentHz() = displays.getDisplay(Thor.TOP_DISPLAY)?.refreshRate
    }
    @Volatile private var cachedModesHz: List<Float>? = null

    // The lock keeps a read that began before a change from storing the old rate after it.
    private val lock = Any()
    private var cachedHz: Int? = null
    private var cachedAt = 0L

    fun hz(): Int? = synchronized(lock) {
        val at = now()
        cachedHz?.takeIf { at - cachedAt < CACHE_MS } ?: FrameTarget.screenHz(settings.read(), display.modesHz(), display.currentHz()).also {
            cachedHz = it
            cachedAt = at
        }
    }

    /** Calls [onChange] on [handler] after every change that can move the rate; [hz] reads it again by then. */
    fun watch(handler: Handler, onChange: () -> Unit) {
        val changed = {
            synchronized(lock) {
                cachedHz = null
                cachedModesHz = null
            }
            onChange()
        }
        displays.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Thor.TOP_DISPLAY) changed()
            }
        }, handler)
        // An app can hold the screen at its own rate, so a new setting doesn't always change the display.
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = changed()
        }
        for (key in listOf(PowerPlans.REFRESH_PEAK, PowerPlans.REFRESH_MIN)) {
            resolver.registerContentObserver(Settings.System.getUriFor(key), false, observer)
        }
        changed()
    }

    private fun system(key: String): String? = runCatching { Settings.System.getString(resolver, key) }.getOrNull()

    private companion object {
        const val CACHE_MS = 3_000L
    }
}
