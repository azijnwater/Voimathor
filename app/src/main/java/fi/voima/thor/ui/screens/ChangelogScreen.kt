package fi.voima.thor.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fi.voima.thor.BuildConfig
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.assistant.AssistantTab
import fi.voima.thor.ui.components.CardShape
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.focusMark
import fi.voima.thor.ui.power.PowerTab
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import fi.voima.thor.update.Change
import fi.voima.thor.update.Changelog

internal fun changeRoute(key: String): AppRoute = when (key) {
    "appearance", "wallpaper" -> AppRoute(Dest.BOTTOM_SCREEN, AssistantTab.APPEARANCE.name, key)
    "media", "panel-extras" -> AppRoute(Dest.BOTTOM_SCREEN, key = key)
    "capture" -> AppRoute(Dest.CAPTURE)
    "power", "charging" -> AppRoute(Dest.POWER, PowerTab.TUNE.name)
    "fan" -> AppRoute(Dest.POWER, PowerTab.FAN.name)
    "sleep" -> AppRoute(Dest.SLEEP)
    "lights" -> AppRoute(Dest.LIGHTS)
    "app-theme", "updates" -> AppRoute(Dest.SYSTEM, key = key)
    "system" -> AppRoute(Dest.SYSTEM)
    else -> error("Unknown changelog link $key")
}

@Composable
internal fun ChangelogScreen() {
    val context = LocalContext.current
    val builds = remember { Changelog.read(context).filter { BuildConfig.DEBUG || it.version != null } }
    val nav = LocalNav.current
    val first = remember { FocusRequester() }
    builds.forEachIndexed { index, build ->
        Section(build.title) {
            build.entries.groupBy { it.kind }.forEach { (kind, changes) ->
                Column(Modifier.fillMaxWidth()) {
                    Txt(kind.label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), VoimaType.BodyStrong)
                    changes.forEach { change ->
                        val initial = index == 0 && change === build.entries.first()
                        ChangeRow(change, if (initial) Modifier.focusRequester(first) else Modifier) { nav?.go(it) }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun ChangeRow(change: Change, modifier: Modifier = Modifier, navigate: (AppRoute) -> Unit) {
    val route = change.open?.let(::changeRoute)
    var focused by remember { mutableStateOf(false) }
    val target = if (route == null) {
        modifier.onFocusChanged { focused = it.isFocused }.focusMark(focused, RowShape).focusable()
    } else modifier.focusClick { navigate(route) }
    Row(
        target.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Txt(change.text, Modifier.weight(1f))
        if (route != null) RowIcon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, Voima.AccentFill, 20.dp)
    }
}

@Composable
internal fun WhatsNewDialog(changes: List<Change>, dismiss: () -> Unit, navigate: (AppRoute) -> Unit) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        WhatsNewCard(changes, dismiss, navigate)
    }
}

@Composable
internal fun WhatsNewCard(changes: List<Change>, dismiss: () -> Unit, navigate: (AppRoute) -> Unit) {
    val first = remember { FocusRequester() }
    Column(
        Modifier.padding(16.dp).widthIn(max = 490.dp).fillMaxWidth()
            .background(Voima.Raised, CardShape).padding(20.dp)
            .onPreviewKeyEvent {
                if (it.key != Key.ButtonB && it.key != Key.Escape) return@onPreviewKeyEvent false
                if (it.type == KeyEventType.KeyUp) dismiss()
                true
            },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt("What’s new in ${BuildConfig.VERSION_NAME}", style = VoimaType.Heading)
        Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
            changes.forEach { change -> ChangeRow(change, navigate = navigate) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            SecondaryButton("Full changelog") { navigate(AppRoute(Dest.SYSTEM, SystemPage.CHANGELOG.name)) }
            PrimaryButton("Got it", Modifier.focusRequester(first), onClick = dismiss)
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

/** Opening a setting from a note should also reveal it on the short top screen. */
@Composable
internal fun Modifier.changeTarget(key: String): Modifier {
    if (LocalNav.current?.route?.key != key) return this
    val target = remember { FocusRequester() }
    LaunchedEffect(key) { target.requestFocus() }
    return focusRequester(target)
}
