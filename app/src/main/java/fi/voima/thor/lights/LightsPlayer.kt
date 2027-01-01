package fi.voima.thor.lights

import kotlin.math.abs

/** The `Settings.System` keys lights use. */
object LightSettings {
    const val KEY_ENABLED = "joystick_light_enabled"
    const val KEY_COLOR = "joystick_led_light_picker_color"
    const val KEY_BRIGHTNESS = "led_light_brightness_percent"

    /** The keys `lights-put` may write. */
    val SHARED: Set<String> = setOf(KEY_ENABLED, KEY_COLOR, KEY_BRIGHTNESS)
}

/**
 * What the player did, for diagnostics: its frame rate now (0 while still), the last frame's time, recent settings writes,
 * and whether moving frames go to the light chip.
 */
data class PlayerStats(val fps: Int, val lastWriteAt: Long?, val writesLastMinute: Int, val chip: Boolean = false)

/** Writes `Settings.System` values. A null value deletes the key. */
fun interface SettingsWriter {
    fun put(key: String, value: String?): Boolean
}

/**
 * Plays a look on the sticks, in the root helper. [play] replaces what plays; a static frame is written once, an
 * animated one [FPS] times a second. The thread starts at the first [play] and sleeps without a timeout whenever nothing
 * animates, so an idle player never wakes.
 *
 * A frame that stands and the one an animation settles on go to the setting and to [chip]. A moving look makes its first
 * [START_WRITES] writes to the setting alone: AYN's app switches the chip on when the setting changes, and the first frame
 * may be the colour it already has. The frames after that go to [chip] alone, because every settings write costs CPU in
 * `system_server` and AYN's app and a save of the settings file. AYN's app paints the setting's colour over them when the
 * brightness, the switch or the screen changes, so no moving frame is skipped: the next one is always there within
 * 1/[FPS] s. Only Screen, with three times the frames, leaves out one that looks like the one before ([StickChip]). A
 * fade starts from what the stick got last, or it would fall faster than [Glow.MAX_PER_100MS]. Not in Dynamic, which draws every frame.
 *
 * AYN's app reads the brightness and then takes about 50 ms to switch the power, so what it paints is older than our last
 * frame, and a slider being dragged would flicker between the two. For [AYN_PAINTS_MS] after a change of brightness or the
 * switch, frames go to the setting alone: one painter, in order.
 *
 * Without the chip's files, or once a write to them fails, moving frames go to the setting until the next [play]. There,
 * frames whose max per-channel RGB delta from the last write is below [MIN_COLOR_DELTA] are skipped unless [KEEP_MS] has
 * passed since the last write.
 *
 * Every write happens under [lock], so once [stop] or [handBack] returns no frame lands after it.
 *
 * [now] is `SystemClock.elapsedRealtime()`, the clock the app stamps a look's start with. [temperatureC] reads the
 * hotter of the CPU and GPU zones; it is called every [TEMP_MS] only while Temperature plays. Tests pass a [spawn] that
 * starts no thread and call [step].
 */
