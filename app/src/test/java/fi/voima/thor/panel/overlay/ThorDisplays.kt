package fi.voima.thor.panel.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.Display
import fi.voima.thor.core.Thor
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

/** The Thor's top panel is an upright one that Android turns on its side. Robolectric's own mode is already turned. */
internal fun setTopPanel(width: Int = 1080, height: Int = 1920) = ShadowDisplayManager.setSupportedModes(
    Thor.TOP_DISPLAY,
    ReflectionHelpers.callConstructor(
        Display.Mode::class.java,
        from(Int::class.javaPrimitiveType, 0), from(Int::class.javaPrimitiveType, width),
        from(Int::class.javaPrimitiveType, height), from(Float::class.javaPrimitiveType, 120f),
    ),
)

/** Gives the process the bounds of the bottom screen, as Android 13 does while an activity or keyboard of the app is there. */
internal class PoisonedConfiguration private constructor(private val configuration: Configuration, bounds: Rect) : AutoCloseable {
    private val before = Rect(maxBounds(configuration))

    init { setMaxBounds(bounds) }

    override fun close() = setMaxBounds(before)

    private fun setMaxBounds(bounds: Rect) {
        val window = window(configuration)
        window.javaClass.getMethod("setMaxBounds", Rect::class.java).invoke(window, bounds)
    }

    companion object {
        fun bottomScreen(app: Context) = PoisonedConfiguration(app.resources.configuration, Rect(0, 0, 1240, 1080))

        private fun window(configuration: Configuration): Any = Configuration::class.java.getField("windowConfiguration").get(configuration)!!

        private fun maxBounds(configuration: Configuration): Rect = window(configuration).let { it.javaClass.getMethod("getMaxBounds").invoke(it) as Rect }
    }
}
