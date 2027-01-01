package fi.voima.thor.core.helper

import fi.voima.thor.lights.ChargingRule
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.LightsLedger
import fi.voima.thor.lights.PlayerStats
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.ScreenArea
import fi.voima.thor.lights.ScreenSpot
import fi.voima.thor.lights.Speed
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.power.device.BufferFates
import fi.voima.thor.power.device.Bursts
import fi.voima.thor.power.device.FrameProbe
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.GpuPeriodicity
import fi.voima.thor.power.device.OverlayLayer
import fi.voima.thor.power.device.Periodicity
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.core.ButtonPress

/**
 * The helper's line format. A line is tab-separated fields. Inside a field, `\` `tab` `newline` and `CR` are written
 * as `\\` `\t` `\n` `\r`; a field that is exactly `\N` is null.
 *
 * Requests (app to helper) are answered in order by one line starting `ok` or `err`. The helper also sends unsolicited
 * lines at any time between replies ([HelperPush]): `held <id>`, `began <id>` and `pressed <code>...`.
 */
object Wire {
    const val OK = "ok"
    const val ERR = "err"
    const val HELD = "held"
    const val BEGAN = "began"
    const val PRESSED = "pressed"
    private const val NULL = "\\N"

    fun line(fields: List<String?>): String {
        val b = StringBuilder()
        fields.forEachIndexed { i, f ->
            if (i > 0) b.append('\t')
            b.appendEscaped(f)
        }
        return b.toString()
    }

    fun line(vararg fields: String?): String = line(fields.asList())

    fun fields(line: String): List<String?> {
        val out = ArrayList<String?>(16)
        var start = 0
        val len = line.length
        while (true) {
            val tab = line.indexOf('\t', start)
            if (tab < 0) {
                out.add(unescape(line, start, len))
                break
            }
            out.add(unescape(line, start, tab))
            start = tab + 1
        }
        return out
    }

    private fun StringBuilder.appendEscaped(s: String?) {
        if (s == null) {
            append(NULL)
            return
        }
        var start = 0
        val len = s.length
        for (i in 0 until len) {
            val esc = when (s[i]) {
                '\\' -> "\\\\"
                '\t' -> "\\t"
                '\n' -> "\\n"
                '\r' -> "\\r"
                else -> continue
            }
            if (i > start) append(s, start, i)
            append(esc)
            start = i + 1
        }
        if (start < len) append(s, start, len)
    }

    private fun unescape(line: String, start: Int, end: Int): String? {
        val len = end - start
        if (len == 2 && line[start] == '\\' && line[start + 1] == 'N') return null
        var bs = -1
        for (i in start until end) {
            if (line[i] == '\\') {
                bs = i
                break
            }
        }
        if (bs < 0) return line.substring(start, end)
        val b = StringBuilder(len)
        if (bs > start) b.append(line, start, bs)
        var i = bs
        while (i < end) {
            val c = line[i++]
            if (c != '\\' || i == end) { b.append(c); continue }
            when (val e = line[i++]) {
                't' -> b.append('\t')
                'n' -> b.append('\n')
                'r' -> b.append('\r')
                else -> b.append(e)
            }
        }
        return b.toString()
    }

    fun ok(vararg fields: String?) = ok(fields.asList())

    fun ok(fields: List<String?>): String {
        val b = StringBuilder(maxOf(64, fields.size * 12)).append(OK)
        for (f in fields) {
            b.append('\t')
            b.appendEscaped(f)
        }
        return b.toString()
    }

    inline fun <T> okMapped(items: List<T>, transform: (T) -> String?): String {
        val b = StringBuilder(maxOf(256, items.size * 16)).append(OK)
        for (item in items) {
            b.append('\t')
            appendEscapedField(b, transform(item))
        }
        return b.toString()
    }

    @PublishedApi
    internal fun appendEscapedField(b: StringBuilder, s: String?) {
        b.appendEscaped(s)
    }

    fun err(message: String) = line(ERR, message)
}

/**
 * A request that doesn't wait for the ones before it, such as a look at the frames of a game that takes up to a second. Its
 * reply has the same number, because it can come before theirs.
 */
