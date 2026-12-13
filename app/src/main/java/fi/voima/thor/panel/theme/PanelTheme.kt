package fi.voima.thor.panel.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import kotlin.math.min
import kotlin.math.roundToInt

/** Persisted theme identifiers for `app_theme_mode`. */
object PanelThemeId {
    const val FOLLOW_SYSTEM: Int = 1
    const val LEGACY_DARK: Int = 2
    const val STOCK_LIGHT: Int = 3
    const val STOCK_DARK: Int = 4

    const val DARK: Int = 101
    const val DARK_OLED: Int = 102
    const val NORSE_FOREST: Int = 103
    const val MJOLNIR_STEEL: Int = 104
    const val VALHALLA_SUNSET: Int = 105
    const val AURORA_BOREALIS: Int = 106
    const val RETRO_PHOSPHOR: Int = 107
    const val ROYAL_ASGARD: Int = 108
    const val NIFLHEIM_DUSK: Int = 109

    const val DEFAULT: Int = STOCK_DARK

    fun supportsCustomAccent(themeId: Int): Boolean =
        themeId == DARK || themeId == DARK_OLED

    fun isStock(themeId: Int): Boolean =
        themeId == FOLLOW_SYSTEM || themeId == LEGACY_DARK || themeId == STOCK_LIGHT || themeId == STOCK_DARK

    /** Maps any panel theme ID to the stock `Settings.System["tcc_theme_mode"]` value. */
    fun toSystemThemeMode(themeId: Int): Int = when (themeId) {
        FOLLOW_SYSTEM -> FOLLOW_SYSTEM
        STOCK_LIGHT -> STOCK_LIGHT
        else -> STOCK_DARK
    }
}

/** Named accent preset swatch offered for custom-accent themes (`101`, `102`). */
data class AccentPreset(
    val name: String,
    val color: Color,
) {
    val argb: Int get() = color.toArgb()
}

/** Vertical gradient colour stop (`fraction` in `0f..1f`). */
data class ColorStop(
    val fraction: Float,
    val color: Color,
)

/** Vertical fill specification: solid [baseColor] with optional overlaid [stops]. */
data class VerticalFillSpec(
    val baseColor: Color,
    val stops: List<ColorStop> = emptyList(),
) {
    val isGradient: Boolean get() = stops.isNotEmpty()
}

/** Telemetry ring gauge arc colours (both opaque base colours and `150/255` alpha arc colours). */
data class RingGaugeColors(
    val cpuBase: Color,
    val gpuBase: Color,
    val pwrBase: Color,
    val ramBase: Color,
    val topDot: Color,
) {
    val cpuArc: Color get() = cpuBase.copy(alpha = RING_ARC_ALPHA)
    val gpuArc: Color get() = gpuBase.copy(alpha = RING_ARC_ALPHA)
    val pwrArc: Color get() = pwrBase.copy(alpha = RING_ARC_ALPHA)
    val ramArc: Color get() = ramBase.copy(alpha = RING_ARC_ALPHA)

    companion object {
        const val RING_ARC_ALPHA_BYTE: Int = 150
        const val RING_ARC_ALPHA: Float = RING_ARC_ALPHA_BYTE / 255f
    }
}

/** Complete resolved colour palette for the Thor bottom-screen panel. */
data class PanelPalette(
    val id: Int,
    val name: String,
    val isDark: Boolean,
    val isStock: Boolean,
    val supportsCustomAccent: Boolean,
    val primaryBackground: Color,
    val panelBackground: Color,
    val panelBackgroundSelected: Color,
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val fourth: Color,
    val fifth: Color,
    val dialogBackground: Color,
    val accent: Color,
    val onAccent: Color,
    val sliderFill: Color,
    val lightning: Color,
    val error: Color,
    val onError: Color,
    val activeTileFill: VerticalFillSpec,
    val activeTileIconTint: Color,
    val inactiveTileIconTint: Color,
    val dimmedSliderFill: Color,
    val fps120Fill: VerticalFillSpec,
    val fps60Fill: VerticalFillSpec,
    val fpsPillText: Color,
    val fanIconTint: Color,
    val ringGaugeColors: RingGaugeColors,
) {
    val recordingBadgeFill: Color get() = PanelThemes.RECORDING_BADGE_FILL
    val recordingBadgeContent: Color get() = PanelThemes.RECORDING_BADGE_CONTENT
    val dialogScrim: Color get() = PanelThemes.DIALOG_SCRIM

    /**
     * Temperature icon tint for [tempCelsius] following the Thor thresholds:
     * `<51°C`, `51–70°C`, `71–85°C`, `>=86°C`.
     */
    fun tempIconTint(tempCelsius: Float): Color = if (isStock) {
        when {
            tempCelsius < 51f -> PanelThemes.STOCK_TEMP_COOL
            tempCelsius < 71f -> PanelThemes.STOCK_TEMP_WARM
            tempCelsius < 86f -> PanelThemes.STOCK_TEMP_HOT
            else -> PanelThemes.STOCK_TEMP_CRITICAL
        }
    } else {
        when {
            tempCelsius < 51f -> secondary
            tempCelsius < 71f -> accent
            tempCelsius < 86f -> error.copy(alpha = 0.85f)
            else -> error
        }
    }
}

