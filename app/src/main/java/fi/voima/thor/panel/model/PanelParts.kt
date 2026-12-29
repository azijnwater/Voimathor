package fi.voima.thor.panel.model

import fi.voima.thor.core.Thor
import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A part of the bottom panel the player can place. Sizes are in cells of [PanelGrid]; [w] and [h] are what it starts with. */
enum class PanelPart(val key: String, @StringRes private val titleRes: Int, val minW: Int, val minH: Int, val w: Int, val h: Int) {
    FPS("fps", R.string.fps_and_refresh_rate, 2, 2, 4, 7),
    TILES("tiles", R.string.tiles, 2, 3, 6, 7),
    TEMP("temp", R.string.temperature, 2, 2, 2, 3),
    FAN("fan", R.string.fan, 2, 2, 2, 3),
    GAUGES("gauges", R.string.cpu_gpu_power_and_ram, 3, 2, 6, 3),
    LINE("line", R.string.readings_in_one_line, 6, 1, 10, 1),
    SCREENS("screens", R.string.screen_modes, 5, 3, 10, 4),
    BRIGHTNESS("brightness", R.string.brightness, 2, 2, 5, 6),
    VOLUME("volume", R.string.volume, 2, 2, 5, 6),
    ;

    val title: String get() = str(titleRes)

    companion object {
        fun fromKey(key: String): PanelPart? = entries.firstOrNull { it.key == key }
    }
}

/** [part] on a page: its top left cell and its size in cells. */
data class PlacedPart(val part: PanelPart, val x: Int, val y: Int, val w: Int, val h: Int) {
    val right: Int get() = x + w
    val bottom: Int get() = y + h
    val area: Int get() = w * h
    val fits: Boolean get() = w >= part.minW && h >= part.minH

    fun overlaps(o: PlacedPart): Boolean = x < o.right && o.x < right && y < o.bottom && o.y < bottom
}

typealias PartPage = List<PlacedPart>

/** The side or corner of a part being pulled. */
enum class PartEdge(val left: Boolean = false, val top: Boolean = false, val right: Boolean = false, val bottom: Boolean = false) {
    LEFT(left = true),
    TOP(top = true),
    RIGHT(right = true),
    BOTTOM(bottom = true),
    TOP_LEFT(left = true, top = true),
    TOP_RIGHT(top = true, right = true),
    BOTTOM_LEFT(left = true, bottom = true),
    BOTTOM_RIGHT(right = true, bottom = true),
}

/**
 * How parts share a page of [COLUMNS] by [ROWS] cells. Every function gives a page without overlaps and with every part at
 * its smallest size or larger, or null when there is no room.
 */
object PanelGrid {
    const val COLUMNS = 10
    const val ROWS = 10

    /** What a smaller part costs against a longer way, per cell lost. */
    private const val SHRINK_COST = 0.6

    private val byAreaDown = compareByDescending<PlacedPart> { it.area }

    /**
     * Puts [moved] down on [page] and makes room for it. In order: the parts in its way slide aside, pushing others along
     * where needed; it lands a little further where they can; it trades places with the part under it ([from] is where it
     * came from); parts get smaller.
     */
    fun place(page: PartPage, moved: PlacedPart, from: PlacedPart? = null): PartPage? {
        val others = page.filter { it.part != moved.part }
        fun slide(m: PlacedPart): PartPage? {
            val (hits, rest) = others.partition { it.overlaps(m) }
            if (hits.isEmpty()) return listOf(m) + others
            return settle(listOf(m) + rest, hits, shrink = false) ?: settle(listOf(m), others, shrink = false)
        }
        slide(moved)?.let { return it }

        // Close is good enough: the nearest place, up to its own size away, where nothing has to change size. Its old place
        // counts as further off, so a part that is on its way somewhere goes there.
        val near = buildList {
            for (y in 0..ROWS - moved.h) for (x in 0..COLUMNS - moved.w) {
                val d = hypot((x - moved.x).toDouble() / moved.w, (y - moved.y).toDouble() / moved.h)
                val home = from != null && x == from.x && y == from.y
                if (d > 0 && d <= 1) add((if (home) d * HOME_PULL else d) to moved.copy(x = x, y = y))
            }
        }
        near.sortedBy { it.first }.firstNotNullOfOrNull { slide(it.second) }?.let { return it }

        val hits = others.filter { it.overlaps(moved) }
        val under = hits.maxByOrNull { it.area }
        if (from != null && under != null && under.area < moved.area * 2.6 && moved.area < under.area * 2.6) {
            val there = moved.copy(x = under.x, y = under.y, w = under.w, h = under.h)
            val back = under.copy(x = from.x, y = from.y, w = from.w, h = from.h)
            if (there.fits && back.fits) return listOf(there, back) + others.filter { it != under }
        }
        val small = moved.copy(
            w = max(moved.part.minW, min(moved.w, 3)),
            h = max(moved.part.minH, min(moved.h, 3)),
        )
        return settle(listOf(moved) + (others - hits.toSet()), hits, shrink = true)
            ?: settle(listOf(moved), others, shrink = false)
            ?: settle(listOf(moved), others, shrink = true)
            ?: settle(listOf(small) + others.filter { !it.overlaps(small) }, others.filter { it.overlaps(small) }, shrink = true)
            ?: settle(listOf(small), others, shrink = true)
    }

