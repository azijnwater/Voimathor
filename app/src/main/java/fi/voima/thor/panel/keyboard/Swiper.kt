package fi.voima.thor.panel.keyboard

import android.content.Context
import android.icu.util.ULocale
import android.os.Handler
import android.os.Looper
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The English words for swiping over [keys], and the thread that looks one up. Lives from the first swipe until Type closes or
 * goes to a field that takes no words. A path stays in memory until its word is found, and is never stored or logged.
 */
internal class Swiper(context: Context, val keys: List<Key>) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue(), { Thread(it, "voima-swipe") }, ThreadPoolExecutor.DiscardPolicy())
        .apply { allowCoreThreadTimeOut(true) }

    /** Only [thread] uses it. */
    private lateinit var matcher: SwipeMatcher

    init {
        thread.execute { matcher = SwipeMatcher(context.assets.open(LIST).bufferedReader().use { it.readLines() }, keys) }
    }

    /** Hands [then] the likeliest words for [path] on the main thread, or none. */
    fun match(path: SwipePath, then: (List<String>) -> Unit) {
        val x = path.x.copyOf(path.size)
        val y = path.y.copyOf(path.size)
        thread.execute {
            val words = matcher.match(x, y, limit = 1 + Suggester.LIMIT)
            main.post { then(words) }
        }
    }

    /** What was asked is still answered: the keys typed since wait for it. */
    fun close() = thread.shutdown()

    companion object {
        private const val LIST = "words/en.txt"

        /** Whether [layout] types English on a Thor with these languages. */
        fun takes(layout: TypeLayout, system: List<Locale>): Boolean = layout == TypeLayout.QWERTY && isEnglish(system)

        /** No other language in Latin letters comes first. */
        fun isEnglish(system: List<Locale>): Boolean = (system.firstOrNull(::isLatin) ?: Locale.ENGLISH).language == "en"

        private fun isLatin(locale: Locale) = ULocale.addLikelySubtags(ULocale.forLocale(locale)).script == "Latn"
    }
}