/**
 * Exact Thor panel themes, custom palettes, accent presets, gradients, and luminance contrast rules.
 */
object PanelThemes {
    const val ON_ACCENT_LUMINANCE_THRESHOLD: Float = 0.45f

    val DEFAULT_CUSTOM_ACCENT: Color = Color(0xFFCC0000)

    val RECORDING_BADGE_FILL: Color = Color(0xFFE53935)
    val RECORDING_BADGE_CONTENT: Color = Color(0xFFFFFFFF)
    val DIALOG_SCRIM: Color = Color(0x73000000)

    val DIMMED_SLIDER_DARK: Color = Color(0x2EFFFFFF)
    val DIMMED_SLIDER_LIGHT: Color = Color(0x1A000000)

    val STOCK_TEMP_COOL: Color = Color(0xFF818184)
    val STOCK_TEMP_WARM: Color = Color(0xFFF6A6A6)
    val STOCK_TEMP_HOT: Color = Color(0xFFF67474)
    val STOCK_TEMP_CRITICAL: Color = Color(0xFFF64646)
    val STOCK_FAN_TINT: Color = Color(0xFF818184)

    val STOCK_RING_CPU: Color = Color(0xFFEE188C)
    val STOCK_RING_GPU: Color = Color(0xFF70E7FF)
    val STOCK_RING_PWR: Color = Color(0xFFE26E01)
    val STOCK_RING_RAM: Color = Color(0xFF76CA40)

    private val STOCK_DARK_PURPLE_FILL = VerticalFillSpec(
        baseColor = Color(0xFF272727),
        stops = listOf(
            ColorStop(0.0f, Color(0x00000000)),
            ColorStop(0.5f, Color(0x1A9E21BE)),
            ColorStop(1.0f, Color(0x66AB24CE)),
        ),
    )

    private val STOCK_DARK_CYAN_FILL = VerticalFillSpec(
        baseColor = Color(0xFF272727),
        stops = listOf(
            ColorStop(0.0f, Color(0x00000000)),
            ColorStop(0.5f, Color(0x2970E7FF)),
            ColorStop(1.0f, Color(0x6770E7FF)),
        ),
    )

    private val STOCK_LIGHT_120_FILL = VerticalFillSpec(
        baseColor = Color(0xFFD5D5D5),
        stops = listOf(
            ColorStop(0.0f, Color(0x00D11AFF)),
            ColorStop(1.0f, Color(0xFFE066FF)),
        ),
    )

    private val STOCK_LIGHT_60_FILL = VerticalFillSpec(
        baseColor = Color(0xFFD5D5D5),
        stops = listOf(
            ColorStop(0.0f, Color(0x0070E7FF)),
            ColorStop(1.0f, Color(0xFF1BBDDE)),
        ),
    )

