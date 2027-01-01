package fi.voima.thor.core.settings

import fi.voima.thor.display.ScreenColors
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.R
import fi.voima.thor.core.Feature
import fi.voima.thor.core.Thor
import fi.voima.thor.core.str
import android.content.Context
import fi.voima.thor.core.WifiDebugLog
import fi.voima.thor.lights.ChargingRule
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.InGameLights
import fi.voima.thor.lights.LightsSettings
import fi.voima.thor.lights.LightsStore
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Preset
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.ScreenArea
import fi.voima.thor.lights.ScreenSpot
import fi.voima.thor.lights.Speed
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.media.MediaAccess
import fi.voima.thor.panel.model.MinimizeTarget
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.WallpaperPreset
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.charge.ChargeCap
import fi.voima.thor.power.charge.ChargeLimiter
import fi.voima.thor.sound.EqualizerPreset
import fi.voima.thor.sound.parseCurve
import fi.voima.thor.update.Changelog
import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.OverlayLayout
import fi.voima.thor.power.store.OverlayPosition
import fi.voima.thor.power.store.PowerJson
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ClipLength
import fi.voima.thor.replay.ReplayAudio
import fi.voima.thor.replay.ReplayMode
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.ReplayQuality
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.update.UpdateChannel
import fi.voima.thor.update.Updater
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Outcome of importing a Voimathor configuration backup JSON file. */
sealed interface ConfigImportResult {
    data object Success : ConfigImportResult
    data class Error(val message: String) : ConfigImportResult
}

/**
 * Versioned full-configuration export and import (`schemaVersion = 1`) covering every user-configurable
 * Voimathor store (panel CE+DE prefs & layout, power/fan/game profiles, charge limit, sleep, lights, replay, core,
 * updater).
 *
 * Excludes transient runtime state/logs and never touches Android permissions or user media; [NOT_BACKED_UP] lists
 * every stored value left out and why. A value missing from a backup, as in one written before it existed, gets its default,
 * except the ones that are null then in [ParsedBackup] and [PanelBackup]: those stay as they are.
 */
object AppConfigBackup {
    const val FORMAT = "voimathor-config"
    const val SCHEMA_VERSION = 1

    /** Shown after a restore: what a backup leaves out that a player may want back. */
    val RESTORED: String get() = str(R.string.settings_restored_save_folders_and_the)

    /** Marks a backup whose frame targets are fixed rates; older backups saved shares of the screen's rate. */
    private const val FIXED_TARGETS = "fixed"

    /**
     * Stored values a backup leaves out, by preference key or settings field, with the reason. `AppConfigBackupCoverageTest`
     * fails when a new key or field is neither restored by a backup nor listed here.
     */
    internal val NOT_BACKED_UP: Map<String, String> = mapOf(
        "onboardingDone" to "Setup state of this install; a restore never sends anyone back through setup",
        "clipTree" to "Save folder: its access grant belongs to this install",
        "shotTree" to "Save folder: its access grant belongs to this install",
        Changelog.LAST_SEEN to "Which changelog this install showed last; restoring it would hide or repeat What's new",
        PanelPrefs.KEY_KEYBOARD_RUSSIAN to "Which language was typed last; the Layout setting is the choice",
        PanelPrefs.KEY_DUAL_BRIGHTNESS_ACTIVE to "Follows the Thor's displays, not a choice",
        PanelPrefs.KEY_DUAL_VOLUME_ACTIVE to "Follows the Thor's speakers, not a choice",
        PanelPrefs.KEY_DUAL_VOLUME_PERCENT to "Follows the Thor's speakers, not a choice",
        PanelPrefs.KEY_MUTED_TOP_STEP to "Follows the Thor's speakers, not a choice",
        PanelPrefs.KEY_MUTED_BOTTOM_VOLUME to "Follows the Thor's speakers, not a choice",
        PanelPrefs.KEY_MUTED_TOGETHER to "Follows the Thor's speakers, not a choice",
        PanelPrefs.KEY_SAVED_DUAL_SCREEN_FOCUS_LOCK to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_SAVED_ENABLE_SYSTEM_KEY_FOCUS_LOCK to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_SINGLE_SCREEN_FOCUS_OVERRIDE_ACTIVE to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_RECENTS_FOCUS_LOCK_OVERRIDE_ACTIVE to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_SAVED_RECENTS_FOCUS_LOCK to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_SAVED_RECENTS_ENABLE_SYSTEM_KEY_FOCUS_LOCK to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_SAVED_WALLPAPER_DIM to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_CHARGING_SEPARATION_9V_OVERRIDE_ACTIVE to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_SAVED_CHARGING_POWER_LIMIT to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_CHARGING_SEPARATION_INTERRUPTED to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_SAVED_DUAL_SCREEN_IME_PIN_MODE to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_SAVED_UNUSED_TOUCH_LOCK to "Saved to put the Thor back; belongs to the bottom screen as it is now",
        PanelPrefs.KEY_KEYGUARD_SAVED_IME_PIN_MODE to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_LAST_UNLOCKED_IME_PIN_MODE to "Saved to put the Thor back; belongs to this boot",
        PanelPrefs.KEY_LAST_IME_PIN_BOOT_COUNT to "Saved to put the Thor back; belongs to this boot",
        ChargeLimiter.KEY_RELEASE_AFTER_LID to "Saved to put the Thor back; belongs to the lid as it is now",
    )

    fun suggestedFileName(date: LocalDate = LocalDate.now()): String =
        "voimathor-config-${date.format(DateTimeFormatter.ISO_LOCAL_DATE)}.json"

    /** Serializes all user-configurable Voimathor settings into pretty-printed versioned JSON. */
    fun exportJson(context: Context): String {
        val app = context.applicationContext
        val root = JSONObject().apply {
            put("format", FORMAT)
            put("schemaVersion", SCHEMA_VERSION)
            put("core", exportCore(VoimaSettings.get(app).value).put("language", AppLanguage.picked(app).tag))
            put("updater", exportUpdater(Updater.get(app)))
            put("panel", exportPanel(PanelRuntime.get(app)))
            put("power", exportPower(VoimaPower.of(app).store.value, ChargeLimiter.get(app).cap.value))
            put("sleep", exportSleep(VoimaSleep.settings(app).value))
            put("lights", exportLights(VoimaLights.of(app).store.value))
            put("replay", exportReplay(ReplaySettings.get(app).value))
        }
        return root.toString(2)
    }