    /**
     * Places [loose] around [fixed], each as near to where it was as it gets, and smaller only with [shrink]. The largest
     * goes first. When that leaves no place for the others, it gives up a row or column at a time.
     */
    private fun settle(fixed: PartPage, loose: PartPage, shrink: Boolean): PartPage? {
        var parts = loose
        while (true) {
            settleOnce(fixed, parts, shrink)?.let { return it }
            if (!shrink) return null
            val i = parts.indices.filter { parts[it].w > parts[it].part.minW || parts[it].h > parts[it].part.minH }
                .maxByOrNull { parts[it].area } ?: return null
            val p = parts[i]
            val lower = p.h > p.part.minH && (p.w <= p.part.minW || p.h >= p.w)
            parts = parts.toMutableList().also { it[i] = if (lower) p.copy(h = p.h - 1) else p.copy(w = p.w - 1) }
        }
    }

    private fun settleOnce(fixed: PartPage, loose: PartPage, shrink: Boolean): PartPage? {
        val out = fixed.toMutableList()
        for (p in loose.sortedWith(byAreaDown)) {
            var best: PlacedPart? = null
            var bestCost = Double.MAX_VALUE
            for (w in p.w downTo if (shrink) min(p.part.minW, p.w) else p.w) {
                for (h in p.h downTo if (shrink) min(p.part.minH, p.h) else p.h) {
                    for (y in 0..ROWS - h) for (x in 0..COLUMNS - w) {
                        val way = hypot(x + w / 2.0 - p.x - p.w / 2.0, y + h / 2.0 - p.y - p.h / 2.0)
                        val cost = way + (p.area - w * h) * SHRINK_COST
                        if (cost >= bestCost) continue
                        val c = PlacedPart(p.part, x, y, w, h)
                        if (out.any { it.overlaps(c) }) continue
                        best = c
                        bestCost = cost
                    }
                }
            }
            out += best ?: return null
        }
        return out
    }

    /** [placed] with [edge] pulled by [dx] and [dy] cells, inside the page and never under its smallest size. */
    fun pulled(placed: PlacedPart, edge: PartEdge, dx: Int, dy: Int): PlacedPart {
        var (_, x, y, w, h) = placed
        if (edge.right) w = (w + dx).coerceIn(placed.part.minW, COLUMNS - x)
        if (edge.bottom) h = (h + dy).coerceIn(placed.part.minH, ROWS - y)
        if (edge.left) {
            x = (x + dx).coerceIn(0, placed.right - placed.part.minW)
            w = placed.right - x
        }
        if (edge.top) {
            y = (y + dy).coerceIn(0, placed.bottom - placed.part.minH)
            h = placed.bottom - y
        }
        return placed.copy(x = x, y = y, w = w, h = h)
    }

