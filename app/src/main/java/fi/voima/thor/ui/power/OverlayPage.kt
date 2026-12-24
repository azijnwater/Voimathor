package fi.voima.thor.ui.power

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Opacity
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.ViewAgenda
import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.OverlayLayout
import fi.voima.thor.power.store.QuickMenuScope
import fi.voima.thor.power.store.ShortcutButtons
import fi.voima.thor.ui.components.CheckChip
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.flow.StateFlow

/** The overlay's elements, grouped by what they measure. */
private val overlayGroups: List<Pair<String, List<Pair<OverlayElement, String>>>> get() = listOf(
    str(R.string.frame_rate_2) to listOf(OverlayElement.FPS to "FPS", OverlayElement.FPS_TREND to str(R.string.avg_low_trend)),
    "GPU" to listOf(OverlayElement.GPU_LOAD to str(R.string.load), OverlayElement.GPU_CLOCK to str(R.string.clock), OverlayElement.GPU_TEMP to str(R.string.temp_2)),
    "CPU" to listOf(OverlayElement.CPU_LOAD to str(R.string.load), OverlayElement.CPU_CLOCK to str(R.string.clock), OverlayElement.CPU_TEMP to str(R.string.temp_2)),
    str(R.string.system) to listOf(OverlayElement.RAM to "RAM", OverlayElement.POWER to str(R.string.power), OverlayElement.TIME_LEFT to str(R.string.time_left)),
    str(R.string.status) to listOf(OverlayElement.AUTO to str(R.string.auto_mode), OverlayElement.TIMER to str(R.string.timer)),
)

/**
 * The Overlay tab: the in-game overlay, the quick menu and its controller shortcut, then what the overlay shows. The
 * overlay shows over Voimathor only during an explicit Position preview, ended by Done or by leaving.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OverlayPage(core: PowerCore, st: PowerState) {
    val ctx = LocalContext.current
    val s = st.settings
    var positioning by rememberSaveable { mutableStateOf(false) }
    // With the window, not the page: Home keeps the page, and the preview takes touches over whatever is open.
    LifecycleStartEffect(positioning) {
        val overlays = VoimaPower.overlays(ctx)
        overlays.setPreview(positioning)
        onStopOrDispose { overlays.setPreview(false) }
    }
    val size = rememberDebounced(s.overlaySize) { core.setOverlaySize(it) }
    val opacity = rememberDebounced(s.overlayOpacity) { core.setOverlayOpacity(it) }
    Section("") {
        ToggleRow(str(R.string.in_game_overlay), s.overlay, icon = Icons.Rounded.Layers) { ctx.openGrant(core.setOverlay(it)) }
        SettingRow(
            str(R.string.position),
            if (positioning) str(R.string.drag_the_overlay_into_place_then_choose_done) else str(R.string.shows_the_overlay_here_so_you_can_drag_it),
            icon = Icons.Rounded.OpenWith,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!positioning && s.overlayPosition != null) SmallButton(str(R.string.reset)) { core.setOverlayPosition(null) }
                SmallButton(if (positioning) str(R.string.done) else str(R.string.position_preview)) { positioning = !positioning }
            }
        }
        ChoiceRow(str(R.string.layout), null, OverlayLayout.entries, s.overlayLayout, { if (it == OverlayLayout.ONE_LINE) str(R.string.one_line) else str(R.string.block) }, icon = Icons.Rounded.ViewAgenda) {
            core.setOverlayLayout(it)
        }
        Stepper(
            str(R.string.size),
            percent(size.value),
            onDec = { size.value = (size.value - 10).coerceIn(80, 150) },
            onInc = { size.value = (size.value + 10).coerceIn(80, 150) },
            icon = Icons.Rounded.FormatSize,
        )
        Stepper(
            str(R.string.opacity),
            percent(opacity.value),
            onDec = { opacity.value = (opacity.value - 5).coerceIn(40, 100) },
            onInc = { opacity.value = (opacity.value + 5).coerceIn(40, 100) },
            icon = Icons.Rounded.Opacity,
        )
    }
    QuickMenuSection(core, st)
    Section(str(R.string.shown)) {
        overlayGroups.forEach { (title, items) ->
            Txt(title, style = VoimaType.Label)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items.forEach { (element, label) ->
                    val on = element in s.overlayElements
                    CheckChip(label, on) { core.setOverlayElements(if (on) s.overlayElements - element else s.overlayElements + element) }
                }
            }
        }
    }
}

@Composable
internal fun QuickMenuSection(core: PowerCore, st: PowerState) {
    val s = st.settings
    Section(str(R.string.quick_menu)) {
        ToggleRow(str(R.string.in_game_quick_menu), s.quickMenu, icon = Icons.Rounded.Menu) { core.setQuickMenu(it) }
        if (s.quickMenu) {
            ChoiceRow(
                str(R.string.changes_apply_to),
                null,
                QuickMenuScope.entries,
                s.quickMenuScope,
                { if (it == QuickMenuScope.THIS_GAME) str(R.string.this_game) else str(R.string.all_games) },
                icon = Icons.Rounded.SportsEsports,
            ) { core.setQuickMenuScope(it) }
        }
    }
}
