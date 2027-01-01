package fi.voima.thor.panel.keyboard

import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import fi.voima.thor.R
import fi.voima.thor.core.str
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** The three things the bottom screen can be, in the order of the bar. */
enum class KeyboardMode(val id: String) {
    TYPE("type"), GAME("game"), TOUCHPAD("touchpad");

    companion object {
        /** The ones the player shows, in the bar's order. Never empty: nothing stored, or nothing known, means all three. */
        fun parse(stored: String?): List<KeyboardMode> {
            val ids = stored.orEmpty().split(',').map { it.trim() }.toSet()
            return entries.filter { it.id in ids }.ifEmpty { entries }
        }

        fun store(modes: Collection<KeyboardMode>): String = entries.filter { it in modes }.joinToString(",") { it.id }
    }
}

/** A page of the Type layout. */
enum class TypePage { LETTERS, SYMBOLS, MORE, NUMBERS, EMOJI }

/** Which letter order Type uses. [AUTO] follows the Thor's system language. */
enum class TypeLayout(val id: String) {
    AUTO("auto"),
    QWERTY("qwerty"),
    QWERTZ("qwertz"),
    AZERTY("azerty"),
    RUSSIAN("ru"),
    ;

    val label: String get() = when (this) {
        AUTO -> str(R.string.follow_system)
        QWERTY -> "QWERTY"
        QWERTZ -> "QWERTZ"
        AZERTY -> "AZERTY"
        RUSSIAN -> "Русский"
    }

    val lettersLabel: String get() = if (this == RUSSIAN) "абв" else "abc"

    /** Resolves [AUTO] against [locale] to one of the concrete letter orders. */
    fun resolve(locale: Locale = Locale.getDefault()): TypeLayout =
        if (this != AUTO) this else forLocale(locale)

    companion object {
        fun known(id: String?): TypeLayout? = entries.firstOrNull { it.id == id }
        fun fromId(id: String?): TypeLayout = known(id) ?: AUTO

        /** Picks the layout a language uses on phones; other languages stay on QWERTY. */
        fun forLocale(locale: Locale): TypeLayout = when (locale.language.lowercase(Locale.ROOT)) {
            "fr" -> AZERTY
            "ru" -> RUSSIAN
            "de", "cs", "sk", "hu", "hr", "sl", "bs", "sq", "lb" -> QWERTZ
            "nl" -> if (locale.country.equals("BE", ignoreCase = true)) AZERTY else QWERTY
            else -> QWERTY
        }

        /** The language of [system] that is typed with [latin]. English for QWERTY, which is everyone's. */
        fun latinLocale(latin: TypeLayout, system: List<Locale>): Locale =
            system.firstOrNull { latin != QWERTY && forLocale(it) == latin } ?: Locale.ENGLISH

        /** The Thor's own languages, the first one first, independent of Voimathor's app language. */
        fun systemLocales(context: Context): List<Locale> {
            val locales = runCatching { context.getSystemService(LocaleManager::class.java)?.systemLocales }.getOrNull()?.takeIf { !it.isEmpty }
                ?: Resources.getSystem().configuration.locales
            return List(locales.size()) { locales[it] }.ifEmpty { listOf(Locale.getDefault()) }
        }
    }
}

/** What Type types with: the player's own [latin] letters, or Russian. Only with [switches] a key beside Space changes between them. */
data class TypingLayouts(
    val latin: TypeLayout = TypeLayout.QWERTY,
    val switches: Boolean = false,
    val russian: Boolean = false,
    /** On that key while the Latin letters show. */
    val latinLabel: String = "EN",
) {
    val now: TypeLayout get() = if (russian) TypeLayout.RUSSIAN else latin

    companion object {
        /**
         * [choice] is the setting, and [before] what it was before Russian was chosen. [lastRussian] is where the language key left it, null when that is
         * what [choice] starts with.
         */
        fun of(choice: TypeLayout, before: TypeLayout, lastRussian: Boolean?, system: List<Locale>): TypingLayouts {
            val latin = (if (choice == TypeLayout.RUSSIAN) before else choice).takeIf { it != TypeLayout.AUTO }
                ?: system.map(TypeLayout::forLocale).firstOrNull { it != TypeLayout.RUSSIAN } ?: TypeLayout.QWERTY
            val switches = choice == TypeLayout.RUSSIAN || system.any { TypeLayout.forLocale(it) == TypeLayout.RUSSIAN }
            return TypingLayouts(
                latin,
                switches,
                russian = switches && lastRussian ?: (choice.resolve(system.first()) == TypeLayout.RUSSIAN),
                latinLabel = TypeLayout.latinLocale(latin, system).language.uppercase(Locale.ROOT),
            )
        }
    }
}

/** A character of the virtual keyboard: its Linux scan code and the modifiers it needs. */
data class ScanKey(val scan: Int, val shift: Boolean = false, val alt: Boolean = false)

/** Linux key codes, as the daemon's virtual keyboard sends them. */
object Scan {
    const val ESC = 1
    const val BACKSPACE = 14
    const val TAB = 15
    const val ENTER = 28
    const val CTRL = 29
    const val SHIFT = 42
    const val ALT = 56
    const val SPACE = 57

    /** Home and End of a line. */
    const val LINE_START = 102
    const val LINE_END = 107
    const val UP = 103
    const val PAGE_UP = 104
    const val LEFT = 105
    const val RIGHT = 106
    const val DOWN = 108
    const val PAGE_DOWN = 109
    const val INSERT = 110
    const val DELETE = 111

    /** Turns the digits into F keys. Only the layout knows it; it is never sent. */
    const val FN = 464

