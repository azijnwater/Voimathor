package fi.voima.thor.panel.theme

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import kotlin.math.min
import kotlin.math.roundToInt

/** Persisted theme identifiers for `app_theme_mode` (also written to backups, so ids never change meaning). */
object PanelThemeId {
    const val FOLLOW_SYSTEM: Int = 1
    /** Retired alias of [STOCK_DARK]; [migrate] rewrites it. */
    const val LEGACY_DARK: Int = 2
    const val STOCK_LIGHT: Int = 3
    const val STOCK_DARK: Int = 4

    const val DARK: Int = 101
    const val DARK_OLED: Int = 102
    const val FOREST: Int = 103
    const val STEEL: Int = 104
    const val SUNSET: Int = 105
    const val AURORA: Int = 106
    const val PHOSPHOR: Int = 107
    const val GOLD: Int = 108
    const val DUSK: Int = 109
    /** Retired: "Pure Black OLED", merged into the true-black [DARK_OLED]; [migrate] rewrites it. */
    const val PURE_OLED: Int = 110
    const val VOIMATHOR: Int = 111
    const val SAKURA: Int = 112
    const val ARCADE: Int = 113
    const val PAPER: Int = 114
    const val SAND: Int = 115
    /** The player's own colours: [CustomThemeColors] plus the custom accent. */
    const val CUSTOM: Int = 116
    /** Everything from one colour the player picked: [CustomThemeColors.tint]. */
    const val ONE_COLOUR: Int = 117

    const val DEFAULT: Int = STOCK_DARK

    /** Stored ids of retired themes, mapped to their closest surviving theme. */
    val RETIRED: Map<Int, Int> = mapOf(
        LEGACY_DARK to STOCK_DARK,
        PURE_OLED to DARK_OLED,
    )

    /** Rewrites a stored theme id to one the picker offers: retired ids to their replacement, unknown ids to [DEFAULT]. */
    fun migrate(stored: Int): Int = RETIRED[stored] ?: stored.takeIf { it in PanelThemes.ALL_THEME_IDS } ?: DEFAULT

    fun supportsCustomAccent(themeId: Int): Boolean = themeId == DARK || themeId == DARK_OLED || themeId == CUSTOM

    fun isStock(themeId: Int): Boolean =
        themeId == FOLLOW_SYSTEM || themeId == LEGACY_DARK || themeId == STOCK_LIGHT || themeId == STOCK_DARK

    /** Maps any panel theme ID to the stock `Settings.System["tcc_theme_mode"]` value. */
    fun toSystemThemeMode(themeId: Int, customColors: CustomThemeColors = CustomThemeColors.DEFAULT): Int = when (val id = migrate(themeId)) {
        FOLLOW_SYSTEM -> FOLLOW_SYSTEM
        else -> if (PanelThemes.resolve(id, customColors = customColors).isDark) STOCK_DARK else STOCK_LIGHT
    }
}

/** A named accent colour. */
data class AccentPreset(
    @StringRes private val nameRes: Int,
    val color: Color,
) {
    val name: String get() = str(nameRes)
    val argb: Int get() = color.toArgb()
}

/** The player's own colours as ARGB: the Custom theme's three, used as picked, and the [tint] One color makes a whole theme from. */
data class CustomThemeColors(val background: Int, val card: Int, val text: Int, val tint: Int = 0xFF2F74D8.toInt()) {
    companion object {
        val DEFAULT = CustomThemeColors(
            background = 0xFF121214.toInt(),
            card = 0xFF1E1E21.toInt(),
            text = 0xFFFFFFFF.toInt(),
        )
    }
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

    companion object {
        const val RING_ARC_ALPHA_BYTE: Int = 150
        const val RING_ARC_ALPHA: Float = RING_ARC_ALPHA_BYTE / 255f
    }
}

