package fi.voima.thor.sleep

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    private val app = AppStatus(installed = true, version = "3.19", state = "Auto, running", usable = true)

    private val data = DiagnosticsData(
        appVersion = "1.2.3 (45)",
        android = "13 (SDK 33)",
        model = "AYN Thor (thor)",
        settings = SleepSettings(enabled = true, wifiOff = true, lidStayAsleep = true, delayMs = 60_000),
        capabilities = Capabilities(
            root = true, lid = InputNode("/dev/input/event3", FoundBy.NAME), lidReadable = true, isThor = true,
            powerButton = InputNode("/dev/input/event0", FoundBy.NAME), docked = false,
            batterySaverControl = true, chargingSeparationControl = false,
        ),
        switches = SwitchStates(wifi = true, bluetooth = false, batterySaver = null, chargingSeparation = true),
        apps = AppsStatus(app, AppStatus(false, null, null, false), emptyList(), null, syncReady = false),
        record = CycleState(changes = mapOf(Item.WIFI to Change("on", "off"))),
        battery = BatteryNow(64, false, 3_200_000, 5_000_000, 520_000),
        sessions = (1..7).map { SleepSession(it * 1_000L, it * 2_000L, 80, 70, 4 * 3_600_000L, false, it) },
        log = listOf(LogGroup(LogKind.SLEEP, 1, 1, listOf("Wi-Fi turned off", "Bluetooth already off"))),
    )

    @Test fun containsEverySection() {
        val text = Diagnostics.text(data)
        val expected = listOf(
            "App version: 1.2.3 (45)", "Android: 13 (SDK 33)", "Model: AYN Thor (thor)",
            "== Settings ==", "Manage sleep: on", "Turn off Wi-Fi: on", "Sleep after (ms): 60000",
            "Go back to sleep if it wakes while closed: on", "Sync before sleep and after wake: off",
            "== Capabilities ==", "Root: yes", "Lid sensor: /dev/input/event3, found by name, readable",
            "Power button: /dev/input/event0", "External display now: no", "Battery Saver control: yes",
            "Direct Power Supply control: no",
            "== Now ==", "Wi-Fi: on", "Bluetooth: off", "Battery Saver: unknown", "Direct Power Supply: on",
            "== Apps ==", "Syncthing-Fork: 3.19, Auto, running, usable", "BasicSync: not installed",
            "== Cycle record ==", "Wi-Fi: on -> off", "Pending restore: Wi-Fi",
            "== Battery ==", "Design as read (uAh): 520000", "Design used (uAh): 5200000", "Design taken as 10x: yes",
            "Capacity (uAh): 5000000 from learned full", "Health: 96.2%",
            "== Last 5 sessions ==",
            "== Activity log ==", "  Wi-Fi turned off", "  Bluetooth already off",
        )
        expected.forEach { assertTrue("missing \"$it\" in:\n$text", it in text) }
        val sessions = text.substringAfter("== Last 5 sessions ==").substringBefore("== Activity log ==").trim().lines()
        assertTrue(sessions.toString(), sessions.size == 5 && sessions.all { "counts" in it })
    }

    @Test fun healthPastOneHundredPercentStaysAsRead() {
        val text = Diagnostics.text(data.copy(battery = BatteryNow(64, false, 3_200_000, 6_354_000, 5_938_000)))
        listOf("Learned full (uAh): 6354000", "Design as read (uAh): 5938000", "Health: 107.0%").forEach { assertTrue("missing \"$it\" in:\n$text", it in text) }
    }

    @Test fun theBugReportNamesOnlyAppsPickedToPause() {
        val named = data.copy(
            settings = data.settings.copy(pausedApps = setOf("org.picked")),
            game = "com.game, 5 processes, 3 frozen",
            record = CycleState(
                changes = mapOf(
                    Item.GAME to FrozenGame("com.game", 10_123, listOf(4000)).change(),
                    Item.APPS to listOf(FrozenGame("org.picked", 10_124, listOf(4001))).change(),
                ),
            ),
            sessions = listOf(data.sessions[0].copy(wokenBy = WokenBy(WakeCause.APP, "com.alarm_clock"))),
            log = listOf(LogGroup(LogKind.SLEEP, 1, 1, listOf("Game paused (com.game)", "Apps paused (org.picked, org.Earlier)"))),
        )
        val own = Diagnostics.text(named)
        listOf("com.game, 5", "com.game:10123", "APP:com.alarm_clock", "(com.game)", "org.Earlier").forEach { assertTrue(it, it in own) }

        val report = Diagnostics.text(named.copy(nameOnlyPickedApps = true))
        listOf("com.game", "com.alarm_clock", "org.Earlier").forEach { assertFalse("$it in:\n$report", it in report) }
        val expected = listOf(
            "Game in front: an app, 5 processes, 3 frozen", "Paused game: an app:10123 -> 4000", "Paused apps: org.picked:10124 -> 4001",
            "ended by APP:an app", "  Game paused (an app)", "  Apps paused (org.picked, an app)",
        )
        expected.forEach { assertTrue("missing \"$it\" in:\n$report", it in report) }
    }

    @Test fun saysHowManyOlderLogGroupsWereLeftOut() {
        val trimmed = Diagnostics.text(data.copy(logOmitted = 24))
        assertTrue("Newest 1; 24 older left out" in trimmed)
        assertTrue("left out" !in Diagnostics.text(data))
    }
}