    /** F1 to F12. */
    val F = (59..68).toList() + 87 + 88

    /** Stands in for Linux's Q: a keyboard that has the real one makes Android restart apps. */
    const val Q = 183

    private val letters = mapOf(
        'q' to Q, 'w' to 17, 'e' to 18, 'r' to 19, 't' to 20, 'y' to 21, 'u' to 22, 'i' to 23, 'o' to 24, 'p' to 25,
        'a' to 30, 's' to 31, 'd' to 32, 'f' to 33, 'g' to 34, 'h' to 35, 'j' to 36, 'k' to 37, 'l' to 38,
        'z' to 44, 'x' to 45, 'c' to 46, 'v' to 47, 'b' to 48, 'n' to 49, 'm' to 50,
    )
    private val plain = letters + mapOf(
        '1' to 2, '2' to 3, '3' to 4, '4' to 5, '5' to 6, '6' to 7, '7' to 8, '8' to 9, '9' to 10, '0' to 11,
        '-' to 12, '=' to 13, '[' to 26, ']' to 27, ';' to 39, '\'' to 40, '`' to 41, '\\' to 43, ',' to 51, '.' to 52,
        '/' to 53, ' ' to SPACE,
    )
    private val shifted = mapOf(
        '!' to '1', '@' to '2', '#' to '3', '$' to '4', '%' to '5', '^' to '6', '&' to '7', '*' to '8', '(' to '9',
        ')' to '0', '_' to '-', '+' to '=', '{' to '[', '}' to ']', ':' to ';', '"' to '\'', '~' to '`', '|' to '\\',
        '<' to ',', '>' to '.', '?' to '/',
    )

    /**
     * The keypad keys whose key map `voima_panel_keyboard.h` fills with Cyrillic. The first 19 letters use them
     * directly; the rest are on Alt, so the virtual keyboard needs no extra keys of its own (and avoids NUMPAD_ENTER).
     */
    private val cyrillicBase = "оеаинтсрвлкмдпуыьгз"
    private val cyrillicAlt = "бчйхжшюцщэфъёя"
    private val cyrillicScans = intArrayOf(
        55, 71, 72, 73, 74, 75, 76, 77, 78, 79,
        80, 81, 82, 83, 121, 98, 117, 179, 180,
    )
    private val cyrillic: Map<Char, ScanKey> = buildMap {
        cyrillicBase.forEachIndexed { i, c -> put(c, ScanKey(cyrillicScans[i])) }
        cyrillicAlt.forEachIndexed { i, c -> put(c, ScanKey(cyrillicScans[i], alt = true)) }
    }

    /** The key for [c]: ASCII on a US keyboard, Cyrillic on the remapped keypad keys. Null when there is none. */
    fun of(c: Char): ScanKey? {
        plain[c]?.let { return ScanKey(it) }
        letters[c.lowercaseChar()]?.let { return ScanKey(it, shift = true) }
        shifted[c]?.let { return ScanKey(plain.getValue(it), shift = true) }
        return cyrillic[c.lowercaseChar()]?.let { if (c.isUpperCase()) it.copy(shift = true) else it }
    }
}

/** What a key does. */
sealed interface KeyAct {
    /** Types [text]; Shift applies to letters. */
    data class Text(val text: String) : KeyAct

    /** Inserts an emoji into a text field; Shift never applies. */
    data class Emoji(val glyph: String) : KeyAct

    /** Switches the active group on the emoji page. */
    data class EmojiGroupTab(val group: EmojiGroup) : KeyAct

    /** A key of the virtual keyboard, down for as long as it is held. */
    data class Code(val scan: Int) : KeyAct

    /** Left (0) or right (1) mouse button, down for as long as it is held. */
    data class Mouse(val button: Int) : KeyAct
    data class Page(val page: TypePage) : KeyAct
    data class Mode(val mode: KeyboardMode) : KeyAct
    data class Suggestion(val index: Int) : KeyAct
    data object Paste : KeyAct
    data object DismissPaste : KeyAct
    data object Shift : KeyAct
    data object Backspace : KeyAct
    data object Enter : KeyAct
    data object Space : KeyAct
    data object SwitchLayout : KeyAct

    /** Goes with the next key: Ctrl, then A. Held, it goes with every key until the finger lifts. */
    data object StickyCtrl : KeyAct
    data object StickyAlt : KeyAct

    /** Turns the letters into F1 to F12, Home, End and the like for the next key. */
    data object StickyFn : KeyAct

    /** Shows the PC keys in the bar of a text field, or puts its own keys back. */
    data object PcKeys : KeyAct

    /** The arrows select while it is on. */
    data object Select : KeyAct
    data object Copy : KeyAct

    /** Puts in what was copied last, also when it is no longer offered. */
    data object PasteNow : KeyAct

    /** Held with another finger, or tapped for the next key or click; a double tap keeps it down. */
    data class Modifier(val scan: Int) : KeyAct
    data object Close : KeyAct
}

/** Where a key lies: plain, tinted or in the accent on a surface, in the slim bar, or straight on the background. */
enum class KeyRole { KEY, FUNCTION, ENTER, SLIM, BAR }

/** Drawn on a key instead of [Key.label]. */
enum class KeyIcon {
    KEYBOARD, GAME, TOUCHPAD, CLOSE, SHIFT, BACKSPACE, ENTER, SCROLL, LEFT, RIGHT, UP, DOWN, LEFT_CLICK, RIGHT_CLICK, PASTE, DISMISS,
    COPY, SELECT, SPACE, EMOJI, EMOJI_RECENT, EMOJI_SMILEYS, EMOJI_PEOPLE, EMOJI_NATURE, EMOJI_FOOD, EMOJI_ACTIVITY, EMOJI_OBJECTS,
}

