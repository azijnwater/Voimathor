package fi.voima.thor.ui.power

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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

/** The overlay's elements, grouped by what they measure. */
private val overlayGroups: List<Pair<String, List<Pair<OverlayElement, String>>>> = listOf(
    "Frame rate" to listOf(OverlayElement.FPS to "FPS", OverlayElement.FPS_TREND to "Avg · low · trend"),
    "GPU" to listOf(OverlayElement.GPU_LOAD to "Load", OverlayElement.GPU_CLOCK to "Clock", OverlayElement.GPU_TEMP to "Temp"),
    "CPU" to listOf(OverlayElement.CPU_LOAD to "Load", OverlayElement.CPU_CLOCK to "Clock", OverlayElement.CPU_TEMP to "Temp"),
    "System" to listOf(OverlayElement.RAM to "RAM", OverlayElement.POWER to "Power", OverlayElement.TIME_LEFT to "Time left"),
    "Status" to listOf(OverlayElement.AUTO to "Auto mode", OverlayElement.TIMER to "Timer"),
)

/**
 * The Overlay tab: the in-game overlay, the quick menu and its controller shortcut, then what the overlay shows
 * (section 10). The overlay shows over Voimathor only during an explicit Position preview, ended by Done or by leaving.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OverlayPage(core: PowerCore, st: PowerState) {
    val ctx = LocalContext.current
    val s = st.settings
    var positioning by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(positioning) {
        val overlays = VoimaPower.overlays(ctx)
        overlays.setPreview(positioning)
        onDispose { overlays.setPreview(false) }
    }
    val size = rememberDebounced(s.overlaySize) { core.setOverlaySize(it) }
    val opacity = rememberDebounced(s.overlayOpacity) { core.setOverlayOpacity(it) }
    Section("") {
        ToggleRow("In-game overlay", s.overlay) { ctx.openGrant(core.setOverlay(it)) }
        SettingRow(
            "Position",
            if (positioning) "Drag the overlay into place, then choose Done." else "Shows the overlay here so you can drag it.",
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!positioning && s.overlayPosition != null) SmallButton("Reset") { core.setOverlayPosition(null) }
                SmallButton(if (positioning) "Done" else "Position preview") { positioning = !positioning }
            }
        }
        ChoiceRow("Layout", null, OverlayLayout.entries, s.overlayLayout, { if (it == OverlayLayout.ONE_LINE) "One line" else "Block" }) {
            core.setOverlayLayout(it)
        }
        Stepper(
            "Size",
            percent(size.value),
            onDec = { size.value = (size.value - 10).coerceIn(80, 150) },
            onInc = { size.value = (size.value + 10).coerceIn(80, 150) },
        )
        Stepper(
            "Opacity",
            percent(opacity.value),
            onDec = { opacity.value = (opacity.value - 5).coerceIn(40, 100) },
            onInc = { opacity.value = (opacity.value + 5).coerceIn(40, 100) },
        )
    }
    QuickMenuSection(core, st)
    Section("Shown") {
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
private fun QuickMenuSection(core: PowerCore, st: PowerState) {
    val ctx = LocalContext.current
    val s = st.settings
    val capturing by remember { VoimaPower.capturing(ctx) }.collectAsStateWithLifecycle()
    Section("Quick menu & controller shortcut") {
        ToggleRow("In-game quick menu", s.quickMenu) { core.setQuickMenu(it) }
        if (s.quickMenu) {
            SettingRow(
                "Button shortcut",
                if (capturing) "Hold the buttons together (Select + Start works well)…" else ShortcutButtons.label(s.shortcut),
            ) {
                if (!capturing) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Set") { if (!VoimaPower.captureShortcut(ctx)) ctx.toast("The root helper is not running") }
                        SmallButton("Clear") { core.setShortcut(emptyList()) }
                    }
                }
            }
            ChoiceRow(
                "Changes apply to",
                null,
                QuickMenuScope.entries,
                s.quickMenuScope,
                { if (it == QuickMenuScope.THIS_GAME) "This game" else "All games" },
            ) { core.setQuickMenuScope(it) }
        }
    }
}
