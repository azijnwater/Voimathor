package fi.voima.thor.shared

import android.content.Context
import androidx.annotation.WorkerThread
import fi.voima.thor.core.readText
import fi.voima.thor.core.settings.AppConfigBackup
import fi.voima.thor.lights.ChargingRule
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Speed
import fi.voima.thor.lights.enumOrNull
import fi.voima.thor.panel.model.PanelDetail
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.WallpaperPreset
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One line of the list. [id] names the setup's files. */
data class SharedSetupEntry(val id: String, val name: String, val by: String)

/** A setup somebody shared. [look] holds only values that were checked, in the form of a backup. */
class SharedSetup internal constructor(val name: String, val by: String, internal val look: JSONObject)

/** Opens a file of the shared setups by its place in the repository. Throws when it can't. */
fun interface SharedSetupFiles {
    fun open(path: String): InputStream
}

/** Reads the shared setups. A file that is missing, too large or not one of ours is null. */
@WorkerThread
class SharedSetups(private val files: SharedSetupFiles) {
    fun list(): List<SharedSetupEntry>? = read("index.json", MAX_LIST_BYTES)?.let(SharedSetupFormat::list)

    fun setup(id: String): SharedSetup? =
        if (SharedSetupFormat.isId(id)) read("setups/$id.json", MAX_SETUP_BYTES)?.let(SharedSetupFormat::setup) else null

    private fun read(path: String, maxBytes: Int): String? = runCatching { files.open(path).readText(maxBytes) }.getOrNull()

    companion object {
        /** A placeholder that can never answer: the repository doesn't exist yet and nothing opens this. */
        const val ADDRESS = "https://setups.invalid/"
        const val MAX_LIST_BYTES = 256 * 1024
        const val MAX_SETUP_BYTES = 16 * 1024
    }
}

/** The files' format. They come from strangers: only what is known and in range is taken. */
internal object SharedSetupFormat {
    private const val SETUP = "voimathor-shared-setup"
    private const val LIST = "voimathor-shared-setups"
    private const val VERSION = 1
    private const val MAX_NAME = 40
    private const val MAX_COLUMNS = 7
    private const val MAX_ROWS = 4
    /** What a layout without pages says about its parts. */
    private val PLACES = listOf("fpsCard", "readouts", "displayModes", "brightness", "volume")
    private val ID = Regex("[a-z0-9][a-z0-9-]{0,39}")

    fun isId(text: String) = ID.matches(text)

    /** Entries this version can't read are left out. */
    fun list(text: String): List<SharedSetupEntry>? = runCatching {
        val all = root(text, LIST)?.optJSONArray("setups") ?: return null
        (0 until all.length()).mapNotNull { i ->
            val o = all.optJSONObject(i) ?: return@mapNotNull null
            if (o.optString("kind") != "panel" || o.optInt("version") != VERSION) return@mapNotNull null
            val id = o.optString("id").takeIf(::isId) ?: return@mapNotNull null
            SharedSetupEntry(id, name(o.opt("name")) ?: return@mapNotNull null, name(o.opt("by")).orEmpty())
        }.distinctBy { it.id }
    }.getOrNull()

    /** Null when nothing in it can be used. The nesting of a hostile file can overflow the stack, which this catches too. */
    fun setup(text: String): SharedSetup? = runCatching {
        val o = root(text, SETUP) ?: return null
        val look = JSONObject()
        o.optJSONObject("panel")?.let(::panel)?.takeIf { it.length() > 0 }?.let { look.put("panel", it) }
        o.optJSONObject("lights")?.optJSONObject("look")?.let(::sticks)?.let {
            look.put("lights", JSONObject().put("manage", true).put("look", it))
        }
        if (look.length() == 0) null else SharedSetup(name(o.opt("name")) ?: return null, name(o.opt("by")).orEmpty(), look)
    }.getOrNull()

    private fun root(text: String, format: String): JSONObject? =
        JSONObject(text).takeIf { it.optString("format") == format && it.optInt("version") == VERSION }

