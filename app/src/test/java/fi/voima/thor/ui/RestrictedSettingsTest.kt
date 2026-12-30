package fi.voima.thor.ui

import android.app.Activity
import android.provider.Settings
import fi.voima.thor.R
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.core.str
import fi.voima.thor.ui.assistant.openMediaAccess
import fi.voima.thor.waitUntil
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Android 13 greys out notification access for an app from a downloaded APK; a tap on it here has to be enough. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RestrictedSettingsTest {
    private val before = RootClient.shared.transport
    private val controller: ActivityController<Activity> = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity: Activity = controller.get()
    private val sent = CopyOnWriteArrayList<String>()
    private val lift = "appops set ${activity.packageName} ACCESS_RESTRICTED_SETTINGS allow && echo ok"
    private val pages = setOf(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    @After fun tearDown() {
        RootClient.shared.transport = before
        ShadowToast.reset()
    }

    private fun root(answer: (String) -> ByteArray?) {
        RootClient.shared.transport = RootTransport { command -> sent += command; answer(command) }
    }

    /** The page's action, and whether the block was lifted before it opened. */
    private fun opened(): Pair<String?, Boolean> {
        var action: String? = null
        var lifted = false
        waitUntil("the page to open", between = { shadowOf(activity.mainLooper).idle() }) {
            shadowOf(activity).nextStartedActivity?.let { action = it.action; lifted = lift in sent }
            action != null
        }
        shadowOf(activity.mainLooper).idle()
        return action to lifted
    }

    @Test fun aTapLiftsTheBlockBeforeThePageOpens() {
        root { "ok\n".toByteArray() }
        openMediaAccess(activity)
        val (action, lifted) = opened()
        assertEquals(true, action in pages)
        assertEquals(true, lifted)
        assertEquals("nothing to explain", null, ShadowToast.getTextOfLatestToast())
    }

    @Test fun withoutRootThePageStillOpensAndALineSaysWhereTheBlockIs() {
        root { error("no root yet") }
        openMediaAccess(activity)
        assertEquals(true, opened().first in pages)
        waitUntil("the line", between = { shadowOf(activity.mainLooper).idle() }) { ShadowToast.getTextOfLatestToast() != null }
        assertEquals(str(R.string.greyed_out_allow_restricted_settings), ShadowToast.getTextOfLatestToast())
    }

    /** Root that answers but whose appops refused prints no "ok". */
    @Test fun aRefusedLiftCountsAsNoLift() {
        root { null }
        assertEquals(false, Privileges.liftRestrictedSettings(activity))
    }

    @Test fun android13LeavesTheOtherPagesAloneSoTheyOpenAtOnce() {
        root { "ok\n".toByteArray() }
        activity.openAccessPage(OTHER_ACCESS_GUARDED) { activity.startActivity(Privileges.manualIntent(activity, Grant.USAGE)) }
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS, shadowOf(activity).nextStartedActivity?.action)
        assertEquals(emptyList<String>(), sent.filter { it == lift })
    }

    @Test fun nothingIsLiftedWithoutATap() {
        root { "ok\n".toByteArray() }
        Privileges.grantAll(activity)
        assertNull(sent.find { "ACCESS_RESTRICTED_SETTINGS" in it })
    }
}
