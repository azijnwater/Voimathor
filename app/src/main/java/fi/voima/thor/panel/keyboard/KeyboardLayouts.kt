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
enum class KeyboardMode { TYPE, GAME, TOUCHPAD }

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
    val switchLabel: String get() = if (this == RUSSIAN) "RU" else "EN"

    /** Resolves [AUTO] against [locale] to one of the concrete letter orders. */
    fun resolve(locale: Locale = Locale.getDefault()): TypeLayout =
        if (this != AUTO) this else forLocale(locale)

    /** Resolves [AUTO] against the Thor's system language, independent of Voimathor's app language. */
    fun resolve(context: Context): TypeLayout {
        if (this != AUTO) return this
        val sys = runCatching {
            context.getSystemService(LocaleManager::class.java)?.systemLocales?.takeIf { !it.isEmpty }?.get(0)
        }.getOrNull()
            ?: runCatching { Resources.getSystem().configuration.locales.takeIf { !it.isEmpty }?.get(0) }.getOrNull()
            ?: Locale.getDefault()
        return forLocale(sys)
    }

    companion object {
        fun fromId(id: String?): TypeLayout = entries.firstOrNull { it.id == id } ?: AUTO

        /** Picks the layout a language uses on phones; other languages stay on QWERTY. */
        fun forLocale(locale: Locale): TypeLayout = when (locale.language.lowercase(Locale.ROOT)) {
            "fr" -> AZERTY
            "ru" -> RUSSIAN
            "de", "cs", "sk", "hu", "hr", "sl", "bs", "sq", "lb" -> QWERTZ
            "nl" -> if (locale.country.equals("BE", ignoreCase = true)) AZERTY else QWERTY
            else -> QWERTY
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
    const val UP = 103
    const val LEFT = 105
    const val RIGHT = 106
    const val DOWN = 108
    const val BACK = 158
    const val HOME = 172
    const val RECENTS = 580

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

    /** Goes with the next letter: Ctrl, then A. */
    data object StickyCtrl : KeyAct

    /** Held with another finger, or tapped for the next key or click; a double tap keeps it down. */
    data class Modifier(val scan: Int) : KeyAct
    data object Close : KeyAct
}

enum class KeyRole { KEY, FUNCTION, ENTER, BAR }

/** Drawn on a key instead of [Key.label]. */
enum class KeyIcon {
    KEYBOARD, GAME, TOUCHPAD, CLOSE, SHIFT, BACKSPACE, ENTER, BACK, HOME, RECENTS, LEFT, RIGHT, UP, DOWN, LEFT_CLICK, RIGHT_CLICK, PASTE, DISMISS,
    EMOJI, EMOJI_RECENT, EMOJI_SMILEYS, EMOJI_PEOPLE, EMOJI_NATURE, EMOJI_FOOD, EMOJI_ACTIVITY, EMOJI_OBJECTS,
}

/** One key at its drawn place, in the 1240 x 1080 units of the Thor's bottom screen. */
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

data class PadArea(val x: Float, val y: Float, val w: Float, val h: Float, val scroll: Boolean = false) {
    fun contains(px: Float, py: Float) = px >= x && px <= x + w && py >= y && py <= y + h
}

/** Everything on the screen for one mode and page. */
class KeyboardLayout(val bar: List<Key>, val keys: List<Key>, val pads: List<PadArea> = emptyList(), private val inRows: Boolean = false) {
    private val keysTop = keys.minOf { it.y }
    private val keysBottom = keys.maxOf { it.bottom }
    private val hasDigits = keys.any { it.act == KeyAct.Text("1") }

    /** The digit a hold on [key] gives, to draw small on it. None where the digits have keys of their own. */
    fun hint(key: Key): String? = if (hasDigits) null else key.alternates.firstOrNull()?.takeIf { it.length == 1 && it[0].isDigit() }

    fun padAt(x: Float, y: Float): PadArea? = pads.firstOrNull { it.contains(x, y) }

    /**
     * The key for a touch at ([x], [y]). There is no dead space between keys: a touch there goes to the nearest one. The
     * bar takes only what is above its lower edge, so a hurried top-row letter never closes the keyboard.
     */
    fun keyAt(x: Float, y: Float): Key? {
        if (bar.isNotEmpty() && y < KeyboardLayouts.BAR_BOTTOM) return bar.minByOrNull { it.distance2(x, y) }
        if (padAt(x, y) != null) return null
        if (inRows && (y < keysTop - KeyboardLayouts.REACH || y > keysBottom + KeyboardLayouts.REACH)) return null
        // The row comes first: beside the indented middle row, "q" is closer than "a", but nobody there means "q".
        if (inRows) return keys.minWithOrNull(compareBy({ (abs(y - it.y - it.h / 2) - it.h / 2).toInt() }, { it.distance2(x, y) }))
        return keys.minByOrNull { it.distance2(x, y) }
    }
}

/** What the field wants, as far as the layout needs it. */
enum class FieldKind { NONE, TEXT, EMAIL, URL, NUMBER, DATE, PHONE, PASSWORD, NUMBER_PASSWORD }

object KeyboardLayouts {
    const val WIDTH = 1240f
    const val HEIGHT = 1080f
    const val BAR_BOTTOM = 112f
    private const val EDGE = 16f
    private const val GAP = 11f

    /** 9.4 mm, as on a phone: thumbs that hold the Thor by its sides reach every row without stretching. */
    const val ROW_HEIGHT = 150f
    private const val ROW_PITCH = ROW_HEIGHT + GAP

    /** The strip over the letters: suggestions, digits, or Esc and the arrows. */
    private const val STRIP_HEIGHT = 90f
    private const val STRIP_GAP = 13f
    private const val TYPE_HEIGHT = STRIP_HEIGHT + STRIP_GAP + 4 * ROW_PITCH - GAP

    /** Type sits in the middle of the room under the bar. That puts its rows between the sticks, where the thumbs rest. */
    private const val STRIP_TOP = BAR_BOTTOM + (HEIGHT - BAR_BOTTOM - TYPE_HEIGHT) / 2f
    private const val ROWS_TOP = STRIP_TOP + STRIP_HEIGHT + STRIP_GAP

    /** How far over and under Type's keys a touch still counts. Past that a resting thumb types nothing. */
    const val REACH = 45f

    /**
     * Type for a field on the bottom screen itself: without the bar, and lower, so the app keeps about as much of the screen as
     * with Google's keyboard. Android puts a row of its own under it, 110 px high.
     */
    private const val LOW_SCALE = 0.66f
    private const val LOW_TOP = 12f
    const val LOW_HEIGHT = LOW_TOP + TYPE_HEIGHT * LOW_SCALE + 14f
    private const val GAME_TOP = 120f
    private const val GAME_PITCH = 94f
    private const val CLICK_WIDTH = 128f
    private const val STRIP_WIDTH = 92f
    private const val UNIT = (WIDTH - 2 * EDGE + GAP) / 10f

    val bar: List<Key> = listOf(
        Key(KeyAct.Mode(KeyboardMode.TYPE), "", EDGE, 14f, 286.6f, 92f, KeyRole.BAR, KeyIcon.KEYBOARD),
        Key(KeyAct.Mode(KeyboardMode.GAME), "", EDGE + 286.6f, 14f, 286.6f, 92f, KeyRole.BAR, KeyIcon.GAME),
        Key(KeyAct.Mode(KeyboardMode.TOUCHPAD), "", EDGE + 573.3f, 14f, 286.6f, 92f, KeyRole.BAR, KeyIcon.TOUCHPAD),
        Key(KeyAct.Close, "", WIDTH - EDGE - 150f, 14f, 150f, 92f, KeyRole.BAR, KeyIcon.CLOSE),
    )

    private data class LetterSpec(
        val top: String,
        val mid: String,
        val midOffset: Float,
        val bot: String,
        val botSideWidth: Float,
        val accentOverrides: Map<String, String> = emptyMap(),
    )

    /** A letter's accents. Digits come first on the top row, where a hold is the quick way to a number. */
    private val baseAccents = mapOf(
        "e" to "éèêëěēę", "u" to "üúùûūů", "i" to "íìîïī", "o" to "öóòôøõœ", "y" to "ýÿ", "t" to "þť", "r" to "ř",
        "a" to "äåáàâãæą", "s" to "ßšś", "d" to "ðď", "g" to "ğ", "l" to "ł", "z" to "žźż", "c" to "çćč", "n" to "ñńň",
    )
    private val qwertzAccents = mapOf(
        "a" to "äáàâåãæą", "e" to "éěèêëēę", "o" to "öóôòøõœ", "u" to "üúůùûū",
        "s" to "ßšś", "c" to "čçć", "t" to "ťþ", "d" to "ďð", "n" to "ňñń",
    )
    private val azertyAccents = mapOf(
        "a" to "àâæäáåãą", "e" to "éèêëěēę", "u" to "ùûüúūů", "i" to "îïíìī", "o" to "ôœöóòøõ", "c" to "çčć",
    )
    private val letterSpecs = mapOf(
        TypeLayout.QWERTY to LetterSpec("qwertyuiop", "asdfghjkl", 0.5f, "zxcvbnm", 1.5f),
        TypeLayout.QWERTZ to LetterSpec("qwertzuiop", "asdfghjkl", 0.5f, "yxcvbnm", 1.5f, qwertzAccents),
        TypeLayout.AZERTY to LetterSpec("azertyuiop", "qsdfghjklm", 0f, "wxcvbn", 2f, azertyAccents),
    )

    private fun text(s: String, col: Float, row: Int, width: Float = 1f, alternates: List<String> = emptyList()) =
        at(KeyAct.Text(s), s, col, row, width, alternates = alternates)

    private fun at(
        act: KeyAct, label: String, col: Float, row: Int, width: Float = 1f,
        role: KeyRole = KeyRole.KEY, icon: KeyIcon? = null, alternates: List<String> = emptyList(),
    ) = Key(act, label, EDGE + col * UNIT, ROWS_TOP + row * ROW_PITCH, width * UNIT - GAP, ROW_HEIGHT, role, icon, alternates)

    private fun letterRow(letters: String, row: Int, from: Float = 0f, width: Float = 1f): List<Key> =
        letters.mapIndexed { index, char ->
            val label = char.toString()
            val digit = if (row == 0 && index < 10) listOf(((index + 1) % 10).toString()) else emptyList()
            text(label, from + index * width, row, width, digit + baseAccents[label].orEmpty().map { it.toString() })
        }

    private fun letter(c: Char, col: Float, row: Int, spec: LetterSpec): Key {
        val s = c.toString()
        val digit = if (row == 0) listOf(((spec.top.indexOf(c) + 1) % 10).toString()) else emptyList()
        val extra = spec.accentOverrides[s] ?: baseAccents[s].orEmpty()
        return text(s, col, row, alternates = digit + extra.map { it.toString() })
    }

    /** Equal keys side by side over the letters. */
    private fun strip(items: List<Key>): List<Key> {
        val w = (WIDTH - 2 * EDGE + GAP) / items.size
        return items.mapIndexed { i, k -> k.copy(x = EDGE + i * w, y = STRIP_TOP, w = w - GAP, h = STRIP_HEIGHT) }
    }

    private fun plain(act: KeyAct, label: String = "", icon: KeyIcon? = null, role: KeyRole = KeyRole.FUNCTION) =
        Key(act, label, 0f, 0f, 0f, 0f, role, icon)

    private val digits = strip("1234567890".map { plain(KeyAct.Text(it.toString()), it.toString(), role = KeyRole.KEY) })
    private val control = strip(
        listOf(
            plain(KeyAct.Code(Scan.ESC), "Esc"), plain(KeyAct.Code(Scan.TAB), "Tab"), plain(KeyAct.StickyCtrl, "Ctrl"),
            plain(KeyAct.Code(Scan.LEFT), icon = KeyIcon.LEFT), plain(KeyAct.Code(Scan.UP), icon = KeyIcon.UP),
            plain(KeyAct.Code(Scan.DOWN), icon = KeyIcon.DOWN), plain(KeyAct.Code(Scan.RIGHT), icon = KeyIcon.RIGHT),
        ),
    )

    /** Three suggestions. Their labels come from the spell checker; the view draws them. */
    private val suggestions = strip(List(3) { plain(KeyAct.Suggestion(it), role = KeyRole.BAR) })

    /** Bounds of the scrollable emoji grid inside Type (x, y, right, bottom). */
    fun emojiGrid(low: Boolean): FloatArray {
        val top = ROWS_TOP
        val height = 3 * ROW_PITCH - GAP
        return if (!low) floatArrayOf(EDGE, top, WIDTH - EDGE, top + height)
        else {
            val y = LOW_TOP + (top - STRIP_TOP) * LOW_SCALE
            floatArrayOf(EDGE, y, WIDTH - EDGE, y + height * LOW_SCALE)
        }
    }

    private val emojiTabs: List<Key> = strip(EmojiGroup.entries.map { plain(KeyAct.EmojiGroupTab(it), icon = it.icon) })
    /** Centered paste pill with a dismiss button beside it. */
    private val pasteStrip: List<Key> = run {
        val pillW = 680f
        val dismissW = STRIP_HEIGHT
        val left = (WIDTH - (pillW + GAP + dismissW)) / 2f
        listOf(
            Key(KeyAct.Paste, "", left, STRIP_TOP, pillW, STRIP_HEIGHT, KeyRole.FUNCTION, KeyIcon.PASTE),
            Key(KeyAct.DismissPaste, "", left + pillW + GAP, STRIP_TOP, dismissW, STRIP_HEIGHT, KeyRole.FUNCTION, KeyIcon.DISMISS),
        )
    }

    private fun shiftKey(col: Float, w: Float = 1.5f) = at(KeyAct.Shift, "", col, 2, w, KeyRole.FUNCTION, KeyIcon.SHIFT)
    private fun backspace(col: Float, row: Int, w: Float) = at(KeyAct.Backspace, "", col, row, w, KeyRole.FUNCTION, KeyIcon.BACKSPACE)
    private fun enter(col: Float, w: Float) = at(KeyAct.Enter, "", col, 3, w, KeyRole.ENTER, KeyIcon.ENTER)

    private fun bottomRow(page: KeyAct.Page, label: String, kind: FieldKind, layout: TypeLayout): List<Key> {
        val first = at(page, label, 0f, 3, 1.5f, KeyRole.FUNCTION)
        val language = at(KeyAct.SwitchLayout, layout.switchLabel, 2.5f, 3, 1f, KeyRole.FUNCTION)
        val dot = listOf("?", "!", ",", ":", ";", "-", "'", "\"")
        val web = when (kind) {
            FieldKind.EMAIL -> "@"
            FieldKind.URL -> "/"
            else -> null
        }
        return when {
            web != null -> listOf(
                first, text(web, 1.5f, 3), language, at(KeyAct.Space, "", 3.5f, 3, 2f), text(".", 5.5f, 3, alternates = dot),
                at(KeyAct.Text(".com"), ".com", 6.5f, 3, 1.5f, KeyRole.FUNCTION, alternates = listOf(".net", ".org", ".eu", ".nl", ".de", ".fr")),
                enter(8f, 2f),
            )
            kind == FieldKind.TEXT -> listOf(
                first,
                at(KeyAct.Page(TypePage.EMOJI), "", 1.5f, 3, 1f, KeyRole.FUNCTION, KeyIcon.EMOJI),
                text(",", 2.5f, 3, alternates = listOf("'", "\"", ";", ":", "(", ")")),
                language.copy(x = EDGE + 3.5f * UNIT),
                at(KeyAct.Space, "", 4.5f, 3, 2.5f),
                text(".", 7f, 3, alternates = dot),
                enter(8f, 2f),
            )
            else -> listOf(
                first, text(",", 1.5f, 3, alternates = listOf("'", "\"", ";", ":", "(", ")")), language, at(KeyAct.Space, "", 3.5f, 3, 3.5f),
                text(".", 7f, 3, alternates = dot), enter(8f, 2f),
            )
        }
    }

    private fun letters(kind: FieldKind, suggest: Boolean, paste: Boolean, keyLayout: TypeLayout): List<Key> {
        val strip = if (paste) pasteStrip else if (suggest) suggestions else digits
        if (keyLayout == TypeLayout.RUSSIAN) {
            return strip + letterRow("йцукенгшщзхъ", 0, width = 10f / 12) +
                letterRow("ёфывапролджэ", 1, width = 10f / 12) + shiftKey(0f) +
                letterRow("ячсмитьбю", 2, 1.5f, 7f / 9) + backspace(8.5f, 2, 1.5f) +
                bottomRow(KeyAct.Page(TypePage.SYMBOLS), "?123", kind, keyLayout)
        }
        val spec = letterSpecs.getValue(keyLayout)
        return strip +
            spec.top.mapIndexed { i, c -> letter(c, i.toFloat(), 0, spec) } +
            spec.mid.mapIndexed { i, c -> letter(c, i + spec.midOffset, 1, spec) } +
            shiftKey(0f, spec.botSideWidth) +
            spec.bot.mapIndexed { i, c -> letter(c, i + spec.botSideWidth, 2, spec) } +
            backspace(10f - spec.botSideWidth, 2, spec.botSideWidth) +
            bottomRow(KeyAct.Page(TypePage.SYMBOLS), "?123", kind, keyLayout)
    }

    private fun row(chars: String, row: Int, from: Float = 0f) = chars.mapIndexed { i, c -> text(c.toString(), from + i, row) }

    private fun symbols(kind: FieldKind, layout: TypeLayout): List<Key> = control +
        row("1234567890", 0) + row("@#€&_-+()/", 1) +
        at(KeyAct.Page(TypePage.MORE), "=\\<", 0f, 2, 1.5f, KeyRole.FUNCTION) + row("*\"':;!?", 2, 1.5f) + backspace(8.5f, 2, 1.5f) +
        bottomRow(KeyAct.Page(TypePage.LETTERS), layout.lettersLabel, kind, layout)

    private fun more(kind: FieldKind, layout: TypeLayout): List<Key> = control +
        row("~`|•√÷×§¶°", 0) + row("$£¥^={}\\%±", 1) +
        at(KeyAct.Page(TypePage.SYMBOLS), "?123", 0f, 2, 1.5f, KeyRole.FUNCTION) + row("[]<>©®™", 2, 1.5f) + backspace(8.5f, 2, 1.5f) +
        bottomRow(KeyAct.Page(TypePage.LETTERS), layout.lettersLabel, kind, layout)

    private fun numbers(kind: FieldKind, paste: Boolean, layout: TypeLayout): List<Key> {
        val w = 2.5f
        fun key(s: String, col: Int, row: Int) = text(s, col * w, row, w)
        val phone = kind == FieldKind.PHONE
        // A date or a time needs more signs than the column has rows, so there they are half as wide.
        fun signs(s: String, row: Int) = s.mapIndexed { i, c -> text(c.toString(), 3 * w + i * w / s.length, row, w / s.length) }
        val date = kind == FieldKind.DATE
        return (if (paste) pasteStrip else control) +
            key("1", 0, 0) + key("2", 1, 0) + key("3", 2, 0) + backspace(3 * w, 0, w) +
            key("4", 0, 1) + key("5", 1, 1) + key("6", 2, 1) + signs(if (phone) "+" else if (date) "-/" else "-", 1) +
            key("7", 0, 2) + key("8", 1, 2) + key("9", 2, 2) + signs(if (phone) "*" else if (date) ":," else ",", 2) +
            at(KeyAct.Page(TypePage.LETTERS), layout.lettersLabel, 0f, 3, w, KeyRole.FUNCTION) + key("0", 1, 3) + key(if (phone) "#" else ".", 2, 3) +
            enter(3 * w, w)
    }

    private val game: KeyboardLayout by lazy { game(fn = false) }
    private val gameWithF: KeyboardLayout by lazy { game(fn = true) }

    /**
     * A small whole keyboard over a touchpad, for games played with the pointer and hotkeys. The mouse buttons are at the
     * left edge, so one thumb holds a button while the other draws the selection box.
     */
    private fun game(fn: Boolean): KeyboardLayout {
        val unit = (WIDTH - 2 * EDGE + GAP) / 12f
        fun cell(act: KeyAct, label: String, col: Float, row: Int, w: Float = 1f, role: KeyRole = KeyRole.FUNCTION, icon: KeyIcon? = null, rows: Int = 1) =
            Key(act, label, EDGE + col * unit, GAME_TOP + row * GAME_PITCH, w * unit - GAP, rows * GAME_PITCH - GAP, role, icon)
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
            cell(KeyAct.Code(Scan.SPACE), "", 3f, 4, 6f, KeyRole.KEY) +
            icon(Scan.LEFT, KeyIcon.LEFT, 9f, 4) + icon(Scan.DOWN, KeyIcon.DOWN, 10f, 4) + icon(Scan.RIGHT, KeyIcon.RIGHT, 11f, 4)

        val y = GAME_TOP + 5 * GAME_PITCH
        val h = HEIGHT - EDGE - y
        fun click(button: Int, i: Int, icon: KeyIcon) = Key(KeyAct.Mouse(button), "", EDGE + i * (CLICK_WIDTH + GAP), y, CLICK_WIDTH, h, KeyRole.FUNCTION, icon)
        val padLeft = EDGE + 2 * (CLICK_WIDTH + GAP)
        val stripLeft = WIDTH - EDGE - STRIP_WIDTH
        return KeyboardLayout(
            bar,
            keys + click(0, 0, KeyIcon.LEFT_CLICK) + click(1, 1, KeyIcon.RIGHT_CLICK),
            listOf(PadArea(padLeft, y, stripLeft - GAP - padLeft, h), PadArea(stripLeft, y, STRIP_WIDTH, h, scroll = true)),
        )
    }

    private val touchpad: KeyboardLayout by lazy {
        fun low(scan: Int, i: Int, w: Float, icon: KeyIcon) =
            Key(KeyAct.Code(scan), "", EDGE + i * 403f, 948f, w, 116f, KeyRole.FUNCTION, icon)
        KeyboardLayout(
            bar,
            listOf(
                Key(KeyAct.Mouse(0), "", 16f, 812f, 598f, 124f, KeyRole.FUNCTION, KeyIcon.LEFT_CLICK),
                Key(KeyAct.Mouse(1), "", 626f, 812f, 598f, 124f, KeyRole.FUNCTION, KeyIcon.RIGHT_CLICK),
                low(Scan.BACK, 0, 392f, KeyIcon.BACK), low(Scan.HOME, 1, 392f, KeyIcon.HOME), low(Scan.RECENTS, 2, 402f, KeyIcon.RECENTS),
            ),
            listOf(PadArea(16f, 120f, 1092f, 680f), PadArea(1120f, 120f, 104f, 680f, scroll = true)),
        )
    }

    private fun emoji(keyLayout: TypeLayout): List<Key> = emojiTabs + listOf(
        at(KeyAct.Page(TypePage.LETTERS), keyLayout.lettersLabel, 0f, 3, 1.5f, KeyRole.FUNCTION),
        at(KeyAct.Page(TypePage.SYMBOLS), "?123", 1.5f, 3, 1.5f, KeyRole.FUNCTION),
        at(KeyAct.Space, "", 3f, 3, 3.5f),
        backspace(6.5f, 3, 1.5f),
        enter(8f, 2f),
    )

    fun type(page: TypePage, kind: FieldKind, suggest: Boolean, paste: Boolean = false, keyLayout: TypeLayout = TypeLayout.QWERTY): KeyboardLayout {
        val layout = keyLayout.resolve()
        return KeyboardLayout(
            bar,
            when (page) {
                TypePage.LETTERS -> letters(kind, suggest, paste, layout)
                TypePage.SYMBOLS -> symbols(kind, layout)
                TypePage.MORE -> more(kind, layout)
                TypePage.NUMBERS -> numbers(kind, paste, layout)
                TypePage.EMOJI -> emoji(layout)
            },
            inRows = true,
        )
    }

    /** [type] along the lower edge, [LOW_HEIGHT] high. */
    fun low(page: TypePage, kind: FieldKind, suggest: Boolean, paste: Boolean = false, keyLayout: TypeLayout = TypeLayout.QWERTY): KeyboardLayout = KeyboardLayout(
        emptyList(),
        type(page, kind, suggest, paste, keyLayout).keys.map { it.copy(y = LOW_TOP + (it.y - STRIP_TOP) * LOW_SCALE, h = it.h * LOW_SCALE) },
        inRows = true,
    )

    fun of(
        mode: KeyboardMode,
        page: TypePage,
        kind: FieldKind,
        suggest: Boolean,
        fn: Boolean = false,
        paste: Boolean = false,
        keyLayout: TypeLayout = TypeLayout.QWERTY,
    ): KeyboardLayout = when (mode) {
        KeyboardMode.TYPE -> type(page, kind, suggest, paste, keyLayout)
        KeyboardMode.GAME -> if (fn) gameWithF else game
        KeyboardMode.TOUCHPAD -> touchpad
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
    fun startMode(textField: Boolean, keyboardAsked: Boolean, isGame: Boolean): KeyboardMode = when {
        textField && (keyboardAsked || !isGame) -> KeyboardMode.TYPE
        isGame -> KeyboardMode.GAME
        else -> KeyboardMode.TOUCHPAD
    }
}
