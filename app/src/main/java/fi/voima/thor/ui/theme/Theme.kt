package fi.voima.thor.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import fi.voima.thor.R
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings

/**
 * One theme's colours. The light look follows Cocoon, the Thor's launcher: light glassy surfaces, blue accent (see
 * docs/UI_SPEC.md). The dark look keeps its blue on neutral dark greys, lightest where a surface sits highest.
 */
@Immutable
class VoimaColors(
    /** The page. */
    val surface: Color,
    /** Cards and dialogs. */
    val raised: Color,
    /** Wells on a card: chip tracks, slider tracks, value pills. */
    val sunken: Color,
    /** A control lifted out of a well: the selected chip, a stepper's value. */
    val lift: Color,
    val border: Color,
    val text: Color,
    val muted: Color,
    /** Rings, icons, outlines, selected text. */
    val accent: Color,
    /** Filled surfaces that carry [onAccent] text. */
    val accentFill: Color,
    val onAccent: Color,
    val ok: Color,
    val warn: Color,
    val error: Color,
    /** Filled danger buttons that carry [onAccent] text. */
    val errorFill: Color,
    val hold: Color,
    val dark: Boolean,
) {
    companion object {
        val Light = VoimaColors(
            surface = Color(0xFFE4E5EA),
            raised = Color(0xFFF8F9FB),
            sunken = Color(0xFFD6D8DE),
            lift = Color(0xFFFFFFFF),
            border = Color(0xFFC6C9D0),
            text = Color(0xFF1B1C20),
            muted = Color(0xFF5A5E66),
            accent = Color(0xFF4A8FF0),
            // About 4.6:1 against white, where the accent is 3.2:1.
            accentFill = Color(0xFF2F74D8),
            onAccent = Color(0xFFFFFFFF),
            ok = Color(0xFF2E9E63),
            warn = Color(0xFFC48A14),
            error = Color(0xFFD24C4C),
            errorFill = Color(0xFFC24141),
            hold = Color(0xFF8B5CF6),
            dark = false,
        )

        val Dark = VoimaColors(
            surface = Color(0xFF181818),
            raised = Color(0xFF232323),
            sunken = Color(0xFF303030),
            lift = Color(0xFF484848),
            border = Color(0xFF505050),
            text = Color(0xFFEDEDED),
            muted = Color(0xFFB8B8B8),
            // The light accent's hue, lighter, so rings and selected text read on every dark surface.
            accent = Color(0xFF6EA8FF),
            accentFill = Color(0xFF2F74D8),
            onAccent = Color(0xFFFFFFFF),
            ok = Color(0xFF5BCB93),
            warn = Color(0xFFE8B04A),
            error = Color(0xFFFF8585),
            errorFill = Color(0xFFC24141),
            hold = Color(0xFFC0A3FF),
            dark = true,
        )
    }
}

val LocalVoimaColors = staticCompositionLocalOf { VoimaColors.Light }

