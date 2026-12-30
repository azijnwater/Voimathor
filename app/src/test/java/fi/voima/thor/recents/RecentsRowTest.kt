package fi.voima.thor.recents

import fi.voima.thor.core.Thor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecentsRowTest {
    private val asked = mutableListOf<String>()
    private var ended = 0
    private var off = -1
    private val actions = object : RowActions {
        override fun open(card: AppCard) { asked += "open ${card.id}" }
        override fun home() { asked += "home" }
        override fun canMove(to: Int) = to != off
        override fun move(card: AppCard, to: Int) { asked += "move ${card.id} $to" }
        override fun minimize(card: AppCard) { asked += "minimize ${card.id}" }
        override fun close(cards: List<AppCard>) { asked += "close ${cards.map { it.id }}" }
        override fun leaving() { asked += "leaving" }
        override fun gone() { ended++ }
    }

    /** [ids] in the order they were used; a negative one is on the bottom screen. */
    private fun TestScope.row(vararg ids: Int, front: Int = -1) = RecentsRow(this, actions).apply {
        fill(home(), ids.map { AppCard(kotlin.math.abs(it), "app$it", "App $it", if (it < 0) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY) }, front)
        show()
        settle(this)
    }

    private fun home() = AppCard(-2, "home", "Home", Thor.TOP_DISPLAY, home = true)

    private fun settle(row: RecentsRow) {
        repeat(2_000) { if (!row.tick(.008f)) return }
        error("the row never comes to rest")
    }

    private fun RecentsRow.tap(button: PadButton) { press(button); release(button) }
    /** Without the home app, which is always the first. */
    private val RecentsRow.ids get() = cards.also { assertTrue(it.first().home) }.drop(1).map { it.id }

    @Test fun itStartsOnTheAppInFrontWithThePreviousOneToTheRight() = runTest {
        // The bottom app was touched last, and still the game above is the one the player is in.
        val row = row(-3, 1, 2, front = 1)
        assertEquals(listOf(1, 3, 2), row.ids)
        assertEquals(1, row.current!!.id)
        assertEquals(Stage.W / 2, row.place(row.cards[1]).x, .5f)
        assertTrue(row.place(row.cards[2]).x > Stage.W / 2)
        assertTrue("home on the left", row.place(row.cards[0]).x < Stage.W / 2)
        row.tap(PadButton.RIGHT)
        row.tap(PadButton.A)
        assertEquals(listOf("leaving", "open 3"), asked)
    }

    @Test fun fromTheHomeScreenItStartsOnTheAppUsedLast() = runTest {
        val row = row(2, 1)
        assertEquals(2, row.current!!.id)
        assertNull(row.front)
    }

    @Test fun theFrontAppFillsTheScreenBeforeItShrinks() = runTest {
        val row = RecentsRow(this, actions)
        row.fill(home(), listOf(AppCard(1, "a", "A", Thor.TOP_DISPLAY), AppCard(2, "b", "B", Thor.TOP_DISPLAY)), 1)
        row.show()
        val first = row.place(row.cards[1])
        assertEquals(Stage.W, Stage.CARD_W * first.scale, .5f)
        assertEquals(Stage.H, Stage.CARD_H * first.scale, .5f)
        assertEquals(Stage.H / 2, first.y, .5f)
        assertEquals(0f, row.place(row.cards[0]).alpha)
        assertEquals(0f, row.place(row.cards[2]).alpha)
        repeat(60) { row.tick(.016f); assertEquals(Stage.W / 2, row.place(row.cards[1]).x, .5f) }
    }

    @Test fun overTheHomeScreenItRisesInOneMovementFromNothing() = runTest {
        val row = RecentsRow(this, actions)
        row.fill(home(), listOf(AppCard(1, "a", "A", Thor.TOP_DISPLAY), AppCard(2, "b", "B", Thor.TOP_DISPLAY)), -1, rises = true)
        row.show()
        assertFalse("it waits for the pause", row.shown)
        assertTrue("and is drawn meanwhile", row.place(row.cards[1]).alpha > .9f)
        row.rest()
        assertEquals("the movement starts with nothing", 0f, row.place(row.cards[1]).alpha)
        assertEquals(0, ended)
        row.begin()
        var last = row.place(row.cards[1])
        var ticks = 0
        while (row.tick(.0166f)) {
            val now = row.place(row.cards[1])
            assertTrue("up, larger and brighter only", now.y <= last.y && now.scale >= last.scale && now.alpha >= last.alpha)
            assertTrue("smooth rise: ${last.y} to ${now.y}", last.y - now.y < 110f)
            last = now
            ticks++
        }
        assertEquals(1f, last.alpha, .01f)
        assertTrue("$ticks frames", ticks in 8..20)
        row.leave()
        settle(row)
        assertEquals(1, ended)
    }

    @Test fun backAndTheAppInFrontStartNothing() = runTest {
        for (button in listOf(PadButton.B, PadButton.A)) {
            asked.clear()
            val row = row(1, 2, front = 1)
            row.tap(button)
            assertEquals(listOf("leaving"), asked)
            val before = ended
            settle(row)
            assertEquals(before + 1, ended)
            row.tap(PadButton.X)
            assertEquals("the buttons are the game's again", listOf("leaving"), asked)
        }
    }

    @Test fun xMovesAndClosesAfterShowingTheMotion() = runTest {
        val row = row(1, 2, front = 1)
        row.tap(PadButton.X)
        assertEquals(Thor.BOTTOM_DISPLAY, row.current!!.screen)
        assertNull("the home screen is above now", row.front)
        assertTrue("stays briefly so the player sees the move", row.shown)
        assertEquals(listOf("move 1 ${Thor.BOTTOM_DISPLAY}"), asked)
        advanceTimeBy(RecentsRow.ACTION_LEAVE_MS + 1)
        settle(row)
        assertFalse(row.shown)
        assertEquals(1, ended)
    }

    @Test fun swapClosesAfterShowingTheMotion() = runTest {
        var swapped = 0
        val swapRow = RecentsRow(this, object : RowActions by actions {
            override fun swap() { swapped++; asked += "swap" }
        }).apply {
            fill(home(), listOf(AppCard(1, "a", "A", Thor.TOP_DISPLAY), AppCard(2, "b", "B", Thor.BOTTOM_DISPLAY)), frontId = 1, bottomFrontId = 2)
            show()
            settle(this)
        }
        swapRow.tap(PadButton.R1)
        assertEquals(1, swapped)
        assertEquals(Thor.BOTTOM_DISPLAY, swapRow.cards[1].screen)
        assertEquals(Thor.TOP_DISPLAY, swapRow.cards[2].screen)
        assertTrue(swapRow.shown)
        advanceTimeBy(RecentsRow.ACTION_LEAVE_MS + 1)
        settle(swapRow)
        assertFalse(swapRow.shown)
        assertEquals(1, ended)
    }

    @Test fun bottomCardsMatchDisplayAspectAndKeepConstantGap() = runTest {
        val aspect = 1240f / 1080f
        val row = RecentsRow(this, actions, bottomAspect = aspect).apply {
            fill(
                home(),
                listOf(
                    AppCard(1, "top", "Top", Thor.TOP_DISPLAY),
                    AppCard(2, "bot1", "Bot 1", Thor.BOTTOM_DISPLAY),
                    AppCard(3, "bot2", "Bot 2", Thor.BOTTOM_DISPLAY),
                ),
                frontId = 1,
            )
            show()
            settle(this)
        }
        val expectedBottomW = Stage.CARD_H * aspect
        assertEquals(Stage.CARD_W, row.widthOf(row.cards[0]), .5f) // Home stays wide
        assertEquals(Stage.CARD_W, row.widthOf(row.cards[1]), .5f) // Top app stays wide
        assertEquals(expectedBottomW, row.widthOf(row.cards[2]), .5f) // Bottom app is nearly square
        assertEquals(expectedBottomW, row.widthOf(row.cards[3]), .5f)

        // Move selection to first bottom card and verify constant Stage.GAP to both neighbours.
        row.tap(PadButton.RIGHT)
        settle(row)
        val pTop = row.place(row.cards[1])
        val pBot1 = row.place(row.cards[2])
        val pBot2 = row.place(row.cards[3])
        assertEquals(Stage.W / 2, pBot1.x, .5f)
        val leftGap = (pBot1.x - expectedBottomW * pBot1.scale / 2) - (pTop.x + Stage.CARD_W * pTop.scale / 2)
        val rightGap = (pBot2.x - expectedBottomW * pBot2.scale / 2) - (pBot1.x + expectedBottomW * pBot1.scale / 2)
        assertEquals(Stage.GAP, leftGap, 1f)
        assertEquals(Stage.GAP, rightGap, 1f)
    }

    @Test fun anAppStaysWhereItIsWhenTheOtherScreenIsOff() = runTest {
        val row = row(1, 2, front = 1)
        off = Thor.BOTTOM_DISPLAY
        row.tap(PadButton.X)
        assertTrue(asked.isEmpty())
        assertEquals(Thor.TOP_DISPLAY, row.current!!.screen)
        assertEquals(1, row.front!!.id)
    }

    @Test fun androidSaysWhatIsInFrontAfterAMove() = runTest {
        val row = row(1, 2, front = 1)
        row.tap(PadButton.X)
        row.frontIs(2)
        assertEquals(2, row.front!!.id)
    }

    @Test fun yClosesWhenItIsLetGo() = runTest {
        val row = row(1, 2, 3, front = 1)
        row.press(PadButton.Y)
        assertEquals(3, row.apps)
        row.release(PadButton.Y)
        assertEquals(listOf(2, 3), row.ids)
        assertEquals(2, row.current!!.id)
        assertEquals(listOf("close [1]"), asked)
        advanceTimeBy(RecentsRow.CLOSE_LEAVE_MS + 100)
        settle(row)
        assertTrue("stays open while other apps remain", row.shown)
        assertTrue(row.going.isEmpty())
    }

    @Test fun closingTheLastInTheRowSelectsTheOneBefore() = runTest {
        val row = row(1, 2, front = 1)
        row.tap(PadButton.RIGHT)
        row.tap(PadButton.Y)
        assertEquals(1, row.current!!.id)
    }

    @Test fun holdingYClosesAllAndClosesScreen() = runTest {
        val row = row(1, 2, -3, front = 1)
        row.press(PadButton.Y)
        assertTrue(row.holding)
        advanceTimeBy(RecentsRow.HOLD_MS - 1)
        assertTrue(asked.isEmpty())
        advanceTimeBy(2)
        row.release(PadButton.Y)
        assertEquals(listOf("close [1, 3, 2]"), asked.map { it.replace("[1, 2, 3]", "[1, 3, 2]") })
        assertTrue(row.ids.isEmpty())
        advanceTimeBy(RecentsRow.CLOSE_ALL_LEAVE_MS + 1)
        settle(row)
        assertFalse(row.shown)
        assertEquals(1, ended)
    }

    @Test fun anotherButtonCallsTheHoldOff() = runTest {
        val row = row(1, 2, front = 1)
        row.press(PadButton.Y)
        row.press(PadButton.RIGHT)
        row.release(PadButton.RIGHT)
        advanceTimeBy(2_000)
        row.release(PadButton.Y)
        assertTrue(asked.isEmpty())
        assertEquals(2, row.apps)
    }

    /** The button that opened the screen can still be down when it shows. */
    @Test fun aReleaseWithoutAPressDoesNothing() = runTest {
        val row = row(1, 2, front = 1)
        row.release(PadButton.Y)
        assertEquals(2, row.apps)
        assertTrue(asked.isEmpty())
    }

    @Test fun oneAppHasNoCloseAllAndClosesScreenWhenGone() = runTest {
        val row = row(1, front = 1)
        row.press(PadButton.Y)
        assertFalse(row.holding)
        advanceTimeBy(RecentsRow.HOLD_MS + 1)
        assertEquals(listOf("close [1]"), asked)
        assertTrue(row.ids.isEmpty())
        advanceTimeBy(RecentsRow.CLOSE_LEAVE_MS + 1)
        settle(row)
        assertFalse(row.shown)
        assertEquals(1, ended)
    }

    @Test fun withNoAppHomeIsWhatThereIs() = runTest {
        val row = row()
        assertTrue(row.current!!.home)
        listOf(PadButton.LEFT, PadButton.RIGHT, PadButton.X, PadButton.Y).forEach { row.tap(it) }
        advanceTimeBy(RecentsRow.HOLD_MS + 1)
        assertTrue(asked.isEmpty())
        row.tap(PadButton.A)
        assertEquals(listOf("leaving", "home"), asked)
        settle(row)
        assertEquals(1, ended)
    }

    /** It can't be moved or closed, and Y there closes all the others and then closes the screen. */
    @Test fun theHomeCardOpensHomeAndStays() = runTest {
        val row = row(1, 2, front = 1)
        row.tap(PadButton.LEFT)
        assertTrue(row.current!!.home)
        row.tap(PadButton.X)
        assertTrue(asked.isEmpty())
        assertEquals("the game is what Back goes to", 1, row.front!!.id)
        row.tap(PadButton.Y)
        assertEquals(listOf("close [1, 2]"), asked)
        assertTrue(row.ids.isEmpty())
        advanceTimeBy(RecentsRow.CLOSE_ALL_LEAVE_MS + 1)
        settle(row)
        assertFalse(row.shown)
        assertEquals(1, ended)
    }

    @Test fun holdingAWayKeepsGoingAndRestsAtTheEnd() = runTest {
        val row = row(1, 2, 3, 4, 5, front = 1)
        row.press(PadButton.RIGHT)
        assertEquals(2, row.selected)
        advanceTimeBy(RecentsRow.REPEAT_AFTER_MS + 1)
        assertEquals(3, row.selected)
        advanceTimeBy(RecentsRow.REPEAT_MS * 6)
        assertEquals(5, row.selected)
        settle(row)
        row.release(PadButton.RIGHT)
        runCurrent()
    }

    private fun RecentsRow.swipe(dx: Float, dy: Float) {
        touch(960f, 400f, 0)
        for (i in 1..10) { drag(960 + dx * i / 10, 400 + dy * i / 10, i * 60L); tick(.016f) }
        lift()
        settle(this)
    }

    @Test fun aSwipeGoesAlongTheRowAndUpCloses() = runTest {
        val row = row(1, 2, 3, front = 1)
        row.swipe(-700f, 0f)
        assertEquals(2, row.selected)
        row.swipe(0f, -400f)
        assertEquals(listOf(1, 3), row.ids)
        assertEquals(listOf("close [2]"), asked)
        row.swipe(0f, -60f)
        assertEquals("too short to close", listOf(1, 3), row.ids)
    }

    @Test fun aTapOpensAnyCardAndLeavesBesideThem() = runTest {
        fun tapped(x: Float, y: Float): List<String> {
            asked.clear()
            row(1, 2, front = 1).run { touch(x, y, 0); lift() }
            return asked.toList()
        }
        assertEquals("the app in front never left", listOf("leaving"), tapped(960f, 424f))
        assertEquals(listOf("leaving", "open 2"), tapped(1800f, 424f))
        assertEquals(listOf("leaving", "home"), tapped(120f, 424f))
        assertEquals(listOf("leaving"), tapped(960f, 30f))
    }

    /** A quick throw passes more than one card, a slow one goes to the nearest, and one that rested first goes nowhere else. */
    @Test fun theRowGlidesOnAfterAThrow() = runTest {
        fun thrown(dx: Float, stepMs: Long, rest: Long = 0): Int {
            val row = row(1, 2, 3, 4, 5, 6, front = 1)
            row.touch(1500f, 400f, 0)
            for (i in 1..8) { row.drag(1500 + dx * i / 8, 400f, i * stepMs); row.tick(.016f) }
            row.lift(at = 8 * stepMs + rest)
            settle(row)
            assertEquals("it settles on a card", Stage.W / 2, row.place(row.current!!).x, .5f)
            return row.selected
        }
        assertEquals(2, thrown(-600f, 60))
        assertTrue(thrown(-600f, 10) >= 3)
        assertEquals(2, thrown(-600f, 10, rest = 200))
        assertEquals("not past the first", 0, thrown(1400f, 8))
    }

    @Test fun aTouchStopsTheRowAndOpensNothing() = runTest {
        val row = row(1, 2, 3, 4, 5, 6, front = 1)
        row.touch(1500f, 400f, 0)
        for (i in 1..8) { row.drag(1500 - 75f * i, 400f, i * 8L); row.tick(.016f) }
        row.lift()
        repeat(3) { row.tick(.016f) }
        row.touch(960f, 424f, 200)
        row.lift()
        settle(row)
        assertTrue(asked.isEmpty())
        assertTrue(row.shown)
    }

    @Test fun aNeighbourIsSwipedAwayWhereItIsAndFollowsTheFinger() = runTest {
        val row = row(1, 2, 3, front = 1)
        val beside = row.cards[2]
        row.touch(1800f, 424f, 0)
        for (i in 1..5) row.drag(1800f, 424f - 60 * i, i * 50L)
        assertEquals(Stage.CARD_Y - 300, row.place(beside).y, .5f)
        row.lift()
        assertEquals(listOf("close [2]"), asked)
        assertEquals("the app in the middle stays there", 1, row.current!!.id)
        asked.clear()
        row.swipe(-930f, 0f)
        row.touch(100f, 424f, 0)
        for (i in 1..5) row.drag(100f, 424f - 60 * i, i * 50L)
        row.lift()
        assertEquals("one on the left moves the row up one place", 3, row.current!!.id)
    }

    @Test fun homeCantBeSwipedAway() = runTest {
        val row = row(1, front = 1)
        row.touch(120f, 424f, 0)
        for (i in 1..5) row.drag(120f, 424f - 80 * i, i * 20L)
        assertTrue("it gives way a little", row.place(row.cards[0]).y > Stage.CARD_Y - 70)
        row.lift()
        settle(row)
        assertTrue(asked.isEmpty())
        assertEquals(Stage.CARD_Y, row.place(row.cards[0]).y, .5f)
    }

    @Test fun aFailedCloseBringsTheAppBack() = runTest {
        val row = row(1, 2, front = 1)
        val card = row.cards[1]
        row.tap(PadButton.Y)
        row.correct(listOf(card, row.cards[1]), 1)
        settle(row)
        assertEquals(setOf(1, 2), row.ids.toSet())
        assertEquals(1f, row.place(card).alpha)
        assertEquals(1, row.front!!.id)
    }

    @Test fun minimizeOnlyAppliesToVisibleFrontAppsAndKeepsCardInRow() = runTest {
        val row = RecentsRow(this, actions).apply {
            fill(
                home(),
                listOf(
                    AppCard(1, "app1", "App 1", Thor.TOP_DISPLAY),
                    AppCard(2, "app2", "App 2", Thor.BOTTOM_DISPLAY),
                    AppCard(3, "app3", "App 3", Thor.TOP_DISPLAY),
                ),
                frontId = 1,
                bottomFrontId = 2,
            )
            show()
            settle(this)
        }
        // Selected is 1 (top front): canMinimize is true.
        assertTrue(row.canMinimize)
        // Left goes to Home: canMinimize is false, L1 does nothing.
        row.tap(PadButton.LEFT)
        assertFalse(row.canMinimize)
        row.tap(PadButton.L1)
        assertTrue(asked.isEmpty())
        // Move to 3 (background app): canMinimize is false, L1 does nothing.
        row.tap(PadButton.RIGHT) // 1
        row.tap(PadButton.RIGHT) // 2 (bottom front)
        assertTrue(row.canMinimize)
        row.tap(PadButton.RIGHT) // 3 (background)
        assertFalse(row.canMinimize)
        row.tap(PadButton.L1)
        assertTrue(asked.isEmpty())
        // Back to 2 (bottom front) and press L1: minimizes, keeps card 2 in row, closes after ACTION_LEAVE_MS.
        row.tap(PadButton.LEFT)
        assertEquals(2, row.current!!.id)
        row.tap(PadButton.L1)
        assertEquals(listOf("minimize 2"), asked)
        assertNull(row.bottomFront)
        assertTrue("card stays in row", 2 in row.ids)
        advanceTimeBy(RecentsRow.ACTION_LEAVE_MS + 10)
        runCurrent()
        assertFalse(row.shown)
    }
}