internal object Quick {
    private const val TAG = "quick"

    fun wrap(id: Long, line: String) = "$TAG $id $line"

    /** The number and the line in it, or null for a line that waits its turn. */
    fun unwrap(line: String): Pair<Long, String>? {
        if (!line.startsWith("$TAG ")) return null
        val end = line.indexOf(' ', TAG.length + 1)
        val id = if (end < 0) null else line.substring(TAG.length + 1, end).toLongOrNull()
        return id?.let { it to line.substring(end + 1) }
    }
}

class ProtocolException(message: String) : Exception(message)

/**
 * Who holds the helper. The helper hands back each owner that has sent it a request. Input is the controller shortcuts:
 * they hold the helper for its button reader alone, so they work without power.
 */
enum class HelperOwner(val wire: String) { POWER("power"), LIGHTS("lights"), INPUT("input"), GYRO("gyro") }

/** What the app asks the helper. Each has one reply line. */
sealed interface Request {
    /** The owner whose state this request changes; null for requests any owner may send. */
    val owner: HelperOwner?
        get() = when (this) {
            Ping, is Read, is Shell, is Release, LightsStats, GameIdentity -> null
            is LightsLook, is LightsInputs, LightsStop, is LightsPut, is LightsLedger, is LightsPreview -> HelperOwner.LIGHTS
            is Holds, is Heard, is Live, is Key, is Press, is Pass, is HomeLock, FocusedDisplay -> HelperOwner.INPUT
            is Gyro, is GyroTurn -> HelperOwner.GYRO
            else -> HelperOwner.POWER
        }

    data object Ping : Request

    /** [who] lets go while another owner keeps the helper: run its hand-back now. */
    data class Release(val who: HelperOwner) : Request

    /** Play [look] from [startMs] (`elapsedRealtime`), with the charging beat when [beat]. Replaces what plays. */
    data class LightsLook(val look: Look, val startMs: Long, val beat: Boolean) : Request

    data class LightsInputs(val batteryPercent: Int, val charging: Boolean, val brightness: String?, val sticks: String?, val bottomOnly: Boolean = false) : Request

    /** Stop playing and write nothing more. No restore. */
    data object LightsStop : Request

    /** One write of a shared light key; a null value deletes it. */
    data class LightsPut(val key: String, val value: String?) : Request

    /** Reply: the player's [fi.voima.thor.lights.PlayerStats] as four fields. */
    data object LightsStats : Request

    /** The lights ledger the helper's own hand-back restores. */
    data class LightsLedger(val ledger: fi.voima.thor.lights.LightsLedger) : Request

    /** Live preview colours for the Screen Custom spot picker; null returns to reading the real screen. */
    data class LightsPreview(val pair: fi.voima.thor.lights.StickPair?) : Request

    /** Reply: each file's trimmed text, empty when unreadable. */
    data class Read(val paths: List<String>) : Request

    /** Reply: one [StepOutcome] per step, in order. */
    data class Apply(val steps: List<Step>) : Request

    /** Reply: the command's first stdout line, or null when it printed nothing. */
    data class Shell(val command: String) : Request

    /** Reply: which Windows game runs, from [fi.voima.thor.power.device.GameIdentity], or null. */
    data object GameIdentity : Request

    /** A duty to keep the fan at, or null for "vendor": stop driving it. */
    data class Fan(val duty: Int?) : Request

    /** The ledger entries the helper's own hand-back restores. */
    data class Ledger(val state: HandBackState) : Request

    /** The controller shortcuts' combos to time; each one that fires comes back as a [HelperPush.Held]. */
    data class Holds(val combos: List<HoldCombo>) : Request

    /** Press and let go of an Android key, as the button would, on the display in use. */
    data class Key(val keyCode: Int) : Request

    /** Reply: the id of the display in use, where [Key] would go. */
    data object FocusedDisplay : Request

    /**
     * The buttons the app hears of before the system does. They come as [Press], and not from the gamepad's own node. [swapped]: the
     * app in front has the other controller layout, which the [Holds] are in.
     */
    data class Heard(val codes: Set<Int>, val swapped: Boolean = false) : Request

