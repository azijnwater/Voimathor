package fi.voima.thor.recents

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import fi.voima.thor.SHOT_LANGUAGE
import fi.voima.thor.core.Thor
import fi.voima.thor.core.settings.ButtonLook
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.ui.components.FaceButtons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/** Draws the recent apps screen as the top screen shows it, for `VOIMA_SHOTS`. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-369dpi")
class RecentsRenderTest(private val language: String, private val theme: String) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun looks() = listOf("en", SHOT_LANGUAGE).flatMap { language -> listOf("notnight", "night").map { arrayOf(language, it) } }
    }

    @get:Rule(order = 0) val inLanguage = object : ExternalResource() {
        override fun before() = RuntimeEnvironment.setQualifiers("+$language-$theme")
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val long = if (language == "en") "Chronicles of the Northern Sea: The Lighthouse Keeper’s Last Winter" else "北海编年史：灯塔守望者的最后一个漫长冬天与归来的船队"
    private val names = mapOf("skate" to "Skate 3", "silk" to "Hollow Knight: Silksong", "sea" to long) +
        if (language == "en") mapOf("browser" to "Browser", "wallet" to "Wallet", "music" to "Music", "video" to "Videos", "files" to "Files", "home" to "") else mapOf("browser" to "浏览器", "wallet" to "钱包", "music" to "音乐", "video" to "视频", "files" to "文件", "home" to "")

    /** A real picture when there is one beside the tests, and else a made-up one. */
    private fun picture(name: String, width: Int, height: Int): Bitmap =
        javaClass.getResourceAsStream("/recents/$name.webp")?.use(BitmapFactory::decodeStream) ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            val seed = name.hashCode()
            Canvas(it).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), seed or (255 shl 24), seed * 31 or (255 shl 24), Shader.TileMode.CLAMP) })
        }

    private fun card(id: Int, what: String): AppCard {
        val bottom = what.endsWith("_")
        val name = what.removeSuffix("_")
        val w = if (bottom) 1240 else 1920
        return AppCard(id, name, names.getValue(name), if (bottom) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY).apply {
            picture = if (name == "wallet") Picture.None else Picture.Shot(picture(name, w, 1080).asImageBitmap())
            icon = picture("i-$name", 190, 190).asImageBitmap()
        }
    }

    private val row by lazy { RecentsRow(CoroutineScope(Dispatchers.Main), object : RowActions {
        override fun open(card: AppCard) = Unit
        override fun home() = Unit
        override fun move(card: AppCard, to: Int) = Unit
        override fun close(cards: List<AppCard>) = Unit
        override fun leaving() = Unit
        override fun gone() = Unit
    }) }
    private var backdrop by mutableStateOf<Backdrop>(Backdrop.Home)
    private var buttons by mutableStateOf(FaceButtons())
    private var alternativeHints by mutableStateOf(false)
    private var contentSet = false

    private fun show(apps: String, front: Boolean = true, alt: Boolean = false) {
        alternativeHints = alt
        val cards = apps.split(' ').filter { it.isNotEmpty() }.mapIndexed { i, a -> card(i + 1, a) }
        val homeApp = AppCard(-2, "cocoon", str(R.string.home_screen), Thor.TOP_DISPLAY, home = true).apply { picture = Picture.None }
        val bottomId = cards.firstOrNull { it.screen == Thor.BOTTOM_DISPLAY }?.id ?: -1
        row.fill(homeApp, cards, if (front && cards.isNotEmpty()) 1 else -1, bottomFrontId = bottomId)
        val shot = row.front?.picture
        backdrop = if (shot is Picture.Shot) Blur.of(shot.image.asAndroidBitmap()) else if (row.front != null) Backdrop.Plain else Backdrop.Home
        if (!contentSet) {
            contentSet = true
            val home = picture("home", 1920, 1080).asImageBitmap()
            rule.mainClock.autoAdvance = false
            rule.setContent { Box(Modifier.fillMaxSize()) { Image(home, null, Modifier.fillMaxSize()); RecentsScreen(row, buttons, alternativeHints) { backdrop } } }
        } else {
            rule.runOnUiThread { row.show() }
        }
    }

    private fun shot(name: String, after: Long = 1_500, subdir: String = "recents-$language-$theme") {
        rule.mainClock.advanceTimeBy(after)
        shadowOf(Looper.getMainLooper()).idleFor(after, TimeUnit.MILLISECONDS)
        rule.mainClock.advanceTimeByFrame()
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { root.draw(Canvas(bitmap)) }
        val dir = File(System.getenv("VOIMA_SHOTS") ?: return, subdir).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun threeApps() {
        show("skate silk browser_")
        shot("1-opening", 130)
        shot("2-open")
        rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) }
        shot("3-second")
        rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) }
        shot("5-third-bottom")
        rule.runOnUiThread { row.press(PadButton.Y); row.release(PadButton.Y) }
        shot("6-closing", 130)
        // Moving an app shows the bounce and morph briefly before closing.
        show("skate silk browser_")
        shot("4-before-move")
        rule.runOnUiThread { row.press(PadButton.X); row.release(PadButton.X) }
        shot("4-moved", 120)
    }

    @Test fun bottomSquareCards() {
        show("skate browser_ music_ sea_ wallet_")
        rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) }
        shot("24-bottom-focused")
        rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) }
        shot("25-bottom-between-bottoms")
        rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) }
        shot("26-bottom-long-name")
        rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) }
        shot("27-bottom-no-picture")
    }

    @Test fun longName() {
        show("sea skate browser_")
        shot("7-long")
        rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) }
        shot("8-long-left")
    }

    @Test fun noPicture() { show("wallet skate browser_"); shot("9-no-picture") }

    @Test fun homeCard() {
        show("skate silk browser_")
        rule.runOnUiThread { row.press(PadButton.LEFT); row.release(PadButton.LEFT) }
        shot("18-home-card")
        rule.runOnUiThread { row.touch(960f, 424f, 0); row.lift() }
        shot("19-going-home", 100)
    }

    /** A card under the finger: along the row, and on its way up. */
    @Test fun touched() {
        show("skate silk browser_ music_")
        shot("20-before")
        rule.runOnUiThread { row.touch(1300f, 424f, 0); row.drag(1000f, 424f, 100); row.drag(860f, 424f, 200) }
        shot("21-dragged", 100)
        rule.runOnUiThread { row.lift(at = 400) }
        shot("22-settled")
        rule.runOnUiThread { row.touch(960f, 424f, 0); row.drag(960f, 300f, 100); row.drag(960f, 220f, 200) }
        shot("23-swiped-up", 100)
    }

    @Test fun oneApp() { show("skate"); shot("10-one") }

    @Test fun eightApps() {
        show("skate silk browser_ music_ sea video files wallet_")
        shot("13-eight")
        repeat(4) { rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) } }
        shot("14-eight-fifth")
        repeat(3) { rule.runOnUiThread { row.press(PadButton.RIGHT); row.release(PadButton.RIGHT) } }
        shot("15-eight-last")
        rule.runOnUiThread { row.press(PadButton.Y) }
        shot("16-holding-y", 300)
    }

    /** Each look with each layout: the letters on the hints, and PlayStation's shapes. */
    @Test fun otherButtons() {
        show("skate silk")
        for (look in ButtonLook.entries) for (style in listOf(ControllerStyle.ODIN, ControllerStyle.XBOX)) {
            rule.runOnUiThread { buttons = FaceButtons(look, style) }
            shot("17-buttons-${look.name.lowercase()}-${style.name.lowercase()}")
        }
    }

    @Test fun fromHome() { show("skate silk browser_", front = false); shot("11-from-home") }

    @Test fun noApp() {
        show("")
        shot("12-none")
        rule.onNodeWithText(str(R.string.home_screen)).assertExists()
    }

    /** Renders both the built hint buttons and the icon-badge alternative for 1, 3, 8 apps, Home, and a long name. */
    @Test fun hintComparison() {
        val tag = "${language}_${if (theme == "night") "dark" else "light"}"
        for (alt in listOf(false, true)) {
            val prefix = if (alt) "alternative" else "built"
            show("skate", alt = alt)
            shot("${prefix}_1app_$tag", subdir = "hints")

            show("skate silk browser_", alt = alt)
            shot("${prefix}_3apps_$tag", subdir = "hints")

            rule.runOnUiThread { row.press(PadButton.LEFT); row.release(PadButton.LEFT) }
            shot("${prefix}_home_$tag", subdir = "hints")

            show("skate silk browser_ music_ sea video files wallet_", alt = alt)
            shot("${prefix}_8apps_$tag", subdir = "hints")

            show("sea skate browser_", alt = alt)
            shot("${prefix}_long_$tag", subdir = "hints")
        }
    }
}
