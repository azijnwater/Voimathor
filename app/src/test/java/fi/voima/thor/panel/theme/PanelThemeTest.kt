package fi.voima.thor.panel.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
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
        assertEquals(0xFF726ACD.toInt(), dark.accent.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), dark.onAccent.toArgb())
        assertEquals(0xFFB0B0B0.toInt(), dark.sliderFill.toArgb())
        assertEquals(0xFF03C82E.toInt(), dark.lightning.toArgb())
        assertEquals(0xFFF64646.toInt(), dark.error.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), dark.onError.toArgb())

        // Retired ID 2 resolves as Stock Dark
        assertEquals(dark, PanelThemes.resolve(PanelThemeId.LEGACY_DARK))

        val light = PanelThemes.resolve(PanelThemeId.STOCK_LIGHT)
        assertFalse(light.isDark)
        assertTrue(light.isStock)
        assertEquals(0xFFDEDBDB.toInt(), light.primaryBackground.toArgb())
        assertEquals(0xFFE7E5E5.toInt(), light.panelBackground.toArgb())
        assertEquals(0xFFD5D5D5.toInt(), light.panelBackgroundSelected.toArgb())
        assertEquals(0xFF434343.toInt(), light.primary.toArgb())
        assertEquals(0xFF5E5D5D.toInt(), light.secondary.toArgb()) // AYN #787777 darkened to pass 4.5:1
        assertEquals(0xFFD0D0D0.toInt(), light.tertiary.toArgb())
        assertEquals(0xFFEBEBEB.toInt(), light.fourth.toArgb())
        assertEquals(0xFFFDFDFD.toInt(), light.fifth.toArgb())
        assertEquals(0xFFE7E7E7.toInt(), light.dialogBackground.toArgb())
        assertEquals(0xFF726ACD.toInt(), light.accent.toArgb())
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
    fun everyThemeIsListedOnceWithAUniqueName() {
        val ids = PanelThemes.THEME_GROUPS.flatMap { it.ids }
        assertEquals(ids.toSet().size, ids.size)
        assertEquals(PanelThemes.ALL_THEME_IDS, ids)
        assertEquals(19, ids.size)
        assertFalse(PanelThemeId.LEGACY_DARK in ids)
        assertFalse(PanelThemeId.PURE_OLED in ids)
        val names = ids.map(PanelThemes::name)
        assertEquals(names.toSet().size, names.size)
    }

    @Test
    fun customPalettesMatchSpec() {
        // bg, panel, fourth, selected, primary, secondary, accent, error
        val expected = mapOf(
            PanelThemeId.DARK to listOf(0xFF121214, 0xFF1E1E21, 0xFF2C2C30, 0xFF45454A, 0xFFFFFFFF, 0xFFA8A8AD, 0xFF2F74D8, 0xFFFF6B7A),
            PanelThemeId.DARK_OLED to listOf(0xFF000000, 0xFF000000, 0xFF121216, 0xFF1C1F26, 0xFFE8E8ED, 0xFF9A9CA6, 0xFF2F74D8, 0xFFFF6B7A),
            PanelThemeId.FOREST to listOf(0xFF0E2419, 0xFF163526, 0xFF1F4733, 0xFF2A5A41, 0xFFE6F2EA, 0xFF9CC4AC, 0xFF8FE3A6, 0xFFFF8A80),
            PanelThemeId.STEEL to listOf(0xFF2A3038, 0xFF38404A, 0xFF47505C, 0xFF56606E, 0xFFF1F4F7, 0xFFBAC3CD, 0xFF9CD3FF, 0xFFFF8A80),
            PanelThemeId.SUNSET to listOf(0xFF2B1222, 0xFF3E1B30, 0xFF522540, 0xFF66304F, 0xFFFFEDE5, 0xFFE0B2B8, 0xFFFF8C5A, 0xFFFF5C7A),
            PanelThemeId.AURORA to listOf(0xFF071A2B, 0xFF0C2740, 0xFF123555, 0xFF1A456B, 0xFFE4F3FF, 0xFF93B8D6, 0xFF3EF0B4, 0xFFFF6B81),
            PanelThemeId.PHOSPHOR to listOf(0xFF050805, 0xFF0B110B, 0xFF142014, 0xFF1D2E1D, 0xFFD8E6D3, 0xFF9AA89A, 0xFF7CFF4F, 0xFFFF6E6E),
            PanelThemeId.GOLD to listOf(0xFF17120A, 0xFF251C0E, 0xFF342814, 0xFF45361C, 0xFFF7EFDD, 0xFFC9B48A, 0xFFF2B630, 0xFFFF6E5E),
            PanelThemeId.DUSK to listOf(0xFF181926, 0xFF24273A, 0xFF363A4F, 0xFF494D64, 0xFFCAD3F5, 0xFFA5ADCB, 0xFFC6A0F6, 0xFFED8796),
            PanelThemeId.ARCADE to listOf(0xFF140A26, 0xFF21103D, 0xFF2E1752, 0xFF3D1F6B, 0xFFF5EDFF, 0xFFC3A9E8, 0xFFFF4FB0, 0xFFFFD23F),
            PanelThemeId.SAKURA to listOf(0xFFF6E4EA, 0xFFFFF7F9, 0xFFF0D5DE, 0xFFFBE3EA, 0xFF3A1E28, 0xFF7A4B5A, 0xFFC2255C, 0xFFB3261E),
            PanelThemeId.PAPER to listOf(0xFFE8E8E6, 0xFFFAFAF8, 0xFFE0E0DD, 0xFFEFEFEC, 0xFF141414, 0xFF55554F, 0xFF1F1F1F, 0xFFC62828),
            PanelThemeId.SAND to listOf(0xFFEAE0CC, 0xFFFAF5EA, 0xFFE6DAC2, 0xFFF2E8D3, 0xFF2B2416, 0xFF6B5D41, 0xFFA0522D, 0xFFB3261E),
        )
        val light = setOf(PanelThemeId.SAKURA, PanelThemeId.PAPER, PanelThemeId.SAND)
        for ((id, hexes) in expected) {
            val p = PanelThemes.resolve(id)
            assertEquals(id !in light, p.isDark)
            assertFalse(p.isStock)
            assertEquals(hexes[0].toInt(), p.primaryBackground.toArgb())
            assertEquals(hexes[1].toInt(), p.panelBackground.toArgb())
            assertEquals(hexes[2].toInt(), p.fourth.toArgb())
            assertEquals(hexes[3].toInt(), p.panelBackgroundSelected.toArgb())
            assertEquals(hexes[4].toInt(), p.primary.toArgb())
            assertEquals(hexes[5].toInt(), p.secondary.toArgb())
            assertEquals(hexes[6].toInt(), p.accent.toArgb())
            assertEquals(hexes[7].toInt(), p.error.toArgb())
            // Light themes draw dialogs on the panel colour.
            if (id in light) assertEquals(p.panelBackground, p.dialogBackground)
        }
        val oled = PanelThemes.resolve(PanelThemeId.DARK_OLED)
        assertEquals(0xFF15161A.toInt(), oled.dialogBackground.toArgb())
        assertEquals(0xFF262A33.toInt(), oled.cardBorder?.toArgb())
    }

    @Test
    fun retiredThemeIdsMigrateToTheirReplacement() {
        assertEquals(PanelThemeId.STOCK_DARK, PanelThemeId.migrate(PanelThemeId.LEGACY_DARK))
        assertEquals(PanelThemeId.DARK_OLED, PanelThemeId.migrate(PanelThemeId.PURE_OLED))
        assertEquals(PanelThemeId.DEFAULT, PanelThemeId.migrate(9999))
        PanelThemes.ALL_THEME_IDS.forEach { assertEquals(it, PanelThemeId.migrate(it)) }
        // A stored Pure Black OLED choice keeps its custom accent and renders as Dark OLED.
        val accent = 0xFF42A5F5.toInt()
        assertEquals(
            PanelThemes.resolve(PanelThemeId.DARK_OLED, customAccentArgb = accent),
            PanelThemes.resolve(PanelThemeId.PURE_OLED, customAccentArgb = accent),
        )
        assertTrue(PanelThemeId.supportsCustomAccent(PanelThemeId.DARK_OLED))
        assertEquals(PanelThemeId.STOCK_DARK, PanelThemeId.toSystemThemeMode(PanelThemeId.PURE_OLED))
        assertEquals(PanelThemeId.STOCK_LIGHT, PanelThemeId.toSystemThemeMode(PanelThemeId.PAPER))
    }

    @Test
    fun textAndFillsMeetContrast() {
        for (id in PanelThemes.ALL_THEME_IDS) {
            for (systemDark in listOf(true, false)) {
                val p = PanelThemes.resolve(id, systemDark)
                assertTrue("${p.name} primary", PanelThemes.contrast(p.primary, p.panelBackground) >= 4.5f)
                assertTrue("${p.name} secondary", PanelThemes.contrast(p.secondary, p.panelBackground) >= 4.5f)
                assertTrue("${p.name} on accent", PanelThemes.contrast(p.onAccent, p.accent) >= 4.5f)
                if (p.isStock && p.isDark) assertTrue("${p.name} accent as text", PanelThemes.contrast(p.accentInk, p.dialogBackground) >= 4.5f)
            }
        }
        for (preset in PanelThemes.ACCENT_PRESETS) {
            val p = PanelThemes.resolve(PanelThemeId.DARK, customAccentArgb = preset.color.toArgb())
            assertTrue("${preset.name} on Dark", PanelThemes.contrast(p.onAccent, p.accent) >= 3f)
        }
    }

    @Test
    fun customThemeUsesTheColoursAsPicked() {
        for (bg in CustomSwatches.BACKGROUNDS) for (card in CustomSwatches.CARDS) for (text in CustomSwatches.TEXTS) {
            val p = PanelThemes.resolve(PanelThemeId.CUSTOM, customColors = CustomThemeColors(bg.argb, card.argb, text.argb))
            val what = "${bg.name}/${card.name}/${text.name}"
            assertEquals(what, bg.argb, p.primaryBackground.toArgb())
            assertEquals(what, card.argb, p.panelBackground.toArgb())
            assertEquals(what, text.argb, p.primary.toArgb())
            // The status bar lies on the background, for which there is no text colour to pick.
            assertTrue("$what status bar", PanelThemes.contrast(p.onBackground().primary, p.primaryBackground) >= 4.5f)
            assertTrue("$what status bar, muted", PanelThemes.contrast(p.onBackground().secondary, p.primaryBackground) >= 4.5f)
            if (PanelThemes.contrast(p.primary, p.panelBackground) >= 4.5f) {
                assertTrue("$what secondary", PanelThemes.contrast(p.secondary, p.panelBackground) >= 4.5f)
            }
        }
        for (id in PanelThemes.ALL_THEME_IDS - PanelThemeId.CUSTOM) {
            val p = PanelThemes.resolve(id)
            assertTrue("${p.name} needs no other status-bar text", p.onBackground() === p)
        }
    }

    private fun oneColour(argb: Int) =
        PanelThemes.resolve(PanelThemeId.ONE_COLOUR, customColors = CustomThemeColors.DEFAULT.copy(tint = argb))

    @Test
    fun oneColourReadsWhateverTheColour() {
        val worst = mutableMapOf<String, Pair<Float, Int>>()
        for (r in 0..255 step 3) for (g in 0..255 step 3) for (b in 0..255 step 3) {
            val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            val p = oneColour(argb)
            fun check(what: String, front: Color, back: Color) {
                val ratio = PanelThemes.contrast(front, back)
                if (ratio < (worst[what]?.first ?: Float.MAX_VALUE)) worst[what] = ratio to argb
            }
            check("card text", p.primary, p.panelBackground)
            check("card muted", p.secondary, p.panelBackground)
            check("card error", p.error, p.panelBackground)
            check("card accent text", p.accentInk, p.panelBackground)
            check("background text", p.primary, p.primaryBackground)
            check("background muted", p.secondary, p.primaryBackground)
            check("dialog text", p.primary, p.dialogBackground)
            check("dialog muted", p.secondary, p.dialogBackground)
            check("dialog accent text", p.accentInk, p.dialogBackground)
            check("dialog error", p.error, p.dialogBackground)
            check("tile text", p.primary, p.fourth)
            check("tile muted", p.secondary, p.fourth)
            check("tile accent text", p.accentInk, p.fourth)
            check("selected text", p.primary, p.panelBackgroundSelected)
            check("selected muted", p.secondary, p.panelBackgroundSelected)
            check("selected accent text", p.accentInk, p.panelBackgroundSelected)
            check("on accent", p.onAccent, p.accent)
            check("on error", p.onError, p.error)
            check("accent shape", p.accent, p.panelBackground)
            check("card edge", p.panelBackground, p.primaryBackground)
        }
        assertEquals(20, worst.size)
        for ((what, least) in worst) {
            val need = when (what) {
                "accent shape" -> 3f
                "card edge" -> 1.1f
                else -> 4.5f
            }
            assertTrue("%s: %.2f with #%06X".format(what, least.first, least.second and 0xFFFFFF), least.first >= need)
        }
    }

    @Test
    fun oneColourTintsEveryPartAndIsLightOnlyWhenPale() {
        val red = oneColour(0xFFE02020.toInt())
        assertTrue(red.isDark)
        assertEquals("a colour that shows is the accent as picked", 0xFFE02020.toInt(), red.accent.toArgb())
        val pink = oneColour(0xFFFFC0C0.toInt())
        assertFalse(pink.isDark)
        for (p in listOf(red, pink)) for (c in listOf(p.primaryBackground, p.panelBackground, p.fourth, p.panelBackgroundSelected, p.primary, p.secondary, p.accent)) {
            assertTrue("%08X".format(c.toArgb()), c.red > c.green && c.red > c.blue)
        }
        assertEquals(0xFF000000.toInt(), oneColour(0xFF000000.toInt()).primaryBackground.toArgb())
        val pale = CustomThemeColors.DEFAULT.copy(tint = 0xFFFFC0C0.toInt())
        assertEquals(PanelThemeId.STOCK_LIGHT, PanelThemeId.toSystemThemeMode(PanelThemeId.ONE_COLOUR, pale))
        assertEquals(PanelThemeId.STOCK_DARK, PanelThemeId.toSystemThemeMode(PanelThemeId.ONE_COLOUR))
        val custom = PanelThemes.resolve(PanelThemeId.CUSTOM)
        assertEquals("Custom has nothing of it", custom, PanelThemes.resolve(PanelThemeId.CUSTOM, customColors = pale))
    }

    @Test
    fun customThemeIsDarkOrLightByItsCardsAndOutlinesHiddenOnes() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val darkCards = PanelThemes.resolve(PanelThemeId.CUSTOM, customColors = CustomThemeColors(black, black, white))
        assertTrue(darkCards.isDark)
        assertTrue(darkCards.supportsCustomAccent)
        assertTrue("a card as dark as the background gets a hairline", darkCards.cardBorder != null)
        val lightCards = PanelThemes.resolve(PanelThemeId.CUSTOM, customColors = CustomThemeColors(black, white, black))
        assertFalse(lightCards.isDark)
        assertEquals(null, lightCards.cardBorder)
    }

    @Test
    fun panelFontFollowsTheStyleUntilOneIsPicked() {
        assertEquals(PanelFont.NUNITO, PanelFont.STYLE.resolve(PanelStyle.VOIMA))
        assertEquals(PanelFont.ROBOTO, PanelFont.STYLE.resolve(PanelStyle.AYN))
        assertEquals(PanelFont.FREDOKA, PanelFont.FREDOKA.resolve(PanelStyle.AYN))
        assertEquals(PanelFont.STYLE, PanelFont.fromId(99))
        PanelFont.entries.forEach { assertEquals(it, PanelFont.fromId(it.id)) }
        assertEquals(PanelThemeId.CUSTOM, PanelThemeId.migrate(PanelThemeId.CUSTOM))
    }

    @Test
    fun voimathorPaletteMatchesSpec() {
        val voimathor = PanelThemes.resolve(PanelThemeId.VOIMATHOR)
        assertFalse(voimathor.isDark)
        assertFalse(voimathor.isStock)
        assertFalse(voimathor.supportsCustomAccent)
        assertFalse(PanelThemeId.supportsCustomAccent(PanelThemeId.VOIMATHOR))
        assertEquals("Voimathor", voimathor.name)
        assertEquals(0xFFE4E5EA.toInt(), voimathor.primaryBackground.toArgb())
        assertEquals(0xFFF8F9FB.toInt(), voimathor.panelBackground.toArgb())
        assertEquals(0xFFE8EEF8.toInt(), voimathor.panelBackgroundSelected.toArgb())
        assertEquals(0xFF1B1C20.toInt(), voimathor.primary.toArgb())
        assertEquals(0xFF5A5E66.toInt(), voimathor.secondary.toArgb())
        assertEquals(0xFFD24C4C.toInt(), voimathor.error.toArgb())
        assertEquals(null, voimathor.cardBorder)
        assertEquals(PanelThemeId.STOCK_LIGHT, PanelThemeId.toSystemThemeMode(PanelThemeId.VOIMATHOR))
    }

    @Test
    fun accentPresetsAndOnAccentPickTheBetterContrast() {
        assertEquals(14, PanelThemes.ACCENT_PRESETS.size)
        assertEquals(0xFF2F74D8.toInt(), PanelThemes.ACCENT_PRESETS.first().argb)
        assertEquals(PanelThemes.DEFAULT_CUSTOM_ACCENT, PanelThemes.ACCENT_PRESETS.first().color)

        // Crimson: white reads better.
        val darkCrimson = PanelThemes.resolve(PanelThemeId.DARK, customAccentArgb = 0xFFCC0000.toInt())
        assertEquals(0xFFFFFFFF.toInt(), darkCrimson.onAccent.toArgb())
        // Amber: the theme's dark background reads better.
        val darkAmber = PanelThemes.resolve(PanelThemeId.DARK, customAccentArgb = 0xFFFFCA28.toInt())
        assertEquals(0xFF121214.toInt(), darkAmber.onAccent.toArgb())
        // Dark OLED: white on the usual blue, black only where white doesn't read. Every accent reads.
        assertEquals(0xFFFFFFFF.toInt(), PanelThemes.resolve(PanelThemeId.DARK_OLED).onAccent.toArgb())
        for (r in 0..255 step 15) for (g in 0..255 step 15) for (b in 0..255 step 15) {
            val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            val p = PanelThemes.resolve(PanelThemeId.DARK_OLED, customAccentArgb = argb)
            assertTrue("%06X on Dark OLED".format(argb and 0xFFFFFF), PanelThemes.contrast(p.onAccent, p.accent) >= 4.5f)
        }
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

        // Ring gauge base colours
        assertEquals(0xFFEE188C.toInt(), stockDark.ringGaugeColors.cpuBase.toArgb())
        assertEquals(0xFF70E7FF.toInt(), stockDark.ringGaugeColors.gpuBase.toArgb())
        assertEquals(0xFFE26E01.toInt(), stockDark.ringGaugeColors.pwrBase.toArgb())
        assertEquals(0xFF76CA40.toInt(), stockDark.ringGaugeColors.ramBase.toArgb())

        // Stock TEMP icon thresholds: <75, 75..84, 85..94, >=95
        assertEquals(0xFF818184.toInt(), stockDark.tempIconTint(74.9f).toArgb())
        assertEquals(0xFFF6A6A6.toInt(), stockDark.tempIconTint(75.0f).toArgb())
        assertEquals(0xFFF6A6A6.toInt(), stockDark.tempIconTint(84.9f).toArgb())
        assertEquals(0xFFF67474.toInt(), stockDark.tempIconTint(85.0f).toArgb())
        assertEquals(0xFFF67474.toInt(), stockDark.tempIconTint(94.9f).toArgb())
        assertEquals(0xFFF64646.toInt(), stockDark.tempIconTint(95.0f).toArgb())
        assertEquals(0xFF818184.toInt(), stockDark.fanIconTint.toArgb())

        // Custom TEMP & FAN tints
        val custom = PanelThemes.resolve(PanelThemeId.FOREST)
        assertEquals(custom.secondary, custom.tempIconTint(74.9f))
        assertEquals(PanelThemes.TEMP_WARM, custom.tempIconTint(75f))
        assertEquals(PanelThemes.TEMP_HOT, custom.tempIconTint(85f))
        assertEquals(custom.error, custom.tempIconTint(95f))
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
