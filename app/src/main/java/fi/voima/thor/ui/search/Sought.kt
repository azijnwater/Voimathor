package fi.voima.thor.ui.search

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.Motion
import fi.voima.thor.ui.components.CardShape
import fi.voima.thor.ui.components.LocalFocusGrid
import fi.voima.thor.ui.components.RowFocusOutset
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.theme.Voima
import kotlinx.coroutines.delay

/**
 * What the search sends the player to: the title of a row or section, and after it what to show while that isn't on the
 * page. [part] is the panel part Edit panel opens for it. The rows and sections of the page report themselves here.
 */
internal class Sought(val names: List<String>, val part: PanelPart? = null) {
    private class Spot(val section: Boolean, val key: Any)

    private val there = mutableStateMapOf<String, Spot>()

    /** The best one on the page now. A row that loads later takes over from what stood in for it. */
    val best: Any? by derivedStateOf { names.firstNotNullOfOrNull { there[it] }?.key }

    /** A row goes before the section of the same name, and the upper of two rows before the lower. */
    fun arrive(name: String, section: Boolean, key: Any) {
        val now = there[name]
        if (now == null || now.section && !section) there[name] = Spot(section, key)
    }

    fun leave(name: String, key: Any) {
        if (there[name]?.key === key) there.remove(name)
    }
}

/** Scrolls to the row or section called [name], gives it the focus and lights it up for a moment, if the search sent the player to it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.soughtAs(name: String, section: Boolean = false): Modifier {
    val nav = LocalNav.current
    val sought = nav?.sought?.takeIf { name in it.names } ?: return this
    val key = remember(sought) { Any() }
    DisposableEffect(sought, name) {
        sought.arrive(name, section, key)
        onDispose { sought.leave(name, key) }
    }
    val view = remember { BringIntoViewRequester() }
    val focus = remember { FocusRequester() }
    val light = remember { Animatable(0f) }
    val size = remember { arrayOf(IntSize.Zero) }
    val grid = LocalFocusGrid.current
    val input = LocalInputModeManager.current
    LaunchedEffect(sought, sought.best === key) {
        if (sought.best !== key) return@LaunchedEffect light.snapTo(0f)
        suspend fun show() = size[0].let { view.bringIntoView(Rect(0f, -it.room(), it.width.toFloat(), it.height.coerceAtMost(it.width / 4) + it.room())) }
        repeat(2) { withFrameNanos { } }
        // In touch mode no control takes the focus.
        if (input.inputMode == InputMode.Keyboard) runCatching { (grid?.enterTarget()?.takeUnless { section } ?: focus).requestFocus() }
        show()
        light.animateTo(1f, Motion.enter())
        delay(SETTLE_MS)
        // What loaded meanwhile can have pushed it away.
        show()
        delay(LIT_MS)
        light.animateTo(0f, Motion.enter())
        nav.sought = null
    }
    val accent = Voima.Accent
    val shape = if (section) CardShape else RowShape
    val outset = if (section) DpSize.Zero else RowFocusOutset
    return this.focusRequester(focus).bringIntoViewRequester(view).onSizeChanged { size[0] = it }.drawWithContent {
        drawContent()
        if (light.value == 0f) return@drawWithContent
        val x = outset.width.toPx()
        val y = outset.height.toPx()
        val line = 2.5.dp.toPx()
        val outer = Size(this.size.width + 2 * x, this.size.height + 2 * y)
        translate(-x, -y) { drawOutline(shape.createOutline(outer, layoutDirection, this), accent, alpha = 0.16f * light.value) }
        val ring = shape.createOutline(Size(outer.width - line, outer.height - line), layoutDirection, this)
        translate(line / 2 - x, line / 2 - y) { drawOutline(ring, accent, alpha = light.value, style = Stroke(line)) }
    }
}

/** What to keep in view above and below, to see where on the page it is. */
private fun IntSize.room(): Float = width / 12f

private const val SETTLE_MS = 400L
private const val LIT_MS = 900L
