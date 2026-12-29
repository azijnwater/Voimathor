package fi.voima.thor.lights

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.io.OutputStream

/**
 * The three settings, AYN's app and the light chip as on a Thor: a setting that changes makes AYN's app write all three
 * to the chip, one that stays the same does nothing. A chip without power takes a colour, reports success and shows nothing.
 */
internal class FakeSticks {
    val settings = mutableMapOf(
        LightSettings.KEY_ENABLED to "1,1",
        LightSettings.KEY_COLOR to "#ff00E6FF,#ff3F6BFF",
        LightSettings.KEY_BRIGHTNESS to "1.0",
    )

    /** Every settings write in order, `key=value`. */
    val log = mutableListOf<String>()
    val colourWrites: Int get() = log.count { it.startsWith(LightSettings.KEY_COLOR) }

    /** What the chip holds, left and right. */
    var left = ""
    var right = ""
    var leftLit = true
        private set
    var rightLit = true
        private set
    val lit: Boolean get() = leftLit && rightLit

    var chipWrites = 0

    /** Writes to a chip without power. */
    var lost = 0
    var opened = 0
    val missing = mutableSetOf<String>()

    /** Writes to the chip that still work; the one after fails. */
    var worksFor = Int.MAX_VALUE

    var settingsWork = true

    val writer = SettingsWriter { key, value ->
        if (!settingsWork) return@SettingsWriter false
        log += "$key=$value"
        val changed = settings[key] != value
        if (value == null) settings.remove(key) else settings[key] = value
        if (changed) if (slowPaints == null) aynPaints() else slowPaints!! += readKeys()
        true
    }

    fun chip() = StickChip { path ->
        if (path in missing) throw IOException("no $path")
        opened++
        object : OutputStream() {
            override fun write(b: Int) = error("one byte is no command")
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (worksFor-- <= 0) throw IOException("I/O error")
                chipWrites++
                if (!(if (path == StickChip.LEFT) leftLit else rightLit)) {
                    lost++
                    return
                }
                String(b, off, len).let { if (path == StickChip.LEFT) left = it else right = it }
            }
        }
    }

    /** AYN's app as it is: it reads the keys, switches the power and only then paints. Null paints at once. */
    var slowPaints: MutableList<() -> Unit>? = null

    fun aynPaints() = readKeys()()

    private fun readKeys(): () -> Unit {
        val on = (settings[LightSettings.KEY_ENABLED] ?: "0,0").split(",")
        val colours = (settings[LightSettings.KEY_COLOR] ?: "#2BE0D8,#2BE0D8").split(",")
        val brightness = settings[LightSettings.KEY_BRIGHTNESS]?.toFloatOrNull() ?: 0.5f
        return {
            leftLit = on[0] == "1"
            rightLit = on[1] == "1"
            left = ayn(Rgb.parse(colours[0])!!, brightness)
            right = ayn(Rgb.parse(colours[1])!!, brightness)
        }
    }

    fun screenOff() {
        leftLit = false
        rightLit = false
    }

    companion object {
        fun ayn(c: Rgb, brightness: Float) =
            "%d-%d:%d:%d".format(1, (c.r * brightness).toInt(), (c.g * brightness).toInt(), (c.b * brightness).toInt())
    }
}

class LightsChipTest {
    private val sticks = FakeSticks()
    private val start = 50_000L
    private var ms = start
    private var tempC = 40.0
    private var player = newPlayer()
    private val cycle = Look(effect = Effect.CYCLE)

    private fun newPlayer(chip: StickChip = sticks.chip()) =
        LightsPlayer(sticks.writer, now = { ms }, temperatureC = { tempC }, chip = chip, spawn = { _, _ -> })

    private fun play(look: Look, brightness: String = "1.0", battery: Int = 60, beat: Boolean = false) {
        player.inputs(battery, charging = beat, brightness = brightness, sticks = "1,1")
        player.play(look, ms, beat)
    }

