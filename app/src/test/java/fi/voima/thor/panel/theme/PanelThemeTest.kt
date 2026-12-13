package fi.voima.thor.panel.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelThemeTest {
    @Test
    fun stockDarkAndLightHexValuesAreExact() {
        val dark = PanelThemes.resolve(PanelThemeId.STOCK_DARK)
        assertTrue(dark.isDark)
        assertTrue(dark.isStock)
        assertEquals(0xFF000000.toInt(), dark.primaryBackground.toArgb())
        assertEquals(0xFF161616.toInt(), dark.panelBackground.toArgb())
        assertEquals(0xFF3A3A3A.toInt(), dark.panelBackgroundSelected.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), dark.primary.toArgb())
        assertEquals(0xFFE0E0E0.toInt(), dark.secondary.toArgb())
        assertEquals(0xFFB0B0B0.toInt(), dark.tertiary.toArgb())
        assertEquals(0xFF282828.toInt(), dark.fourth.toArgb())
        assertEquals(0xFF282828.toInt(), dark.fifth.toArgb())
        assertEquals(0xFF1E1E1E.toInt(), dark.dialogBackground.toArgb())
        assertEquals(0xFF8E84FF.toInt(), dark.accent.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), dark.onAccent.toArgb())
        assertEquals(0xFFB0B0B0.toInt(), dark.sliderFill.toArgb())
        assertEquals(0xFF03C82E.toInt(), dark.lightning.toArgb())
        assertEquals(0xFFF64646.toInt(), dark.error.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), dark.onError.toArgb())

        // Legacy ID 2 maps to Stock Dark
        assertEquals(dark, PanelThemes.resolve(PanelThemeId.LEGACY_DARK))

        val light = PanelThemes.resolve(PanelThemeId.STOCK_LIGHT)
        assertFalse(light.isDark)
        assertTrue(light.isStock)
        assertEquals(0xFFDEDBDB.toInt(), light.primaryBackground.toArgb())
        assertEquals(0xFFE7E5E5.toInt(), light.panelBackground.toArgb())
        assertEquals(0xFFD5D5D5.toInt(), light.panelBackgroundSelected.toArgb())
        assertEquals(0xFF434343.toInt(), light.primary.toArgb())
        assertEquals(0xFF787777.toInt(), light.secondary.toArgb())
        assertEquals(0xFFD0D0D0.toInt(), light.tertiary.toArgb())
        assertEquals(0xFFEBEBEB.toInt(), light.fourth.toArgb())
        assertEquals(0xFFFDFDFD.toInt(), light.fifth.toArgb())
        assertEquals(0xFFE7E7E7.toInt(), light.dialogBackground.toArgb())
        assertEquals(0xFF8E84FF.toInt(), light.accent.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), light.onAccent.toArgb())
        assertEquals(0xFFD0D0D0.toInt(), light.sliderFill.toArgb())
        assertEquals(0xFF04AD29.toInt(), light.lightning.toArgb())
        assertEquals(0xFFF64646.toInt(), light.error.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), light.onError.toArgb())

        // Follow System (ID 1) switches between Stock Dark and Stock Light
        assertEquals(dark, PanelThemes.resolve(PanelThemeId.FOLLOW_SYSTEM, systemDark = true))
        assertEquals(light, PanelThemes.resolve(PanelThemeId.FOLLOW_SYSTEM, systemDark = false))
    }

    @Test
    fun allNineCustomDarkPalettesMatchSpec() {
        assertEquals(9, PanelThemes.CUSTOM_THEME_IDS.size)

        val expected = mapOf(
            PanelThemeId.DARK to listOf(0xFF121212, 0xFF1C1C1E, 0xFF2C2C2E, 0xFF48484A, 0xFFFFFFFF, 0xFFA4A4A6, 0xFFCC0000, 0xFFCF6679),
            PanelThemeId.DARK_OLED to listOf(0xFF000000, 0xFF161618, 0xFF26262A, 0xFF323235, 0xFFE3E3E8, 0xFF919195, 0xFFCC0000, 0xFFCF6679),
            PanelThemeId.NORSE_FOREST to listOf(0xFF040C08, 0xFF06140C, 0xFF0B2015, 0xFF102B1D, 0xFFE2EBE5, 0xFF7BA68C, 0xFFE5B842, 0xFFD94336),
            PanelThemeId.MJOLNIR_STEEL to listOf(0xFF101418, 0xFF161E26, 0xFF1F2B36, 0xFF2A3A48, 0xFFE2EBF2, 0xFF8FA3B5, 0xFF00E5FF, 0xFFE53935),
            PanelThemeId.VALHALLA_SUNSET to listOf(0xFF140E0A, 0xFF1E1610, 0xFF2B2018, 0xFF3B2C21, 0xFFF4E8D1, 0xFFBCAAA4, 0xFFFFA726, 0xFFD84315),
            PanelThemeId.AURORA_BOREALIS to listOf(0xFF0A0A14, 0xFF121222, 0xFF1B1B32, 0xFF262645, 0xFFE6E6FA, 0xFF9FA8DA, 0xFF00F5D4, 0xFFFF5252),
            PanelThemeId.RETRO_PHOSPHOR to listOf(0xFF141712, 0xFF1C2219, 0xFF263022, 0xFF33402E, 0xFFC0D890, 0xFF708850, 0xFF8BAC0F, 0xFFE57373),
            PanelThemeId.ROYAL_ASGARD to listOf(0xFF000000, 0xFF12110E, 0xFF1C1A16, 0xFF2A2721, 0xFFF7F3E9, 0xFFC5BCA8, 0xFFFFD700, 0xFFD32F2F),
            PanelThemeId.NIFLHEIM_DUSK to listOf(0xFF181926, 0xFF24273A, 0xFF363A4F, 0xFF494D64, 0xFFCAD3F5, 0xFFA5ADCB, 0xFFC6A0F6, 0xFFED8796),
        )

        for ((id, hexes) in expected) {
            val p = PanelThemes.resolve(id)
            assertTrue(p.isDark)
            assertFalse(p.isStock)
            assertEquals(hexes[0].toInt(), p.primaryBackground.toArgb())
            assertEquals(hexes[1].toInt(), p.panelBackground.toArgb())
            assertEquals(hexes[2].toInt(), p.fourth.toArgb())
            assertEquals(hexes[2].toInt(), p.fifth.toArgb())
            assertEquals(hexes[2].toInt(), p.dialogBackground.toArgb())
            assertEquals(hexes[3].toInt(), p.panelBackgroundSelected.toArgb())
            assertEquals(hexes[4].toInt(), p.primary.toArgb())
            assertEquals(hexes[5].toInt(), p.secondary.toArgb())
            assertEquals(hexes[5].toInt(), p.tertiary.toArgb())
            assertEquals(hexes[6].toInt(), p.accent.toArgb())
            assertEquals(hexes[6].toInt(), p.sliderFill.toArgb())
            assertEquals(hexes[6].toInt(), p.lightning.toArgb())
            assertEquals(hexes[7].toInt(), p.error.toArgb())
        }

        // Niflheim Dusk has dark onError
        val niflheim = PanelThemes.resolve(PanelThemeId.NIFLHEIM_DUSK)
        assertEquals(0xFF181926.toInt(), niflheim.onError.toArgb())
    }

    @Test
    fun accentPresetsAndOnAccentLuminanceRuleMatchSpec() {
        assertEquals(13, PanelThemes.ACCENT_PRESETS.size)
        val expectedHexes = listOf(
            0xFFCC0000, 0xFFFF5252, 0xFFFF760A, 0xFFFF7043, 0xFFFFA726, 0xFFFFCA28,
            0xFF66BB6A, 0xFF26A69A, 0xFF03DAC5, 0xFF29B6F6, 0xFF42A5F5, 0xFF7E57C2, 0xFFEC407A,
        ).map { it.toInt() }
        assertEquals(expectedHexes, PanelThemes.ACCENT_PRESETS.map { it.argb })

        // Dark accent (Crimson, luminance < 0.45) -> white onAccent
        val darkCrimson = PanelThemes.resolve(PanelThemeId.DARK, customAccentArgb = 0xFFCC0000.toInt())
        assertEquals(0xFFFFFFFF.toInt(), darkCrimson.onAccent.toArgb())

        // Bright accent (Amber #FFFFCA28, luminance > 0.45) -> primaryBackground (#FF121212)
        val darkAmber = PanelThemes.resolve(PanelThemeId.DARK, customAccentArgb = 0xFFFFCA28.toInt())
        assertEquals(0xFF121212.toInt(), darkAmber.onAccent.toArgb())

        // Dark OLED with Cyan Teal (#FF03DAC5, luminance > 0.45) -> #FF000000
        val oledCyan = PanelThemes.resolve(PanelThemeId.DARK_OLED, customAccentArgb = 0xFF03DAC5.toInt())
        assertEquals(0xFF000000.toInt(), oledCyan.onAccent.toArgb())
    }

    @Test
    fun gradientsRingGaugesAndTempFanTintsMatchSpec() {
        val stockDark = PanelThemes.STOCK_DARK
        assertTrue(stockDark.activeTileFill.isGradient)
        assertEquals(0xFF272727.toInt(), stockDark.activeTileFill.baseColor.toArgb())
        assertEquals(3, stockDark.activeTileFill.stops.size)
        assertEquals(0x66AB24CE.toInt(), stockDark.activeTileFill.stops.last().color.toArgb())

        assertEquals(0x6770E7FF.toInt(), stockDark.fps60Fill.stops.last().color.toArgb())
        assertEquals(0xFFE066FF.toInt(), PanelThemes.STOCK_LIGHT.fps120Fill.stops.last().color.toArgb())
        assertEquals(0xFF1BBDDE.toInt(), PanelThemes.STOCK_LIGHT.fps60Fill.stops.last().color.toArgb())

        // Ring gauge base colours and 150/255 alpha
        assertEquals(0xFFEE188C.toInt(), stockDark.ringGaugeColors.cpuBase.toArgb())
        assertEquals(0xFF70E7FF.toInt(), stockDark.ringGaugeColors.gpuBase.toArgb())
        assertEquals(0xFFE26E01.toInt(), stockDark.ringGaugeColors.pwrBase.toArgb())
        assertEquals(0xFF76CA40.toInt(), stockDark.ringGaugeColors.ramBase.toArgb())
        assertEquals(150, (stockDark.ringGaugeColors.cpuArc.toArgb() ushr 24) and 0xFF)

        // Stock TEMP icon thresholds: <51, 51..70, 71..85, >=86
        assertEquals(0xFF818184.toInt(), stockDark.tempIconTint(50.9f).toArgb())
        assertEquals(0xFFF6A6A6.toInt(), stockDark.tempIconTint(51.0f).toArgb())
        assertEquals(0xFFF6A6A6.toInt(), stockDark.tempIconTint(70.9f).toArgb())
        assertEquals(0xFFF67474.toInt(), stockDark.tempIconTint(71.0f).toArgb())
        assertEquals(0xFFF67474.toInt(), stockDark.tempIconTint(85.9f).toArgb())
        assertEquals(0xFFF64646.toInt(), stockDark.tempIconTint(86.0f).toArgb())
        assertEquals(0xFF818184.toInt(), stockDark.fanIconTint.toArgb())

        // Custom TEMP & FAN tints
        val custom = PanelThemes.resolve(PanelThemeId.NORSE_FOREST)
        assertEquals(custom.secondary, custom.tempIconTint(45f))
        assertEquals(custom.accent, custom.tempIconTint(60f))
        assertEquals(custom.error.copy(alpha = 0.85f), custom.tempIconTint(75f))
        assertEquals(custom.error, custom.tempIconTint(90f))
        assertEquals(custom.secondary, custom.fanIconTint)
        assertEquals(custom.accent, custom.ringGaugeColors.cpuBase)
    }

    @Test
    fun thorMetricsConversionsAndBlurCalculationsAreExact() {
        assertEquals(1.5375f, ThorMetrics.THOR_DP_TO_CANONICAL, 1e-6f)
        assertEquals(2.30625f, ThorMetrics.THOR_DP_TO_PX, 1e-6f)

        val thorDensity = ThorMetrics.normalizedDensity(1240, 1080)
        assertEquals(1.5f, thorDensity, 1e-6f)
        assertEquals(0.5f, ThorMetrics.normalizedDensity(200, 200), 1e-6f)

        // 20 raw Thor dp -> 30.75 canonical dp -> 46.125 px on Thor
        assertEquals(30.75f, ThorMetrics.thorDpToCanonical(20f), 1e-5f)
        assertEquals(20f, ThorMetrics.canonicalToThorDp(30.75f), 1e-5f)
        assertEquals(46.125f, ThorMetrics.thorDpToPx(20f, thorDensity), 1e-5f)

        assertEquals(1044f, ThorMetrics.maxContentWidthCanonicalDp(), 1e-4f)
        assertEquals(1.0f, ThorMetrics.surfaceAlpha(0), 1e-5f)
        assertEquals(0.6f, ThorMetrics.surfaceAlpha(40), 1e-5f)

        // Blur is 0 when background transparency is 0%
        assertEquals(0, ThorMetrics.effectiveBlurRadiusPx(blurPercent = 30, backgroundTransparencyPercent = 0, normalizedDensity = 1.5f))
        // Blur active when background transparency > 0%: round(30 * 1.5) = 45 px
        assertEquals(45, ThorMetrics.effectiveBlurRadiusPx(blurPercent = 30, backgroundTransparencyPercent = 20, normalizedDensity = 1.5f))
        // Minimum 1 px when both > 0
        assertEquals(1, ThorMetrics.effectiveBlurRadiusPx(blurPercent = 1, backgroundTransparencyPercent = 5, normalizedDensity = 0.5f))
    }
}
