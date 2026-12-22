package fi.voima.thor.ui.components

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

internal val AppIconSize = 32.dp

/** The apps' own icons at row size. A full-size icon is up to 50 times as big, so only the small copy is kept. */
internal object AppIcons {
    private const val MAX_BYTES = 4 * 1024 * 1024

    /** Two at a time: a list of 150 apps asks for all of them at once, and the page is still being built then. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val loader: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val cache = object : LruCache<String, ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.asAndroidBitmap().allocationByteCount
    }

    fun cached(app: String): ImageBitmap? = cache.get(app)

    suspend fun load(context: Context, app: String, px: Int): ImageBitmap? = cached(app) ?: withContext(loader) {
        val pm = context.packageManager
        // An app can be uninstalled while the list is open.
        val icon: Drawable? = runCatching { pm.getApplicationIcon(app) }.getOrNull() ?: pm.defaultActivityIcon
        icon?.toBitmap(px, px)?.asImageBitmap()?.also { cache.put(app, it) }
    }

    fun clear() = cache.evictAll()
}

/** The icon of [app], a package name. Its room is kept while it loads, so nothing moves. */
@Composable
internal fun AppIcon(app: String) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { AppIconSize.roundToPx() }
    var icon by remember(app) { mutableStateOf(AppIcons.cached(app)) }
    if (icon == null) LaunchedEffect(app) { icon = AppIcons.load(context, app, px) }
    Box(Modifier.size(AppIconSize)) { icon?.let { Image(it, contentDescription = null, Modifier.size(AppIconSize)) } }
}
