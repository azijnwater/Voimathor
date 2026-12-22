package fi.voima.thor.core

import androidx.annotation.FontRes
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import java.util.concurrent.atomic.AtomicInteger

private val made = AtomicInteger()

/**
 * A bundled variable font for text of [weight], drawn at [axis]. Every font gets its own hair of extra weight, too little
 * to see. Compose loads them all through one paint, and Android ignores axis settings equal to the ones that paint had
 * last: two fonts in a row with the same settings would leave the second at its lightest until the app restarts.
 */
@OptIn(ExperimentalTextApi::class)
fun variableFont(@FontRes res: Int, weight: Int, axis: Int = weight): Font =
    Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.Setting("wght", axis + made.getAndIncrement() * 0.01f)))
