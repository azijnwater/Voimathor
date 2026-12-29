package fi.voima.thor.ui.power

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.panel.overlay.Toasts
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.power.device.RealSysFs
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.Grant
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.OTHER_ACCESS_GUARDED
import fi.voima.thor.ui.openAccessPage
import fi.voima.thor.ui.components.AreaEdges
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusAreaTarget
import fi.voima.thor.ui.components.LocalAreaEdges
import fi.voima.thor.ui.components.rememberFocusArea
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Power's tabs: one subject each, so every setting has one obvious home (no catch-all tab). */
enum class PowerTab(@StringRes private val labelRes: Int) {
    TUNE(R.string.performance),
    FAN(R.string.fan),
    GAMES(R.string.games),
    OVERLAY(R.string.overlay);

    val label: String get() = str(labelRes)
}

/** "Power": every row reads the facade's state and writes through its setters ([VoimaPower]). */
@Composable
fun PowerPage() {
    val ctx = LocalContext.current
    val core = remember { VoimaPower.of(ctx) }
    val st by core.state.collectAsStateWithLifecycle()
    // Tabs switch in place; Home's Fan and Games links open on theirs. Saved profiles is a child with a Back.
    var child by fi.voima.thor.ui.rememberChild(tabs = true)
    val nav = fi.voima.thor.ui.LocalNav.current
    if (child == PROFILES) {
        SubPageHeader(str(R.string.performance), str(R.string.saved_profiles)) { if (nav != null) nav.back() else child = null }
        SavedProfilesPage(core, st, rememberTables(st))
        return
    }
    val tab = PowerTab.entries.find { it.name == child } ?: PowerTab.TUNE

    if (st.blocked == Blocked.LITE) {
        LitePowerPage(core, st)
        return
    }
    blockedLine(st.blocked)?.let { Section("") { Notice(it, Status.ERROR) } }
    val parentEdges = LocalAreaEdges.current
    val tabsFocus = rememberFocusArea()
    val tabBodyFocus = rememberFocusArea()
    FocusArea(
        handle = tabsFocus,
        edges = AreaEdges(left = parentEdges.left, down = FocusAreaTarget.Area(tabBodyFocus)),
    ) {
        ChoiceChips(PowerTab.entries, tab, { it.label }, Modifier.padding(top = 10.dp)) { child = it.name }
    }
    FocusArea(
        handle = tabBodyFocus,
        edges = AreaEdges(left = parentEdges.left, up = FocusAreaTarget.Area(tabsFocus)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            when (tab) {
                PowerTab.TUNE -> PerformancePage(core, st) { if (nav != null) nav.open(PROFILES) else child = PROFILES }
                PowerTab.FAN -> FanPage(core, st)
                PowerTab.GAMES -> GamesPage(core, st)
                PowerTab.OVERLAY -> OverlayPage(core, st)
            }
        }
    }
}

/** A Thor Lite or Duo's Power/Games page: why there are no power/fan modes, then live readings and hardware-free game settings (gyro). */
@Composable
private fun LitePowerPage(core: fi.voima.thor.power.facade.PowerCore, st: PowerState) {
    val ctx = LocalContext.current
    val sample by remember { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()
    Section(str(R.string.power_and_fan)) { Notice(if (fi.voima.thor.core.Thor.isDuo()) str(R.string.this_is_an_early_test_for_the_duo) else LITE_POWER) }
    LiveSection(st, sample)
    ChargingSection()
    GamesPage(core, st)
}

/** Why Voimathor's power modes and fan curves are missing on a Thor Lite. */
internal val LITE_POWER: String get() = str(R.string.voimathor_doesnt_change_the_thor_lites)

/** What the page says while power can't run here; null when it can (or only waits for setup). */
internal fun blockedLine(blocked: Blocked?): String? = when (blocked) {
    Blocked.STANDALONE -> str(R.string.another_power_app_is_installed_uninstall_it)
    Blocked.NOT_THOR -> str(R.string.power_works_on_the_ayn_thor_only_so_these)
    Blocked.LITE -> LITE_POWER
    Blocked.SETUP, null -> null
}

// ---- Shared bits ----------------------------------------------------------------------------------------------

/** A status line: a dot and a message; with [onClick] it is a focusable row that fixes the problem. */
@Composable
internal fun Notice(text: String, status: Status = Status.WARN, onClick: (() -> Unit)? = null) {
    SettingRow(text, onClick = onClick) { StatusDot(status) }
}

/** Opens the system page for [grant], if any (a setter that needs a grant first returns it). */
internal fun Context.openGrant(grant: Grant?) {
    grant ?: return
    openAccessPage(OTHER_ACCESS_GUARDED) { startActivity(VoimaPower.grantIntent(this, grant)) }
    toast(
        when (grant) {
            Grant.USAGE_ACCESS -> str(R.string.allow_usage_access_for_voimathor_then_come)
            Grant.OVERLAY -> str(R.string.allow_display_over_other_apps_for_voimathor)
        },
    )
}

/** A short notice on the top screen ([Toasts]); a longer line stays a little longer. */
internal fun Context.toast(text: String) = Toasts.show(this, text)

/** The Thor's tables: the facade's once power runs, else read here once (before setup, or while it is blocked). */
@Composable
internal fun rememberTables(st: PowerState): Tables? {
    val hasTables = st.tables != null
    val read by produceState<Tables?>(null, hasTables) {
        if (!hasTables) value = withContext(Dispatchers.IO) { runCatching { Tables.read(RealSysFs) }.getOrNull() }
    }
    return st.tables ?: read
}

/**
 * Local value for a stepper whose every step must not reach the device: steps change [MutableState.value] at once,
 * and [commit] runs once the value has rested for [delayMs], or when the stepper goes away before that. A change of
 * [source] from elsewhere replaces the local value and cancels any pending deferred save so a stale edit cannot
 * overwrite a reset, config import, or external change.
 */
@Composable
internal fun <T> rememberDebounced(source: T, delayMs: Long = 600, commit: (T) -> Unit): MutableState<T> {
    val backing = remember { mutableStateOf(source) }
    val syncedSource = remember { mutableStateOf(source) }
    val dirty = remember { mutableStateOf(false) }
    // What this page saved last and hasn't seen come back yet: its return must not undo an edit made meanwhile.
    val saved = remember { mutableStateOf<Saved<T>?>(null) }
    if (source != syncedSource.value) {
        syncedSource.value = source
        val own = saved.value?.let { it.value == source } == true
        saved.value = null
        if (!own) {
            backing.value = source
            dirty.value = false
        }
    }
    val state = remember {
        object : MutableState<T> {
            override var value: T
                get() = backing.value
                set(v) {
                    backing.value = v
                    dirty.value = true
                }
            override fun component1(): T = value
            override fun component2(): (T) -> Unit = { value = it }
        }
    }
    val onCommit by rememberUpdatedState(commit)
    val latestSource by rememberUpdatedState(source)
    LaunchedEffect(backing.value, dirty.value) {
        if (dirty.value && backing.value != latestSource) {
            delay(delayMs)
            if (dirty.value && backing.value != latestSource) {
                dirty.value = false
                saved.value = Saved(backing.value)
                onCommit(backing.value)
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (dirty.value && backing.value != latestSource) {
                dirty.value = false
                onCommit(backing.value)
            }
        }
    }
    return state
}

private class Saved<T>(val value: T)

/** The hotter of the CPU and GPU temperatures, the one the fan follows. */
internal fun hotter(cpuC: Int?, gpuC: Int?): Int? = listOfNotNull(cpuC, gpuC).maxOrNull()