/** Complete resolved colour palette for the Thor bottom-screen panel. */
data class PanelPalette(
    val id: Int,
    @StringRes private val nameRes: Int,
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
    /** The accent as text on the panel. */
    val accentInk: Color = accent,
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
    val cardBorder: Color? = null,
) {
    val name: String get() = str(nameRes)

    /**
     * This palette for words drawn straight on [primaryBackground], such as the status bar. Only a Custom theme whose
     * cards and background differ in lightness needs other text there; every other theme returns itself.
     */
    fun onBackground(): PanelPalette {
        if (listOf(primary, secondary).all { PanelThemes.contrast(it, primaryBackground) >= PanelThemes.MIN_TEXT_CONTRAST }) return this
        val text = PanelThemes.readableText(primary, primaryBackground)
        val muted = PanelThemes.mutedText(text, primaryBackground)
        return copy(primary = text, secondary = muted, tertiary = muted, isDark = primaryBackground.luminance() < 0.2f)
    }

    val recordingBadgeFill: Color get() = PanelThemes.RECORDING_BADGE_FILL
    val recordingBadgeContent: Color get() = PanelThemes.RECORDING_BADGE_CONTENT
    val dialogScrim: Color get() = PanelThemes.DIALOG_SCRIM

    /**
     * Temperature icon tint for the panel's CPU reading (`cpu-0-1`, a little core that reads a few degrees under the hottest core):
     * neutral under 75°C, then warmer steps: amber from 75°C, orange from 85°C (heavy 3D play), red from 95°C, close to the
     * fan safety floors (80% at 98°C, 100% at 102°C on the hottest core). The stock style keeps AYN's pink-to-red steps on
     * the same thresholds.
     */
    fun tempIconTint(tempCelsius: Float): Color = if (isStock) {
        when {
            tempCelsius < TEMP_WARM_C -> PanelThemes.STOCK_TEMP_COOL
            tempCelsius < TEMP_HOT_C -> PanelThemes.STOCK_TEMP_WARM
            tempCelsius < TEMP_CRITICAL_C -> PanelThemes.STOCK_TEMP_HOT
            else -> PanelThemes.STOCK_TEMP_CRITICAL
        }
    } else {
        when {
            tempCelsius < TEMP_WARM_C -> secondary
            tempCelsius < TEMP_HOT_C -> PanelThemes.TEMP_WARM
            tempCelsius < TEMP_CRITICAL_C -> PanelThemes.TEMP_HOT
            else -> error
        }
    }

    companion object {
        const val TEMP_WARM_C = 75f
        const val TEMP_HOT_C = 85f
        const val TEMP_CRITICAL_C = 95f
    }
}

/**
 * Exact Thor panel themes, custom palettes, accent presets, gradients, and luminance contrast rules.
 */
object PanelThemes {

    /** Voimathor's fill blue; white on it is 4.6:1. */
    val DEFAULT_CUSTOM_ACCENT: Color = Color(0xFF2F74D8)

    val RECORDING_BADGE_FILL: Color = Color(0xFFE53935)
    val RECORDING_BADGE_CONTENT: Color = Color(0xFFFFFFFF)
    val DIALOG_SCRIM: Color = Color(0x73000000)

    val DIMMED_SLIDER_DARK: Color = Color(0x2EFFFFFF)
    val DIMMED_SLIDER_LIGHT: Color = Color(0x1A000000)

    /** Voima-style TEMP icon steps from 75°C and 85°C; red from 95°C uses the palette's error colour. */
    val TEMP_WARM: Color = Color(0xFFF5A623)
    val TEMP_HOT: Color = Color(0xFFF2711C)

    val STOCK_TEMP_COOL: Color = Color(0xFF818184)
    val STOCK_TEMP_WARM: Color = Color(0xFFF6A6A6)
    val STOCK_TEMP_HOT: Color = Color(0xFFF67474)
    val STOCK_TEMP_CRITICAL: Color = Color(0xFFF64646)
    val STOCK_FAN_TINT: Color = Color(0xFF818184)

