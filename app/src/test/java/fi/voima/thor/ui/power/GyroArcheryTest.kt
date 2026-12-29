package fi.voima.thor.ui.power

import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.dual.onlyPlayButtons
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ControllerShortcut
import fi.voima.thor.ui.power.GyroArchery.ArrowState
import fi.voima.thor.ui.power.GyroArchery.Event
import fi.voima.thor.ui.power.GyroArchery.Target
import fi.voima.thor.ui.power.GyroArchery.TargetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.random.Random

private const val FRAME = 1f / 60f

/** Plays [game] frame by frame, always looking at [yaw] and [pitch]. */
internal class Archer(val game: GyroArchery) {
    var yaw = 0f
    var pitch = 0f
    var seconds = 0f

    fun frame() { seconds += FRAME; game.step(FRAME, seconds, yaw, pitch) }
    fun wait(time: Float) = repeat((time / FRAME).toInt()) { frame() }

    /** At the middle of [t], or [aside] metres right of it, high enough for the arrow's drop at a full draw. */
    fun aimAt(t: Target, aside: Float = 0f) {
        val far = hypot(t.x, t.z)
        val time = far / GyroArchery.SPEED
        val up = t.y - GyroArchery.EYE + GyroArchery.GRAVITY * time * time / 2f
        yaw = (atan2(t.x, t.z) + atan2(aside, far)) / GyroArchery.RAD
        pitch = atan2(up, far) / GyroArchery.RAD
    }

    fun shoot(held: Float = 0.5f, after: Float = 0.7f) {
        game.pull(); wait(held); game.release(); wait(after)
    }

    fun standing(): List<Target> = game.targets.filter { it.state == TargetState.UP && !it.hangs }

    /** Until the time is up, at whichever target stands, [aside] shares of its size from the middle. */
    fun playRound(aside: Float = 0f) {
        while (!game.over) standing().firstOrNull()?.let { aimAt(it, aside * it.r); shoot() } ?: frame()
        wait(1.5f)
    }
}

class GyroArcheryTest {
    private val events = mutableListOf<Event>()
    private val archer = Archer(GyroArchery(Random(7), events::add))
    private val game = archer.game

    @Test fun theMiddleOfATargetIsWorthTenTimesItsWorth() {
        repeat(12) {
            val t = archer.standing()[it % 3]
            val worth = t.worth
            val before = game.score
            events.clear()
            archer.aimAt(t)
            archer.shoot()
            assertEquals(10 * worth, game.score - before)
            assertEquals(listOf(Event.RELEASE, Event.BULLSEYE), events)
        }
    }

    @Test fun furtherFromTheMiddleIsWorthLess() {
        val points = listOf(0f, 0.3f, 0.5f, 0.7f, 0.9f).map { share ->
            game.restart()
            val t = game.targets.first { it.worth == 1 && it.state == TargetState.UP }
            archer.aimAt(t, aside = share * t.r)
            archer.shoot()
            game.score
        }
        assertEquals(listOf(10, 8, 6, 4, 2), points)
    }

    /** The second arrow is on its way before the target has fallen. */
    @Test fun aTargetThatIsHitDoesNotScoreAgain() {
        val t = archer.standing().first { it.worth == 1 }
        archer.aimAt(t)
        archer.shoot(after = 0.16f)
        assertEquals(TargetState.HIT, t.state)
        assertEquals(10, game.score)
        archer.wait(0.06f)
        archer.shoot(held = 0.2f, after = 0.15f)
        assertEquals(2, game.shot)
        assertEquals(10, game.score)
        archer.wait(3f)
        assertEquals(10, game.score)
    }

