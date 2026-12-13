package fi.voima.thor.lights

import fi.voima.thor.core.helper.FakeSettings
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

    @Test fun anAnimatedLookWritesAtMostThirtyTimesASecond() {
        player.play(Look(effect = Effect.CYCLE, speed = Speed.FAST), ms, beat = false)
        val start = ms
        runUntil(start + 999)
        assertTrue("${colours().size} writes", colours().size in 25..30)
        runUntil(start + 9_999)
        assertTrue("${colours().size} writes", colours().size <= 300)
    }

    @Test fun equalFramesAreSkippedButOneWriteGoesOutEachSecond() {
        player.play(Look(effect = Effect.BREATHE, left = Rgb.OFF, right = Rgb.OFF), ms, beat = false)
        runUntil(ms + 3_000)
        assertEquals(List(4) { "#ff000000,#ff000000" }, colours())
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
        player.inputs(50, charging = false)
        assertNull(player.step(ms))
        assertEquals(listOf(StickPair.both(Scales.GREEN).keyValue, StickPair.both(Scales.AMBER).keyValue), colours())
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
        val deadline = System.currentTimeMillis() + 5_000
        while (real.writes(LightSettings.KEY_COLOR).size < 3) {
            check(System.currentTimeMillis() < deadline) { "no frames" }
            Thread.sleep(10)
        }
        p.stop()
        val count = real.writes(LightSettings.KEY_COLOR).size
        Thread.sleep(150)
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
        assertTrue("${s.writesLastMinute}", s.writesLastMinute in 40..2 * LightsPlayer.FPS + 1)
        player.stop()
        ms += 61_000
        assertEquals(PlayerStats(0, s.lastWriteAt, 0), player.stats())
    }
}