    val STOCK_RING_CPU: Color = Color(0xFFEE188C)
    val STOCK_RING_GPU: Color = Color(0xFF70E7FF)
    val STOCK_RING_PWR: Color = Color(0xFFE26E01)
    val STOCK_RING_RAM: Color = Color(0xFF76CA40)

    /** AYN's #8E84FF is 3.1:1 under white text; this shade of it is 4.5:1. */
    private val STOCK_ACCENT = Color(0xFF726ACD)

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

    /** Accent presets for Dark and Dark OLED, in display order. */
    val ACCENT_PRESETS: List<AccentPreset> = listOf(
        AccentPreset(R.string.voimathor_blue, Color(0xFF2F74D8)),
        AccentPreset(R.string.crimson, Color(0xFFCC0000)),
        AccentPreset(R.string.red, Color(0xFFFF5252)),
        AccentPreset(R.string.vibrant_orange, Color(0xFFFF760A)),
        AccentPreset(R.string.deep_orange, Color(0xFFFF7043)),
        AccentPreset(R.string.orange, Color(0xFFFFA726)),
        AccentPreset(R.string.amber, Color(0xFFFFCA28)),
        AccentPreset(R.string.green, Color(0xFF66BB6A)),
        AccentPreset(R.string.teal, Color(0xFF26A69A)),
        AccentPreset(R.string.cyan_teal, Color(0xFF03DAC5)),
        AccentPreset(R.string.light_blue, Color(0xFF29B6F6)),
        AccentPreset(R.string.blue, Color(0xFF42A5F5)),
        AccentPreset(R.string.deep_purple, Color(0xFF7E57C2)),
        AccentPreset(R.string.pink, Color(0xFFEC407A)),
    )

    /** WCAG AA for body text, which every theme's primary and secondary text meets on its cards. */
    const val MIN_TEXT_CONTRAST: Float = 4.5f

    /** [text] when it reads on [card], else white or ink, whichever reads better. */
    fun readableText(text: Color, card: Color): Color =
        if (contrast(text, card) >= MIN_TEXT_CONTRAST) text else listOf(Color.White, INK).maxBy { contrast(it, card) }

    /** [text] eased toward [surface] as far as it still reads there, for secondary words. */
    fun mutedText(text: Color, surface: Color): Color =
        listOf(0.4f, 0.3f, 0.2f, 0.1f).map { lerp(text, surface, it) }.firstOrNull { contrast(it, surface) >= MIN_TEXT_CONTRAST } ?: text

    private val INK = Color(0xFF141414)

