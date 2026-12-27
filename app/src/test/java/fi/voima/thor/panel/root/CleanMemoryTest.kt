package fi.voima.thor.panel.root

import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.panel.controls.AndroidThorPlatformGateway
import fi.voima.thor.panel.controls.ClearMemoryResult
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.RootShellControlBackend
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.service.cleanMemoryText
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Clean Memory from the button to the root worker, with the app's own list of running apps as Android gives it: only itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CleanMemoryTest {
    private class FakeWorker(private val closed: Int) : Binder() {
        var asked = 0

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WorkerProtocol.DESCRIPTOR)
            reply?.writeNoException()
            when (code) {
                WorkerProtocol.TX_PING -> reply?.writeInt(WorkerProtocol.PROTOCOL_VERSION)
                WorkerProtocol.TX_REGISTER_CLIENT -> reply?.writeInt(1)
                WorkerProtocol.TX_CLOSE_BACKGROUND_APPS -> { asked++; reply?.writeInt(closed) }
            }
            return true
        }
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var worker: PanelWorkerClient? = null

    private fun controls(transport: () -> Unit): ThorSystemControls {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        val root = RootClient(transport = { transport(); null })
        val client = PanelWorkerClient(context, root).also { worker = it }
        val bridge = PanelPrivilegedBridge(context, worker = client, shellFallback = RootShellControlBackend(root))
        return ThorSystemControls(AndroidThorPlatformGateway(context), bridge, PanelPrefs(context))
    }

    @After fun dropWorker() { worker?.shutdown() }

    @Test fun theRootWorkerClosesTheAppsInOneCall() {
        val fake = FakeWorker(closed = 3)
        val result = controls { PanelWorkerClient.onBinderReceived(fake) }.clearMemory()
        assertEquals(3, result.killedCount)
        assertEquals(1, fake.asked)
    }

    @Test fun withoutRootItIsAFailureAndNotNothingToClose() {
        val result = controls { error("root is not answering") }.clearMemory()
        assertEquals(-1, result.killedCount)
    }

    @Test fun theNoticeTellsAFailureFromNothingToClose() {
        assertEquals("Couldn't close background apps. Check System > Permissions.", cleanMemoryText(ClearMemoryResult(-1, "6.4 GB")))
        assertEquals("No background apps closed (6.4 GB free)", cleanMemoryText(ClearMemoryResult(0, "6.4 GB")))
        assertEquals("Closed 1 background app (6.4 GB free)", cleanMemoryText(ClearMemoryResult(1, "6.4 GB")))
        assertEquals("Closed 3 background apps (6.4 GB free)", cleanMemoryText(ClearMemoryResult(3, "6.4 GB")))
    }

    private fun process(importance: Int, vararg packages: String, uid: Int = 10_100) =
        RunningAppProcessInfo(packages.first(), 1, arrayOf(*packages)).also {
            it.importance = importance
            it.uid = uid
        }

    private fun closed(
        vararg processes: RunningAppProcessInfo,
        spare: Set<String> = emptySet(),
        spareUids: Set<Int> = emptySet(),
        isPlayersApp: (String) -> Boolean = { true },
    ) = appsToClose(processes.toList(), spare, spareUids, isPlayersApp)

    @Test fun onlyAppsNothingUsesAreClosed() {
        val notIdle = listOf(
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            RunningAppProcessInfo.IMPORTANCE_VISIBLE,
            RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE,
            RunningAppProcessInfo.IMPORTANCE_SERVICE,
            RunningAppProcessInfo.IMPORTANCE_TOP_SLEEPING,
            RunningAppProcessInfo.IMPORTANCE_CANT_SAVE_STATE,
            RunningAppProcessInfo.IMPORTANCE_GONE,
            0, 401, -1,
        ).map { process(it, "com.used.app$it".replace("-", "_")) }
        assertEquals(listOf("com.idle.app"), closed(*notIdle.toTypedArray(), process(CACHED, "com.idle.app")))
    }

    @Test fun anAppWithOneProcessInUseStaysWhole() {
        assertEquals(
            emptyList<String>(),
            closed(process(CACHED, "com.game"), process(RunningAppProcessInfo.IMPORTANCE_FOREGROUND, "com.game", "com.shared"), process(CACHED, "com.shared")),
        )
    }

    @Test fun onlyAppsThatAreGoneCount() {
        fun running(pid: Int, name: String) = process(CACHED, name).also { it.pid = pid }
        val before = listOf(running(1, "com.gone"), running(2, "com.stays"), running(3, "com.stays"), running(4, "com.again"))
        val after = listOf(running(3, "com.stays"), running(9, "com.again"))
        assertEquals(2, closedApps(listOf("com.gone", "com.stays", "com.again"), before, after))
    }

    @Test fun sparedAppsPlayersAndOddNamesStay() {
        val apps = arrayOf(
            process(CACHED, "com.idle.app"), process(CACHED, "com.idle.app"),
            process(CACHED, "com.launcher"),
            process(CACHED, "com.music", uid = 10_200),
            process(CACHED, "com.system"),
            process(CACHED, "com.odd; reboot"), process(CACHED, "-1"), process(CACHED, ""),
            RunningAppProcessInfo().also { it.importance = CACHED },
        )
        assertEquals(
            listOf("com.idle.app"),
            closed(*apps, spare = setOf("com.launcher"), spareUids = setOf(10_200), isPlayersApp = { it != "com.system" }),
        )
    }

    @Test fun onlyInstalledAppsAreThePlayers() {
        fun app(flags: Int, uid: Int = 10_100) = ApplicationInfo().also { it.flags = flags; it.uid = uid }
        assertTrue(isPlayersApp(app(ApplicationInfo.FLAG_INSTALLED)))
        assertFalse("an app Android doesn't know", isPlayersApp(null))
        assertFalse(isPlayersApp(app(ApplicationInfo.FLAG_SYSTEM)))
        assertFalse(isPlayersApp(app(ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)))
        assertFalse(isPlayersApp(app(ApplicationInfo.FLAG_PERSISTENT)))
        assertFalse(isPlayersApp(app(0, uid = Process.SYSTEM_UID)))
        assertFalse(isPlayersApp(app(0, uid = 1_000_000 + Process.SYSTEM_UID)))
    }

    @Test fun aScreenThatIsOffKeepsItsFrontApp() {
        val game = ScreenTask(listOf("com.game"), visible = true)
        val behind = ScreenTask(listOf("com.behind"), visible = false)
        assertEquals(listOf("com.game"), appsInSight(listOf(game, behind)))
        assertEquals(
            listOf("com.game"),
            appsInSight(listOf(ScreenTask(listOf("com.video"), visible = false, floating = true), ScreenTask(listOf("com.game"), visible = false), behind)),
        )
        assertEquals(emptyList<String>(), appsInSight(emptyList()))
    }

    @Test fun anEmptyTaskInFrontOfTheGameOnAScreenThatIsOff() {
        val empty = ScreenTask(emptyList(), visible = false)
        val game = ScreenTask(listOf("com.game"), visible = false)
        val behind = ScreenTask(listOf("com.behind"), visible = false)
        assertEquals(listOf("com.game"), appsInSight(listOf(empty, game, behind)))
    }

    /** The worker finds these by name, and only on a Thor would a wrong one show. */
    @Test fun android13HasTheHiddenCallsTheWorkerUses() {
        val int = Int::class.javaPrimitiveType!!
        val activity = Class.forName("android.app.IActivityManager")
        assertEquals(List::class.java, activity.getMethod("getRunningAppProcesses").returnType)
        assertEquals(List::class.java, activity.getMethod("getServices", int, int).returnType)
        activity.getMethod("killBackgroundProcesses", String::class.java, int)
        assertEquals(List::class.java, Class.forName("android.media.IAudioService").getMethod("getActivePlaybackConfigurations").returnType)
        val playback = Class.forName("android.media.AudioPlaybackConfiguration")
        assertEquals(int, playback.getMethod("getClientUid").returnType)
        assertEquals(int, playback.getMethod("getPlayerState").returnType)
        assertEquals(2, playback.getField("PLAYER_STATE_STARTED").getInt(null))
        val task = Class.forName("android.app.ActivityTaskManager\$RootTaskInfo")
        listOf("topActivity", "baseActivity", "visible", "configuration").forEach { task.getField(it) }
    }

    private companion object {
        const val CACHED = RunningAppProcessInfo.IMPORTANCE_CACHED
    }
}
