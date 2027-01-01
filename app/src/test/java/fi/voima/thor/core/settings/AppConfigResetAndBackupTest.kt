package fi.voima.thor.core.settings

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.dual.Assistant
import fi.voima.thor.dual.ControllerShortcuts
import fi.voima.thor.lights.ChargingRule
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.InGameLights
import fi.voima.thor.lights.LightsSettings
import fi.voima.thor.lights.LightsStore
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Speed
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.keyboard.TypeLayout
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelLayoutStore
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.auto.AutoMemory
import fi.voima.thor.power.auto.PrefsMemoryStorage
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.OverlayLayout
import fi.voima.thor.power.store.OverlayPosition
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ClipLength
import fi.voima.thor.replay.ReplayAudio
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.ReplayQuality
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.SleepHost
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.timeToGoWrong
import fi.voima.thor.ui.setup.seedStarterPanelIfFresh
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.WifiDebugLog
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.update.UpdateChannel
import fi.voima.thor.update.Updater
import fi.voima.thor.waitUntil
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.CustomSwatches
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.theme.PanelThemeId
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppConfigResetAndBackupTest {
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        VoimaSettings.resetForTest()
        ReplaySettings.resetForTest()
    }

    @Test
    fun resetAllClearsEveryStoreIncludingCeAndDeAndEmitsDefaults() {
        populateAllStores()

        AppConfigResetter.resetAll(ctx)

        // Core & Direct Boot onboarding
        assertEquals(Settings(), VoimaSettings.get(ctx).value)
        assertFalse(DirectBootOnboarding.isDone(ctx))
        assertTrue(ctx.getSharedPreferences(Assistant.PREFS_NAME, Context.MODE_PRIVATE).all.isEmpty())

        // Panel prefs (both CE and DE) + layout (both DE and legacy CE)
        val runtime = PanelRuntime.get(ctx)
        assertEquals(PanelLayout(), runtime.layout.value)
        assertTrue(runtime.oledPixelShift)
        assertFalse(runtime.oledIdleAutoDim)
        assertEquals(0, runtime.overlayTransparencyPercent)
        assertEquals(PanelRuntime.DEFAULT_BLUR_PERCENT, runtime.overlayBlurPercent)
        assertTrue(runtime.replaceStockPreferred)
        assertTrue(ctx.getSharedPreferences(PanelPrefs.PREFS_NAME, Context.MODE_PRIVATE).all.isEmpty())
        assertTrue(
            ctx.createDeviceProtectedStorageContext()
                .getSharedPreferences(PanelPrefs.PREFS_NAME, Context.MODE_PRIVATE).all.isEmpty(),
        )
        assertTrue(ctx.getSharedPreferences(PanelLayoutStore.PREFS_NAME, Context.MODE_PRIVATE).all.isEmpty())
        assertTrue(
            ctx.createDeviceProtectedStorageContext()
                .getSharedPreferences(PanelLayoutStore.PREFS_NAME, Context.MODE_PRIVATE).all.isEmpty(),
        )

        // Fresh starter tiles should seed again just like a clean install
        assertTrue(seedStarterPanelIfFresh(ctx, VoimaCore.get(ctx), runtime))

        // Power + Auto memory
        assertEquals(PowerSettings(), VoimaPower.of(ctx).store.value)
        assertTrue(ctx.getSharedPreferences(PrefsMemoryStorage.FILE, Context.MODE_PRIVATE).all.isEmpty())

        // Lights
        assertEquals(LightsSettings(), VoimaLights.of(ctx).store.value)
        assertEquals(LightsSettings(), VoimaLights.of(ctx).state.value.settings)

        // Replay
        assertEquals(ReplayPrefs(), ReplaySettings.get(ctx).value)

        // Sleep + auxiliary sleep stores
        assertEquals(SleepSettings.SUGGESTED, VoimaSleep.settings(ctx).value)
        for (file in SleepHost.SLEEP_PREFS_FILES) {
            assertTrue("Expected $file to be empty", ctx.getSharedPreferences(file, Context.MODE_PRIVATE).all.isEmpty())
        }

        // Updater
        assertTrue(Updater.get(ctx).autoUpdate.value)
        assertNull("nothing picked", Updater.get(ctx).pickedChannel)
        assertEquals(UpdateChannel.default(Updater.get(ctx).installed), Updater.get(ctx).channel.value)

        // Charge limit (voima_charge)
        assertTrue(ctx.getSharedPreferences(fi.voima.thor.power.charge.ChargeLimiter.FILE, Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test
    fun resetAllRestoresSavedChargingPowerLimitBeforeClearingPanelPrefs() {
        val runtime = PanelRuntime.get(ctx)
        android.provider.Settings.System.putInt(ctx.contentResolver, "charging_limit_power_limit", 18)
        android.provider.Settings.System.putInt(ctx.contentResolver, "is_charging_separation", 0)

        // Simulate ChargeLimiter engaging Direct Power Supply at the 80% cap.
        runtime.controls.setChargingSeparation(true)
        assertEquals(1, android.provider.Settings.System.getInt(ctx.contentResolver, "is_charging_separation", -1))
        assertEquals(0, android.provider.Settings.System.getInt(ctx.contentResolver, "charging_limit_power_limit", -1))
        assertTrue(runtime.prefs.chargingSeparation9vOverrideActive)
        assertEquals(18, runtime.prefs.savedChargingPowerLimit)

        // Mark ChargeLimiter as engaged (via prefs + fresh/active state) and set cap to 80%.
        val sticky = android.content.Intent(android.content.Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
            putExtra(android.os.BatteryManager.EXTRA_LEVEL, 80)
            putExtra(android.os.BatteryManager.EXTRA_PLUGGED, android.os.BatteryManager.BATTERY_PLUGGED_AC)
        }
        ctx.sendStickyBroadcast(sticky)
        android.provider.Settings.System.putInt(ctx.contentResolver, "is_charging_separation", 0)
        runtime.controls.setChargingSeparation(false)
        android.provider.Settings.System.putInt(ctx.contentResolver, "charging_limit_power_limit", 18)
        val limiter = fi.voima.thor.power.charge.ChargeLimiter.get(ctx)
        limiter.setCap(fi.voima.thor.power.charge.ChargeCap.P80)
        // Wait for the async engage write to finish before resetting.
        val engageDone = java.util.concurrent.CountDownLatch(1)
        runtime.prefs.writeAsync { engageDone.countDown() }
        assertTrue(engageDone.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(1, android.provider.Settings.System.getInt(ctx.contentResolver, "is_charging_separation", -1))
        assertEquals(0, android.provider.Settings.System.getInt(ctx.contentResolver, "charging_limit_power_limit", -1))

        AppConfigResetter.resetAll(ctx)

        assertEquals(0, android.provider.Settings.System.getInt(ctx.contentResolver, "is_charging_separation", -1))
        assertEquals(18, android.provider.Settings.System.getInt(ctx.contentResolver, "charging_limit_power_limit", -1))
        assertFalse("nothing left to give back", runtime.prefs.contains(PanelPrefs.KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE))
        assertFalse(runtime.prefs.contains(PanelPrefs.KEY_SAVED_CHARGING_POWER_LIMIT))
    }

    @Test
    fun resetAllKeepsTheChargingPowerLimitOwedWhileDirectPowerSupplyIsOn() {
        val runtime = PanelRuntime.get(ctx)
        val resolver = ctx.contentResolver
        runtime.controls.setChargingSeparation(false)
        android.provider.Settings.System.putInt(resolver, "charging_limit_power_limit", 18)
        assertTrue(runtime.controls.setChargingSeparation(true))
        assertEquals(0, android.provider.Settings.System.getInt(resolver, "charging_limit_power_limit", -1))

        AppConfigResetter.resetAll(ctx)

        assertEquals("the player turned it on", 1, android.provider.Settings.System.getInt(resolver, "is_charging_separation", -1))
        assertTrue(runtime.controls.setChargingSeparation(false))
        assertEquals(0, android.provider.Settings.System.getInt(resolver, "is_charging_separation", -1))
        assertEquals(18, android.provider.Settings.System.getInt(resolver, "charging_limit_power_limit", -1))
    }

    /** The limit turned it on, the closed lid turned it off, and the charger was pulled: the level is still to be given back. */
    @Test
    fun resetAllRestoresTheChargingPowerLimitTheLidStillHolds() {
        val runtime = PanelRuntime.get(ctx)
        android.provider.Settings.System.putInt(ctx.contentResolver, "charging_limit_power_limit", 18)
        android.provider.Settings.System.putInt(ctx.contentResolver, "is_charging_separation", 0)
        runtime.controls.setChargingSeparation(true)
        android.provider.Settings.System.putInt(ctx.contentResolver, "is_charging_separation", 0)
        ctx.getSharedPreferences(fi.voima.thor.power.charge.ChargeLimiter.FILE, Context.MODE_PRIVATE).edit()
            .putInt("cap", 80).putBoolean("release_after_lid", true).commit()

        AppConfigResetter.resetAll(ctx)

        assertEquals(0, android.provider.Settings.System.getInt(ctx.contentResolver, "is_charging_separation", -1))
        assertEquals(18, android.provider.Settings.System.getInt(ctx.contentResolver, "charging_limit_power_limit", -1))
        assertTrue(ctx.getSharedPreferences(fi.voima.thor.power.charge.ChargeLimiter.FILE, Context.MODE_PRIVATE).all.isEmpty())
    }

    /** The write can fail, and Voimathor can end before it. */
    @Test
    fun aResetKeepsTheNoteUntilTheLimitsDirectPowerSupplyIsOff() {
        val runtime = PanelRuntime.get(ctx)
        android.provider.Settings.System.putInt(ctx.contentResolver, "is_charging_separation", 1)
        val file = ctx.getSharedPreferences(fi.voima.thor.power.charge.ChargeLimiter.FILE, Context.MODE_PRIVATE)
        file.edit().putInt("cap", 80).putBoolean("engaged", true).putBoolean("armed", false).commit()
        val busy = java.util.concurrent.CountDownLatch(1)
        runtime.prefs.writeAsync { busy.await() }

        fi.voima.thor.power.charge.ChargeLimiter.get(ctx).releaseForReset()
        assertEquals(mapOf("release_after_lid" to true), file.all)

        busy.countDown()
        val done = java.util.concurrent.CountDownLatch(1)
        runtime.prefs.writeAsync { done.countDown() }
        assertTrue(done.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(0, android.provider.Settings.System.getInt(ctx.contentResolver, "is_charging_separation", -1))
        assertTrue(file.all.isEmpty())
    }

    @Test
    fun saveCopyWritesAValidBackupAndKeepsTheNewestThree() {
        val dir = java.io.File(ctx.filesDir, "backups")
        dir.deleteRecursively()
        val start = java.time.LocalDateTime.of(2026, 12, 17, 9, 0, 0)
        val files = (0L until 5L).map { AppConfigBackup.saveCopy(ctx, "before-switch", now = start.plusMinutes(it)) }
        assertEquals("before-switch-20261217-090000.json", files.first().name)
        val kept = dir.listFiles().orEmpty().map { it.name }.sorted()
        assertEquals(files.takeLast(3).map { it.name }, kept)
        assertTrue("atomic backup must leave no .tmp files", kept.none { it.endsWith(".tmp") })
        assertEquals(ConfigImportResult.Success, AppConfigBackup.validate(files.last().readText()))
    }

    @Test
    fun exportResetAndImportRoundTripsAllSettingsIncludingCeAndDe() {
        populateAllStores()

        val expectedCore = VoimaSettings.get(ctx).value
        val expectedUpdater = Updater.get(ctx).autoUpdate.value
        val expectedChannel = Updater.get(ctx).channel.value
        val runtime = PanelRuntime.get(ctx)
        val expectedLayout = runtime.layout.value
        val expectedTilesOrder = runtime.prefs.getString(PanelPrefs.KEY_QUICK_TILE_ORDER)
        val expectedTilesDisabled = runtime.prefs.getString(PanelPrefs.KEY_DISABLED_QUICK_TILES)
        val expectedPower = VoimaPower.of(ctx).store.value
        val expectedSleep = VoimaSleep.settings(ctx).value
        val expectedLights = VoimaLights.of(ctx).store.value
        val expectedReplay = ReplaySettings.get(ctx).value

        val json = AppConfigBackup.exportJson(ctx)
        val root = JSONObject(json)
        assertEquals(AppConfigBackup.FORMAT, root.getString("format"))
        assertEquals(AppConfigBackup.SCHEMA_VERSION, root.getInt("schemaVersion"))

        // Wipe everything back to defaults
        AppConfigResetter.resetAll(ctx)
        assertEquals(PowerSettings(), VoimaPower.of(ctx).store.value)
        assertEquals(LightsSettings(), VoimaLights.of(ctx).store.value)
        assertEquals(SleepSettings.SUGGESTED, VoimaSleep.settings(ctx).value)
        assertEquals(ReplayPrefs(), ReplaySettings.get(ctx).value)
        assertFalse(runtime.oledIdleAutoDim)
        assertEquals(PanelFont.DEFAULT, runtime.panelFont)
        assertEquals(CustomThemeColors.DEFAULT, runtime.customThemeColors)

        // Simulate user already completed onboarding before importing
        VoimaSettings.get(ctx).update { it.copy(onboardingDone = true) }

        val result = AppConfigBackup.importJson(ctx, json)
        assertEquals(ConfigImportResult.Success, result)

        // Onboarding flag preserved; stopWifiDebugLog restored
        assertTrue(VoimaSettings.get(ctx).value.onboardingDone)
        assertEquals(expectedCore.stopWifiDebugLog, VoimaSettings.get(ctx).value.stopWifiDebugLog)
        assertEquals(expectedUpdater, Updater.get(ctx).autoUpdate.value)
        assertEquals(expectedChannel, Updater.get(ctx).channel.value)

        // Panel layout & CE+DE prefs restored
        assertEquals(expectedLayout, runtime.layout.value)
        assertEquals(expectedTilesOrder, runtime.prefs.getString(PanelPrefs.KEY_QUICK_TILE_ORDER))
        assertEquals(expectedTilesDisabled, runtime.prefs.getString(PanelPrefs.KEY_DISABLED_QUICK_TILES))
        assertEquals(false, runtime.oledPixelShift)
        assertEquals(true, runtime.oledIdleAutoDim)
        assertEquals(45, runtime.overlayTransparencyPercent)
        assertEquals(65, runtime.overlayBlurPercent)
        assertEquals(ScreenshotTarget.TOP.value, runtime.screenshotTargetMode)
        assertEquals(true, runtime.screenshotCombineBoth)
        assertEquals(30, runtime.recordFps)
        assertEquals(false, runtime.replaceStockPreferred)
        assertEquals(PanelStyle.VOIMA, runtime.panelStyle)
        assertEquals(PanelFont.FREDOKA, runtime.panelFont)
        assertEquals(CUSTOM_COLORS, runtime.customThemeColors)
        // The retired id 2 was migrated to Stock Dark on write.
        assertEquals(PanelThemeId.STOCK_DARK, runtime.themeId)

        // Verify DE mirror of voima_panel_prefs also has restored values
        val dePanelPrefs = ctx.createDeviceProtectedStorageContext()
            .getSharedPreferences(PanelPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        assertFalse(dePanelPrefs.getBoolean(PanelPrefs.KEY_OLED_PIXEL_SHIFT, true))
        assertTrue(dePanelPrefs.getBoolean(PanelPrefs.KEY_OLED_IDLE_AUTO_DIM, false))
        assertEquals(45, dePanelPrefs.getInt(PanelPrefs.KEY_OVERLAY_TRANSPARENCY_PERCENT, 0))

        // Power, saved profiles, per-game profiles, custom fan curve
        assertEquals(expectedPower, VoimaPower.of(ctx).store.value)

        // Sleep
        assertEquals(expectedSleep, VoimaSleep.settings(ctx).value)

        // Lights & custom presets
        assertEquals(expectedLights, VoimaLights.of(ctx).store.value)

        // Replay
        assertEquals(expectedReplay, ReplaySettings.get(ctx).value)
    }

    private val CUSTOM_COLORS = CustomThemeColors(
        background = CustomSwatches.BACKGROUNDS[3].argb,
        card = CustomSwatches.CARDS[6].argb,
        text = CustomSwatches.TEXTS[5].argb,
        tint = 0xFF654321.toInt(),
    )

    @Test
    fun anOldBackupKeepsTheCurrentStyleAndMigratesARetiredTheme() {
        val runtime = PanelRuntime.get(ctx)
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        val panel = root.getJSONObject("panel")
        panel.remove("panelStyle")
        panel.put("themeId", PanelThemeId.PURE_OLED)
        runtime.panelStyle = PanelStyle.VOIMA
        VoimaSettings.get(ctx).update { it.copy(onboardingDone = true) }

        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, root.toString()))

        assertEquals(PanelStyle.VOIMA, runtime.panelStyle)
        assertEquals(PanelThemeId.DARK_OLED, runtime.themeId)
    }

    /** The switch and the logger itself; a restore runs on the main thread, where root may not be asked. */
    @Test
    fun restoringOrResettingTheWifiLogSettingAlsoStopsOrStartsTheLogger() {
        // The logger is the Thor's; an unknown device's services are left alone.
        org.robolectric.shadows.ShadowBuild.setModel("AYN Thor")
        org.robolectric.shadows.ShadowBuild.setSystemOnChipModel("QCS8550")
        val before = RootClient.shared.transport
        val sent = CopyOnWriteArrayList<String>()
        RootClient.shared.transport = RootTransport { command ->
            if ("cnss_diag" in command && "ctl." in command) {
                sent += command + if (Looper.getMainLooper().isCurrentThread) " on main" else ""
            }
            null
        }
        fun awaitSent(vararg commands: String) {
            waitUntil("${commands.size} commands") { sent.size >= commands.size }
            assertEquals(commands.toList(), sent.toList())
        }
        try {
            VoimaSettings.get(ctx).update { it.copy(stopWifiDebugLog = true) }
            val backup = AppConfigBackup.exportJson(ctx)
            VoimaSettings.get(ctx).update { it.copy(stopWifiDebugLog = false) }

            AppConfigBackup.importJson(ctx, backup)
            awaitSent(WifiDebugLog.CMD_STOP)
            AppConfigBackup.importJson(ctx, backup)
            timeToGoWrong(200)
            awaitSent(WifiDebugLog.CMD_STOP)

            AppConfigResetter.resetAll(ctx)
            awaitSent(WifiDebugLog.CMD_STOP, WifiDebugLog.CMD_START)
        } finally {
            RootClient.shared.transport = before
        }
    }

    @Test
    fun importRejectsCorruptEmptyAndUnsupportedSchemaWithoutMutatingState() {
        val runtime = PanelRuntime.get(ctx)
        runtime.oledIdleAutoDim = true
        ReplaySettings.get(ctx).update { it.copy(length = ClipLength.M5) }

        val badInputs = listOf(
            "",
            "{ not valid json",
            """{"format":"other-app","schemaVersion":1}""",
            """{"format":"voimathor-config","schemaVersion":99,"core":{},"panel":{},"power":{},"sleep":{},"lights":{},"replay":{}}""",
            """{"format":"voimathor-config","schemaVersion":1,"core":{}}""",
        )

        for (bad in badInputs) {
            val res = AppConfigBackup.importJson(ctx, bad)
            assertTrue("Expected Error for input: $bad", res is ConfigImportResult.Error)
        }

        // Existing state must remain untouched
        assertTrue(runtime.oledIdleAutoDim)
        assertEquals(ClipLength.M5, ReplaySettings.get(ctx).value.length)
    }

    @Test
    fun importIgnoresNonPositiveCustomGpu() {
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        root.getJSONObject("power").put("customGpu", "invalid")
        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, root.toString()))
        assertNull(VoimaPower.of(ctx).store.value.customLimits.gpuKhz)

        root.getJSONObject("power").put("customGpu", 0)
        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, root.toString()))
        assertNull(VoimaPower.of(ctx).store.value.customLimits.gpuKhz)
    }

    /** A backup from a build where the quick menu had buttons of its own, next to one shortcut in the list. */
    private fun backupWithTheQuickMenusOwnButtons(): String {
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        root.getJSONObject("power").put("quickMenu", true).put("shortcut", org.json.JSONArray(listOf(314, 315)))
        root.getJSONObject("replay")
            .put("shortcuts", org.json.JSONArray("""[{"id":1,"action":"SAVE_CLIP","buttons":[310,311]}]"""))
        // Something to write in the step after power.
        root.getJSONObject("sleep").put("wifiOff", !VoimaSleep.settings(ctx).value.wifiOff)
        return root.toString()
    }

    private fun assertBothShortcutsAreThere() {
        val list = ReplaySettings.get(ctx).value.shortcuts
        assertEquals(ShortcutPick(ShortcutAction.QUICK_MENU), CaptureShortcuts.find(list, setOf(314, 315), ButtonPress.CLICK)?.action)
        assertEquals(ShortcutPick(ShortcutAction.SAVE_CLIP), CaptureShortcuts.find(list, setOf(310, 311), ButtonPress.HOLD)?.action)
        assertEquals(2, list.size)
    }

    private fun awaitTheMoveOutOfPower() =
        waitUntil("the quick menu's buttons to leave power") { VoimaPower.of(ctx).store.value.shortcut.isEmpty() }

    /** The buttons move into the shortcuts on another thread, here before the restore reaches Sleep. */
    @Test
    fun anOldBackupKeepsTheQuickMenusButtonsWhenTheyMoveDuringTheRestore() {
        val json = backupWithTheQuickMenusOwnButtons()
        ControllerShortcuts.installForTest(ctx, supported = false)
        var moved = false
        val sleepPrefs = ctx.getSharedPreferences("voima_sleep", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (!moved) awaitTheMoveOutOfPower()
            moved = true
        }
        sleepPrefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, json))
        } finally {
            sleepPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        }

        assertTrue("the restore has to write Sleep after the move", moved)
        assertBothShortcutsAreThere()
    }

    @Test
    fun aRestoreCutOffHalfwayKeepsTheQuickMenusButtonsAndCanBeDoneAgain() {
        val json = backupWithTheQuickMenusOwnButtons()
        val sleepPrefs = ctx.getSharedPreferences("voima_sleep", Context.MODE_PRIVATE)
        val cut = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> error("cut off") }
        sleepPrefs.registerOnSharedPreferenceChangeListener(cut)
        try {
            assertTrue(runCatching { AppConfigBackup.importJson(ctx, json) }.isFailure)
        } finally {
            sleepPrefs.unregisterOnSharedPreferenceChangeListener(cut)
        }

        // The next start reads what was stored and moves the buttons.
        ReplaySettings.resetForTest()
        ControllerShortcuts.installForTest(ctx, supported = false)
        awaitTheMoveOutOfPower()
        assertBothShortcutsAreThere()

        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, json))
        awaitTheMoveOutOfPower()
        assertBothShortcutsAreThere()
    }

    @Test
    fun backupRestoresFollowSystemAndKeepsTypingLanguageFromOlderBackup() {
        val runtime = PanelRuntime.get(ctx)
        runtime.keyboardLayout = TypeLayout.AUTO
        val followSystemJson = AppConfigBackup.exportJson(ctx)

        runtime.keyboardLayout = TypeLayout.RUSSIAN
        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, followSystemJson))
        assertEquals(TypeLayout.AUTO, runtime.keyboardLayout)

        runtime.keyboardLayout = TypeLayout.RUSSIAN
        val legacyJson = JSONObject(followSystemJson).apply {
            getJSONObject("panel").remove("keyboardLayout")
        }.toString()
        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, legacyJson))
        assertEquals(TypeLayout.RUSSIAN, runtime.keyboardLayout)

        val laterJson = JSONObject(followSystemJson).apply {
            getJSONObject("panel").put("keyboardLayout", "uk")
        }.toString()
        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, laterJson))
        assertEquals("a layout of a later version", TypeLayout.RUSSIAN, runtime.keyboardLayout)
    }

    private fun populateAllStores() {
        VoimaSettings.get(ctx).update { it.copy(onboardingDone = true, stopWifiDebugLog = true) }
        DirectBootOnboarding.setDone(ctx, true)
        ctx.getSharedPreferences(Assistant.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean("replayTilePlaced", true).commit()

        val runtime = PanelRuntime.get(ctx)
        runtime.setLayout(
            PanelLayout(
                columns = 5,
                rows = 3,
                toggleNames = false,
                fpsCard = false,
                readouts = Readouts.LINE,
                displayModes = false,
                brightness = false,
                volume = false,
                startPage = StartPage.SETTINGS,
            ),
        )
        // Also populate legacy CE layout prefs to ensure reset clears it too
        ctx.getSharedPreferences(PanelLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(PanelLayoutStore.KEY_COLUMNS, 5).commit()

        runtime.prefs.putString(PanelPrefs.KEY_QUICK_TILE_ORDER, "wifi,bluetooth,instant_replay")
        runtime.prefs.putString(PanelPrefs.KEY_DISABLED_QUICK_TILES, "mute")
        runtime.prefs.putString(PanelPrefs.KEY_KNOWN_QUICK_TILES, "wifi,bluetooth,instant_replay,mute")
        runtime.themeId = 2
        runtime.panelStyle = PanelStyle.VOIMA
        runtime.customAccentArgb = 0xFF123456.toInt()
        runtime.panelFont = PanelFont.FREDOKA
        runtime.customThemeColors = CUSTOM_COLORS
        runtime.overlayTransparencyPercent = 45
        runtime.overlayCardTransparencyPercent = 25
        runtime.overlayBlurPercent = 65
        runtime.oledPixelShift = false
        runtime.oledIdleAutoDim = true
        runtime.replaceStockPreferred = false
        runtime.hwShortPressEnabled = false
        runtime.hwLongPressEnabled = false
        runtime.rememberLastTab = false
        runtime.rememberLastQuickTogglePage = false
        runtime.noMoreCloseTip = true
        runtime.showLedBrightnessSlider = false
        runtime.showSwapScreensButton = false
        runtime.showEditButton = false
        runtime.showTasksButton = false
        runtime.accurateGameFps = false
        runtime.cpuFreqScalingMode = true
        runtime.tempFahrenheit = true
        runtime.screenshotTargetMode = ScreenshotTarget.TOP.value
        runtime.screenshotCombineBoth = true
        runtime.recordInternalAudio = false
        runtime.recordMicrophone = true
        runtime.recordFps = 30

        val power = VoimaPower.of(ctx)
        val savedSetup = power.createSetup("Quiet RPG", Limits(mapOf(0 to 1_500_000, 4 to 2_000_000), 500_000))
        power.replaceSettings(
            PowerSettings(
                manage = true,
                mode = PowerMode.CUSTOM,
                frameShare = FrameShare.HALF,
                priority = Priority.BALANCED,
                park = true,
                wattLimit = 9,
                customLimits = Limits(mapOf(0 to 1_400_000), 450_000),
                customGovernor = CustomGovernor.POWER_SAVE,
                selectedSetup = savedSetup.id,
                lowerClocksAsleep = true,
                fanMode = FanMode.CUSTOM,
                fanStyle = FanStyle.CURVE,
                fanCurve = listOf(FanPoint(40, 20), FanPoint(65, 55), FanPoint(85, 95)),
                fanShift = 10,
                holdTempC = 68,
                fanBatteryGuard = false,
                perGame = true,
                banner = false,
                overlay = true,
                overlayElements = setOf(OverlayElement.FPS, OverlayElement.POWER),
                overlayLayout = OverlayLayout.BLOCK,
                overlaySize = 115,
                overlayOpacity = 70,
                overlayPosition = OverlayPosition(120, 48),
                quickMenu = true,
                shortcut = listOf(102, 103),
                games = mapOf(
                    "com.example.game" to GameSettings(
                        pkg = "com.example.game",
                        mode = GameMode.Setup(savedSetup.id),
                        fan = FanMode.PERFORMANCE,
                        share = FrameShare.THIRD,
                        park = false,
                        priority = Priority.SMOOTH,
                        overlay = true,
                    ),
                ),
                setups = listOf(savedSetup),
            ),
        )
        AutoMemory(PrefsMemoryStorage(ctx)).remember("com.example.game", 60, 2)

        val lights = VoimaLights.of(ctx)
        lights.replaceSettings(
            LightsSettings(
                manage = true,
                look = Look(
                    effect = Effect.BREATHE,
                    same = false,
                    left = Rgb(0x11, 0x22, 0x33),
                    right = Rgb(0xAA, 0xBB, 0xCC),
                    speed = Speed.FAST,
                    whileCharging = ChargingRule.BEAT,
                ),
                inGame = InGameLights.DIM,
                flashOnReplaySave = false,
            ),
        )
        lights.saveAsPreset()

        ReplaySettings.get(ctx).update {
            ReplayPrefs(
                enabled = true,
                length = ClipLength.M5,
                quality = ReplayQuality.P1080_60,
                audio = ReplayAudio.GAME_AND_MIC,
            )
        }

        VoimaSleep.replaceSettings(
            ctx,
            SleepSettings(
                enabled = true,
                wifiOff = true,
                bluetoothOff = true,
                batterySaverOn = true,
                delayMs = 5 * 60_000L,
                batteryCondition = true,
                batteryBelow = 40,
                notChargingOnly = true,
                timeCondition = true,
                fromMinute = 22 * 60,
                untilMinute = 6 * 60,
                lidStayAsleep = true,
                lidCharge = true,
            ),
        )
        for (file in SleepHost.SLEEP_PREFS_FILES) {
            if (file != "voima_sleep") {
                ctx.getSharedPreferences(file, Context.MODE_PRIVATE).edit().putString("dummy", "1").commit()
            }
        }

        Updater.get(ctx).setAutoUpdate(false)
        Updater.get(ctx).setChannel(UpdateChannel.NIGHTLY)
    }
}