    /** The 13 accent presets in exact display order. */
    val ACCENT_PRESETS: List<AccentPreset> = listOf(
        AccentPreset("Crimson", Color(0xFFCC0000)),
        AccentPreset("Red", Color(0xFFFF5252)),
        AccentPreset("Vibrant Orange", Color(0xFFFF760A)),
        AccentPreset("Deep Orange", Color(0xFFFF7043)),
        AccentPreset("Orange", Color(0xFFFFA726)),
        AccentPreset("Amber", Color(0xFFFFCA28)),
        AccentPreset("Green", Color(0xFF66BB6A)),
        AccentPreset("Teal", Color(0xFF26A69A)),
        AccentPreset("Cyan Teal", Color(0xFF03DAC5)),
        AccentPreset("Light Blue", Color(0xFF29B6F6)),
        AccentPreset("Blue", Color(0xFF42A5F5)),
        AccentPreset("Deep Purple", Color(0xFF7E57C2)),
        AccentPreset("Pink", Color(0xFFEC407A)),
    )

    /** Stock Dark (ID 4). */
    val STOCK_DARK: PanelPalette = PanelPalette(
        id = PanelThemeId.STOCK_DARK,
        name = "Dark (Stock)",
        isDark = true,
        isStock = true,
        supportsCustomAccent = false,
        primaryBackground = Color(0xFF000000),
        panelBackground = Color(0xFF161616),
        panelBackgroundSelected = Color(0xFF3A3A3A),
        primary = Color(0xFFFFFFFF),
        secondary = Color(0xFFE0E0E0),
        tertiary = Color(0xFFB0B0B0),
        fourth = Color(0xFF282828),
        fifth = Color(0xFF282828),
        dialogBackground = Color(0xFF1E1E1E),
        accent = Color(0xFF8E84FF),
        onAccent = Color(0xFFFFFFFF),
        sliderFill = Color(0xFFB0B0B0),
        lightning = Color(0xFF03C82E),
        error = Color(0xFFF64646),
        onError = Color(0xFFFFFFFF),
        activeTileFill = STOCK_DARK_PURPLE_FILL,
        activeTileIconTint = Color(0xFFFFFFFF),
        inactiveTileIconTint = Color(0xFFE0E0E0),
        dimmedSliderFill = DIMMED_SLIDER_DARK,
        fps120Fill = STOCK_DARK_PURPLE_FILL,
        fps60Fill = STOCK_DARK_CYAN_FILL,
        fpsPillText = Color(0xFFFFFFFF),
        fanIconTint = STOCK_FAN_TINT,
        ringGaugeColors = RingGaugeColors(
            cpuBase = STOCK_RING_CPU,
            gpuBase = STOCK_RING_GPU,
            pwrBase = STOCK_RING_PWR,
            ramBase = STOCK_RING_RAM,
            topDot = Color(0xFFFFFFFF),
        ),
    )

    /** Stock Light (ID 3). */
    val STOCK_LIGHT: PanelPalette = PanelPalette(
        id = PanelThemeId.STOCK_LIGHT,
        name = "Light (Stock)",
        isDark = false,
        isStock = true,
        supportsCustomAccent = false,
        primaryBackground = Color(0xFFDEDBDB),
        panelBackground = Color(0xFFE7E5E5),
        panelBackgroundSelected = Color(0xFFD5D5D5),
        primary = Color(0xFF434343),
        secondary = Color(0xFF787777),
        tertiary = Color(0xFFD0D0D0),
        fourth = Color(0xFFEBEBEB),
        fifth = Color(0xFFFDFDFD),
        dialogBackground = Color(0xFFE7E7E7),
        accent = Color(0xFF8E84FF),
        onAccent = Color(0xFFFFFFFF),
        sliderFill = Color(0xFFD0D0D0),
        lightning = Color(0xFF04AD29),
        error = Color(0xFFF64646),
        onError = Color(0xFFFFFFFF),
        activeTileFill = VerticalFillSpec(baseColor = Color(0xFFD0D0D0)),
        activeTileIconTint = Color(0xFF434343),
        inactiveTileIconTint = Color(0xFF787777),
        dimmedSliderFill = DIMMED_SLIDER_LIGHT,
        fps120Fill = STOCK_LIGHT_120_FILL,
        fps60Fill = STOCK_LIGHT_60_FILL,
        fpsPillText = Color(0xFFFFFFFF),
        fanIconTint = STOCK_FAN_TINT,
        ringGaugeColors = RingGaugeColors(
            cpuBase = STOCK_RING_CPU,
            gpuBase = STOCK_RING_GPU,
            pwrBase = STOCK_RING_PWR,
            ramBase = STOCK_RING_RAM,
            topDot = Color(0xFF434343),
        ),
    )

