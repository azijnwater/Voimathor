package fi.voima.thor.shared

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.settings.AppConfigBackup
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Speed
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.WallpaperPreset
import fi.voima.thor.power.facade.VoimaPower
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharedSetupsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val runtime get() = PanelRuntime.get(ctx)
    private val lights get() = fi.voima.thor.lights.VoimaLights.of(ctx).store.value
    private val local = SharedSetups { path -> javaClass.getResourceAsStream("/shared-setups/$path")!! }
    private val example get() = local.setup("aurora-sliders")!!

    @Before fun setUp() {
        LightsUiFakes.install(ctx, manage = false)
        PanelWallpaper.remove(ctx, runtime.prefs)
    }

    @After fun tearDown() = LightsUiFakes.uninstall()

    // ---- Reading ----

    @Test fun theListLeavesOutWhatThisVersionDoesNotKnow() {
        assertEquals(listOf(SharedSetupEntry("aurora-sliders", "Aurora sliders", "Sample player")), local.list())

        val good = """{"id":"a","kind":"panel","version":1,"name":"A"}"""
        fun ids(entries: String) = SharedSetupFormat.list("""{"format":"voimathor-shared-setups","version":1,"setups":[$entries]}""")?.map { it.id }
        assertEquals(listOf("a"), ids("""$good,$good,{"id":"b","kind":"panel","version":2,"name":"B"},7,null,[],{}"""))
        for (id in listOf("../a", "a/b", "A", "", "-a", "a.json", "a\\n", "a".repeat(41), "%2e%2e")) {
            assertEquals(id, emptyList<String>(), ids("""{"id":"$id","kind":"panel","version":1,"name":"A"}"""))
        }
        assertNull(SharedSetupFormat.list("""{"format":"voimathor-shared-setups","version":2,"setups":[$good]}"""))
    }

    @Test fun onlyAPlainIdOpensAFile() {
        val opened = mutableListOf<String>()
        val setups = SharedSetups { path -> opened += path; "".byteInputStream() }
        for (id in listOf("../../secret", "/etc/hosts", "https://x", "a b", "")) assertNull(setups.setup(id))
        assertEquals(emptyList<String>(), opened)
        assertNull(setups.setup("fine-1"))
        assertEquals(listOf("setups/fine-1.json"), opened)
    }

    @Test fun aFileThatNeverEndsIsNotReadToTheEnd() {
        var read = 0L
        val endless = object : InputStream() {
            override fun read(): Int { read++; return '['.code }
        }
        assertNull(SharedSetups { endless }.setup("a"))
        assertTrue("$read bytes", read <= SharedSetups.MAX_SETUP_BYTES + 1L)
        read = 0
        assertNull(SharedSetups { endless }.list())
        assertTrue("$read bytes", read <= SharedSetups.MAX_LIST_BYTES + 1L)
    }

    @Test fun brokenFilesAreNoSetups() {
        val nothing = """{"format":"voimathor-shared-setup","version":1,"name":"A","""
        val broken = listOf(
            "", " ", "null", "[]", "7", "\u0000\u0001\u0002", "{", """{"format":""", "<html></html>",
            "[".repeat(SharedSetups.MAX_SETUP_BYTES), """{"a":""".repeat(SharedSetups.MAX_SETUP_BYTES / 5),
            """{"format":"voimathor-config","version":1,"name":"A","panel":{"themeId":106}}""",
            """{"format":"voimathor-shared-setup","version":2,"name":"A","panel":{"themeId":106}}""",
            """{"format":"voimathor-shared-setup","name":"A","panel":{"themeId":106}}""",
            """{"format":"voimathor-shared-setup","version":1,"panel":{"themeId":106}}""",
            """{"format":"voimathor-shared-setup","version":1,"name":7,"panel":{"themeId":106}}""",
            nothing + """"panel":{}}""", nothing + """"panel":[],"lights":"x"}""", nothing + """"panel":null}""",
            nothing + """"panel":{"themeId":5000,"wallpaper":"/sdcard/a.jpg","panelStyle":9,"panelFont":-1}}""",
            nothing + """"panel":{"layout":{"pages":"x|y"},"tiles":{"order":"x,y"}}}""",
            nothing + """"game":{"mode":"HIGH"}}""",
            nothing + """"lights":{"look":{"effect":"STROBE"}}}""",
            nothing + """"lights":{"look":{"effect":"STATIC","left":"red"}}}""",
        )
        for (text in broken) {
            assertNull(text.take(120), SharedSetupFormat.setup(text))
            assertNull(text.take(120), SharedSetupFormat.list(text))
        }
        assertNull(SharedSetups { error("offline") }.list())
        assertNull(SharedSetups { "\u00ff\u00fe".toByteArray(Charsets.ISO_8859_1).inputStream() }.setup("a"))
    }

    @Test fun namesAreOneCleanLine() {
        fun name(json: String) = SharedSetupFormat.setup(
            """{"format":"voimathor-shared-setup","version":1,"name":$json,"by":$json,"panel":{"themeId":106}}""",
        )?.also { assertEquals(it.name, it.by) }?.name
        assertEquals("a b c", name(""""  a\n\u0000\t b\u2028c  """"))
        assertEquals("abc", name(""""a\u202eb\u200b\ufeffc""""))
        assertEquals("ab", name(""""a\ud83db""""))
        assertEquals("雷神 😀", name(""""雷神 😀""""))
        assertEquals("😀".repeat(40), name("\"${"😀".repeat(500)}\""))
        assertNull(name(""""\u202e \n""""))
        assertNull(name("null"))
        assertNull(name("""{"a":1}"""))
    }

    /** What a file may not set never gets past the reader, and wrong values end in range. */
    @Test fun onlyKnownValuesInRangeAreTaken() {
        val o = JSONObject(javaClass.getResource("/shared-setups/setups/aurora-sliders.json")!!.readText())
        o.put("power", JSONObject().put("customGpu", 1)).put("game", JSONObject())
        val panel = o.getJSONObject("panel")
        panel.put("hwPressAction", "OPEN_APP com.example.app").put("swapStayApps", JSONArray(listOf("com.example")))
            .put("replaceStockPreferred", false).put("overlayTransparencyPercent", 100_000).put("overlayBlurPercent", -4)
            .put("themeId", PanelThemeId.CUSTOM).put("customAccentArgb", 0x00123456)
            .put("customTheme", JSONObject().put("background", 0).put("card", 1e300).put("text", "x"))
        panel.getJSONObject("layout").put("columns", Int.MAX_VALUE).put("rows", -9).put("startPage", "MODE")
            .put("fpsCard", false).put("hidden", JSONArray(listOf("cpu", "x".repeat(500), null)))
            .put("pages", "volume,0,0,99,99;brightness,-1,0,5,6;nope,0,0,5,5|fps,0,0,4,6;fps,4,0,4,6;tiles,3,0,7,7;gauges,4,0,6,3")
        panel.getJSONObject("tiles").put("order", "wifi,com.example.app/.Main,wifi," + "x,".repeat(2_000) + "mute").put("disabled", "").put("known", "x")
        o.getJSONObject("lights").put("presets", JSONArray()).put("inGame", "OFF").getJSONObject("look").put("right", "#12").put("speed", "WARP")

        val look = SharedSetupFormat.setup(o.toString())!!.look
        assertEquals(setOf("panel", "lights"), look.keys().asSequence().toSet())
        val p = look.getJSONObject("panel")
        assertEquals(
            setOf(
                "layout", "tiles", "themeId", "panelStyle", "panelFont", "customAccentArgb", "customTheme",
                "overlayTransparencyPercent", "overlayCardTransparencyPercent", "overlayBlurPercent", "wallpaper", "wallpaperSoften",
            ),
            p.keys().asSequence().toSet(),
        )
        assertEquals(100, p.getInt("overlayTransparencyPercent"))
        assertEquals(0, p.getInt("overlayBlurPercent"))
        assertEquals(0xFF123456.toInt(), p.getInt("customAccentArgb"))
        assertEquals(0xFF000000.toInt(), p.getJSONObject("customTheme").getInt("background"))
        assertFalse(p.getJSONObject("customTheme").has("text"))
        val layout = AppConfigBackup.parseLayout(p.getJSONObject("layout"))
        assertEquals(7 to 1, layout.columns to layout.rows)
        assertEquals(setOf("cpu"), layout.hidden)
        assertEquals(listOf(emptyList(), listOf(PanelPart.FPS, PanelPart.GAUGES)), layout.pages!!.map { page -> page.map { it.part } })
        assertTrue("in step with the pages", layout.fpsCard)
        val tiles = p.getJSONObject("tiles")
        assertEquals("wifi,mute", tiles.getString("order"))
        assertEquals(PanelTile.allKeys - setOf("wifi", "mute"), tiles.getString("disabled").split(",").toSet())
        assertEquals(
            """{"effect":"BREATHE","same":true,"left":"#00E6FF","right":"#00E6FF"}""",
            look.getJSONObject("lights").getJSONObject("look").toString(),
        )
    }

    // ---- Using one, and going back ----

    @Test fun aSetupChangesTheLookAndNothingElse() {
        runtime.updateLayout { it.copy(startPage = StartPage.MODE) }
        runtime.prefs.putString(PanelPrefs.KEY_HW_PRESS_ACTION, "SCREENSHOT")
        val before = JSONObject(AppConfigBackup.exportJson(ctx))
        val power = VoimaPower.of(ctx).store.value

        assertTrue(SharedSetupUse.use(ctx, example))

        val shown = runtime.getTileOrderState().enabledKeys()
        assertEquals(listOf("wifi", "bluetooth", "performance_mode", "fan_control", "ambient_light"), shown)
        assertEquals(setOf("fan_control"), runtime.getTileOrderState().pageStarts)
        assertEquals(1, runtime.layout.value.pageOf(PanelPart.VOLUME))
        assertEquals(setOf("ram"), runtime.layout.value.hidden)
        assertEquals(PanelThemeId.AURORA, runtime.themeId)
        assertEquals(PanelStyle.VOIMA, runtime.panelStyle)
        assertEquals(20, runtime.overlayTransparencyPercent)
        assertEquals(WallpaperPreset.LIGHTS, WallpaperPreset.of(runtime.prefs.getLong(PanelWallpaper.VERSION, 0)))
        assertTrue(lights.manage)
        assertEquals(Effect.BREATHE to Speed.SLOW, lights.look.effect to lights.look.speed)
        assertEquals(Rgb.parse("#3F6BFF"), lights.look.right)

        assertEquals("the start page is the player's", StartPage.MODE, runtime.layout.value.startPage)
        assertEquals(power, VoimaPower.of(ctx).store.value)
        val after = JSONObject(AppConfigBackup.exportJson(ctx))
        for (section in listOf("core", "updater", "power", "sleep", "replay")) {
            assertEquals(section, before.getJSONObject(section).toString(), after.getJSONObject(section).toString())
        }
        val look = AppConfigBackup.exportLook(ctx).getJSONObject("panel").keys().asSequence().toSet()
        for (key in before.getJSONObject("panel").keys()) {
            if (key !in look) assertEquals(key, before.getJSONObject("panel").get(key).toString(), after.getJSONObject("panel").get(key).toString())
        }
    }

    @Test fun goingBackBringsBackTheWholeLookOnce() {
        runtime.themeId = PanelThemeId.SAKURA
        PanelWallpaper.pick(ctx, runtime.prefs, WallpaperPreset.NIGHT)
        val panel = AppConfigBackup.exportLook(ctx).toString()
        val stick = lights
        assertFalse(SharedSetupUse.canGoBack(ctx))
        assertFalse(SharedSetupUse.goBack(ctx))

        SharedSetupUse.use(ctx, example)
        // Set after the setup and not part of it, so going back leaves it.
        runtime.tempFahrenheit = true
        assertTrue(SharedSetupUse.canGoBack(ctx))
        assertTrue(SharedSetupUse.goBack(ctx))

        assertEquals(panel, AppConfigBackup.exportLook(ctx).toString())
        assertEquals(stick, lights)
        assertTrue(runtime.tempFahrenheit)
        assertFalse(SharedSetupUse.canGoBack(ctx))
    }

    @Test fun aSecondSetupKeepsTheWayBackToThePlayersOwn() {
        val own = AppConfigBackup.exportLook(ctx).toString()
        val other = SharedSetupFormat.setup("""{"format":"voimathor-shared-setup","version":1,"name":"B","panel":{"themeId":107,"wallpaper":"NONE"}}""")!!
        SharedSetupUse.use(ctx, example)
        SharedSetupUse.use(ctx, other)
        assertEquals(PanelThemeId.PHOSPHOR, runtime.themeId)
        assertEquals(0L, runtime.prefs.getLong(PanelWallpaper.VERSION, 0))
        SharedSetupUse.goBack(ctx)
        assertEquals(own, AppConfigBackup.exportLook(ctx).toString())

        // Changed after the first one: that is the player's own now.
        SharedSetupUse.use(ctx, example)
        runtime.themeId = PanelThemeId.PAPER
        val changed = AppConfigBackup.exportLook(ctx).toString()
        SharedSetupUse.use(ctx, other)
        SharedSetupUse.goBack(ctx)
        assertEquals(changed, AppConfigBackup.exportLook(ctx).toString())
    }

    private fun panelSetup(panel: String) =
        SharedSetupFormat.setup("""{"format":"voimathor-shared-setup","version":1,"name":"A","panel":$panel}""")!!

    /** What a setup leaves out stays, also inside the layout and the custom theme. */
    @Test fun whatALayoutOrCustomThemeLeavesOutStays() {
        runtime.updateLayout { it.copy(columns = 5, rows = 1, toggleNames = false, fpsCard = false, hidden = setOf("cpu")) }
        runtime.customThemeColors = CustomThemeColors(0xFF101010.toInt(), 0xFF202020.toInt(), 0xFF303030.toInt())
        val own = runtime.layout.value
        val look = AppConfigBackup.exportLook(ctx).toString()

        assertTrue(SharedSetupUse.use(ctx, panelSetup("""{"layout":{"rows":2,"columns":"many","readouts":"SOME","hidden":7}}""")))
        assertEquals(own.copy(rows = 2), runtime.layout.value)
        assertTrue(SharedSetupUse.use(ctx, panelSetup("""{"themeId":${PanelThemeId.CUSTOM},"customTheme":{"background":${0xFF445566.toInt()}}}""")))
        assertEquals(CustomThemeColors(0xFF445566.toInt(), 0xFF202020.toInt(), 0xFF303030.toInt()), runtime.customThemeColors)
        assertTrue(SharedSetupUse.use(ctx, panelSetup("""{"themeId":${PanelThemeId.ONE_COLOUR},"customTheme":{"card":1,"tint":${0x00778899}}}""")))
        assertEquals(
            CustomThemeColors(0xFF445566.toInt(), 0xFF202020.toInt(), 0xFF303030.toInt(), tint = 0xFF778899.toInt()),
            runtime.customThemeColors,
        )

        assertTrue(SharedSetupUse.goBack(ctx))
        assertEquals(look, AppConfigBackup.exportLook(ctx).toString())
    }

    /** Places the player gave the parts stay until a setup places them, and going back also undoes that. */
    @Test fun aLayoutPlacesThePartsOnlyWhenItSaysWhere() {
        val own = runtime.layout.value
        assertNull(own.pages)
        val places = panelSetup("""{"layout":{"pages":"volume,0,0,10,5|tiles,0,0,10,10"}}""")
        assertTrue(SharedSetupUse.use(ctx, places))
        val moved = runtime.layout.value
        assertNotNull(moved.pages)
        assertTrue(SharedSetupUse.use(ctx, panelSetup("""{"layout":{"rows":3}}""")))
        assertEquals(moved.copy(rows = 3), runtime.layout.value)
        // The form of a config whose player never moved a part.
        assertTrue(SharedSetupUse.use(ctx, panelSetup("""{"layout":{"fpsCard":false,"brightness":true}}""")))
        assertNull(runtime.layout.value.pages)
        assertFalse(PanelPart.FPS in runtime.layout.value)
        assertTrue(PanelPart.BRIGHTNESS in runtime.layout.value)

        assertTrue(SharedSetupUse.use(ctx, places))
        assertTrue(SharedSetupUse.goBack(ctx))
        assertEquals(own, runtime.layout.value)
    }

    private suspend fun choose(color: Int) {
        val photo = File(ctx.cacheDir, "photo.png")
        val bitmap = Bitmap.createBitmap(1240, 1080, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        PanelWallpaper.replace(ctx, runtime.prefs, Uri.fromFile(photo))
    }

    private fun shown() = PanelWallpaper.load(ctx, runtime.prefs.getLong(PanelWallpaper.VERSION, 0))!!.getPixel(600, 500)

    /** Removing a photo starts their count again, so the next one can have the version of the last. */
    @Test fun aNewPhotoWithTheVersionOfTheLastIsKept() = runBlocking {
        choose(Color.RED)
        val version = runtime.prefs.getLong(PanelWallpaper.VERSION, 0)
        assertTrue(SharedSetupUse.use(ctx, panelSetup("""{"panelStyle":1}""")))
        PanelWallpaper.remove(ctx, runtime.prefs)
        choose(Color.BLUE)
        assertEquals(version, runtime.prefs.getLong(PanelWallpaper.VERSION, 0))
        assertTrue(Color.blue(shown()) > 200)

        assertTrue(SharedSetupUse.use(ctx, example))
        assertTrue(SharedSetupUse.goBack(ctx))
        assertTrue("the new photo", Color.blue(shown()) > 200)
    }

    /** A drawn wallpaper deletes the photo, so the photo is kept aside. */
    @Test fun goingBackBringsBackThePhoto() = runBlocking {
        choose(Color.RED)
        val soften = runtime.prefs.getBoolean(PanelWallpaper.SOFTEN, true)

        SharedSetupUse.use(ctx, example)
        choose(Color.BLUE)
        assertTrue(Color.blue(shown()) > 200)
        assertTrue(SharedSetupUse.goBack(ctx))

        assertTrue(runtime.prefs.getLong(PanelWallpaper.VERSION, 0) > 0)
        assertTrue("the first photo, not the one in memory", Color.red(shown()) > 200)
        assertEquals(soften, runtime.prefs.getBoolean(PanelWallpaper.SOFTEN, !soften))
    }

    @Test fun nothingChangesWhenThePlayersLookCannotBeSaved() {
        val own = AppConfigBackup.exportLook(ctx).toString()
        val inTheWay = File(ctx.noBackupFilesDir, "before-shared-setup.tmp").apply { mkdirs() }
        assertFalse(SharedSetupUse.use(ctx, example))
        assertEquals(own, AppConfigBackup.exportLook(ctx).toString())
        assertFalse(SharedSetupUse.canGoBack(ctx))
        inTheWay.delete()
    }

    @Test fun everyThemeWallpaperAndEffectCanBeShared() {
        fun read(part: String) = SharedSetupFormat.setup("""{"format":"voimathor-shared-setup","version":1,"name":"A",$part}""")
        for (id in fi.voima.thor.panel.theme.PanelThemes.ALL_THEME_IDS) assertNotNull("$id", read(""""panel":{"themeId":$id}"""))
        for (w in WallpaperPreset.entries) assertNotNull(w.name, read(""""panel":{"wallpaper":"${w.name}"}"""))
        for (e in Effect.entries) assertNotNull(e.name, read(""""lights":{"look":{"effect":"$e","left":"#112233"}}"""))
    }
}