    /**
     * Writes [exportJson] to `files/backups/<prefix>-<time>.json` in app storage and keeps the newest [keep] copies with
     * that prefix. The updater saves one before going back from a nightly to Stable.
     */
    fun saveCopy(context: Context, prefix: String, keep: Int = 3, now: LocalDateTime = LocalDateTime.now()): File {
        val dir = File(context.applicationContext.filesDir, "backups").apply { mkdirs() }
        val file = File(dir, "$prefix-${now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.json")
        val tmp = File(dir, "${file.name}.tmp")
        try {
            tmp.writeText(exportJson(context))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
        // The time stamp sorts as text.
        dir.listFiles { f -> f.name.startsWith("$prefix-") && f.name.endsWith(".json") }.orEmpty()
            .sortedByDescending { it.name }.drop(keep).forEach { it.delete() }
        return file
    }

    /**
     * Validates [json] completely before mutating any store. On success, writes to both CE and DE
     * stores where applicable and refreshes all live in-memory repositories immediately.
     */
    fun importJson(context: Context, json: String): ConfigImportResult {
        val parsed = parse(json).getOrElse { err ->
            return ConfigImportResult.Error(err.message ?: str(R.string.this_file_isnt_a_valid_voimathor_backup))
        }
        val app = context.applicationContext

        // 1. Core (keep onboardingDone as-is so importing never locks the user out)
        val stoppedWifiLog = VoimaSettings.get(app).value.stopWifiDebugLog
        VoimaSettings.get(app).update {
            it.copy(
                stopWifiDebugLog = parsed.stopWifiDebugLog,
                advancedSettings = parsed.advancedSettings ?: it.advancedSettings,
                appTheme = parsed.appTheme ?: it.appTheme,
                buttonLook = parsed.buttonLook ?: it.buttonLook,
                sounds = parsed.sounds ?: it.sounds,
                betterSpeakers = parsed.betterSpeakers ?: it.betterSpeakers,
                saturation = parsed.saturation ?: it.saturation,
                equalizer = if (parsed.hasEqualizer) parsed.equalizer else it.equalizer,
                equalizerCustom = parsed.equalizerCustom ?: it.equalizerCustom,
                // A backup never takes away a better score.
                archeryRecord = maxOf(parsed.archeryRecord, it.archeryRecord),
            )
        }
        if (parsed.stopWifiDebugLog != stoppedWifiLog) WifiDebugLog.applySetting(app)

        parsed.language?.let { AppLanguage.pick(app, it) }

        // 2. Updater
        Updater.get(app).setAutoUpdate(parsed.autoUpdate)
        parsed.updateChannel?.let { Updater.get(app).setChannel(it) }

        // 3. Panel (PanelPrefs mirrors every write to both CE and DE; PanelLayoutStore writes DE)
        applyPanel(context, PanelRuntime.get(app), parsed.panel)

        // 4. Replay (the save folders aren't in a backup, so the ones picked on this install stay). Before power: an old
        // backup's quick menu buttons move from there into these shortcuts on another thread, as soon as power has them.
        ReplaySettings.get(app).update { parsed.replay.copy(clipTree = it.clipTree, shotTree = it.shotTree) }

        // 5. Power. Targets from a backup written before they were fixed rates keep the fps they ran at.
        val power = if (parsed.fixedTargets) parsed.power else fixTargets(parsed.power, VoimaPower.of(app).state.value.screenHz)
        val own = VoimaPower.of(app).store.value
        VoimaPower.of(app).replaceSettings(
            power.copy(maxGpuTop = parsed.maxGpuTop ?: own.maxGpuTop, modesShown = parsed.modesShown ?: own.modesShown),
        )
        VoimaPower.of(app).store.markTargetsFixed()
        parsed.chargeLimit?.let { ChargeLimiter.get(app).setCap(it) }

        // 6. Sleep
        VoimaSleep.replaceSettings(app, parsed.sleep)

        // 7. Lights
        VoimaLights.of(app).replaceSettings(parsed.lights)

        return ConfigImportResult.Success
    }

    /** Validates [json] without modifying any app settings. */
    fun validate(json: String): ConfigImportResult =
        parse(json).fold(
            onSuccess = { ConfigImportResult.Success },
            onFailure = { ConfigImportResult.Error(it.message ?: str(R.string.this_file_isnt_a_valid_voimathor_backup)) },
        )

    // ---- The look: what a shared setup can change ------------------------------------------------------------------

    /** The wallpaper of a look or a backup saved without one. Older backups say nothing then. */
    internal const val NO_WALLPAPER = "NONE"

    /** The pages of a look whose parts are at their fixed places. A backup leaves them out. */
    internal const val FIXED_PAGES = ""

    /** The keys of a backup's panel section that a shared setup can set. */
    private val LOOK_KEYS = arrayOf(
        "layout", "tiles", "themeId", "panelStyle", "customAccentArgb", "panelFont", "customTheme",
        "overlayTransparencyPercent", "overlayCardTransparencyPercent", "overlayBlurPercent", "wallpaper", "wallpaperSoften",
    )

    /** How the panel looks and what the sticks show, as a backup holds it. A photo is not in it. */
    internal fun exportLook(context: Context): JSONObject {
        val app = context.applicationContext
        val runtime = PanelRuntime.get(app)
        val panel = JSONObject(exportPanel(runtime), LOOK_KEYS)
        panel.getJSONObject("layout").let { if (!it.has("pages")) it.put("pages", FIXED_PAGES) }
        return JSONObject()
            .put("panel", panel)
            .put("lights", JSONObject(exportLights(VoimaLights.of(app).store.value), arrayOf("manage", "look")))
    }

    /** Puts [look], in the form of [exportLook], over the player's own. What it leaves out stays, and so does the start page. */
    internal fun applyLook(context: Context, look: JSONObject) {
        val app = context.applicationContext
        look.optJSONObject("panel")?.let { panel ->
            val runtime = PanelRuntime.get(app)
            val all = exportPanel(runtime)
            for (key in panel.keys()) {
                val inside = key == "layout" || key == "customTheme"
                all.put(key, if (inside) all.getJSONObject(key).putAll(panel.getJSONObject(key)) else panel.get(key))
            }
            val p = parsePanel(all)
            if (panel.optString("wallpaper") == NO_WALLPAPER) PanelWallpaper.remove(app, runtime.prefs)
            applyPanelLook(app, runtime, p.copy(layout = p.layout.copy(startPage = runtime.layout.value.startPage)))
        }
        look.optJSONObject("lights")?.let { lights ->
            val core = VoimaLights.of(app)
            val all = exportLights(core.store.value)
            lights.optJSONObject("look")?.let { all.getJSONObject("look").putAll(it) }
            if (lights.has("manage")) all.put("manage", lights.optBoolean("manage"))
            core.replaceSettings(parseLights(all))
        }
    }

    private fun JSONObject.putAll(other: JSONObject) = apply { other.keys().forEach { put(it, other.get(it)) } }

    // ---- Export helpers --------------------------------------------------------------------------------------------

    private fun exportCore(s: Settings) = JSONObject().apply {
        put("stopWifiDebugLog", s.stopWifiDebugLog)
        put("advancedSettings", s.advancedSettings)
        put("appTheme", s.appTheme.name)
        put("buttonLook", s.buttonLook.name)
        put("sounds", s.sounds)
        put("betterSpeakers", s.betterSpeakers)
        put("saturation", s.saturation)
        // Always there, so that a backup made with it off also turns it off.
        put("equalizer", s.equalizer?.name ?: "")
        s.equalizerCustom?.let { put("equalizerCustom", it.joinToString(",")) }
        if (s.archeryRecord > 0) put("archeryRecord", s.archeryRecord)
    }

    private fun exportUpdater(updater: Updater) = JSONObject().apply {
        put("autoUpdate", updater.autoUpdate.value)
        // Left out while nothing is picked: loading the backup must not look like a choice.
        updater.pickedChannel?.let { put("channel", it.key) }
    }

    internal fun exportLayout(layout: PanelLayout) = JSONObject().apply {
        put("columns", layout.columns)
        put("rows", layout.rows)
        put("toggleNames", layout.toggleNames)
        put("fpsCard", layout.fpsCard)
        put("readouts", layout.readouts.name)
        put("displayModes", layout.displayModes)
        put("brightness", layout.brightness)
        put("volume", layout.volume)
        put("startPage", layout.startPage.name)
        layout.pages?.let { put("pages", PanelGrid.encode(it)) }
        put("hidden", JSONArray(layout.hidden.sorted()))
    }

    private fun exportPanel(runtime: PanelRuntime): JSONObject {
        val prefs = runtime.prefs
        return JSONObject().apply {
            put("layout", exportLayout(runtime.layoutStore.stored))
            put("tiles", JSONObject().apply {
                prefs.getString(PanelPrefs.KEY_QUICK_TILE_ORDER)?.let { put("order", it) }
                prefs.getString(PanelPrefs.KEY_DISABLED_QUICK_TILES)?.let { put("disabled", it) }
                prefs.getString(PanelPrefs.KEY_KNOWN_QUICK_TILES)?.let { put("known", it) }
                prefs.getString(PanelPrefs.KEY_QUICK_TILE_PAGE_STARTS)?.let { put("pageStarts", it) }
            })
            put("themeId", runtime.themeId)
            put("panelStyle", runtime.panelStyle.id)
            put("customAccentArgb", runtime.customAccentArgb)
            put("panelFont", runtime.panelFont.id)
            runtime.customThemeColors.let { c ->
                put("customTheme", JSONObject().apply {
                    put("background", c.background)
                    put("card", c.card)
                    put("text", c.text)
                    put("tint", c.tint)
                })
            }
            put("overlayTransparencyPercent", runtime.overlayTransparencyPercent)
            put("overlayCardTransparencyPercent", runtime.overlayCardTransparencyPercent)
            put("overlayBlurPercent", runtime.overlayBlurPercent)
            put("oledPixelShift", runtime.oledPixelShift)
            put("oledIdleAutoDim", runtime.oledIdleAutoDim)
            put("bottomOffWhenIdle", runtime.bottomOffWhenIdle)
            // Without AYN's panel it reads as off, which isn't the player's choice.
            if (Thor.has(Feature.STOCK_TAKEOVER)) put("replaceStockPreferred", runtime.replaceStockPreferred)
            put("hwShortPressEnabled", runtime.hwShortPressEnabled)
            put("hwLongPressEnabled", runtime.hwLongPressEnabled)
            put("hwPressAction", prefs.getString(PanelPrefs.KEY_HW_PRESS_ACTION).orEmpty())
            put("hwHoldAction", prefs.getString(PanelPrefs.KEY_HW_HOLD_ACTION).orEmpty())
            put("hwDoublePressAction", prefs.getString(PanelPrefs.KEY_HW_DOUBLE_PRESS_ACTION).orEmpty())
            put("hwPressScreen", prefs.getString(PanelPrefs.KEY_HW_PRESS_SCREEN).orEmpty())
            put("hwHoldScreen", prefs.getString(PanelPrefs.KEY_HW_HOLD_SCREEN).orEmpty())
            put("hwDoublePressScreen", prefs.getString(PanelPrefs.KEY_HW_DOUBLE_PRESS_SCREEN).orEmpty())
            put("rememberLastTab", runtime.rememberLastTab)
            put("rememberLastQuickTogglePage", runtime.rememberLastQuickTogglePage)
            put("noMoreCloseTip", runtime.noMoreCloseTip)
            put("showLedBrightnessSlider", runtime.showLedBrightnessSlider)
            put("showSwapScreensButton", runtime.showSwapScreensButton)
            put("swapStayApps", JSONArray(runtime.swapStayApps.sorted()))
            put("homeAppTop", runtime.homeAppTop.orEmpty())
            put("homeAppBottom", runtime.homeAppBottom.orEmpty())
            put("replaceAndroidsRecents", runtime.replaceAndroidsRecents)
            put("linkVolume", runtime.linkVolume)
            put("keyboardForTextFields", runtime.keyboardForTextFields)
            put("keyboardLayout", runtime.keyboardLayout.id)
            put("keyboardLatin", runtime.keyboardLatin.id)
            put("keyboardPlace", runtime.keyboardPlace.id)
            put("keyboardTheme", runtime.keyboardColours.theme)
            put("keyboardAccent", runtime.keyboardColours.accent)
            put("keyboardModes", fi.voima.thor.panel.keyboard.KeyboardMode.store(runtime.keyboardModes))
            put("keyboardVibrate", runtime.keyboardVibrate)
            put("keyboardController", runtime.keyboardController)
            put("keyboardSwipe", runtime.keyboardSwipe)
            put("touchpadTouches", runtime.touchpadTouches)
            put("twoTouchpads", runtime.twoTouchpads)
            put("showEditButton", runtime.showEditButton)
            put("showTasksButton", runtime.showTasksButton)
            put("fanMenu", JSONArray(runtime.fanMenu.sorted()))
            put("showNetworkSpeed", runtime.showNetworkSpeed)
            put("showBatteryTimeLeft", runtime.showBatteryTimeLeft)
            put("showFrameTimeGraph", runtime.showFrameTimeGraph)
            put("showConnectionIcons", runtime.showConnectionIcons)
            put("accurateGameFps", runtime.accurateGameFps)
            put("cpuFreqScalingMode", runtime.cpuFreqScalingMode)
            put("tempFahrenheit", runtime.tempFahrenheit)
            put("minimizeTarget", runtime.minimizeTarget.name)
            put("screenshotTargetMode", runtime.screenshotTargetMode)
            put("screenshotCombineBoth", runtime.screenshotCombineBoth)
            put("recordInternalAudio", runtime.recordInternalAudio)
            put("recordMicrophone", runtime.recordMicrophone)
            put("recordFps", runtime.recordFps)
            put("mediaIsland", prefs.getBoolean(MediaAccess.ENABLED, false))
            // A photo stays on this Thor and isn't mentioned; one of Voimathor's own is only a name.
            val wallpaper = prefs.getLong(PanelWallpaper.VERSION, 0)
            (if (wallpaper == 0L) NO_WALLPAPER else WallpaperPreset.of(wallpaper)?.name)?.let { put("wallpaper", it) }
            put("wallpaperSoften", prefs.getBoolean(PanelWallpaper.SOFTEN, true))
        }
    }

    private fun exportPower(s: PowerSettings, cap: ChargeCap) = JSONObject().apply {
        put("manage", s.manage)
        put("mode", s.mode.name)
        put("frameTargets", FIXED_TARGETS)
        put("frameShare", s.frameShare.name)
        put("chargeLimit", cap.percent ?: 0)
        put("priority", s.priority.name)
        put("park", s.park)
        put("wattLimit", s.wattLimit)
        put("customCpu", JSONObject().apply {
            s.customLimits.cpuKhz.toSortedMap().forEach { (policy, khz) -> put(policy.toString(), khz) }
        })
        s.customLimits.gpuKhz?.let { put("customGpu", it) }
        put("customGovernor", s.customGovernor.name)
        s.selectedSetup?.let { put("selectedSetup", it) }
        put("maxGpuTop", s.maxGpuTop)
        put("lowerClocksAsleep", s.lowerClocksAsleep)
        s.fanMode?.let { put("fanMode", it.value) }
        put("fanStyle", s.fanStyle.name)
        put("fanCurve", JSONArray().apply {
            s.fanCurve.forEach { p -> put(JSONObject().put("tempC", p.tempC).put("percent", p.percent)) }
        })
        put("fanShift", s.fanShift)
        put("holdTempC", s.holdTempC)
        put("fanBatteryGuard", s.fanBatteryGuard)
        put("fanSlider", s.fanSlider)
        put("fanSliderOn", s.fanSliderOn)
        put("fanSliderUsed", s.fanSliderUsed)
        put("showThorsOwnFan", s.showThorsOwnFan)
        put("modesShown", JSONArray(s.modesShown.sorted().map { it.name }))
        put("perGame", s.perGame)
        put("banner", s.banner)
        put("overlay", s.overlay)
        put("overlayElements", JSONArray(s.overlayElements.map { it.name }.sorted()))
        put("overlayLayout", s.overlayLayout.name)
        put("overlaySize", s.overlaySize)
        put("overlayOpacity", s.overlayOpacity)
        s.overlayPosition?.let { pos ->
            put("overlayPosition", JSONObject().put("x", pos.x).put("y", pos.y))
        }
        put("quickMenu", s.quickMenu)
        put("shortcut", JSONArray(s.shortcut))
        put("games", JSONArray(PowerJson.games(s.games.values)))
        put("setups", JSONArray(PowerJson.setups(s.setups)))
    }

    private fun exportSleep(s: SleepSettings) = JSONObject().apply {
        put("enabled", s.enabled)
        put("wifiOff", s.wifiOff)
        put("bluetoothOff", s.bluetoothOff)
        put("batterySaverOn", s.batterySaverOn)
        put("locationOff", s.locationOff)
        put("deepDoze", s.deepDoze)
        put("pauseGame", s.pauseGame)
        put("pausedApps", JSONArray(s.pausedApps.sorted()))
        put("powerOffAt", s.powerOffAt)
        put("delayMs", s.delayMs)
        put("batteryCondition", s.batteryCondition)
        put("batteryBelow", s.batteryBelow)
        put("notChargingOnly", s.notChargingOnly)
        put("timeCondition", s.timeCondition)
        put("fromMinute", s.fromMinute)
        put("untilMinute", s.untilMinute)
        put("lidStayAsleep", s.lidStayAsleep)
        put("lidCharge", s.lidCharge)
        put("tailscale", s.tailscale)
    }

    private fun exportLights(s: LightsSettings) = JSONObject().apply {
        put("manage", s.manage)
        put("look", JSONObject().apply {
            put("effect", s.look.effect.name)
            put("same", s.look.same)
            put("left", s.look.left.hex)
            put("right", s.look.right.hex)
            put("speed", s.look.speed.name)
            put("whileCharging", s.look.whileCharging.name)
            put("screenCustom", s.look.screenArea == ScreenArea.CUSTOM)
            put("screenDynamic", s.look.screenArea == ScreenArea.DYNAMIC)
            put("leftSpot", s.look.leftSpot.encoded)
            put("rightSpot", s.look.rightSpot.encoded)
        })
        put("presets", JSONArray(LightsStore.presetsJson(s.presets)))
        put("inGame", s.inGame.name)
        put("flashOnReplaySave", s.flashOnReplaySave)
    }

    private fun exportReplay(s: ReplayPrefs) = JSONObject().apply {
        put("enabled", s.enabled)
        put("mode", s.mode.name)
        put("length", s.length.name)
        put("quality", s.quality.name)
        put("audio", s.audio.name)
        // Picked folders stay out: their access grant belongs to this install, so a restore uses the defaults.
        put("shortcuts", org.json.JSONArray(CaptureShortcuts.encode(s.shortcuts)))
        put("shortcutVibration", s.shortcutVibration)
    }

    // ---- Parse & validate ------------------------------------------------------------------------------------------

    private data class PanelBackup(
        val layout: PanelLayout,
        val tileOrder: String?,
        val disabledTiles: String?,
        val knownTiles: String?,
        val tilePageStarts: String?,
        val themeId: Int,
        /** Null in backups written before the style split: the current style stays. */
        val panelStyle: PanelStyle?,
        val customAccentArgb: Int,
        val panelFont: PanelFont = PanelFont.DEFAULT,
        val customThemeColors: CustomThemeColors = CustomThemeColors.DEFAULT,
        /** Null in a backup from before it existed: the choice on this Thor stays. */
        val customTint: Int?,
        val overlayTransparencyPercent: Int,
        val overlayCardTransparencyPercent: Int,
        val overlayBlurPercent: Int,
        val oledPixelShift: Boolean,
        val oledIdleAutoDim: Boolean,
        /** Null in a backup from before it existed: the choice on this Thor stays. */
        val bottomOffWhenIdle: Boolean?,
        val replaceStockPreferred: Boolean?,
        val hwShortPressEnabled: Boolean,
        val hwLongPressEnabled: Boolean,
        val hwPressAction: String,
        val hwHoldAction: String,
        val hwDoublePressAction: String,
        val hwPressScreen: String,
        val hwHoldScreen: String,
        val hwDoublePressScreen: String,
        val rememberLastTab: Boolean,
        val rememberLastQuickTogglePage: Boolean,
        val noMoreCloseTip: Boolean,
        val showLedBrightnessSlider: Boolean,
        val showSwapScreensButton: Boolean,
        /** Null in a backup from before it existed: the choice on this Thor stays. */
        val swapStayApps: Set<String>?,
        /** Empty for Android's own; null in a backup from before it existed: the choice on this Thor stays. */
        val homeAppTop: String?,
        val homeAppBottom: String?,
        val replaceAndroidsRecents: Boolean?,
        val linkVolume: Boolean,
        val keyboardForTextFields: Boolean?,
        val keyboardLayout: fi.voima.thor.panel.keyboard.TypeLayout?,
        val keyboardLatin: fi.voima.thor.panel.keyboard.TypeLayout?,
        /** Null in a backup from before it existed: the choice on this Thor stays. */
        val keyboardModes: List<fi.voima.thor.panel.keyboard.KeyboardMode>?,
        val keyboardVibrate: Boolean?,
        val keyboardController: Boolean?,
        val keyboardSwipe: Boolean?,
        val keyboardPlace: fi.voima.thor.panel.keyboard.KeyPlace?,
        val keyboardTheme: Int?,
        val keyboardAccent: Int?,
        val touchpadTouches: Boolean?,
        val twoTouchpads: Boolean?,
        val showEditButton: Boolean,
        val showTasksButton: Boolean,
        /** Null in a backup from before it existed: the choice on this Thor stays. */
        val fanMenu: Set<Int>?,
        val showNetworkSpeed: Boolean,
        val showBatteryTimeLeft: Boolean,
        val showFrameTimeGraph: Boolean,
        val showConnectionIcons: Boolean,
        val accurateGameFps: Boolean,
        val cpuFreqScalingMode: Boolean,
        val tempFahrenheit: Boolean,
        val minimizeTarget: MinimizeTarget,
        val screenshotTargetMode: Int,
        val screenshotCombineBoth: Boolean,
        val recordInternalAudio: Boolean,
        val recordMicrophone: Boolean,
        val recordFps: Int,
        /** Null in backups written before the value was backed up: it stays as it is. */
        val mediaIsland: Boolean?,
        val wallpaper: WallpaperPreset?,
        val noWallpaper: Boolean,
        val wallpaperSoften: Boolean?,
    )

    private data class ParsedBackup(
        val stopWifiDebugLog: Boolean,
        /** Null when the backup predates the switch: the switch stays as it is. */
        val advancedSettings: Boolean?,
        val sounds: Boolean?,
        val betterSpeakers: Boolean?,
        val saturation: Int?,
        /** False when the backup predates the equalizer: it stays as it is. */
        val hasEqualizer: Boolean,
        val equalizer: EqualizerPreset?,
        val equalizerCustom: List<Int>?,
        val archeryRecord: Int,
        /** Null when the backup predates the choice: it stays as it is. */
        val language: AppLanguage?,
        val appTheme: AppTheme?,
        val buttonLook: ButtonLook?,
        val autoUpdate: Boolean,
        /** Null when no channel was picked. */
        val updateChannel: UpdateChannel?,
        val panel: PanelBackup,
        val power: PowerSettings,
        /** False for backups whose frame targets are shares of the screen's rate. */
        val fixedTargets: Boolean,
        /** Null in a backup from before it existed: the choice on this Thor stays. */
        val maxGpuTop: Boolean?,
        /** Null in a backup from before it existed: the choice on this Thor stays. */
        val modesShown: Set<PowerMode>?,
        /** Null in backups written before the charge limit was backed up. */
        val chargeLimit: ChargeCap?,
        val sleep: SleepSettings,
        val lights: LightsSettings,
        val replay: ReplayPrefs,
    )

    private fun parse(json: String): Result<ParsedBackup> = runCatching {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) error(str(R.string.this_file_is_empty))
        val root = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: error(str(R.string.could_not_read_this_file_as_json))

        val format = root.optString("format", "")
        if (format != FORMAT) {
            error(str(R.string.this_doesnt_look_like_a_voimathor_config))
        }
        val version = root.optInt("schemaVersion", -1)
        if (version != SCHEMA_VERSION) {
            error(str(R.string.unsupported_backup_version_x_update, version))
        }

        val coreObj = root.optJSONObject("core") ?: error(str(R.string.backup_is_missing_the_core_section))
        val panelObj = root.optJSONObject("panel") ?: error(str(R.string.backup_is_missing_the_panel_section))
        val powerObj = root.optJSONObject("power") ?: error(str(R.string.backup_is_missing_the_power_section))
        val sleepObj = root.optJSONObject("sleep") ?: error(str(R.string.backup_is_missing_the_sleep_section))
        val lightsObj = root.optJSONObject("lights") ?: error(str(R.string.backup_is_missing_the_lights_section))
        val replayObj = root.optJSONObject("replay") ?: error(str(R.string.backup_is_missing_the_replay_section))
        val updaterObj = root.optJSONObject("updater")

        ParsedBackup(
            stopWifiDebugLog = coreObj.optBoolean("stopWifiDebugLog", false),
            advancedSettings = if (coreObj.has("advancedSettings")) coreObj.optBoolean("advancedSettings") else null,
            sounds = if (coreObj.has("sounds")) coreObj.optBoolean("sounds") else null,
            betterSpeakers = if (coreObj.has("betterSpeakers")) coreObj.optBoolean("betterSpeakers") else null,
            saturation = if (coreObj.has("saturation")) coreObj.optInt("saturation", ScreenColors.FULL).coerceIn(ScreenColors.LEAST, ScreenColors.FULL) else null,
            hasEqualizer = coreObj.has("equalizer"),
            equalizer = EqualizerPreset.parse(coreObj.optString("equalizer")),
            equalizerCustom = parseCurve(coreObj.optString("equalizerCustom")),
            archeryRecord = coreObj.optInt("archeryRecord").coerceAtLeast(0),
            language = if (coreObj.has("language")) AppLanguage.of(coreObj.optString("language")) else null,
            appTheme = if (coreObj.has("appTheme")) AppTheme.parse(coreObj.optString("appTheme")) else null,
            buttonLook = if (coreObj.has("buttonLook")) ButtonLook.parse(coreObj.optString("buttonLook")) else null,
            autoUpdate = updaterObj?.optBoolean("autoUpdate", true) ?: true,
            updateChannel = UpdateChannel.of(updaterObj?.optString("channel")),
            panel = parsePanel(panelObj),
            power = parsePower(powerObj),
            fixedTargets = powerObj.optString("frameTargets") == FIXED_TARGETS,
            maxGpuTop = if (powerObj.has("maxGpuTop")) powerObj.optBoolean("maxGpuTop") else null,
            modesShown = powerObj.optJSONArray("modesShown")?.let { a -> (0 until a.length()).mapNotNull { enumOrNull<PowerMode>(a.optString(it)) }.toSet() },
            // 1.5.4 wrote 0 also while AYN's own 80 % box was ticked, which is this limit now. It never wrote modesShown.
            chargeLimit = powerObj.optInt("chargeLimit", -1).takeIf { it > 0 || it == 0 && powerObj.has("modesShown") }?.let { ChargeCap.of(it) },
            sleep = parseSleep(sleepObj),
            lights = parseLights(lightsObj),
            replay = parseReplay(replayObj),
        )
    }

