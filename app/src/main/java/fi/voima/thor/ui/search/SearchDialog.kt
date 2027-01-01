package fi.voima.thor.ui.search

import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import fi.voima.thor.R
import fi.voima.thor.core.LocalLanguage
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.core.str
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.components.CardShape
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusMarkPreview
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.WithFocusNavigation
import fi.voima.thor.ui.components.focusMark
import fi.voima.thor.ui.components.focusMember
import fi.voima.thor.ui.components.holdsFocus
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

/** The search over the page it was opened from. The page stays as it is, so closing the search returns to it. */
@Composable
internal fun SearchDialog(close: () -> Unit, go: (Found) -> Unit) {
    val ctx = LocalContext.current
    val search = remember(LocalLanguage.current) {
        SettingsSearch(VoimaSettings.get(ctx).state.value.advancedSettings, VoimaPower.of(ctx).state.value.settings)
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as DialogWindowProvider).window
        // The card ends above the keyboard by itself, so Android must not move the window as well.
        SideEffect { window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING) }
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { close() } }
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets(16.dp, 8.dp, 16.dp, 16.dp))),
            contentAlignment = Alignment.TopCenter,
        ) { SearchCard(search, close, go) }
    }
}

/** What is typed is kept nowhere: not with the window's state either. */
@Composable
private fun SearchCard(search: SettingsSearch, close: () -> Unit, go: (Found) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val found = remember(search, typed) { search.find(typed) }
    val field = remember { FocusRequester() }
    WithFocusNavigation(Modifier.widthIn(max = 640.dp)) {
        FocusArea {
            Column(
                Modifier.fillMaxWidth().background(Voima.Raised, CardShape)
                    // A touch between two results isn't one beside the card.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .onPreviewKeyEvent {
                        if (it.key != Key.ButtonB && it.key != Key.Escape) return@onPreviewKeyEvent false
                        if (it.type == KeyEventType.KeyUp) close()
                        true
                    }
                    .holdsFocus { field.requestFocus() }
                    .padding(12.dp),
            ) {
                SearchField(typed, field, onDone = { found.firstOrNull()?.let(go) }) { typed = it }
                if (found.isNotEmpty()) key(typed) {
                    Column(
                        Modifier.padding(top = 8.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        found.forEach { result ->
                            SettingRow(result.name, onClick = { go(result) }, icon = result.dest.icon) {
                                Txt(result.page, style = VoimaType.Muted, maxLines = 1)
                            }
                        }
                    }
                } else if (typed.isNotBlank()) {
                    Txt(str(R.string.no_setting_called_x, typed.trim()), Modifier.padding(start = 12.dp, top = 14.dp, end = 12.dp, bottom = 6.dp), style = VoimaType.Muted)
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SearchField(typed: String, field: FocusRequester, onDone: () -> Unit, onType: (String) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val focus = LocalFocusManager.current
    val label = str(R.string.search_settings)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).focusMark(focused || FocusMarkPreview.showAll, ChipShape)
            .background(Voima.Sunken, ChipShape).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(Icons.Rounded.Search, tint = Voima.Muted, size = 22.dp)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (typed.isEmpty()) Txt(label, style = VoimaType.Body.copy(color = Voima.Muted), maxLines = 1)
            InterceptPlatformTextInput(ForgetsWords) {
                BasicTextField(
                    value = typed,
                    onValueChange = onType,
                    singleLine = true,
                    textStyle = VoimaType.Body,
                    cursorBrush = SolidColor(Voima.Accent),
                    interactionSource = source,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onDone() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(field).focusMember()
                        .semantics { contentDescription = label }
                        .onPreviewKeyEvent { e ->
                            if (e.key != Key.DirectionDown) return@onPreviewKeyEvent false
                            if (e.type == KeyEventType.KeyDown) focus.moveFocus(FocusDirection.Down)
                            true
                        },
                )
            }
        }
    }
}

/** Asks every keyboard to learn nothing from this field. Without suggestions ours gives the words to no spell checker either. */
@OptIn(ExperimentalComposeUiApi::class)
private val ForgetsWords = PlatformTextInputInterceptor { request, next ->
    next.startInputMethod(object : PlatformTextInputMethodRequest {
        override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
            request.createInputConnection(outAttributes).also {
                outAttributes.inputType = outAttributes.inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
    })
}
