package fi.voima.thor.recents

import fi.voima.thor.panel.root.RecentTasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * A game with a main loop of its own can go on without a window, with its sound and at full speed. So a closed one is looked at once,
 * after it had time to save, and stopped if it does. Root checks by itself before each step that nothing else would be hit.
 */
internal class ClosedGames(
    private val root: RecentsRoot,
    private val scope: CoroutineScope,
    private val waitMs: Long = SAVE_MS,
    private val isGame: (String) -> Boolean,
) {
    private val waiting = ConcurrentHashMap<String, Job>()

    /** The last close of [app] counts: it may have been opened in between. */
    fun closed(app: String) {
        val job = scope.launch {
            if (!stillGame(app)) return@launch
            delay(waitMs)
            look(app)
        }
        waiting.put(app, job)?.cancel()
        job.invokeOnCompletion { waiting.remove(app, job) }
    }

    private suspend fun look(app: String) {
        if (!stillGame(app)) return
        val lane = Lane("recents-closed")
        try {
            val left = lane.ask(ANSWER_MS) { root.runsOn(app) }.orEmpty()
            if (left.isEmpty() || !stillGame(app)) return
            if (lane.ask(ANSWER_MS) { root.stopGame(RecentTasks.END_GAME, app, left) } != true) return
            RecentsLog.add("a closed game ran on and was told to end")
            delay(GONE_MS)
            if (stillGame(app) && lane.ask(ANSWER_MS) { root.stopGame(RecentTasks.FORCE_STOP, app, left) } == true) {
                RecentsLog.add("it was still there and was force-stopped")
            }
        } finally {
            lane.end()
        }
    }

    private suspend fun stillGame(app: String) = withContext(Dispatchers.IO) { runCatching { isGame(app) }.getOrDefault(false) }

    companion object {
        const val SAVE_MS = 5_000L
        private const val GONE_MS = 1_000L
        private const val ANSWER_MS = 3_000L
    }
}
