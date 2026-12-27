package fi.voima.thor.panel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/**
 * What a control shows from the moment the player picks: their pick, until the real value has followed. Android can take a
 * while to report it, and sometimes says no.
 */
@Stable
internal class PanelAnswer<T : Any>(value: T) {
    private var real by mutableStateOf(value)
    private var pick by mutableStateOf<T?>(null)
    val shown: T get() = pick ?: real

    fun give(value: T) { pick = value }

    @Composable
    fun Follow(value: T) {
        real = value
        LaunchedEffect(value, pick) {
            if (pick == null) return@LaunchedEffect
            if (pick != value) delay(WAIT_MS)
            pick = null
        }
    }

    private companion object {
        const val WAIT_MS = 1500L
    }
}

@Composable
internal fun <T : Any> rememberAnswer(value: T): PanelAnswer<T> {
    val answer = remember { PanelAnswer(value) }
    answer.Follow(value)
    return answer
}
