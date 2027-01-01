package fi.voima.thor.panel.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.Display
import android.view.View
import android.view.WindowManager
import fi.voima.thor.core.Thor
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import java.lang.reflect.Proxy

/** The Thor's top panel is an upright one that Android turns on its side. Robolectric's own mode is already turned. */
internal fun setTopPanel(width: Int = 1080, height: Int = 1920) = ShadowDisplayManager.setSupportedModes(
    Thor.TOP_DISPLAY,
    ReflectionHelpers.callConstructor(
        Display.Mode::class.java,
        from(Int::class.javaPrimitiveType, 0), from(Int::class.javaPrimitiveType, width),
        from(Int::class.javaPrimitiveType, height), from(Float::class.javaPrimitiveType, 120f),
    ),
)

/** What the app lays [view]'s window out in by itself, each time the window changes. */
internal fun boundsOf(view: View): Rect = PoisonedConfiguration.bounds(view.resources.configuration)

/** The app's window with this [title]. */
internal fun windowTitled(title: String): View? {
    val global = Class.forName("android.view.WindowManagerGlobal")
    val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(global.getMethod("getInstance").invoke(null)) as List<*>
    return views.map { it as View }.firstOrNull { (it.layoutParams as WindowManager.LayoutParams).title == title }
}

/**
 * Gives the process the bounds of the bottom screen, as Android 13 does while an activity or keyboard of the app is there: the
 * app's own resources, and the configuration every new display context starts from. Android's window manager still tells a window
 * context the bounds of its own screen. Robolectric's says nothing, so that answer is given here.
 */
internal class PoisonedConfiguration private constructor(app: Context) : AutoCloseable {
    private val top = Configuration(app.resources.configuration).also { setBounds(it, TOP, TOP) }
    private val poisoned = listOf(app.resources.configuration, processConfiguration()).map { it to Configuration(it) }
    private val windowManager = global.getMethod("getWindowManagerService").invoke(null)

    init {
        poisoned.forEach { (configuration, _) -> setBounds(configuration, BOTTOM, BOTTOM) }
        val type = Class.forName("android.view.IWindowManager")
        setWindowManager(
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                if (method.name == "attachWindowContextToDisplayArea") top.takeIf { args[2] == Thor.TOP_DISPLAY }
                else method.invoke(windowManager, *(args ?: emptyArray()))
            },
        )
    }

    override fun close() {
        setWindowManager(windowManager)
        poisoned.forEach { (configuration, before) -> setBounds(configuration, bounds(before), maxBounds(before)) }
    }

    companion object {
        private val TOP = Rect(0, 0, 1920, 1080)
        private val BOTTOM = Rect(0, 0, 1240, 1080)
        private val global: Class<*> = Class.forName("android.view.WindowManagerGlobal")

        fun bottomScreen(app: Context) = PoisonedConfiguration(app)

        private fun setWindowManager(service: Any?) = ReflectionHelpers.setStaticField(global, "sWindowManagerService", service)

        private fun processConfiguration(): Configuration = Class.forName("android.app.ResourcesManager").let {
            it.getMethod("getConfiguration").invoke(it.getMethod("getInstance").invoke(null)) as Configuration
        }

        private fun window(configuration: Configuration): Any = Configuration::class.java.getField("windowConfiguration").get(configuration)!!

        fun bounds(configuration: Configuration): Rect = window(configuration).let { it.javaClass.getMethod("getBounds").invoke(it) as Rect }

        private fun maxBounds(configuration: Configuration): Rect = window(configuration).let { it.javaClass.getMethod("getMaxBounds").invoke(it) as Rect }

        private fun setBounds(configuration: Configuration, bounds: Rect, maxBounds: Rect) {
            val window = window(configuration)
            window.javaClass.getMethod("setBounds", Rect::class.java).invoke(window, bounds)
            window.javaClass.getMethod("setMaxBounds", Rect::class.java).invoke(window, maxBounds)
        }
    }
}