    /** Stock Dark (ID 4). */
    val STOCK_DARK: PanelPalette = PanelPalette(
        id = PanelThemeId.STOCK_DARK,
        nameRes = R.string.dark_stock,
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
        accent = STOCK_ACCENT,
        accentInk = Color(0xFF8E84FF),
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
        nameRes = R.string.light_stock,
        isDark = false,
        isStock = true,
        supportsCustomAccent = false,
        primaryBackground = Color(0xFFDEDBDB),
        panelBackground = Color(0xFFE7E5E5),
        panelBackgroundSelected = Color(0xFFD5D5D5),
        primary = Color(0xFF434343),
        // AYN's #787777 is 3.9:1 on the cards; this keeps the stock look at 5.2:1.
        secondary = Color(0xFF5E5D5D),
        tertiary = Color(0xFFD0D0D0),
        fourth = Color(0xFFEBEBEB),
        fifth = Color(0xFFFDFDFD),
        dialogBackground = Color(0xFFE7E7E7),
        accent = STOCK_ACCENT,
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

    /** WCAG contrast ratio between two opaque colours. */
    fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    /** Foreground on [accent]: white where it reads, otherwise white or [darkBackground], whichever reads better. */
    fun onAccentFor(accent: Color, darkBackground: Color): Color {
        val white = Color(0xFFFFFFFF)
        val onWhite = contrast(white, accent)
        return if (onWhite < MIN_TEXT_CONTRAST && contrast(darkBackground, accent) > onWhite) darkBackground else white
    }

    /** [palette] with another accent, for the keyboard: only what the keyboard draws follows it. */
    fun withAccent(palette: PanelPalette, accent: Color): PanelPalette = palette.copy(accent = accent, onAccent = onAccentFor(accent, INK))

    /**
     * Resolves a [PanelPalette] for [themeId] (migrated first, see [PanelThemeId.migrate]), Android night-mode state
     * [systemDark], and optional [customAccentArgb] (applied only where [PanelThemeId.supportsCustomAccent]).
     */
    fun resolve(
        themeId: Int,
        systemDark: Boolean = true,
        customAccentArgb: Int? = null,
        customColors: CustomThemeColors = CustomThemeColors.DEFAULT,
    ): PanelPalette {
        val customAccent = customAccentArgb?.let { Color(it or 0xFF000000.toInt()) } ?: DEFAULT_CUSTOM_ACCENT
        return when (PanelThemeId.RETIRED[themeId] ?: themeId) {
            PanelThemeId.FOLLOW_SYSTEM -> if (systemDark) STOCK_DARK else STOCK_LIGHT
            PanelThemeId.STOCK_DARK -> STOCK_DARK
            PanelThemeId.STOCK_LIGHT -> STOCK_LIGHT
            PanelThemeId.VOIMATHOR -> VOIMATHOR_PALETTE
            PanelThemeId.CUSTOM -> customTheme(customColors, customAccent)
            PanelThemeId.ONE_COLOUR -> oneColour(Color(customColors.tint))
            PanelThemeId.DARK -> customPalette(
                id = PanelThemeId.DARK,
                nameRes = R.string.dark,
                supportsCustomAccent = true,
                primaryBackground = Color(0xFF121214),
                panelBackground = Color(0xFF1E1E21),
                fourth = Color(0xFF2C2C30),
                panelBackgroundSelected = Color(0xFF45454A),
                primary = Color(0xFFFFFFFF),
                secondary = Color(0xFFA8A8AD),
                accent = customAccent,
                error = Color(0xFFFF6B7A),
            )
            PanelThemeId.DARK_OLED -> customPalette(
                id = PanelThemeId.DARK_OLED,
                nameRes = R.string.dark_oled,
                supportsCustomAccent = true,
                primaryBackground = Color(0xFF000000),
                panelBackground = Color(0xFF000000),
                fourth = Color(0xFF121216),
                panelBackgroundSelected = Color(0xFF1C1F26),
                primary = Color(0xFFE8E8ED),
                secondary = Color(0xFF9A9CA6),
                accent = customAccent,
                error = Color(0xFFFF6B7A),
                dialogBackground = Color(0xFF15161A),
                cardBorder = Color(0xFF262A33),
            )
            PanelThemeId.FOREST -> customPalette(
                id = PanelThemeId.FOREST,
                nameRes = R.string.forest,
                primaryBackground = Color(0xFF0E2419),
                panelBackground = Color(0xFF163526),
                fourth = Color(0xFF1F4733),
                panelBackgroundSelected = Color(0xFF2A5A41),
                primary = Color(0xFFE6F2EA),
                secondary = Color(0xFF9CC4AC),
                accent = Color(0xFF8FE3A6),
                error = Color(0xFFFF8A80),
            )
            PanelThemeId.STEEL -> customPalette(
                id = PanelThemeId.STEEL,
                nameRes = R.string.steel,
                primaryBackground = Color(0xFF2A3038),
                panelBackground = Color(0xFF38404A),
                fourth = Color(0xFF47505C),
                panelBackgroundSelected = Color(0xFF56606E),
                primary = Color(0xFFF1F4F7),
                secondary = Color(0xFFBAC3CD),
                accent = Color(0xFF9CD3FF),
                error = Color(0xFFFF8A80),
            )
            PanelThemeId.SUNSET -> customPalette(
                id = PanelThemeId.SUNSET,
                nameRes = R.string.sunset,
                primaryBackground = Color(0xFF2B1222),
                panelBackground = Color(0xFF3E1B30),
                fourth = Color(0xFF522540),
                panelBackgroundSelected = Color(0xFF66304F),
                primary = Color(0xFFFFEDE5),
                secondary = Color(0xFFE0B2B8),
                accent = Color(0xFFFF8C5A),
                error = Color(0xFFFF5C7A),
            )
            PanelThemeId.AURORA -> customPalette(
                id = PanelThemeId.AURORA,
                nameRes = R.string.aurora,
                primaryBackground = Color(0xFF071A2B),
                panelBackground = Color(0xFF0C2740),
                fourth = Color(0xFF123555),
                panelBackgroundSelected = Color(0xFF1A456B),
                primary = Color(0xFFE4F3FF),
                secondary = Color(0xFF93B8D6),
                accent = Color(0xFF3EF0B4),
                error = Color(0xFFFF6B81),
            )
            PanelThemeId.PHOSPHOR -> customPalette(
                id = PanelThemeId.PHOSPHOR,
                nameRes = R.string.phosphor,
                primaryBackground = Color(0xFF050805),
                panelBackground = Color(0xFF0B110B),
                fourth = Color(0xFF142014),
                panelBackgroundSelected = Color(0xFF1D2E1D),
                primary = Color(0xFFD8E6D3),
                secondary = Color(0xFF9AA89A),
                accent = Color(0xFF7CFF4F),
                error = Color(0xFFFF6E6E),
            )
            PanelThemeId.GOLD -> customPalette(
                id = PanelThemeId.GOLD,
                nameRes = R.string.gold,
                primaryBackground = Color(0xFF17120A),
                panelBackground = Color(0xFF251C0E),
                fourth = Color(0xFF342814),
                panelBackgroundSelected = Color(0xFF45361C),
                primary = Color(0xFFF7EFDD),
                secondary = Color(0xFFC9B48A),
                accent = Color(0xFFF2B630),
                error = Color(0xFFFF6E5E),
            )
            PanelThemeId.DUSK -> customPalette(
                id = PanelThemeId.DUSK,
                nameRes = R.string.dusk,
                primaryBackground = Color(0xFF181926),
                panelBackground = Color(0xFF24273A),
                fourth = Color(0xFF363A4F),
                panelBackgroundSelected = Color(0xFF494D64),
                primary = Color(0xFFCAD3F5),
                secondary = Color(0xFFA5ADCB),
                accent = Color(0xFFC6A0F6),
                error = Color(0xFFED8796),
            )
            PanelThemeId.SAKURA -> customPalette(
                id = PanelThemeId.SAKURA,
                nameRes = R.string.sakura,
                primaryBackground = Color(0xFFF6E4EA),
                panelBackground = Color(0xFFFFF7F9),
                fourth = Color(0xFFF0D5DE),
                panelBackgroundSelected = Color(0xFFFBE3EA),
                primary = Color(0xFF3A1E28),
                secondary = Color(0xFF7A4B5A),
                accent = Color(0xFFC2255C),
                error = Color(0xFFB3261E),
            )
            PanelThemeId.ARCADE -> customPalette(
                id = PanelThemeId.ARCADE,
                nameRes = R.string.arcade,
                primaryBackground = Color(0xFF140A26),
                panelBackground = Color(0xFF21103D),
                fourth = Color(0xFF2E1752),
                panelBackgroundSelected = Color(0xFF3D1F6B),
                primary = Color(0xFFF5EDFF),
                secondary = Color(0xFFC3A9E8),
                accent = Color(0xFFFF4FB0),
                error = Color(0xFFFFD23F),
            )
            PanelThemeId.PAPER -> customPalette(
                id = PanelThemeId.PAPER,
                nameRes = R.string.paper,
                primaryBackground = Color(0xFFE8E8E6),
                panelBackground = Color(0xFFFAFAF8),
                fourth = Color(0xFFE0E0DD),
                panelBackgroundSelected = Color(0xFFEFEFEC),
                primary = Color(0xFF141414),
                secondary = Color(0xFF55554F),
                accent = Color(0xFF1F1F1F),
                error = Color(0xFFC62828),
            )
            PanelThemeId.SAND -> customPalette(
                id = PanelThemeId.SAND,
                nameRes = R.string.sand,
                primaryBackground = Color(0xFFEAE0CC),
                panelBackground = Color(0xFFFAF5EA),
                fourth = Color(0xFFE6DAC2),
                panelBackgroundSelected = Color(0xFFF2E8D3),
                primary = Color(0xFF2B2416),
                secondary = Color(0xFF6B5D41),
                accent = Color(0xFFA0522D),
                error = Color(0xFFB3261E),
            )
            else -> STOCK_DARK
        }
    }

    /** Voimathor light palette (ID 111), matching the main app's surface and accent tokens. */
    private val VOIMATHOR_PALETTE: PanelPalette = PanelPalette(
        id = PanelThemeId.VOIMATHOR,
        nameRes = R.string.voimathor,
        isDark = false,
        isStock = false,
        supportsCustomAccent = false,
        primaryBackground = Color(0xFFE4E5EA),
        panelBackground = Color(0xFFF8F9FB),
        panelBackgroundSelected = Color(0xFFE8EEF8),
        primary = Color(0xFF1B1C20),
        secondary = Color(0xFF5A5E66),
        tertiary = Color(0xFF5A5E66),
        fourth = Color(0xFFE4E5EA),
        fifth = Color(0xFFE4E5EA),
        dialogBackground = Color(0xFFF8F9FB),
        // Fills behind white use the app's fill blue (4.6:1); the gauge rings keep the lighter #4A8FF0.
        accent = Color(0xFF2F74D8),
        onAccent = Color(0xFFFFFFFF),
        sliderFill = Color(0xFF2F74D8),
        lightning = Color(0xFF2E9E63),
        error = Color(0xFFD24C4C),
        onError = Color(0xFFFFFFFF),
        activeTileFill = VerticalFillSpec(baseColor = Color(0xFF2F74D8)),
        activeTileIconTint = Color(0xFFFFFFFF),
        inactiveTileIconTint = Color(0xFF5A5E66),
        dimmedSliderFill = DIMMED_SLIDER_LIGHT,
        fps120Fill = VerticalFillSpec(baseColor = Color(0xFF2F74D8)),
        fps60Fill = VerticalFillSpec(baseColor = Color(0xFF2F74D8)),
        fpsPillText = Color(0xFFFFFFFF),
        fanIconTint = Color(0xFF5A5E66),
        ringGaugeColors = RingGaugeColors(
            cpuBase = Color(0xFF4A8FF0),
            gpuBase = Color(0xFF2BA6CB),
            pwrBase = Color(0xFFD97B1A),
            ramBase = Color(0xFF2E9E63),
            topDot = Color(0xFF1B1C20),
        ),
        cardBorder = null,
    )

    /** A titled group of themes in the pickers. */
    data class ThemeGroup(@StringRes private val titleRes: Int, val ids: List<Int>) {
        val title: String get() = str(titleRes)
    }

    /** Every theme the pickers offer, grouped, in display order. Both panel styles offer the same list. */
    val THEME_GROUPS: List<ThemeGroup> = listOf(
        ThemeGroup(R.string.voimathor, listOf(PanelThemeId.VOIMATHOR, PanelThemeId.DARK, PanelThemeId.DARK_OLED, PanelThemeId.ONE_COLOUR, PanelThemeId.CUSTOM)),
        ThemeGroup(
            R.string.palettes,
            listOf(
                PanelThemeId.FOREST,
                PanelThemeId.STEEL,
                PanelThemeId.SUNSET,
                PanelThemeId.AURORA,
                PanelThemeId.PHOSPHOR,
                PanelThemeId.GOLD,
                PanelThemeId.DUSK,
                PanelThemeId.ARCADE,
                PanelThemeId.SAKURA,
                PanelThemeId.PAPER,
                PanelThemeId.SAND,
            ),
        ),
        ThemeGroup(R.string.stock, listOf(PanelThemeId.FOLLOW_SYSTEM, PanelThemeId.STOCK_LIGHT, PanelThemeId.STOCK_DARK)),
    )

    val ALL_THEME_IDS: List<Int> = THEME_GROUPS.flatMap { it.ids }

    /** The picker name for [themeId]. */
    fun name(themeId: Int): String = when (PanelThemeId.RETIRED[themeId] ?: themeId) {
        PanelThemeId.FOLLOW_SYSTEM -> str(R.string.follow_system)
        PanelThemeId.STOCK_LIGHT -> str(R.string.stock_light)
        PanelThemeId.STOCK_DARK -> str(R.string.stock_dark)
        else -> resolve(themeId).name
    }

    /**
     * The Custom theme in the player's own colours. The muted text is the text eased toward the card as far as it still
     * reads; a card as dark as the background gets a hairline border so it still shows.
     */
    private fun customTheme(colors: CustomThemeColors, accent: Color): PanelPalette {
        val background = Color(colors.background)
        val card = Color(colors.card)
        val text = Color(colors.text)
        val muted = mutedText(text, card)
        // The cards carry the text, so they decide whether the theme counts as dark.
        val dark = card.luminance() < 0.2f
        return customPalette(
            id = PanelThemeId.CUSTOM,
            nameRes = R.string.custom,
            supportsCustomAccent = true,
            primaryBackground = background,
            panelBackground = card,
            fourth = lerp(card, text, 0.1f),
            panelBackgroundSelected = lerp(card, text, 0.18f),
            primary = text,
            secondary = muted,
            accent = accent,
            error = if (dark) Color(0xFFFF6B7A) else Color(0xFFB3261E),
            cardBorder = lerp(card, text, 0.15f).takeIf { contrast(card, background) < 1.2f },
            isDark = dark,
            onAccentDark = INK,
        )
    }

    /**
     * The whole theme from one colour. A pale colour gives a light panel, any other a dark one, and a colour close to black a
     * nearly black one without colour. The hue comes from [picked] and the lightness of every part is set here, so the text
     * reads whatever the colour.
     */
    private fun oneColour(picked: Color): PanelPalette {
        val strongest = maxOf(picked.red, picked.green, picked.blue)
        // The same hue at full strength, so that a dark colour keeps it on the lighter parts.
        val hue = picked.convert(ColorSpaces.LinearSrgb).let { c ->
            val max = maxOf(c.red, c.green, c.blue)
            if (max == 0f) Color.White.convert(ColorSpaces.LinearSrgb)
            else Color(c.red / max, c.green / max, c.blue / max, colorSpace = ColorSpaces.LinearSrgb)
        }
        if ((strongest + minOf(picked.red, picked.green, picked.blue)) / 2 > PALE) {
            // Its own white would make a dark shade of a pale colour grey.
            val white = minOf(hue.red, hue.green, hue.blue) * 0.85f
            val deep = Color(hue.red - white, hue.green - white, hue.blue - white, colorSpace = ColorSpaces.LinearSrgb)
            return customPalette(
                id = PanelThemeId.ONE_COLOUR,
                nameRes = R.string.one_colour,
                primaryBackground = shade(hue, 0.76f),
                panelBackground = shade(hue, 0.92f),
                fourth = shade(hue, 0.70f),
                panelBackgroundSelected = shade(hue, 0.82f),
                primary = shade(deep, 0.015f, grey = 0.5f),
                secondary = shade(deep, 0.105f, grey = 0.6f),
                accent = shade(deep, 0.105f),
                error = Color(0xFFB3261E),
                onAccentDark = Color.Black,
            )
        }
        val grey = 1 - (strongest * 2).coerceAtMost(1f)
        val cardGrey = 1 - 0.7f * (1 - grey)
        val textGrey = 1 - 0.4f * (1 - grey)
        val card = shade(hue, 0.006f + 0.014f * strongest, cardGrey)
        // Without colour the accent has to stand out from the grey words by its lightness.
        val accent = maxOf(picked.luminance(), 0.17f + 0.4f * grey)
        return customPalette(
            id = PanelThemeId.ONE_COLOUR,
            nameRes = R.string.one_colour,
            primaryBackground = shade(hue, 0.010f * strongest, cardGrey),
            panelBackground = card,
            fourth = shade(hue, 0.014f + 0.014f * strongest, cardGrey),
            panelBackgroundSelected = shade(hue, 0.032f + 0.018f * strongest, cardGrey),
            primary = shade(hue, 0.86f, textGrey),
            secondary = shade(hue, 0.44f, textGrey),
            accent = shade(hue, accent, grey),
            accentInk = shade(hue, maxOf(accent, 0.43f), grey),
            error = Color(0xFFFF6B7A),
            // So that a slider's track shows in a dialog too.
            dialogBackground = card,
            onAccentDark = Color.Black,
        )
    }

    /** HSL lightness above which [oneColour] makes a light panel. */
    private const val PALE = 0.7f

    /** [color], in linear light, mixed with black or white to exactly [luminance], and [grey] of the way to the grey as light as that. */
    private fun shade(color: Color, luminance: Float, grey: Float = 0f): Color {
        val own = 0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue
        fun channel(value: Float): Float {
            val mixed = if (luminance < own) value * luminance / own else value + (1 - value) * (luminance - own) / (1 - own)
            return (mixed + (luminance - mixed) * grey).coerceIn(0f, 1f)
        }
        return Color(channel(color.red), channel(color.green), channel(color.blue), colorSpace = ColorSpaces.LinearSrgb).convert(ColorSpaces.Srgb)
    }

    private fun customPalette(
        id: Int,
        @StringRes nameRes: Int,
        primaryBackground: Color,
        panelBackground: Color,
        fourth: Color,
        panelBackgroundSelected: Color,
        primary: Color,
        secondary: Color,
        accent: Color,
        error: Color,
        accentInk: Color = accent,
        supportsCustomAccent: Boolean = false,
        dialogBackground: Color = fourth,
        cardBorder: Color? = null,
        isDark: Boolean = primaryBackground.luminance() < 0.2f,
        /** The dark choice for text on the accent; white is the other. */
        onAccentDark: Color = if (isDark) primaryBackground else primary,
    ): PanelPalette {
        val onAccent = onAccentFor(accent, onAccentDark)
        val solidAccent = VerticalFillSpec(baseColor = accent)
        return PanelPalette(
            id = id,
            nameRes = nameRes,
            isDark = isDark,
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
            dialogBackground = if (isDark) dialogBackground else panelBackground,
            accent = accent,
            accentInk = accentInk,
            onAccent = onAccent,
            sliderFill = accent,
            lightning = accent,
            error = error,
            onError = onAccentFor(error, onAccentDark),
            activeTileFill = solidAccent,
            activeTileIconTint = onAccent,
            inactiveTileIconTint = secondary,
            dimmedSliderFill = if (isDark) DIMMED_SLIDER_DARK else DIMMED_SLIDER_LIGHT,
            fps120Fill = solidAccent,
            fps60Fill = solidAccent,
            fpsPillText = onAccent,
            fanIconTint = secondary,
            ringGaugeColors = RingGaugeColors(
                cpuBase = accent,
                gpuBase = accent,
                pwrBase = accent,
                ramBase = accent,
                topDot = primary,
            ),
            cardBorder = cardBorder,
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