    internal fun parseLayout(lo: JSONObject): PanelLayout {
        val dLayout = PanelLayout()
        return PanelLayout(
            columns = lo.optInt("columns", dLayout.columns),
            rows = lo.optInt("rows", dLayout.rows),
            toggleNames = lo.optBoolean("toggleNames", dLayout.toggleNames),
            fpsCard = lo.optBoolean("fpsCard", dLayout.fpsCard),
            readouts = Readouts.fromName(lo.optStringOrNull("readouts") ?: dLayout.readouts.name),
            displayModes = lo.optBoolean("displayModes", dLayout.displayModes),
            brightness = lo.optBoolean("brightness", dLayout.brightness),
            volume = lo.optBoolean("volume", dLayout.volume),
            startPage = StartPage.fromName(lo.optStringOrNull("startPage") ?: dLayout.startPage.name),
            pages = PanelGrid.decode(lo.optStringOrNull("pages")),
            hidden = lo.optJSONArray("hidden")?.let { a -> (0 until a.length()).mapTo(mutableSetOf()) { a.getString(it) } }.orEmpty(),
        )
    }

    private fun parsePanel(o: JSONObject): PanelBackup {
        val tiles = o.optJSONObject("tiles")
        return PanelBackup(
            layout = parseLayout(o.optJSONObject("layout") ?: JSONObject()),
            tileOrder = tiles?.optStringOrNull("order"),
            disabledTiles = tiles?.optStringOrNull("disabled"),
            knownTiles = tiles?.optStringOrNull("known"),
            tilePageStarts = tiles?.optStringOrNull("pageStarts"),
            themeId = PanelThemeId.migrate(o.optInt("themeId", PanelThemeId.DEFAULT)),
            panelStyle = if (o.has("panelStyle")) PanelStyle.fromId(o.optInt("panelStyle")) else null,
            customAccentArgb = o.optInt("customAccentArgb", 0xFF4A8FF0.toInt()),
            panelFont = PanelFont.fromId(o.optInt("panelFont", PanelFont.DEFAULT.id)),
            customThemeColors = o.optJSONObject("customTheme")?.let { c ->
                val d = CustomThemeColors.DEFAULT
                CustomThemeColors(c.optInt("background", d.background), c.optInt("card", d.card), c.optInt("text", d.text))
            } ?: CustomThemeColors.DEFAULT,
            customTint = o.optJSONObject("customTheme")?.let { if (it.has("tint")) it.getInt("tint") else null },
            overlayTransparencyPercent = o.optInt("overlayTransparencyPercent", 0).coerceIn(0, 100),
            overlayCardTransparencyPercent = o.optInt("overlayCardTransparencyPercent", 0).coerceIn(0, 100),
            overlayBlurPercent = o.optInt("overlayBlurPercent", PanelRuntime.DEFAULT_BLUR_PERCENT).coerceIn(0, 100),
            oledPixelShift = o.optBoolean("oledPixelShift", true),
            oledIdleAutoDim = o.optBoolean("oledIdleAutoDim", false),
            bottomOffWhenIdle = if (o.has("bottomOffWhenIdle")) o.getBoolean("bottomOffWhenIdle") else null,
            replaceStockPreferred = if (o.has("replaceStockPreferred")) o.getBoolean("replaceStockPreferred") else null,
            hwShortPressEnabled = o.optBoolean("hwShortPressEnabled", true),
            hwLongPressEnabled = o.optBoolean("hwLongPressEnabled", true),
            hwPressAction = o.optString("hwPressAction"),
            hwHoldAction = o.optString("hwHoldAction"),
            hwDoublePressAction = o.optString("hwDoublePressAction"),
            hwPressScreen = o.optString("hwPressScreen"),
            hwHoldScreen = o.optString("hwHoldScreen"),
            hwDoublePressScreen = o.optString("hwDoublePressScreen"),
            rememberLastTab = o.optBoolean("rememberLastTab", true),
            rememberLastQuickTogglePage = o.optBoolean("rememberLastQuickTogglePage", true),
            noMoreCloseTip = o.optBoolean("noMoreCloseTip", false),
            showLedBrightnessSlider = o.optBoolean("showLedBrightnessSlider", true),
            showSwapScreensButton = o.optBoolean("showSwapScreensButton", true),
            swapStayApps = o.optJSONArray("swapStayApps")?.let { a -> (0 until a.length()).mapTo(mutableSetOf()) { a.getString(it) } },
            homeAppTop = if (o.has("homeAppTop")) o.getString("homeAppTop") else null,
            homeAppBottom = if (o.has("homeAppBottom")) o.getString("homeAppBottom") else null,
            replaceAndroidsRecents = if (o.has("replaceAndroidsRecents")) o.getBoolean("replaceAndroidsRecents") else null,
            linkVolume = o.optBoolean("linkVolume", false),
            keyboardForTextFields = if (o.has("keyboardForTextFields")) o.getBoolean("keyboardForTextFields") else null,
            // One from a newer version may name a layout this one doesn't have: the choice on this Thor stays.
            keyboardLayout = fi.voima.thor.panel.keyboard.TypeLayout.known(o.optString("keyboardLayout")),
            keyboardLatin = fi.voima.thor.panel.keyboard.TypeLayout.known(o.optString("keyboardLatin")),
            keyboardModes = if (o.has("keyboardModes")) fi.voima.thor.panel.keyboard.KeyboardMode.parse(o.optString("keyboardModes")) else null,
            keyboardPlace = fi.voima.thor.panel.keyboard.KeyPlace.entries.find { it.id == o.optString("keyboardPlace") },
            keyboardTheme = if (o.has("keyboardTheme")) fi.voima.thor.panel.keyboard.KeyboardColours.knownTheme(o.getInt("keyboardTheme")) else null,
            keyboardAccent = if (o.has("keyboardAccent")) fi.voima.thor.panel.keyboard.KeyboardColours.knownAccent(o.getInt("keyboardAccent")) else null,
            keyboardVibrate = if (o.has("keyboardVibrate")) o.getBoolean("keyboardVibrate") else null,
            keyboardController = if (o.has("keyboardController")) o.getBoolean("keyboardController") else null,
            keyboardSwipe = if (o.has("keyboardSwipe")) o.getBoolean("keyboardSwipe") else null,
            touchpadTouches = if (o.has("touchpadTouches")) o.getBoolean("touchpadTouches") else null,
            twoTouchpads = if (o.has("twoTouchpads")) o.getBoolean("twoTouchpads") else null,
            showEditButton = o.optBoolean("showEditButton", true),
            showTasksButton = o.optBoolean("showTasksButton", true),
            fanMenu = o.optJSONArray("fanMenu")?.let { a -> (0 until a.length()).mapTo(mutableSetOf()) { a.getInt(it) } },
            showNetworkSpeed = o.optBoolean("showNetworkSpeed", true),
            showBatteryTimeLeft = o.optBoolean("showBatteryTimeLeft", true),
            showFrameTimeGraph = o.optBoolean("showFrameTimeGraph", true),
            showConnectionIcons = o.optBoolean("showConnectionIcons", true),
            accurateGameFps = o.optBoolean("accurateGameFps", true),
            cpuFreqScalingMode = o.optBoolean("cpuFreqScalingMode", false),
            tempFahrenheit = o.optBoolean("tempFahrenheit", false),
            minimizeTarget = MinimizeTarget.of(o.optString("minimizeTarget")),
            screenshotTargetMode = o.optInt("screenshotTargetMode", fi.voima.thor.panel.controls.ScreenshotTarget.ASK.value),
            screenshotCombineBoth = o.optBoolean("screenshotCombineBoth", false),
            recordInternalAudio = o.optBoolean("recordInternalAudio", true),
            recordMicrophone = o.optBoolean("recordMicrophone", false),
            recordFps = if (o.optInt("recordFps", 60) == 30) 30 else 60,
            mediaIsland = o.optBooleanOrNull("mediaIsland"),
            wallpaper = WallpaperPreset.entries.find { it.name == o.optString("wallpaper") },
            noWallpaper = o.optString("wallpaper") == NO_WALLPAPER,
            wallpaperSoften = o.optBooleanOrNull("wallpaperSoften"),
        )
    }

