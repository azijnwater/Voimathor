package fi.voima.thor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.settings.VoimaSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences(VoimaSettings.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        VoimaSettings.resetForTest()
    }

    @Test fun settingsRoundTripThroughStore() {
        val s = VoimaSettings.get(ctx)
        s.update { it.copy(onboardingDone = true) }
        VoimaSettings.resetForTest()
        val reloaded = VoimaSettings.get(ctx).value
        assertEquals(s.value, reloaded)
    }

    @Test fun nothingIsManagedBeforeOnboarding() {
        val v = VoimaSettings.get(ctx).value
        assertFalse(v.onboardingDone)
    }
}