    /** A button of [Heard] went down or up, to time with the ones the helper reads. [atMs] is when, in `System.nanoTime` milliseconds. */
    data class Press(val code: Int, val down: Boolean, val atMs: Long? = null) : Request

    /** Give the game a press or release after all that the app kept from it, on the gamepad's own node. */
    data class Pass(val code: Int, val down: Boolean) : Request

    /** Add the gyroscope to the right stick from now on, only while the button [hold] is down when there is one, or stop. */
    data class Gyro(val on: Boolean, val hold: Int?) : Request

    /** How far the gyroscope moves the right stick now, in thousandths. */
    data class GyroTurn(val x: Int, val y: Int) : Request

    /** Reply: 1 when a [Pass] of this button would arrive, else 0. */
    data class CanPass(val code: Int) : Request

    /**
     * Switch AYN's own Home lock off while shortcuts use Home, or back on. AYN's app says "press again" on every press while its
     * lock is on, also for one it doesn't get to act on. The helper's hand-back switches it on again too. Null leaves the
     * setting as it is from now on, for a player who switched it off.
     */
    data class HomeLock(val on: Boolean?) : Request

    /** Report the held buttons as [HelperPush.Pressed] on every change, while a binding is recorded. */
    data class Live(val on: Boolean) : Request

    /**
     * Reply: the game layer's [FrameRead] since the last read, or nothing when the layer isn't there. With [probe] it
     * also looks for frame generation; with [overlay] it also returns that layer's window.
     */
    data class Frames(
        val pkg: String,
        val targetFps: Int,
        val refreshHz: Int,
        val probe: Boolean = false,
        val overlay: String? = null,
        val gpuSweep: Boolean = false,
    ) : Request

    /** Release a leftover SurfaceFlinger refresh-rate override from an earlier build. */
    data object ReleaseScreenHz : Request

    /** Turn TimeStats off and clear it. */
    data object FramesStop : Request

    fun encode(): String = Wire.line(
        when (this) {
            Ping -> listOf("ping")
            is Release -> listOf("release", who.wire)
            is LightsLook -> listOf("lights-look") + LightsCodec.look(look) + listOf("$startMs", flag(beat))
            is LightsInputs -> listOf("lights-inputs", "$batteryPercent", flag(charging), brightness, sticks, flag(bottomOnly))
            LightsStop -> listOf("lights-stop")
            is LightsPut -> listOf("lights-put", key, value)
            is LightsLedger -> listOf("lights-ledger") + LightsCodec.ledger(ledger)
            is LightsPreview -> if (pair == null) listOf("lights-preview") else listOf("lights-preview", pair.left.hex, pair.right.hex)
            LightsStats -> listOf("lights-stats")
            is Read -> listOf("read") + paths
            is Apply -> listOf("apply") + steps.flatMap { StepCodec.fields(it) }
            is Shell -> listOf("sh", command)
            GameIdentity -> listOf("identity")
            is Fan -> listOf("fan", duty?.toString() ?: VENDOR)
            is Ledger -> listOf("ledger") + LedgerCodec.fields(state)
            is Key -> listOf("key", keyCode.toString())
            FocusedDisplay -> listOf("focused-display")
            is Heard -> listOf("heard", if (swapped) "1" else "0") + codes.sorted().map { it.toString() }
            is Press -> listOfNotNull("press", code.toString(), flag(down), atMs?.toString())
            is Pass -> listOf("pass", code.toString(), flag(down))
            is Gyro -> listOf("gyro", flag(on), hold?.toString())
            is GyroTurn -> listOf("gyro-turn", "$x", "$y")
            is CanPass -> listOf("can-pass", code.toString())
            is Holds -> listOf("holds") + combos.map { c ->
                "${c.id}:${c.press.name}:${c.ms}:${c.codes.sorted().joinToString(",")}${if (c.eager) ":1" else ""}"
            }
            is Live -> listOf("live", flag(on))
            is HomeLock -> listOf("home-lock", on?.let(::flag))
            is Frames -> listOf("frames", pkg, "$targetFps", "$refreshHz", flag(probe), overlay, flag(gpuSweep))
            ReleaseScreenHz -> listOf("screen-hz", null)
            FramesStop -> listOf("frames-stop")
        },
    )

