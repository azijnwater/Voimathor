package fi.voima.thor.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import fi.voima.thor.R

/** Colour tokens. The look follows Cocoon, the Thor's launcher: light glassy surfaces, blue accent. See docs/UI_SPEC.md. */
object Voima {
    val Surface = Color(0xFFE4E5EA)
    val Raised = Color(0xFFF8F9FB)
    val Sunken = Color(0xFFD6D8DE)
    val Border = Color(0xFFC6C9D0)
    val Text = Color(0xFF1B1C20)
    val Muted = Color(0xFF5A5E66)
    /** Rings, icons, outlines, selected text. */
    val Accent = Color(0xFF4A8FF0)
    /** Filled surfaces that carry white text: about 4.6:1 against [OnAccent], where [Accent] is 3.2:1. */
    val AccentFill = Color(0xFF2F74D8)
    val OnAccent = Color(0xFFFFFFFF)
    val Ok = Color(0xFF2E9E63)
    val Warn = Color(0xFFC48A14)
    val Error = Color(0xFFD24C4C)
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variable(res: Int, weight: Int) =
    Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Nunito = FontFamily(variable(R.font.nunito, 400), variable(R.font.nunito, 600), variable(R.font.nunito, 700), variable(R.font.nunito, 800))
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Mono = FontFamily(variable(R.font.jetbrains_mono, 500), variable(R.font.jetbrains_mono, 600))

object VoimaType {
    val Title = TextStyle(fontFamily = Nunito, fontWeight = FontWeight(800), fontSize = 26.sp, lineHeight = 32.sp, color = Voima.Text)
    val Heading = TextStyle(fontFamily = Nunito, fontWeight = FontWeight(800), fontSize = 18.sp, lineHeight = 23.sp, color = Voima.Text)
    val Body = TextStyle(fontFamily = Nunito, fontWeight = FontWeight(600), fontSize = 15.sp, lineHeight = 20.sp, color = Voima.Text)
    val BodyStrong = Body.copy(fontWeight = FontWeight(800))
    /** Row titles. */
    val RowTitle = Body.copy(fontWeight = FontWeight(800), fontSize = 16.sp, lineHeight = 21.sp)
    val Muted = Body.copy(color = Voima.Muted, fontWeight = FontWeight(700), fontSize = 13.sp, lineHeight = 17.sp)
    /** Section captions above a card. */
    val Caption = Body.copy(color = Voima.Muted, fontWeight = FontWeight(800), fontSize = 14.sp, lineHeight = 18.sp)
    val Label = Body.copy(color = Voima.Muted, fontWeight = FontWeight(800), fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.02.em)
    val Metric = TextStyle(fontFamily = Nunito, fontWeight = FontWeight(800), fontSize = 18.sp, lineHeight = 22.sp, color = Voima.Text, fontFeatureSettings = "tnum")
}

private val scheme: ColorScheme = lightColorScheme(
    primary = Voima.Accent,
    onPrimary = Voima.OnAccent,
    secondary = Voima.Accent,
    onSecondary = Voima.OnAccent,
    background = Voima.Surface,
    onBackground = Voima.Text,
    surface = Voima.Raised,
    onSurface = Voima.Text,
    surfaceVariant = Voima.Sunken,
    onSurfaceVariant = Voima.Muted,
    outline = Voima.Border,
    error = Voima.Error,
)

@Composable
fun VoimaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(bodyLarge = VoimaType.Body, bodyMedium = VoimaType.Body, titleLarge = VoimaType.Title, labelLarge = VoimaType.BodyStrong),
        content = content,
    )
}