/** The current theme's colour tokens; see [VoimaColors]. */
object Voima {
    val Surface: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.surface
    val Raised: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.raised
    val Sunken: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.sunken
    val Lift: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.lift
    val Border: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.border
    val Text: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.text
    val Muted: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.muted
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.accent
    val AccentFill: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.accentFill
    val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.onAccent
    val Ok: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.ok
    val Warn: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.warn
    val Error: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.error
    val ErrorFill: Color @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.errorFill
    val Dark: Boolean @Composable @ReadOnlyComposable get() = LocalVoimaColors.current.dark
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variable(res: Int, weight: Int) =
    Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Nunito = FontFamily(variable(R.font.nunito, 400), variable(R.font.nunito, 600), variable(R.font.nunito, 700), variable(R.font.nunito, 800))
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Mono = FontFamily(variable(R.font.jetbrains_mono, 500), variable(R.font.jetbrains_mono, 600))

private object Styles {
    val Title = TextStyle(fontFamily = Nunito, fontWeight = FontWeight(800), fontSize = 26.sp, lineHeight = 32.sp)
    val Heading = TextStyle(fontFamily = Nunito, fontWeight = FontWeight(800), fontSize = 18.sp, lineHeight = 23.sp)
    val Body = TextStyle(fontFamily = Nunito, fontWeight = FontWeight(600), fontSize = 15.sp, lineHeight = 20.sp)
    val BodyStrong = Body.copy(fontWeight = FontWeight(800))
    val RowTitle = Body.copy(fontWeight = FontWeight(800), fontSize = 16.sp, lineHeight = 21.sp)
    val Muted = Body.copy(fontWeight = FontWeight(700), fontSize = 13.sp, lineHeight = 17.sp)
    val Caption = Body.copy(fontWeight = FontWeight(800), fontSize = 14.sp, lineHeight = 18.sp)
    val Label = Body.copy(fontWeight = FontWeight(800), fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.02.em)
    val Metric = TextStyle(fontFamily = Nunito, fontWeight = FontWeight(800), fontSize = 18.sp, lineHeight = 22.sp, fontFeatureSettings = "tnum")
}

/** Text styles, in the current theme's text or muted colour. */
object VoimaType {
    val Title: TextStyle @Composable @ReadOnlyComposable get() = Styles.Title.copy(color = Voima.Text)
    val Heading: TextStyle @Composable @ReadOnlyComposable get() = Styles.Heading.copy(color = Voima.Text)
    val Body: TextStyle @Composable @ReadOnlyComposable get() = Styles.Body.copy(color = Voima.Text)
    val BodyStrong: TextStyle @Composable @ReadOnlyComposable get() = Styles.BodyStrong.copy(color = Voima.Text)
    /** Row titles. */
    val RowTitle: TextStyle @Composable @ReadOnlyComposable get() = Styles.RowTitle.copy(color = Voima.Text)
    val Muted: TextStyle @Composable @ReadOnlyComposable get() = Styles.Muted.copy(color = Voima.Muted)
    /** Section captions above a card. */
    val Caption: TextStyle @Composable @ReadOnlyComposable get() = Styles.Caption.copy(color = Voima.Muted)
    val Label: TextStyle @Composable @ReadOnlyComposable get() = Styles.Label.copy(color = Voima.Muted)
    val Metric: TextStyle @Composable @ReadOnlyComposable get() = Styles.Metric.copy(color = Voima.Text)
}

private fun scheme(c: VoimaColors): ColorScheme {
    val base = if (c.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c.accent,
        onPrimary = if (c.dark) c.surface else c.onAccent,
        secondary = c.accent,
        onSecondary = if (c.dark) c.surface else c.onAccent,
        background = c.surface,
        onBackground = c.text,
        surface = c.raised,
        onSurface = c.text,
        surfaceVariant = c.sunken,
        onSurfaceVariant = c.muted,
        outline = c.border,
        error = c.error,
    )
}

private val LightScheme = scheme(VoimaColors.Light)
private val DarkScheme = scheme(VoimaColors.Dark)

/** Whether the app draws dark: the stored [AppTheme], or the system's night mode when locked or following system. */
@Composable
private fun voimaDark(): Boolean {
    val app = LocalContext.current.applicationContext
    val unlocked = runCatching {
        app.getSystemService(android.os.UserManager::class.java)?.isUserUnlocked != false
    }.getOrDefault(false)
    if (!unlocked) return isSystemInDarkTheme()
    val theme = remember(app) { VoimaSettings.get(app).state }.collectAsState().value.appTheme
    return theme.dark(isSystemInDarkTheme())
}

@Composable
fun VoimaTheme(dark: Boolean = voimaDark(), content: @Composable () -> Unit) {
    val colors = if (dark) VoimaColors.Dark else VoimaColors.Light
    CompositionLocalProvider(LocalVoimaColors provides colors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = Typography(bodyLarge = VoimaType.Body, bodyMedium = VoimaType.Body, titleLarge = VoimaType.Title, labelLarge = VoimaType.BodyStrong),
            content = content,
        )
    }
}