    /** Resizes [was] to [now] by its [edge]. The parts along that edge give way, and grow along when it moves back. */
    fun stretch(page: PartPage, was: PlacedPart, now: PlacedPart, edge: PartEdge): PartPage? {
        val others = page.filter { it.part != was.part }
        val out = mutableListOf(now)
        var fits = true
        for (o in others) {
            if (o.overlaps(now)) {
                val cut = buildList {
                    if (edge.right && o.right > now.right) add(o.copy(x = now.right, w = o.right - now.right))
                    if (edge.left && o.x < now.x) add(o.copy(w = now.x - o.x))
                    if (edge.bottom && o.bottom > now.bottom) add(o.copy(y = now.bottom, h = o.bottom - now.bottom))
                    if (edge.top && o.y < now.y) add(o.copy(h = now.y - o.y))
                }.filter { it.fits && !it.overlaps(now) }.maxByOrNull { it.area }
                if (cut == null) {
                    fits = false
                    break
                }
                out += cut
                continue
            }
            val beside = o.y >= was.y && o.bottom <= was.bottom
            val stacked = o.x >= was.x && o.right <= was.right
            out += when {
                edge.right && beside && o.x == was.right && now.right < was.right -> o.copy(x = now.right, w = o.right - now.right)
                edge.left && beside && o.right == was.x && now.x > was.x -> o.copy(w = now.x - o.x)
                edge.bottom && stacked && o.y == was.bottom && now.bottom < was.bottom ->
                    o.copy(y = now.bottom, h = o.bottom - now.bottom)
                edge.top && stacked && o.bottom == was.y && now.y > was.y -> o.copy(h = now.y - o.y)
                else -> o
            }
        }
        if (fits && isClear(out)) return out
        val (hits, rest) = others.partition { it.overlaps(now) }
        return settle(listOf(now) + rest, hits, shrink = true)
    }

    /** [page] with [part] at its own size in the first free place, or null. */
    fun free(page: PartPage, part: PlacedPart): PartPage? {
        for (y in 0..ROWS - part.h) for (x in 0..COLUMNS - part.w) {
            val p = part.copy(x = x, y = y)
            if (page.none { it.overlaps(p) }) return page + p
        }
        return null
    }

    /** [page] with [part] in the first free place, as large as fits there, or with the others making room. */
    fun add(page: PartPage, part: PanelPart): PartPage? {
        if (page.any { it.part == part }) return page
        for (w in part.w downTo part.minW) for (h in part.h downTo part.minH) {
            for (y in 0..ROWS - h) for (x in 0..COLUMNS - w) {
                val p = PlacedPart(part, x, y, w, h)
                if (page.none { it.overlaps(p) }) return page + p
            }
        }
        val w = max(part.minW, min(part.w, 4))
        return place(page, PlacedPart(part, 0, ROWS - part.minH, w, part.minH))
    }

    /** Lets every part grow into the free cells beside it. */
    fun fillGaps(page: PartPage): PartPage {
        val out = page.toMutableList()
        do {
            var grew = false
            for (i in out.indices) for (edge in listOf(PartEdge.RIGHT, PartEdge.LEFT, PartEdge.BOTTOM, PartEdge.TOP)) {
                val p = out[i]
                val step = if (edge.left || edge.top) -1 else 1
                val bigger = pulled(p, edge, step, step)
                if (bigger == p || out.any { it.part != p.part && it.overlaps(bigger) }) continue
                out[i] = bigger
                grew = true
            }
        } while (grew)
        return out
    }

    fun hasGaps(page: PartPage): Boolean = page.sumOf { it.area } < COLUMNS * ROWS

    fun isClear(page: PartPage): Boolean =
        page.indices.all { i -> (i + 1 until page.size).none { page[i].overlaps(page[it]) } }

    /** `fps,0,0,4,7;tiles,4,0,6,7|screens,...`: the Mode page, then the Settings page. */
    fun encode(pages: List<PartPage>): String =
        pages.joinToString("|") { page -> page.joinToString(";") { "${it.part.key},${it.x},${it.y},${it.w},${it.h}" } }

