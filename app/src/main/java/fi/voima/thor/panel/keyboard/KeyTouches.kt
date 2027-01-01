package fi.voima.thor.panel.keyboard

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** Runs something later; the view's handler, or a test's clock. */
interface KeyTimer {
    fun after(ms: Long, block: () -> Unit): Cancel
    fun interface Cancel { fun cancel() }
}

/** Everything a key does that isn't typing. */
interface KeyActions {
    fun mode(mode: KeyboardMode)
    fun close()
    fun key(scan: Int, down: Boolean)

    /** Android repeats a held key of the virtual keyboard, but not one that goes to the app by itself. */
    val repeatsKeys: Boolean get() = true
    fun button(button: Int, down: Boolean)

    /** One step of the text cursor, left (-1) or right (1). */
    fun cursor(step: Int)

    /** Switches the active group on the emoji page. */
    fun emojiGroup(group: EmojiGroup) = Unit

    /** Copies what is selected in the text field. */
    fun copy() = Unit

    /** Puts what was copied last into the text field. */
    fun paste() = Unit

    /** A finger drew [path] over the letters. It is written over as soon as another one lands. */
    fun swiped(path: SwipePath) = Unit
}

/**
 * Follows every finger on the keys. A letter is typed when its finger lifts or when the next one lands, whichever is
 * first, so two thumbs can overlap and letters keep the order in which they were pressed. Keys that can be held go
 * down with the finger and up with it; [cancel] lets go of all of them and types nothing.
 */
