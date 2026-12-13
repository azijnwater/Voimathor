package fi.voima.thor.panel.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DirectBootOnboardingTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(DirectBootOnboarding.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun defaultsToFalseBeforeOnboardingCompletes() {
        assertFalse(DirectBootOnboarding.isDone(context))
    }

    @Test
    fun setDonePersistsTrueAndFalseInDeviceProtectedStorage() {
        assertTrue(DirectBootOnboarding.setDone(context, true))
        assertTrue(DirectBootOnboarding.isDone(context))

        val dePrefs = context.createDeviceProtectedStorageContext()
            .getSharedPreferences(DirectBootOnboarding.PREFS_NAME, Context.MODE_PRIVATE)
        assertTrue(dePrefs.getBoolean(DirectBootOnboarding.KEY_ONBOARDING_DONE, false))

        assertTrue(DirectBootOnboarding.setDone(context, false))
        assertFalse(DirectBootOnboarding.isDone(context))
    }
}
