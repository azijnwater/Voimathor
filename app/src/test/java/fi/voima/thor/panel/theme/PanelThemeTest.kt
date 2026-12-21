package fi.voima.thor.panel.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import fi.voima.thor.ui.assistant.customColorNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelThemeTest {
    @Test
    fun toastKeepsStockContrastAndFollowsCustomAccents() {
        for (stock in listOf(PanelThemes.STOCK_DARK, PanelThemes.STOCK_LIGHT)) {
            assertEquals(0xCC272727.toInt(), stock.toastBackground(100).toArgb())
            assertEquals(Color.White, stock.toastText)
        }
        val red = PanelThemes.resolve(PanelThemeId.DARK)
        val blue = PanelThemes.resolve(PanelThemeId.DARK, customAccentArgb = Color.Blue.toArgb())
        assertTrue(red.toastBackground(0) != blue.toastBackground(0))
        assertTrue(red.toastBackground(100).alpha in 0.64f..0.66f)
        assertTrue(red.toastBackground(0).alpha > red.toastBackground(100).alpha)
        assertEquals(red.primary, red.toastText)
    }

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
    fun everyThemeIsListedOnceWithAUniqueName() {
        val ids = PanelThemes.THEME_GROUPS.flatMap { it.ids }
        assertEquals(ids.toSet().size, ids.size)
        assertEquals(PanelThemes.ALL_THEME_IDS, ids)
        assertEquals(18, ids.size)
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
                // AYN's stock palettes keep their own accent; Voimathor's themes keep fill text at 4.5:1.
                if (!p.isStock) assertTrue("${p.name} on accent", PanelThemes.contrast(p.onAccent, p.accent) >= 4.5f)
            }
        }
        for (preset in PanelThemes.ACCENT_PRESETS) {
            val p = PanelThemes.resolve(PanelThemeId.DARK, customAccentArgb = preset.color.toArgb())
            assertTrue("${preset.name} on Dark", PanelThemes.contrast(p.onAccent, p.accent) >= 3f)
        }
    }

    @Test
    fun everyCustomThemePickReadsWhateverThePlayerCombines() {
        for (bg in PanelThemes.CUSTOM_BACKGROUNDS) for (card in PanelThemes.CUSTOM_CARDS) for (text in PanelThemes.CUSTOM_TEXTS) {
            val colors = CustomThemeColors(bg.argb, card.argb, text.argb)
            for (accent in PanelThemes.ACCENT_PRESETS) {
                val p = PanelThemes.resolve(PanelThemeId.CUSTOM, customAccentArgb = accent.argb, customColors = colors)
                val what = "${bg.name}/${card.name}/${text.name}/${accent.name}"
                assertTrue("$what primary", PanelThemes.contrast(p.primary, p.panelBackground) >= 4.5f)
                assertTrue("$what secondary", PanelThemes.contrast(p.secondary, p.panelBackground) >= 4.5f)
                assertTrue("$what on accent", PanelThemes.contrast(p.onAccent, p.accent) >= 3f)
                assertTrue("$what tile icon", PanelThemes.contrast(p.inactiveTileIconTint, p.panelBackground) >= 4.5f)
            }
        }
    }

    @Test
    fun customThemeKeepsReadableTextAndSwapsTheRest() {
        val white = 0xFFFFFFFF.toInt()
        val whiteCard = PanelThemes.CUSTOM_CARDS.first { it.name == "White" }.argb
        val black = PanelThemes.CUSTOM_BACKGROUNDS.first { it.name == "Black" }.argb
        val readable = PanelThemes.resolve(PanelThemeId.CUSTOM, customColors = CustomThemeColors(black, PanelThemes.CUSTOM_CARDS[1].argb, white))
        assertEquals(white, readable.primary.toArgb())
        assertTrue(readable.isDark)
        assertEquals("Custom", readable.name)
        assertTrue(readable.supportsCustomAccent)

        // White on white cards becomes dark text, and the theme counts as light from its cards.
        val swapped = PanelThemes.resolve(PanelThemeId.CUSTOM, customColors = CustomThemeColors(black, whiteCard, white))
        assertEquals(0xFF141414.toInt(), swapped.primary.toArgb())
        assertFalse(swapped.isDark)

        // Words on the background read there too: light cards on a dark background keep white status-bar text.
        val plum = PanelThemes.CUSTOM_BACKGROUNDS.first { it.name == "Plum" }.argb
        val ink = PanelThemes.CUSTOM_TEXTS.first { it.name == "Ink" }.argb
        val mixed = PanelThemes.resolve(PanelThemeId.CUSTOM, customColors = CustomThemeColors(plum, whiteCard, ink))
        assertEquals(ink, mixed.primary.toArgb())
        assertTrue(PanelThemes.contrast(mixed.onBackground().primary, mixed.primaryBackground) >= 4.5f)
        assertTrue(PanelThemes.contrast(mixed.onBackground().secondary, mixed.primaryBackground) >= 4.5f)
        for (id in PanelThemes.ALL_THEME_IDS - PanelThemeId.CUSTOM) {
            val p = PanelThemes.resolve(id)
            assertTrue("${p.name} needs no other status-bar text", p.onBackground() === p)
        }

        // A card as dark as the background gets a hairline; a card that stands out needs none.
        val blackCards = PanelThemes.resolve(PanelThemeId.CUSTOM, customColors = CustomThemeColors(black, black, white))
        assertTrue(blackCards.cardBorder != null)
        assertEquals(null, swapped.cardBorder)
    }

    @Test
    fun customThemeNotesSayWhatThePanelChangedOrCannotFix() {
        val black = PanelThemes.CUSTOM_BACKGROUNDS[0].argb
        val whiteCard = PanelThemes.CUSTOM_CARDS.first { it.name == "White" }.argb
        val blue = PanelThemes.DEFAULT_CUSTOM_ACCENT.toArgb()
        assertEquals(emptyList<String>(), customColorNotes(CustomThemeColors.DEFAULT, blue))
        assertEquals(
            listOf("This text is hard to read on these cards, so the panel uses dark text."),
            customColorNotes(CustomThemeColors(black, whiteCard, 0xFFFFFFFF.toInt()), blue),
        )
        val amber = PanelThemes.ACCENT_PRESETS.first { it.name == "Amber" }.argb
        assertEquals(
            listOf("The accent is faint on these cards. Pick a darker one below."),
            customColorNotes(CustomThemeColors(black, whiteCard, PanelThemes.CUSTOM_TEXTS.first { it.name == "Ink" }.argb), amber),
        )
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