    companion object {
        const val VENDOR = "vendor"

        internal fun flag(on: Boolean) = if (on) "1" else "0"

        /** `id:press:ms:code,code[:1]`. */
        private fun combo(field: String?): HoldCombo {
            val parts = field?.split(':')?.takeIf { it.size == 4 || it.size == 5 } ?: throw ProtocolException("bad combo $field")
            val codes = parts[3].split(',').map { it.toIntOrNull() ?: throw ProtocolException("bad combo $field") }.toSet()
            val id = parts[0].toIntOrNull()
            val press = ButtonPress.entries.firstOrNull { it.name == parts[1] }
            val ms = parts[2].toLongOrNull()
            val eager = parts.getOrNull(4) == "1"
            if (id == null || press == null || ms == null || codes.isEmpty()) throw ProtocolException("bad combo $field")
            return HoldCombo(id, codes, ms, press, eager)
        }

        fun decode(line: String): Request {
            val f = Wire.fields(line)
            val args = f.drop(1)
            fun arg(i: Int) = args.getOrNull(i) ?: throw ProtocolException("missing argument ${i + 1}")
            fun int(i: Int) = arg(i).toIntOrNull() ?: throw ProtocolException("not a number: ${arg(i)}")
            fun long(i: Int) = arg(i).toLongOrNull() ?: throw ProtocolException("not a number: ${arg(i)}")
            fun flag(i: Int) = when (arg(i)) {
                "1" -> true
                "0" -> false
                else -> throw ProtocolException("not a flag: ${arg(i)}")
            }
            return when (f.firstOrNull()) {
                "ping" -> Ping
                "release" -> Release(HelperOwner.entries.firstOrNull { it.wire == arg(0) } ?: throw ProtocolException("unknown owner ${arg(0)}"))
                "lights-look" -> LightsLook(LightsCodec.look(args), long(LightsCodec.LOOK_FIELDS), flag(LightsCodec.LOOK_FIELDS + 1))
                "lights-inputs" -> {
                    if (args.size != 5) throw ProtocolException("bad lights inputs")
                    LightsInputs(int(0), flag(1), args[2], args[3], flag(4))
                }
                "lights-stop" -> LightsStop
                "lights-put" -> LightsPut(arg(0), args.getOrElse(1) { throw ProtocolException("missing argument 2") })
                "lights-ledger" -> LightsLedger(LightsCodec.ledger(args))
                "lights-preview" -> LightsPreview(
                    if (args.isEmpty()) null else fi.voima.thor.lights.StickPair(
                        Rgb.parse(args.getOrNull(0)) ?: throw ProtocolException("bad preview left"),
                        Rgb.parse(args.getOrNull(1)) ?: throw ProtocolException("bad preview right"),
                    ),
                )
                "lights-stats" -> LightsStats
                "read" -> Read(args.map { it ?: throw ProtocolException("null path") })
                "apply" -> Apply(StepCodec.parse(args))
                "sh" -> Shell(arg(0))
                "fan" -> Fan(if (arg(0) == VENDOR) null else int(0))
                "ledger" -> Ledger(LedgerCodec.parse(args))
                "heard" -> Heard(args.indices.drop(1).map { int(it) }.toSet(), swapped = int(0) == 1)
                "holds" -> Holds(args.map { combo(it) })
                "key" -> Key(int(0))
                "focused-display" -> FocusedDisplay
                "press" -> Press(int(0), flag(1), args.getOrNull(2)?.let { long(2) })
                "pass" -> Pass(int(0), flag(1))
                "gyro" -> Gyro(flag(0), args.getOrNull(1)?.let { int(1) })
                "gyro-turn" -> GyroTurn(int(0), int(1))
                "can-pass" -> CanPass(int(0))
                "live" -> Live(flag(0))
                "home-lock" -> HomeLock(if (args.getOrNull(0) == null) null else flag(0))
                "frames" -> Frames(arg(0), int(1), int(2), args.getOrNull(3) == "1", args.getOrNull(4), args.getOrNull(5) == "1")
                "screen-hz" -> ReleaseScreenHz
                "frames-stop" -> FramesStop
                "identity" -> GameIdentity
                else -> throw ProtocolException("unknown request ${f.firstOrNull()}")
            }
        }
    }
}