    /**
     * Auto-contrasting foreground colour on [accent]: uses [darkBackground] when
     * `accent.luminance() > 0.45f`, otherwise opaque white `#FFFFFFFF`.
     */
    fun onAccentFor(accent: Color, darkBackground: Color): Color =
        if (accent.luminance() > ON_ACCENT_LUMINANCE_THRESHOLD) darkBackground else Color(0xFFFFFFFF)

    /**
     * Resolves a [PanelPalette] for [themeId], Android night-mode state [systemDark], and optional
     * [customAccentArgb] (applied only for themes `101` and `102`).
     */
    fun resolve(
        themeId: Int,
        systemDark: Boolean = true,
        customAccentArgb: Int? = null,
    ): PanelPalette {
        val customAccent = customAccentArgb?.let { Color(it or 0xFF000000.toInt()) } ?: DEFAULT_CUSTOM_ACCENT
        return when (themeId) {
            PanelThemeId.FOLLOW_SYSTEM -> if (systemDark) STOCK_DARK else STOCK_LIGHT
            PanelThemeId.LEGACY_DARK, PanelThemeId.STOCK_DARK -> STOCK_DARK
            PanelThemeId.STOCK_LIGHT -> STOCK_LIGHT
            PanelThemeId.DARK -> customPalette(
                id = PanelThemeId.DARK,
                name = "Dark",
                supportsCustomAccent = true,
                primaryBackground = Color(0xFF121212),
                panelBackground = Color(0xFF1C1C1E),
                fourth = Color(0xFF2C2C2E),
                panelBackgroundSelected = Color(0xFF48484A),
                primary = Color(0xFFFFFFFF),
                secondary = Color(0xFFA4A4A6),
                accent = customAccent,
                onAccent = null,
                error = Color(0xFFCF6679),
            )
            PanelThemeId.DARK_OLED -> customPalette(
                id = PanelThemeId.DARK_OLED,
                name = "Dark OLED",
                supportsCustomAccent = true,
                primaryBackground = Color(0xFF000000),
                panelBackground = Color(0xFF161618),
                fourth = Color(0xFF26262A),
                panelBackgroundSelected = Color(0xFF323235),
                primary = Color(0xFFE3E3E8),
                secondary = Color(0xFF919195),
                accent = customAccent,
                onAccent = null,
                error = Color(0xFFCF6679),
            )
            PanelThemeId.NORSE_FOREST -> customPalette(
                id = PanelThemeId.NORSE_FOREST,
                name = "Norse Forest",
                supportsCustomAccent = false,
                primaryBackground = Color(0xFF040C08),
                panelBackground = Color(0xFF06140C),
                fourth = Color(0xFF0B2015),
                panelBackgroundSelected = Color(0xFF102B1D),
                primary = Color(0xFFE2EBE5),
                secondary = Color(0xFF7BA68C),
                accent = Color(0xFFE5B842),
                onAccent = Color(0xFF040C08),
                error = Color(0xFFD94336),
            )
            PanelThemeId.MJOLNIR_STEEL -> customPalette(
                id = PanelThemeId.MJOLNIR_STEEL,
                name = "Mjölnir Steel",
                supportsCustomAccent = false,
                primaryBackground = Color(0xFF101418),
                panelBackground = Color(0xFF161E26),
                fourth = Color(0xFF1F2B36),
                panelBackgroundSelected = Color(0xFF2A3A48),
                primary = Color(0xFFE2EBF2),
                secondary = Color(0xFF8FA3B5),
                accent = Color(0xFF00E5FF),
                onAccent = Color(0xFF101418),
                error = Color(0xFFE53935),
            )
            PanelThemeId.VALHALLA_SUNSET -> customPalette(
                id = PanelThemeId.VALHALLA_SUNSET,
                name = "Valhalla Sunset",
                supportsCustomAccent = false,
                primaryBackground = Color(0xFF140E0A),
                panelBackground = Color(0xFF1E1610),
                fourth = Color(0xFF2B2018),
                panelBackgroundSelected = Color(0xFF3B2C21),
                primary = Color(0xFFF4E8D1),
                secondary = Color(0xFFBCAAA4),
                accent = Color(0xFFFFA726),
                onAccent = Color(0xFF140E0A),
                error = Color(0xFFD84315),
            )
            PanelThemeId.AURORA_BOREALIS -> customPalette(
                id = PanelThemeId.AURORA_BOREALIS,
                name = "Aurora Borealis",
                supportsCustomAccent = false,
                primaryBackground = Color(0xFF0A0A14),
                panelBackground = Color(0xFF121222),
                fourth = Color(0xFF1B1B32),
                panelBackgroundSelected = Color(0xFF262645),
                primary = Color(0xFFE6E6FA),
                secondary = Color(0xFF9FA8DA),
                accent = Color(0xFF00F5D4),
                onAccent = Color(0xFF0A0A14),
                error = Color(0xFFFF5252),
            )
            PanelThemeId.RETRO_PHOSPHOR -> customPalette(
                id = PanelThemeId.RETRO_PHOSPHOR,
                name = "Retro Phosphor",
                supportsCustomAccent = false,
                primaryBackground = Color(0xFF141712),
                panelBackground = Color(0xFF1C2219),
                fourth = Color(0xFF263022),
                panelBackgroundSelected = Color(0xFF33402E),
                primary = Color(0xFFC0D890),
                secondary = Color(0xFF708850),
                accent = Color(0xFF8BAC0F),
                onAccent = Color(0xFF141712),
                error = Color(0xFFE57373),
            )
            PanelThemeId.ROYAL_ASGARD -> customPalette(
                id = PanelThemeId.ROYAL_ASGARD,
                name = "Royal Asgard",
                supportsCustomAccent = false,
                primaryBackground = Color(0xFF000000),
                panelBackground = Color(0xFF12110E),
                fourth = Color(0xFF1C1A16),
                panelBackgroundSelected = Color(0xFF2A2721),
                primary = Color(0xFFF7F3E9),
                secondary = Color(0xFFC5BCA8),
                accent = Color(0xFFFFD700),
                onAccent = Color(0xFF000000),
                error = Color(0xFFD32F2F),
            )
            PanelThemeId.NIFLHEIM_DUSK -> customPalette(
                id = PanelThemeId.NIFLHEIM_DUSK,
                name = "Niflheim Dusk",
                supportsCustomAccent = false,
                primaryBackground = Color(0xFF181926),
                panelBackground = Color(0xFF24273A),
                fourth = Color(0xFF363A4F),
                panelBackgroundSelected = Color(0xFF494D64),
                primary = Color(0xFFCAD3F5),
                secondary = Color(0xFFA5ADCB),
                accent = Color(0xFFC6A0F6),
                onAccent = Color(0xFF181926),
                error = Color(0xFFED8796),
                onError = Color(0xFF181926),
            )
            else -> STOCK_DARK
        }
    }