class KeyTouches(
    private val typist: Typist,
    private val actions: KeyActions,
    private val timer: KeyTimer,
    private val onChange: () -> Unit = {},
) {
    /** One finger on a key. */
    class Press(var key: Key, val startX: Float) {
        internal var done = false
        internal var timer: KeyTimer.Cancel? = null
        internal var release: (() -> Unit)? = null
        internal var heldKey: Typist.HeldKey? = null
        internal var cursorX = 0f
        internal var x = startX

        /** Where the finger was as the alternates showed, and whether it has clearly moved since. */
        internal var holdX = 0f
        internal var picks = false

        /** Which alternate is picked while a hold shows them; -1 while it doesn't. */
        var alternate = -1
            internal set
        var movesCursor = false
            internal set

        /** The letter it landed on, for a finger that can still become a swipe, and how often it has changed keys since. */
        internal var first: Key? = null
        internal var changes = 0

        /** It draws a word: no key is under it any more. */
        var swipes = false
            internal set
    }

    private val presses = LinkedHashMap<Int, Press>()
    private val held = HashMap<KeyAct, Int>()

    /** Where Shift, Ctrl, Alt or Fn stands. Each is really down in every state but none. */
    private class Latch {
        /** Down without a finger: for the next key or click, or [locked] until the next tap. */
        var on = false
        var locked = false
        var finger = false

        /** A key or click went with it since the finger landed. */
        var used = false
        var turnsOff = false
        var downAt = NEVER
        var tappedAt = NEVER
        var ends: KeyTimer.Cancel? = null
    }

    private val latches = LinkedHashMap<KeyAct.Modifier, Latch>()

    val pressed: Collection<Press> get() = presses.values
    val active: Boolean get() = presses.isNotEmpty()
    fun pressOf(id: Int): Press? = presses[id]
    fun isLocked(act: KeyAct) = latches[act]?.locked == true
    fun isHeld(act: KeyAct) = act in held

    /** Whether a finger can draw a word over the letters. Off, nothing stays of the last one, also with the finger still down. */
    var swipeable = false
        set(value) {
            if (field == value) return
            field = value
            if (value) return
            presses.values.forEach {
                it.first = null
                if (it.swipes) it.done = true
            }
            path.forget()
            onChange()
        }
    val path by lazy(LazyThreadSafetyMode.NONE) { SwipePath() }
    val swiping: Boolean get() = swipeable && presses.values.any { it.swipes && !it.done }

    /** The digits are F keys now. */
    val fn: Boolean get() = isHeld(KeyAct.Modifier(Scan.FN))

    fun down(id: Int, key: Key, x: Float, now: Long, y: Float = key.centerY, keyAfterLayoutChange: () -> Key? = { key }) {
        val typingLayout = typist.typingLayout
        val letterLayout = typist.letterLayout
        // The next finger is down before the last one lifted: that one's letter comes first.
        presses.values.forEach(::finish)
        // A language switch or Ctrl chord can change which letter is now under this thumb. A sign stays what it was.
        val target = if (key.isLetter && (typingLayout != typist.typingLayout || letterLayout != typist.letterLayout)) {
            keyAfterLayoutChange() ?: return
        } else key
        val p = Press(target, x)
        presses[id] = p
        // Alone on the keys: with another finger down it is fast typing, whatever way the thumb slips.
        if (swipeable && presses.size == 1 && target.isLetter && !typist.insideWord && !typist.chord && !typist.fn) {
            p.first = target
            path.start(x, y)
        }
        when (val act = target.act) {
            is KeyAct.Text -> startText(p)
            is KeyAct.Emoji -> startEmoji(p)
            // The finger can be gone by the time the word before it is found, so then it is a tap.
            is KeyAct.Code -> if (!typist.waits { withModifiers(); press(act)() }) {
                withModifiers()
                p.release = press(act)
                if (target.isArrow && !actions.repeatsKeys) repeat(p, REPEAT_AFTER_MS) { send(p.key.act, true) }
            }
            is KeyAct.Mouse -> {
                withModifiers()
                p.release = press(act)
            }
            is KeyAct.Modifier -> {
                modifierDown(act, now)
                p.release = { modifierUp(act, lastTime) }
            }
            KeyAct.Backspace -> {
                typist.backspace()
                repeat(p, REPEAT_AFTER_MS, typist::backspace)
            }
            KeyAct.Shift -> {
                typist.shiftDown(now)
                p.release = typist::shiftUp
            }
            KeyAct.StickyCtrl -> sticky(p, Scan.CTRL)
            KeyAct.StickyAlt -> sticky(p, Scan.ALT)
            KeyAct.StickyFn -> sticky(p, Scan.FN)
            KeyAct.PcKeys -> typist.switchPcKeys()
            KeyAct.Select -> typist.switchSelecting()
            is KeyAct.Page -> typist.show(act.page)
            is KeyAct.EmojiGroupTab -> actions.emojiGroup(act.group)
            is KeyAct.Mode -> actions.mode(act.mode)
            KeyAct.Space, KeyAct.SwitchLayout, KeyAct.Enter, KeyAct.Close, is KeyAct.Suggestion, KeyAct.Paste, KeyAct.DismissPaste,
            KeyAct.Copy, KeyAct.PasteNow -> Unit
        }
        onChange()
    }

    private fun startText(p: Press) {
        val text = (p.key.act as KeyAct.Text).text
        if (!typist.field.takesText) {
            val held = typist.hold(text) { scan, usesAlt ->
                releaseConflictingTextHolds(p, scan, usesAlt)
            }
            p.heldKey = held
            p.release = held?.let {
                {
                    it.release()
                    p.heldKey = null
                }
            }
            p.done = held != null
            return
        }
        // Ctrl and Alt go with the letter, also when it is pressed long.
        if (p.key.alternates.isNotEmpty() && !typist.chord) p.timer = timer.after(HOLD_MS) {
            p.alternate = 0
            p.holdX = p.x
            onChange()
        }
    }

    private fun startEmoji(p: Press) {
        if (p.key.alternates.isNotEmpty()) p.timer = timer.after(HOLD_MS) {
            p.alternate = 0
            p.holdX = p.x
            onChange()
        }
    }

    /**
     * The Cyrillic keymap gives a scan code different letters with and without Alt.
     * Release those holds before reusing a scan code or changing its Alt state.
     */
    private fun releaseConflictingTextHolds(except: Press, nextScan: Int, nextUsesAlt: Boolean) {
        for (other in presses.values) {
            if (other === except) continue
            val held = other.heldKey ?: continue
            if (held.scan == nextScan || held.usesAlt || nextUsesAlt) {
                other.release?.invoke()
                other.release = null
            }
        }
    }

    private fun modifierDown(act: KeyAct.Modifier, now: Long) {
        val l = latches.getOrPut(act, ::Latch)
        // Its last chord is over and only lingers, so this is a new tap.
        if (l.ends != null) l.on = false
        l.ends?.cancel()
        l.ends = null
        val again = l.on && !l.locked && now - l.tappedAt <= DOUBLE_MS
        l.turnsOff = l.on && !again
        if (again) l.locked = true
        l.finger = true
        l.used = false
        l.downAt = now
        if (!isHeld(act)) take(act)
    }

    private fun modifierUp(act: KeyAct.Modifier, now: Long) {
        val l = latches[act] ?: return
        l.finger = false
        // Held along with a key, or held for long, it was a plain key. Only a tap leaves it down.
        if (l.turnsOff || l.used || now - l.downAt > TAP_MS) {
            endModifier(act, l)
        } else {
            l.on = true
            l.tappedAt = now
        }
    }

    private fun endModifier(act: KeyAct.Modifier, l: Latch) {
        l.ends?.cancel()
        l.ends = null
        l.on = false
        l.locked = false
        if (!l.finger) letGo(act)
        onChange()
    }

    /** A key or click starts: it gets the modifiers that are down, and the ones the last key had are let go first. */
    private fun withModifiers() {
        for ((act, l) in latches) {
            if (l.ends != null) endModifier(act, l) else if (isHeld(act)) l.used = true
            l.tappedAt = NEVER
        }
    }

    /** That key or click ended. Games that look once per frame must still see the modifier with it, so it goes a little later. */
    private fun modifiersDone() {
        for ((act, l) in latches) {
            if (l.on && !l.locked && !l.finger && l.used && l.ends == null) l.ends = timer.after(MODIFIER_LINGER_MS) { endModifier(act, l) }
        }
    }

    /** A mouse button from the touchpad. A click there ends a tapped modifier too, and never lets go of a button a finger holds. */
    fun padButton(button: Int, down: Boolean) {
        val act = KeyAct.Mouse(button)
        if (down) {
            withModifiers()
            take(act)
        } else {
            letGo(act)
            modifiersDone()
        }
        onChange()
    }

    /** Scrolling with a modifier that is held makes it a plain key; a tapped one stays for the next key. */
    fun padWheel() = latches.values.forEach { if (it.finger) it.used = true }

    fun move(id: Int, x: Float, y: Float, layout: KeyboardLayout) {
        val p = presses[id] ?: return
        p.x = x
        if (p.swipes) {
            if (!p.done) path.add(x, y)
            return
        }
        if (p.alternate >= 0) {
            // Near the right edge the row is moved left, so another sign than the first is over a finger that only trembles.
            if (!p.picks && abs(x - p.holdX) < ALTERNATE_WIDTH / 2) return
            p.picks = true
            val pick = alternateAt(p.key, x)
            if (pick != p.alternate) { p.alternate = pick; onChange() }
            return
        }
        when (val act = p.key.act) {
            KeyAct.Space -> if (!p.done) slide(p, x)
            is KeyAct.Text -> if (!p.done) {
                if (p.first != null) path.add(x, y)
                // A thumb rolls as it lands, so only a clear move to another key counts.
                val next = if (p.key.distance2(x, y) > SLIP * SLIP) layout.keyAt(x, y) else null
                val changes = next != null && next.act is KeyAct.Text && next != p.key
                if (changes) {
                    p.timer?.cancel()
                    p.key = next!!
                    p.changes++
                }
                if (isSwipe(p, x, y)) {
                    p.timer?.cancel()
                    p.swipes = true
                } else if (changes) startText(p) else return
                onChange()
            }
            is KeyAct.Code -> if (p.key.isArrow && p.release != null && p.key.distance2(x, y) > SLIP * SLIP) {
                // Sliding from one arrow to the next turns the map's movement without lifting the thumb.
                val next = layout.keyAt(x, y) ?: return
                if (!next.isArrow || next == p.key) return
                p.release = press(next.act)
                letGo(act)
                p.key = next
                onChange()
            }
            else -> Unit
        }
    }

    /** The next ([by] 1) or last (-1) of the signs a hold shows, for a press without a finger. False at either end. */
    fun pick(id: Int, by: Int): Boolean {
        val p = presses[id] ?: return false
        if (p.alternate + by !in p.key.alternates.indices) return false
        p.alternate += by
        onChange()
        return true
    }

    /** Correcting a tap goes fairly straight to a key beside the first one. Well past those keys, or with a turn, it is a word. */
    private fun isSwipe(p: Press, x: Float, y: Float): Boolean {
        val first = p.first ?: return false
        if (!p.key.isLetter || p.key == first) return false
        val pastX = max(0f, abs(x - first.centerX) - 1.5f * first.w)
        val pastY = max(0f, abs(y - first.centerY) - 1.5f * first.h)
        if (hypot(pastX, pastY) > PAST * first.w) return true
        return p.changes > 1 && path.length > max(TURN_AFTER * first.w, TURN * hypot(x - path.x[0], y - path.y[0]))
    }

    fun up(id: Int, now: Long) {
        val p = presses.remove(id) ?: return
        finish(p, now)
        p.release?.invoke()
        p.release = null
        onChange()
    }

    /** Drops one pointer's press without typing, such as when a drag turns into a scroll on the emoji page. */
    fun cancelPointer(id: Int) {
        val p = presses.remove(id) ?: return
        p.timer?.cancel()
        p.release?.invoke()
        p.release = null
        onChange()
    }

    /** Types nothing more and lets go of every key, also the modifiers that stay down. */
    fun cancel() {
        presses.values.forEach {
            it.timer?.cancel()
            it.release?.invoke()
        }
        presses.clear()
        latches.values.forEach { it.ends?.cancel() }
        latches.clear()
        held.keys.toList().forEach(::send)
        held.clear()
        typist.cancel()
        onChange()
    }

    private fun finish(p: Press) = finish(p, null)

    /** [now] is null when another finger landed: then only what is being typed ends. */
    private fun finish(p: Press, now: Long?) {
        if (p.key.act != KeyAct.Backspace || now != null) p.timer?.cancel()
        if (p.done) {
            if (now == null && p.heldKey?.usesAlt == true) {
                p.release?.invoke()
                p.release = null
            }
            return
        }
        if (p.swipes) {
            p.done = true
            actions.swiped(path)
            return
        }
        when (val act = p.key.act) {
            is KeyAct.Text -> typist.type(if (p.alternate >= 0) p.key.alternates[p.alternate] else act.text)
            is KeyAct.Emoji -> if (now != null) typist.emoji(if (p.alternate >= 0) p.key.alternates[p.alternate] else act.glyph) else return
            KeyAct.Space -> if (!p.movesCursor) typist.space(now ?: lastTime)
            KeyAct.SwitchLayout -> typist.switchLayout()
            KeyAct.Enter -> if (now != null) typist.enter() else return
            KeyAct.Close -> if (now != null) actions.close() else return
            is KeyAct.Suggestion -> if (now != null) typist.pick(act.index) else return
            KeyAct.Paste -> if (now != null) typist.paste() else return
            KeyAct.DismissPaste -> if (now != null) typist.dismissPaste() else return
            KeyAct.Copy -> if (now != null) { actions.copy(); typist.endSelecting() } else return
            KeyAct.PasteNow -> if (now != null) actions.paste() else return
            else -> return
        }
        p.done = true
        p.alternate = -1
    }

    /** The time of the newest touch, for a space that ends because another finger landed. */
    var lastTime = 0L

    private fun slide(p: Press, x: Float) {
        if (!p.movesCursor) {
            // Until the cursor makes a step it can be a thumb that slipped, and that one wants its space.
            if (abs(x - p.startX) < CURSOR_START + CURSOR_STEP) return
            p.movesCursor = true
            p.cursorX = p.startX + if (x > p.startX) CURSOR_START else -CURSOR_START
            onChange()
        }
        while (abs(x - p.cursorX) >= CURSOR_STEP) {
            val step = if (x > p.cursorX) 1 else -1
            p.cursorX += step * CURSOR_STEP
            if (!typist.waits { actions.cursor(step) }) actions.cursor(step)
        }
    }

    private fun repeat(p: Press, delay: Long, again: () -> Unit) {
        p.timer = timer.after(delay) {
            again()
            repeat(p, REPEAT_EVERY_MS, again)
        }
    }

    private fun sticky(p: Press, scan: Int) {
        typist.stickyDown(scan)
        p.release = { typist.stickyUp(scan) }
    }

    /** Puts [act] down and returns what lets go of it. */
    private fun press(act: KeyAct): () -> Unit {
        val letGoOfModifiers = take(act)
        return { letGo(act); letGoOfModifiers(); modifiersDone() }
    }

    /** Returns what lets go of the Shift, Ctrl and Alt that [act] got in Type. */
    private fun take(act: KeyAct): () -> Unit {
        val letGoOfModifiers = typist.holdModifiers()
        val n = held.merge(act, 1, Int::plus)
        if (n == 1) send(act, true)
        return letGoOfModifiers
    }

    private fun letGo(act: KeyAct) {
        val n = (held[act] ?: return) - 1
        if (n > 0) held[act] = n else { held -= act; send(act, false) }
    }

    private fun send(act: KeyAct) = send(act, false)

    private fun send(act: KeyAct, down: Boolean) {
        when (act) {
            is KeyAct.Code -> actions.key(act.scan, down)
            is KeyAct.Mouse -> actions.button(act.button, down)
            is KeyAct.Modifier -> if (act.scan != Scan.FN) actions.key(act.scan, down)
            else -> Unit
        }
    }

    companion object {
        const val HOLD_MS = 320L
        const val REPEAT_AFTER_MS = 400L
        const val REPEAT_EVERY_MS = 45L

        /** A modifier tapped for no longer than this stays down for the next key. */
        const val TAP_MS = 300L
        const val DOUBLE_MS = 350L
        const val MODIFIER_LINGER_MS = 70L
        private const val NEVER = Long.MIN_VALUE / 2
        const val SLIP = 26f

        /** In keys: how far past the neighbours of the first letter a finger swipes, and after how much path a turn counts as one. */
        private const val PAST = 0.3f
        private const val TURN_AFTER = 1.8f

        /** So much longer than a straight line is a path with a turn. */
        private const val TURN = 1.5f
        const val CURSOR_START = 30f
        const val CURSOR_STEP = 30f

        /** Width of one alternate in the row a hold shows. */
        const val ALTERNATE_WIDTH = 104f

        /** Left edge of that row: it starts over the key and stays on the screen. */
        fun alternatesLeft(key: Key): Float {
            val width = key.alternates.size * ALTERNATE_WIDTH
            return (key.centerX - ALTERNATE_WIDTH / 2).coerceIn(16f, KeyboardLayouts.WIDTH - 16f - width)
        }

        fun alternateAt(key: Key, x: Float): Int =
            ((x - alternatesLeft(key)) / ALTERNATE_WIDTH).toInt().coerceIn(0, key.alternates.size - 1)
    }
}