    /** Reads [encode]'s form. A part that is unknown, twice there, off the page or over another one is left out. */
    fun decode(text: String?): List<PartPage>? {
        val pages = text?.split("|")?.takeIf { it.size == PAGES } ?: return null
        val seen = mutableSetOf<PanelPart>()
        return pages.map { page ->
            page.split(";").fold(emptyList()) { done, entry ->
                val f = entry.split(",")
                val part = PanelPart.fromKey(f[0])
                val n = f.drop(1).mapNotNull { it.toIntOrNull() }
                val p = if (part != null && n.size == 4) PlacedPart(part, n[0], n[1], n[2], n[3]) else null
                val good = p != null && p.fits && p.x >= 0 && p.y >= 0 && p.right <= COLUMNS && p.bottom <= ROWS &&
                    done.none { it.overlaps(p) } && seen.add(p.part)
                if (good) done + p!! else done
            }
        }
    }

    private const val HOME_PULL = 1.7
    const val PAGES = 2
    const val MODE_PAGE = 0
    const val SETTINGS_PAGE = 1

    /** Where the parts of a layout from before they could be moved are. */
    fun fixed(l: PanelLayout): List<PartPage> {
        val mode = buildList {
            val sliders = listOfNotNull(PanelPart.BRIGHTNESS.takeIf { l.brightness }, PanelPart.VOLUME.takeIf { l.volume })
            if (l.displayModes) add(PlacedPart(PanelPart.SCREENS, 0, 0, COLUMNS, if (sliders.isEmpty()) ROWS else 4))
            val top = if (l.displayModes) 4 else 0
            sliders.forEachIndexed { i, p ->
                val w = COLUMNS / sliders.size
                add(PlacedPart(p, i * w, top, w, ROWS - top))
            }
        }
        val rows = when (l.readouts) {
            Readouts.FULL -> 7
            Readouts.LINE -> 9
            Readouts.OFF -> ROWS
        }
        val settings = buildList {
            if (l.fpsCard) add(PlacedPart(PanelPart.FPS, 0, 0, 4, rows))
            val x = if (l.fpsCard) 4 else 0
            add(PlacedPart(PanelPart.TILES, x, 0, COLUMNS - x, rows))
            when (l.readouts) {
                Readouts.FULL -> {
                    add(PlacedPart(PanelPart.TEMP, 0, 7, 2, 3))
                    add(PlacedPart(PanelPart.FAN, 2, 7, 2, 3))
                    add(PlacedPart(PanelPart.GAUGES, 4, 7, 6, 3))
                }
                Readouts.LINE -> add(PlacedPart(PanelPart.LINE, 0, 9, COLUMNS, 1))
                Readouts.OFF -> Unit
            }
        }
        return listOf(mode, settings)
    }
}

/** A ready-made layout to start from. */
enum class PanelPreset(@StringRes private val titleRes: Int, val layout: PanelLayout) {
    ORIGINAL(R.string.original, PanelLayout()),
    GAMING(
        R.string.gaming,
        PanelLayout(columns = 6, rows = 1).arranged(
            "screens,0,0,10,4;brightness,0,4,5,6;volume,5,4,5,6|" +
                "fps,0,0,4,6;gauges,4,0,6,3;temp,4,3,3,3;fan,7,3,3,3;tiles,0,6,10,4",
        ),
    ),
    SLIDERS(
        R.string.sliders,
        PanelLayout(columns = 4, rows = 2).arranged(
            "screens,0,0,10,5;gauges,0,5,10,5|" +
                "tiles,0,0,6,7;brightness,6,0,2,7;volume,8,0,2,7;fps,0,7,6,3;temp,6,7,2,3;fan,8,7,2,3",
        ),
    ),
    MINIMAL(
        R.string.minimal,
        PanelLayout(columns = 6, rows = 2).arranged(
            "screens,0,0,10,4;brightness,0,4,5,6;volume,5,4,5,6|fps,0,0,6,4;temp,6,0,2,4;fan,8,0,2,4;tiles,0,4,10,6",
        ),
    ),
    ;

    val title: String get() = str(titleRes)

    /** This layout for a player who has [current]: the start page and hidden details are their own choice and stay. */
    fun over(current: PanelLayout): PanelLayout =
        layout.without(Thor.profile.missingParts).copy(startPage = current.startPage, hidden = current.hidden)
}

private fun PanelLayout.arranged(pages: String): PanelLayout = withPages(checkNotNull(PanelGrid.decode(pages)))
