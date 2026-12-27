package fi.voima.thor.power.overlay

import android.content.Context
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.view.Display
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import fi.voima.thor.core.Thor
import fi.voima.thor.power.games.Banner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Shows every Voimathor notice in one banner window: the per-game power banner, replay saves, screenshots, panel
 * actions and the app's pages. The banner is [WindowSpec.banner] with [NoticeView], top centre, never focusable or
 * touchable. A new notice replaces the one showing and restarts its timer ([showMs]).
 *
 * It shows on the screen [target] names. Each screen's window is added once, on its first notice, then shown and
 * hidden. When a window can't be added (no overlay grant), the notice goes to [fallback] instead. So it does when [canShow]
 * says no: Android hides a window that lost its grant and leaves it attached. Call [show] from any thread; [scope] runs on
 * the main thread.
 */
class NoticePresenter(
    private val scope: CoroutineScope,
    private val windows: (display: Int, content: @Composable () -> Unit) -> WindowHost,
    private val insetPx: (display: Int) -> Int,
    private val target: () -> Int,
    private val canShow: (display: Int) -> Boolean,
    private val fallback: (String) -> Unit,
) {
    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text.asStateFlow()

    private val hosts = mutableMapOf<Int, WindowHost>()
    private var showing: WindowHost? = null
    private var hideJob: Job? = null

    fun show(message: String) {
        val text = message.trim()
        if (text.isEmpty()) return
        scope.launch { present(text) }
    }

    /** Removes [display]'s window, so the next notice there builds it again (its way of attaching changed). */
    fun forget(display: Int) {
        scope.launch {
            val w = hosts.remove(display) ?: return@launch
            if (showing === w) { hideJob?.cancel(); showing = null }
            w.remove()
        }
    }

    private fun present(text: String) {
        val display = target()
        val w = hosts.getOrPut(display) { windows(display) { Content() }.also { it.add(WindowSpec.banner(insetPx(display))) } }
        _text.value = text
        hideJob?.cancel()
        showing?.takeIf { it !== w }?.hide()
        w.show()
        if (!w.attached || !canShow(display)) {
            hosts.remove(display)
            w.remove()
            showing = null
            fallback(text)
            return
        }
        showing = w
        hideJob = scope.launch {
            delay(showMs(text))
            w.hide()
            showing = null
        }
    }

    @Composable
    private fun Content() {
        val text by text.collectAsState()
        NoticeView(text)
    }

    companion object {
        private const val MAX_SHOW_MS = 4_000L
        private const val READ_MS_PER_CHAR = 40L

        /** [Banner.SHOW_MS] for a short line; a longer one a little longer, to be read, up to [MAX_SHOW_MS]. */
        fun showMs(text: String): Long = (text.length * READ_MS_PER_CHAR).coerceIn(Banner.SHOW_MS, MAX_SHOW_MS)

        /** The top screen whenever it shows anything; the bottom one only while the top is off or blanked. */
        fun noticeDisplay(topShowing: Boolean, bottomShowing: Boolean): Int =
            if (topShowing || !bottomShowing) Thor.TOP_DISPLAY else Thor.BOTTOM_DISPLAY
    }
}

/**
 * The process's one [NoticePresenter]. The panel service, while it runs, tells it which screens it has blanked and how
 * to attach above its own windows on the bottom screen ([attachPanel]); without it the top screen is used whenever it
 * is on.
 */
object Notices {
    private class Panel(val topBlanked: () -> Boolean, val bottomBlanked: () -> Boolean, val attach: PrivilegedAttach)

    @Volatile private var panel: Panel? = null
    @Volatile private var presenter: NoticePresenter? = null

    fun show(context: Context, text: String) = presenter(context).show(text)

    /**
     * Call it after the panel's window session relay is installed: both screens' windows are added again through it,
     * the bottom one to attach above the panel and both so the relay keeps them out of captures.
     */
    fun attachPanel(context: Context, topBlanked: () -> Boolean, bottomBlanked: () -> Boolean, attach: PrivilegedAttach) {
        panel = Panel(topBlanked, bottomBlanked, attach)
        presenter(context).apply { forget(Thor.TOP_DISPLAY); forget(Thor.BOTTOM_DISPLAY) }
    }

    fun detachPanel() {
        panel = null
        presenter?.forget(Thor.BOTTOM_DISPLAY)
    }

    private fun presenter(context: Context): NoticePresenter =
        presenter ?: synchronized(this) { presenter ?: create(context.applicationContext).also { presenter = it } }

    private fun create(app: Context): NoticePresenter {
        val displays = app.getSystemService(DisplayManager::class.java)
        return NoticePresenter(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            windows = { display, content ->
                val attach = panel?.attach?.takeIf { display == Thor.BOTTOM_DISPLAY }
                ComposeWindowHost(app, content, display, attach, askForWidth = true)
            },
            insetPx = { display ->
                val density = ComposeWindowHost.windowContext(app, display)?.resources?.displayMetrics?.density
                    ?: app.resources.displayMetrics.density
                (INSET_DP * density).roundToInt()
            },
            target = {
                val p = panel
                fun on(id: Int) = displays?.getDisplay(id)?.state.let { it == Display.STATE_ON || it == Display.STATE_VR }
                NoticePresenter.noticeDisplay(
                    topShowing = on(Thor.TOP_DISPLAY) && p?.topBlanked?.invoke() != true,
                    bottomShowing = on(Thor.BOTTOM_DISPLAY) && p?.bottomBlanked?.invoke() != true,
                )
            },
            // Over the panel it is another kind of window, which needs no grant.
            canShow = { display -> display == Thor.BOTTOM_DISPLAY && panel != null || Settings.canDrawOverlays(app) },
            fallback = { text ->
                Toast.makeText(app, text, if (text.length > LONG_TEXT) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
            },
        )
    }

    /** The banner's distance from the top of its screen. */
    private const val INSET_DP = 24
    private const val LONG_TEXT = 40
}
