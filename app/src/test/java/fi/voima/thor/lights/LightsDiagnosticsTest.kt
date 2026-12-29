package fi.voima.thor.lights

import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.core.About
import fi.voima.thor.core.Problem
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LightsDiagnosticsTest {
    private val look = Look(effect = Effect.CYCLE, speed = Speed.FAST)
    private val state = LightsState(
        supported = true,
        settings = LightsSettings(manage = true, look = look),
        hardware = Hardware("1,1", "#ff00E6FF,#ff3F6BFF", "0.8"),
        inEffect = InEffect.Playing(look, beat = true),
        helper = HelperStatus.Up(2),
        problem = null,
    )

    @Test fun section15sTextHasEveryPart() {
        val text = LightsDiagnostics.text(
            LightsDiagnosticsData(
                about = About("1.2 (12)", "Android 13 (API 33)", "AYN Thor", "QCS8550"),
                state = state,
                now = Hardware("1,1", "#ff00E6FF,#ff3F6BFF", "0.8"),
                player = PlayerStats(30, lastWriteAt = 9_000, writesLastMinute = 1_790, chip = true),
                elapsedNow = 12_000,
                ledger = LightsLedger(colourRecorded = true, colourBefore = "#ff00E6FF,#ff3F6BFF"),
                problems = listOf(Problem(0, "Could not write led_light_brightness_percent")),
            ),
        )
        for (part in listOf(
            "App version: 1.2 (12)", "Android: Android 13", "Model: AYN Thor",
            "Manage lights: on", "Effect: Cycle", "Speed: Fast", "Selected preset: Custom",
            "joystick_light_enabled: 1,1", "joystick_led_light_picker_color: #ff00E6FF,#ff3F6BFF", "led_light_brightness_percent: 0.8",
            "Brightness: 80%",
            "In effect: Cycle, battery beat", "Why: Battery color while charging", "Helper: up (connection 2)",
            "Frame rate: 30 a second", "Last write: 3 s ago", "Settings writes in the last minute: 1790", "Moving frames go to: the light chip",
            "Color before: #ff00E6FF,#ff3F6BFF",
            "Could not write led_light_brightness_percent",
        )) assertTrue("missing \"$part\" in\n$text", part in text)
    }

    @Test fun whatAGameChangedAndIsStillToBeGivenBackIsNamed() {
        fun text(ledger: LightsLedger) = LightsDiagnostics.text(
            LightsDiagnosticsData(
                about = null,
                state = state.copy(settings = LightsSettings(inGame = InGameLights.DIM, flashOnReplaySave = false)),
                now = Hardware(), player = null, elapsedNow = 0, ledger = ledger, problems = emptyList(),
            ),
        )
        val owed = text(LightsLedger(brightnessBeforeDim = "0.8", sticksOffInGame = true))
        for (part in listOf("While gaming: Dim", "Flash when a clip is saved: off", "Brightness before: 0.8", "Sticks before: on")) {
            assertTrue("missing \"$part\" in\n$owed", part in owed)
        }
        assertTrue("Sticks before: off" in text(LightsLedger(sticksOnInGame = true)))
        val none = text(LightsLedger())
        assertTrue(none, "== Ledger ==\nempty\n" in none && "before" !in none)
    }

    @Test fun theBugReportLeavesOutTheNamesThePlayerGaveToPresets() {
        val own = Preset("own-1", "Anna's red", look)
        val data = LightsDiagnosticsData(
            about = null,
            state = state.copy(settings = state.settings.copy(presets = listOf(own))),
            now = Hardware(), player = null, elapsedNow = 0, ledger = LightsLedger(), problems = emptyList(),
        )
        val text = LightsDiagnostics.text(data)
        assertTrue(text, "Selected preset: Anna's red\n" in text && "Own presets: Anna's red\n" in text)

        val report = LightsDiagnostics.text(data.copy(hidePresetNames = true))
        assertTrue(report, "Anna" !in report)
        assertTrue(report, "Selected preset: own-1\n" in report && "Own presets: own-1\n" in report)
        val builtIn = LightsDiagnostics.text(data.copy(state = state.copy(settings = LightsSettings(look = Presets.BUILT_INS[1].look)), hidePresetNames = true))
        assertTrue(builtIn, "Selected preset: Ice\n" in builtIn)
    }

    @Test fun theStateLineNamesWhatIsInEffect() {
        val line = LightsDiagnostics.stateLine(state, PlayerStats(30, 9_000, 1_790))
        for (part in listOf("manage=true", "inEffect=Cycle, battery beat", "helper=up (connection 2)", "fps=30", "lastWrite=9000", "brightness=80")) {
            assertTrue("missing $part in $line", part in line)
        }
    }
}
