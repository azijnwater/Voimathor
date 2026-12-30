package fi.voima.thor.power.games

import fi.voima.thor.core.Thor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeFacts(
    override val self: String = "fi.voima.thor",
    val homes: Set<String> = setOf("com.android.launcher3"),
    val games: Set<String> = emptySet(),
    val imes: Set<String> = setOf("com.google.android.inputmethod.latin"),
    val noLauncher: Set<String> = emptySet(),
    val secondary: Set<String> = setOf("com.odin.home.Secondary"),
) : AppFacts {
    override fun homes() = homes
    override fun isGame(pkg: String) = pkg in games
    override fun inputMethods() = imes
    override fun hasLauncherEntry(pkg: String) = pkg !in noLauncher
    override fun secondaryHomeClasses() = secondary
}

class ForegroundDetectorTest {
    private var now = 100_000L
    private val events = mutableListOf<Resumed>()
    private var access = true
    private var top: Result<String?> = Result.success(null)
    private var topOn = Thor.TOP_DISPLAY
    private var docked = false
    private var topReads = 0
    private val windows = mutableListOf<Pair<Long, Long>>()

    private val detector = ForegroundDetector(
        events = { from, to ->
            windows += from to to
            if (access) events.filter { it.atMs in from..to } else null
        },
        top = TopScreenReader { topReads++; top.map { pkg -> pkg?.let { TopApp(it, topOn) } } },
        facts = FakeFacts(),
        docked = { docked },
        now = { now },
    )

    private fun resume(pkg: String, cls: String? = "$pkg.Main", onTop: Boolean = true) {
        events += Resumed(pkg, cls, now)
        if (onTop) top = Result.success(pkg)
    }

    private fun tick(seconds: Int = 1): String? {
        var g: String? = null
        repeat(seconds) {
            now += 1_000
            g = detector.tick()
        }
        return g
    }

    @Test fun theNewestResumedAppOnTheTopScreenIsTheGame() {
        resume("com.game.a")
        assertEquals("com.game.a", tick())
        resume("com.game.b")
        assertEquals("com.game.b", tick())
    }

    @Test fun homeAndVoimathorTakeTheGamesPlaceAtOnceAndAKeyboardDoesNot() {
        resume("com.game.a")
        tick()
        assertTrue(detector.shown)
        resume("com.google.android.inputmethod.latin")
        assertEquals("com.game.a", tick())
        assertTrue(detector.shown)
        for (pkg in listOf("com.android.launcher3", "fi.voima.thor")) {
            resume("com.game.a")
            tick()
            assertTrue(detector.shown)
            resume(pkg)
            assertEquals("com.game.a", tick())
            assertFalse(pkg, detector.shown)
        }
        assertNull(tick(3))
        assertFalse(detector.shown)
    }

    @Test fun aSecondaryHomeEventIsSkipped() {
        resume("com.game.a")
        tick()
        now += 500
        events += Resumed("com.odin.home", "com.odin.home.Secondary", now)
        events += Resumed("com.other.home", "com.other.SecondaryHomeActivity", now)
        assertEquals("com.game.a", tick())
    }

    @Test fun anAppOpenedOnTheBottomScreenDoesNotEndTheGame() {
        resume("com.game.a")
        tick()
        resume("com.discord", onTop = false)
        assertEquals("com.game.a", tick(5))
        resume("fi.voima.thor", onTop = false)
        assertEquals("com.game.a", tick(5))
    }

    @Test fun aGameIsSeenWhenAnAppOpensOnTheBottomScreenRightAfterIt() {
        resume("com.game.a")
        now += 100
        resume("com.discord", onTop = false)
        assertEquals("com.game.a", tick(5))
        // The other order, with another game.
        resume("com.slack", onTop = false)
        now += 100
        resume("com.game.b")
        assertEquals("com.game.b", tick(5))
    }