/** Unsolicited lines from the helper. */
sealed interface HelperPush {
    /** The combo [id] of the last [Request.Holds] was clicked, held for its time or pressed twice. */
    data class Held(val id: Int) : HelperPush

    /** The AYN button is held with others that make up combo [id], so it means the shortcut and nothing else. */
    data class Began(val id: Int) : HelperPush

    /** The buttons held now, sorted; empty when all are up. Sent while [Request.Live] is on. */
    data class Pressed(val codes: List<Int>) : HelperPush

    fun encode(): String = when (this) {
        is Held -> Wire.line(listOf(Wire.HELD, id.toString()))
        is Began -> Wire.line(listOf(Wire.BEGAN, id.toString()))
        is Pressed -> Wire.line(listOf(Wire.PRESSED) + codes.map { it.toString() })
    }

    companion object {
        /** The push on [line], or null when the line is a reply. Fast-path rejects replies without parsing. */
        fun decode(line: String): HelperPush? {
            if (line.startsWith(Wire.HELD) && line.length > Wire.HELD.length && line[Wire.HELD.length] == '\t') {
                return Wire.fields(line).getOrNull(1)?.toIntOrNull()?.let { Held(it) }
            }
            if (line.startsWith(Wire.BEGAN + "\t")) return Wire.fields(line).getOrNull(1)?.toIntOrNull()?.let { Began(it) }
            if (line == Wire.PRESSED) return Pressed(emptyList())
            if (line.startsWith(Wire.PRESSED) && line.length > Wire.PRESSED.length && line[Wire.PRESSED.length] == '\t') {
                return Pressed(Wire.fields(line).drop(1).mapNotNull { it?.toIntOrNull() })
            }
            return null
        }
    }
}

/** What one step did: [ok] is false for a failed write or command, or a check that read something else ([actual]). */
data class StepOutcome(val ok: Boolean, val actual: String? = null) {
    fun field(): String = (if (ok) "+" else "-") + actual.orEmpty()

    companion object {
        fun parse(field: String?): StepOutcome {
            val f = field ?: throw ProtocolException("null outcome")
            if (f.isEmpty() || f[0] !in "+-") throw ProtocolException("bad outcome $f")
            return StepOutcome(f[0] == '+', f.substring(1).ifEmpty { null })
        }
    }
}

/** Steps as flat fields: a kind letter then a fixed number of fields for that kind. */
internal object StepCodec {
    fun fields(step: Step): List<String?> = when (step) {
        is Step.Write -> listOf("W", step.path, step.value, step.modeBefore, step.modeAfter)
        is Step.Shell -> listOf("S", step.command)
        is Step.ExpectFile -> listOf("F", step.path, step.value)
        is Step.ExpectOutput -> listOf("O", step.command, step.value)
    }

    fun parse(fields: List<String?>): List<Step> {
        val steps = mutableListOf<Step>()
        var i = 0
        fun take(n: Int): List<String?> {
            if (i + n > fields.size) throw ProtocolException("truncated step")
            return fields.subList(i, i + n).also { i += n }
        }
        fun need(s: String?) = s ?: throw ProtocolException("null field in step")
        while (i < fields.size) {
            steps += when (val kind = fields[i++]) {
                "W" -> take(4).let { Step.Write(need(it[0]), need(it[1]), it[2], it[3]) }
                "S" -> Step.Shell(need(take(1)[0]))
                "F" -> take(2).let { Step.ExpectFile(need(it[0]), need(it[1])) }
                "O" -> take(2).let { Step.ExpectOutput(need(it[0]), need(it[1])) }
                else -> throw ProtocolException("unknown step kind $kind")
            }
        }
        return steps
    }
}

