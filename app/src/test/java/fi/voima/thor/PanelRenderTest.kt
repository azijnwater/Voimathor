package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.host.PanelGameScope
import fi.voima.thor.power.facade.PanelDelegate
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.HostTilesDelegate
import fi.voima.thor.panel.media.MediaOutput
import fi.voima.thor.panel.media.MediaOutputs
import fi.voima.thor.panel.media.MediaTrack
import fi.voima.thor.panel.media.RemotePlayback
import fi.voima.thor.panel.model.MinimizeTarget
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.CustomSwatches
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.PanelDialog
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.QuickToggleTileUi
import fi.voima.thor.panel.ui.ThorPanelScreen
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import fi.voima.thor.panel.model.TileOrder
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the bottom-screen panel ([ThorPanelScreen]) at the Thor's bottom-screen size, 1240 x 1080 px, in several
 * Grid and label settings, for reviewing layouts without the device. Skipped unless VOIMA_SHOTS names an
 * output directory.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class PanelRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime get() = PanelRuntime.get(ctx)

    @After fun reset() {
        HostTilesContract.delegate = null
        fi.voima.thor.panel.host.ReplayPanelContract.delegate = null
        fi.voima.thor.lights.LightsUiFakes.uninstall()
        runtime.setLayout(PanelLayout())
        runtime.resetTileOrder()
        runtime.showNetworkSpeed = true
        runtime.showFrameTimeGraph = true
    }

    /** The panel a new player gets, both its pages of tiles and the Mode page. */
    private fun fresh(name: String, tab: Int, tilePage: Int, theme: Int) {
        fi.voima.thor.lights.LightsUiFakes.install(ctx)
        fi.voima.thor.panel.host.ReplayPanelContract.delegate = FakeReplayPanel()
        listOf(TileOrder.KEY_ORDER, TileOrder.KEY_DISABLED).forEach(runtime.prefs::remove)
        fi.voima.thor.core.VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = false) }
        fi.voima.thor.power.facade.VoimaPower.setupPreview(ctx, true)
        check(fi.voima.thor.ui.setup.seedStarterPanelIfFresh(ctx, fi.voima.thor.core.VoimaCore.get(ctx), runtime))
        render("fresh_$name", tab, theme = theme, playing = true, tilePage = tilePage)
        fi.voima.thor.power.facade.VoimaPower.setupPreview(ctx, false)
    }

    @Test fun freshTiles() = fresh("tiles_1", 1, 0, PanelThemeId.DEFAULT)
    @Test fun freshMoreTiles() = fresh("tiles_2", 1, 1, PanelThemeId.DEFAULT)
    @Test fun freshModePage() = fresh("mode", 0, 0, PanelThemeId.DEFAULT)
    @Test @Config(sdk = [33], qualifiers = "+$SHOT_LANGUAGE") fun freshTilesOtherLanguage() = fresh("tiles_1_$SHOT_LANGUAGE", 1, 0, PanelThemeId.DEFAULT)
    @Test @Config(sdk = [33], qualifiers = "+$SHOT_LANGUAGE") fun freshMoreTilesOtherLanguage() = fresh("tiles_2_$SHOT_LANGUAGE", 1, 1, PanelThemeId.DEFAULT)
    @Test @Config(sdk = [33], qualifiers = "+$SHOT_LANGUAGE") fun freshModePageOtherLanguage() = fresh("mode_$SHOT_LANGUAGE", 0, 0, PanelThemeId.DEFAULT)

    private fun out(): File {
        val dir = System.getenv("VOIMA_SHOTS")
        assumeTrue(dir != null)
        return File(dir!!, "panel").also { it.mkdirs() }
    }

    private fun render(
        name: String,
        tab: Int,
        layout: PanelLayout = PanelLayout(),
        dialog: PanelDialog? = null,
        theme: Int = PanelThemeId.STOCK_DARK,
        style: PanelStyle = PanelStyle.AYN,
        font: PanelFont = PanelFont.STYLE,
        customColors: CustomThemeColors = CustomThemeColors.DEFAULT,
        playing: Boolean = false,
        steady: Boolean = false,
        wallpaper: Boolean = false,
        media: MediaTrack? = null,
        expand: Boolean = false,
        outputs: Boolean = false,
        tilePage: Int = 0,
        firstTiles: List<QuickToggleTileUi> = emptyList(),
        game: Boolean = false,
        usesGlobal: Boolean = false,
        modeId: Int? = null,
        fanId: Int? = null,
        fpsNoteOverride: String? = null,
        underclocks: Boolean = false,
    ) {
        val dir = out()
        runtime.setLayout(layout)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val state by runtime.uiState.collectAsState()
            ThorPanelScreen(
                media = media,
                state = state.copy(
                    activeTab = tab,
                    initialQuickTogglePage = tilePage,
                    quickTiles = firstTiles + state.quickTiles,
                    tilePages = state.tilePages.takeIf { firstTiles.isEmpty() },
                    telemetry = if (playing) state.telemetry.copy(
                        cpuTempC = 43f, fanPercent = 20,
                        cpuCurFreqMhz = 3187f, gpuCurFreqMhz = 615f, powerWatts = 2.55f,
                        ramUsedGb = 3.98f, ramTotalGb = 16f,
                        fps = if (steady) 20 else 60,
                        frameTimesMs = if (!runtime.showFrameTimeGraph) emptyList() else if (steady) List(30) { 50f }
                            else listOf(17f, 16f, 16f, 25f, 18f, 16f, 17f, 33f, 16f, 16f, 17f),
                    ) else state.telemetry,
                    statusBar = if (playing) state.statusBar.copy(
                        networkConnected = runtime.showNetworkSpeed, networkRxBytesPerSec = 1_234_567.0,
                        bluetoothConnected = true, wifiConnected = true, batteryMinutes = 425,
                        batteryPercent = 75,
                    ) else state.statusBar,
                    activeDialog = dialog,
                    themeId = theme,
                    palette = PanelThemes.resolve(theme, customColors = customColors),
                    style = style,
                    font = font,
                    customColors = customColors,
                    performanceMode = modeId ?: state.performanceMode,
                    fanMode = fanId ?: if (dialog == PanelDialog.FanControl) 6 else state.fanMode,
                    fpsTarget = if (dialog == PanelDialog.FpsTarget) fi.voima.thor.panel.host.HostTileState(
                        active = true, label = if (usesGlobal) "60 FPS" else "40 FPS",
                        options = listOf(120, 60, 40, 30).map { fi.voima.thor.panel.host.HostTileOption(120 / it, "$it FPS") },
                        selected = if (usesGlobal) PanelGameScope.GENERAL else 3, note = if (fpsNoteOverride != null) fpsNoteOverride.ifEmpty { null } else "Applies when a game starts",
                    ).let {
                        val back = fi.voima.thor.panel.host.HostTileOption(PanelGameScope.GENERAL, "Use global (60 FPS)")
                        if (game) it.copy(options = listOf(back) + it.options, note = "This game") else it
                    } else state.fpsTarget,
                    gameScope = if (game) PanelGameScope(
                        PanelDelegate.OPTIONS.first { it.id == 0 }.copy(id = PanelGameScope.GENERAL, label = "Use global (Balanced)"),
                        PanelDelegate.FAN_OPTIONS.first { it.id == 1 }.copy(id = PanelGameScope.GENERAL, label = "Use global (Quiet)"),
                        modeUsesGlobal = usesGlobal,
                        fanUsesGlobal = usesGlobal,
                    ) else null,
                    performanceOptions = if (game || modeId != null) PanelDelegate.OPTIONS.filter { if (underclocks) it.id != 4 else it.id < 4 } else state.performanceOptions,
                    fanOptions = if (game || fanId != null) PanelDelegate.FAN_OPTIONS.filter { it.id != 6 } else state.fanOptions,
                    replaySaveOptions = listOf(30, 60, 120, 300).map { ReplaySaveOption(it, "Save last ${fi.voima.thor.ui.seconds(it.toLong())}") },
                    replayDefaultOption = 60,
                ),
                callbacks = runtime.callbacks.copy(mediaOutputs = {
                    MediaOutputs(listOf(
                        MediaOutput(1, "Thor speakers", MediaOutput.Kind.SPEAKER, false),
                        MediaOutput(2, "Alice’s AirPods Pro", MediaOutput.Kind.BLUETOOTH, true, 65),
                        MediaOutput(3, "Wired headphones", MediaOutput.Kind.WIRED, false),
                        MediaOutput(4, "USB audio", MediaOutput.Kind.USB, false),
                    ), manual = true)
                }),
            )
        }
        rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500)
        if (expand) {
            rule.onNodeWithTag("media_island").performClick()
            rule.mainClock.advanceTimeByFrame()
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(900)
            rule.waitForIdle()
        }
        if (outputs) {
            rule.onNodeWithContentDescription("Audio output").performClick()
            rule.mainClock.advanceTimeByFrame()
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(900)
            rule.waitForIdle()
        }
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        if (wallpaper) {
            // The panel decodes on an IO thread. Wait for the red corner of the sample photo.
            rule.waitUntil(timeoutMillis = 5_000) {
                rule.mainClock.advanceTimeByFrame()
                rule.runOnUiThread { root.draw(canvas) }
                val pixel = bmp.getPixel(8, 8)
                android.graphics.Color.red(pixel) > android.graphics.Color.blue(pixel) + 25
            }
        } else root.draw(canvas)
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Manage sleep on and off next to the tiles it could be taken for. */
    private fun sleepTiles(name: String, on: Boolean, names: Boolean = true) = render(
        "manage_sleep_$name", 1, PanelLayout(toggleNames = names, columns = 9, rows = 9, fpsCard = names),
        firstTiles = listOf(QuickToggleTileUi(PanelTile.MANAGE_SLEEP, active = on)) +
            listOf(PanelTile.SLEEP, PanelTile.NIGHT_LIGHT, PanelTile.DISPLAYS_OFF).map { QuickToggleTileUi(it) },
    )
    @Test fun manageSleepOn() = sleepTiles("on", true)
    @Test fun manageSleepOff() = sleepTiles("off", false)
    @Test fun manageSleepNoNames() = sleepTiles("no_names", true, names = false)
    @Test @Config(sdk = [33], qualifiers = "+zh-rCN") fun manageSleepChinese() = sleepTiles("zh", true)

    /** Tailscale next to a connection that is on. */
    private fun tailscale(name: String, on: Boolean, label: String = "Tailscale", layout: PanelLayout = PanelLayout()) = render(
        "tailscale_$name", 1, layout,
        firstTiles = listOf(QuickToggleTileUi(PanelTile.TAILSCALE, label = label, active = on), QuickToggleTileUi(PanelTile.WIFI, active = true)),
    )
    @Test fun tailscaleOn() = tailscale("on", true)
    @Test fun tailscaleOff() = tailscale("off", false)
    @Test fun tailscaleConnecting() = tailscale("connecting", false, "Connecting…")
    @Test fun tailscaleNoNames() = tailscale("no_names", true, layout = PanelLayout(toggleNames = false, columns = 9, rows = 9, fpsCard = false))
    @Test @Config(sdk = [33], qualifiers = "+zh-rCN") fun tailscaleConnectingChinese() = tailscale("connecting_zh", false, "正在连接…")

    /** Extra Dim on and off next to the tiles it could be taken for. */
    private fun extraDim(name: String, on: Boolean, names: Boolean = true, theme: Int = PanelThemeId.STOCK_DARK, style: PanelStyle = PanelStyle.AYN) = render(
        "extra_dim_$name", 1, PanelLayout(toggleNames = names, columns = 9, rows = 9, fpsCard = names), theme = theme, style = style,
        firstTiles = listOf(QuickToggleTileUi(PanelTile.EXTRA_DIM, active = on)) +
            listOf(PanelTile.NIGHT_LIGHT, PanelTile.ULTRA_BLACK, PanelTile.SLEEP).map { QuickToggleTileUi(it) },
    )
    @Test fun extraDimOn() = extraDim("on", true)
    @Test fun extraDimOff() = extraDim("off", false)
    @Test fun extraDimNoNames() = extraDim("no_names", true, names = false)
    @Test fun extraDimVoima() = extraDim("voima", true, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA)
    @Test @Config(sdk = [33], qualifiers = "+zh-rCN") fun extraDimChinese() = extraDim("zh", true)

    /** Minimize next to the tiles it could be taken for, and what a hold opens. */
    private fun minimize(name: String, target: MinimizeTarget, names: Boolean = true, theme: Int = PanelThemeId.STOCK_DARK, style: PanelStyle = PanelStyle.AYN) = render(
        "minimize_$name", 1, PanelLayout(toggleNames = names, columns = 9, rows = 9, fpsCard = names), theme = theme, style = style,
        firstTiles = listOf(QuickToggleTileUi(PanelTile.MINIMIZE, label = target.tileLabel)) +
            listOf(PanelTile.SWAP_SCREENS, PanelTile.CLOSE_GAME, PanelTile.DISPLAYS_OFF).map { QuickToggleTileUi(it) },
    )
    @Test fun minimizeTop() = minimize("top", MinimizeTarget.TOP)
    @Test fun minimizeBottomVoima() = minimize("bottom_voima", MinimizeTarget.BOTTOM, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA)
    @Test fun minimizeNoNames() = minimize("no_names", MinimizeTarget.BOTH, names = false)
    @Test @Config(sdk = [33], qualifiers = "+zh-rCN") fun minimizeChinese() = minimize("zh", MinimizeTarget.BOTH)
    @Test fun minimizeDialog() = render("minimize_dialog", 1, dialog = PanelDialog.Minimize)
    @Test fun minimizeDialogVoima() = render("minimize_dialog_voima", 1, dialog = PanelDialog.Minimize, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA)

    /** The eight tiles added for the Thor, first on the panel, with a host that lights two of them. */
    private fun newTilesFirst() {
        val added = listOf(
            PanelTile.REFRESH_RATE, PanelTile.MUTE, PanelTile.NIGHT_LIGHT,
            PanelTile.PERF_OVERLAY, PanelTile.CLOSE_GAME, PanelTile.SWAP_SCREENS,
            PanelTile.FPS_TARGET, PanelTile.WIRELESS_DEBUGGING,
        )
        HostTilesContract.install(object : HostTilesDelegate {
            override val tiles = MutableStateFlow(
                mapOf(
                    HostTileId.MUTE to HostTileState(active = true, label = "Mute"),
                    HostTileId.NIGHT_LIGHT to HostTileState(active = false, label = "Night Light"),
                    HostTileId.PERF_OVERLAY to HostTileState(active = true, label = "Performance Overlay"),
                    HostTileId.CLOSE_GAME to HostTileState(active = false, label = "Close Game"),
                    HostTileId.FPS_TARGET to HostTileState(active = true, label = "60 FPS"),
                    HostTileId.WIRELESS_DEBUGGING to HostTileState(active = false, label = "Wireless Debugging"),
                ),
            )
            override val messages = MutableSharedFlow<String>()
            override fun press(id: HostTileId) = Unit
            override fun refresh() = Unit
        })
        added.forEach { runtime.setTileEnabled(it.key, true) }
        val keys = added.map { it.key }
        val current = runtime.getTileOrderState()
        val reordered = keys + (current.order - keys.toSet())
        runtime.prefs.putString(PanelPrefs.KEY_QUICK_TILE_ORDER, reordered.joinToString(","))
    }

    @Test fun compactDark() = island("dark", PanelThemeId.DARK, PanelStyle.VOIMA, false)
    @Test fun expandedDark() = island("dark", PanelThemeId.DARK, PanelStyle.VOIMA, true)
    @Test fun compactLight() = island("light", PanelThemeId.VOIMATHOR, PanelStyle.VOIMA, false)
    @Test fun expandedLight() = island("light", PanelThemeId.VOIMATHOR, PanelStyle.VOIMA, true)
    @Test fun compactAyn() = island("ayn", PanelThemeId.VOIMATHOR, PanelStyle.AYN, false)
    @Test fun expandedAyn() = island("ayn", PanelThemeId.VOIMATHOR, PanelStyle.AYN, true)

    @Test fun outputsDark() = island("dark", PanelThemeId.DARK, PanelStyle.VOIMA, true, true)
    @Test fun outputsLight() = island("light", PanelThemeId.VOIMATHOR, PanelStyle.VOIMA, true, true)

    @Test fun remoteSession() = island("remote", PanelThemeId.DARK, PanelStyle.VOIMA, true,
        remote = RemotePlayback("Kitchen speaker", 45))
    @Test fun remoteOutputs() = island("remote", PanelThemeId.VOIMATHOR, PanelStyle.AYN, true, true,
        remote = RemotePlayback(null, 45))

    private fun island(name: String, theme: Int, style: PanelStyle, expand: Boolean, outputs: Boolean = false,
        remote: RemotePlayback? = null,
    ) {
        out()
        val cover = android.graphics.BitmapFactory.decodeStream(javaClass.getResourceAsStream("/island-cover.png"))
        val track = MediaTrack("Afterglow", "Mira Vale", cover, 216_000, 84_000, 0, 1f, true, remote = remote)
        val stage = if (outputs) "outputs" else if (expand) "expanded" else "compact"
        render("island_${stage}_$name", 1, theme = theme, style = style, playing = true, media = track, expand = expand, outputs = outputs)
    }

    @Test fun wallpaper_ayn_dark_busy_normal() =
        wallpaper("ayn_dark_busy_normal", PanelStyle.AYN, PanelThemeId.DARK, bright = false, soften = false)
    @Test fun wallpaper_ayn_dark_busy_soft() =
        wallpaper("ayn_dark_busy_soft", PanelStyle.AYN, PanelThemeId.DARK, bright = false, soften = true)
    @Test fun wallpaper_ayn_dark_bright_normal() =
        wallpaper("ayn_dark_bright_normal", PanelStyle.AYN, PanelThemeId.DARK, bright = true, soften = false)
    @Test fun wallpaper_ayn_dark_bright_soft() =
        wallpaper("ayn_dark_bright_soft", PanelStyle.AYN, PanelThemeId.DARK, bright = true, soften = true)
    @Test fun wallpaper_ayn_voimathor_busy_normal() =
        wallpaper("ayn_voimathor_busy_normal", PanelStyle.AYN, PanelThemeId.VOIMATHOR, bright = false, soften = false)
    @Test fun wallpaper_ayn_voimathor_busy_soft() =
        wallpaper("ayn_voimathor_busy_soft", PanelStyle.AYN, PanelThemeId.VOIMATHOR, bright = false, soften = true)
    @Test fun wallpaper_ayn_voimathor_bright_normal() =
        wallpaper("ayn_voimathor_bright_normal", PanelStyle.AYN, PanelThemeId.VOIMATHOR, bright = true, soften = false)
    @Test fun wallpaper_ayn_voimathor_bright_soft() =
        wallpaper("ayn_voimathor_bright_soft", PanelStyle.AYN, PanelThemeId.VOIMATHOR, bright = true, soften = true)
    @Test fun wallpaper_voima_dark_busy_normal() =
        wallpaper("voima_dark_busy_normal", PanelStyle.VOIMA, PanelThemeId.DARK, bright = false, soften = false)
    @Test fun wallpaper_voima_dark_busy_soft() =
        wallpaper("voima_dark_busy_soft", PanelStyle.VOIMA, PanelThemeId.DARK, bright = false, soften = true)
    @Test fun wallpaper_voima_dark_bright_normal() =
        wallpaper("voima_dark_bright_normal", PanelStyle.VOIMA, PanelThemeId.DARK, bright = true, soften = false)
    @Test fun wallpaper_voima_dark_bright_soft() =
        wallpaper("voima_dark_bright_soft", PanelStyle.VOIMA, PanelThemeId.DARK, bright = true, soften = true)
    @Test fun wallpaper_voima_voimathor_busy_normal() =
        wallpaper("voima_voimathor_busy_normal", PanelStyle.VOIMA, PanelThemeId.VOIMATHOR, bright = false, soften = false)
    @Test fun wallpaper_voima_voimathor_busy_soft() =
        wallpaper("voima_voimathor_busy_soft", PanelStyle.VOIMA, PanelThemeId.VOIMATHOR, bright = false, soften = true)
    @Test fun wallpaper_voima_voimathor_bright_normal() =
        wallpaper("voima_voimathor_bright_normal", PanelStyle.VOIMA, PanelThemeId.VOIMATHOR, bright = true, soften = false)
    @Test fun wallpaper_voima_voimathor_bright_soft() =
        wallpaper("voima_voimathor_bright_soft", PanelStyle.VOIMA, PanelThemeId.VOIMATHOR, bright = true, soften = true)

    private fun wallpaper(name: String, style: PanelStyle, theme: Int, bright: Boolean, soften: Boolean) {
        out()
        val source = File(ctx.cacheDir, "sample.png")
        val photo = Bitmap.createBitmap(1240, 1080, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(photo)
        canvas.drawColor(0xffe44441.toInt())
        val paint = android.graphics.Paint().apply { color = 0xff2365e9.toInt() }
        canvas.drawCircle(1170f, 880f, 890f, paint)
        paint.color = android.graphics.Color.WHITE
        canvas.drawCircle(1250f, 100f, 460f, paint)
        if (bright) {
            canvas.drawColor(android.graphics.Color.WHITE)
            paint.color = 0xffffdb71.toInt()
            canvas.drawCircle(520f, 530f, 450f, paint)
        } else {
            val random = kotlin.random.Random(42)
            repeat(800) {
                paint.color = random.nextInt() or 0xff000000.toInt()
                canvas.drawCircle(random.nextFloat() * 1240, random.nextFloat() * 1080, random.nextFloat() * 38, paint)
            }
        }
        paint.color = android.graphics.Color.RED
        canvas.drawRect(0f, 0f, 48f, 48f, paint)
        source.outputStream().use { photo.compress(Bitmap.CompressFormat.PNG, 100, it) }
        photo.recycle()
        try {
            runBlocking { PanelWallpaper.replace(ctx, runtime.prefs, android.net.Uri.fromFile(source)) }
            runtime.prefs.putBoolean(PanelWallpaper.SOFTEN, soften)
            render(name, 1, theme = theme, style = style, playing = true, steady = bright, wallpaper = true)
        } finally {
            source.delete()
            runBlocking { PanelWallpaper.replace(ctx, runtime.prefs, null) }
        }
    }

    /** Voimathor's own wallpapers, on a dark and a light theme. */
    private fun preset(preset: fi.voima.thor.panel.ui.WallpaperPreset, theme: Int, suffix: String) {
        out()
        PanelWallpaper.pick(ctx, runtime.prefs, preset)
        // In memory before the panel asks for it, so the picture is there in the first frame.
        val drawn = PanelWallpaper.load(ctx, runtime.prefs.getLong(PanelWallpaper.VERSION, 0))
        try {
            render("preset_${preset.name.lowercase()}_$suffix", 1, theme = theme, playing = true)
        } finally {
            org.junit.Assert.assertEquals(1240, drawn?.width)
            runBlocking { PanelWallpaper.replace(ctx, runtime.prefs, null) }
        }
    }
    @Test fun presetCoast() = preset(fi.voima.thor.panel.ui.WallpaperPreset.COAST, PanelThemeId.VOIMATHOR, "light")
    @Test fun presetPeaks() = preset(fi.voima.thor.panel.ui.WallpaperPreset.PEAKS, PanelThemeId.DARK, "dark")
    @Test fun presetUnderwater() = preset(fi.voima.thor.panel.ui.WallpaperPreset.UNDERWATER, PanelThemeId.DARK, "dark")
    @Test fun presetSunset() = preset(fi.voima.thor.panel.ui.WallpaperPreset.SUNSET, PanelThemeId.DARK, "dark")
    @Test fun presetLights() = preset(fi.voima.thor.panel.ui.WallpaperPreset.LIGHTS, PanelThemeId.DARK, "dark")
    @Test fun presetNight() = preset(fi.voima.thor.panel.ui.WallpaperPreset.NIGHT, PanelThemeId.DARK, "dark")

    @Test fun closeApps() = render("close_apps", 1, dialog = PanelDialog.ConfirmCleanMemory, style = PanelStyle.VOIMA)
    @Test fun playing() = render("playing", 1, playing = true)
    @Test fun playingLight() = render("playing_light", 1, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA, playing = true)
    @Test fun fan() = render("fan", 1, dialog = PanelDialog.FanControl, theme = PanelThemeId.STOCK_LIGHT)
    // In a game with Per-game settings on: before a choice ("Use global" selected) and after (same rows, new selection).
    @Test fun gameModeBefore() = render("game_mode_before", 1, dialog = PanelDialog.PerformanceMode, game = true, usesGlobal = true, modeId = 0)
    @Test fun gameMode() = render("game_mode", 1, dialog = PanelDialog.PerformanceMode, game = true, modeId = 2)
    @Test fun gameFanBefore() = render("game_fan_before", 1, dialog = PanelDialog.FanControl, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA, game = true, usesGlobal = true, fanId = 1)
    @Test fun gameFan() = render("game_fan", 1, dialog = PanelDialog.FanControl, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA, game = true)
    @Test fun gameFpsBefore() = render("game_fps_before", 1, dialog = PanelDialog.FpsTarget, game = true, usesGlobal = true)
    @Test fun gameFps() = render("game_fps", 1, dialog = PanelDialog.FpsTarget, game = true)
    // In a game with Per-game settings off: no "This game" and no "Use global".
    @Test fun gameOffMode() = render("game_off_mode", 1, dialog = PanelDialog.PerformanceMode, modeId = 2)
    @Test fun underclocks() = render("underclocks", 1, dialog = PanelDialog.PerformanceMode, modeId = 6, game = true, underclocks = true)
    @Test fun gameOffFan() = render("game_off_fan", 1, dialog = PanelDialog.FanControl, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA, fanId = 5)
    @Test fun gameOffFps() = render("game_off_fps", 1, dialog = PanelDialog.FpsTarget, fpsNoteOverride = "")
    @Test fun replay() = render("replay", 1, dialog = PanelDialog.InstantReplay, theme = PanelThemeId.AURORA)
    @Test fun fpsTarget() = render("fps_target", 1, dialog = PanelDialog.FpsTarget)
    @Test fun voimaFpsTarget() = render("voima_fps_target", 1, dialog = PanelDialog.FpsTarget, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA)
    @Test fun themes() = render("themes", 1, dialog = PanelDialog.ThemeMode, theme = PanelThemeId.DARK)
    @Test fun record() = render("record", 1, dialog = PanelDialog.ScreenRecord)
    @Test fun voimaRecord() = render("voima_record", 1, dialog = PanelDialog.ScreenRecord, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA)
    @Test fun screenshot() = render("screenshot", 1, dialog = PanelDialog.Screenshot)
    @Test fun closeTip() = render("close_tip", 1, dialog = PanelDialog.CloseBottomScreenTip)

    // Voima Style: the same layout in Nunito and sentence case, across a spread of themes.
    @Test fun voimaMode() = render("voima_mode", 0, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA)
    @Test fun voimaSettings() = render("voima_settings", 1, theme = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA)
    @Test fun voimaSettingsOled() = render("voima_settings_dark_oled", 1, theme = PanelThemeId.DARK_OLED, style = PanelStyle.VOIMA)
    @Test fun voimaSettingsSunset() = render("voima_settings_sunset", 1, theme = PanelThemeId.SUNSET, style = PanelStyle.VOIMA)
    @Test fun voimaSettingsSakura() = render("voima_settings_sakura", 1, theme = PanelThemeId.SAKURA, style = PanelStyle.VOIMA)
    @Test fun voimaModeArcade() = render("voima_mode_arcade", 0, theme = PanelThemeId.ARCADE, style = PanelStyle.VOIMA)
    @Test fun voimaThemes() = render("voima_themes", 1, dialog = PanelDialog.ThemeMode, theme = PanelThemeId.PAPER, style = PanelStyle.VOIMA)
    @Test fun voimaFan() = render("voima_fan", 1, dialog = PanelDialog.FanControl, theme = PanelThemeId.FOREST, style = PanelStyle.VOIMA)
    @Test fun voimaScreenshot() = render("voima_screenshot", 1, dialog = PanelDialog.Screenshot, theme = PanelThemeId.STEEL, style = PanelStyle.VOIMA)
    @Test fun aynSettingsGold() = render("settings_gold", 1, theme = PanelThemeId.GOLD)
    @Test fun aynModeSand() = render("mode_sand", 0, theme = PanelThemeId.SAND)
    @Test fun mode() = render("mode", 0)
    @Test fun settings() = render("settings", 1)

    // Panel fonts at every text size: the two that are not a style's own, in both styles' letter case.
    @Test fun fredokaMode() = fontShot(PanelFont.FREDOKA, "mode", 0)
    @Test fun fredokaSettings() = fontShot(PanelFont.FREDOKA, "settings", 1, playing = true)
    @Test fun fredokaAllToggles() = fontShot(PanelFont.FREDOKA, "all_toggles", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.OFF))
    @Test fun fredokaLine() = fontShot(PanelFont.FREDOKA, "line", 1, PanelLayout(columns = 9, rows = 9, readouts = Readouts.LINE), playing = true)
    @Test fun fredokaFps() = fontShot(PanelFont.FREDOKA, "fps_target", 1, dialog = PanelDialog.FpsTarget)
    @Test fun fredokaReplay() = fontShot(PanelFont.FREDOKA, "replay", 1, dialog = PanelDialog.InstantReplay)
    @Test fun fredokaThemes() = fontShot(PanelFont.FREDOKA, "themes", 1, dialog = PanelDialog.ThemeMode)
    @Test fun fredokaAyn() = fontShot(PanelFont.FREDOKA, "settings_ayn", 1, playing = true, style = PanelStyle.AYN)
    @Test fun fredokaAynMode() = fontShot(PanelFont.FREDOKA, "mode_ayn", 0, style = PanelStyle.AYN)
    @Test fun atkinsonMode() = fontShot(PanelFont.ATKINSON, "mode", 0)
    @Test fun atkinsonSettings() = fontShot(PanelFont.ATKINSON, "settings", 1, playing = true)
    @Test fun atkinsonAllToggles() = fontShot(PanelFont.ATKINSON, "all_toggles", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.OFF))
    @Test fun atkinsonLine() = fontShot(PanelFont.ATKINSON, "line", 1, PanelLayout(columns = 9, rows = 9, readouts = Readouts.LINE), playing = true)
    @Test fun atkinsonFps() = fontShot(PanelFont.ATKINSON, "fps_target", 1, dialog = PanelDialog.FpsTarget)
    @Test fun atkinsonReplay() = fontShot(PanelFont.ATKINSON, "replay", 1, dialog = PanelDialog.InstantReplay)
    @Test fun atkinsonThemes() = fontShot(PanelFont.ATKINSON, "themes", 1, dialog = PanelDialog.ThemeMode)
    @Test fun atkinsonAyn() = fontShot(PanelFont.ATKINSON, "settings_ayn", 1, playing = true, style = PanelStyle.AYN)
    @Test fun atkinsonAynMode() = fontShot(PanelFont.ATKINSON, "mode_ayn", 0, style = PanelStyle.AYN)
    @Test fun pixelifyMode() = fontShot(PanelFont.PIXELIFY, "mode", 0)
    @Test fun pixelifySettings() = fontShot(PanelFont.PIXELIFY, "settings", 1, playing = true)
    @Test fun pixelifyAllToggles() = fontShot(PanelFont.PIXELIFY, "all_toggles", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.OFF))
    @Test fun pixelifyLine() = fontShot(PanelFont.PIXELIFY, "line", 1, PanelLayout(columns = 9, rows = 9, readouts = Readouts.LINE), playing = true)
    @Test fun pixelifyFps() = fontShot(PanelFont.PIXELIFY, "fps_target", 1, dialog = PanelDialog.FpsTarget)
    @Test fun pixelifyThemes() = fontShot(PanelFont.PIXELIFY, "themes", 1, dialog = PanelDialog.ThemeMode)
    @Test fun pixelifyAyn() = fontShot(PanelFont.PIXELIFY, "settings_ayn", 1, playing = true, style = PanelStyle.AYN)
    @Test fun pixelifyAynMode() = fontShot(PanelFont.PIXELIFY, "mode_ayn", 0, style = PanelStyle.AYN)
    @Test @Config(sdk = [33], qualifiers = "+$SHOT_LANGUAGE") fun pixelifyOtherLanguage() = fontShot(PanelFont.PIXELIFY, "settings_other_language", 1, playing = true)
    @Test fun robotoVoima() = fontShot(PanelFont.ROBOTO, "settings", 1, playing = true)
    @Test fun nunitoAyn() = fontShot(PanelFont.NUNITO, "settings_ayn", 1, playing = true, style = PanelStyle.AYN)

    private fun fontShot(
        font: PanelFont, name: String, tab: Int, layout: PanelLayout = PanelLayout(), dialog: PanelDialog? = null,
        playing: Boolean = false, style: PanelStyle = PanelStyle.VOIMA,
    ) = render("font_${font.name.lowercase()}_$name", tab, layout, dialog, theme = PanelThemeId.DARK, style = style, font = font, playing = playing)

    // The Custom theme: the default picks, light cards on a dark background, and black cards that need their hairline.
    @Test fun customDefault() = render("custom_default", 1, theme = PanelThemeId.CUSTOM, style = PanelStyle.VOIMA, playing = true)
    @Test fun customLightCards() = render(
        "custom_light_cards", 1, theme = PanelThemeId.CUSTOM, style = PanelStyle.VOIMA, playing = true,
        customColors = CustomThemeColors(CustomSwatches.BACKGROUNDS[4].argb, CustomSwatches.CARDS[7].argb, CustomSwatches.TEXTS[5].argb),
    )
    @Test fun customBlackCards() = render(
        "custom_black_cards", 0, theme = PanelThemeId.CUSTOM, style = PanelStyle.AYN,
        customColors = CustomThemeColors(CustomSwatches.BACKGROUNDS[0].argb, CustomSwatches.CARDS[0].argb, CustomSwatches.TEXTS[2].argb),
    )
    @Test fun customThemes() = render("custom_themes", 1, dialog = PanelDialog.ThemeMode, theme = PanelThemeId.CUSTOM, style = PanelStyle.VOIMA)

    // One color: the whole panel from it, light for a pale one.
    private fun oneColour(name: String, argb: Long, tab: Int = 1, dialog: PanelDialog? = null, style: PanelStyle = PanelStyle.AYN) = render(
        "one_colour_$name", tab, dialog = dialog, theme = PanelThemeId.ONE_COLOUR, style = style, playing = true,
        customColors = CustomThemeColors.DEFAULT.copy(tint = argb.toInt()),
    )
    @Test fun oneColourBlue() = oneColour("dark_blue", 0xFF2F74D8)
    @Test fun oneColourBlueVoima() = oneColour("dark_blue_voima", 0xFF2F74D8, style = PanelStyle.VOIMA)
    @Test fun oneColourRed() = oneColour("dark_red", 0xFFE02020)
    @Test fun oneColourRedMode() = oneColour("dark_red_mode", 0xFFE02020, tab = 0)
    @Test fun oneColourGreen() = oneColour("dark_green", 0xFF20C060)
    @Test fun oneColourYellow() = oneColour("dark_yellow", 0xFFFFD000)
    @Test fun oneColourBlack() = oneColour("dark_black", 0xFF000000)
    @Test fun oneColourPink() = oneColour("light_pink", 0xFFFFB8D8)
    @Test fun oneColourPinkMode() = oneColour("light_pink_mode", 0xFFFFB8D8, tab = 0, style = PanelStyle.VOIMA)
    @Test fun oneColourMint() = oneColour("light_mint", 0xFFB0F0D0)
    @Test fun oneColourLavender() = oneColour("light_lavender", 0xFFC8C0FF)
    @Test fun oneColourFanRed() = oneColour("dark_red_fan", 0xFFE02020, dialog = PanelDialog.FanControl)
    @Test fun oneColourFanPink() = oneColour("light_pink_fan", 0xFFFFB8D8, dialog = PanelDialog.FanControl)
    @Test fun oneColourThemes() = oneColour("themes", 0xFF2F74D8, dialog = PanelDialog.ThemeMode)

    @Test fun modeBrightnessOnly() = render("mode_brightness_only", 0, PanelLayout(displayModes = false, volume = false))
    @Test fun modeNoDisplayModes() = render("mode_sliders_only", 0, PanelLayout(displayModes = false))
    @Test fun modeDisplayModesOnly() = render("mode_modes_only", 0, PanelLayout(brightness = false, volume = false))
    @Test fun noModePage() = render("no_mode_page", 0, PanelLayout(displayModes = false, brightness = false, volume = false))

    @Test fun maxBesideFps() = render("settings_fps_names_4x2", 1, PanelLayout(columns = 9, rows = 9))
    @Test fun maxBesideFpsNoNames() = render("settings_fps_nonames_5x3", 1, PanelLayout(columns = 9, rows = 9, toggleNames = false))
    @Test fun lineReadouts() = render("settings_line_4x3", 1, PanelLayout(columns = 9, rows = 9, readouts = Readouts.LINE))
    @Test fun noFps() = render("settings_nofps_6x2", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false))
    @Test fun noFpsLine() = render("settings_nofps_line_6x3", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.LINE))
    @Test fun allToggles() = render("settings_all_toggles_6x3", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.OFF))
    @Test fun allTogglesNoNames() = render("settings_all_nonames_7x4", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, toggleNames = false, readouts = Readouts.OFF))
    @Test fun sparse() = render("settings_nofps_3x1", 1, PanelLayout(columns = 3, rows = 1, fpsCard = false))

    /** Offered only with the display driver's file, which a test machine doesn't have. */
    private fun ultraBlack(name: String, on: Boolean) =
        render("ultra_black_$name", 1, firstTiles = listOf(QuickToggleTileUi(PanelTile.ULTRA_BLACK, active = on)))
    @Test fun ultraBlackOn() = ultraBlack("on", true)
    @Test fun ultraBlackOff() = ultraBlack("off", false)
    @Test @Config(sdk = [33], qualifiers = "+$SHOT_LANGUAGE") fun ultraBlackOtherLanguage() = ultraBlack(SHOT_LANGUAGE, true)

    @Test fun newTiles() {
        newTilesFirst()
        render("settings_new_tiles", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.LINE))
    }
}