    /** Ordered list of all 9 custom dark palette IDs (`101..109`). */
    val CUSTOM_THEME_IDS: List<Int> = listOf(
        PanelThemeId.DARK,
        PanelThemeId.DARK_OLED,
        PanelThemeId.NORSE_FOREST,
        PanelThemeId.MJOLNIR_STEEL,
        PanelThemeId.VALHALLA_SUNSET,
        PanelThemeId.AURORA_BOREALIS,
        PanelThemeId.RETRO_PHOSPHOR,
        PanelThemeId.ROYAL_ASGARD,
        PanelThemeId.NIFLHEIM_DUSK,
    )

    private fun customPalette(
        id: Int,
        name: String,
        supportsCustomAccent: Boolean,
        primaryBackground: Color,
        panelBackground: Color,
        fourth: Color,
        panelBackgroundSelected: Color,
        primary: Color,
        secondary: Color,
        accent: Color,
        onAccent: Color?,
        error: Color,
        onError: Color = Color(0xFFFFFFFF),
    ): PanelPalette {
        val resolvedOnAccent = onAccent ?: onAccentFor(accent, primaryBackground)
        val solidAccent = VerticalFillSpec(baseColor = accent)
        return PanelPalette(
            id = id,
            name = name,
            isDark = true,
            isStock = false,
            supportsCustomAccent = supportsCustomAccent,
            primaryBackground = primaryBackground,
            panelBackground = panelBackground,
            panelBackgroundSelected = panelBackgroundSelected,
            primary = primary,
            secondary = secondary,
            tertiary = secondary,
            fourth = fourth,
            fifth = fourth,
            dialogBackground = fourth,
            accent = accent,
            onAccent = resolvedOnAccent,
            sliderFill = accent,
            lightning = accent,
            error = error,
            onError = onError,
            activeTileFill = solidAccent,
            activeTileIconTint = resolvedOnAccent,
            inactiveTileIconTint = secondary,
            dimmedSliderFill = DIMMED_SLIDER_DARK,
            fps120Fill = solidAccent,
            fps60Fill = solidAccent,
            fpsPillText = resolvedOnAccent,
            fanIconTint = secondary,
            ringGaugeColors = RingGaugeColors(
                cpuBase = accent,
                gpuBase = accent,
                pwrBase = accent,
                ramBase = accent,
                topDot = primary,
            ),
        )
    }
}