/** [HandBackState] as `key=value` fields. */
internal object LedgerCodec {
    fun fields(s: HandBackState): List<String> = buildList {
        if (s.fanDriven) add("fan")
        if (s.gpuLeft) add("gpu-left")
        s.fanBefore?.let { add("fan-before=$it") }
        s.perfModeBefore?.let { add("perf=$it") }
        s.layoutBefore?.let { add("layout=${it.modeValue}") }
        s.framePackages.sorted().forEach { add("frame=$it") }
        s.governors.toSortedMap().forEach { (id, g) -> add("gov=$id:$g") }
    }

    fun parse(fields: List<String?>): HandBackState {
        val flags = mutableSetOf<String>()
        val frames = mutableSetOf<String>()
        val governors = mutableMapOf<Int, String>()
        var perf: Int? = null
        var fanBefore: Int? = null
        var layout: ControllerStyle? = null
        for (f in fields) {
            val field = f ?: throw ProtocolException("null ledger field")
            val key = field.substringBefore('=')
            val value = field.substringAfter('=', "")
            when {
                '=' !in field -> flags += field
                key == "frame" -> frames += value
                key == "fan-before" -> fanBefore = value.toIntOrNull() ?: throw ProtocolException("bad fan $value")
                key == "perf" -> perf = value.toIntOrNull() ?: throw ProtocolException("bad perf $value")
                key == "layout" -> layout = ControllerStyle.entries.firstOrNull { it.modeValue.toString() == value } ?: throw ProtocolException("bad layout $value")
                key == "gov" -> governors[value.substringBefore(':').toIntOrNull() ?: throw ProtocolException("bad gov $value")] =
                    value.substringAfter(':')
            }
        }
        return HandBackState(
            governors = governors,
            framePackages = frames,
            fanDriven = "fan" in flags,
            fanBefore = fanBefore,
            perfModeBefore = perf,
            layoutBefore = layout,
            gpuLeft = "gpu-left" in flags,
        )
    }
}

/** A [Look] as nine fields, and the lights ledger as two. */
internal object LightsCodec {
    const val LOOK_FIELDS = 9

    fun look(l: Look): List<String> = listOf(
        l.effect.name,
        Request.flag(l.same),
        l.left.hex,
        l.right.hex,
        l.speed.name,
        l.whileCharging.name,
        l.screenArea.name,
        l.leftSpot.encoded,
        l.rightSpot.encoded,
    )

    fun look(f: List<String?>): Look {
        if (f.size < LOOK_FIELDS) throw ProtocolException("truncated look")
        fun colour(i: Int) = Rgb.parse(f[i]) ?: throw ProtocolException("bad colour ${f[i]}")
        fun spot(i: Int) = ScreenSpot.parse(f[i]) ?: throw ProtocolException("bad spot ${f[i]}")
        return Look(
            effect = enum<Effect>(f[0]),
            same = flag(f[1]),
            left = colour(2),
            right = colour(3),
            speed = enum<Speed>(f[4]),
            whileCharging = enum<ChargingRule>(f[5]),
            screenArea = enum<ScreenArea>(f[6]),
            leftSpot = spot(7),
            rightSpot = spot(8),
        )
    }

    fun ledger(l: LightsLedger): List<String?> = listOf(
        Request.flag(l.colourRecorded),
        l.colourBefore,
    )

    fun ledger(f: List<String?>): LightsLedger {
        if (f.size != 2) throw ProtocolException("bad lights ledger")
        return LightsLedger(colourRecorded = flag(f[0]), colourBefore = f[1])
    }

    fun stats(s: PlayerStats): List<String?> = listOf("${s.fps}", s.lastWriteAt?.toString(), "${s.writesLastMinute}", Request.flag(s.chip))

    fun stats(f: List<String?>): PlayerStats {
        if (f.size != 4) throw ProtocolException("bad lights stats")
        fun int(s: String?) = s?.toIntOrNull() ?: throw ProtocolException("not a number: $s")
        return PlayerStats(int(f[0]), f[1]?.let { it.toLongOrNull() ?: throw ProtocolException("not a number: $it") }, int(f[2]), flag(f[3]))
    }