class LightsPlayer(
    private val settings: SettingsWriter,
    private val now: () -> Long,
    private val temperatureC: () -> Double?,
    private val chip: StickChip = StickChip(),
    private val screen: ScreenReader = ScreenReader { null },
    private val spawn: (name: String, body: () -> Unit) -> Unit = { name, body -> Thread(body, name).apply { isDaemon = true; start() } },
) {
    private val lock = Object()
    private var started = false

    private var look: Look? = null
    private var startMs = 0L
    private var beat = false
    private var battery = 100
    private var charging = false
    private var heat: Heat? = null
    private var glow = DARK
    private var previewPair: StickPair? = null
    private var bottomOnly = false
    private var nextScreenAt = 0L
    private var screenStill = 0
    private var screenFails = 0
    private val dynamic = DynamicColours()
    private var ledger = LightsLedger()

    /** The brightness key's factor; null until the app or a [put] says what it is, and the chip waits for that. */
    private var brightness: Float? = null

    /** A request changed what shows: the next step writes even when the frame equals the last write. */
    private var dirty = false
    private var frameBase = 0L
    private var nextFrameAt = 0L
    private var nextTempAt = 0L
    private var wasAnimated = false

    private val frame = CharArray(VALUE_LENGTH)

    /** What the setting holds; null when that isn't known or the chip has moved on from it. */
    private var lastWrittenPair: StickPair? = null
    private var lastWriteAt = 0L

    /** Settings writes since [play]. */
    private var lookWrites = 0

    /** Until then AYN's app alone paints a moving look. */
    private var aynPaintsUntil = Long.MIN_VALUE

    /** Colour writes to the setting since the helper started, for diagnostics. */
    var writes = 0L
        get() = synchronized(lock) { field }
        private set

    /** Writes per second over the last minute: [perSecond] slot `s % 60` counts second [secondOf]. */
    private val perSecond = IntArray(60)
    private val secondOf = LongArray(60) { -1 }

    fun stats(): PlayerStats = synchronized(lock) {
        val second = now() / 1000
        val onChip = chip.isOpen && brightness != null
        val fps = when {
            look == null || !wasAnimated -> 0
            look?.effect == Effect.SCREEN && !beat && onChip -> SCREEN_FPS
            else -> FPS
        }
        PlayerStats(
            fps = fps,
            lastWriteAt = lastWriteAt.takeIf { writes > 0 },
            writesLastMinute = (0 until 60).sumOf { if (second - secondOf[it] < 60) perSecond[it] else 0 },
            chip = onChip,
        )
    }

    fun play(look: Look, startMs: Long, beat: Boolean) = synchronized(lock) {
        val sameScreen = this.look?.effect == Effect.SCREEN && look.effect == Effect.SCREEN && !this.beat && !beat && this.startMs == startMs
        this.look = look
        this.startMs = startMs
        this.beat = beat
        heat = null
        if (!sameScreen) glow = DARK
        nextScreenAt = 0L
        screenStill = 0
        screenFails = 0
        nextTempAt = 0L
        frameBase = now()
        nextFrameAt = frameBase
        if (!sameScreen) {
            wasAnimated = false
            dirty = true
            lookWrites = 0
        }
        chip.open()
        chip.forget()
        ensureThread()
        lock.notifyAll()
    }

    /** [brightness] and [sticks] are the values of those keys, null when absent. */
    fun inputs(batteryPercent: Int, charging: Boolean, brightness: String?, sticks: String?, bottomOnly: Boolean = false) = synchronized(lock) {
        this.bottomOnly = bottomOnly
        chip.sticks(sticks)
        dim(brightness)
        if (battery == batteryPercent && this.charging == charging) return
        battery = batteryPercent
        this.charging = charging
        val l = look
        if (l != null && (beat || l.effect == Effect.BATTERY)) {
            dirty = true
            lock.notifyAll()
        }
    }

    /**
     * A new value of the brightness key. AYN's app answers one by painting the setting's colour, so a moving look puts its
     * colour of now there first, at most once a frame.
     */
    private fun dim(key: String?) {
        val next = StickChip.brightness(key)
        if (next == brightness) return
        brightness = next
        letAynPaint()
    }

    private fun letAynPaint() {
        chip.forget()
        if (look == null || !wasAnimated) return
        aynPaintsUntil = now() + AYN_PAINTS_MS
        if (lastWrittenPair == null) {
            dirty = true
            runCatching { step(now()) }
        }
    }

    /** Feeds live preview colours into Screen's normal glow/smoothing path; null resumes reading the real screen. */
    fun preview(pair: StickPair?) = synchronized(lock) {
        if (previewPair == pair) return
        previewPair = pair
        nextScreenAt = 0L
        screenStill = 0
        lock.notifyAll()
    }

    /** Stops playing; nothing more is written. No restore. */
    fun stop() = synchronized(lock) {
        look = null
        previewPair = null
        dirty = false
    }

    /** One write of a shared hardware value. */
    fun put(key: String, value: String?): Boolean {
        require(key in LightSettings.SHARED) { "not a lights key: $key" }
        return synchronized(lock) {
            if (key == LightSettings.KEY_COLOR) lastWrittenPair = null
            if (key == LightSettings.KEY_BRIGHTNESS) dim(value)
            if (key == LightSettings.KEY_ENABLED) letAynPaint()
            val ok = settings.put(key, value)
            if (ok && key == LightSettings.KEY_ENABLED) chip.sticks(value)
            // AYN's app doesn't hear of a value the setting already had, and the chip may show a moving look's frame.
            if (key == LightSettings.KEY_COLOR) StickPair.parse(value)?.let(::show)
            ok
        }
    }

    fun ledger(ledger: LightsLedger) = synchronized(lock) { this.ledger = ledger }

    /** Hand-back in the helper: stops playing, then puts back the ledger's colour. Returns whether each write worked. */
    fun handBack(): List<Boolean> = synchronized(lock) {
        stop()
        val l = ledger
        ledger = LightsLedger()
        if (l.colourRecorded) listOf(put(LightSettings.KEY_COLOR, l.colourBefore)) else emptyList()
    }

    /**
     * Does what is due at [now] and returns the milliseconds until the next step, or null to sleep until a request.
     * Call with [lock] held.
     */
    internal fun step(now: Long): Long? {
        val look = look ?: return null
        val temperature = look.effect == Effect.TEMPERATURE && !beat
        // The app can't know Temperature's colour, so it doesn't watch the key; each reading writes the frame again
        // when KEEP_MS has passed, which undoes a vendor rewrite within TEMP_MS.
        val reading = temperature && now >= nextTempAt
        if (reading) {
            readHeat(now - startMs)
            nextTempAt = now + TEMP_MS
        }
        val onScreen = look.effect == Effect.SCREEN && !beat
        val looked = onScreen && now >= nextScreenAt
        if (looked) lookAtScreen(look, now)
        val inputs = Inputs(battery, charging, heat ?: Heat.steady(COOL_C), glow)
        val elapsed = now - startMs
        val moving = Effects.animated(look, inputs, elapsed, beat)
        // Screen never settles in the setting: a picture that holds for a moment would have Android save its settings file each time.
        val animated = moving || onScreen
        // The frame after an animation ends is drawn too, so a fade settles on its exact last colour.
        val settling = wasAnimated && !animated
        val started = !animated || lookWrites >= START_WRITES && now >= aynPaintsUntil
        if (dirty || reading || settling || looked || moving && now >= nextFrameAt) {
            val pair = Effects.frame(look, inputs, elapsed, beat)
            val mayLeaveOut = onScreen && look.screenArea != ScreenArea.DYNAMIC
            if (!dirty && animated && started && (if (mayLeaveOut) show(pair, now, glow.steep(elapsed)) else show(pair))) {
                lastWrittenPair = null
                lastWriteAt = now
            } else {
                // A failed write stays due and is tried again after KEEP_MS.
                dirty = !draw(pair, now, force = dirty, exact = settling, onChip = started)
            }
        }
        wasAnimated = animated
        var wake = if (dirty) now + KEEP_MS else Long.MAX_VALUE
        if (moving) {
            val rate = if (onScreen && started && chip.isOpen && brightness != null) SCREEN_FPS else FPS
            // Frame k is due at frameBase + ceil(k * 1000 / rate): never more than rate in any second.
            val k = (now - frameBase) * rate / 1000 + 1
            nextFrameAt = frameBase + (k * 1000 + rate - 1) / rate
            wake = minOf(wake, nextFrameAt)
        }
        if (temperature) wake = minOf(wake, nextTempAt)
        if (onScreen) wake = minOf(wake, nextScreenAt)
        return if (wake == Long.MAX_VALUE) null else wake - now
    }

    private fun readHeat(atMs: Long) {
        val t = temperatureC() ?: return
        heat = heat?.next(t, atMs) ?: Heat.steady(t)
    }

    /**
     * Looks less often while the sticks stay the same, in Dynamic only when the picture stands still too: the next event would
     * come up late. After [SCREEN_FAILS] that couldn't be read it is only tried now and then.
     */
    private fun lookAtScreen(look: Look, now: Long) {
        val override = previewPair
        if (override != null) {
            screenFails = 0
            val next = fade(override, now)
            screenStill = if (next == glow) screenStill + 1 else 0
            glow = next
            nextScreenAt = now + SCREEN_MS
            return
        }
        val picture = runCatching { screen.read(bottomOnly) }.getOrNull()
        screenFails = if (picture == null) screenFails + 1 else 0
        val next = picture?.let { follow(it, look, now) } ?: glow
        val moves = picture != null && look.screenArea == ScreenArea.DYNAMIC && dynamic.moves
        screenStill = if (next == glow && !moves) screenStill + 1 else 0
        glow = next
        nextScreenAt = now + when {
            screenFails >= SCREEN_FAILS -> SCREEN_RETRY_MS
            screenStill >= SCREEN_STILL -> SCREEN_SLOW_MS
            else -> SCREEN_MS
        }
    }

    private fun follow(picture: ScreenPicture, look: Look, now: Long): Glow =
        if (look.screenArea == ScreenArea.DYNAMIC) {
            glow.next(dynamic.next(picture, now), now - startMs, dynamic.leftRises, dynamic.rightRises)
        } else {
            fade(ScreenColours.of(picture, look.screenArea == ScreenArea.CUSTOM, look.leftSpot, look.rightSpot), now)
        }

    private fun fade(to: StickPair, now: Long): Glow = (now - startMs).let { glow.next(to, it, shows = chip.shows(glow.at(it))) }

    /** On the chip alone. False when that isn't possible. */
    private fun show(pair: StickPair, movingAt: Long? = null, steep: Pair<Boolean, Boolean> = false to false): Boolean =
        brightness?.let { chip.show(pair, it, movingAt, steep) } ?: false

    /**
     * Through the setting, and with [onChip] on the chip in case the setting already had this colour. False when the
     * setting's write failed.
     */
    private fun draw(pair: StickPair, now: Long, force: Boolean, exact: Boolean, onChip: Boolean): Boolean {
        val prev = lastWrittenPair
        if (!force && prev != null && now - lastWriteAt < KEEP_MS) {
            if (exact) {
                if (pair == prev) return true
            } else if (maxDelta(pair, prev) < MIN_COLOR_DELTA) {
                return true
            }
        }
        encode(pair)
        chip.forget()
        val saved = settings.put(LightSettings.KEY_COLOR, String(frame))
        if (onChip) show(pair)
        if (!saved) {
            lastWrittenPair = null
            // Nothing for AYN's app to paint, so the next frame goes to the chip.
            aynPaintsUntil = now
            return false
        }
        lastWrittenPair = pair
        lastWriteAt = now
        writes++
        lookWrites++
        val second = now / 1000
        val slot = (second % 60).toInt()
        if (secondOf[slot] != second) {
            secondOf[slot] = second
            perSecond[slot] = 0
        }
        perSecond[slot]++
        return true
    }

    private fun maxDelta(a: StickPair, b: StickPair): Int {
        val left = maxOf(abs(a.left.r - b.left.r), abs(a.left.g - b.left.g), abs(a.left.b - b.left.b))
        val right = maxOf(abs(a.right.r - b.right.r), abs(a.right.g - b.right.g), abs(a.right.b - b.right.b))
        return maxOf(left, right)
    }

    /** `#ffRRGGBB,#ffRRGGBB` into [frame], without a formatter. */
    private fun encode(p: StickPair) {
        colour(p.left, 0)
        frame[9] = ','
        colour(p.right, 10)
    }

    private fun colour(c: Rgb, at: Int) {
        frame[at] = '#'
        frame[at + 1] = 'f'
        frame[at + 2] = 'f'
        hex(c.r, at + 3)
        hex(c.g, at + 5)
        hex(c.b, at + 7)
    }

    private fun hex(v: Int, at: Int) {
        frame[at] = HEX[(v shr 4) and 0xf]
        frame[at + 1] = HEX[v and 0xf]
    }

    private fun ensureThread() {
        if (started) return
        started = true
        spawn(THREAD, ::loop)
    }

    private fun loop() = synchronized(lock) {
        while (true) {
            val wait = runCatching { step(now()) }.getOrNull()
            try {
                if (wait == null) lock.wait() else if (wait > 0) lock.wait(wait)
            } catch (_: InterruptedException) {
                return@synchronized
            }
        }
    }

    companion object {
        const val THREAD = "lights"
        const val FPS = 10
        const val SCREEN_FPS = 30
        const val KEEP_MS = 5_000L
        const val TEMP_MS = 5_000L
        const val MIN_COLOR_DELTA = 4

        /** How often Screen looks at the screen, and how often once [SCREEN_STILL] looks in a row were the same. */
        const val SCREEN_MS = 125L
        const val SCREEN_SLOW_MS = 500L
        const val SCREEN_STILL = 8
        private const val SCREEN_FAILS = 5
        private const val SCREEN_RETRY_MS = 30_000L
        private val DARK = StickPair.both(Rgb(0, 0, 0)).let { Glow(it, it, 0) }
        const val AYN_PAINTS_MS = 1_000L

        /**
         * The second one is another colour than the first, so AYN's app has run after it. Only a look too faint to move by
         * [MIN_COLOR_DELTA] repeats its colour, [KEEP_MS] later, and AYN's app has run for the screen by then.
         */
        const val START_WRITES = 2

        /** Before the first temperature reading, Temperature shows its coolest colour. */
        private const val COOL_C = 35.0
        private const val VALUE_LENGTH = 19
        private val HEX = "0123456789ABCDEF".toCharArray()
    }
}