/** One key at its place, in the 1240 x 1080 units of the Thor's bottom screen. Keys on a surface touch each other. */
data class Key(
    val act: KeyAct,
    val label: String,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val role: KeyRole = KeyRole.KEY,
    val icon: KeyIcon? = null,
    /** What a hold offers; the first is picked when the finger doesn't move. */
    val alternates: List<String> = emptyList(),
) {
    val right get() = x + w
    val bottom get() = y + h
    val centerX get() = x + w / 2
    val centerY get() = y + h / 2
    val capital = label.uppercase()
    val isArrow get() = act is KeyAct.Code && act.scan in ARROWS
    val isLetter get() = act is KeyAct.Text && act.text.length == 1 && act.text[0].isLetter()

    /** Squared distance from the drawn key; 0 inside it. */
    fun distance2(px: Float, py: Float): Float {
        val dx = max(max(x - px, px - right), 0f)
        val dy = max(max(y - py, py - bottom), 0f)
        return dx * dx + dy * dy
    }

    private companion object {
        val ARROWS = setOf(Scan.LEFT, Scan.UP, Scan.DOWN, Scan.RIGHT)
    }
}

/** A touchpad. One finger scrolls on a [scroll] one, and one that is [apart] doesn't know of the fingers on the others. */
data class PadArea(val x: Float, val y: Float, val w: Float, val h: Float, val scroll: Boolean = false, val apart: Boolean = false) {
    fun contains(px: Float, py: Float) = px >= x && px <= x + w && py >= y && py <= y + h
}

/** A raised piece the keys lie on; a [slim] one is the bar over the letters. */
data class Surface(val x: Float, val y: Float, val w: Float, val h: Float, val slim: Boolean = false) {
    val right get() = x + w
    val bottom get() = y + h
}

/** What Type shows besides its page: the PC keys, what Fn makes of the letters, or that the arrows select. */
data class Extras(val pc: Boolean = false, val fn: Boolean = false, val selecting: Boolean = false)

/** Everything on the screen for one mode and page. [bar] is the row of signs along the lower edge. */
class KeyboardLayout(
    val bar: List<Key>,
    val keys: List<Key>,
    val pads: List<PadArea> = emptyList(),
    val surfaces: List<Surface> = emptyList(),
    private val inRows: Boolean = false,
) {
    /** The same keys over another bar. */
    fun withBar(other: List<Key>): KeyboardLayout = if (other == bar) this else KeyboardLayout(other, keys, pads, surfaces, inRows)

    private val keysTop = keys.minOf { it.y }
    private val keysBottom = keys.maxOf { it.bottom }
    private val hasDigits = keys.any { it.act == KeyAct.Text("1") }

    /** The digit or sign a hold on the letter [key] gives, shown beside the letter over a finger. No digit where the digits have keys of their own. */
    fun hint(key: Key): String? = key.alternates.firstOrNull()?.takeIf { key.isLetter && !it[0].isLetter() && !(hasDigits && it[0].isDigit()) }

    fun padAt(x: Float, y: Float): PadArea? = pads.firstOrNull { it.contains(x, y) }

    /** Right under Type's last row a touch is still for that row: a hurried Space must not close the keyboard or switch it. */
    private val barTop = if (inRows) max(KeyboardLayouts.BAR_TOP, keysBottom + KeyboardLayouts.SLIP_UNDER) else KeyboardLayouts.BAR_TOP

    /** The key for a touch at ([x], [y]). There is no dead space between keys: a touch there goes to the nearest one. */
    fun keyAt(x: Float, y: Float): Key? {
        if (bar.isNotEmpty() && y >= barTop) {
            return bar.filter { it.distance2(x, y) <= KeyboardLayouts.BAR_REACH * KeyboardLayouts.BAR_REACH }.minByOrNull { it.distance2(x, y) }
        }
        if (padAt(x, y) != null) return null
        if (inRows && (y < keysTop - KeyboardLayouts.REACH || y > keysBottom + KeyboardLayouts.REACH)) return null
        // The row comes first: just over the letters a key of the bar can be closer sideways, but nobody there means that one.
        if (inRows) return keys.minWithOrNull(compareBy({ (abs(y - it.centerY) - it.h / 2).toInt() }, { it.distance2(x, y) }))
        return keys.minByOrNull { it.distance2(x, y) }
    }
}

/** What the field wants, as far as the layout needs it. */
enum class FieldKind { NONE, TEXT, EMAIL, URL, NUMBER, DATE, PHONE, PASSWORD, NUMBER_PASSWORD }

object KeyboardLayouts {
    const val WIDTH = 1240f
    const val HEIGHT = 1080f
    const val EDGE = 16f

    /** Under this line are the signs for closing and switching, at the same place in every mode. */
    const val BAR_TOP = 1010f

    /** So far under Type's keys a touch is never for a sign: down to where the signs are drawn with the keys at their lowest. */
    const val SLIP_UNDER = 28f

    /** How far beside one of those signs a touch still counts. */
    const val BAR_REACH = 30f

    /** Ten keys over the whole width, 7.5 mm each. */
    private const val CELL = (WIDTH - 2 * EDGE) / 10f

    /** 9.3 mm, as on a phone: thumbs that hold the Thor by its sides reach every row without stretching. */
    const val ROW_HEIGHT = 148f

    /** In the middle the rows are between the sticks, where the thumbs rest. */
    const val ROWS_TOP = 352f

    /** The slim bar over the letters: a text field's own keys, or the PC keys. */
    private const val SLIM_HEIGHT = 90f
    private const val SLIM_ABOVE = SLIM_HEIGHT + 18f

