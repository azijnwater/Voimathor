package fi.voima.thor.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class StandaloneWatchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun send(action: String, pkg: String) {
        context.sendBroadcast(Intent(action, Uri.parse("package:$pkg")))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun installsRemovalsAndEnableChangesOfTheStandaloneAppsRecheck() {
        var checks = 0
        StandaloneWatch.register(context, setOf("com.example.power", "com.example.sleep")) { checks++ }

        send(Intent.ACTION_PACKAGE_ADDED, "com.example.power")
        send(Intent.ACTION_PACKAGE_CHANGED, "com.example.sleep")
        send(Intent.ACTION_PACKAGE_REMOVED, "com.example.power")
        assertEquals(3, checks)

        send(Intent.ACTION_PACKAGE_ADDED, "com.example.game")
        assertEquals("other apps are ignored", 3, checks)
    }

    @Test fun oneShotRetryRetriesAfterFailureAndStopsAfterFirstSuccess() {
        val retry = OneShotRetry()
        var attempts = 0
        var succeed = false
        val queued = mutableListOf<() -> Unit>()

        // First attempt fails (e.g. PServer not ready at early boot): overlapping call is ignored, retry later runs.
        retry.run(launch = { queued += it }, action = { attempts++; succeed })
        retry.run(launch = { queued += it }, action = { attempts++; succeed })
        assertEquals("overlapping launch must be dropped while in flight", 1, queued.size)
        queued.removeAt(0).invoke()
        assertEquals(1, attempts)
        assertEquals(false, retry.done)

        // Second attempt succeeds: subsequent calls become no-ops.
        succeed = true
        retry.run(launch = { it() }, action = { attempts++; succeed })
        assertEquals(2, attempts)
        assertEquals(true, retry.done)

        retry.run(launch = { it() }, action = { attempts++; succeed })
        assertEquals("must not run again after succeeding", 2, attempts)
    }
}
