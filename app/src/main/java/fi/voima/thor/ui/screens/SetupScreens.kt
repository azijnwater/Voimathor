package fi.voima.thor.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.setup.AccessRows
import fi.voima.thor.ui.theme.VoimaType

/** Setup after onboarding: access status and re-running the wizard. */
@Composable
fun SetupScreen(rerunWizard: () -> Unit) {
    val ctx = LocalContext.current
    var status by remember { mutableStateOf(Privileges.status(ctx)) }
    LifecycleResumeEffect(Unit) {
        status = Privileges.status(ctx)
        onPauseOrDispose {}
    }
    Section("Access") { AccessRows(status) { status = it } }
    Row(Modifier.padding(top = 12.dp)) { SecondaryButton("Run setup again") { rerunWizard() } }
}

@Composable
fun AboutScreen() {
    UpdatesSection()
    Section("Credits") {
        listOf(
            "Voimathor" to "Free software under the GNU GPL, version 3",
            "Nunito and JetBrains Mono" to "via Nori-Oppi/brand · SIL OFL 1.1",
            "AYN Thor icons" to "The panel's system icons are AYN's, kept for a native look",
        ).forEach { (n, d) -> SettingRow(n, d) }
        Txt(
            "Inspired by earlier apps for the bottom screen, power and sleep; it contains none of their code. " +
                "See NOTICE.md for the full notices.",
            style = VoimaType.Muted,
        )
    }
}