    @Test fun aGameWhoseEventWasMissedIsSeenWithTheNextOneBelow() {
        top = Result.success("com.game.a")
        detector.tick()
        detector.screenOff()
        tick()
        assertEquals("com.game.a", detector.game)
        resume("com.discord", onTop = false)
        assertEquals("com.game.a", tick(5))
    }

    @Test fun theTopScreenIsCheckedOnlyWhenTheCandidateChanges() {
        resume("com.game.a")
        tick(5)
        assertEquals(1, topReads)
    }

    @Test fun aGameThatOpensOnTheMonitorFromItsOwnMenuIsFoundThere() {
        docked = true
        resume("com.game.a", "Menu")
        tick()
        assertEquals(0, detector.display)
        topOn = 7
        resume("com.game.a", "Game")
        assertEquals("com.game.a", tick())
        assertEquals(7, detector.display)
    }

    @Test fun aGameOnTheMonitorComesBackWhenTheMonitorGoes() {
        docked = true
        topOn = 7
        resume("com.game.a")
        tick()
        assertEquals(7, detector.display)
        docked = false
        topOn = 0
        assertEquals("com.game.a", tick())
        assertEquals(0, detector.display)
    }

    @Test fun aGameThatClosesOnTheMonitorEndsWithoutAnEvent() {
        docked = true
        topOn = 7
        resume("com.game.a")
        tick()
        topOn = 0
        top = Result.success("com.android.launcher3")
        assertEquals(null, tick(15))
        assertEquals(0, detector.display)
    }

    @Test fun anAppOnTheMonitorComesBeforeTheOneOnTheThorUnlessItIsALauncher() {
        fun listing(onMonitor: String) = """
            RootTask id=9 bounds=[0,0][1920,1080] displayId=0 userId=0
              taskId=9: com.game.menu/.Main visible=true topActivity=ComponentInfo{com.game.menu/com.game.menu.Main}
            RootTask id=8 bounds=[0,0][3840,2160] displayId=7 userId=0
              taskId=8: $onMonitor/.Main visible=true topActivity=ComponentInfo{$onMonitor/$onMonitor.Main}
        """.trimIndent().replace('\n', '|')
        fun top(onMonitor: String, external: List<Int>) =
            ShellTopScreen({ Result.success(listing(onMonitor)) }, { external }) { it == "com.launcher" }.top().getOrThrow()

        assertEquals(TopApp("com.game.a", 7), top("com.game.a", listOf(7)))
        assertEquals(TopApp("com.game.menu", 0), top("com.launcher", listOf(7)))
        assertEquals(TopApp("com.game.menu", 0), top("com.game.a", emptyList()))
    }

    @Test fun afterASwapTheGameNowOnTopIsTheGame() {
        resume("com.game.a")
        tick()
        top = Result.success("com.game.b")
        assertEquals("com.game.a", tick())
        detector.screensSwapped()
        assertEquals("com.game.b", tick())
        assertEquals("com.game.b", tick(10))
    }

    @Test fun aGameThatMovedUpIsSeenWithTheNextEvent() {
        resume("com.game.a")
        tick()
        top = Result.success("com.game.b")
        resume("com.discord", onTop = false)
        assertEquals("com.game.b", tick())
    }

    @Test fun afterASwapWithTheLauncherTheGameBelowStaysTheGame() {
        resume("com.game.a")
        tick()
        top = Result.success("com.android.launcher3")
        detector.screensSwapped()
        assertEquals("com.game.a", tick())
        assertEquals("com.game.a", tick(10))
    }

    @Test fun anUnknownTopScreenTrustsTheEvent() {
        events += Resumed("com.game.a", "x", now)
        top = Result.failure(IllegalStateException("root is not answering"))
        assertEquals("com.game.a", tick())
    }

    @Test fun aNeutralSurfaceKeepsTheGameForThreeSeconds() {
        resume("com.game.a")
        tick()
        resume("com.android.launcher3")
        assertEquals("com.game.a", tick())
        assertEquals("com.game.a", tick())
        assertNull(tick())
    }