    /** Over the bar: suggestions, digits or the copied text. */
    private const val STRIP_HEIGHT = 86f
    const val STRIP_ABOVE = SLIM_ABOVE + 13f + STRIP_HEIGHT

    /** How far over and under Type's keys a touch still counts. Past that a resting thumb types nothing. */
    const val REACH = 45f

    /**
     * Type for a field on the bottom screen itself: without the bars, and lower, so the app keeps about as much of the screen as
     * with Google's keyboard. Android puts a row of its own under it, 110 px high.
     */
    const val LOW_HEIGHT = 512f
    private const val LOW_STRIP_TOP = 8f
    private const val LOW_STRIP_HEIGHT = 66f
    private val lowFit = KeyFit(82f, LOW_HEIGHT - EDGE)

    /** Where the surfaces of Game and Touchpad end, over the signs. */
    private const val SURFACES_BOTTOM = 990f
    private const val SURFACE_GAP = 16f
    private const val GAME_PITCH = 95f
    private const val CLICK_WIDTH = 128f
    private const val SCROLL_WIDTH = 96f

    private fun sign(act: KeyAct, icon: KeyIcon, x: Float) = Key(act, "", x, BAR_TOP, CELL, HEIGHT - BAR_TOP, KeyRole.BAR, icon)

    /** The modes the player shows, in the middle, and the arrow that closes. With one mode there is nothing to switch to. */
    fun bar(modes: List<KeyboardMode> = KeyboardMode.entries): List<Key> {
        val left = WIDTH / 2 - modes.size * CELL / 2
        val switch = if (modes.size < 2) emptyList() else modes.mapIndexed { i, m ->
            val icon = when (m) {
                KeyboardMode.TYPE -> KeyIcon.KEYBOARD
                KeyboardMode.GAME -> KeyIcon.GAME
                KeyboardMode.TOUCHPAD -> KeyIcon.TOUCHPAD
            }
            sign(KeyAct.Mode(m), icon, left + i * CELL)
        }
        return switch + sign(KeyAct.Close, KeyIcon.CLOSE, EDGE)
    }

    private class LetterSpec(val top: String, val mid: String, val bot: String, val accentOverrides: Map<String, String> = emptyMap())

    /** The rows of the first symbol page. A held letter gives the sign of its place there, before its accents. */
    private val signRows = listOf("1234567890", "@#€&_-+()/", "*\"':;!?")

    /** A letter's accents. */
    private val baseAccents = mapOf(
        "e" to "éèêëěēęė", "u" to "üúùûūůűų", "i" to "íìîïīıį", "o" to "öóòôøõœő", "y" to "ýÿ", "t" to "þťț", "r" to "řŕ",
        "a" to "äåáàâãæąă", "s" to "ßšśşș", "d" to "ðďđ", "g" to "ğ", "l" to "łľĺ", "z" to "žźż", "c" to "çćč", "n" to "ñńň",
        "е" to "ё", "ь" to "ъ",
    )
    private val qwertzAccents = mapOf(
        "a" to "äáàâåãæą", "e" to "éěèêëēę", "o" to "öóôòøõœő", "u" to "üúůùûūű",
        "s" to "ßšś", "c" to "čçć", "t" to "ťþ", "d" to "ďðđ", "n" to "ňñń",
    )
    private val azertyAccents = mapOf(
        "a" to "àâæäáåãą", "e" to "éèêëěēę", "u" to "ùûüúūů", "i" to "îïíìī", "o" to "ôœöóòøõ", "c" to "çčć",
    )
    private val letterSpecs = mapOf(
        TypeLayout.QWERTY to LetterSpec("qwertyuiop", "asdfghjkl", "zxcvbnm"),
        TypeLayout.QWERTZ to LetterSpec("qwertzuiop", "asdfghjkl", "yxcvbnm", qwertzAccents),
        TypeLayout.AZERTY to LetterSpec("azertyuiop", "qsdfghjklm", "wxcvbn", azertyAccents),
    )

    private fun text(s: String, col: Float, row: Int, width: Float = 1f, alternates: List<String> = emptyList()) =
        at(KeyAct.Text(s), s, col, row, width, alternates = alternates)

    private fun at(
        act: KeyAct, label: String, col: Float, row: Int, width: Float = 1f,
        role: KeyRole = KeyRole.KEY, icon: KeyIcon? = null, alternates: List<String> = emptyList(),
    ) = Key(act, label, EDGE + col * CELL, ROWS_TOP + row * ROW_HEIGHT, width * CELL, ROW_HEIGHT, role, icon, alternates)

    private fun function(act: KeyAct, col: Float, row: Int, width: Float = 1f, label: String = "", icon: KeyIcon? = null) =
        at(act, label, col, row, width, KeyRole.FUNCTION, icon)

    private fun letterRow(
        letters: String, row: Int, kind: FieldKind, from: Float = 0f, width: Float = 1f, accents: Map<String, String> = emptyMap(),
    ): List<Key> = letters.mapIndexed { index, char ->
        val label = char.toString()
        // Without a text field a held letter is a held key, so there is nothing to offer.
        val held = if (kind == FieldKind.NONE) emptyList()
        else listOfNotNull(signRows[row].getOrNull(index)) + (accents[label] ?: baseAccents[label].orEmpty()).toList()
        text(label, from + index * width, row, width, held.map { it.toString() })
    }

    /** Equal keys side by side straight on the background, over the slim bar. */
    private fun strip(items: List<Key>): List<Key> = spread(items, ROWS_TOP - STRIP_ABOVE, STRIP_HEIGHT, KeyRole.BAR)
    private fun slim(items: List<Key>): List<Key> = spread(items, ROWS_TOP - SLIM_ABOVE, SLIM_HEIGHT, KeyRole.SLIM)

