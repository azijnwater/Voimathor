package fi.voima.thor.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.assistant.AssistantTab
import fi.voima.thor.ui.power.PowerTab
import fi.voima.thor.ui.screens.SystemPage
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Pages come and go in one process that runs for days, so a page that closed must take its listeners and jobs along. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class PagesLeaveNothingTest {
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** Without it the Lights page only says that lights are not supported. */
    @org.junit.Before fun lights() { fi.voima.thor.lights.LightsUiFakes.install(app) }

    @org.junit.After fun noLights() = fi.voima.thor.lights.LightsUiFakes.uninstall()

    private fun jobs(owner: Any): Map<String, Int> = owner.javaClass.declaredFields
        .filter { CoroutineScope::class.java.isAssignableFrom(it.type) }
        .associate { f ->
            f.isAccessible = true
            val job = (f.get(owner) as CoroutineScope).coroutineContext[Job]
            "${owner.javaClass.simpleName}.${f.name}" to (job?.children?.count { it.isActive } ?: 0)
        }

    /** The jobs and receivers a page could have left behind. Settings observers are not counted: Robolectric can't list them. */
    private fun held(): Map<String, Int> {
        val owners = listOf(
            PanelRuntime.get(app), fi.voima.thor.update.Updater.get(app), fi.voima.thor.replay.Replay.get(app),
            fi.voima.thor.dual.ControllerShortcuts.get(app),
            fi.voima.thor.power.facade.VoimaPower::class.java.getDeclaredMethod("host", android.content.Context::class.java)
                .apply { isAccessible = true }.invoke(fi.voima.thor.power.facade.VoimaPower, app)!!,
        )
        return owners.flatMap { jobs(it).entries }.associate { it.key to it.value } +
            ("receivers" to shadowOf(app).registeredReceivers.size)
    }

    @Test fun visitingEveryPageAgainAddsNothing() {
        rule.mainClock.autoAdvance = false
        lateinit var nav: AppNav
        rule.setContent {
            VoimaTheme {
                nav = rememberAppNav(Dest.HOME)
                AppShell(VoimaCore.get(app), nav = nav, rerunSetup = {})
            }
        }
        val routes = Dest.entries.map { AppRoute(it) } +
            PowerTab.entries.map { AppRoute(Dest.POWER, it.name) } +
            AssistantTab.entries.map { AppRoute(Dest.BOTTOM_SCREEN, it.name) } +
            SystemPage.entries.map { AppRoute(Dest.SYSTEM, it.name) } + AppRoute(Dest.LIGHTS, "presets")
        fun visit(route: AppRoute) {
            rule.runOnUiThread { nav.select(Dest.HOME); nav.go(route); Snapshot.sendApplyNotifications() }
            repeat(6) { rule.mainClock.advanceTimeByFrame() }
            rule.waitForIdle()
        }
        fun settle() {
            val flushed = CountDownLatch(1)
            PanelRuntime.get(app).prefs.writeAsync { flushed.countDown() }
            flushed.await(10, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun tour() {
            routes.forEach(::visit)
            visit(AppRoute(Dest.HOME))
            settle()
        }
        // The first visit starts what the app starts once. Wait for any left-page collector to settle.
        tour()
        var before = held()
        waitUntil("baseline jobs to settle", seconds = 5, pollMs = 20, between = ::settle) {
            val now = held()
            val steady = now == before
            before = now
            steady
        }
        repeat(2) { tour() }
        waitUntil("left pages to release jobs and receivers", seconds = 5, pollMs = 20, between = ::settle) {
            held() == before
        }
        assertEquals(before, held())
    }
}
