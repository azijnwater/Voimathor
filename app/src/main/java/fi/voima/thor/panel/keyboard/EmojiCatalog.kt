package fi.voima.thor.panel.keyboard

import android.content.Context
import android.graphics.Paint

/** Groups shown as icon tabs along the top of the emoji page. */
enum class EmojiGroup(val icon: KeyIcon, internal val section: String?) {
    RECENTS(KeyIcon.EMOJI_RECENT, null),
    SMILEYS(KeyIcon.EMOJI_SMILEYS, "smileys"),
    PEOPLE(KeyIcon.EMOJI_PEOPLE, "people"),
    NATURE(KeyIcon.EMOJI_NATURE, "nature"),
    FOOD(KeyIcon.EMOJI_FOOD, "food"),
    ACTIVITY(KeyIcon.EMOJI_ACTIVITY, "activity"),
    OBJECTS(KeyIcon.EMOJI_OBJECTS, "objects"),
}

data class EmojiEntry(val glyph: String, val skinTones: List<String> = emptyList())

/**
 * Curated emojis loaded lazily from `assets/emojis.txt` when the emoji page opens.
 * Filters against the Thor's font via [Paint.hasGlyph] so unsupported emojis never show as blank boxes.
 */
class EmojiCatalog internal constructor(
    private val byGroup: Map<EmojiGroup, List<EmojiEntry>>,
    private val canDraw: (String) -> Boolean = { true },
) {
    fun items(group: EmojiGroup, recents: List<String>): List<EmojiEntry> {
        if (group != EmojiGroup.RECENTS) return byGroup[group].orEmpty()
        return recents.filter(canDraw).map { glyph -> EmojiEntry(glyph, tonesFor(glyph)) }
    }

    private fun tonesFor(glyph: String): List<String> {
        val base = stripSkinTone(glyph)
        return byGroup.values.asSequence().flatten().firstOrNull { stripSkinTone(it.glyph) == base }?.skinTones.orEmpty()
    }

    companion object {
        private const val ASSET = "emojis.txt"
        private val TONES = listOf("\uD83C\uDFFB", "\uD83C\uDFFC", "\uD83C\uDFFD", "\uD83C\uDFFE", "\uD83C\uDFFF")

        /** Loads and filters the catalog. Call only when the emoji page opens. */
        fun load(context: Context): EmojiCatalog {
            val raw = runCatching { context.assets.open(ASSET).bufferedReader().use { it.readText() } }.getOrDefault("")
            val paint = Paint()
            return parse(raw) { paint.hasGlyph(it) }
        }

        internal fun parse(raw: String, hasGlyph: (String) -> Boolean): EmojiCatalog {
            // If the runtime has no emoji font at all (e.g. a headless JVM test), keep all entries instead of an empty grid.
            val check: (String) -> Boolean = if (hasGlyph("😀")) hasGlyph else { _ -> true }
            val sections = EmojiGroup.entries.filter { it.section != null }.associateBy { it.section!! }
            val groups = LinkedHashMap<EmojiGroup, MutableList<EmojiEntry>>()
            var current: EmojiGroup? = null
            for (line in raw.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.startsWith('#')) {
                    current = sections[trimmed.removePrefix("#").trim()]
                    continue
                }
                val group = current ?: continue
                val bucket = groups.getOrPut(group, ::ArrayList)
                for (token in trimmed.split(' ')) {
                    if (token.isEmpty()) continue
                    val toned = token.endsWith('*')
                    val glyph = if (toned) token.dropLast(1) else token
                    if (!check(glyph)) continue
                    val variants = if (toned) skinToneVariants(glyph, check) else emptyList()
                    bucket += EmojiEntry(glyph, variants)
                }
            }
            return EmojiCatalog(groups, check)
        }

        internal fun skinToneVariants(base: String, hasGlyph: (String) -> Boolean): List<String> {
            val root = base.removeSuffix("\uFE0F")
            val toned = TONES.map { root + it }.filter(hasGlyph)
            return if (toned.isEmpty()) emptyList() else listOf(base) + toned
        }

        private fun stripSkinTone(glyph: String): String {
            var out = glyph
            for (t in TONES) out = out.replace(t, "")
            return out.removeSuffix("\uFE0F")
        }
    }
}

/** Last-used emojis, kept locally in their own pref file so backups and bug reports stay clear. */
class EmojiRecents(private val context: Context) {
    private val prefs by lazy { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private var cached: MutableList<String>? = null

    fun list(): List<String> = items().toList()

    fun record(glyph: String) {
        val list = items()
        list.remove(glyph)
        list.add(0, glyph)
        while (list.size > LIMIT) list.removeAt(list.lastIndex)
        prefs.edit().putString(KEY, list.joinToString("\n")).apply()
    }

    private fun items(): MutableList<String> = cached ?: run {
        val raw = prefs.getString(KEY, null).orEmpty()
        raw.split('\n').filter { it.isNotEmpty() }.take(LIMIT).toMutableList().also { cached = it }
    }

    companion object {
        private const val PREFS = "voima_emoji"
        private const val KEY = "recents"
        const val LIMIT = 24
    }
}