/**
 * Canonical 720-dp virtual coordinate space and Thor 369-dpi conversion helpers.
 *
 * On the Thor bottom screen (1240 × 1080 px @ 369 dpi):
 * - [normalizedDensity] = `1080 / 720 = 1.5` px per canonical dp
 * - [THOR_DP_TO_CANONICAL] = `369 / 240 = 1.5375` canonical dp per raw Thor dp
 * - `1.5375 × 1.5 = 2.30625` physical px per raw Thor dp (exact, zero rounding drift)
 */
object ThorMetrics {
    const val CANONICAL_SHORT_SIDE_DP: Float = 720f
    const val MIN_NORMALIZED_DENSITY: Float = 0.5f
    const val THOR_DPI: Float = 369f
    const val THOR_DP_TO_CANONICAL: Float = 369f / 240f
    const val THOR_DP_TO_PX: Float = 369f / 160f
    const val MAX_CONTENT_WIDTH_ASPECT: Float = 1.45f

    const val THOR_BOTTOM_WIDTH_PX: Int = 1240
    const val THOR_BOTTOM_HEIGHT_PX: Int = 1080

    /** Normalized density `min(widthPx, heightPx) / 720`, clamped to at least `0.5`. */
    fun normalizedDensity(widthPx: Int, heightPx: Int): Float =
        (min(widthPx, heightPx) / CANONICAL_SHORT_SIDE_DP).coerceAtLeast(MIN_NORMALIZED_DENSITY)

    /** Converts raw Thor design dp (at 369 dpi) into canonical 720-dp units (`× 1.5375`). */
    fun thorDpToCanonical(thorDp: Float): Float = thorDp * THOR_DP_TO_CANONICAL

    /** Converts canonical 720-dp units back into raw Thor design dp (`÷ 1.5375`). */
    fun canonicalToThorDp(canonicalDp: Float): Float = canonicalDp / THOR_DP_TO_CANONICAL

    /** Converts raw Thor design dp directly to physical pixels for [normalizedDensity]. */
    fun thorDpToPx(thorDp: Float, normalizedDensity: Float): Float =
        thorDp * THOR_DP_TO_CANONICAL * normalizedDensity

    /** Maximum content width in canonical dp (`viewportHeightDp × 1.45`). */
    fun maxContentWidthCanonicalDp(viewportHeightDp: Float = CANONICAL_SHORT_SIDE_DP): Float =
        viewportHeightDp * MAX_CONTENT_WIDTH_ASPECT

    /** Alpha `(100 - transparencyPercent) / 100f` for backdrop or card surfaces. */
    fun surfaceAlpha(transparencyPercent: Int): Float =
        (100 - transparencyPercent.coerceIn(0, 100)) / 100f

    /**
     * Effective SurfaceFlinger `blurBehindRadius` in pixels.
     * Blur is active only when both [backgroundTransparencyPercent] and [blurPercent] are `> 0`.
     */
    fun effectiveBlurRadiusPx(
        blurPercent: Int,
        backgroundTransparencyPercent: Int,
        normalizedDensity: Float,
    ): Int {
        val bgTrans = backgroundTransparencyPercent.coerceIn(0, 100)
        val blur = blurPercent.coerceIn(0, 100)
        if (bgTrans == 0 || blur == 0) return 0
        return (blur * normalizedDensity).roundToInt().coerceAtLeast(1)
    }
}
