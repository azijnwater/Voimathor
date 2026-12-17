package fi.voima.thor.ui.power

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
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
import fi.voima.thor.ui.components.ChoiceChips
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
enum class PowerTab(val label: String) {
    TUNE("Performance"),
    FAN("Fan"),
    GAMES("Games"),
    OVERLAY("Overlay"),
}

/** "Power": every row reads the facade's state and writes through its setters ([VoimaPower]). */
@Composable
fun PowerPage() {
    val ctx = LocalContext.current
    val core = remember { VoimaPower.of(ctx) }
    val st by core.state.collectAsStateWithLifecycle()
    // Collected only while the page is started, so the sampler idles with Voimathor in the background.
    val sample by remember { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()
    // Tabs switch in place; Home's Fan and Games links open on theirs. Saved profiles is a child with a Back.
    var child by fi.voima.thor.ui.rememberChild(tabs = true)
    val nav = fi.voima.thor.ui.LocalNav.current
    if (child == PROFILES) {
        SubPageHeader("Performance", "Saved profiles") { if (nav != null) nav.back() else child = null }
        SavedProfilesPage(core, st, rememberTables(st))
        return
    }
    val tab = PowerTab.entries.find { it.name == child } ?: PowerTab.TUNE

    blockedLine(st.blocked)?.let { Section("") { Notice(it, Status.ERROR) } }
    ChoiceChips(PowerTab.entries, tab, { it.label }, Modifier.padding(top = 10.dp)) { child = it.name }
    when (tab) {
        PowerTab.TUNE -> PerformancePage(core, st, sample) { if (nav != null) nav.open(PROFILES) else child = PROFILES }
        PowerTab.FAN -> FanPage(core, st, sample)
        PowerTab.GAMES -> GamesPage(core, st)
        PowerTab.OVERLAY -> OverlayPage(core, st)
    }
}

/** What the page says while power can't run here; null when it can (or only waits for setup). */
internal fun blockedLine(blocked: Blocked?): String? = when (blocked) {
    Blocked.STANDALONE -> "Another power app is installed. Uninstall it to use these controls."
    Blocked.NOT_THOR -> "Power works on the AYN Thor only, so these controls do nothing here."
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
    runCatching { startActivity(VoimaPower.grantIntent(this, grant)) }
    toast(
        when (grant) {
            Grant.USAGE_ACCESS -> "Allow usage access for Voimathor, then come back"
            Grant.OVERLAY -> "Allow \"Display over other apps\" for Voimathor, then come back"
        },
        long = true,
    )
}

internal fun Context.toast(text: String, long: Boolean = false) =
    Toast.makeText(applicationContext, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

/** The Thor's tables: the facade's once power runs, else read here once (before setup, or while it is blocked). */
@Composable
internal fun rememberTables(st: PowerState): Tables? {
    val read by produceState<Tables?>(null) { value = withContext(Dispatchers.IO) { runCatching { Tables.read(RealSysFs) }.getOrNull() } }
    return st.tables ?: read
}

/**
 * Local value for a stepper whose every step must not reach the device: steps change [MutableState.value] at once,
 * and [commit] runs once the value has rested for [delayMs]. A change of [source] from elsewhere replaces the local
 * value.
 */
@Composable
internal fun rememberDebounced(source: Int, delayMs: Long = 600, commit: (Int) -> Unit): MutableState<Int> {
    val local = remember { mutableStateOf(source) }
    val onCommit by rememberUpdatedState(commit)
    val latestSource by rememberUpdatedState(source)
    LaunchedEffect(source) { local.value = source }
    LaunchedEffect(local.value) {
        if (local.value != latestSource) {
            delay(delayMs)
            if (local.value != latestSource) onCommit(local.value)
        }
    }
    return local
}

/** The hotter of the CPU and GPU temperatures, the one the fan follows. */
internal fun hotter(cpuC: Int?, gpuC: Int?): Int? = listOfNotNull(cpuC, gpuC).maxOrNull()
