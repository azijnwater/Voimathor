package fi.voima.thor.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import android.view.View
import androidx.core.view.OneShotPreDrawListener

/**
 * The one family of movement for the app, the panel and setup. A spring goes on from where it is and how fast it goes, so
 * anything a finger can turn around halfway uses one.
 */
internal object Motion {
    /** A colour, a mark or a picture that answers a press. */
    const val ANSWER_MS = 150
    /** Something that comes into view, and something that leaves it. */
    const val ENTER_MS = 200
    const val EXIT_MS = 130

    fun <T> answer(): TweenSpec<T> = tween(ANSWER_MS, easing = FastOutSlowInEasing)
    fun <T> enter(): TweenSpec<T> = tween(ENTER_MS, easing = FastOutSlowInEasing)
    fun <T> exit(): TweenSpec<T> = tween(EXIT_MS, easing = FastOutSlowInEasing)

    /** Under a finger: just soft enough to take the steps out of whole percents. */
    fun <T> follow(): SpringSpec<T> = spring(1f, 8100f)
    /** A knob, a fill or a tile on its short way to a new place. */
    fun <T> slide(threshold: T? = null): SpringSpec<T> = spring(0.8f, 900f, threshold)
    /** A card, a page or a pill on a longer way. */
    fun <T> travel(threshold: T? = null): SpringSpec<T> = spring(0.8f, Spring.StiffnessMediumLow, threshold)
    /** Taken into the hand and put down again, with a bounce. */
    fun <T> lift(): SpringSpec<T> = spring(0.48f, 560f)
}

/** Runs [start] once the view is ready for its first picture. Before that, a slow first frame eats the start of an animation. */
internal fun View.onFirstPicture(start: () -> Unit) { OneShotPreDrawListener.add(this, start) }
