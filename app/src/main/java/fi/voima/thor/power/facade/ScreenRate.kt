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

/**
 * The top screen's rate, kept between reads and dropped as soon as Android announces a change.
 * Before [watch] registers its observers, the cache expires every [CACHE_MS]; while watching,
 * [WATCHED_CACHE_MS] acts as a safety ceiling in case a system callback is missed.
 */
class ScreenRate internal constructor(
    context: Context,
    private val now: () -> Long,
    settingsReader: RefreshReader?,
    mainDisplay: MainDisplay?,
) {
    constructor(context: Context, now: () -> Long) : this(context, now, null, null)
    private val resolver = context.contentResolver
    private val displays = context.getSystemService(DisplayManager::class.java)

    val settings: RefreshReader = settingsReader ?: RefreshReader {
        RefreshRates(system(PowerPlans.REFRESH_PEAK), system(PowerPlans.REFRESH_MIN))
    }

    val display: MainDisplay = mainDisplay ?: object : MainDisplay {
        override fun modesHz(): List<Float> = cachedModesHz
            ?: displays.getDisplay(Thor.TOP_DISPLAY)?.supportedModes?.map { it.refreshRate }?.also { cachedModesHz = it }.orEmpty()
        override fun currentHz() = displays.getDisplay(Thor.TOP_DISPLAY)?.refreshRate
    }
    @Volatile private var cachedModesHz: List<Float>? = null

    // The lock keeps a read that began before a change from storing the old rate after it.
    private val lock = Any()
    private var cachedHz: Int? = null
    private var cachedAt = 0L
    private var watching = false
    private var displayListener: DisplayManager.DisplayListener? = null
    private var contentObserver: ContentObserver? = null

    fun hz(): Int? = synchronized(lock) {
        val at = now()
        val ttl = if (watching) WATCHED_CACHE_MS else CACHE_MS
        cachedHz?.takeIf { at - cachedAt < ttl } ?: FrameTarget.screenHz(settings.read(), display.modesHz(), display.currentHz()).also {
            cachedHz = it
            cachedAt = at
        }
    }

    /** Calls [onChange] on [handler] after every change that can move the rate; [hz] reads it again by then. */
    fun watch(handler: Handler, onChange: () -> Unit) {
        close()
        val changed = {
            synchronized(lock) {
                cachedHz = null
                cachedModesHz = null
            }
            onChange()
        }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Thor.TOP_DISPLAY) changed()
            }
        }
        displays.registerDisplayListener(listener, handler)
        // An app can hold the screen at its own rate, so a new setting doesn't always change the display.
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = changed()
        }
        try {
            for (key in listOf(PowerPlans.REFRESH_PEAK, PowerPlans.REFRESH_MIN)) {
                resolver.registerContentObserver(Settings.System.getUriFor(key), false, observer)
            }
        } catch (t: Throwable) {
            displays.unregisterDisplayListener(listener)
            resolver.unregisterContentObserver(observer)
            throw t
        }
        synchronized(lock) {
            displayListener = listener
            contentObserver = observer
            watching = true
            cachedHz = null
            cachedModesHz = null
        }
        onChange()
    }

    /** Stops observing screen rate changes and restores the unwatched [CACHE_MS] expiry. */
    fun close() {
        val (listener, observer) = synchronized(lock) {
            watching = false
            cachedHz = null
            cachedModesHz = null
            val pair = displayListener to contentObserver
            displayListener = null
            contentObserver = null
            pair
        }
        listener?.let { displays.unregisterDisplayListener(it) }
        observer?.let { resolver.unregisterContentObserver(it) }
    }

    private fun system(key: String): String? = runCatching { Settings.System.getString(resolver, key) }.getOrNull()

    internal companion object {
        const val CACHE_MS = 3_000L
        const val WATCHED_CACHE_MS = 60_000L
    }
}