    private fun runFor(forMs: Long) {
        val until = ms + forMs
        while (true) {
            val wait = player.step(ms)
            if (wait == null || ms + wait > until) break
            ms += wait.coerceAtLeast(1)
        }
        ms = until
    }

    private fun frame(look: Look, brightness: Float = 1f) =
        FakeSticks.ayn(Effects.frame(look, Inputs(60, false, Heat.steady(40.0)), ms - start).left, brightness)

    @Test fun theChipGetsWhatAynsAppWouldWrite() {
        for (key in listOf("1.0", "0.8", "0.5", "0.29", "0.01", "0.0", "bad", null)) {
            val factor = key?.toFloatOrNull() ?: 0.5f
            for (v in 0..255) {
                val pair = StickPair(Rgb(v, 255 - v, v / 2), Rgb(255, v, 0))
                val chip = sticks.chip().apply { open() }
                assertTrue(chip.show(pair, StickChip.brightness(key)))
                assertEquals(FakeSticks.ayn(pair.left, factor), sticks.left)
                assertEquals(FakeSticks.ayn(pair.right, factor), sticks.right)
            }
        }
    }

    @Test fun aMovingLookWritesTheSettingTwiceAndThenTheChipTenTimesASecond() {
        val looks = listOf(Effect.BREATHE, Effect.CYCLE).flatMap { e -> Speed.entries.map { Look(effect = e, speed = it) } }
        for (look in looks) {
            sticks.log.clear()
            sticks.chipWrites = 0
            play(look)
            runFor(59_999)
            assertEquals("$look", 2, sticks.colourWrites)
            assertTrue("$look ${sticks.chipWrites}", sticks.chipWrites in 2 * 580..2 * 598)
        }
        assertTrue(player.stats().chip)
    }

    @Test fun aColourAynsAppPaintsLastsOneFrameAlsoWhenTheLookBarelyMoves() {
        val dim = Look(effect = Effect.BREATHE, left = Rgb(3, 0, 0), right = Rgb(3, 0, 0), speed = Speed.SLOW)
        play(dim)
        runFor(LightsPlayer.KEEP_MS)
        repeat(20) {
            sticks.aynPaints()
            sticks.left = "AYN"
            runFor(100)
            assertNotEquals("AYN", sticks.left)
        }
    }

    @Test fun aBrightnessChangeScalesTheNextFrameAndAynsAppFindsTheColourOfNow() {
        play(cycle)
        runFor(3_333)
        sticks.log.clear()
        assertTrue(player.put(LightSettings.KEY_BRIGHTNESS, "0.4"))
        assertEquals(frame(cycle, 0.4f), sticks.left)
        assertEquals(listOf(LightSettings.KEY_COLOR, LightSettings.KEY_BRIGHTNESS), sticks.log.map { it.substringBefore('=') })

        // A slider that is dragged writes the colour at most once a frame.
        player.put(LightSettings.KEY_BRIGHTNESS, "0.3")
        player.put(LightSettings.KEY_BRIGHTNESS, "0.2")
        assertEquals(1, sticks.colourWrites)

        // The same change made in AYN's app reaches the player through the app.
        runFor(1_200)
        sticks.log.clear()
        sticks.writer.put(LightSettings.KEY_BRIGHTNESS, "0.7")
        runFor(200)
        player.inputs(60, charging = false, brightness = "0.7", sticks = "1,1")
        assertEquals(frame(cycle, 0.7f), sticks.left)
        assertEquals(1, sticks.colourWrites)
    }

    /** Cycle's strongest channel is always full, so this is the brightness the stick shows, 0 to 255. */
    private fun shown() = sticks.left.removePrefix("1-").split(":").maxOf { it.toInt() }

    /** [forMs] with AYN's app painting 50 ms after it read the keys; [each] runs every 30 ms, as a slider does. Returns what the stick showed. */
    private fun withSlowAyn(forMs: Long, each: (Long) -> Unit): List<Int> {
        val due = ArrayDeque<Pair<Long, () -> Unit>>()
        val seen = mutableListOf<Int>()
        var wake = ms
        for (t in 0 until forMs step 10) {
            if (t % 30 == 0L) each(t)
            if (ms >= wake) wake = ms + (player.step(ms) ?: Long.MAX_VALUE / 2)
            sticks.slowPaints!!.forEach { due += ms + 50 to it }
            sticks.slowPaints!!.clear()
            while (due.isNotEmpty() && due.first().first <= ms) due.removeFirst().second()
            seen += shown()
            ms += 10
        }
        return seen
    }

