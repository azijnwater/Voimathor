package fi.voima.thor.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos

/** More than the top screen shows at once. */
private const val FIRST_ROWS = 14

/**
 * How many of the [total] rows for [key] to build now. Pages scroll as a whole, so nothing on them is lazy: the rows in
 * view come first and the rest follow [perFrame] at a time, or a long list would be built in one frame. With [allAtOnce]
 * it is built whole: a page that comes back scrolled down needs its full height for that.
 */
@Composable
internal fun rowsToBuild(total: Int, key: Any?, perFrame: Int = 4, allAtOnce: Boolean = false): Int {
    var built by remember(key) { mutableIntStateOf(if (allAtOnce) total else FIRST_ROWS) }
    LaunchedEffect(key) {
        while (built < total) withFrameNanos { built += perFrame }
    }
    return minOf(built, total)
}
