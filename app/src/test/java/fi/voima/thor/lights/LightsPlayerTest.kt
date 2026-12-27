package fi.voima.thor.lights

import fi.voima.thor.core.helper.FakeSettings
import fi.voima.thor.timeToGoWrong
import fi.voima.thor.waitUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LightsPlayerTest {
    private val settings = FakeSettings()
    private var ms = 50_000L
    private var tempReads = 0
    private var tempC: Double? = 40.0
    private val player = LightsPlayer(
        settings,
        now = { ms },
        temperatureC = { tempReads++; tempC },
        spawn = { _, _ -> },
    )

    private fun colours() = settings.writes(LightSettings.KEY_COLOR)

    /** Steps the player as its thread would, from now until [untilMs], sleeping what each step asks. */
    private fun runUntil(untilMs: Long) {
        while (true) {
            val wait = player.step(ms) ?: return
            if (ms + wait > untilMs) return
            ms += wait.coerceAtLeast(1)
        }
    }

    @Test fun aStaticLookIsWrittenOnceThenNothingWakes() {
        player.play(Look(same = false, left = Rgb(0, 0xE6, 0xFF), right = Rgb(0x3F, 0x6B, 0xFF)), ms, beat = false)
        assertNull(player.step(ms))
        assertEquals(listOf("#ff00E6FF,#ff3F6BFF"), colours())
        ms += 60_000
        assertNull(player.step(ms))
        assertEquals(1, colours().size)
    }

    @Test fun aLookSentAgainIsWrittenAgainEvenWhenEqual() {
        val look = Look()
        player.play(look, ms, beat = false)
        player.step(ms)
        player.play(look, ms, beat = false)
        player.step(ms)
        assertEquals(2, colours().size)
    }

    @Test fun anAnimatedLookWritesAtMostTenTimesASecond() {
        assertEquals(10, LightsPlayer.FPS)
        assertEquals(5_000L, LightsPlayer.KEEP_MS)
        player.play(Look(effect = Effect.CYCLE, speed = Speed.FAST), ms, beat = false)
        val start = ms
        runUntil(start + 999)
        assertTrue("${colours().size} writes", colours().size in 8..LightsPlayer.FPS)
        runUntil(start + 9_999)
        assertTrue("${colours().size} writes", colours().size <= 10 * LightsPlayer.FPS)
    }

    @Test fun equalFramesAreSkippedButOneWriteGoesOutEachKeepInterval() {
        player.play(Look(effect = Effect.BREATHE, left = Rgb.OFF, right = Rgb.OFF), ms, beat = false)
        val start = ms
        runUntil(start + LightsPlayer.KEEP_MS - 1)
        assertEquals(listOf("#ff000000,#ff000000"), colours())
        runUntil(start + 3 * LightsPlayer.KEEP_MS)
        assertEquals(List(4) { "#ff000000,#ff000000" }, colours())
    }

    @Test fun subThresholdColorDeltasAreSkippedUntilKeepalive() {
        // Max channel is 3 (< MIN_COLOR_DELTA = 4), so every animated frame stays below threshold.
        player.play(Look(effect = Effect.BREATHE, left = Rgb(3, 0, 0), right = Rgb(3, 0, 0), speed = Speed.SLOW), ms, beat = false)
        val start = ms
        runUntil(start + LightsPlayer.KEEP_MS - 1)
        assertEquals("only initial forced write before keepalive", 1, colours().size)
        runUntil(start + LightsPlayer.KEEP_MS)
        assertEquals("keepalive write after KEEP_MS", 2, colours().size)
    }

    @Test fun deltasAtOrAboveThresholdAreWrittenAndSlowTroughsAreSuppressed() {
        player.play(Look(effect = Effect.BREATHE, left = Rgb(12, 0, 0), right = Rgb(12, 0, 0), speed = Speed.FAST), ms, beat = false)
        val start = ms
        runUntil(start + 2_000)
        val written = colours().map { StickPair.parse(it)!! }
        assertTrue("expected multiple writes across 0..12..0 breathe cycle, got ${written.size}", written.size in 4..10)
        for (i in 1 until written.size) {
            val prev = written[i - 1]
            val cur = written[i]
            val delta = maxOf(
                kotlin.math.abs(cur.left.r - prev.left.r),
                kotlin.math.abs(cur.left.g - prev.left.g),
                kotlin.math.abs(cur.left.b - prev.left.b),
                kotlin.math.abs(cur.right.r - prev.right.r),
                kotlin.math.abs(cur.right.g - prev.right.g),
                kotlin.math.abs(cur.right.b - prev.right.b),
            )
            assertTrue("write $i delta=$delta should be >= ${LightsPlayer.MIN_COLOR_DELTA}", delta >= LightsPlayer.MIN_COLOR_DELTA)
        }
    }

    @Test fun forceAlwaysWritesExactColorBelowDeltaThreshold() {
        player.play(Look(effect = Effect.STATIC, left = Rgb(10, 10, 10)), ms, beat = false)
        player.step(ms)
        // Delta of 1 is below MIN_COLOR_DELTA, but play() sets dirty=true (force=true).
        player.play(Look(effect = Effect.STATIC, left = Rgb(11, 10, 10)), ms + 100, beat = false)
        player.step(ms + 100)
        assertEquals(
            listOf(StickPair.both(Rgb(10, 10, 10)).keyValue, StickPair.both(Rgb(11, 10, 10)).keyValue),
            colours(),
        )
    }

    @Test fun animationSettleWritesExactFinalColorEvenBelowDeltaThreshold() {
        tempC = 35.0
        player.play(Look(effect = Effect.TEMPERATURE), ms, beat = false)
        val start = ms
        runUntil(start + 100)
        assertEquals(StickPair.both(Scales.BLUE).keyValue, colours().last())

        // 35.2 °C shifts BLUE (0,80,255) to (3,81,252): max RGB delta = 3 < MIN_COLOR_DELTA = 4.
        tempC = 35.2
        runUntil(start + LightsPlayer.TEMP_MS)
        val writesAtReading = colours().size
        runUntil(start + LightsPlayer.TEMP_MS + Effects.HEAT_FADE_MS - 100)
        assertEquals("sub-threshold fade frames should be skipped", writesAtReading, colours().size)

        // When the fade finishes (wasAnimated && !animated), the exact target colour must be written.
        runUntil(start + LightsPlayer.TEMP_MS + Effects.HEAT_FADE_MS)
        assertEquals(StickPair.both(Scales.temperature(35.2)).keyValue, colours().last())
        assertEquals(writesAtReading + 1, colours().size)
    }

    /** Every write costs Android and AYN's settings app several ms of CPU, so a change that adds writes shows here. */
    @Test fun writesInAMinuteOfTheMovingEffects() {
        fun writes(look: Look, beat: Boolean = false): Int {
            val before = colours().size
            player.play(look, ms, beat)
            runUntil(ms + 59_999)
            return colours().size - before
        }
        fun atEachSpeed(effect: Effect) = Speed.entries.map { writes(Look(effect = effect, speed = it)) }

        // Without the skip every one of these but a steady Temperature writes each frame.
        val frames = 60 * LightsPlayer.FPS
        assertEquals("Cycle: each frame is a visible step", listOf(frames, frames, frames), atEachSpeed(Effect.CYCLE))
        assertEquals("Breathe", listOf(461, 481, 541), atEachSpeed(Effect.BREATHE))
        player.inputs(80, charging = true, brightness = "1.0", sticks = "1,1")
        assertEquals("the charging beat", 451, writes(Look(), beat = true))
        player.inputs(10, charging = false, brightness = "1.0", sticks = "1,1")
        assertEquals("a low battery", 481, writes(Look(effect = Effect.BATTERY)))
        assertEquals("a steady Temperature, one a reading", 12, writes(Look(effect = Effect.TEMPERATURE)))
    }

    @Test fun stopWritesNothingMore() {
        player.play(Look(effect = Effect.CYCLE), ms, beat = false)
        runUntil(ms + 500)
        val before = colours().size
        player.stop()
        assertNull(player.step(ms))
        ms += 5_000
        assertNull(player.step(ms))
        assertEquals(before, colours().size)
    }

    @Test fun inputsRedrawTheBatteryColour() {
        player.play(Look(effect = Effect.BATTERY), ms, beat = false)
        player.step(ms)
        player.inputs(50, charging = false, brightness = "1.0", sticks = "1,1")
        assertNull(player.step(ms))
        assertEquals(listOf(StickPair.both(Scales.GREEN).keyValue, StickPair.both(Scales.AMBER).keyValue), colours())
    }

    @Test fun inputsDoNotRewriteStaticOrTemperatureLooksWhenNotBeating() {
        player.play(Look(effect = Effect.STATIC), ms, beat = false)
        assertNull(player.step(ms))
        assertEquals(1, colours().size)

        // 20 battery ticks while static must not trigger Settings.System colour writes.
        for (pct in 99 downTo 80) {
            player.inputs(pct, charging = false, brightness = "1.0", sticks = "1,1")
            assertNull(player.step(ms))
        }
        assertEquals(1, colours().size)

        // Same inputs repeated on Battery effect must not force an extra write either.
        player.play(Look(effect = Effect.BATTERY), ms, beat = false)
        assertNull(player.step(ms))
        val afterBatteryPlay = colours().size
        player.inputs(80, charging = false, brightness = "1.0", sticks = "1,1")
        assertNull(player.step(ms))
        assertEquals(afterBatteryPlay, colours().size)

        // Switching to charging beat still uses the updated battery percentage immediately.
        player.play(Look(effect = Effect.STATIC), ms, beat = true)
        player.step(ms)
        val beforeBeatUpdate = colours().size
        player.inputs(20, charging = true, brightness = "1.0", sticks = "1,1")
        player.step(ms)
        assertEquals(beforeBeatUpdate + 1, colours().size)
    }

    @Test fun temperatureIsReadEveryFiveSecondsOnlyWhileItPlays() {
        player.play(Look(effect = Effect.TEMPERATURE), ms, beat = false)
        val start = ms
        runUntil(start + 12_000)
        assertEquals(3, tempReads)
        tempC = 75.0
        runUntil(start + 15_000)
        assertEquals(4, tempReads)
        runUntil(start + 19_999)
        assertEquals(StickPair.both(Scales.DARK_RED).keyValue, colours().last())

        player.play(Look(), ms, beat = false)
        assertNull(player.step(ms))
        ms += 60_000
        assertNull(player.step(ms))
        assertEquals(4, tempReads)
    }

    @Test fun aFailedWriteIsTriedAgainWithinASecond() {
        settings.works = false
        player.play(Look(), ms, beat = false)
        assertEquals(LightsPlayer.KEEP_MS, player.step(ms))
        settings.works = true
        ms += LightsPlayer.KEEP_MS
        assertNull(player.step(ms))
        assertEquals(2, colours().size)
        assertEquals(Look().colours.keyValue, settings.values[LightSettings.KEY_COLOR])
    }

    @Test fun handBackStopsAndRestoresTheLedger() {
        player.play(Look(effect = Effect.CYCLE), ms, beat = false)
        player.step(ms)
        player.ledger(LightsLedger(colourRecorded = true, colourBefore = "#ff00E6FF,#ff3F6BFF"))
        assertEquals(listOf(true), player.handBack())
        assertEquals("#ff00E6FF,#ff3F6BFF", settings.values[LightSettings.KEY_COLOR])
        assertNull(player.step(ms + 1_000))
        assertEquals("handed back once", emptyList<Boolean>(), player.handBack())
    }

    @Test fun handBackDeletesAColourThatWasAbsent() {
        settings.values[LightSettings.KEY_COLOR] = "#ffFFFFFF,#ffFFFFFF"
        player.ledger(LightsLedger(colourRecorded = true, colourBefore = null))
        player.handBack()
        assertNull(settings.values[LightSettings.KEY_COLOR])
    }

    @Test(expected = IllegalArgumentException::class) fun putTakesOnlyLightKeys() {
        player.put("screen_brightness", "255")
    }

    @Test fun playsOnAThreadNamedLights() {
        val real = FakeSettings()
        val p = LightsPlayer(real, { System.nanoTime() / 1_000_000 }, { null })
        p.play(Look(effect = Effect.CYCLE, speed = Speed.FAST), System.nanoTime() / 1_000_000, beat = false)
        waitUntil("frames") { real.writes(LightSettings.KEY_COLOR).size >= 3 }
        p.stop()
        val count = real.writes(LightSettings.KEY_COLOR).size
        timeToGoWrong(150) // A frame takes 100 ms.
        assertEquals(count, real.writes(LightSettings.KEY_COLOR).size)
        assertEquals(setOf(LightsPlayer.THREAD), real.threads.toSet())
    }

    @Test fun aSteadyTemperatureIsWrittenAgainAtEachReadingSoAVendorRewriteLastsAtMostFiveSeconds() {
        player.play(Look(effect = Effect.TEMPERATURE), ms, beat = false)
        val start = ms
        runUntil(start + 100)
        val steady = colours().last()
        val before = colours().size
        settings.values[LightSettings.KEY_COLOR] = "#ffFF0000,#ffFF0000"
        runUntil(start + LightsPlayer.TEMP_MS)
        assertEquals(steady, settings.values[LightSettings.KEY_COLOR])
        runUntil(start + 6 * LightsPlayer.TEMP_MS)
        assertEquals("one write per reading", before + 6, colours().size)
    }

    @Test fun statsCountTheWritesOfTheLastMinute() {
        assertEquals(PlayerStats(0, null, 0), player.stats())
        player.play(Look(effect = Effect.CYCLE), ms, beat = false)
        runUntil(ms + 2_000)
        val s = player.stats()
        assertEquals(LightsPlayer.FPS, s.fps)
        assertTrue("${s.lastWriteAt}", ms - s.lastWriteAt!! <= 1000 / LightsPlayer.FPS + 1)
        assertTrue("${s.writesLastMinute}", s.writesLastMinute in LightsPlayer.FPS..2 * LightsPlayer.FPS + 1)
        player.stop()
        ms += 61_000
        assertEquals(PlayerStats(0, s.lastWriteAt, 0), player.stats())
    }
}
