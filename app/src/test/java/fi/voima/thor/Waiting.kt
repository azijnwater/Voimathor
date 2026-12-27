package fi.voima.thor

import java.util.concurrent.TimeUnit

/**
 * Waits for work on another thread: goes on as soon as [done] is true and fails after [seconds]. [between] runs before
 * every look, for a test that has to keep a looper or a fake clock going.
 */
fun waitUntil(what: String, seconds: Long = 10, pollMs: Long = 10, between: () -> Unit = {}, done: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
    while (true) {
        between()
        if (done()) return
        if (System.nanoTime() > end) throw AssertionError("timed out waiting for $what")
        Thread.sleep(pollMs)
    }
}

/** Waits until every thread called [name] has ended, so that nothing it does can come after. [except] are other tests' own. */
fun joinThreads(name: String, except: Set<Thread> = emptySet()) {
    for (thread in Thread.getAllStackTraces().keys.filter { it.name == name && it !in except }) {
        thread.join(10_000)
        if (thread.isAlive) throw AssertionError("$name still runs")
    }
}

/** Real time in which something that must not happen would show. Only where no thread or call tells that it is over. */
fun timeToGoWrong(ms: Long) = Thread.sleep(ms)
