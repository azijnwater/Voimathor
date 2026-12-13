package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.ToggleRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Behaviour settings for the bottom-screen panel. */
@Composable
internal fun GeneralPage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val scope = rememberCoroutineScope()

    Section("AYN button") {
        ToggleRow(
            "Use this panel for the AYN button",
            panel.stockDisabled,
            detail = if (panel.stockDisabled) null else "Off: the AYN button opens the stock panel",
        ) { replace ->
            panel.stockDisabled = replace
            scope.launch {
                withContext(Dispatchers.IO) { panel.runtime.applyReplaceStock(replace) }
                panel.refreshStatus()
            }
        }
        ToggleRow(
            "Press opens the panel",
            s.hwShortPressEnabled,
            enabled = panel.stockDisabled,
        ) { v -> panel.write { hwShortPressEnabled = v } }
        ToggleRow(
            "Hold turns off the bottom screen",
            s.hwLongPressEnabled,
            enabled = panel.stockDisabled,
        ) { v -> panel.write { hwLongPressEnabled = v } }
    }

    Section("Panel") {
        ToggleRow("Reopen on the last toggle page", s.rememberLastQuickTogglePage) { v ->
            panel.write { rememberLastQuickTogglePage = v }
        }
        ToggleRow("Confirm before the bottom screen turns off", s.showCloseBottomScreenTip) { v ->
            panel.write { noMoreCloseTip = !v }
        }
    }

    Section("Readouts") {
        ToggleRow("Measure the game's own fps", s.accurateGameFps) { v ->
            panel.write { accurateGameFps = v }
        }
        ChoiceRow(
            "CPU speed readout",
            null,
            listOf(false, true),
            s.cpuFreqScalingMode,
            { if (it) "Current limit" else "Chip maximum" },
        ) { v -> panel.write { cpuFreqScalingMode = v } }
        ChoiceRow(
            "Temperature unit",
            null,
            listOf(false, true),
            s.tempFahrenheit,
            { if (it) "Fahrenheit" else "Celsius" },
        ) { v -> panel.write { tempFahrenheit = v } }
    }

    Section("Screenshots") {
        ChoiceRow(
            "Screenshot captures",
            null,
            ScreenshotTarget.entries,
            ScreenshotTarget.fromValue(s.screenshotTargetMode),
            {
                when (it) {
                    ScreenshotTarget.TOP -> "Top screen"
                    ScreenshotTarget.BOTTOM -> "Bottom screen"
                    ScreenshotTarget.BOTH -> "Both screens"
                    ScreenshotTarget.ASK -> "Ask every time"
                }
            },
        ) { v -> panel.write { screenshotTargetMode = v.value } }
        ToggleRow("Join both screens", s.screenshotCombineBoth) { v ->
            panel.write { screenshotCombineBoth = v }
        }
    }
}
