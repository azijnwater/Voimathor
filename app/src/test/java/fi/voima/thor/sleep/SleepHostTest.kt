package fi.voima.thor.sleep

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Root as the Thor answers it: the lid reads open at start, and Wi-Fi follows the command. */
private class ThorShell(private val wifi: WifiManager) : RootExec {
    /** Every command with the thread that sent it. */
    val sent: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())
    /** Runs while the sleep key is being pressed. */
    @Volatile var whilePressing: () -> Unit = {}

    override fun exec(command: String): Result<String?> {
        sent += command to Thread.currentThread().name
        @Suppress("DEPRECATION")
        return when {
            command.startsWith("getevent") -> Result.success("0000")
            command == "input keyevent 223" -> Result.success(null).also { whilePressing() }
            command == "cmd wifi set-wifi-enabled disabled" -> Result.success(null).also { wifi.setWifiEnabled(false) }
            command == "cmd wifi set-wifi-enabled enabled" -> Result.success(null).also { wifi.setWifiEnabled(true) }
            // Without an answer the switch waits out its five seconds in every sleep.
            command.startsWith("cmd wifi set-scan-always-available") -> Result.success(null).also {
                Settings.Global.putInt(ApplicationProvider.getApplicationContext<Context>().contentResolver, "wifi_scan_always_enabled", if (command.endsWith("enabled")) 1 else 0)
            }
            command == "settings get global low_power" -> Result.success("0")
            else -> Result.success(null)
        }
    }

    fun threadsOf(command: String) = synchronized(sent) { sent.filter { it.first == command }.map { it.second } }
}

private val KEY_TIME = Regex("Sleep key at \\d\\d:\\d\\d:\\d\\d\\.\\d{3}")