    private fun parsePower(o: JSONObject): PowerSettings {
        val d = PowerSettings()
        val cpuMap = buildMap {
            val co = o.optJSONObject("customCpu")
            if (co != null) {
                val keys = co.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val policy = k.toIntOrNull() ?: continue
                    val khz = co.optInt(k, -1)
                    if (khz > 0) put(policy, khz)
                }
            }
        }
        val elements = o.optJSONArray("overlayElements")?.let { arr ->
            (0 until arr.length()).mapNotNull { enumOrNull<OverlayElement>(arr.optString(it)) }.toSet()
        } ?: d.overlayElements
        val shortcut = o.optJSONArray("shortcut")?.let { arr ->
            (0 until arr.length()).map { arr.optInt(it) }
        } ?: d.shortcut
        val pos = o.optJSONObject("overlayPosition")?.let { po ->
            if (po.has("x") && po.has("y")) OverlayPosition(po.optInt("x"), po.optInt("y")) else null
        }
        val curve = o.optJSONArray("fanCurve")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val po = arr.optJSONObject(i) ?: return@mapNotNull null
                if (po.has("tempC") && po.has("percent")) fi.voima.thor.power.store.FanPoint(po.optInt("tempC"), po.optInt("percent")) else null
            }.takeIf { it.isNotEmpty() }
        } ?: o.optStringOrNull("fanCurve")?.let { PowerJson.curve(it) } ?: d.fanCurve
        val games = o.optJSONArray("games")?.let { PowerJson.games(it.toString()) }?.associateBy { it.pkg } ?: emptyMap()
        val setups = o.optJSONArray("setups")?.let { PowerJson.setups(it.toString()) } ?: emptyList()

        return PowerSettings(
            manage = o.optBoolean("manage", d.manage),
            mode = o.optStringOrNull("mode")?.let { enumOrNull<PowerMode>(it) } ?: d.mode,
            frameShare = o.optStringOrNull("frameShare")?.let { enumOrNull<FrameShare>(it) } ?: d.frameShare,
            priority = o.optStringOrNull("priority")?.let { enumOrNull<Priority>(it) } ?: d.priority,
            park = o.optBoolean("park", d.park),
            wattLimit = o.optInt("wattLimit", d.wattLimit),
            customLimits = Limits(
                cpuKhz = cpuMap,
                gpuKhz = if (o.has("customGpu") && !o.isNull("customGpu")) o.optInt("customGpu", -1).takeIf { it > 0 } else null,
            ),
            customGovernor = o.optStringOrNull("customGovernor")?.let { enumOrNull<CustomGovernor>(it) } ?: d.customGovernor,
            selectedSetup = o.optStringOrNull("selectedSetup"),
            lowerClocksAsleep = o.optBoolean("lowerClocksAsleep", d.lowerClocksAsleep),
            fanMode = if (o.has("fanMode") && !o.isNull("fanMode")) FanMode.of(o.optInt("fanMode")) else null,
            fanStyle = o.optStringOrNull("fanStyle")?.let { enumOrNull<FanStyle>(it) } ?: d.fanStyle,
            fanCurve = curve,
            fanShift = o.optInt("fanShift", d.fanShift),
            holdTempC = o.optInt("holdTempC", d.holdTempC),
            fanBatteryGuard = o.optBoolean("fanBatteryGuard", d.fanBatteryGuard),
            fanSlider = o.optInt("fanSlider", d.fanSlider),
            fanSliderOn = o.optBoolean("fanSliderOn", d.fanSliderOn),
            fanSliderUsed = o.optBoolean("fanSliderUsed", o.optBoolean("fanSliderOn", d.fanSliderOn) || o.optInt("fanSlider", d.fanSlider) != d.fanSlider),
            showThorsOwnFan = o.optBoolean("showThorsOwnFan", d.showThorsOwnFan),
            perGame = o.optBoolean("perGame", d.perGame),
            banner = o.optBoolean("banner", d.banner),
            overlay = o.optBoolean("overlay", d.overlay),
            overlayElements = elements,
            overlayLayout = o.optStringOrNull("overlayLayout")?.let { enumOrNull<OverlayLayout>(it) } ?: d.overlayLayout,
            overlaySize = o.optInt("overlaySize", d.overlaySize),
            overlayOpacity = o.optInt("overlayOpacity", d.overlayOpacity),
            overlayPosition = pos,
            quickMenu = o.optBoolean("quickMenu", d.quickMenu),
            shortcut = shortcut,
            games = games,
            setups = setups,
        ).normalized()
    }

    private fun parseSleep(o: JSONObject): SleepSettings {
        val d = SleepSettings()
        return SleepSettings(
            enabled = o.optBoolean("enabled", d.enabled),
            wifiOff = o.optBoolean("wifiOff", d.wifiOff),
            bluetoothOff = o.optBoolean("bluetoothOff", d.bluetoothOff),
            batterySaverOn = o.optBoolean("batterySaverOn", d.batterySaverOn),
            locationOff = o.optBoolean("locationOff", d.locationOff),
            deepDoze = o.optBoolean("deepDoze", d.deepDoze),
            pauseGame = o.optBoolean("pauseGame", d.pauseGame),
            pausedApps = o.optJSONArray("pausedApps")?.let { a -> (0 until a.length()).mapTo(mutableSetOf()) { a.getString(it) } } ?: d.pausedApps,
            powerOffAt = o.optInt("powerOffAt", d.powerOffAt),
            delayMs = o.optLong("delayMs", d.delayMs),
            batteryCondition = o.optBoolean("batteryCondition", d.batteryCondition),
            batteryBelow = o.optInt("batteryBelow", d.batteryBelow),
            notChargingOnly = o.optBoolean("notChargingOnly", d.notChargingOnly),
            timeCondition = o.optBoolean("timeCondition", d.timeCondition),
            fromMinute = o.optInt("fromMinute", d.fromMinute),
            untilMinute = o.optInt("untilMinute", d.untilMinute),
            lidStayAsleep = o.optBoolean("lidStayAsleep", d.lidStayAsleep),
            lidCharge = o.optBoolean("lidCharge", d.lidCharge),
            tailscale = o.optBoolean("tailscale", d.tailscale),
        ).normalized()
    }

    private fun parseLights(o: JSONObject): LightsSettings {
        val d = LightsSettings()
        val lo = o.optJSONObject("look")
        val dl = Look()
        val look = if (lo != null) {
            Look(
                effect = lo.optStringOrNull("effect")?.let { enumOrNull<Effect>(it) } ?: dl.effect,
                same = lo.optBoolean("same", dl.same),
                left = Rgb.parse(lo.optStringOrNull("left")) ?: dl.left,
                right = Rgb.parse(lo.optStringOrNull("right")) ?: dl.right,
                speed = lo.optStringOrNull("speed")?.let { enumOrNull<Speed>(it) } ?: dl.speed,
                whileCharging = lo.optStringOrNull("whileCharging")?.let { enumOrNull<ChargingRule>(it) } ?: dl.whileCharging,
                screenArea = ScreenArea.of(lo.optBoolean("screenCustom"), lo.optBoolean("screenDynamic")),
                leftSpot = ScreenSpot.parse(lo.optStringOrNull("leftSpot")) ?: dl.leftSpot,
                rightSpot = ScreenSpot.parse(lo.optStringOrNull("rightSpot")) ?: dl.rightSpot,
            )
        } else {
            dl
        }
        val presets: List<Preset> = o.optJSONArray("presets")?.let { LightsStore.presets(it.toString()) } ?: emptyList()
        return LightsSettings(
            manage = o.optBoolean("manage", d.manage),
            look = look,
            presets = presets,
            inGame = o.optStringOrNull("inGame")?.let { enumOrNull<InGameLights>(it) } ?: d.inGame,
            flashOnReplaySave = o.optBoolean("flashOnReplaySave", d.flashOnReplaySave),
        )
    }

    private fun parseReplay(o: JSONObject): ReplayPrefs {
        val d = ReplayPrefs()
        return ReplayPrefs(
            enabled = o.optBoolean("enabled", d.enabled),
            mode = o.optStringOrNull("mode")?.let { enumOrNull<ReplayMode>(it) } ?: d.mode,
            length = o.optStringOrNull("length")?.let { enumOrNull<ClipLength>(it) } ?: d.length,
            quality = o.optStringOrNull("quality")?.let { enumOrNull<ReplayQuality>(it) } ?: d.quality,
            audio = o.optStringOrNull("audio")?.let { enumOrNull<ReplayAudio>(it) } ?: d.audio,
            shortcuts = o.optJSONArray("shortcuts")?.let { CaptureShortcuts.decode(it.toString()) } ?: d.shortcuts,
            shortcutVibration = o.optBoolean("shortcutVibration", d.shortcutVibration),
        )
    }

    private fun applyPanelLook(context: Context, runtime: PanelRuntime, p: PanelBackup) {
        runtime.setLayout(p.layout)
        val prefs = runtime.prefs
        prefs.putString(PanelPrefs.KEY_QUICK_TILE_ORDER, p.tileOrder)
        prefs.putString(PanelPrefs.KEY_DISABLED_QUICK_TILES, p.disabledTiles)
        prefs.putString(PanelPrefs.KEY_KNOWN_QUICK_TILES, p.knownTiles)
        prefs.putString(PanelPrefs.KEY_QUICK_TILE_PAGE_STARTS, p.tilePageStarts)
        runtime.themeId = p.themeId
        p.panelStyle?.let { runtime.panelStyle = it }
        runtime.customAccentArgb = p.customAccentArgb
        runtime.panelFont = p.panelFont
        runtime.customThemeColors = p.customThemeColors.copy(tint = p.customTint ?: runtime.customThemeColors.tint)
        runtime.overlayTransparencyPercent = p.overlayTransparencyPercent
        runtime.overlayCardTransparencyPercent = p.overlayCardTransparencyPercent
        runtime.overlayBlurPercent = p.overlayBlurPercent
        p.wallpaper?.let { PanelWallpaper.pick(context, prefs, it) }
        // Only one of Voimathor's own goes away: a photo couldn't be brought back.
        if (p.noWallpaper && prefs.getLong(PanelWallpaper.VERSION, 0) < 0) prefs.putLong(PanelWallpaper.VERSION, 0)
        p.wallpaperSoften?.let { prefs.putBoolean(PanelWallpaper.SOFTEN, it) }
    }

    private fun applyPanel(context: Context, runtime: PanelRuntime, p: PanelBackup) {
        applyPanelLook(context, runtime, p)
        val prefs = runtime.prefs
        runtime.oledPixelShift = p.oledPixelShift
        runtime.oledIdleAutoDim = p.oledIdleAutoDim
        p.bottomOffWhenIdle?.let { runtime.bottomOffWhenIdle = it }
        p.replaceStockPreferred?.let { replace ->
            runtime.replaceStockPreferred = replace
            runtime.prefs.writeAsync { runtime.applyReplaceStock(replace) }
        }
        runtime.hwShortPressEnabled = p.hwShortPressEnabled
        runtime.hwLongPressEnabled = p.hwLongPressEnabled
        prefs.putString(PanelPrefs.KEY_HW_PRESS_ACTION, p.hwPressAction)
        prefs.putString(PanelPrefs.KEY_HW_HOLD_ACTION, p.hwHoldAction)
        prefs.putString(PanelPrefs.KEY_HW_DOUBLE_PRESS_ACTION, p.hwDoublePressAction)
        prefs.putString(PanelPrefs.KEY_HW_PRESS_SCREEN, p.hwPressScreen)
        prefs.putString(PanelPrefs.KEY_HW_HOLD_SCREEN, p.hwHoldScreen)
        prefs.putString(PanelPrefs.KEY_HW_DOUBLE_PRESS_SCREEN, p.hwDoublePressScreen)
        runtime.rememberLastTab = p.rememberLastTab
        runtime.rememberLastQuickTogglePage = p.rememberLastQuickTogglePage
        runtime.noMoreCloseTip = p.noMoreCloseTip
        runtime.showLedBrightnessSlider = p.showLedBrightnessSlider
        runtime.showSwapScreensButton = p.showSwapScreensButton
        p.swapStayApps?.let { runtime.swapStayApps = it }
        p.homeAppTop?.let { runtime.homeAppTop = it.ifBlank { null } }
        p.homeAppBottom?.let { runtime.homeAppBottom = it.ifBlank { null } }
        p.replaceAndroidsRecents?.let { runtime.replaceAndroidsRecents = it }
        runtime.linkVolume = p.linkVolume
        p.keyboardForTextFields?.let { runtime.keyboardForTextFields = it }
        p.keyboardLayout?.let { runtime.keyboardLayout = it }
        p.keyboardLatin?.let { runtime.keyboardLatin = it }
        p.keyboardModes?.let { runtime.keyboardModes = it }
        p.keyboardPlace?.let { runtime.keyboardPlace = it }
        runtime.keyboardColours = runtime.keyboardColours.let { it.copy(theme = p.keyboardTheme ?: it.theme, accent = p.keyboardAccent ?: it.accent) }
        p.keyboardVibrate?.let { runtime.keyboardVibrate = it }
        p.keyboardController?.let { runtime.keyboardController = it }
        p.keyboardSwipe?.let { runtime.keyboardSwipe = it }
        p.touchpadTouches?.let { runtime.touchpadTouches = it }
        p.twoTouchpads?.let { runtime.twoTouchpads = it }
        runtime.showEditButton = p.showEditButton
        runtime.showTasksButton = p.showTasksButton
        p.fanMenu?.let { runtime.fanMenu = it }
        runtime.showNetworkSpeed = p.showNetworkSpeed
        runtime.showBatteryTimeLeft = p.showBatteryTimeLeft
        runtime.showFrameTimeGraph = p.showFrameTimeGraph
        runtime.showConnectionIcons = p.showConnectionIcons
        runtime.accurateGameFps = p.accurateGameFps
        runtime.cpuFreqScalingMode = p.cpuFreqScalingMode
        runtime.tempFahrenheit = p.tempFahrenheit
        runtime.minimizeTarget = p.minimizeTarget
        runtime.screenshotTargetMode = p.screenshotTargetMode
        runtime.screenshotCombineBoth = p.screenshotCombineBoth
        runtime.recordInternalAudio = p.recordInternalAudio
        runtime.recordMicrophone = p.recordMicrophone
        runtime.recordFps = p.recordFps
        p.mediaIsland?.let { prefs.putBoolean(MediaAccess.ENABLED, it) }
    }

    /** [s] with every frame target read as a share of a [screenHz] screen moved to the fixed rate it ran at. */
    private fun fixTargets(s: PowerSettings, screenHz: Int?): PowerSettings {
        val hz = screenHz ?: return s
        fun move(share: FrameShare) = FrameTarget.fromScreenShare(share, hz)
        return s.copy(
            frameShare = move(s.frameShare),
            games = s.games.mapValues { (_, g) -> g.share?.let { g.copy(share = move(it)) } ?: g },
        ).normalized()
    }

    private fun JSONObject.optBooleanOrNull(key: String): Boolean? = if (has(key) && !isNull(key)) optBoolean(key) else null

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null

    private inline fun <reified E : Enum<E>> enumOrNull(name: String): E? =
        enumValues<E>().firstOrNull { it.name == name }
}
