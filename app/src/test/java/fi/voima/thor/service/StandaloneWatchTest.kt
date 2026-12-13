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
}