    @Test fun draggingTheBrightnessNeverFlickersBackHoweverLongItTakes() {
        play(cycle)
        runFor(3_333)
        sticks.slowPaints = mutableListOf()
        val seen = withSlowAyn(2_400) { t -> player.put(LightSettings.KEY_BRIGHTNESS, "${(100 - t / 30) / 100f}") }
        assertEquals("darker all the way: $seen", seen.sortedDescending(), seen)
        assertTrue("$seen", seen.last() < 70)
    }

    @Test fun afterADragTheFramesGoStraightToTheChipAgain() {
        play(cycle)
        runFor(3_333)
        player.put(LightSettings.KEY_BRIGHTNESS, "0.4")
        runFor(500)
        player.put(LightSettings.KEY_BRIGHTNESS, "0.3")
        sticks.chipWrites = 0
        runFor(LightsPlayer.AYN_PAINTS_MS - 10)
        assertEquals("counted from the last change", 0, sticks.chipWrites)
        runFor(200)
        sticks.log.clear()
        sticks.chipWrites = 0
        // Up to a whole number of frames, so the last one is of now.
        runFor(4_977)
        assertEquals(0, sticks.colourWrites)
        assertTrue("${sticks.chipWrites}", sticks.chipWrites >= 2 * 48)
        assertEquals(frame(cycle, 0.3f), sticks.left)
    }

    @Test fun oneStickOffAndOnIsPaintedByAynsAppAlone() {
        play(cycle)
        runFor(3_333)
        for (key in listOf("1,0", "1,1")) {
            sticks.chipWrites = 0
            player.put(LightSettings.KEY_ENABLED, key)
            assertEquals("the colour of now, before the switch", frame(cycle), sticks.left)
            assertEquals(key == "1,1", sticks.rightLit)
            runFor(LightsPlayer.AYN_PAINTS_MS - 10)
            assertEquals(0, sticks.chipWrites)
            runFor(1_000)
            assertTrue(sticks.chipWrites > 0)
        }
        assertEquals(0, sticks.lost)
    }

    @Test fun aLookThatStartsOnTheColourOfTheSettingLightsTheSticksWithItsNextFrame() {
        // As after the screen comes on: no power until AYN's app runs, and Cycle starts red.
        sticks.settings[LightSettings.KEY_COLOR] = StickPair.both(Rgb(255, 0, 0)).keyValue
        sticks.screenOff()
        play(cycle)
        runFor(0)
        assertFalse(sticks.lit)
        runFor(100)
        assertTrue(sticks.lit)
        assertEquals(frame(cycle), sticks.left)
        runFor(1_000)
        assertEquals("nothing to a chip without power", 0, sticks.lost)
    }

    @Test fun aSwitchThatCouldNotBeWrittenLeavesTheLookPlaying() {
        play(cycle)
        runFor(1_000)
        sticks.settingsWork = false
        assertFalse(player.put(LightSettings.KEY_ENABLED, "0,0"))
        val before = sticks.left
        runFor(1_000)
        assertNotEquals(before, sticks.left)
    }

    @Test fun handingBackShowsTheColourAlsoWhenTheSettingNeverLeftIt() {
        play(cycle, brightness = "0.5")
        runFor(4_000)
        val held = sticks.settings[LightSettings.KEY_COLOR]!!
        val shown = FakeSticks.ayn(StickPair.parse(held)!!.left, 0.5f)
        player.ledger(LightsLedger(colourRecorded = true, colourBefore = held))
        assertNotEquals(shown, sticks.left)
        assertEquals(listOf(true), player.handBack())
        assertEquals(shown, sticks.left)
        assertEquals(shown, sticks.right)
        runFor(1_000)
        assertEquals(shown, sticks.left)
    }