    private fun panel(o: JSONObject) = JSONObject().apply {
        o.optJSONObject("layout")?.let(::layout)?.let { put("layout", it) }
        o.optJSONObject("tiles")?.let(::tiles)?.let { put("tiles", it) }
        val theme = o.int("themeId")?.takeIf { it in PanelThemes.ALL_THEME_IDS }
        if (theme != null) {
            put("themeId", theme)
            if (PanelThemeId.supportsCustomAccent(theme)) o.int("customAccentArgb")?.let { put("customAccentArgb", opaque(it)) }
            val own = when (theme) {
                PanelThemeId.CUSTOM -> listOf("background", "card", "text")
                PanelThemeId.ONE_COLOUR -> listOf("tint")
                else -> emptyList()
            }
            if (own.isNotEmpty()) o.optJSONObject("customTheme")?.let { c ->
                put("customTheme", JSONObject().apply {
                    for (key in own) c.int(key)?.let { put(key, opaque(it)) }
                })
            }
        }
        o.int("panelStyle")?.takeIf { id -> PanelStyle.entries.any { it.id == id } }?.let { put("panelStyle", it) }
        o.int("panelFont")?.takeIf { id -> PanelFont.entries.any { it.id == id } }?.let { put("panelFont", it) }
        for (key in listOf("overlayTransparencyPercent", "overlayCardTransparencyPercent", "overlayBlurPercent")) {
            o.int(key)?.let { put(key, it.coerceIn(0, 100)) }
        }
        val wallpaper = o.optString("wallpaper")
        if (wallpaper == AppConfigBackup.NO_WALLPAPER || WallpaperPreset.entries.any { it.name == wallpaper }) {
            put("wallpaper", wallpaper)
            put("wallpaperSoften", o.optBoolean("wallpaperSoften", false))
        }
    }

    /** Only what the file says, so the rest stays the player's. Null when no part is left on either page, or nothing at all. */
    private fun layout(o: JSONObject): JSONObject? {
        val l = AppConfigBackup.parseLayout(o)
        val pages = l.pages
        if (o.has("pages") && pages.orEmpty().flatten().isEmpty()) return null
        val places = PLACES.filter { if (it == "readouts") enumOrNull<Readouts>(o.optString(it)) != null else o.opt(it) is Boolean }
        val keys = buildList {
            for (key in listOf("columns", "rows")) if (o.int(key) != null) add(key)
            if (o.opt("toggleNames") is Boolean) add("toggleNames")
            if (o.optJSONArray("hidden") != null) add("hidden")
            addAll(if (pages != null) PLACES + "pages" else places)
        }
        if (keys.isEmpty()) return null
        // withPages keeps the older fields in step with the pages, whatever the file says.
        val all = AppConfigBackup.exportLayout(
            (if (pages != null) PanelLayout().withPages(pages) else l).copy(
                columns = l.columns.coerceIn(1, MAX_COLUMNS),
                rows = l.rows.coerceIn(1, MAX_ROWS),
                toggleNames = l.toggleNames,
                hidden = l.hidden.filterTo(mutableSetOf()) { key -> PanelDetail.entries.any { it.key == key } },
            ),
        )
        return JSONObject(all, keys.toTypedArray()).apply {
            // Without pages these stand for the fixed places, so places the player gave must not stay.
            if (pages == null && places.isNotEmpty()) put("pages", AppConfigBackup.FIXED_PAGES)
        }
    }

    /** Shows the file's tiles and no others: one its app didn't know stays off. Null when none is left. */
    private fun tiles(o: JSONObject): JSONObject? {
        fun keys(name: String) = TileOrder.parseCsv(o.optString(name)).filter { it in PanelTile.allKeys }
        val order = keys("order")
        val shown = order - keys("disabled").toSet()
        if (shown.isEmpty()) return null
        return JSONObject()
            .put("order", TileOrder.toCsv(order))
            .put("disabled", TileOrder.toCsv(PanelTile.allKeys - shown.toSet()))
            .put("known", TileOrder.toCsv(PanelTile.allKeys))
            .put("pageStarts", TileOrder.toCsv(keys("pageStarts")))
    }