    private fun spread(items: List<Key>, y: Float, h: Float, role: KeyRole): List<Key> {
        val w = (WIDTH - 2 * EDGE) / items.size
        return items.mapIndexed { i, k -> k.copy(x = EDGE + i * w, y = y, w = w, h = h, role = role) }
    }

    private fun plain(act: KeyAct, label: String = "", icon: KeyIcon? = null) = Key(act, label, 0f, 0f, 0f, 0f, icon = icon)

    private val digits = strip("1234567890".map { plain(KeyAct.Text(it.toString()), it.toString()) })

    /** Three suggestions. Their labels come from the spell checker; the view draws them. */
    private val suggestions = strip(List(3) { plain(KeyAct.Suggestion(it)) })

    /** Centered paste pill with a dismiss button beside it. */
    private val pasteStrip: List<Key> = run {
        val pillW = 680f
        val gap = 11f
        val left = (WIDTH - (pillW + gap + STRIP_HEIGHT)) / 2f
        val y = ROWS_TOP - STRIP_ABOVE
        listOf(
            Key(KeyAct.Paste, "", left, y, pillW, STRIP_HEIGHT, KeyRole.BAR, KeyIcon.PASTE),
            Key(KeyAct.DismissPaste, "", left + pillW + gap, y, STRIP_HEIGHT, STRIP_HEIGHT, KeyRole.BAR, KeyIcon.DISMISS),
        )
    }

    private val arrows = listOf(
        plain(KeyAct.Code(Scan.LEFT), icon = KeyIcon.LEFT), plain(KeyAct.Code(Scan.RIGHT), icon = KeyIcon.RIGHT),
        plain(KeyAct.Code(Scan.UP), icon = KeyIcon.UP), plain(KeyAct.Code(Scan.DOWN), icon = KeyIcon.DOWN),
    )
    private val pcKeys = slim(
        listOf(
            plain(KeyAct.Code(Scan.ESC), "Esc"), plain(KeyAct.Code(Scan.TAB), "Tab"),
            plain(KeyAct.StickyCtrl, "Ctrl"), plain(KeyAct.StickyAlt, "Alt"), plain(KeyAct.StickyFn, "Fn"),
        ) + arrows,
    )

    /** With the way back to the field's own keys. */
    private val pcKeysInField = slim(pcKeys + plain(KeyAct.PcKeys, icon = KeyIcon.DISMISS))

    private fun fieldKeys(selecting: Boolean) = slim(
        listOf(
            if (selecting) plain(KeyAct.Copy, icon = KeyIcon.COPY) else plain(KeyAct.PasteNow, icon = KeyIcon.PASTE),
            plain(KeyAct.Select, icon = KeyIcon.SELECT),
        ) + arrows + plain(KeyAct.PcKeys, "PC"),
    )
    private val emojiTabs: List<Key> = slim(EmojiGroup.entries.map { plain(KeyAct.EmojiGroupTab(it), icon = it.icon) })

    /** What Fn makes of the letters, in their order. */
    private val fnKeys = Scan.F.mapIndexed { i, scan -> "F${i + 1}" to scan } + listOf(
        "Home" to Scan.LINE_START, "End" to Scan.LINE_END, "PgUp" to Scan.PAGE_UP, "PgDn" to Scan.PAGE_DOWN, "Ins" to Scan.INSERT, "Del" to Scan.DELETE,
    )

    private fun withFn(keys: List<Key>): List<Key> {
        val rest = fnKeys.iterator()
        return keys.map { k ->
            if (!k.isLetter || !rest.hasNext()) return@map k
            val (label, scan) = rest.next()
            k.copy(act = KeyAct.Code(scan), label = label, alternates = emptyList())
        }
    }

    /** Bounds of the scrollable emoji grid inside Type (x, y, right, bottom). */
    fun emojiGrid(low: Boolean): FloatArray = (if (low) lowFit else KeyPlace.MIDDLE.fit).emojiGrid

    private fun backspace(col: Float, row: Int, w: Float = 1f) = function(KeyAct.Backspace, col, row, w, icon = KeyIcon.BACKSPACE)
    private fun enter(col: Float, w: Float) = at(KeyAct.Enter, "", col, 3, w, KeyRole.ENTER, KeyIcon.ENTER)
    private fun comma(col: Float, row: Int) = text(",", col, row, alternates = listOf("'", "\"", ";", ":", "(", ")"))
    private fun dot(col: Float, row: Int) = text(".", col, row, alternates = listOf("?", "!", ",", ":", ";", "-", "'", "\""))

    /**
     * The way to another page, Space and Enter, with what an address needs around Space. [marks] puts comma and dot there, for the
     * pages without room for them in a row of their own; [hasSigns] is a page that has "@" and "/" higher up. The [language] key takes
     * Space's left end, [emoji] half of the first key.
     */
    private fun bottomRow(
        page: TypePage, label: String, kind: FieldKind, language: String?, marks: Boolean, emoji: Boolean, hasSigns: Boolean = false,
    ): List<Key> {
        val web = when (kind) {
            FieldKind.EMAIL -> "@"
            FieldKind.URL -> "/"
            else -> null
        }
        val left = if (web != null && !hasSigns) text(web, 2f, 3) else if (marks) comma(2f, 3) else null
        val right = listOfNotNull(
            if (marks) dot(if (web != null) 6f else 7f, 3) else null,
            if (web != null) text(".com", 7f, 3, alternates = listOf(".net", ".org", ".eu", ".nl", ".de", ".fr")) else null,
        )
        val from = if (left != null) 3f else 2f
        val until = 8f - right.size
        val withEmoji = emoji && kind == FieldKind.TEXT
        val first = function(KeyAct.Page(page), 0f, 3, if (withEmoji) 1f else 2f, label)
        val second = if (withEmoji) function(KeyAct.Page(TypePage.EMOJI), 1f, 3, icon = KeyIcon.EMOJI) else null
        val switch = language?.let { function(KeyAct.SwitchLayout, from, 3, label = it) }
        val space = space(if (switch != null) from + 1 else from, until)
        return listOfNotNull(first, second, left, switch, space) + right + enter(8f, 2f)
    }

