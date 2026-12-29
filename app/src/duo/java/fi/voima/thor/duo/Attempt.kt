package fi.voima.thor.duo

import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What came of something that may fail or never return. */
sealed interface Attempt<out T> {
    data class Done<T>(val value: T) : Attempt<T>
    data class Skipped(val why: String) : Attempt<Nothing>
}

fun <T> Attempt<T>.orNull(): T? = (this as? Attempt.Done)?.value

/**
 * Runs [block] on a thread of its own and waits at most [limitMs]. A read that hangs in the kernel can't be cancelled, so
 * its thread is left behind and the caller goes on.
 */
fun <T> attempt(limitMs: Long, block: () -> T): Attempt<T> {
    val task = FutureTask(block)
    Thread(task, "duo-read").apply { isDaemon = true }.start()
    return try {
        Attempt.Done(task.get(limitMs, TimeUnit.MILLISECONDS))
    } catch (_: TimeoutException) {
        Attempt.Skipped("took too long")
    } catch (e: ExecutionException) {
        Attempt.Skipped(e.cause?.javaClass?.simpleName ?: "failed")
    }
}
