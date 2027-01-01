package fi.voima.thor.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.timeToGoWrong
import fi.voima.thor.ui.assistant.AssistantTab
import fi.voima.thor.ui.power.PowerTab
import fi.voima.thor.ui.screens.SystemPage
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Root answers one call at a time and can take up to [RootClient.TIMEOUT_MS], so a page that waits for it on the main
 * thread stands still behind whatever root is doing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class RootOffMainTest {
    private val composeRule = createComposeRule()
    @get:Rule val chain: RuleChain = RuleChain
        .outerRule(object : TestWatcher() {
            override fun finished(description: Description) {
                shadowOf(Looper.getMainLooper()).idle()
            }
        })
        .around(composeRule)
    private val rule get() = composeRule
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    /** Without it the Lights page only says that lights are not supported. */
    @org.junit.Before fun lights() { fi.voima.thor.lights.LightsUiFakes.install(ctx) }

    @org.junit.After fun noLights() = fi.voima.thor.lights.LightsUiFakes.uninstall()
    private val before = RootClient.shared.transport
    private val asked = CopyOnWriteArrayList<String>()
    private val waits = CopyOnWriteArrayList<String>()

    @After fun restore() {
        RootClient.shared.transport = before
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun watchRoot() {
        val main = Looper.getMainLooper().thread
        RootClient.shared.transport = RootTransport { command ->
            asked += command
            val stack = main.stackTrace
            val at = stack.indexOfFirst { it.className == RootClient::class.java.name && it.methodName.startsWith("exec") }
            if (at >= 0) {
                val caller = stack.drop(at).firstOrNull { ".core.root." !in it.className && "fi.voima" in it.className }
                waits += "$command <- ${caller?.className?.substringAfterLast('.')}.${caller?.methodName}"
            }
            // No worker or daemon ever answers here, so don't let anyone wait for one to come up.
            if (command.startsWith("sh ")) throw fi.voima.thor.core.root.RootException("no scripts in this test")
            if (command == "id -u") "0\n".toByteArray() else null
        }
    }

    private fun flipSwitches(o: org.json.JSONObject): org.json.JSONObject = o.apply {
        for (key in keys().asSequence().toList()) when (val v = get(key)) {
            is Boolean -> put(key, !v)
            is org.json.JSONObject -> flipSwitches(v)
        }
    }

    @Test fun noPageWaitsForRootOnTheMainThread() {
        watchRoot()
        rule.mainClock.autoAdvance = false
        lateinit var nav: AppNav
        rule.setContent {
            VoimaTheme {
                nav = rememberAppNav(Dest.HOME)
                AppShell(VoimaCore.get(ctx), nav = nav, rerunSetup = {})
            }
        }
        val routes = Dest.entries.map { AppRoute(it) } +
            PowerTab.entries.map { AppRoute(Dest.POWER, it.name) } +
            AssistantTab.entries.map { AppRoute(Dest.BOTTOM_SCREEN, it.name) } +
            SystemPage.entries.map { AppRoute(Dest.SYSTEM, it.name) } + AppRoute(Dest.LIGHTS, "presets")
        val found = routes.associate { route ->
            waits.clear()
            rule.runOnUiThread { nav.go(route) }
            rule.mainClock.advanceTimeBy(600)
            rule.waitForIdle()
            "${route.dest} ${route.child.orEmpty()}" to waits.toList()
        }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, List<String>>(), found)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RootOffMainServiceTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val before = RootClient.shared.transport
    private val hostDelegateBefore = fi.voima.thor.panel.host.HostTilesContract.delegate
    private val replayDelegateBefore = fi.voima.thor.panel.host.ReplayPanelContract.delegate
    private val asked = CopyOnWriteArrayList<String>()
    private val waits = CopyOnWriteArrayList<String>()

    @After fun restore() {
        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(ctx)
        runtime.onOverlayVisibilityChanged(false)
        val flushed = java.util.concurrent.CountDownLatch(1)
        runtime.prefs.writeAsync { flushed.countDown() }
        flushed.await(10, java.util.concurrent.TimeUnit.SECONDS)
        runtime.bridge.shutdown()
        fi.voima.thor.power.facade.VoimaPower.reset(ctx)
        fi.voima.thor.sleep.VoimaSleep.reset(ctx)
        fi.voima.thor.lights.VoimaLights.reset(ctx)
        fi.voima.thor.panel.host.HostTilesContract.delegate = hostDelegateBefore
        fi.voima.thor.panel.host.ReplayPanelContract.delegate = replayDelegateBefore
        RootClient.shared.transport = before
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun watchRoot() {
        val main = Looper.getMainLooper().thread
        RootClient.shared.transport = RootTransport { command ->
            asked += command
            val stack = main.stackTrace
            val at = stack.indexOfFirst { it.className == RootClient::class.java.name && it.methodName.startsWith("exec") }
            if (at >= 0) {
                val caller = stack.drop(at).firstOrNull { ".core.root." !in it.className && "fi.voima" in it.className }
                waits += "$command <- ${caller?.className?.substringAfterLast('.')}.${caller?.methodName}"
            }
            if (command.startsWith("sh ")) throw fi.voima.thor.core.root.RootException("no scripts in this test")
            if (command == "id -u") "0\n".toByteArray() else null
        }
    }

    private fun flipSwitches(o: org.json.JSONObject): org.json.JSONObject = o.apply {
        for (key in keys().asSequence().toList()) when (val v = get(key)) {
            is Boolean -> put(key, !v)
            is org.json.JSONObject -> flipSwitches(v)
        }
    }

    /** Every tap on the panel is answered at once; what it changes is written on the panel's own queue. */
    @Test fun noPanelControlWaitsForRootOnTheMainThread() {
        fi.voima.thor.dual.HostPanelTiles.install(ctx)
        fi.voima.thor.dual.ReplayPanel.install(ctx)
        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(ctx)
        val steps = panelControls(runtime)
        val main = org.robolectric.Shadows.shadowOf(Looper.getMainLooper())
        main.idle()
        watchRoot()
        val found = steps.mapValues { (_, act) ->
            waits.clear()
            act()
            val written = java.util.concurrent.CountDownLatch(1)
            runtime.prefs.writeAsync { written.countDown() }
            assertTrue(written.await(20, java.util.concurrent.TimeUnit.SECONDS))
            main.idleFor(java.time.Duration.ofMillis(400))
            waits.toList()
        }.filterValues { it.isNotEmpty() }
        assertTrue("the controls reached root only ${asked.size} times: $asked", asked.size >= 20)
        assertEquals(emptyMap<String, List<String>>(), found)
    }

    /** Root is slowest right after the Thor starts, which is when most of this runs. */
    @Test fun startingAndLoadingAConfigDoNotWaitForRootOnTheMainThread() {
        watchRoot()
        val main = org.robolectric.Shadows.shadowOf(Looper.getMainLooper())
        val service = org.robolectric.Robolectric.buildService(fi.voima.thor.panel.service.ThorPanelService::class.java)
        val steps = mapOf<String, () -> Unit>(
            "lights" to { fi.voima.thor.lights.VoimaLights.start(ctx) },
            "power" to { fi.voima.thor.power.facade.VoimaPower.start(ctx) },
            "sleep" to { fi.voima.thor.sleep.VoimaSleep.start(ctx) },
            "assistant" to { fi.voima.thor.dual.Assistant.start(ctx) },
            "panel service" to { service.create() },
            "panel start" to { service.startCommand(0, 1) },
            // System > Load config applies the backup from its button.
            "load config" to {
                val backup = fi.voima.thor.core.settings.AppConfigBackup
                assertEquals(fi.voima.thor.core.settings.ConfigImportResult.Success, backup.importJson(ctx, backup.exportJson(ctx)))
            },
            // One that differs in every switch, so that each part has something to apply.
            "load another config" to {
                val backup = fi.voima.thor.core.settings.AppConfigBackup
                val power = fi.voima.thor.power.facade.VoimaPower.of(ctx)
                val managed = power.store.value.manage
                val other = flipSwitches(org.json.JSONObject(backup.exportJson(ctx)))
                other.getJSONObject("power").put("chargeLimit", 80)
                assertEquals(fi.voima.thor.core.settings.ConfigImportResult.Success, backup.importJson(ctx, other.toString()))
                assertEquals(!managed, power.store.value.manage)
            },
        )
        val found = try {
            steps.mapValues { (_, act) ->
                waits.clear()
                act()
                timeToGoWrong(40) // Any thread of any part may ask root.
                main.idleFor(java.time.Duration.ofMillis(500))
                waits.toList()
            }.filterValues { it.isNotEmpty() }
        } finally {
            service.destroy()
            main.idle()
        }
        assertTrue("root was not asked: $asked", asked.size >= 5)
        assertEquals(emptyMap<String, List<String>>(), found)
    }
}

/** Everything a finger can do on the panel, by name. */
internal fun panelControls(runtime: fi.voima.thor.panel.service.PanelRuntime): Map<String, () -> Unit> {
    val c = runtime.callbacks
    return buildMap<String, () -> Unit> {
        for (tile in fi.voima.thor.panel.model.PanelTile.entries) {
            put("tap ${tile.key}") { c.onQuickTileClick(tile) }
            put("hold ${tile.key}") { c.onQuickTileLongClick(tile) }
        }
        put("clean memory") { c.onConfirmCleanMemory() }
        put("disable controller") { c.onConfirmDisableController() }
        for (mode in 0..2) put("display mode $mode") { c.onSelectDisplayMode(mode) }
        put("swap") { c.onSwapScreensClick() }
        put("recents") { c.onTasksClick() }
        for (temporary in listOf(true, false)) {
            put("dual brightness $temporary") { c.onDualBrightnessChange(40, temporary) }
            put("top brightness $temporary") { c.onTopBrightnessChange(41, temporary) }
            put("bottom brightness $temporary") { c.onBottomBrightnessChange(42, temporary) }
            put("dual volume $temporary") { c.onDualVolumeChange(40, temporary) }
            put("top volume $temporary") { c.onTopVolumeChange(41, temporary) }
            put("bottom volume $temporary") { c.onBottomVolumeChange(42, temporary) }
            put("sticks $temporary") { c.onStickLightsSliderChange(43, temporary) }
            put("lights $temporary") { c.onLightsSetBrightness(44, temporary) }
            put("fan speed $temporary") { c.onCustomFanSpeedChange(45, temporary) }
        }
        put("refresh rate") { c.onToggleRefreshRate() }
        put("performance") { c.onSelectPerformanceMode(1) }
        put("fan") { c.onSelectFanMode(4) }
        put("focus") { c.onSelectFocusMode(1) }
        put("trigger") { c.onSelectTriggerMode(fi.voima.thor.panel.controls.TriggerMode.entries.last()) }
        put("controller") { c.onSelectControllerStyle(fi.voima.thor.panel.controls.ControllerStyle.entries.last()) }
        put("theme") { c.onSelectTheme(fi.voima.thor.panel.theme.PanelThemeId.STOCK_DARK) }
        put("fps target") { c.onSelectFpsTarget(1) }
        put("screenshot") { c.onCaptureScreenshot(0, false) }
        put("sticks on") { c.onLightsSetSticks(fi.voima.thor.lights.Sticks.BOTH) }
        put("close bottom") { c.onConfirmCloseBottomScreen(false) }
        put("panel shown") { runtime.onOverlayVisibilityChanged(true) }
        put("panel prepared") { runtime.prepareForOverlayOpen() }
        put("panel hidden") { runtime.onOverlayVisibilityChanged(false) }
    }
}
