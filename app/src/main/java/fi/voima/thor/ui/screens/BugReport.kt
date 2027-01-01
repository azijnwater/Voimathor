package fi.voima.thor.ui.screens

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings
import java.io.File
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.Crash
import fi.voima.thor.core.CrashStore
import fi.voima.thor.core.OwnLog
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.ReportScrub
import fi.voima.thor.core.ReportedApps
import fi.voima.thor.core.Thor
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.controls.AndroidThorPlatformGateway
import fi.voima.thor.panel.controls.DisplayBrightnessInfo
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.recents.RecentsLog
import fi.voima.thor.replay.Replay
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.ReplayState
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.sound.VoimaEqualizer
import fi.voima.thor.sound.VoimaSpeakers
import fi.voima.thor.sound.equalizerCurve
import fi.voima.thor.ui.assistant.PanelStatus
import fi.voima.thor.ui.assistant.opensOn
import fi.voima.thor.update.UpdateState
import fi.voima.thor.update.Updater
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * System > About > "Copy report for a bug" (also on System > Diagnostics): the app and device, recent panel events and crashes, setup and
 * health, the panel connection and settings, the display, sound and replay state, power's, sleep's and lights' own
 * copied diagnostics, then Voimathor's own recent log lines, in one text. People paste it into public issues, so it
 * names no person, network, address, file or app beyond the fixed few in [PRIVACY].
 */
internal object BugReport {
    /** Reads the device, root, the helpers and settings; off the main thread. A section that fails says so and the rest still copy. */
    fun read(context: Context): String {
        val runtime = runCatching { PanelRuntime.get(context) }
        val gateway = runCatching { AndroidThorPlatformGateway(context) }
        return text(
            about = listOf(
                "App version" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                "Build type" to if (BuildConfig.DEBUG) "debug" else "release",
                "Model" to "${Build.MANUFACTURER} ${Build.MODEL}",
                "SoC" to "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}",
                "Android" to "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                "Build fingerprint" to Build.FINGERPRINT,
            ),
            sections = listOfNotNull(
                liteHardware(Thor.isLite()) { LiteReport.text(LiteReport.read(context)) },
                "Recent events" to section { PanelEvents.text(PanelEvents.all()) },
                "Recent crashes" to section { crashesText(CrashStore.of(context).all()) },
                "Setup" to section { setupText(readSetup(context)) },
                "Health" to section { healthText(readHealth(context)) },
                "Panel connection" to section { panelText(PanelStatus.read(runtime.getOrThrow())) },
                "Recent apps" to section { RecentsLog.text() },
                "Panel settings" to section { panelSettingsText(readPanelSettings(runtime.getOrThrow())) },
                "Display" to section { displayText(readDisplay(runtime.getOrThrow(), gateway.getOrThrow())) },
                "Sound" to section { soundText(readSound(context, runtime.getOrThrow(), gateway.getOrThrow())) },
                "Speakers and equalizer" to section { effectsText(context, gateway.getOrThrow()) },
                "Replay" to section { replayText(readReplay(context)) },
                "Power" to section { VoimaPower.diagnosticsText(context, nameOnlySavedGames = true) },
                "Sleep" to section { VoimaSleep.diagnostics(context, logLimit = SLEEP_LOG_GROUPS, nameOnlyPickedApps = true) },
                "Lights" to section { VoimaLights.diagnosticsText(context, hidePresetNames = true) },
                LOG_TITLE to section { logText(OwnLog.read()) },
            ),
        )
    }

    /** What the report holds, first in it and beside the button, so a person can check before posting it. */
    const val PRIVACY = "This report holds Voimathor's settings, this Thor's state and Voimathor's own recent events, " +
        "crashes and log lines. It holds no personal data: no accounts, network names, addresses, files or list of your apps."

    const val LOG_TITLE = "Voimathor log"
    const val MAX_CHARS = 60_000
    const val SLEEP_LOG_GROUPS = 10
    private const val CUT = "\n[The report was cut here to stay under $MAX_CHARS characters]\n"

