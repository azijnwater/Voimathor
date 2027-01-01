package fi.voima.thor.recents

import fi.voima.thor.panel.root.OpenTask
import fi.voima.thor.panel.root.Overview
import fi.voima.thor.panel.root.RecentTasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** When root is asked about a closed game, and in which order. What root then refuses is in `ClosedGameTest`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ClosedGamesTest {
    private val asked = CopyOnWriteArrayList<String>()
    private val games = CopyOnWriteArrayList(listOf("game", "second"))

    private inner class Root : RecentsRoot {
        @Volatile var runsOn: List<Int>? = listOf(7)
        @Volatile var ends: Boolean? = true
        @Volatile var onAsk: (Int) -> Unit = {}
        override val ready = true
        override fun list(): List<OpenTask>? = null
        override fun picture(id: Int): RootPicture? = null
        override fun act(op: Int, id: Int, display: Int): RootAnswer? = null
        override fun overview(): Overview? = null
        override fun runsOn(app: String): List<Int>? {
            asked += "look $app"
            onAsk(RecentTasks.RUNS_ON)
            return runsOn
        }
        override fun stopGame(op: Int, app: String, processes: List<Int>): Boolean? {
            asked += "${if (op == RecentTasks.END_GAME) "end" else "force-stop"} $app $processes"
            onAsk(op)
            return if (op == RecentTasks.END_GAME) ends else true
        }
    }

    private val root = Root()
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private fun watch(waitMs: Long = 30) = ClosedGames(root, scope, waitMs) { it in games }
    private fun finish() = runBlocking { scope.coroutineContext.job.children.toList().joinAll() }

    @After fun end() = scope.cancel()

    @Test fun theGentleWayComesFirst() {
        watch().closed("game")
        finish()
        assertEquals(listOf("look game", "end game [7]", "force-stop game [7]"), asked)
    }

    @Test fun aGameHasTimeToSave() {
        var lookedAt = 0L
        root.onAsk = { if (it == RecentTasks.RUNS_ON) lookedAt = System.nanoTime() }
        val from = System.nanoTime()
        watch(waitMs = 400).closed("game")
        finish()
        assertEquals("look game", asked.first())
        val waited = (lookedAt - from) / 1_000_000
        assertTrue("looked after $waited ms", waited >= 400)
        assertEquals(5_000L, ClosedGames.SAVE_MS)
    }

    @Test fun onlyGamesAreLookedAt() {
        watch().closed("music")
        finish()
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun nothingMoreForAGameThatDoesNotRunOn() {
        root.runsOn = emptyList()
        watch().closed("game")
        finish()
        assertEquals(listOf("look game"), asked)
    }

    @Test fun withoutAnAnswerNothingIsStopped() {
        root.runsOn = null
        watch().closed("game")
        finish()
        assertEquals(listOf("look game"), asked)
        root.runsOn = listOf(7)
        for (answer in listOf(null, false)) {
            asked.clear()
            root.ends = answer
            watch().closed("game")
            finish()
            assertEquals("$answer", listOf("look game", "end game [7]"), asked)
        }
    }

    @Test fun oneThatIsNoGameAnyMoreIsNotStopped() {
        for ((op, steps) in listOf(RecentTasks.RUNS_ON to listOf("look game"), RecentTasks.END_GAME to listOf("look game", "end game [7]"))) {
            asked.clear()
            games += "game"
            root.onAsk = { if (it == op) games.removeAll(listOf("game")) }
            watch().closed("game")
            finish()
            assertEquals(steps, asked)
        }
    }

    @Test fun severalAtOnceEachGetTheirOwn() {
        watch().run {
            closed("game")
            closed("music")
            closed("second")
        }
        finish()
        for (game in listOf("game", "second")) {
            assertEquals(listOf("look $game", "end $game [7]", "force-stop $game [7]"), asked.filter { " $game" in it })
        }
        assertEquals(6, asked.size)
    }

    /** Two cards of one game, or one that was opened and closed again. */
    @Test fun aSecondCloseStartsTheWaitAnew() {
        watch(waitMs = 300).run {
            closed("game")
            Thread.sleep(150)
            closed("game")
        }
        finish()
        assertEquals(1, asked.count { it == "look game" })
    }
}