    @Test fun theGameComingBackWithinTheGraceKeepsIt() {
        resume("com.game.a")
        tick()
        resume("com.google.android.permissioncontroller")
        tick()
        resume("com.game.a")
        assertEquals("com.game.a", tick(10))
    }

    @Test fun aNeutralSurfaceWithNoGameNeverMakesOne() {
        resume("com.android.settings")
        assertNull(tick(5))
    }

    @Test fun screenOffEndsTheGameAndScreenOnReadsTheTopScreen() {
        resume("com.game.a")
        tick()
        detector.screenOff()
        assertNull(detector.game)
        now += 60_000
        top = Result.success("com.game.a")
        assertEquals("com.game.a", tick())
    }

    @Test fun withoutUsageAccessThereIsNoGame() {
        resume("com.game.a")
        tick()
        access = false
        assertNull(tick())
    }

    @Test fun itSaysWhetherTheTopScreenIsKnown() {
        assertFalse("nobody looked yet", detector.topKnown)
        resume("com.android.launcher3")
        assertNull(tick())
        assertTrue(detector.topKnown)
        assertNull(tick(5))
        assertTrue("nothing changed", detector.topKnown)
        detector.screenOff()
        assertFalse("the screen went off", detector.topKnown)
    }

    @Test fun aTopScreenThatCannotBeReadIsNotKnown() {
        resume("com.android.launcher3")
        top = Result.failure(IllegalStateException("root is not answering"))
        assertNull(tick())
        assertFalse(detector.topKnown)
        resume("com.android.settings")
        assertNull(tick())
        assertTrue(detector.topKnown)
        top = Result.success(null)
        detector.screensSwapped()
        assertNull(tick())
        assertFalse("a list without a top app", detector.topKnown)
    }

    @Test fun withoutUsageAccessTheTopScreenIsNotKnown() {
        resume("com.android.launcher3")
        tick()
        access = false
        assertNull(tick())
        assertFalse(detector.topKnown)
    }

    @Test fun neutralRules() {
        val f = FakeFacts(games = setOf("com.droiddeck"), homes = setOf("com.android.launcher3", "com.droiddeck"), noLauncher = setOf("com.vendor.service"))
        val neutral = listOf(
            "fi.voima.thor", "com.android.systemui", "com.android.settings", "com.android.settings.intelligence",
            "com.ayn.settings", "com.android.launcher3", "com.google.android.inputmethod.latin", "android",
            "com.android.intentresolver", "com.google.android.packageinstaller", "com.vendor.service",
        )
        neutral.forEach { assertTrue(it, Neutral.isNeutral(it, f)) }
        listOf("com.droiddeck", "com.game.a", "com.discord").forEach { assertFalse(it, Neutral.isNeutral(it, f)) }
    }

    @Test fun steadyTicksUseIncrementalWindowWithOverlapAndResetOnScreenOffOrClockJump() {
        resume("com.game.a")
        // First tick queries full 10s window.
        assertEquals("com.game.a", tick())
        assertEquals(101_000L - ForegroundDetector.WINDOW_MS to 101_000L, windows.last())

        // Second tick at +1s queries only [prev - OVERLAP_MS, t] = [100_500, 102_000].
        assertEquals("com.game.a", tick())
        assertEquals(101_000L - ForegroundDetector.OVERLAP_MS to 102_000L, windows.last())

        // Late-flushed event just before prev (at 101_700) is still caught on the next tick at 103_000.
        events += Resumed("com.game.b", "com.game.b.Main", 101_700L)
        top = Result.success("com.game.b")
        assertEquals("com.game.b", tick())
        assertEquals(102_000L - ForegroundDetector.OVERLAP_MS to 103_000L, windows.last())

        // Screen off resets lastQueryAt -> next tick queries full 10s window again.
        detector.screenOff()
        tick()
        assertEquals(104_000L - ForegroundDetector.WINDOW_MS to 104_000L, windows.last())

        // Backwards clock jump falls back to full 10s window.
        now = 90_000L
        detector.tick()
        assertEquals(90_000L - ForegroundDetector.WINDOW_MS to 90_000L, windows.last())
    }
}
