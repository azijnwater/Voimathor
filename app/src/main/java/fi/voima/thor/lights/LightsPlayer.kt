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

/** What the player did, for diagnostics: its frame rate now (0 while still), the last write's time and recent writes. */
data class PlayerStats(val fps: Int, val lastWriteAt: Long?, val writesLastMinute: Int)

/** Writes `Settings.System` values. A null value deletes the key. */
fun interface SettingsWriter {
    fun put(key: String, value: String?): Boolean
}

/**
 * Plays a look on the sticks, in the root helper. [play] replaces what plays; a static frame is written once, an
 * animated one up
 * to [FPS] times a second, skipping frames whose max per-channel RGB delta from the last write is below
 * [MIN_COLOR_DELTA] unless [KEEP_MS] has passed since the last write. The thread starts at the first [play] and sleeps
 * without a timeout whenever nothing animates, so an idle player never wakes.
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
    private var ledger = LightsLedger()

    /** A request changed what shows: the next step writes even when the frame equals the last write. */
    private var dirty = false
    private var frameBase = 0L
    private var nextFrameAt = 0L
    private var nextTempAt = 0L
    private var wasAnimated = false

    private val frame = CharArray(VALUE_LENGTH)
    private var lastWrittenPair: StickPair? = null
    private var lastWriteAt = 0L

    /** Colour writes since the helper started, for diagnostics. */
    var writes = 0L
        get() = synchronized(lock) { field }
        private set

    /** Writes per second over the last minute: [perSecond] slot `s % 60` counts second [secondOf]. */
    private val perSecond = IntArray(60)
    private val secondOf = LongArray(60) { -1 }

    fun stats(): PlayerStats = synchronized(lock) {
        val second = now() / 1000
        PlayerStats(
            fps = if (look != null && wasAnimated) FPS else 0,
            lastWriteAt = lastWriteAt.takeIf { writes > 0 },
            writesLastMinute = (0 until 60).sumOf { if (second - secondOf[it] < 60) perSecond[it] else 0 },
        )
    }

    fun play(look: Look, startMs: Long, beat: Boolean) = synchronized(lock) {
        this.look = look
        this.startMs = startMs
        this.beat = beat
        heat = null
        nextTempAt = 0L
        frameBase = now()
        nextFrameAt = frameBase
        wasAnimated = false
        dirty = true
        ensureThread()
        lock.notifyAll()
    }

    fun inputs(batteryPercent: Int, charging: Boolean) = synchronized(lock) {
        if (battery == batteryPercent && this.charging == charging) return
        battery = batteryPercent
        this.charging = charging
        val l = look
        if (l != null && (beat || l.effect == Effect.BATTERY)) {
            dirty = true
            lock.notifyAll()
        }
    }

    /** Stops playing; nothing more is written. No restore. */
    fun stop() = synchronized(lock) {
        look = null
        dirty = false
    }

    /** One write of a shared hardware value. */
    fun put(key: String, value: String?): Boolean {
        require(key in LightSettings.SHARED) { "not a lights key: $key" }
        return synchronized(lock) {
            if (key == LightSettings.KEY_COLOR) lastWrittenPair = null
            settings.put(key, value)
        }
    }

    fun ledger(ledger: LightsLedger) = synchronized(lock) { this.ledger = ledger }

    /** Hand-back in the helper: stops playing, then puts back the ledger's colour. Returns whether each write worked. */
    fun handBack(): List<Boolean> = synchronized(lock) {
        stop()
        lastWrittenPair = null
        val l = ledger
        ledger = LightsLedger()
        if (l.colourRecorded) listOf(settings.put(LightSettings.KEY_COLOR, l.colourBefore)) else emptyList()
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
        val inputs = Inputs(battery, charging, heat ?: Heat.steady(COOL_C))
        val elapsed = now - startMs
        val animated = Effects.animated(look, inputs, elapsed, beat)
        // The frame after an animation ends is drawn too, so a fade settles on its exact last colour.
        val settling = wasAnimated && !animated
        if (dirty || reading || settling || animated && now >= nextFrameAt) {
            // A failed write stays due and is tried again after KEEP_MS.
            dirty = !draw(Effects.frame(look, inputs, elapsed, beat), now, force = dirty, exact = settling)
        }
        wasAnimated = animated
        var wake = if (dirty) now + KEEP_MS else Long.MAX_VALUE
        if (animated) {
            // Frame k is due at frameBase + ceil(k * 1000 / FPS): never more than FPS in any second.
            val k = (now - frameBase) * FPS / 1000 + 1
            nextFrameAt = frameBase + (k * 1000 + FPS - 1) / FPS
            wake = minOf(wake, nextFrameAt)
        }
        if (temperature) wake = minOf(wake, nextTempAt)
        return if (wake == Long.MAX_VALUE) null else wake - now
    }

    private fun readHeat(atMs: Long) {
        val t = temperatureC() ?: return
        heat = heat?.next(t, atMs) ?: Heat.steady(t)
    }

    /** False when the write failed. */
    private fun draw(pair: StickPair, now: Long, force: Boolean, exact: Boolean = false): Boolean {
        val prev = lastWrittenPair
        if (!force && prev != null && now - lastWriteAt < KEEP_MS) {
            if (exact) {
                if (pair == prev) return true
            } else if (maxDelta(pair, prev) < MIN_COLOR_DELTA) {
                return true
            }
        }
        encode(pair)
        if (!settings.put(LightSettings.KEY_COLOR, String(frame))) {
            lastWrittenPair = null
            return false
        }
        lastWrittenPair = pair
        lastWriteAt = now
        writes++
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
        const val KEEP_MS = 5_000L
        const val TEMP_MS = 5_000L
        const val MIN_COLOR_DELTA = 4

        /** Before the first temperature reading, Temperature shows its coolest colour. */
        private const val COOL_C = 35.0
        private const val VALUE_LENGTH = 19
        private val HEX = "0123456789ABCDEF".toCharArray()
    }
}