    /** Over many rounds and layouts, the balloon included. */
    @Test fun aTargetComesBackElsewhereClearOfEverything() {
        var back = 0
        var fewest = 9
        for (seed in 0 until 60) {
            val archer = Archer(GyroArchery(Random(seed)))
            val game = archer.game
            repeat(14) { n ->
                val t = if (n % 5 == 4 && game.targets[0].state == TargetState.UP) game.targets[0] else archer.standing()[n % archer.standing().size]
                val angle = t.angle
                val worth = t.worth
                // The balloon flies on while the arrow is under way, and may be missed. It comes down to the same thing.
                game.pull(); archer.wait(0.45f); archer.aimAt(t); game.release()
                repeat(60) { archer.frame(); fewest = minOf(fewest, archer.standing().size) }
                if (t.state != TargetState.UP || t.angle != angle) {
                    var waited = 0
                    while (t.state != TargetState.UP && waited++ < 600) archer.frame()
                    assertEquals(TargetState.UP, t.state)
                    assertTrue("seed $seed: $angle to ${t.angle}", abs(t.angle - angle) >= GyroArchery.ELSEWHERE)
                    if (!t.hangs) assertTrue("the same distance", t.worth != worth)
                    back++
                }
                val up = archer.standing()
                for (a in up) {
                    for (b in up) if (a !== b) assertTrue("seed $seed: overlap", abs(a.angle - b.angle) >= a.half + b.half)
                    assertTrue("seed $seed: behind or before something", GyroField.clear(a.angle, a.half, a.far, a.y - a.r))
                }
            }
        }
        assertTrue("$back came back", back > 700)
        assertTrue("only $fewest were up", fewest >= 3)
    }

    @Test fun theClockStartsWithTheFirstArrowAndEndsTheRound() {
        archer.wait(20f)
        assertEquals(GyroArchery.ROUND_S, game.clock)
        archer.pitch = 60f
        archer.shoot()
        archer.wait(10f)
        assertTrue("${game.clock}", game.clock in 34..35)
        archer.wait(33f)
        assertFalse(game.over)
        archer.wait(4f)
        assertEquals(0, game.clock)
        assertTrue(game.over)
        assertEquals(GyroArchery.LAST_S, events.count { it == Event.LAST_SECONDS })
        assertEquals(1, events.count { it == Event.OVER })
        archer.shoot()
        assertEquals("no arrow after the end", 1, game.shot)
        assertTrue(game.canRestart)
        game.restart()
        assertFalse(game.over)
        assertEquals(GyroArchery.ROUND_S, game.clock)
        assertEquals(0, game.score)
    }

    @Test fun anArrowInTheAirWhenTheTimeIsUpCounts() {
        archer.pitch = 60f
        archer.shoot(after = 0f)
        while (game.clock > 1) archer.frame()
        val t = archer.standing().first { it.worth == 3 }
        archer.aimAt(t)
        game.pull()
        // A second minus the flight of about 0.4 s: let go just before the end.
        archer.wait(0.9f)
        game.release()
        archer.wait(0.15f)
        assertEquals(0, game.clock)
        assertEquals(0, game.score)
        assertEquals(ArrowState.FLYING, game.last.state)
        archer.wait(0.5f)
        assertEquals(30, game.score)
    }

    @Test fun theClockStandsStillWhilePausedAndWhileASettingIsTried() {
        archer.pitch = 60f
        archer.shoot()
        val clock = game.clock
        game.paused = true
        archer.wait(10f)
        game.paused = false
        assertEquals(clock, game.clock)
        game.hold()
        archer.wait(10f)
        assertEquals(clock, game.clock)
        archer.shoot()
        archer.wait(3f)
        assertTrue(game.clock < clock)
    }

    @Test fun aTapOrALostScreenShootsNothing() {
        archer.shoot(held = 0.05f)
        assertEquals(0, game.shot)
        game.pull(); archer.wait(1f); game.ease(); archer.wait(1f)
        game.release(); archer.wait(1f)
        assertEquals(0, game.shot)
        assertEquals(0f, game.draw, 0f)
    }

    /** The balloon sways, so the arrow has to be shot ahead of it, but not by more than the target is wide. */
    @Test fun theBalloonCanBeHitByAimingAtIt() {
        val balloon = game.targets[0]
        repeat(6) {
            while (balloon.state != TargetState.UP) archer.frame()
            game.pull(); archer.wait(0.5f); archer.aimAt(balloon); game.release(); archer.wait(0.5f)
            assertEquals(TargetState.HIT, balloon.state)
        }
    }

    @Test fun onlyShortcutsOnTheButtonsOfTheGameStayQuiet() {
        fun on(vararg buttons: Int) = onlyPlayButtons(ControllerShortcut(1, ShortcutPick(ShortcutAction.RECORD), buttons.toSet()))
        assertTrue(on(312, 313))
        assertTrue(on(317))
        assertFalse(on(CaptureShortcuts.KEY_HOME))
        assertFalse(on(CaptureShortcuts.KEY_AYN, 312))
        assertFalse(on(CaptureShortcuts.KEY_BACK, 313))
    }
}