    private fun flag(s: String?) = when (s) {
        "1" -> true
        "0" -> false
        else -> throw ProtocolException("not a flag: $s")
    }

    private inline fun <reified E : Enum<E>> enum(s: String?): E =
        enumValues<E>().firstOrNull { it.name == s } ?: throw ProtocolException("bad value $s")
}

internal object FrameCodec {
    private const val WINDOW = 4
    private const val LEGACY_FIELDS = WINDOW + 9
    private const val UNSHOWN_FIELDS = WINDOW + 15
    private const val FIELDS = UNSHOWN_FIELDS + 2

    /**
     * The window, then the probe (a flag and twelve fields) and the overlay's frames and fps, then the rates to show of
     * the window and the overlay; nothing for no read.
     */
    fun fields(r: FrameRead?): List<String?> {
        if (r == null) return emptyList()
        val w = r.window
        val p = r.probe
        return listOf("${w.frames}", "${w.fps}", "${w.late}", "${w.repeats}") +
            listOf(
                if (p != null) "1" else "0",
                p?.fates?.presented?.toString(), p?.fates?.dropped?.toString(),
                p?.bursts?.frames?.toString(), p?.bursts?.bursts?.toString(),
                p?.overlay?.name, p?.overlay?.fps?.toString(),
            ) +
            listOf(r.overlay?.frames?.toString(), r.overlay?.fps?.toString()) +
            listOf(
                p?.periodicity?.multiplier?.toString(), p?.periodicity?.lagCorr?.toString(), p?.periodicity?.splitMs?.toString(),
                p?.gpuPeriodicity?.multiplier?.toString(), p?.gpuPeriodicity?.lagCorr?.toString(), p?.gpuPeriodicity?.ratio?.toString(),
            ) +
            listOf("${w.shownFps}", r.overlay?.shownFps?.toString())
    }

    /** Also reads the 3, 13 and 19 fields of a helper started by an older build. */
    fun parse(fields: List<String?>): FrameRead? {
        if (fields.isEmpty()) return null
        if (fields.size !in setOf(3, LEGACY_FIELDS, UNSHOWN_FIELDS, FIELDS)) throw ProtocolException("bad frames reply")
        fun long(i: Int) = fields[i]?.toLongOrNull() ?: throw ProtocolException("bad frames")
        fun shown(i: Int, fps: Double) = fields.getOrNull(i)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fps
        val fps = fields[1]?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: throw ProtocolException("bad fps")
        val window = FrameWindow(
            long(0),
            fps,
            long(2),
            if (fields.size > 3) long(3) else 0,
            shown(UNSHOWN_FIELDS, fps),
        )
        if (fields.size == 3) return FrameRead(window)
        fun int(i: Int) = fields[i]?.toIntOrNull()
        fun dbl(i: Int) = fields[i]?.toDoubleOrNull()?.takeIf { it.isFinite() }
        val probe = if (fields[4] == "1") {
            val periodicity = if (fields.size >= UNSHOWN_FIELDS) {
                int(13)?.let { m -> dbl(14)?.let { c -> dbl(15)?.let { s -> Periodicity(m, c, s) } } }
            } else {
                null
            }
            val gpuPeriodicity = if (fields.size >= UNSHOWN_FIELDS) {
                int(16)?.let { m -> dbl(17)?.let { c -> dbl(18)?.let { r -> GpuPeriodicity(m, c, r) } } }
            } else {
                null
            }
            FrameProbe(
                fates = int(5)?.let { p -> int(6)?.let { d -> BufferFates(p, d) } },
                bursts = int(7)?.let { f -> int(8)?.let { b -> Bursts(f, b) } },
                overlay = fields[9]?.let { n -> dbl(10)?.let { OverlayLayer(n, it) } },
                periodicity = periodicity,
                gpuPeriodicity = gpuPeriodicity,
            )
        } else {
            null
        }
        val overlay = fields[11]?.toLongOrNull()?.let { f -> dbl(12)?.let { FrameWindow(f, it, 0, shownFps = shown(UNSHOWN_FIELDS + 1, it)) } }
        return FrameRead(window, probe, overlay)
    }
}