    private fun space(from: Float, until: Float) = at(KeyAct.Space, "", from, 3, until - from, icon = KeyIcon.SPACE)

    private fun letters(kind: FieldKind, keyLayout: TypeLayout, language: String?, emoji: Boolean): List<Key> {
        val shift = function(KeyAct.Shift, 0f, 2, icon = KeyIcon.SHIFT)
        if (keyLayout == TypeLayout.RUSSIAN) {
            return letterRow("йцукенгшщзхъ", 0, kind, width = 10f / 12) +
                letterRow("ёфывапролджэ", 1, kind, width = 10f / 12) + shift +
                letterRow("ячсмитьбю", 2, kind, 1f, 8f / 9) + backspace(9f, 2) +
                bottomRow(TypePage.SYMBOLS, "?123", kind, language, marks = true, emoji)
        }
        val spec = letterSpecs.getValue(keyLayout)
        fun row(letters: String, row: Int, from: Float = 0f) = letterRow(letters, row, kind, from, accents = spec.accentOverrides)
        // Backspace ends the middle row, or the one under it where the middle row is full.
        val high = spec.mid.length < 10
        val marks = 1f + spec.bot.length
        return row(spec.top, 0) + row(spec.mid, 1) + listOfNotNull(backspace(9f, 1).takeIf { high }) +
            shift + row(spec.bot, 2, from = 1f) + comma(marks, 2) + dot(marks + 1, 2) + listOfNotNull(backspace(9f, 2).takeIf { !high }) +
            bottomRow(TypePage.SYMBOLS, "?123", kind, language, marks = false, emoji)
    }

    private fun row(chars: String, row: Int, from: Float = 0f) = chars.mapIndexed { i, c -> text(c.toString(), from + i, row) }

    private fun symbols(kind: FieldKind, layout: TypeLayout, language: String?, emoji: Boolean): List<Key> =
        row(signRows[0], 0) + row(signRows[1], 1) +
            function(KeyAct.Page(TypePage.MORE), 0f, 2, 1.5f, "=\\<") + row(signRows[2], 2, 1.5f) + backspace(8.5f, 2, 1.5f) +
            bottomRow(TypePage.LETTERS, layout.lettersLabel, kind, language, marks = true, emoji, hasSigns = true)

    private fun more(kind: FieldKind, layout: TypeLayout, language: String?, emoji: Boolean): List<Key> =
        row("~`|•√÷×§¶°", 0) + row("$£¥^={}\\%±", 1) +
            function(KeyAct.Page(TypePage.SYMBOLS), 0f, 2, 1.5f, "?123") + row("[]<>©®™", 2, 1.5f) + backspace(8.5f, 2, 1.5f) +
            bottomRow(TypePage.LETTERS, layout.lettersLabel, kind, language, marks = true, emoji)

    private fun numbers(kind: FieldKind, layout: TypeLayout): List<Key> {
        val w = 2.5f
        fun key(s: String, col: Int, row: Int) = text(s, col * w, row, w)
        val phone = kind == FieldKind.PHONE
        // A date or a time needs more signs than the column has rows, so there they are half as wide.
        fun signs(s: String, row: Int) = s.mapIndexed { i, c -> text(c.toString(), 3 * w + i * w / s.length, row, w / s.length) }
        val date = kind == FieldKind.DATE
        return listOf(key("1", 0, 0), key("2", 1, 0), key("3", 2, 0), backspace(3 * w, 0, w)) +
            key("4", 0, 1) + key("5", 1, 1) + key("6", 2, 1) + signs(if (phone) "+" else if (date) "-/" else "-", 1) +
            key("7", 0, 2) + key("8", 1, 2) + key("9", 2, 2) + signs(if (phone) "*" else if (date) ":," else ",", 2) +
            function(KeyAct.Page(TypePage.LETTERS), 0f, 3, w, layout.lettersLabel) + key("0", 1, 3) + key(if (phone) "#" else ".", 2, 3) +
            enter(3 * w, w)
    }

    private fun emoji(layout: TypeLayout): List<Key> = listOf(
        function(KeyAct.Page(TypePage.LETTERS), 0f, 3, 1.5f, layout.lettersLabel),
        function(KeyAct.Page(TypePage.SYMBOLS), 1.5f, 3, 1.5f, "?123"),
        space(3f, 7f),
        backspace(7f, 3),
        enter(8f, 2f),
    )

    private val game: KeyboardLayout by lazy { game(fn = false) }
    private val gameWithF: KeyboardLayout by lazy { game(fn = true) }

