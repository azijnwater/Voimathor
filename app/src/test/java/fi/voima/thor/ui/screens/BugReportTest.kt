package fi.voima.thor.ui.screens

import fi.voima.thor.panel.root.StockReturn
import fi.voima.thor.panel.root.StockReturns
import fi.voima.thor.core.Crash
import fi.voima.thor.panel.controls.DisplayBrightnessInfo
import fi.voima.thor.replay.ClipLength
import fi.voima.thor.replay.ReplayAudio
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.ReplayQuality
import fi.voima.thor.replay.ReplayState
import fi.voima.thor.ui.assistant.PanelStatus
import fi.voima.thor.update.ReleaseApk
import fi.voima.thor.update.Release
import fi.voima.thor.update.UpdateProblem
import fi.voima.thor.update.UpdateState
import fi.voima.thor.update.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BugReportTest {
    @Test fun onlyLiteReportsProbeTheHardware() {
        var reads = 0
        val probe = { reads++; "hardware" }
        assertNull(BugReport.liteHardware(false, probe))
        assertEquals(0, reads)
        assertEquals("Thor Lite hardware" to "hardware", BugReport.liteHardware(true, probe))
        assertEquals(1, reads)
    }

    @Test fun failedSectionsKeepTheErrorTypeWithoutCopyingPrivateDetails() {
        val section = BugReport.liteHardware(true) { error("cannot read /sdcard/Download/secret.txt") }
        assertEquals("Thor Lite hardware" to "Could not read: IllegalStateException", section)
    }

    @Test fun oneTextWithTheAppTheDeviceAndEverySection() {
        val text = BugReport.text(
            about = listOf("App version" to "1.0.0 (100)", "Build type" to "release", "Build fingerprint" to "ayn/thor/kalama:13"),
            sections = listOf(
                "Panel connection" to BugReport.panelText(PanelStatus(helperConnected = true, rootAvailable = true, stockDisabled = true)),
                "Display" to "Display mode: dual (0)\n",
                "Power" to "Voimathor power diagnostics\nMode: AUTO\n",
                "Sleep" to "Voimathor sleep diagnostics\n",
            ),
        )
        assertTrue(
            text.startsWith(
                "Voimathor bug report\n${BugReport.PRIVACY}\nApp version: 1.0.0 (100)\nBuild type: release\nBuild fingerprint: ayn/thor/kalama:13\n",
            ),
        )
        val titles = Regex("-------- (.+) --------").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(listOf("Panel connection", "Display", "Power", "Sleep"), titles)
        assertTrue("Panel helper: connected\nRoot access: available\nStock assistant: replaced\n" in text)
        listOf("Display mode: dual (0)\n", "Voimathor power diagnostics\nMode: AUTO\n", "Voimathor sleep diagnostics").forEach { assertTrue(it in text) }
    }

    @Test fun theStockAssistantIsUnknownWhileTheHelperIsDown() {
        val panel = BugReport.panelText(PanelStatus(helperConnected = false, rootAvailable = false, stockDisabled = true))
        assertEquals("Panel helper: disconnected\nRoot access: unavailable\nStock assistant: unknown\n", panel)
    }

    @Test fun theReportSaysHowTheStockPanelCameBack() {
        fun line(r: StockReturns) = BugReport.panelText(PanelStatus(true, true, true, r)).lines()[3]
        assertEquals("Stock assistant came back: never (since the panel helper started)", line(StockReturns(0, 0, null)))
        assertEquals(
            "Stock assistant came back: 7 times, last 2 min ago, the same process, woken by something else (since the panel helper started)",
            line(StockReturns(7, 130, StockReturn.RUNS_AGAIN)),
        )
    }

    @Test fun panelSettingsUseTheNamesTheAppShows() {
        val text = BugReport.panelSettingsText(
            BugReport.PanelSettingsReport(
                replaceStock = true,
                press = fi.voima.thor.core.ShortcutAction.PANEL,
                pressTwice = fi.voima.thor.core.ShortcutAction.SCREENSHOT,
                hold = null,
                keyboardForTextFields = true,
                panelStyle = "Voima Style",
                font = "Fredoka",
                theme = "Dark OLED (3)",
                dimWhenIdle = true,
                bottomOffWhenIdle = false,
                pixelShift = false,
                opensOn = "Last page",
                reopenLastTilePage = false,
                accurateGameFps = true,
                fahrenheit = false,
            ),
        )
        assertEquals(
            """
            Use this panel for the AYN button: on
            Press: PANEL
            Press twice: SCREENSHOT
            Hold: nothing
            Keyboard for every text field: on
            Keyboard shows: type,game,touchpad
            Panel style: Voima Style
            Font: Fredoka
            Theme: Dark OLED (3)
            Dim when idle: on
            Bottom screen off when idle: off
            Pixel shift: off
            Opens on: Last page
            Reopen on the last tile page: off
            Accurate game FPS: on
            Temperature unit: Celsius

            """.trimIndent(),
            text,
        )
    }

    @Test fun displayShowsEachScreensBrightnessAsLinearAndPercent() {
        val text = BugReport.displayText(
            BugReport.DisplayReport(
                displayMode = 1,
                displaysOff = false,
                top = DisplayBrightnessInfo(brightness = 0.4f, min = 0f, max = 1f, adjustedBrightness = 0.4f),
                bottom = null,
                dualBrightnessLevel = 55,
                dualBrightnessActive = false,
                brightnessMode = 0,
                refreshRateHz = 120,
                maxRefreshRateHz = 120f,
            ),
        )
        assertEquals(
            """
            Display mode: top only (1)
            Displays off: no
            Top brightness: 0.4000 linear, 40 % (range 0.00..1.00, adjusted 0.4000)
            Bottom brightness: unknown
            dual_screen_brightness_level: 55
            Dual brightness: inactive
            screen_brightness_mode: manual (0)
            Refresh rate: 120 Hz (max 120 Hz)

            """.trimIndent(),
            text,
        )
    }

    @Test fun soundNamesTheDndModeAndWhetherMediaGetsThrough() {
        val text = BugReport.soundText(
            BugReport.SoundReport(
                mediaStep = 9,
                mediaMax = 15,
                secondaryLevel = null,
                dualVolumePercent = 60,
                dualVolumeActive = true,
                ringerMode = 2,
                zenMode = 2,
                dndAllowsMedia = false,
            ),
        )
        assertEquals(
            """
            Media volume: 9 / 15
            secondary_screen_volume_level: not set
            Dual volume: 60 % (active)
            Ringer mode: normal (2)
            Do Not Disturb: total silence (2)
            DND policy allows media: no

            """.trimIndent(),
            text,
        )
        assertTrue("Do Not Disturb: priority (1)" in BugReport.soundText(soundWithZen(1)))
        assertTrue("Do Not Disturb: alarms (3)" in BugReport.soundText(soundWithZen(3)))
        assertTrue("Do Not Disturb: off (0)" in BugReport.soundText(soundWithZen(0)))
    }

    @Test fun replayListsItsSettingsAndWhereClipsGo() {
        val text = BugReport.replayText(
            BugReport.ReplayReport(
                prefs = ReplayPrefs(enabled = true, length = ClipLength.M1, quality = ReplayQuality.P720_60, audio = ReplayAudio.GAME),
                state = ReplayState.Recording,
            ),
        )
        assertTrue(text.startsWith("Instant Replay: on\nMode: Always\nState: recording\n"))
        assertTrue("Quality: 720p60\nAudio: Game\nClip folder: Default folder\nScreenshot folder: Default folder\n" in text)
    }

    @Test fun theReportNeverNamesAFolderThePlayerPicked() {
        val prefs = ReplayPrefs(
            clipTree = "content://com.android.externalstorage.documents/tree/primary%3AJane%20Doe%20Clips",
            shotTree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3AJaneDoeShots",
        )
        val text = BugReport.text(
            about = listOf("App version" to "1.0.0 (100)"),
            sections = listOf("Replay" to BugReport.replayText(BugReport.ReplayReport(prefs, ReplayState.Off))),
        )
        assertTrue("Clip folder: Custom folder\nScreenshot folder: Custom folder\n" in text)
        listOf("Jane", "Doe", "1234-ABCD", "SD card", "externalstorage").forEach { assertTrue("leaks $it", it !in text) }
    }

    private fun soundWithZen(zen: Int) = BugReport.SoundReport(
        mediaStep = 0, mediaMax = 15, secondaryLevel = 7, dualVolumePercent = 50, dualVolumeActive = false,
        ringerMode = 2, zenMode = zen, dndAllowsMedia = true,
    )

    @Test fun aReportOverTheLimitLosesItsOldestLogLinesFirst() {
        val log = BugReport.logText((1..400).map { "12-18 00:00:00.000 1 1 W Tag: line $it ${"x".repeat(80)}" })
        val sections = listOf("Display" to "Display mode: dual (0)\n", "Power" to "Mode: AUTO\n", BugReport.LOG_TITLE to log)
        val text = BugReport.text(about = listOf("App version" to "1.0.0 (100)"), sections = sections, limit = 10_000)
        assertTrue(text.length <= 10_000)
        assertTrue("Display mode: dual (0)" in text && "Mode: AUTO" in text)
        assertTrue("line 400 " in text)
        assertTrue("line 1 " !in text)
        assertTrue(Regex("""\d+ older lines left out to keep the report short""").containsMatchIn(text))

        val small = BugReport.text(about = emptyList(), sections = sections.take(2), limit = 10_000)
        assertTrue("left out" !in small)
        val huge = BugReport.text(about = emptyList(), sections = listOf("Power" to "p".repeat(20_000)), limit = 10_000)
        assertEquals(10_000, huge.length)
        assertTrue(huge.endsWith("characters]\n"))
    }

    @Test fun crashesShowNewestFirstWithTimeThreadAndTrace() {
        val text = BugReport.crashesText(
            listOf(
                Crash(86_400_000L + 3_723_000L, "main", "java.lang.IllegalStateException", "java.lang.IllegalStateException: no panel\n  at A.b(A.kt:1)"),
                Crash(3_723_000L, "worker-2", "java.lang.NullPointerException", "java.lang.NullPointerException\n  at C.d(C.kt:9)"),
            ),
            TimeZone.getTimeZone("UTC"),
        )
        assertEquals(
            """
            1970-01-02 01:02:03 on main: java.lang.IllegalStateException
            java.lang.IllegalStateException: no panel
              at A.b(A.kt:1)

            1970-01-01 01:02:03 on worker-2: java.lang.NullPointerException
            java.lang.NullPointerException
              at C.d(C.kt:9)

            """.trimIndent(),
            text,
        )
        assertEquals("None saved\n", BugReport.crashesText(emptyList()))
    }

    @Test fun logSaysWhoseLinesItHolds() {
        assertEquals(
            "Warnings and errors from Voimathor's own process, newest last; helper logs not included\nNone\n",
            BugReport.logText(emptyList()),
        )
    }

    @Test fun setupListsFirmwareUpdaterLaunchersKeyboardAppsAndAccess() {
        val text = BugReport.setupText(SETUP)
        assertEquals(
            """
            ro.build.display.id: Thor_V1.0.0.377_20260206_165408_user
            ro.fota.version: 1.0.0.377
            ro.build.aynversion.release: unknown
            Security patch: 2024-01-01
            Uptime: 1 d 2 h 5 min
            Update channel: Nightly
            Updater: up to date
            Settings format: 1
            Top screen launcher: rip.moth.cocoonshell
            Bottom screen launcher: none chosen
            Keyboard: com.google.android.inputmethod.latin
            Other apps that matter: io.github.sds100.keymapper (remaps buttons)
            Access, Root access: allowed
            Access, Usage access: not allowed
            Accessibility service: Voimathor has none

            """.trimIndent(),
            text,
        )
        assertTrue("Other apps that matter: none installed" in BugReport.setupText(SETUP.copy(reportedApps = emptyList())))
    }

    @Test fun updaterStatesReadPlainly() {
        val release = Release(Version(1, 0, 2), ReleaseApk("Voimathor-1.0.2.apk", 1, null, "https://example.invalid/a"))
        assertEquals("1.0.2 available", BugReport.updaterText(UpdateState.Available(release)))
        assertEquals("off in this build", BugReport.updaterText(UpdateState.Off.DEBUG))
        assertEquals(
            "failed: Can't reach GitHub (timeout to <ip>)",
            BugReport.updaterText(UpdateState.Failed(UpdateProblem.OFFLINE, "timeout to 140.82.121.6")),
        )
    }

    @Test fun healthShowsMemoryStorageHeatAndBattery() {
        val text = BugReport.healthText(
            BugReport.HealthReport(
                ramAvailBytes = 5L * 1_073_741_824, ramTotalBytes = 12L * 1_073_741_824, lowMemory = false, appPssKb = 190 * 1024,
                storageFreeBytes = 100L * 1_073_741_824, storageTotalBytes = 228L * 1_073_741_824,
                thermalStatus = 1, batteryPercent = 78, batteryTenthsC = 312,
            ),
        )
        assertEquals(
            """
            RAM: 5.0 GB free of 12.0 GB
            Voimathor memory: 190 MB (app process; helpers not included)
            Storage: 100.0 GB free of 228.0 GB
            Thermal status: light (1)
            Battery: 78 %, 31.2 °C

            """.trimIndent(),
            text,
        )
    }

    @Test fun healthReportIncludesAppStorageBreakdownWithoutFileNames() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val secretFile = java.io.File(ctx.filesDir, "my-private-game-save.dat")
        secretFile.writeBytes(ByteArray(4096))
        try {
            val storage = BugReport.readAppStorage(ctx)
            val text = BugReport.healthText(
                BugReport.HealthReport(
                    ramAvailBytes = 4L * 1024 * 1024 * 1024,
                    ramTotalBytes = 12L * 1024 * 1024 * 1024,
                    lowMemory = false,
                    appPssKb = 65_536,
                    storageFreeBytes = 100L * 1024 * 1024 * 1024,
                    storageTotalBytes = 256L * 1024 * 1024 * 1024,
                    appStorage = storage.copy(
                        androidAppBytes = 7_700_000L,
                        androidDataBytes = 8_246_337_208L,
                        androidCacheBytes = 2_048_000L,
                    ),
                    thermalStatus = 0,
                    batteryPercent = 80,
                    batteryTenthsC = 300,
                ),
            )
            assertTrue("App storage (Android): app 7.34 MB, data 7.68 GB, cache 1.95 MB" in text)
            assertTrue("App folders: " in text)
            assertTrue("files " in text)
            assertTrue("my-private-game-save.dat" !in text)
        } finally {
            secretFile.delete()
        }
    }

    private companion object {
        val SETUP = BugReport.SetupReport(
            firmware = listOf(
                "ro.build.display.id" to "Thor_V1.0.0.377_20260206_165408_user",
                "ro.fota.version" to "1.0.0.377",
                "ro.build.aynversion.release" to null,
            ),
            securityPatch = "2024-01-01",
            uptimeMs = (26 * 60 + 5) * 60_000L,
            updateChannel = "Nightly",
            updater = "up to date",
            settingsFormat = 1,
            topLauncher = "rip.moth.cocoonshell",
            bottomLauncher = null,
            keyboard = "com.google.android.inputmethod.latin",
            reportedApps = listOf("io.github.sds100.keymapper (remaps buttons)"),
            access = listOf("Root access" to true, "Usage access" to false),
        )
    }
}