    @Test fun aNewHelperGoesOnWithTheLookAndAStillOneLandsToo() {
        play(cycle)
        runFor(3_000)
        val frozen = sticks.left
        // Killed: nothing is written until the next helper gets the look with its old start.
        ms += 4_000
        assertEquals(frozen, sticks.left)
        player = newPlayer()
        player.inputs(60, charging = false, brightness = "1.0", sticks = "1,1")
        player.play(cycle, start, beat = false)
        runFor(0)
        assertEquals(frame(cycle), sticks.left)
        runFor(2_000)

        // A third one gets a still look of the colour the setting already has.
        val still = StickPair.parse(sticks.settings[LightSettings.KEY_COLOR])!!
        player = newPlayer()
        play(Look.staticOf(still))
        runFor(0)
        assertEquals(FakeSticks.ayn(still.left, 1f), sticks.left)
    }

    @Test fun withoutOneOfTheFilesEveryWriteIsAsBefore() {
        val none = newPlayer(StickChip { throw IOException() })
        sticks.missing += StickChip.RIGHT
        for (p in listOf(none, newPlayer())) {
            ms = start
            player = p
            sticks.log.clear()
            sticks.chipWrites = 0
            play(Look(effect = Effect.BREATHE, speed = Speed.MEDIUM))
            runFor(59_999)
            assertEquals("the first frame and 480 a minute", 481, sticks.colourWrites)
            assertEquals(0, sticks.chipWrites)
            assertFalse(p.stats().chip)
        }
    }

    @Test fun aWriteThatFailsHalfwayGoesToTheSettingInTheSameStepUntilTheNextLook() {
        play(cycle)
        runFor(1_000)
        assertEquals(2, sticks.colourWrites)
        sticks.worksFor = 1
        runFor(100)
        assertEquals("the same frame", 3, sticks.colourWrites)
        assertEquals(frame(cycle), sticks.left)
        assertEquals(sticks.left, sticks.right)
        runFor(1_000)
        assertEquals("ten a second, as without the chip", 13, sticks.colourWrites)

        sticks.worksFor = Int.MAX_VALUE
        play(cycle)
        runFor(1_000)
        assertEquals("only the first two frames", 15, sticks.colourWrites)
    }

    @Test fun aFadeThatEndsLeavesItsLastColourInTheSetting() {
        play(Look(effect = Effect.TEMPERATURE))
        runFor(100)
        tempC = 70.0
        runFor(LightsPlayer.TEMP_MS + Effects.HEAT_FADE_MS)
        val end = StickPair.both(Scales.temperature(70.0))
        assertEquals(end.keyValue, sticks.settings[LightSettings.KEY_COLOR])
        assertEquals(FakeSticks.ayn(end.left, 1f), sticks.left)
    }

    @Test fun sixHoursLeaveNothingBehind() {
        play(cycle)
        runFor(6 * 3_600_000L)
        assertEquals(2, sticks.log.size)
        assertEquals(2, sticks.opened)
        assertEquals(0, player.stats().writesLastMinute)
    }
}