    /**
     * A small whole keyboard over a touchpad, for games played with the pointer and hotkeys. The mouse buttons are at the
     * left edge, so one thumb holds a button while the other draws the selection box.
     */
    private fun game(fn: Boolean): KeyboardLayout {
        val unit = (WIDTH - 2 * EDGE) / 12f
        fun cell(act: KeyAct, label: String, col: Float, row: Int, w: Float = 1f, role: KeyRole = KeyRole.FUNCTION, icon: KeyIcon? = null, rows: Int = 1) =
            Key(act, label, EDGE + col * unit, EDGE + row * GAME_PITCH, w * unit, rows * GAME_PITCH, role, icon)
        fun code(scan: Int, label: String, col: Float, row: Int, w: Float = 1f) = cell(KeyAct.Code(scan), label, col, row, w)
        fun icon(scan: Int, icon: KeyIcon, col: Float, row: Int, rows: Int = 1) = cell(KeyAct.Code(scan), "", col, row, icon = icon, rows = rows)
        fun chars(s: String, col: Float, row: Int) = s.mapIndexed { i, c ->
            cell(KeyAct.Code(Scan.of(c)!!.scan), c.uppercase(), col + i, row, role = KeyRole.KEY)
        }
        fun modifier(scan: Int, label: String, col: Float, row: Int, w: Float) = cell(KeyAct.Modifier(scan), label, col, row, w)

        val top = if (fn) Scan.F.mapIndexed { i, scan -> cell(KeyAct.Code(scan), "F${i + 1}", i.toFloat(), 0, role = KeyRole.KEY) }
        else listOf(code(Scan.ESC, "Esc", 0f, 0)) + chars("1234567890", 1f, 0) + icon(Scan.BACKSPACE, KeyIcon.BACKSPACE, 11f, 0)
        val keys = top +
            code(Scan.TAB, "Tab", 0f, 1) + chars("qwertyuiop", 1f, 1) + icon(Scan.ENTER, KeyIcon.ENTER, 11f, 1, rows = 2) +
            modifier(Scan.FN, "Fn", 0f, 2, 1.5f) + chars("asdfghjkl", 1.5f, 2) +
            modifier(Scan.SHIFT, "Shift", 0f, 3, 2f) + chars("zxcvbnm", 2f, 3) + icon(Scan.UP, KeyIcon.UP, 10f, 3) +
            modifier(Scan.CTRL, "Ctrl", 0f, 4, 1.5f) + modifier(Scan.ALT, "Alt", 1.5f, 4, 1.5f) +
            cell(KeyAct.Code(Scan.SPACE), "", 3f, 4, 6f, KeyRole.KEY, KeyIcon.SPACE) +
            icon(Scan.LEFT, KeyIcon.LEFT, 9f, 4) + icon(Scan.DOWN, KeyIcon.DOWN, 10f, 4) + icon(Scan.RIGHT, KeyIcon.RIGHT, 11f, 4)

        val rows = Surface(EDGE, EDGE, WIDTH - 2 * EDGE, 5 * GAME_PITCH)
        val y = rows.bottom + SURFACE_GAP
        val h = SURFACES_BOTTOM - y
        fun click(button: Int, icon: KeyIcon) = Key(KeyAct.Mouse(button), "", EDGE + button * CLICK_WIDTH, y, CLICK_WIDTH, h, KeyRole.FUNCTION, icon)
        val pads = pads(EDGE + 2 * CLICK_WIDTH + SURFACE_GAP, y, h)
        return KeyboardLayout(
            bar(), keys + click(0, KeyIcon.LEFT_CLICK) + click(1, KeyIcon.RIGHT_CLICK), pads,
            listOf(rows, Surface(EDGE, y, 2 * CLICK_WIDTH, h)) + pads.map { Surface(it.x, it.y, it.w, it.h) },
        )
    }

    /** The touchpad from [left] on, and the strip that scrolls beside it. */
    private fun pads(left: Float, y: Float, h: Float): List<PadArea> {
        val scroll = WIDTH - EDGE - SCROLL_WIDTH
        return listOf(PadArea(left, y, scroll - SURFACE_GAP - left, h), PadArea(scroll, y, SCROLL_WIDTH, h, scroll = true))
    }

    private val touchpad: KeyboardLayout by lazy { touchpad(two = false) }
    private val twoTouchpads: KeyboardLayout by lazy { touchpad(two = true) }

    /** A mouse button under each thumb, at the same place with one touchpad and with [two]. */
    private fun touchpad(two: Boolean): KeyboardLayout {
        val buttons = Surface(EDGE, SURFACES_BOTTOM - ROW_HEIGHT, WIDTH - 2 * EDGE, ROW_HEIGHT)
        fun button(i: Int, icon: KeyIcon) = Key(KeyAct.Mouse(i), "", EDGE + i * buttons.w / 2, buttons.y, buttons.w / 2, buttons.h, KeyRole.FUNCTION, icon)
        val h = buttons.y - SURFACE_GAP - EDGE
        val half = (buttons.w - SCROLL_WIDTH) / 2 - SURFACE_GAP
        val middle = EDGE + half + SURFACE_GAP
        val pads = if (!two) pads(EDGE, EDGE, h)
        else listOf(
            PadArea(EDGE, EDGE, half, h, apart = true),
            PadArea(middle, EDGE, SCROLL_WIDTH, h, scroll = true, apart = true),
            PadArea(middle + SCROLL_WIDTH + SURFACE_GAP, EDGE, half, h),
        )
        return KeyboardLayout(
            bar(), listOf(button(0, KeyIcon.LEFT_CLICK), button(1, KeyIcon.RIGHT_CLICK)), pads,
            listOf(buttons) + pads.map { Surface(it.x, it.y, it.w, it.h) },
        )
    }

