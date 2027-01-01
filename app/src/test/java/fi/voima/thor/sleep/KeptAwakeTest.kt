package fi.voima.thor.sleep

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootExec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeptAwakeTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun install(pkg: String, uid: Int, flags: Int = 0) {
        val info = ApplicationInfo().apply { packageName = pkg; this.uid = uid; this.flags = flags; enabled = true; nonLocalizedLabel = "Label of $pkg" }
        shadowOf(ctx.packageManager).installPackage(PackageInfo().apply { packageName = pkg; applicationInfo = info })
        shadowOf(ctx.packageManager).setPackagesForUid(uid, pkg)
    }

    @Test fun readsTheWakeLocksThatAndroidHonours() {
        val dump = "  PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-1h2m3s LONG (uid=1041 ws=WorkSource{10234})|" +
            "  PARTIAL_WAKE_LOCK              'sync:lock' DISABLED ACQ=-3s (uid=10300 pid=77)|" +
            "  PARTIAL_WAKE_LOCK              'WorkManager: x' ACQ=-3s (uid=10301 pid=78)|" +
            "  PARTIAL_WAKE_LOCK              '*sync*/com.example/com.mail/someone@example.com' ACQ=-1s (uid=1000 ws=WorkSource{10302 com.example})|"
        assertEquals(
            listOf(HeldLock("AudioMix", 10234), HeldLock("WorkManager", 10301), HeldLock("*sync*", 10302)),
            HeldLock.parse(dump),
        )
        assertEquals(emptyList<HeldLock>(), HeldLock.parse(null))
    }

    @Test fun oneSoundLockCanBeForSeveralApps() {
        val locks = HeldLock.parse(
            "  PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-3s (uid=1041 ws=WorkSource{10234, 10235})|" +
                "  PARTIAL_WAKE_LOCK              'MmapPlayback' ACQ=-3s (uid=1041 ws=WorkSource{10236})|",
        )
        assertEquals(listOf(10234, 10235, 10236), locks.map { it.uid })
        assertTrue(locks.all { it.sound })
    }

    @Test fun aLockWithOnlyAWorkChainCountsForItsOwner() {
        val dump = "  PARTIAL_WAKE_LOCK              'fetch' ACQ=-3s (uid=10301 pid=78 ws=WorkSource{ chains=WorkChain{(10234, null)}})|"
        assertEquals(listOf(HeldLock("fetch", 10301)), HeldLock.parse(dump))
    }

    @Test fun aReportNeverNamesAnAppThePlayerInstalled() {
        install("com.example.chat", 10201)
        install("com.vendor.push", 10202, ApplicationInfo.FLAG_SYSTEM)

        val chat = KeptAwakeBy.lock(ctx, HeldLock("AudioMix", 10201), paused = true)
        assertEquals("Label of com.example.chat", chat.shown)
        assertEquals("an app the player installed (sound, paused)", chat.reported)
        assertEquals("com.vendor.push (wake lock)", KeptAwakeBy.lock(ctx, HeldLock("*job*", 10202), paused = false).reported)
        assertEquals("Android (AudioMix)", KeptAwakeBy.lock(ctx, HeldLock("AudioMix", 1041), paused = false).reported)
    }

    @Test fun aPausedAppWithAWakeLockRunsUntilItIsPausedAgain() {
        val frozen = mutableSetOf<Int>()
        val root = RootExec { cmd ->
            val uid = Regex("""uid_(\d+)""").find(cmd)?.groupValues?.get(1)?.toInt()
            if (uid != null && "echo 1 >" in cmd) frozen += uid
            if (uid != null && "echo 0 >" in cmd) frozen -= uid
            Result.success("")
        }
        val record = CycleRecord(MemoryStore())
        record.put(Item.GAME, Change("com.example.game:10300", "frozen"))
        record.put(Item.PAUSED_APPS, Change("com.example.chat:10201,com.example.sync:10203", "frozen"))
        frozen += listOf(10300, 10201, 10203)
        val runner = SleepCycleRunner(ctx, record, DeviceControls(ctx, root), ProcessFreezer(ctx, root))

        val resumed = runner.resumeHolders(setOf(10203, 1041))
        assertEquals(listOf("com.example.sync:10203"), resumed)
        assertEquals(setOf(10300, 10201), frozen)
        assertTrue("still in the ledger, so waking resumes it whatever happens", "10203" in record.changes.getValue(Item.PAUSED_APPS).before)

        runner.pauseAgain(resumed)
        assertEquals(setOf(10300, 10201, 10203), frozen)
    }

    @Test fun deepDozeIsForcedAgainOnlyWhenItEnded() {
        var state = "IDLE"
        val cmds = mutableListOf<String>()
        val root = RootExec { cmd ->
            cmds += cmd
            Result.success(if (cmd == "dumpsys deviceidle get deep") state else "Now forced in to deep idle mode")
        }
        val record = CycleRecord(MemoryStore())
        val runner = SleepCycleRunner(ctx, record, DeviceControls(ctx, root), ProcessFreezer(ctx, root))
        assertFalse("the player doesn't want Deep Doze", runner.keepDeepDoze())
        record.put(Item.DEEP_DOZE, Change(Change.OFF, Change.ON))
        assertFalse(runner.keepDeepDoze())
        assertFalse(cmds.any { "force-idle" in it })
        state = "INACTIVE"
        assertTrue(runner.keepDeepDoze())
    }

    @Test fun theIdleCompileIsLeftAloneWhenItsPropertiesAreMissing() {
        val cmds = mutableListOf<String>()
        fun controls(answer: String) = DeviceControls(ctx, RootExec { cmds += it; Result.success(answer) })
        assertEquals(null, controls("|2").readIdleCompile())
        assertEquals(null, controls("speed-profile|").readIdleCompile())
        val before = controls("speed-profile|2").readIdleCompile()!!
        cmds.clear()
        controls("").restoreIdleCompile(before)
        assertEquals(listOf("setprop pm.dexopt.bg-dexopt 'speed-profile'; setprop dalvik.vm.dexopt.thermal-cutoff '2'"), cmds)
    }

    @Test fun rootCommandsFitTheRootService() {
        val cmds = mutableListOf<String>()
        val controls = DeviceControls(ctx, RootExec { cmds += it; Result.success("") })
        controls.heldLocks()
        controls.activeKernelSources()
        controls.suspendStats()
        controls.isFrostyInstalled()
        controls.readIdleCompile()
        controls.holdIdleCompile()
        assertTrue(cmds.all { it.length < 256 && '\n' !in it })
        assertTrue(cmds.any { "\${f%/*}/name" in it && "tr '\\n' '|'" in it })
    }

    @Test fun whatKeptItAwakeIsStoredWithTheSleep() {
        val sleep = SleepSession(1L, 2L, 41, 34, 1L, false, 0, keptAwakeBy = listOf("Android (AudioMix)", "a (b, c)"))
        assertEquals(listOf(sleep), PrefsSessionStore.parseHistory(PrefsSessionStore.encodeHistory(listOf(sleep))))
        val old = """[{"startedAt":1,"endedAt":2,"durationMs":1}]"""
        assertEquals(emptyList<String>(), PrefsSessionStore.parseHistory(old).single().keptAwakeBy)
    }
}
