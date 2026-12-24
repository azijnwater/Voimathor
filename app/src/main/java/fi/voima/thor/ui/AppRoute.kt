package fi.voima.thor.ui

import fi.voima.thor.core.str
import androidx.annotation.StringRes
import fi.voima.thor.R
import androidx.compose.foundation.ScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import kotlin.reflect.KProperty

/** The rail's destinations, in rail order. */
enum class Dest(@StringRes private val labelRes: Int, val icon: ImageVector) {
    HOME(R.string.home_2, Icons.Rounded.Home),
    BOTTOM_SCREEN(R.string.bottom_screen, Icons.Rounded.ViewAgenda),
    POWER(R.string.power_2, Icons.Rounded.Bolt),
    SHORTCUTS(R.string.shortcuts, Icons.Rounded.TouchApp),
    CAPTURE(R.string.capture, Icons.Rounded.Videocam),
    SLEEP(R.string.sleep, Icons.Rounded.Bedtime),
    LIGHTS(R.string.lights, Icons.Rounded.Lightbulb),
    SYSTEM(R.string.system, Icons.Rounded.Settings);

    val label: String get() = str(labelRes)
}

/** Where the shell is: a rail section, the child page open in it (a name the section defines) and an optional item. */
data class AppRoute(val dest: Dest, val child: String? = null, val key: String? = null) {
    /** Scroll positions are kept per route, so a child never opens scrolled and never moves its parent. */
    val scrollKey get() = "${dest.name}/${child.orEmpty()}"

    private fun encode() = listOf(dest.name, child.orEmpty(), key.orEmpty()).joinToString("|")

    companion object {
        private fun decode(s: String): AppRoute? {
            val (d, c, k) = s.split("|").takeIf { it.size == 3 } ?: return null
            val dest = Dest.entries.find { it.name == d } ?: return null
            return AppRoute(dest, c.ifEmpty { null }, k.ifEmpty { null })
        }
        internal fun encodeAll(routes: List<AppRoute>) = ArrayList(routes.map { it.encode() })
        internal fun decodeAll(saved: List<String>) = saved.mapNotNull(::decode)
    }
}

/** A child page's pinned title row: the shell draws it above the scrolling content. */
class PinnedHeader(val parent: String, val title: String, val onBack: () -> Unit)

/**
 * The shell's navigation: the current [route] and the routes that led to it, so Back returns to the caller (from Home,
 * Edit panel returns to Home; from Bottom screen, to Bottom screen). The rail starts a fresh history.
 */
class AppNav(start: AppRoute, history: List<AppRoute> = emptyList()) {
    var route by mutableStateOf(start)
        private set
    internal val stack = mutableStateListOf<AppRoute>().apply { addAll(history) }

    /** The child just left by Back, so its parent can put focus back on the row that opened it. */
    var returnedFrom by mutableStateOf<String?>(null)
        internal set

    /** The changelog line whose link was followed, so Back can return to it. */
    internal var followedChange: String? = null

    var header by mutableStateOf<PinnedHeader?>(null)
        internal set

    val canGoBack get() = stack.isNotEmpty() || route.child != null

    internal val scrolls = HashMap<String, ScrollState>()

    /** Holds every way out of the page while it has an unsaved draft. */
    val gate = DraftGate()

    fun select(dest: Dest) = gate.leave {
        stack.clear()
        route = AppRoute(dest)
    }

    fun go(next: AppRoute) {
        if (next == route) return
        gate.leave {
            stack.add(route)
            route = next
        }
    }

    /** Opens [child] of the current section; null goes back. */
    fun open(child: String?, key: String? = null) {
        if (child == null) back() else go(route.copy(child = child, key = key))
    }

    /** Switches the current section's child in place, as tabs do: no history entry. */
    fun show(child: String?) = gate.leave {
        route = route.copy(child = child, key = null)
    }

    fun back() = gate.leave {
        val previous = stack.removeLastOrNull() ?: if (route.child != null) AppRoute(route.dest) else return@leave
        returnedFrom = route.child
        route = previous
    }