    /**
     * The whole report. Over [limit] characters, the oldest lines of [LOG_TITLE] go first; if that is not enough, the
     * end is cut.
     */
    fun text(about: List<Pair<String, String>>, sections: List<Pair<String, String>>, limit: Int = MAX_CHARS): String {
        val full = join(about, sections)
        if (full.length <= limit) return full
        val over = full.length - limit
        val fitted = join(about, sections.map { (title, body) -> if (title == LOG_TITLE) title to dropOldest(body, over) else title to body })
        return if (fitted.length <= limit) fitted else fitted.take(limit - CUT.length) + CUT
    }

    private fun join(about: List<Pair<String, String>>, sections: List<Pair<String, String>>): String = buildString {
        append("Voimathor bug report\n")
        append(PRIVACY).append('\n')
        about.forEach { (name, value) -> append(name).append(": ").append(value).append('\n') }
        sections.forEach { (title, body) ->
            append("\n-------- ").append(title).append(" --------\n")
            append(body.trimEnd()).append('\n')
        }
    }

    /** [body] less its oldest lines, at least [chars] characters shorter counting the note that says so. */
    private fun dropOldest(body: String, chars: Int): String {
        val lines = body.trimEnd().lines().toMutableList()
        val header = lines.removeFirstOrNull() ?: return body
        var removed = 0
        var count = 0
        while (lines.isNotEmpty() && removed < chars + DROP_NOTE_ROOM) {
            removed += lines.removeAt(0).length + 1
            count++
        }
        return (listOf(header, "$count older lines left out to keep the report short") + lines).joinToString("\n")
    }

    private const val DROP_NOTE_ROOM = 64