/** The app's side with the real player behind it. */
@RunWith(RobolectricTestRunner::class)
class LightsChipCoreTest {
    private val sticks = FakeSticks()
    private var ms = 10_000L
    private val loop = FakeLightsLoop({ ms }, { ms = it })
    private var player = newPlayer()
    private val store = LightsStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(LightsStore.FILE, Context.MODE_PRIVATE))

    private fun newPlayer() = LightsPlayer(sticks.writer, now = { ms }, temperatureC = { null }, chip = sticks.chip(), spawn = { _, _ -> })

    private val helper = object : LightsHelper {
        override fun start() = Unit
        override fun stop() = Unit
        override fun connected() = true
        override fun look(look: Look, startMs: Long, beat: Boolean) = Result.success(player.play(look, startMs, beat))
        override fun inputs(batteryPercent: Int, charging: Boolean, brightness: String?, sticks: String?, bottomOnly: Boolean) =
            Result.success(player.inputs(batteryPercent, charging, brightness, sticks, bottomOnly))
        override fun stopPlaying() = Result.success(player.stop())
        override fun put(key: String, value: String?) = Result.success(Unit).also { player.put(key, value) }
        override fun ledger(ledger: LightsLedger) = Result.success(player.ledger(ledger))
    }
    private val device = object : LightsDevice {
        override fun read() = Hardware(
            sticks.settings[LightSettings.KEY_ENABLED], sticks.settings[LightSettings.KEY_COLOR], sticks.settings[LightSettings.KEY_BRIGHTNESS],
        )
        override fun watchColour(on: Boolean, begun: () -> Unit) = Unit
    }
    private val core = LightsCore(
        store, device, helper, root = { _, _ -> false }, loop = loop, now = { ms }, supported = true, setupDone = { true }, wallClock = { ms },
    )

    private fun runFor(forMs: Long) {
        val until = ms + forMs
        while (ms < until) {
            loop.runUntil(minOf(ms + 100, until))
            player.step(ms)
        }
    }

    private fun playing() {
        store.setManage(true)
        store.setEffect(Effect.CYCLE)
        core.start()
        core.helperChanged(HelperStatus.Up(1))
        runFor(3_000)
        assertTrue(sticks.lit)
    }

    @Test fun aBrightnessPickedInAynsAppReachesTheNextFrames() {
        playing()
        sticks.writer.put(LightSettings.KEY_BRIGHTNESS, "0.1")
        core.keyChanged(LightSettings.KEY_BRIGHTNESS)
        runFor(1_000)
        val brightest = sticks.left.removePrefix("1-").split(":").maxOf { it.toInt() }
        assertEquals(25, brightest)
    }

    @Test fun theScreenGoingOffHalfwayStopsTheFramesAndLightsNothing() {
        playing()
        val writes = sticks.log.size
        sticks.screenOff()
        // The app hears of it a few frames after AYN's app does.
        runFor(300)
        core.setScreen(false)
        runFor(0)
        val chip = sticks.chipWrites
        runFor(10_000)
        assertEquals(chip, sticks.chipWrites)
        assertEquals("a settings write would light the sticks again", writes, sticks.log.size)
        assertFalse(sticks.lit)

        val lost = sticks.lost
        assertTrue("$lost", lost <= 2 * 4)
        core.setScreen(true)
        runFor(200)
        assertTrue("before AYN's own repaint at half a second", sticks.lit)
        runFor(1_000)
        assertTrue(sticks.chipWrites > chip)
        assertEquals("none while the chip had no power", lost, sticks.lost)
    }

    @Test fun switchedOffInVoimathorNotOneFrameGoesToTheDarkChip() {
        playing()
        core.setSticks(false)
        runFor(1_000)
        assertFalse(sticks.lit)
        assertEquals(0, sticks.lost)
        core.setSticks(true)
        runFor(1_000)
        assertTrue(sticks.lit)
        assertEquals(0, sticks.lost)
    }

    @Test fun oneStickSwitchedOffElsewhereGetsNoFramesWhileTheOtherPlaysOn() {
        playing()
        sticks.writer.put(LightSettings.KEY_ENABLED, "1,0")
        core.keyChanged(LightSettings.KEY_ENABLED)
        val before = sticks.left
        runFor(1_000)
        assertEquals(0, sticks.lost)
        assertNotEquals(before, sticks.left)
        assertFalse(sticks.rightLit)
    }

    @Test fun sticksSwitchedOffElsewhereGetNoFramesOnceTheAppHearsOfIt() {
        playing()
        sticks.writer.put(LightSettings.KEY_ENABLED, "0,0")
        runFor(200)
        assertFalse(sticks.lit)
        core.keyChanged(LightSettings.KEY_ENABLED)
        loop.runUntil(ms)
        val chip = sticks.chipWrites
        runFor(5_000)
        assertEquals(chip, sticks.chipWrites)
        assertFalse(sticks.lit)
    }
}
