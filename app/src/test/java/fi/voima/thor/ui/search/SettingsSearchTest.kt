package fi.voima.thor.ui.search

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.Dest
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** What the search finds, and that every row of every page is in it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsSearchTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val languages = AppLanguage.entries.filter { it != AppLanguage.SYSTEM }

    @Before fun aThor() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel(ThorModel.THOR.soc)
    }

    @After fun back() {
        Thor.builtFor = ThorModel.THOR
        AppLanguage.pick(app, AppLanguage.SYSTEM)
    }

    private fun search(advanced: Boolean = true, power: PowerSettings = PowerSettings()) = SettingsSearch(advanced, power)
    private fun SettingsSearch.names(typed: String) = find(typed).map { it.name }

    /** A row added to a page without a line in [allSettings] fails here, by its name and file. */
    @Test fun everyRowOfThePagesIsInTheList() {
        val known = listOf(ThorModel.THOR, ThorModel.DUO).flatMap { model ->
            Thor.builtFor = model
            ShadowBuild.setModel(if (model == ThorModel.DUO) "Retroid Pocket Duo" else "AYN Thor")
            ShadowBuild.setSystemOnChipModel(model.soc)
            allSettings()
        }.flatMap { s -> listOf(s.name()) + s.behind.map { str(it) } }.toSet()
        val missing = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (file in pageFiles()) for (title in titles(file.readText())) {
            val ids = Regex("""R\.(string|plurals)\.(\w+)""").findAll(title).map { it.groupValues[2] }.toList()
            if (ids.isEmpty()) {
                val made = "${file.name}: $title"
                seen += made
                if (made !in MADE_UP) missing += made
            }
            for (id in ids) {
                seen += id
                if (id in NOT_SETTINGS) continue
                val text = runCatching { str(R.string::class.java.getField(id).getInt(null)) }.getOrNull()
                if (text == null || text !in known) missing += "${file.name}: $id"
            }
        }
        assertEquals("add them to allSettings()", emptyList<String>(), missing)
        assertEquals("gone from the pages, take them out of this test", emptySet<String>(), NOT_SETTINGS + MADE_UP - seen)
    }

    @Test fun everySettingIsFoundByItsNameInEveryLanguage() {
        val lost = mutableListOf<String>()
        for (shown in languages) {
            AppLanguage.pick(app, shown)
            val search = search()
            for (typed in languages) for (s in allSettings()) {
                val name = Words.inLanguage(typed) { s.name() }
                if (search.find(name).none { it.name == s.name() }) lost += "$shown: $name"
            }
        }
        assertEquals(emptyList<String>(), lost)
    }

    @Test fun findsWhatPlayersCallIt() {
        val search = search()
        for ((typed, first) in listOf(
            "tdp" to "Power limit", "fps" to "Target fps", "rgb" to "Lights", "vibration" to "System vibration",
            "deadzone" to "Controller", "dead zone" to "Controller", "wifi" to "Turn off Wi-Fi", "wi-fi" to "Turn off Wi-Fi",
            "dark mode" to "App theme", "burn in" to "OLED protection", "gyro" to "Gyro aiming", "eq" to "Equalizer",
            "backup" to "Backup & reset", "recents" to "Replace Android's recent apps", "hz" to "Refresh rate", "launcher" to "Home app on the top screen",
            "功耗" to "Power limit", "帧率" to "Target fps", "灯" to "Lights", "震动" to "System vibration",
        )) assertEquals("$typed: ${search.names(typed).take(5)}", first, search.names(typed).firstOrNull())
        assertTrue("${search.names("battery")}", search.names("battery").take(3).containsAll(listOf("Battery drain", "Battery health")))
    }

    /** A page's own name leads to the page, and a word no page is called by to the main switch or the most used setting. */
    @Test fun aCommonWordFindsThePageOrTheMainSwitchFirst() = firstOnes(
        listOf(false, true),
        listOf("fan", "风扇") to "Fan, Power",
        listOf("lights", "light", "灯光", "灯") to "Lights, ",
        listOf("sleep", "睡眠", "休眠") to "Sleep, ",
        listOf("power", "电源") to "Power, ",
        listOf("keyboard", "键盘", "输入法") to "Keyboard, Bottom screen",
        listOf("capture", "录屏", "截屏") to "Capture, ",
        listOf("replay", "回放") to "Instant replay, Capture",
        listOf("shortcuts", "快捷键") to "Shortcuts, ",
        listOf("recents", "最近任务", "最近应用") to "Replace Android's recent apps, Bottom screen",
        listOf("battery", "电池") to "Battery time left, Bottom screen",
        listOf("performance", "性能") to "Performance, Power",
        listOf("sound", "声音") to "Sounds, System",
        listOf("game", "games", "游戏") to "Games, Power",
        listOf("theme", "主题") to "Theme, Bottom screen > Appearance",
    )

    /** Also when the name of the one behind Advanced settings fits better. */
    @Test fun aRowThatWorksAtOnceGoesBeforeOneBehindAdvancedSettings() = firstOnes(
        listOf(false),
        listOf("fan speed") to "Profile, Power > Fan > Fan",
        listOf("recent apps") to "Replace Android's recent apps, Bottom screen",
        listOf("bluetooth", "蓝牙") to "Turn off Bluetooth, Sleep",
        listOf("cpu speed") to "Performance, Power",
        // Nothing else is called that.
        listOf("power lim", "power limit") to "Power limit, System > Advanced settings",
    )

    /** [expected]: the words that lead to the same result, and its name and page. */
    private fun firstOnes(advanced: List<Boolean>, vararg expected: Pair<List<String>, String>) {
        val wrong = advanced.flatMap { on ->
            val search = search(on)
            expected.flatMap { (words, first) ->
                words.mapNotNull { typed ->
                    val found = search.find(typed).take(5).map { "${it.name}, ${it.page}" }
                    if (found.firstOrNull() == first) null else "$typed, advanced $on: $found"
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun oneTypingMistakeIsForgiven() {
        val search = search()
        for ((typed, first) in listOf(
            "vibraton" to "System vibration", "vibratoin" to "System vibration", "brightnes" to "Brightness", "brihgtness" to "Brightness",
            "refesh rate" to "Refresh rate", "wallpapper" to "Wallpaper", "keybord" to "Keyboard", "langage" to "Language",
        )) assertEquals("$typed: ${search.names(typed).take(5)}", first, search.names(typed).firstOrNull())
        assertEquals(emptyList<String>(), search.names("qqqq"))
        assertEquals(emptyList<String>(), search.names("  "))
        assertFalse(oneMistake("lamp", "light"))
    }

    /** While Advanced settings are off, their rows lead to that switch, unless a hidden choice is in effect. */
    @Test fun aRowOfAdvancedSettingsLeadsToTheirSwitch() {
        fun limit(search: SettingsSearch) = search.find("tdp").first()
        val off = limit(search(advanced = false))
        assertEquals(AppRoute(Dest.SYSTEM), off.route)
        assertEquals(listOf("Advanced settings"), off.sought!!.names)
        assertEquals("System > Advanced settings", off.page)
        for (shown in listOf(limit(search()), limit(search(advanced = false, power = PowerSettings(wattLimit = 8))))) {
            assertEquals(Dest.POWER, shown.route.dest)
            assertEquals("Power limit", shown.sought!!.names.first())
            assertEquals("Power > Performance", shown.page)
        }
    }

    @Test fun aPageThisDeviceDoesNotHaveIsNotOffered() {
        Thor.builtFor = ThorModel.DUO
        ShadowBuild.setModel("Retroid Pocket Duo")
        ShadowBuild.setSystemOnChipModel(ThorModel.DUO.soc)
        val gone = Dest.entries.filter { !it.offered }.toSet()
        assertTrue("$gone", Dest.LIGHTS in gone)
        assertTrue(search().find("rgb").none { it.route.dest in gone })
        assertTrue("${search().names("bug")}", "Report a problem" in search().names("bug").take(3))
    }

    private fun pageFiles(): List<File> {
        val code = File("src/main/java/fi/voima/thor")
        return listOf("assistant", "power", "sleep", "screens", "lights").flatMap { File(code, "ui/$it").listFiles()!!.sorted() } +
            code.resolve("replay").listFiles()!!.filter { it.isFile && "Section(" in it.readText() }
    }

    /** The first argument of every call that makes a row or a section, as it stands in the code. */
    private fun titles(code: String): List<String> = ROW.findAll(code).map { call ->
        var depth = 0
        val from = call.range.last + 1
        var to = from
        while (depth > 0 || code[to] !in ",)") {
            if (code[to] in "({[") depth++ else if (code[to] in ")}]") depth--
            to++
        }
        code.substring(from, to).trim()
    }.filter { it.isNotEmpty() && it != "\"\"" }.toList()

    private companion object {
        val ROW = Regex("""(?<!fun )(?<!fun <T> )\b(?:SettingRow|ToggleRow|ChoiceRow|NavRow|Stepper|SliderRow|PercentStepper|ColourRow|ValueRow|StatusRow|Section|row)\(""")

        /** Titles that aren't settings. */
        val NOT_SETTINGS = setOf(
            // Something to fix, and what a row says meanwhile.
            "the_panel_is_not_connected", "saving_wallpaper", "allow_display_over_other_apps_for_the_in", "allow_usage_access_so_per_game_settings_can",
            "needs_attention", "the_root_helper_is_not_running", "another_sleep_app_is_installed", "lid_sensor_not_found",
            "some_settings_were_not_restored_after_wake", "forget_pending_changes", "thor_lite_support_is_experimental", "retroid_pocket_duo_test",
            // Readings.
            "now", "this_device", "x_of_its_design_capacity", "live_stats", "while_asleep_last_7_days", "average_drain", "battery_2", "best_and_worst", "charge",
            "deep_sleep", "drain", "end", "measured_sleep", "standby_time", "t_when", "woke_with_the_lid_closed", "recent",
            // Groups whose rows are all in the list, and Home's ways to other pages.
            "auto", "system", "device", "back_up", "power_and_fan", "fan_and_sleep", "this_thor", "bottom_screen", "open_the_panel", "access", "allowed", "everything_is_allowed", "still_to_allow",
            // One item of a list, or what is open for it.
            "x_tile", "move_x_to_page", "tap_a_tile_to_add_it_to_page", "edit_x", "hold_for", "hue", "shade",
            "a_custom_look", "in_use_x", "save_name", "yours_x_of_x", "start_recording_2_min", "stop_recording", "permissions_allowed",
        )

        /** Titles made in code: the names of games, apps, profiles and presets, and lists that [allSettings] goes through itself. */
        val MADE_UP = setOf(
            "AppearancePage.kt: str(title)",
            "AppearancePage.kt: label",
            "BottomScreenPage.kt: AssistantTab.APPEARANCE.label",
            "BottomScreenPage.kt: AssistantTab.SWAP_SCREENS.label",
            "BottomScreenPage.kt: tab.label",
            "CaptureRows.kt: title",
            "ChangelogScreen.kt: build.title",
            "DevicePage.kt: \"-\"",
            "DevicePage.kt: d.name",
            "DevicePage.kt: label",
            "DevicePage.kt: r.charging.text",
            "DevicePage.kt: s.wearText",
            "DevicePage.kt: \"Android\"",
            "DevicePage.kt: \"GPU\"",
            "DevicePage.kt: \"RAM\"",
            "DevicePage.kt: if (i == 0) \"CPU\" else \"\"",
            "FanPage.kt: title",
            "GamesPage.kt: app.label",
            "LightsPage.kt: label",
            "LightsPage.kt: p.name",
            "PanelConnection.kt: label",
            "PanelEditorPage.kt: d.title",
            "PanelEditorPage.kt: \"free\"",
            "PanelEditorPage.kt: \"placed\"",
            "PanelEditorPage.kt: \"size\"",
            "PerformancePage.kt: \"\${clusterName(p, policies)} ×\${p.cpus.size}\"",
            "PerformancePage.kt: \"GPU\"",
            "PerformancePage.kt: name",
            "PerformancePage.kt: title",
            "PowerPage.kt: text",
            "ProblemReportPage.kt: label = item.name",
            "SavedProfilesPage.kt: setup.name",
            "ShortcutsScreen.kt: face.label(s.buttons)",
            "SleepPage.kt: SubPage.ACTIVITY.title",
            "SleepPage.kt: SubPage.BATTERY.title",
            "SleepPage.kt: \"\${kindLabel(g.kind)} · \${dateTime(g.startedAt)}\"",
            "SystemScreen.kt: p.label",
            "SystemScreen.kt: n",
            "UpdatesSection.kt: row.title",
        )
    }
}