    companion object {
        val Saver: Saver<AppNav, Any> = Saver(
            save = { nav ->
                val scrolls = HashMap(nav.scrolls.mapValues { it.value.value })
                arrayListOf(AppRoute.encodeAll(listOf(nav.route)), AppRoute.encodeAll(nav.stack), scrolls)
            },
            restore = @Suppress("UNCHECKED_CAST") { saved ->
                val parts = saved as List<Any>
                val route = AppRoute.decodeAll(parts[0] as List<String>).firstOrNull() ?: AppRoute(Dest.HOME)
                AppNav(route, AppRoute.decodeAll(parts[1] as List<String>)).apply {
                    (parts[2] as Map<String, Int>).forEach { (k, v) -> scrolls[k] = ScrollState(v) }
                }
            },
        )
    }
}

val LocalNav = compositionLocalOf<AppNav?> { null }

/** An unsaved form: its name for the prompt, and how to save it (false when it can't be saved as it is). */
class Draft(val name: String, val save: () -> Boolean)

/**
 * Asks before a [Draft] is lost. While one is registered, [leave] holds the way out until the owner picks Save,
 * Discard or Keep editing in [DraftPrompt]; with none, it leaves at once.
 */
class DraftGate {
    var draft by mutableStateOf<Draft?>(null)
    var pending by mutableStateOf<(() -> Unit)?>(null)
        private set

    fun leave(action: () -> Unit) {
        if (draft == null) action() else pending = action
    }

    fun save() {
        val d = draft ?: return
        if (!d.save()) return
        proceed()
    }

    fun discard() = proceed()

    fun keep() {
        pending = null
    }

    private fun proceed() {
        val go = pending
        draft = null
        pending = null
        go?.invoke()
    }
}

/** The shell's gate inside [AppShell], so the rail, shoulders and Close ask too; a page's own gate elsewhere. */
@Composable
fun rememberDraftGate(): DraftGate {
    val nav = LocalNav.current
    val local = remember { DraftGate() }
    return nav?.gate ?: local
}

/** Registers [name] as unsaved while [dirty]; [save] runs if the owner picks Save on the way out. */
@Composable
fun GuardDraft(gate: DraftGate, name: String, dirty: Boolean, save: () -> Boolean) {
    val latest by androidx.compose.runtime.rememberUpdatedState(save)
    androidx.compose.runtime.DisposableEffect(gate, name, dirty) {
        gate.draft = if (dirty) Draft(name) { latest() } else null
        onDispose { gate.draft = null }
    }
    fi.voima.thor.ui.components.DraftPrompt(gate)
}

@Composable
fun rememberAppNav(start: Dest): AppNav = rememberSaveable(saver = AppNav.Saver) { AppNav(AppRoute(start)) }

/** A page's open child, as a delegated `var`. */
interface ChildSlot { var value: String? }

operator fun ChildSlot.getValue(thisRef: Any?, property: KProperty<*>): String? = value
operator fun ChildSlot.setValue(thisRef: Any?, property: KProperty<*>, child: String?) { value = child }

/**
 * The child page open in this section: the shell's route when the page sits in [AppShell] (so Back, scroll and the
 * pinned title follow it), else local state (a page shown on its own, as in tests). [tabs] switches in place instead
 * of adding a Back step.
 */
@Composable
fun rememberChild(tabs: Boolean = false): ChildSlot {
    val nav = LocalNav.current
    val local = rememberSaveable { mutableStateOf<String?>(null) }
    return remember(nav, tabs) {
        if (nav == null) object : ChildSlot {
            override var value: String?
                get() = local.value
                set(v) { local.value = v }
        } else object : ChildSlot {
            override var value: String?
                get() = nav.route.child
                set(v) { if (tabs) nav.show(v) else nav.open(v) }
        }
    }
}

/** Puts focus back on the row that opened [child] when Back returns from it. */
@Composable
fun Modifier.focusOnReturn(child: String): Modifier {
    val nav = LocalNav.current ?: return this
    val requester = remember { FocusRequester() }
    LaunchedEffect(nav.returnedFrom) {
        if (nav.returnedFrom == child) {
            runCatching { requester.requestFocus() }
            nav.returnedFrom = null
        }
    }
    return focusRequester(requester)
}