@RunWith(RobolectricTestRunner::class)
class SleepHostTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val power = context.getSystemService(PowerManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val shell = ThorShell(wifi)
    private val trace: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private lateinit var host: SleepHost
    private val lidEvents = PipedOutputStream()

    @Before fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_WIFI_STATE, Manifest.permission.CHANGE_WIFI_STATE)
        @Suppress("DEPRECATION")
        wifi.setWifiEnabled(true)
        shadowOf(power).setIsInteractive(true)
        @Suppress("DEPRECATION")
        context.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 80).putExtra(BatteryManager.EXTRA_SCALE, 100),
        )
        VoimaSettings.resetForTest()
        VoimaSettings.get(context).update { it.copy(onboardingDone = true) }

        // The lid sensor: a fake sysfs entry named hall_switch, and a pipe behind its event node so the reader blocks.
        val sys = tmp.newFolder("sys")
        val dev = tmp.newFolder("dev")
        File(sys, "event3/device").mkdirs()
        File(sys, "event3/device/name").writeText("hall_switch\n")
        File(dev, "event3").createNewFile()
        val lidNode = PipedInputStream(lidEvents)

        host = SleepHost(context, shell, InputDevices(sys, dev.path) { lidNode })
        host.trace = { trace += "$it on ${Thread.currentThread().name}" }
        host.store.update { SleepSettings(enabled = true, wifiOff = true, locationOff = false, lidStayAsleep = true) }
        host.start()
        drain()
    }

    @After fun tearDown() {
        runCatching { lidEvents.close() }
        host.shutdown()
        VoimaSettings.resetForTest()
    }

    /** Waits until both threads have handled everything posted so far, lid first. */
    private fun drain() {
        shadowOf(Looper.getMainLooper()).idle()
        val done = CountDownLatch(1)
        Handler(host.lidLooper).post { Handler(host.cycleLooper).post { done.countDown() } }
        assertTrue("sleep threads stuck", done.await(10, TimeUnit.SECONDS))
    }

    /** As [drain], for steps that wait for another app: time passes, broadcasts arrive, and BasicSync says it is in [mode], or nothing. */
    private fun drainWhileBasicSyncSays(mode: BasicSyncMode?) {
        val done = CountDownLatch(1)
        Handler(host.lidLooper).post { Handler(host.cycleLooper).post { done.countDown() } }
        waitUntil("the sleep threads", between = {
            if (mode != null) context.sendBroadcast(Intent(BasicSync.STATE_CHANGED).putExtra("mode", mode.wire))
            shadowOf(Looper.getMainLooper()).idle()
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        }) { done.count == 0L }
    }

    private fun install(pkg: String, version: String, code: Long) {
        val info = ApplicationInfo().apply { packageName = pkg; enabled = true; nonLocalizedLabel = pkg }
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply { packageName = pkg; versionName = version; longVersionCode = code; applicationInfo = info },
        )
    }

    private fun sent(action: String) = shadowOf(context as Application).broadcastIntents.count { it.action == action }

    private val syncMode = PrefsSyncModeStore.open(context)

    /** The sync option is on, and sleep keeps BasicSync stopped that was on Auto. */
    private fun keepBasicSyncStopped() {
        install(BasicSync.PACKAGE, "3.19", BasicSync.REPORTS_COUNTS)
        syncMode.save(BasicSyncMode.AUTO)
        host.store.update { it.copy(basicSync = true, syncAroundSleep = true) }
        host.start()
        drainWhileBasicSyncSays(BasicSyncMode.STOPPED)
        assertEquals(BasicSyncMode.AUTO, syncMode.load())
        assertEquals(0, sent(BasicSync.AUTO_MODE))
    }

    private fun screen(on: Boolean, broadcast: Boolean = on) {
        shadowOf(power).setIsInteractive(on)
        context.sendBroadcast(Intent(if (broadcast) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun lid(closed: Boolean) {
        lidEvent(closed)
        waitUntil("lid ${if (closed) "closed" else "open"}") { LidMemory.open(context).closed == closed }
    }

    private fun lidEvent(closed: Boolean) {
        val frame = ByteBuffer.allocate(InputEvent.SIZE).order(ByteOrder.LITTLE_ENDIAN)
        frame.position(16)
        frame.putShort(InputEvent.EV_SW.toShort()).putShort(InputEvent.SW_LID.toShort()).putInt(if (closed) 1 else 0)
        lidEvents.write(frame.array())
        lidEvents.flush()
    }

    @Test fun screenEventsGoToTheLidThreadFirstThenTheCycle() {
        screen(false)
        drain()
        assertEquals(listOf("lid screenOff on voima-sleep-lid", "cycle screenOff on voima-sleep"), trace)
        assertFalse(wifi.isWifiEnabled)
        assertEquals(listOf("voima-sleep"), shell.threadsOf("cmd wifi set-wifi-enabled disabled"))
        assertTrue("a battery session started", host.sessions.open() != null)

        screen(true)
        drain()
        assertEquals(
            listOf(
                "lid screenOff on voima-sleep-lid", "cycle screenOff on voima-sleep",
                "lid screenOn on voima-sleep-lid", "cycle screenOn on voima-sleep",
            ),
            trace,
        )
        assertTrue(wifi.isWifiEnabled)
        assertEquals(1, host.sessions.history().size)
    }

    @Test fun broadcastsThatDisagreeWithIsInteractiveAreIgnored() {
        shadowOf(power).setIsInteractive(true)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        drain()
        assertTrue(trace.isEmpty())
        assertTrue(wifi.isWifiEnabled)
    }

    @Test fun aFalseWakeIsSentBackToSleepOnTheLidThreadWhileTheCycleIsBusy() {
        screen(false)
        drain()
        lid(closed = true)

        // A long step (a sync) holds the cycle thread.
        val release = CountDownLatch(1)
        Handler(host.cycleLooper).post { release.await(20, TimeUnit.SECONDS) }
        screen(true)
        waitUntil("the sleep key") { shell.threadsOf("input keyevent 223").isNotEmpty() }
        assertTrue(shell.threadsOf("input keyevent 223").all { it == "voima-sleep-lid" })
        assertFalse("the cycle has not seen the screen-on yet", trace.any { it.startsWith("cycle screenOn") })
        release.countDown()
        drain()

        assertTrue(trace.last().startsWith("cycle screenOn"))
        assertFalse("a false wake restores nothing", wifi.isWifiEnabled)
        assertEquals(1, host.sessions.open()!!.falseWakes)
        assertTrue(host.log.groups().any { g -> g.kind == LogKind.LID && "Woke with the lid closed, sent back to sleep" in g.steps })

        // The key worked; the lid opens and the owner wakes it for real.
        screen(false)
        drain()
        lid(closed = false)
        screen(true)
        drain()
        assertTrue(wifi.isWifiEnabled)
        assertEquals(1, host.sessions.history().single().falseWakes)
    }

    /**
     * The press holds the lid thread, so a lid that opens meanwhile is heard only afterwards, and the key can't be taken back:
     * the Thor falls asleep with the lid open. The next wake is a real one.
     */
    @Test fun aLidThatOpensWhileTheSleepKeyIsPressedIsHeardTooLate() {
        screen(false)
        drain()
        lid(closed = true)
        val pressing = CountDownLatch(1)
        val lands = CountDownLatch(1)
        shell.whilePressing = {
            pressing.countDown()
            lands.await(20, TimeUnit.SECONDS)
        }
        screen(true)
        assertTrue(pressing.await(10, TimeUnit.SECONDS))
        assertTrue("the time of the key is in the log before it is pressed", host.log.groups().any { g -> g.steps.any { KEY_TIME.matches(it) } })
        lidEvent(closed = false)
        screen(false)
        lands.countDown()
        waitUntil("the lid is heard") { LidMemory.open(context).closed == false }
        drain()
        assertEquals(1, shell.threadsOf("input keyevent 223").size)
        assertFalse("asleep with the lid open", wifi.isWifiEnabled)

        screen(true)
        drain()
        assertTrue(wifi.isWifiEnabled)
        assertEquals(CycleState(), host.record.state)
        assertEquals("no second key", 1, shell.threadsOf("input keyevent 223").size)
    }

    @Test fun aLidThatReadsOpenLateStillGivesWifiBack() {
        lid(closed = true)
        screen(false)
        drain()
        // The key does nothing here, so the Thor stays on.
        screen(true)
        drain()
        assertFalse(wifi.isWifiEnabled)
        lid(closed = false)
        drain()
        assertTrue(wifi.isWifiEnabled)
        assertEquals(CycleState(), host.record.state)
        assertEquals("the sleep ended", 1, host.sessions.history().size)
    }

    @Test fun theDelayAlarmReturnsAtOnceAndAWakeLockBridgesToTheStep() {
        host.store.update { it.copy(delayMs = 60_000) }
        drain()
        screen(false)
        drain()
        // A long step (a sync) holds the cycle thread.
        val release = CountDownLatch(1)
        Handler(host.cycleLooper).post { release.await(20, TimeUnit.SECONDS) }
        val returned = Executors.newSingleThreadExecutor().submit { host.alarmFired() }
        returned.get(2, TimeUnit.SECONDS)
        val bridge = ShadowPowerManager.getLatestWakeLock()
        assertTrue("held until the step starts", bridge.isHeld)
        assertTrue(wifi.isWifiEnabled)

        release.countDown()
        drain()
        assertFalse(bridge.isHeld)
        assertFalse("the delay step ran", wifi.isWifiEnabled)
    }

    @Test fun anotherSleepAppGetsBasicSyncBackInItsMode() {
        keepBasicSyncStopped()
        install(Conflict.SLEEP.pkg, "1", 1)
        host.start()
        drainWhileBasicSyncSays(BasicSyncMode.STOPPED)
        assertEquals(1, sent(BasicSync.AUTO_MODE))
        assertNull(syncMode.load())

        // The other app is gone, and the player picked another mode meanwhile.
        shadowOf(context.packageManager).removePackage(Conflict.SLEEP.pkg)
        host.start()
        drainWhileBasicSyncSays(BasicSyncMode.STARTED)
        assertEquals(BasicSyncMode.STARTED, syncMode.load())
    }

    @Test fun manageSleepOffWithThePageClosedGivesBasicSyncItsModeBack() {
        keepBasicSyncStopped()
        host.control.setEnabled(false)
        drainWhileBasicSyncSays(BasicSyncMode.STOPPED)
        assertEquals(1, sent(BasicSync.AUTO_MODE))
        assertNull(syncMode.load())
    }

    @Test fun aBasicSyncThatDoesNotAnswerGetsItsModeBackAtTheNextStart() {
        keepBasicSyncStopped()
        host.control.setEnabled(false)
        drainWhileBasicSyncSays(null)
        assertEquals(0, sent(BasicSync.AUTO_MODE))
        assertEquals(BasicSyncMode.AUTO, syncMode.load())
        host.start()
        drainWhileBasicSyncSays(BasicSyncMode.STOPPED)
        assertEquals(1, sent(BasicSync.AUTO_MODE))
        assertNull(syncMode.load())
    }

    @Test fun whatKeyMapperSaidBeforeNobodyListenedIsForgotten() {
        install(KeyMapper.PACKAGES.first(), "4.7.3", 1)
        assertNull(host.control.setKeyMapper(true))
        drainWhileBasicSyncSays(null)
        context.sendBroadcast(Intent(KeyMapper.STATE_CHANGED).putExtra(KeyMapper.EXTRA_PAUSED, false))
        drainWhileBasicSyncSays(null)
        // The player pauses the mappings while the option is off, and nobody hears it.
        host.control.setKeyMapper(false)
        drainWhileBasicSyncSays(null)
        host.control.setKeyMapper(true)
        drainWhileBasicSyncSays(null)

        screen(false)
        drainWhileBasicSyncSays(null)
        assertEquals("asked for proof", 1, sent(KeyMapper.PAUSE))
        screen(true)
        drainWhileBasicSyncSays(null)
        assertEquals("the player paused them, not sleep", 0, sent(KeyMapper.RESUME))
    }

    @Test fun turningManageSleepOffGivesBackAndStopsListening() {
        screen(false)
        drain()
        assertFalse(wifi.isWifiEnabled)
        // The page is only open while awake; Manage sleep goes off before the wake reaches the cycle.
        shadowOf(power).setIsInteractive(true)
        host.control.setEnabled(false)
        drain()
        drain()
        assertTrue(wifi.isWifiEnabled)
        assertTrue(host.record.state == CycleState())
        trace.clear()
        screen(false)
        drain()
        assertTrue("no longer listening", trace.isEmpty())
    }
}