    /** Only what the effect uses, so the player's own colours stay under one without any. Null without a known effect. */
    private fun sticks(o: JSONObject): JSONObject? {
        val effect = enumOrNull<Effect>(o.optString("effect")) ?: return null
        val out = JSONObject().put("effect", effect.name)
        if (effect.usesColours) {
            val left = Rgb.parse(o.optString("left")) ?: return null
            val right = Rgb.parse(o.optString("right"))
            out.put("same", right == null || o.optBoolean("same", true)).put("left", left.hex).put("right", (right ?: left).hex)
        }
        if (effect.usesSpeed) enumOrNull<Speed>(o.optString("speed"))?.let { out.put("speed", it.name) }
        enumOrNull<ChargingRule>(o.optString("whileCharging"))?.let { out.put("whileCharging", it.name) }
        return out
    }

    /** One line without characters that hide, reorder or break text. Null when nothing is left. */
    private fun name(value: Any?): String? {
        val out = StringBuilder()
        (value as? String ?: return null).codePoints().forEach { c ->
            when (Character.getType(c).toByte()) {
                Character.CONTROL, Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR ->
                    if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> Unit
                else -> out.appendCodePoint(c)
            }
        }
        val length = out.codePointCount(0, out.length).coerceAtMost(MAX_NAME)
        return out.substring(0, out.offsetByCodePoints(0, length)).trim().ifEmpty { null }
    }

    private fun JSONObject.int(key: String): Int? = (opt(key) as? Number)?.toInt()

    private fun opaque(argb: Int) = argb or (0xFF shl 24)
}

/** Uses a shared setup, and brings back what the player had before it. */
@WorkerThread
object SharedSetupUse {
    private fun file(context: Context) = File(context.noBackupFilesDir, "before-shared-setup.json")

    fun canGoBack(context: Context): Boolean = file(context).exists()

    /**
     * Saves the player's look, then puts [setup] over it. False when it failed; nothing changed unless [canGoBack]. A second
     * setup right after the first keeps the way back to the player's own. After a change of theirs, that is what is saved.
     */
    @Synchronized fun use(context: Context, setup: SharedSetup): Boolean = runCatching {
        val now = current(context)
        val last = read(context)?.takeIf { !it.has("used") || it.getString("used") == now.toString() }?.optJSONObject("before")
        if (last == null && now.has(PHOTO)) PanelWallpaper.keepPhoto(context)
        val saved = JSONObject().put("before", last ?: now)
        write(context, saved)
        AppConfigBackup.applyLook(context, setup.look)
        write(context, saved.put("used", current(context).toString()))
    }.isSuccess

    /** False when there is nothing to go back to, or it failed; then it can be tried again. */
    @Synchronized fun goBack(context: Context): Boolean = runCatching {
        val before = read(context)?.optJSONObject("before") ?: return false
        AppConfigBackup.applyLook(context, before)
        if (before.has(PHOTO)) PanelWallpaper.bringBackPhoto(context, PanelRuntime.get(context).prefs)
        check(file(context).delete())
    }.isSuccess

    /** The look now, with what tells the photo apart, so a new one counts as a change. */
    private fun current(context: Context): JSONObject {
        val photo = PanelWallpaper.photoId(context, PanelRuntime.get(context).prefs)
        return AppConfigBackup.exportLook(context).apply { photo?.let { put(PHOTO, it) } }
    }

    private fun read(context: Context): JSONObject? =
        runCatching { JSONObject(file(context).readText()) }.getOrNull()

    /** Whole or not at all, and throws when it can't: nothing may change before the player's look is saved. */
    private fun write(context: Context, o: JSONObject) {
        val tmp = File(context.noBackupFilesDir, "before-shared-setup.tmp")
        tmp.writeText(o.toString())
        Files.move(tmp.toPath(), file(context).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private const val PHOTO = "photo"
}