    fun crashesText(crashes: List<Crash>, zone: TimeZone = TimeZone.getDefault()): String {
        if (crashes.isEmpty()) return "None saved\n"
        val clock = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }
        return crashes.joinToString("\n") { c ->
            "${clock.format(Date(c.atMs))} on ${ReportScrub.scrub(c.thread)}: ${c.exception}\n${ReportScrub.scrub(c.trace).trimEnd()}\n"
        }
    }

    fun logText(lines: List<String>): String = buildString {
        append("Warnings and errors from Voimathor's own process, newest last; helper logs not included\n")
        if (lines.isEmpty()) append("None\n")
        lines.forEach { append(it).append('\n') }
    }

    data class SetupReport(
        /** Firmware version properties, name to value; null when unreadable. */
        val firmware: List<Pair<String, String?>>,
        val securityPatch: String,
        val uptimeMs: Long,
        val updateChannel: String,
        val updater: String,
        val settingsFormat: Int?,
        val topLauncher: String?,
        val bottomLauncher: String?,
        val keyboard: String?,
        /** [ReportedApps.installed]. */
        val reportedApps: List<String>,
        /** Each access the app asks for, by the name Permissions shows, and whether it is allowed. */
        val access: List<Pair<String, Boolean>>,
    )

    fun setupText(s: SetupReport): String = buildString {
        s.firmware.forEach { (name, value) -> append(name).append(": ").append(value ?: "unknown").append('\n') }
        append(
            rows(
                "Security patch" to s.securityPatch,
                "Uptime" to duration(s.uptimeMs),
                "Update channel" to s.updateChannel,
                "Updater" to s.updater,
                "Settings format" to (s.settingsFormat?.toString() ?: "unknown"),
                "Top screen launcher" to (s.topLauncher ?: "none chosen"),
                "Bottom screen launcher" to (s.bottomLauncher ?: "none chosen"),
                "Keyboard" to (s.keyboard ?: "unknown"),
                "Other apps that matter" to s.reportedApps.joinToString(", ").ifEmpty { "none installed" },
            ),
        )
        s.access.forEach { (name, allowed) -> append("Access, ").append(name).append(": ").append(if (allowed) "allowed" else "not allowed").append('\n') }
        append("Accessibility service: Voimathor has none\n")
    }

    fun updaterText(state: UpdateState): String = when (state) {
        is UpdateState.Off -> "off in this build"
        UpdateState.Idle -> "not checked since Voimathor started"
        UpdateState.Checking -> "checking"
        UpdateState.UpToDate -> "up to date"
        is UpdateState.AheadOfStable -> "${state.installed} is ahead of Stable"
        is UpdateState.SwitchLater -> "${state.installed} is ahead of Stable; ${state.stable} later"
        is UpdateState.Available -> "${state.release.version} available"
        is UpdateState.Downloading -> "downloading ${state.release.version}"
        is UpdateState.Ready -> "${state.release.version} ready to install"
        is UpdateState.Installing -> "installing ${state.release.version}"
        is UpdateState.Failed -> "failed: ${state.problem.title}" + (state.detail?.let { " (${ReportScrub.scrub(it).take(200)})" } ?: "")
    }

    data class AppStorageReport(
        val androidAppBytes: Long?,
        val androidDataBytes: Long?,
        val androidCacheBytes: Long?,
        /** Fixed Voimathor folder labels to total bytes; never includes user or file names. */
        val folders: List<Pair<String, Long>>,
    )

    data class HealthReport(
        val ramAvailBytes: Long,
        val ramTotalBytes: Long,
        val lowMemory: Boolean,
        /** The app process's proportional set size; null when unreadable. */
        val appPssKb: Int?,
        val storageFreeBytes: Long,
        val storageTotalBytes: Long,
        val appStorage: AppStorageReport? = null,
        /** `PowerManager.currentThermalStatus`. */
        val thermalStatus: Int?,
        val batteryPercent: Int?,
        val batteryTenthsC: Int?,
    )

    fun healthText(h: HealthReport): String = buildString {
        append(
            rows(
                "RAM" to "${size(h.ramAvailBytes)} free of ${size(h.ramTotalBytes)}${if (h.lowMemory) ", low" else ""}",
                "Voimathor memory" to (h.appPssKb?.let { "${it / 1024} MB (app process; helpers not included)" } ?: "unknown"),
                "Storage" to "${size(h.storageFreeBytes)} free of ${size(h.storageTotalBytes)}",
            ),
        )
        h.appStorage?.let { s ->
            val androidCounts = if (s.androidDataBytes != null) {
                "app ${sizeCompact(s.androidAppBytes ?: 0)}, data ${sizeCompact(s.androidDataBytes)}, cache ${sizeCompact(s.androidCacheBytes ?: 0)}"
            } else {
                "unavailable"
            }
            val total = s.folders.sumOf { it.second }
            val parts = s.folders.filter { it.second > 0 }.joinToString(", ") { (name, bytes) -> "$name ${sizeCompact(bytes)}" }
            val ownFolders = if (parts.isEmpty()) sizeCompact(total) else "${sizeCompact(total)} ($parts)"
            append(
                rows(
                    "App storage (Android)" to androidCounts,
                    "App folders" to ownFolders,
                ),
            )
        }
        append(
            rows(
                "Thermal status" to when (h.thermalStatus) {
                    null -> "unknown"
                    PowerManager.THERMAL_STATUS_NONE -> "none (0)"
                    PowerManager.THERMAL_STATUS_LIGHT -> "light (1)"
                    PowerManager.THERMAL_STATUS_MODERATE -> "moderate (2)"
                    PowerManager.THERMAL_STATUS_SEVERE -> "severe (3)"
                    PowerManager.THERMAL_STATUS_CRITICAL -> "critical (4)"
                    PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency (5)"
                    PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown (6)"
                    else -> "unknown (${h.thermalStatus})"
                },
                "Battery" to listOfNotNull(
                    h.batteryPercent?.let { "$it %" },
                    h.batteryTenthsC?.let { "%.1f °C".format(Locale.US, it / 10f) },
                ).joinToString(", ").ifEmpty { "unknown" },
            ),
        )
    }

    fun panelText(s: PanelStatus): String = buildString {
        append("Panel helper: ").append(if (s.helperConnected) "connected" else "disconnected").append('\n')
        append("Root access: ").append(if (s.rootAvailable) "available" else "unavailable").append('\n')
        val stock = when {
            !s.helperConnected -> "unknown"
            s.stockDisabled -> "replaced"
            else -> "active"
        }
        append("Stock assistant: ").append(stock).append('\n')
        s.stockReturns?.let { r ->
            append("Stock assistant came back: ")
            if (r.count == 0) append("never") else append("${r.count} times, last ${r.secondsAgo / 60} min ago, ${r.last?.text ?: "unknown how"}")
            append(" (since the panel helper started)\n")
        }
    }

    data class PanelSettingsReport(
        val replaceStock: Boolean,
        val press: ShortcutAction?,
        val pressTwice: ShortcutAction?,
        val hold: ShortcutAction?,
        val keyboardForTextFields: Boolean,
        val keyboardModes: String = "type,game,touchpad",
        val panelStyle: String,
        val font: String,
        val theme: String,
        val dimWhenIdle: Boolean,
        val bottomOffWhenIdle: Boolean,
        val pixelShift: Boolean,
        val opensOn: String,
        val reopenLastTilePage: Boolean,
        val accurateGameFps: Boolean,
        val fahrenheit: Boolean,
    )

    fun panelSettingsText(s: PanelSettingsReport): String = rows(
        "Use this panel for the AYN button" to onOff(s.replaceStock),
        "Press" to (s.press?.name ?: "nothing"),
        "Press twice" to (s.pressTwice?.name ?: "nothing"),
        "Hold" to (s.hold?.name ?: "nothing"),
        "Keyboard for every text field" to onOff(s.keyboardForTextFields),
        "Keyboard shows" to s.keyboardModes,
        "Panel style" to s.panelStyle,
        "Font" to s.font,
        "Theme" to s.theme,
        "Dim when idle" to onOff(s.dimWhenIdle),
        "Bottom screen off when idle" to onOff(s.bottomOffWhenIdle),
        "Pixel shift" to onOff(s.pixelShift),
        "Opens on" to s.opensOn,
        "Reopen on the last tile page" to onOff(s.reopenLastTilePage),
        "Accurate game FPS" to onOff(s.accurateGameFps),
        "Temperature unit" to if (s.fahrenheit) "Fahrenheit" else "Celsius",
    )

    data class DisplayReport(
        val displayMode: Int,
        val displaysOff: Boolean,
        val top: DisplayBrightnessInfo?,
        val bottom: DisplayBrightnessInfo?,
        /** `dual_screen_brightness_level`, or null when unset. */
        val dualBrightnessLevel: Int?,
        val dualBrightnessActive: Boolean,
        /** `screen_brightness_mode`, or null when unset. */
        val brightnessMode: Int?,
        val refreshRateHz: Int,
        val maxRefreshRateHz: Float,
    )

    fun displayText(d: DisplayReport): String = rows(
        "Display mode" to "${ThorSystemControls.displayModeName(d.displayMode)} (${d.displayMode})",
        "Displays off" to if (d.displaysOff) "yes" else "no",
        "Top brightness" to brightnessText(d.top),
        "Bottom brightness" to brightnessText(d.bottom),
        "dual_screen_brightness_level" to (d.dualBrightnessLevel?.toString() ?: "not set"),
        "Dual brightness" to if (d.dualBrightnessActive) "active" else "inactive",
        "screen_brightness_mode" to when (d.brightnessMode) {
            null -> "not set"
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC -> "auto (${d.brightnessMode})"
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL -> "manual (${d.brightnessMode})"
            else -> "unknown (${d.brightnessMode})"
        },
        "Refresh rate" to "${d.refreshRateHz} Hz (max ${d.maxRefreshRateHz.toInt()} Hz)",
    )

    data class SoundReport(
        val mediaStep: Int,
        val mediaMax: Int,
        /** `secondary_screen_volume_level`, or null when unset. */
        val secondaryLevel: Int?,
        val dualVolumePercent: Int,
        val dualVolumeActive: Boolean,
        val ringerMode: Int,
        /** `zen_mode`, or null when unset. */
        val zenMode: Int?,
        /** Whether the Do Not Disturb policy lets media through; null when it could not be read. */
        val dndAllowsMedia: Boolean?,
    )

    fun soundText(s: SoundReport): String = rows(
        "Media volume" to "${s.mediaStep} / ${s.mediaMax}",
        "secondary_screen_volume_level" to (s.secondaryLevel?.let { "$it / ${ThorSystemControls.SECONDARY_VOLUME_MAX}" } ?: "not set"),
        "Dual volume" to "${s.dualVolumePercent} % (${if (s.dualVolumeActive) "active" else "inactive"})",
        "Ringer mode" to when (s.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            AudioManager.RINGER_MODE_NORMAL -> "normal"
            else -> "unknown"
        } + " (${s.ringerMode})",
        "Do Not Disturb" to when (s.zenMode) {
            null -> "not set"
            0 -> "off (0)"
            1 -> "priority (1)"
            2 -> "total silence (2)"
            3 -> "alarms (3)"
            else -> "unknown (${s.zenMode})"
        },
        "DND policy allows media" to when (s.dndAllowsMedia) {
            null -> "unknown"
            true -> "yes"
            false -> "no"
        },
    )

    data class ReplayReport(val prefs: ReplayPrefs, val state: ReplayState)

    fun replayText(r: ReplayReport): String = rows(
        "Instant Replay" to onOff(r.prefs.enabled),
        "Mode" to r.prefs.mode.label,
        "State" to when (val state = r.state) {
            is ReplayState.Failed -> "failed (${state.problem})"
            ReplayState.WaitingForGame -> "waiting for game"
            else -> state.toString().lowercase()
        },
        "Length" to r.prefs.length.label,
        "Quality" to r.prefs.quality.label,
        "Audio" to r.prefs.audio.label,
        "Clip folder" to folder(r.prefs.clipTree),
        "Screenshot folder" to folder(r.prefs.shotTree),
        "Controller shortcuts" to r.prefs.shortcuts.joinToString("; ") {
            "${it.action.action.name} ${fi.voima.thor.replay.CaptureShortcuts.label(it.buttons)} ${it.press.name.lowercase()}${if (it.press == fi.voima.thor.core.ButtonPress.HOLD) " ${it.holdMs} ms" else ""}"
        }.ifEmpty { "none" },
    )

    /** Only whether a folder was picked: its name or path could name the player. */
    private fun folder(tree: String?) = if (tree == null) "Default folder" else "Custom folder"

    private fun readPanelSettings(runtime: PanelRuntime) = PanelSettingsReport(
        replaceStock = runtime.replaceStockPreferred,
        press = runtime.hwPressAction?.action,
        pressTwice = runtime.hwDoublePressAction?.action,
        hold = runtime.hwHoldAction?.action,
        keyboardForTextFields = runtime.keyboardForTextFields,
        keyboardModes = fi.voima.thor.panel.keyboard.KeyboardMode.store(runtime.keyboardModes),
        panelStyle = runtime.panelStyle.title,
        font = runtime.panelFont.title,
        theme = PanelThemes.name(runtime.themeId) + " (${runtime.themeId})",
        dimWhenIdle = runtime.oledIdleAutoDim,
        bottomOffWhenIdle = runtime.bottomOffWhenIdle,
        pixelShift = runtime.oledPixelShift,
        opensOn = opensOn(runtime.rememberLastTab, runtime.layout.value).label,
        reopenLastTilePage = runtime.rememberLastQuickTogglePage,
        accurateGameFps = runtime.accurateGameFps,
        fahrenheit = runtime.tempFahrenheit,
    )

    private fun readDisplay(runtime: PanelRuntime, gateway: AndroidThorPlatformGateway) = DisplayReport(
        displayMode = runtime.controls.state.value.displayMode,
        displaysOff = runtime.displaysOff.value,
        // The panel helper can read Display 4; the app's own reflection read is refused on the Thor.
        top = runtime.bridge.getDisplayBrightnessInfo(Thor.TOP_DISPLAY)
            ?: gateway.getDisplayBrightnessInfoReflection(Thor.TOP_DISPLAY),
        bottom = runtime.bridge.getDisplayBrightnessInfo(Thor.BOTTOM_DISPLAY)
            ?: gateway.getDisplayBrightnessInfoReflection(Thor.BOTTOM_DISPLAY),
        dualBrightnessLevel = gateway.intSettingOrNull(SettingsNamespace.SYSTEM, ThorSystemControls.KEY_DUAL_SCREEN_BRIGHTNESS_LEVEL),
        dualBrightnessActive = runtime.prefs.dualBrightnessActive,
        brightnessMode = gateway.intSettingOrNull(SettingsNamespace.SYSTEM, Settings.System.SCREEN_BRIGHTNESS_MODE),
        refreshRateHz = runtime.refreshRate.currentRefreshRateHz.value,
        maxRefreshRateHz = runtime.refreshRate.maxSupportedRefreshRateHz.value,
    )

    private fun readSound(context: Context, runtime: PanelRuntime, gateway: AndroidThorPlatformGateway): SoundReport {
        val audio = context.getSystemService(AudioManager::class.java)
        val policy = runCatching { context.getSystemService(NotificationManager::class.java)?.notificationPolicy }.getOrNull()
        return SoundReport(
            mediaStep = gateway.getMusicVolume(),
            mediaMax = gateway.getMusicVolumeRange().second,
            secondaryLevel = gateway.intSettingOrNull(SettingsNamespace.SYSTEM, ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL),
            dualVolumePercent = runtime.prefs.dualVolumePercent,
            dualVolumeActive = runtime.prefs.dualVolumeActive,
            ringerMode = audio?.ringerMode ?: -1,
            zenMode = gateway.intSettingOrNull(SettingsNamespace.GLOBAL, ThorSystemControls.KEY_ZEN_MODE),
            dndAllowsMedia = policy?.let {
                it.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA != 0
            },
        )
    }

    /** With AYN's own choice, and what the engine had each time it was read back. */
    private fun effectsText(context: Context, gateway: AndroidThorPlatformGateway): String {
        val settings = VoimaSettings.get(context).value
        fun ayn(key: String) = gateway.intSettingOrNull(SettingsNamespace.SYSTEM, key)?.toString() ?: "not set"
        return rows(
            "Better speakers" to "${onOff(settings.betterSpeakers)} (${VoimaSpeakers.state.value})",
            "Equalizer" to "${settings.equalizer ?: "off"} (${VoimaEqualizer.state.value})",
            "Curve" to (settings.equalizerCurve?.joinToString(" ") ?: "none"),
            "AYN's equalizer" to "enable ${ayn("my_equalizer_enable")}, preset ${ayn("my_equalizer_presets")}",
        ) + VoimaEqualizer.report() + "\n"
    }

    private fun readSetup(context: Context): SetupReport {
        val pm = context.packageManager
        val updater = runCatching { Updater.get(context) }.getOrNull()
        return SetupReport(
            firmware = listOf("ro.build.display.id" to Build.DISPLAY) +
                FIRMWARE_PROPS.map { it to systemProperty(it) },
            securityPatch = Build.VERSION.SECURITY_PATCH,
            uptimeMs = SystemClock.elapsedRealtime(),
            updateChannel = updater?.channel?.value?.label ?: "unknown",
            updater = updater?.state?.value?.let(::updaterText) ?: "unknown",
            settingsFormat = runCatching {
                pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA).metaData?.getInt(SETTINGS_FORMAT_KEY, -1)
            }.getOrNull()?.takeIf { it >= 0 } ?: BuildConfig.SETTINGS_FORMAT,
            topLauncher = homePackage(context, Intent.CATEGORY_HOME),
            bottomLauncher = homePackage(context, Intent.CATEGORY_SECONDARY_HOME),
            keyboard = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')?.ifEmpty { null },
            reportedApps = ReportedApps.installed(context),
            access = Privileges.status(context).map { (grant, allowed) -> grant.title to allowed },
        )
    }

    /** The package [category]'s home resolves to, or null while Android would ask which one. */
    private fun homePackage(context: Context, category: String): String? = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
        context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()?.takeIf { it != "android" }

    private fun readHealth(context: Context): HealthReport {
        val am = context.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val stat = StatFs(Environment.getDataDirectory().path)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return HealthReport(
            ramAvailBytes = mem.availMem,
            ramTotalBytes = mem.totalMem,
            lowMemory = mem.lowMemory,
            appPssKb = runCatching { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss }.getOrNull(),
            storageFreeBytes = stat.availableBytes,
            storageTotalBytes = stat.totalBytes,
            appStorage = readAppStorage(context),
            thermalStatus = runCatching { context.getSystemService(PowerManager::class.java)?.currentThermalStatus }.getOrNull(),
            batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else null,
            batteryTenthsC = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE },
        )
    }

    private fun systemProperty(key: String): String? = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
            .invoke(null, key, "") as? String
    }.getOrNull()?.ifEmpty { null }

    /** AYN's own version properties as read on a Thor (firmware 1.0.0.377), readable without root. */
    private val FIRMWARE_PROPS = listOf("ro.fota.version", "ro.build.aynversion.release", "persist.vendor.app.version")
    private const val SETTINGS_FORMAT_KEY = "fi.voima.thor.SETTINGS_FORMAT"

    private fun duration(ms: Long): String {
        val minutes = ms / 60_000
        val days = minutes / (24 * 60)
        val hours = minutes / 60 % 24
        return listOfNotNull(days.takeIf { it > 0 }?.let { "$it d" }, hours.takeIf { it > 0 || days > 0 }?.let { "$it h" }, "${minutes % 60} min")
            .joinToString(" ")
    }

    internal fun readAppStorage(context: Context): AppStorageReport {
        val stats = runCatching {
            context.getSystemService(StorageStatsManager::class.java)
                ?.queryStatsForPackage(StorageManager.UUID_DEFAULT, context.packageName, Process.myUserHandle())
        }.getOrNull()
        val deCtx = runCatching { context.createDeviceProtectedStorageContext() }.getOrNull()
        val folders = listOf(
            "files" to folderBytes(context.filesDir),
            "no_backup" to folderBytes(context.noBackupFilesDir),
            "shared_prefs" to folderBytes(context.dataDir?.let { File(it, "shared_prefs") }),
            "databases" to folderBytes(context.dataDir?.let { File(it, "databases") }),
            "cache" to folderBytes(context.cacheDir),
            "code_cache" to folderBytes(context.codeCacheDir),
            "de_files" to folderBytes(deCtx?.filesDir),
            "de_shared_prefs" to folderBytes(deCtx?.dataDir?.let { File(it, "shared_prefs") }),
            "external_files" to folderBytes(runCatching { context.getExternalFilesDir(null) }.getOrNull()),
            "external_cache" to folderBytes(runCatching { context.externalCacheDir }.getOrNull()),
        )
        return AppStorageReport(
            androidAppBytes = stats?.appBytes,
            androidDataBytes = stats?.dataBytes,
            androidCacheBytes = stats?.cacheBytes,
            folders = folders,
        )
    }

    internal fun folderBytes(root: File?): Long {
        if (root == null || !root.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            if (f.isFile) {
                total += f.length()
            } else if (f.isDirectory) {
                f.listFiles()?.forEach { child -> stack.addLast(child) }
            }
        }
        return total
    }

    private fun size(bytes: Long): String = "%.1f GB".format(Locale.US, bytes / 1_073_741_824.0)

    internal fun sizeCompact(bytes: Long): String = when {
        bytes >= 1_073_741_824L -> "%.2f GB".format(Locale.US, bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> "%.2f MB".format(Locale.US, bytes / 1_048_576.0)
        bytes >= 1_024L -> "%.1f KB".format(Locale.US, bytes / 1_024.0)
        else -> "$bytes B"
    }

    private fun readReplay(context: Context): ReplayReport {
        val replay = Replay.get(context)
        val p = replay.settings.value
        return ReplayReport(p, replay.status.value.state)
    }

    private fun AndroidThorPlatformGateway.intSettingOrNull(namespace: SettingsNamespace, key: String): Int? =
        getIntSetting(namespace, key, UNSET).takeIf { it != UNSET }

    private fun brightnessText(info: DisplayBrightnessInfo?): String {
        if (info == null) return "unknown"
        val pct = ThorSystemControls.linearToPercent(info.brightness, info.min, info.max)
        return "%.4f linear, %d %% (range %.2f..%.2f, adjusted %.4f)".format(
            java.util.Locale.US, info.brightness, pct, info.min, info.max, info.adjustedBrightness,
        )
    }

    private fun onOff(on: Boolean) = if (on) "on" else "off"

    private fun rows(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("") { (name, value) -> "$name: $value\n" }

    private const val UNSET = Int.MIN_VALUE

    internal fun liteHardware(isLite: Boolean, read: () -> String): Pair<String, String>? =
        if (isLite) "Thor Lite hardware" to section(read) else null

    // An exception message can contain the file or account that a section failed to read.
    private inline fun section(read: () -> String): String =
        runCatching(read).getOrElse { "Could not read: ${it.javaClass.simpleName}" }
}
