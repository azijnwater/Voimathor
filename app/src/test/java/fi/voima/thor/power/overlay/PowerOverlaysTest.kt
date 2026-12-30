package fi.voima.thor.power.overlay

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.OverlayPosition
import fi.voima.thor.power.store.PowerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeWindow(val display: Int = 0) : WindowHost {
    var adds = 0
    var spec: WindowSpec? = null
    var shown = false
    var removed = false

    override fun add(spec: WindowSpec) { adds++; this.spec = spec }
    override fun update(spec: WindowSpec) { this.spec = spec }
    override fun show() { shown = true }
    override fun hide() { shown = false }
    override fun remove() { removed = true }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PowerOverlaysTest {
    private val windows = mutableMapOf<String, FakeWindow>()
    private val created = mutableListOf<FakeWindow>()
    private val writes = mutableListOf<PowerWrite>()
    private val state = MutableStateFlow(powerState())
    private val sample = MutableStateFlow(PowerSample())
    private val banners = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private val notices = mutableListOf<String>()
    private val display = MutableStateFlow(0)

    private fun TestScope.overlays(): PowerOverlays {
        val o = PowerOverlays(
            state, sample, banners,
            writes = { writes += it },
            windows = { on, _: @Composable () -> Unit -> FakeWindow(on).also { created += it } },
            notice = { notices += it },
            screen = { IntSize(1920, 1080) },
            insetPx = 55,
            gameName = { "Hades" },
            display = display,
            clock = { testScheduler.currentTime },
        )
        o.start(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        return o
    }

    private fun window(title: String) = created.single { it.spec?.title == title }
    private fun overlayWindow() = window("Voimathor overlay")
    private fun menuWindow() = window("Voimathor quick menu")

    private fun set(s: PowerSettings, game: String? = GAME, grant: Boolean = true) {
        state.value = powerState(s, game, overlayGrant = grant)
    }

    @Test fun overlayShowsAndHidesWithoutRecreatingTheWindow() = runTest {
        set(PowerSettings(overlay = true), game = null)
        val o = overlays()
        assertTrue(created.isEmpty())

        set(PowerSettings(overlay = true))
        val w = overlayWindow()
        assertTrue(w.shown)
        val spec = w.spec!!
        assertEquals(55 to 55, spec.x to spec.y)
        assertFalse(spec.touchable)
        assertFalse(spec.focusable)
        assertTrue(spec.noLimits)

        set(PowerSettings(overlay = true), game = null)
        assertFalse(w.shown)
        set(PowerSettings(overlay = true))
        assertTrue(w.shown)
        set(PowerSettings(overlay = false))
        assertFalse(w.shown)
        set(PowerSettings(overlay = true), grant = false)
        assertFalse(w.shown)
        set(PowerSettings(overlay = true))
        assertTrue(w.shown)

        assertEquals(1, created.size)
        assertEquals(1, w.adds)
        o.stop()
        assertTrue(w.removed)
    }

    @Test fun overlayCellsFollowTheSample() = runTest {
        set(PowerSettings(overlay = true))
        val o = overlays()
        sample.value = PowerSample(fps = 59.6, cpuC = 80)
        val cells = o.cells.value.associateBy { it.label }
        assertEquals("60", cells.getValue("FPS").value)
        assertEquals("80°C", cells.getValue("CPU temp").value)
        assertEquals(Tone.WARN, cells.getValue("CPU temp").tone)
    }

    @Test fun theMenuOpensOnlyWithAGameInFrontAndTheMenuOn() = runTest {
        set(PowerSettings(quickMenu = false))
        val o = overlays()
        assertFalse(o.toggleMenu())
        set(PowerSettings(quickMenu = true), game = null)
        assertFalse(o.toggleMenu())
        assertTrue(created.isEmpty())

        set(PowerSettings(quickMenu = true))
        assertTrue(o.toggleMenu())
        assertTrue(o.menuOpen.value)
        val w = menuWindow()
        assertTrue(w.shown)
        assertTrue(w.spec!!.focusable && w.spec!!.touchable && w.spec!!.dimBehind)

        assertTrue(o.toggleMenu())
        assertFalse(w.shown)
        assertTrue(o.toggleMenu())
        assertTrue(w.shown)
        o.closeMenu()
        assertFalse(w.shown)
        assertEquals(1, created.size)
        assertEquals(1, w.adds)
    }

    @Test fun theMenuClosesWhenTheGameLeaves() = runTest {
        set(PowerSettings(quickMenu = true))
        val o = overlays()
        o.toggleMenu()
        assertTrue(o.menuOpen.value)
        set(PowerSettings(quickMenu = true), game = null)
        assertFalse(o.menuOpen.value)
        assertFalse(menuWindow().shown)
    }

    @Test fun pickAppliesTheChoicesWrites() = runTest {
        set(PowerSettings(quickMenu = true))
        val o = overlays()
        val fan = QuickMenu.rows(state.value.settings, GAME, 120).single { it.id == QuickRowId.FAN }
        o.pick(fan, 2)
        assertEquals(fan.choices[2].writes, writes)
    }

    @Test fun previewShowsATouchableOverlayWithoutAGame() = runTest {
        set(PowerSettings(overlay = false), game = null)
        val o = overlays()
        o.setPreview(true)
        val w = overlayWindow()
        assertTrue(w.shown)
        assertTrue(w.spec!!.touchable)
        assertFalse(w.spec!!.focusable)

        o.setPreview(false)
        assertFalse(w.shown)
        assertEquals(1, w.adds)
    }

    @Test fun previewTurnsTouchOffWhenTheOverlayStaysUp() = runTest {
        set(PowerSettings(overlay = true))
        val o = overlays()
        o.setPreview(true)
        assertTrue(overlayWindow().spec!!.touchable)
        o.setPreview(false)
        assertTrue(overlayWindow().shown)
        assertFalse(overlayWindow().spec!!.touchable)
    }

    @Test fun dragMovesTheWindowAndSavesAPositionKeptOnScreen() = runTest {
        set(PowerSettings(), game = null)
        val o = overlays()
        o.setPreview(true)
        o.measured(IntSize(400, 60))
        val w = overlayWindow()

        o.drag(Offset(100f, 40f))
        assertEquals(155 to 95, w.spec!!.x to w.spec!!.y)
        assertTrue(writes.isEmpty())

        o.drag(Offset(5_000f, -300f))
        assertEquals(1520 to 0, w.spec!!.x to w.spec!!.y)
        o.dragEnd()
        assertEquals(listOf<PowerWrite>(PowerWrite.Position(OverlayPosition(1520, 0))), writes)

        sample.value = PowerSample(fps = 30.0)
        assertEquals("stays where it was dropped before the store catches up", 1520 to 0, w.spec!!.x to w.spec!!.y)
        set(PowerSettings(overlayPosition = OverlayPosition(1520, 0)), game = null)
        assertEquals(1520 to 0, w.spec!!.x to w.spec!!.y)
    }

    /** B or Home closes the preview under a finger that is still down; its gesture never reports an end. */
    @Test fun aPreviewClosedMidDragDropsTheOverlayThere() = runTest {
        set(PowerSettings(overlay = true))
        val o = overlays()
        o.setPreview(true)
        o.measured(IntSize(400, 60))
        o.drag(Offset(100f, 40f))
        o.setPreview(false)
        assertEquals(listOf<PowerWrite>(PowerWrite.Position(OverlayPosition(155, 95))), writes)

        set(PowerSettings(overlay = true, overlayPosition = OverlayPosition(155, 95)))
        set(PowerSettings(overlay = true, overlayPosition = null))
        assertEquals("Reset moves it back", 55 to 55, overlayWindow().spec!!.x to overlayWindow().spec!!.y)
    }

    @Test fun resetMovesAnOverlayThatWasDroppedWhereItAlreadyWas() = runTest {
        val corner = PowerSettings(overlay = true, overlayPosition = OverlayPosition(0, 0))
        set(corner)
        val o = overlays()
        o.setPreview(true)
        o.measured(IntSize(400, 60))
        o.drag(Offset(-50f, -50f))
        o.dragEnd()
        o.setPreview(false)
        assertEquals(0 to 0, overlayWindow().spec!!.x to overlayWindow().spec!!.y)

        set(corner.copy(overlayPosition = null))
        assertEquals(55 to 55, overlayWindow().spec!!.x to overlayWindow().spec!!.y)
    }

    @Test fun hidingOverlayMidDragWithoutSetPreviewClearsDragState() = runTest {
        set(PowerSettings(overlay = true))
        val o = overlays()
        o.setPreview(true)
        o.measured(IntSize(400, 60))
        o.drag(Offset(100f, 40f))

        // Overlay hides directly (e.g. overlay grant revoked) without setPreview(false) being called.
        set(PowerSettings(overlay = true), grant = false)
        assertEquals(listOf<PowerWrite>(PowerWrite.Position(OverlayPosition(155, 95))), writes)

        // When overlay returns, Reset must move it back (dragged was cleared, not stuck non-null).
        set(PowerSettings(overlay = true, overlayPosition = OverlayPosition(155, 95)), grant = true)
        set(PowerSettings(overlay = true, overlayPosition = null), grant = true)
        assertEquals("Reset must still work after mid-drag hide", 55 to 55, overlayWindow().spec!!.x to overlayWindow().spec!!.y)
    }

    @Test fun aSavedPositionIsKeptOnScreen() = runTest {
        set(PowerSettings(overlay = true, overlayPosition = OverlayPosition(1900, 1070)))
        val o = overlays()
        o.measured(IntSize(400, 60))
        sample.value = PowerSample(fps = 30.0)
        assertEquals(1520 to 1020, overlayWindow().spec!!.x to overlayWindow().spec!!.y)
    }

    @Test fun bannerTextsGoToTheSharedNoticeBanner() = runTest {
        overlays()
        banners.tryEmit("Hades · Auto 60 fps")
        banners.tryEmit("Back to Auto 120 fps")
        assertEquals(listOf("Hades · Auto 60 fps", "Back to Auto 120 fps"), notices)
        assertTrue("no window of its own", created.isEmpty())
    }

    @Test fun noBannerWithoutTheOverlayGrant() = runTest {
        set(PowerSettings(), grant = false)
        overlays()
        banners.tryEmit("Hades · Max")
        assertTrue(notices.isEmpty())
        assertTrue(created.isEmpty())
    }

    @Test fun steadySampleTicksDoNotQueryTopScreenOrRelayout() = runTest {
        var screenQueries = 0
        set(PowerSettings(overlay = true))
        val o = PowerOverlays(
            state, sample, banners,
            writes = { writes += it },
            windows = { _, _: @Composable () -> Unit -> FakeWindow().also { created += it } },
            notice = { notices += it },
            screen = { screenQueries++; IntSize(1920, 1080) },
            insetPx = 55,
            gameName = { "Hades" },
            clock = { testScheduler.currentTime },
        )
        o.start(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        o.measured(IntSize(400, 60))
        val queriesAfterShow = screenQueries

        for (i in 1..20) {
            sample.value = PowerSample(fps = 50.0 + (i % 10), cpuC = 60 + (i % 5))
        }
        assertEquals("steady 1 Hz sample updates must not recreate WindowContext via screen()", queriesAfterShow, screenQueries)

        // Changing saved position still updates the window spec immediately.
        set(PowerSettings(overlay = true, overlayPosition = OverlayPosition(1900, 1070)))
        assertEquals(1520 to 1020, overlayWindow().spec!!.x to overlayWindow().spec!!.y)
        assertTrue(screenQueries > queriesAfterShow)
    }

    @Test fun theOverlayAndTheMenuFollowTheGameToTheMonitorAndBack() = runTest {
        set(PowerSettings(overlay = true, quickMenu = true))
        val o = overlays()
        display.value = 7
        val moved = created.last()
        assertTrue(created.first().removed)
        assertEquals(7, moved.display)
        assertTrue(moved.shown)

        o.toggleMenu()
        assertEquals(7, menuWindow().display)

        display.value = 0
        assertTrue(moved.removed)
        assertTrue(menuWindow().removed)
        assertFalse(o.menuOpen.value)
        assertEquals(0, created.last().display)
        assertTrue(created.last().shown)
    }

    @Test fun placingTheOverlayStaysOnTheThor() = runTest {
        set(PowerSettings(overlay = true))
        val o = overlays()
        display.value = 7
        o.setPreview(true)
        assertEquals(0, created.last().display)
        o.setPreview(false)
        assertEquals(7, created.last().display)
    }

    @Test fun displayChangeReclampsOverlayPosition() = runTest {
        var screenSize = IntSize(1920, 1080)
        set(PowerSettings(overlay = true, overlayPosition = OverlayPosition(1500, 100)))
        val o = PowerOverlays(
            state, sample, banners,
            writes = { writes += it },
            windows = { _, _: @Composable () -> Unit -> FakeWindow().also { created += it } },
            notice = { notices += it },
            screen = { screenSize },
            insetPx = 55,
            gameName = { "Hades" },
            clock = { testScheduler.currentTime },
        )
        o.start(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        o.measured(IntSize(400, 60))
        assertEquals(1500 to 100, overlayWindow().spec!!.x to overlayWindow().spec!!.y)

        // Top screen rotates to portrait (1080x1920): display change re-clamps x inside the narrower width.
        screenSize = IntSize(1080, 1920)
        o.onDisplayChanged()
        assertEquals(680 to 100, overlayWindow().spec!!.x to overlayWindow().spec!!.y)
    }

    @Test fun switchingGamesDropsTheLastGamesFps() = runTest {
        val o = overlays()
        set(PowerSettings(overlay = true, overlayElements = setOf(OverlayElement.FPS)))
        sample.value = PowerSample(fps = 63.0)
        runCurrent()
        assertEquals("63", o.cells.value.single().value)

        set(PowerSettings(overlay = true, overlayElements = setOf(OverlayElement.FPS)), game = "com.example.second")
        runCurrent()
        assertEquals("--", o.cells.value.single().value)

        sample.value = PowerSample(fps = 30.0)
        runCurrent()
        assertEquals("30", o.cells.value.single().value)
        o.stop()
    }

    @Test fun reopeningOverlayDoesNotReplayPreviousGamesStaleSampleIntoNewGameTrend() = runTest {
        val elems = setOf(
            fi.voima.thor.power.store.OverlayElement.FPS,
            fi.voima.thor.power.store.OverlayElement.FPS_TREND,
            fi.voima.thor.power.store.OverlayElement.CPU_TEMP,
        )
        set(PowerSettings(overlay = true, overlayElements = elems), game = "com.gameA")
        val o = overlays()
        sample.value = PowerSample(fps = 60.0, cpuC = 82)
        assertEquals("60", o.cells.value.first { it.label == "FPS" }.value)

        // Game A exits: overlay hides while StateFlow still holds Game A's last sample.
        set(PowerSettings(overlay = true, overlayElements = elems), game = null)
        assertFalse(overlayWindow().shown)

        // Game B opens before a new sample arrives: must not flash Game A's 60 FPS / 82°C or poison Game B's average.
        set(PowerSettings(overlay = true, overlayElements = elems), game = "com.gameB")
        val beforeFresh = o.cells.value.associateBy { it.label }
        assertEquals("--", beforeFresh.getValue("FPS").value)
        assertEquals("--", beforeFresh.getValue("Avg").value)
        assertEquals("--", beforeFresh.getValue("CPU temp").value)

        // First fresh sample for Game B arrives: trend average reflects only Game B (30 FPS), not (60+30)/2 = 45.
        sample.value = PowerSample(fps = 30.0, cpuC = 55)
        val afterFresh = o.cells.value.associateBy { it.label }
        assertEquals("30", afterFresh.getValue("FPS").value)
        assertEquals("30", afterFresh.getValue("Avg").value)
        assertEquals("55°C", afterFresh.getValue("CPU temp").value)
    }

    @Test fun overlayVisibilityCallbackTracksInGamePreviewAndStop() = runTest {
        val visibleEvents = mutableListOf<Boolean>()
        set(PowerSettings(overlay = true), game = null)
        val o = PowerOverlays(
            state, sample, banners,
            writes = { writes += it },
            windows = { _, _: @Composable () -> Unit -> FakeWindow().also { created += it } },
            notice = { notices += it },
            screen = { IntSize(1920, 1080) },
            insetPx = 55,
            gameName = { "Hades" },
            clock = { testScheduler.currentTime },
            onOverlayVisibleChanged = { visibleEvents += it },
        )
        o.start(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        assertEquals(emptyList<Boolean>(), visibleEvents)

        // Game enters -> visible.
        set(PowerSettings(overlay = true), game = GAME)
        assertEquals(listOf(true), visibleEvents)

        // Game leaves -> hidden.
        set(PowerSettings(overlay = true), game = null)
        assertEquals(listOf(true, false), visibleEvents)

        // Preview on -> visible; stop -> hidden.
        o.setPreview(true)
        assertEquals(listOf(true, false, true), visibleEvents)
        o.stop()
        assertEquals(listOf(true, false, true, false), visibleEvents)
    }
}