    /**
     * [language] is what the key that switches the language says, null for a player who has no use for it. [signs] is false where
     * the row of signs along the edge is missing: emoji then gets a key.
     */
    fun type(
        page: TypePage, kind: FieldKind, suggest: Boolean, paste: Boolean = false, keyLayout: TypeLayout = TypeLayout.QWERTY, language: String? = null,
        modes: List<KeyboardMode> = KeyboardMode.entries, extras: Extras = Extras(), signs: Boolean = true,
    ): KeyboardLayout {
        val emoji = KeyAct.Page(if (page == TypePage.EMOJI) TypePage.LETTERS else TypePage.EMOJI)
        val emojiSign = if (kind == FieldKind.TEXT) listOf(sign(emoji, KeyIcon.EMOJI, WIDTH - EDGE - CELL)) else emptyList()
        return KeyboardLayout(
            if (signs) emojiSign + bar(modes) else emptyList(),
            above(page, suggest, paste) + slimBar(page, kind, extras) + rows(page, kind, keyLayout, language, extras.fn, emoji = !signs),
            surfaces = listOf(
                Surface(EDGE, ROWS_TOP, WIDTH - 2 * EDGE, 4 * ROW_HEIGHT),
                Surface(EDGE, ROWS_TOP - SLIM_ABOVE, WIDTH - 2 * EDGE, SLIM_HEIGHT, slim = true),
            ),
            inRows = true,
        )
    }

    private fun above(page: TypePage, suggest: Boolean, paste: Boolean): List<Key> = when {
        page != TypePage.LETTERS && page != TypePage.NUMBERS -> emptyList()
        paste -> pasteStrip
        page == TypePage.NUMBERS -> emptyList()
        else -> if (suggest) suggestions else digits
    }

    private fun slimBar(page: TypePage, kind: FieldKind, extras: Extras): List<Key> = when {
        page == TypePage.EMOJI -> emojiTabs
        page != TypePage.LETTERS || kind == FieldKind.NONE -> pcKeys
        extras.pc -> pcKeysInField
        else -> fieldKeys(extras.selecting)
    }

    private fun rows(page: TypePage, kind: FieldKind, keyLayout: TypeLayout, language: String?, fn: Boolean, emoji: Boolean): List<Key> {
        val layout = keyLayout.resolve()
        return when (page) {
            TypePage.LETTERS -> letters(kind, layout, language, emoji).let { if (fn) withFn(it) else it }
            TypePage.SYMBOLS -> symbols(kind, layout, language, emoji)
            TypePage.MORE -> more(kind, layout, language, emoji)
            TypePage.NUMBERS -> numbers(kind, layout)
            TypePage.EMOJI -> emoji(layout)
        }
    }

    /** [type] along the lower edge, [LOW_HEIGHT] high, with one row over the letters: the words or digits, or what the slim bar has. */
    fun low(
        page: TypePage, kind: FieldKind, suggest: Boolean, paste: Boolean = false, keyLayout: TypeLayout = TypeLayout.QWERTY, language: String? = null,
        extras: Extras = Extras(),
    ): KeyboardLayout {
        val words = if (extras.pc || kind == FieldKind.NONE) emptyList() else above(page, suggest, paste)
        val top = words.ifEmpty { slimBar(page, kind, extras) }.map { it.copy(y = LOW_STRIP_TOP, h = LOW_STRIP_HEIGHT, role = KeyRole.BAR) }
        val slab = Surface(EDGE, ROWS_TOP, WIDTH - 2 * EDGE, 4 * ROW_HEIGHT)
        val rows = lowFit.of(KeyboardLayout(emptyList(), rows(page, kind, keyLayout, language, extras.fn, emoji = true), surfaces = listOf(slab)))
        return KeyboardLayout(emptyList(), top + rows.keys, surfaces = rows.surfaces, inRows = true)
    }

    fun of(
        mode: KeyboardMode,
        page: TypePage,
        kind: FieldKind,
        suggest: Boolean,
        fn: Boolean = false,
        paste: Boolean = false,
        keyLayout: TypeLayout = TypeLayout.QWERTY,
        language: String? = null,
        modes: List<KeyboardMode> = KeyboardMode.entries,
        extras: Extras = Extras(),
        twoPads: Boolean = false,
    ): KeyboardLayout = when (mode) {
        KeyboardMode.TYPE -> type(page, kind, suggest, paste, keyLayout, language, modes, extras)
        KeyboardMode.GAME -> (if (fn) gameWithF else game).withBar(bar(modes))
        KeyboardMode.TOUCHPAD -> (if (twoPads) twoTouchpads else touchpad).withBar(bar(modes))
    }

    /** The page a field opens on. */
    fun firstPage(kind: FieldKind): TypePage = when (kind) {
        FieldKind.NUMBER, FieldKind.DATE, FieldKind.PHONE, FieldKind.NUMBER_PASSWORD -> TypePage.NUMBERS
        else -> TypePage.LETTERS
    }

    /**
     * What it opens as when the player opens it: Type for a text field, Game for an app in Your games, otherwise
     * Touchpad. A game counts as a text field only once it asked for a keyboard: some games always look like one.
     */
    fun startMode(textField: Boolean, keyboardAsked: Boolean, isGame: Boolean, shown: List<KeyboardMode> = KeyboardMode.entries): KeyboardMode {
        val best = when {
            textField && (keyboardAsked || !isGame) -> KeyboardMode.TYPE
            isGame -> KeyboardMode.GAME
            else -> KeyboardMode.TOUCHPAD
        }
        if (best in shown) return best
        // A game wants its keys before the pointer, and anything else the pointer before the letters.
        val next = if (isGame) listOf(KeyboardMode.GAME, KeyboardMode.TOUCHPAD, KeyboardMode.TYPE) else listOf(KeyboardMode.TOUCHPAD, KeyboardMode.GAME, KeyboardMode.TYPE)
        return next.firstOrNull { it in shown } ?: best
    }
}

