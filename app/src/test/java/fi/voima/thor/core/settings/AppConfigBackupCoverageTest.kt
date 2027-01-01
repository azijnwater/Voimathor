package fi.voima.thor.core.settings

import fi.voima.thor.panel.controls.ControllerStyle
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.lights.ChargingRule
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.InGameLights
import fi.voima.thor.lights.LightsSettings
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Preset
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.ScreenArea
import fi.voima.thor.lights.Speed
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.keyboard.KeyboardColours
import fi.voima.thor.panel.media.MediaAccess
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.WallpaperPreset
import fi.voima.thor.power.charge.ChargeCap
import fi.voima.thor.power.charge.ChargeLimiter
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
import fi.voima.thor.power.store.SavedSetup
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ClipLength
import fi.voima.thor.replay.ReplayAudio
import fi.voima.thor.replay.ReplayMode
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.ReplayQuality
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.update.Changelog
import org.json.JSONObject
import fi.voima.thor.sound.EqualizerPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

/**
 * Every stored setting comes back from a backup, or is listed in [AppConfigBackup.NOT_BACKED_UP] with the reason.
 * A new settings field or panel preference key fails here until it is one or the other.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppConfigBackupCoverageTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val runtime get() = PanelRuntime.get(ctx)

    @Before fun setUp() {
        VoimaSettings.resetForTest()
        ReplaySettings.resetForTest()
    }

    private val setup = SavedSetup("s1", "Quiet RPG", mapOf(0 to 1_500_000), 500_000)

    private val core = Settings(sounds = false, betterSpeakers = true, saturation = 85, equalizer = EqualizerPreset.CUSTOM, equalizerCustom = listOf(6, 5, 3, 0, -1, -2, 0, 4, -10, 10), onboardingDone = true, stopWifiDebugLog = true, advancedSettings = true, appTheme = AppTheme.DARK, buttonLook = ButtonLook.PLAYSTATION, archeryRecord = 186)

    private val layout = PanelLayout(
        columns = 5, rows = 3, toggleNames = false, fpsCard = false, readouts = Readouts.LINE,
        displayModes = false, brightness = false, volume = false, startPage = StartPage.MODE,
        hidden = setOf("cpu"),
    ).let { it.copy(pages = it.parts) }

    private val power = PowerSettings(
        manage = false,
        mode = PowerMode.CUSTOM,
        frameShare = FrameShare.THIRD,
        priority = Priority.SMOOTH,
        park = false,
        wattLimit = 8,
        customLimits = Limits(mapOf(0 to 1_400_000), 450_000),
        customGovernor = CustomGovernor.POWER_SAVE,
        selectedSetup = setup.id,
        maxGpuTop = true,
        lowerClocksAsleep = true,
        fanMode = FanMode.QUIET,
        fanStyle = FanStyle.HOLD,
        fanCurve = listOf(FanPoint(40, 20), FanPoint(65, 55), FanPoint(85, 95)),
        fanShift = 10,
        holdTempC = 70,
        fanBatteryGuard = false,
        fanSlider = 70,
        fanSliderOn = true,
        fanSliderUsed = true,
        showThorsOwnFan = false,
        modesShown = setOf(PowerMode.BALANCED, PowerMode.UNDERCLOCK_LARGE),
        perGame = true,
        banner = false,
        overlay = true,
        overlayElements = setOf(OverlayElement.FPS, OverlayElement.TIME_LEFT),
        overlayLayout = OverlayLayout.BLOCK,
        overlaySize = 120,
        overlayOpacity = 70,
        overlayPosition = OverlayPosition(120, 48),
        quickMenu = true,
        shortcut = listOf(314, 315),
        games = mapOf(
            "com.example.game" to GameSettings(
                pkg = "com.example.game",
                mode = GameMode.Setup(setup.id),
                fan = FanMode.CUSTOM,
                fanSpeed = 45,
                share = FrameShare.QUARTER,
                park = false,
                priority = Priority.SMOOTH,
                overlay = true,
                wattLimit = 6,
                buttons = ControllerStyle.XBOX,
                gyro = fi.voima.thor.power.gyro.GyroConfig(
                    mode = fi.voima.thor.power.gyro.GyroMode.WHILE_HELD,
                    hold = fi.voima.thor.power.gyro.GyroHoldButton.L1,
                    sensitivity = 7,
                    invertY = true,
                ),
            ),
        ),
        setups = listOf(setup),
    ).normalized()

    private val sleep = SleepSettings(
        enabled = true, wifiOff = true, bluetoothOff = true, locationOff = false, batterySaverOn = true, deepDoze = true,
        powerOffAt = 5,
        pauseGame = true, pausedApps = setOf("com.discord", "org.mozilla.firefox"), delayMs = 5 * 60_000L,
        batteryCondition = true, batteryBelow = 40, notChargingOnly = true, timeCondition = true,
        fromMinute = 22 * 60, untilMinute = 6 * 60, lidStayAsleep = true, lidCharge = true,
        tailscale = true,
    )

    private val look = Look(
        effect = Effect.BREATHE, same = false, left = Rgb(0x11, 0x22, 0x33), right = Rgb(0xAA, 0xBB, 0xCC),
        speed = Speed.FAST, whileCharging = ChargingRule.BEAT,
        screenArea = ScreenArea.DYNAMIC, leftSpot = fi.voima.thor.lights.ScreenSpot(15, 25), rightSpot = fi.voima.thor.lights.ScreenSpot(85, 75),
    )

    private val lights = LightsSettings(
        manage = true,
        look = look,
        presets = listOf(Preset("mine", "Mine", look), Preset("spots", "Spots", look.copy(screenArea = ScreenArea.CUSTOM))),
        inGame = InGameLights.DIM,
        flashOnReplaySave = false,
    )

    private val replay = ReplayPrefs(
        enabled = true,
        mode = ReplayMode.GAMES_ONLY,
        length = ClipLength.M5,
        quality = ReplayQuality.P1080_60,
        audio = ReplayAudio.GAME_AND_MIC,
        clipTree = "content://tree/clips",
        shotTree = "content://tree/shots",
        shortcuts = CaptureShortcuts.decode("""[{"id":1,"action":"SAVE_CLIP","buttons":[314,315]}]"""),
        shortcutVibration = false,
    )

    /** Every panel preference a backup restores, at a value that is not its default. */
    private val panelValues: Map<String, Any> = mapOf(
        PanelPrefs.KEY_QUICK_TILE_ORDER to "wifi,bluetooth,instant_replay",
        PanelPrefs.KEY_DISABLED_QUICK_TILES to "mute",
        PanelPrefs.KEY_KNOWN_QUICK_TILES to "wifi,bluetooth,instant_replay,mute",
        PanelPrefs.KEY_QUICK_TILE_PAGE_STARTS to "bluetooth",
        PanelPrefs.KEY_HW_SHORT_PRESS_ENABLED to false,
        PanelPrefs.KEY_HW_LONG_PRESS_ENABLED to false,
        PanelPrefs.KEY_HW_PRESS_ACTION to "OPEN_APP com.example.app",
        PanelPrefs.KEY_HW_HOLD_ACTION to "SCREENSHOT",
        PanelPrefs.KEY_HW_DOUBLE_PRESS_ACTION to "SWAP_SCREENS",
        PanelPrefs.KEY_HW_PRESS_SCREEN to "OPEN_APP com.example.app BOTTOM",
        PanelPrefs.KEY_HW_HOLD_SCREEN to "VOLUME_UP BOTTOM",
        PanelPrefs.KEY_HW_DOUBLE_PRESS_SCREEN to "DIMMER TOP",
        PanelPrefs.KEY_REMEMBER_LAST_TAB to false,
        PanelPrefs.KEY_REMEMBER_LAST_QUICK_TOGGLE_PAGE to false,
        PanelPrefs.KEY_NO_MORE_CLOSE_TIP to true,
        PanelPrefs.KEY_FAN_MENU to "1,2",
        PanelPrefs.KEY_SHOW_LED_BRIGHTNESS_SLIDER to false,
        PanelPrefs.KEY_SHOW_SWAP_SCREENS_BUTTON to false,
        PanelPrefs.KEY_SWAP_STAY_APPS to "com.example.frontend,com.example.other",
        PanelPrefs.KEY_HOME_APP_TOP to "com.example.frontend",
        PanelPrefs.KEY_HOME_APP_BOTTOM to "com.example.notes",
        PanelPrefs.KEY_REPLACE_ANDROIDS_RECENTS to false,
        PanelPrefs.KEY_LINK_VOLUME to true,
        PanelPrefs.KEY_KEYBOARD_FOR_TEXT_FIELDS to true,
        PanelPrefs.KEY_KEYBOARD_LAYOUT to fi.voima.thor.panel.keyboard.TypeLayout.QWERTZ.id,
        PanelPrefs.KEY_KEYBOARD_LATIN to fi.voima.thor.panel.keyboard.TypeLayout.AZERTY.id,
        PanelPrefs.KEY_KEYBOARD_MODES to "type,touchpad",
        PanelPrefs.KEY_KEYBOARD_VIBRATE to true,
        PanelPrefs.KEY_KEYBOARD_CONTROLLER to true,
        PanelPrefs.KEY_KEYBOARD_SWIPE to false,
        PanelPrefs.KEY_KEYBOARD_PLACE to "full",
        PanelPrefs.KEY_KEYBOARD_THEME to fi.voima.thor.panel.theme.PanelThemeId.SAKURA,
        PanelPrefs.KEY_KEYBOARD_ACCENT to 0xFF66BB6A.toInt(),
        PanelPrefs.KEY_TOUCHPAD_TOUCHES to true,
        PanelPrefs.KEY_TWO_TOUCHPADS to true,
        PanelPrefs.KEY_SHOW_EDIT_BUTTON to false,
        PanelPrefs.KEY_SHOW_TASKS_BUTTON to false,
        PanelPrefs.KEY_SHOW_NETWORK_SPEED to false,
        PanelPrefs.KEY_SHOW_BATTERY_TIME_LEFT to false,
        PanelPrefs.KEY_SHOW_FRAME_TIME_GRAPH to false,
        PanelPrefs.KEY_SHOW_CONNECTION_ICONS to false,
        PanelPrefs.KEY_ACCURATE_GAME_FPS to false,
        PanelPrefs.KEY_CPU_FREQ_SCALING_MODE to true,
        PanelPrefs.KEY_TEMP_FAHRENHEIT to true,
        PanelPrefs.KEY_MINIMIZE_TARGET to "BOTH",
        PanelPrefs.KEY_SCREENSHOT_TARGET_MODE to ScreenshotTarget.TOP.value,
        PanelPrefs.KEY_SCREENSHOT_COMBINE_BOTH to true,
        PanelPrefs.KEY_APP_THEME_MODE to PanelThemeId.SUNSET,
        PanelPrefs.KEY_PANEL_STYLE to PanelStyle.VOIMA.id,
        PanelPrefs.KEY_CUSTOM_ACCENT_ARGB to 0xFF123456.toInt(),
        PanelPrefs.KEY_PANEL_FONT to fi.voima.thor.panel.theme.PanelFont.ATKINSON.id,
        PanelPrefs.KEY_CUSTOM_BACKGROUND_ARGB to fi.voima.thor.panel.theme.CustomSwatches.BACKGROUNDS[5].argb,
        PanelPrefs.KEY_CUSTOM_CARD_ARGB to fi.voima.thor.panel.theme.CustomSwatches.CARDS[7].argb,
        PanelPrefs.KEY_CUSTOM_TEXT_ARGB to fi.voima.thor.panel.theme.CustomSwatches.TEXTS[4].argb,
        PanelPrefs.KEY_CUSTOM_TINT_ARGB to 0xFF654321.toInt(),
        PanelPrefs.KEY_OVERLAY_TRANSPARENCY_PERCENT to 45,
        PanelPrefs.KEY_OVERLAY_CARD_TRANSPARENCY_PERCENT to 25,
        PanelPrefs.KEY_OVERLAY_BLUR_PERCENT to 65,
        PanelPrefs.KEY_OLED_PIXEL_SHIFT to false,
        PanelPrefs.KEY_OLED_IDLE_AUTO_DIM to true,
        PanelPrefs.KEY_BOTTOM_OFF_WHEN_IDLE to true,
        PanelRuntime.KEY_RECORD_INTERNAL_AUDIO to false,
        PanelRuntime.KEY_RECORD_MIC_AUDIO to true,
        PanelRuntime.KEY_RECORD_FPS to 30,
        PanelRuntime.KEY_REPLACE_STOCK_ASSISTANT to false,
        MediaAccess.ENABLED to true,
        PanelWallpaper.SOFTEN to false,
        PanelWallpaper.VERSION to -fi.voima.thor.panel.ui.WallpaperPreset.SUNSET.id.toLong(),
    )

    /** The panel preference keys the app declares, read from the classes that hold them. */
    private fun declaredPanelKeys(): Set<String> {
        fun constants(holder: Class<*>, prefix: String = "") = holder.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java && it.name.startsWith(prefix) }
            .map { it.isAccessible = true; it.get(null) as String }
        return buildSet {
            // The CE/DE mirror's own bookkeeping starts with "__".
            addAll(constants(PanelPrefs::class.java, "KEY_").filterNot { it.startsWith("__") })
            addAll(constants(MediaAccess::class.java))
            addAll(constants(PanelWallpaper::class.java))
            add(PanelRuntime.KEY_RECORD_INTERNAL_AUDIO)
            add(PanelRuntime.KEY_RECORD_MIC_AUDIO)
            add(PanelRuntime.KEY_RECORD_FPS)
            add(PanelRuntime.KEY_REPLACE_STOCK_ASSISTANT)
        }
    }

    @Test fun everyPanelKeyIsBackedUpOrExcluded() {
        val unclassified = declaredPanelKeys() - panelValues.keys - AppConfigBackup.NOT_BACKED_UP.keys
        assertEquals("Back these up in AppConfigBackup (and set them here) or list them in NOT_BACKED_UP", emptySet<String>(), unclassified)
        assertTrue(Changelog.LAST_SEEN in AppConfigBackup.NOT_BACKED_UP)
    }

    @Test fun everySettingsFieldIsSetAwayFromItsDefault() {
        assertEveryFieldSet(core, Settings())
        assertEveryFieldSet(layout, PanelLayout())
        assertEveryFieldSet(power, PowerSettings())
        assertEveryFieldSet(sleep, SleepSettings())
        assertEveryFieldSet(lights, LightsSettings())
        assertEveryFieldSet(look, Look())
        assertEveryFieldSet(replay, ReplayPrefs())
    }

    @Test fun everythingRoundTripsExceptTheExclusions() {
        VoimaSettings.get(ctx).update { core }
        runtime.setLayout(layout)
        panelValues.forEach { (key, value) -> put(key, value) }
        val power = VoimaPower.of(ctx)
        power.replaceSettings(this.power)
        ChargeLimiter.get(ctx).setCap(ChargeCap.P85)
        VoimaSleep.replaceSettings(ctx, sleep)
        VoimaLights.of(ctx).replaceSettings(lights)
        ReplaySettings.get(ctx).update { replay }
        val stored = panelValues.keys.associateWith { read(it) }

        val json = AppConfigBackup.exportJson(ctx)
        AppConfigResetter.resetAll(ctx)
        assertEquals(PowerSettings(), power.store.value)
        VoimaSettings.get(ctx).update { it.copy(onboardingDone = true) }
        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, json))

        assertEquals(core, VoimaSettings.get(ctx).value)
        assertEquals(layout, runtime.layout.value)
        panelValues.keys.forEach { assertEquals(it, stored[it], read(it)) }
        assertEquals(this.power, power.store.value)
        assertEquals(ChargeCap.P85, ChargeLimiter.get(ctx).cap.value)
        assertEquals(sleep, VoimaSleep.settings(ctx).value)
        assertEquals(lights, VoimaLights.of(ctx).store.value)
        // Save folders stay out: their grant belongs to the install that picked them.
        assertEquals(replay.copy(clipTree = null, shotTree = null), ReplaySettings.get(ctx).value)
    }

    /** Access to a picked folder belongs to this install, so a restore on it leaves the folders alone. */
    @Test fun aRestoreKeepsTheSaveFoldersOfThisInstall() {
        val json = AppConfigBackup.exportJson(ctx)
        ReplaySettings.get(ctx).update { replay }

        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, json))

        assertEquals(
            ReplayPrefs(clipTree = replay.clipTree, shotTree = replay.shotTree),
            ReplaySettings.get(ctx).value,
        )
    }

    @Test fun anOlderBackupKeepsWhatItDoesNotMention() {
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        root.getJSONObject("core").remove("appTheme")
        VoimaSettings.get(ctx).update { it.copy(appTheme = AppTheme.LIGHT) }
        root.getJSONObject("panel").apply { remove("mediaIsland"); remove("wallpaperSoften") }
        root.getJSONObject("power").apply { remove("chargeLimit") }
        runtime.prefs.putBoolean(MediaAccess.ENABLED, true)
        ChargeLimiter.get(ctx).setCap(ChargeCap.P80)

        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, root.toString()))

        assertEquals(AppTheme.LIGHT, VoimaSettings.get(ctx).value.appTheme)
        assertTrue(runtime.prefs.getBoolean(MediaAccess.ENABLED, false))
        assertEquals(ChargeCap.P80, ChargeLimiter.get(ctx).cap.value)
    }

    /** The settings new in 1.5.5. The screens of the AYN button's shortcuts are left out: they go with the action. */
    @Test fun aBackupFrom154KeepsTheNewSettings() {
        val inBackup = mapOf(
            PanelPrefs.KEY_KEYBOARD_LATIN to "keyboardLatin",
            PanelPrefs.KEY_KEYBOARD_MODES to "keyboardModes",
            PanelPrefs.KEY_KEYBOARD_VIBRATE to "keyboardVibrate",
            PanelPrefs.KEY_KEYBOARD_CONTROLLER to "keyboardController",
            PanelPrefs.KEY_KEYBOARD_SWIPE to "keyboardSwipe",
            PanelPrefs.KEY_KEYBOARD_PLACE to "keyboardPlace",
            PanelPrefs.KEY_KEYBOARD_THEME to "keyboardTheme",
            PanelPrefs.KEY_KEYBOARD_ACCENT to "keyboardAccent",
            PanelPrefs.KEY_TOUCHPAD_TOUCHES to "touchpadTouches",
            PanelPrefs.KEY_TWO_TOUCHPADS to "twoTouchpads",
            PanelPrefs.KEY_BOTTOM_OFF_WHEN_IDLE to "bottomOffWhenIdle",
        )
        val new = inBackup.keys + PanelPrefs.KEY_CUSTOM_TINT_ARGB
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        val panel = root.getJSONObject("panel")
        inBackup.values.forEach { assertTrue(it, panel.has(it)); panel.remove(it) }
        panel.getJSONObject("customTheme").remove("tint")
        new.forEach { put(it, panelValues.getValue(it)) }
        val before = new.associateWith { read(it) }

        load(root.toString())
        assertEquals(before, new.associateWith { read(it) })

        panel.remove("customTheme")
        load(root.toString())
        assertEquals("from before the Custom theme", before, new.associateWith { read(it) })
    }

    @Test fun aBackupFrom154KeepsTheNewPowerSettings() {
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        val inBackup = root.getJSONObject("power")
        listOf("modesShown", "maxGpuTop").forEach { assertTrue(it, inBackup.has(it)); inBackup.remove(it) }
        val now = VoimaPower.of(ctx)
        now.replaceSettings(power)

        load(root.toString())
        assertEquals(power.modesShown, now.store.value.modesShown)
        assertEquals(power.maxGpuTop, now.store.value.maxGpuTop)
        assertEquals("the rest is the backup's", PowerSettings().priority, now.store.value.priority)
    }

    /** 1.5.4 wrote no limit also while AYN's own 80 % box was ticked. */
    @Test fun noChargeLimitInABackupFrom154LeavesThePresentOne() {
        val limiter = ChargeLimiter.get(ctx)
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        val inBackup = root.getJSONObject("power").put("chargeLimit", 0)
        limiter.setCap(ChargeCap.P80)
        load(root.toString())
        assertEquals("from this version", ChargeCap.OFF, limiter.cap.value)

        limiter.setCap(ChargeCap.P80)
        inBackup.remove("modesShown")
        load(root.toString())
        assertEquals(ChargeCap.P80, limiter.cap.value)

        inBackup.put("chargeLimit", 70)
        load(root.toString())
        assertEquals(ChargeCap.P70, limiter.cap.value)
    }

    @Test fun aKeyboardPositionFromANewerVersionLeavesThePresentOne() {
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        root.getJSONObject("panel").put("keyboardPlace", "from_a_newer_version")
        runtime.prefs.putString(PanelPrefs.KEY_KEYBOARD_PLACE, "full")
        load(root.toString())
        assertEquals("full", runtime.prefs.getString(PanelPrefs.KEY_KEYBOARD_PLACE))
    }

    @Test fun aKeyboardThemeOrAccentFromANewerVersionLeavesThePresentOne() {
        val before = runtime.keyboardColours
        val mine = KeyboardColours(PanelThemeId.PAPER, 0xFFEC407A.toInt())
        runtime.keyboardColours = mine
        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        root.getJSONObject("panel").put("keyboardTheme", 9_000).put("keyboardAccent", 2)
        load(root.toString())
        assertEquals(mine, runtime.keyboardColours)
        runtime.keyboardColours = before
    }

    /** Some Thors have 1 stored or in a backup: a rainbow, which the keyboard had for a while. */
    @Test fun aRainbowKeyboardIsTheThemesOwnWhetherStoredOrLoaded() {
        val before = runtime.keyboardColours
        val plain = KeyboardColours(PanelThemeId.PAPER, KeyboardColours.THEMES_OWN)
        runtime.keyboardColours = KeyboardColours(PanelThemeId.PAPER, 1)
        assertEquals("stored", plain, runtime.keyboardColours)

        val root = JSONObject(AppConfigBackup.exportJson(ctx))
        root.getJSONObject("panel").put("keyboardAccent", 1)
        runtime.keyboardColours = KeyboardColours(PanelThemeId.PAPER, 0xFFEC407A.toInt())
        load(root.toString())
        assertEquals("loaded", plain, runtime.keyboardColours)
        runtime.keyboardColours = before
    }

    private var wallpaper: Long
        get() = runtime.prefs.getLong(PanelWallpaper.VERSION, 0)
        set(value) { runtime.prefs.putLong(PanelWallpaper.VERSION, value) }

    private fun load(json: String) = assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, json))

    @Test fun aBackupWithoutAWallpaperTakesVoimathorsOwnAway() {
        wallpaper = 0
        val json = AppConfigBackup.exportJson(ctx)
        PanelWallpaper.pick(ctx, runtime.prefs, WallpaperPreset.SUNSET)

        load(json)

        assertEquals(0L, wallpaper)
    }

    /** A photo is on this Thor only, so a backup can't bring it back. */
    @Test fun aBackupWithoutAWallpaperLeavesAPhoto() {
        wallpaper = 0
        val json = AppConfigBackup.exportJson(ctx)
        wallpaper = 3

        load(json)

        assertEquals(3L, wallpaper)
    }

    @Test fun aBackupThatNamesNoKnownWallpaperLeavesThePresentOne() {
        val sunset = -WallpaperPreset.SUNSET.id.toLong()
        wallpaper = 3
        val withAPhoto = AppConfigBackup.exportJson(ctx)
        val older = JSONObject(withAPhoto).apply { getJSONObject("panel").remove("wallpaper") }.toString()
        val newer = JSONObject(withAPhoto).apply { getJSONObject("panel").put("wallpaper", "FROM_A_NEWER_VERSION") }.toString()
        for (json in listOf(withAPhoto, older, newer)) {
            wallpaper = sunset
            load(json)
            assertEquals(sunset, wallpaper)
        }
    }

    private fun put(key: String, value: Any) = when (value) {
        is Boolean -> runtime.prefs.putBoolean(key, value)
        is Int -> runtime.prefs.putInt(key, value)
        is Long -> runtime.prefs.putLong(key, value)
        is String -> runtime.prefs.putString(key, value)
        else -> error("Unexpected type for $key")
    }

    private fun read(key: String): Any? = when (val v = panelValues.getValue(key)) {
        is Boolean -> runtime.prefs.getBoolean(key, !v)
        is Int -> runtime.prefs.getInt(key, v + 1)
        is Long -> runtime.prefs.getLong(key, v + 1)
        is String -> runtime.prefs.getString(key)
        else -> null
    }

    /** Fails on a field still at its default, so a new setting can't slip past [everythingRoundTripsExceptTheExclusions]. */
    private fun <T : Any> assertEveryFieldSet(value: T, default: T) {
        value.javaClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.forEach { f ->
            if (f.name in AppConfigBackup.NOT_BACKED_UP) return@forEach
            f.isAccessible = true
            assertNotEquals(
                "${value.javaClass.simpleName}.${f.name} is at its default here: back it up in AppConfigBackup and set it in this test, or list it in NOT_BACKED_UP",
                f.get(default),
                f.get(value),
            )
        }
    }
}
