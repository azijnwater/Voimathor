package fi.voima.thor.core.helper

import fi.voima.thor.lights.ChargingRule
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.LightSettings
import fi.voima.thor.lights.LightsLedger
import fi.voima.thor.lights.LightsPlayer
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.ScreenArea
import fi.voima.thor.lights.ScreenSpot
import fi.voima.thor.lights.Speed
import fi.voima.thor.power.device.HandBackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

class LightsWireTest {
    @Test fun everyLightsRequestRoundTrips() {
        val requests = listOf(
            Request.Release(HelperOwner.POWER),
            Request.Release(HelperOwner.LIGHTS),
            Request.LightsLook(Look(), 123_456L, beat = false),
            Request.LightsLook(
                Look(Effect.BREATHE, same = false, left = Rgb(255, 90, 0), right = Rgb(1, 2, 3), speed = Speed.FAST, whileCharging = ChargingRule.BEAT),
                9_000_000_000L,
                beat = true,
            ),
            Request.LightsLook(
                Look(Effect.SCREEN, screenArea = ScreenArea.CUSTOM, leftSpot = ScreenSpot(15, 75), rightSpot = ScreenSpot(85, 25)),
                42_000L,
                beat = false,
            ),
            Request.LightsLook(Look(Effect.SCREEN, screenArea = ScreenArea.DYNAMIC), 42_000L, beat = false),
            Request.LightsInputs(14, charging = true, brightness = "0.35", sticks = "1,0", bottomOnly = true),
            Request.LightsInputs(100, charging = false, brightness = null, sticks = null),
            Request.LightsStop,
            Request.LightsPut(LightSettings.KEY_BRIGHTNESS, "0.6"),
            Request.LightsPut(LightSettings.KEY_COLOR, null),
            Request.LightsLedger(LightsLedger()),
            Request.LightsStats,
            Request.LightsLedger(LightsLedger(colourRecorded = true, colourBefore = "#ff00E6FF,#ff3F6BFF")),
            Request.LightsLedger(LightsLedger(colourRecorded = true, colourBefore = null)),
            Request.LightsPreview(fi.voima.thor.lights.StickPair(Rgb(10, 20, 30), Rgb(200, 100, 50))),
            Request.LightsPreview(null),
        )
        for (r in requests) {
            val line = r.encode()
            assertTrue("one line: $line", '\n' !in line)
            assertEquals(r, Request.decode(line))
        }
    }

    @Test fun requestsBelongToTheirOwner() {
        assertEquals(HelperOwner.LIGHTS, Request.LightsStop.owner)
        assertEquals(HelperOwner.POWER, Request.Fan(null).owner)
        assertEquals(HelperOwner.POWER, Request.Ledger(HandBackState()).owner)
        assertEquals(null, Request.Ping.owner)
        assertEquals(null, Request.Read(listOf("/x")).owner)
        assertEquals(null, Request.Release(HelperOwner.POWER).owner)
        assertEquals("stats don't make lights an owner", null, Request.LightsStats.owner)
    }

    @Test fun badLightsRequestsGetAnError() {
        val helper = Helper(FakeDevice(), { null }, FakeClock().now, quietLights(), noInput)
        for (line in listOf("lights-look\tSTATIC\t1", "lights-look\tGLOW\t1\t#000000\t#000000\tFAST\tKEEP\t0\t0", "lights-inputs\tx\t1\t1.0\t1,1", "lights-inputs\t50\t1", "lights-ledger\t1", "release\tfan", "lights-put\tscreen_brightness\t255")) {
            assertEquals(line, Wire.ERR, Wire.fields(helper.handle(line)).first())
        }
    }
}

/** The helper's 120 ms ticker serves power alone, so it runs only while power holds the helper. */
class HelperTickTest {
    private val ticking = mutableListOf<Boolean>()
    private val helper = Helper(FakeDevice(), { null }, FakeClock().now, quietLights(), noInput).also { h -> h.onPowerHeld = { ticking += it } }

    @Test fun lightsAloneNeverStartTheTicker() {
        helper.handle(Request.LightsLook(Look(effect = Effect.CYCLE), 0, beat = false).encode())
        helper.handle(Request.LightsPut(LightSettings.KEY_BRIGHTNESS, "0.5").encode())
        helper.handle(Request.Ping.encode())
        assertEquals(emptyList<Boolean>(), ticking)
    }

    @Test fun powerStartsTheTickerOnceAndItsReleaseStopsIt() {
        helper.handle(Request.Fan(40).encode())
        helper.handle(Request.Ledger(HandBackState()).encode())
        helper.handle(Request.LightsStop.encode())
        assertEquals(listOf(true), ticking)
        helper.handle(Request.Release(HelperOwner.LIGHTS).encode())
        assertEquals(listOf(true), ticking)
        helper.handle(Request.Release(HelperOwner.POWER).encode())
        assertEquals(listOf(true, false), ticking)
        helper.handle(Request.Fan(null).encode())
        assertEquals(listOf(true, false, true), ticking)
    }
}

/** The app and the helper over a pipe pair, as on the device's socket. */
class LightsConnectionTest {
    private val settings = FakeSettings()
    private val device = FakeDevice()
    private val player = LightsPlayer(settings, { 1_000L }, { null })
    private val helper = Helper(device, { null }, FakeClock().now, player, noInput)

    private val tasks = ConcurrentLinkedQueue<() -> Unit>()
    private val links = mutableListOf<PipeLink>()
    private lateinit var serving: Thread
    private val client = HelperClient(HelperConnector { PipeLink().also { links += it; serve(it) } }, FakeClock().now, { _, task -> tasks += task })

    private fun serve(link: PipeLink) {
        serving = Thread { helper.serve(link.helperIn, link.helperOut) }.apply { start() }
    }

    private val ledger = LightsLedger(colourRecorded = true, colourBefore = "#ff00E6FF,#ff3F6BFF")

    private fun connect(owner: HelperOwner): Thread {
        client.start(owner)
        tasks.remove()()
        return serving
    }

    private fun powerHandedBack() = "write /sys/devices/system/cpu/cpu7/online 1" in device.writes()

    @Test fun lightsRequestsReachThePlayer() {
        val serving = connect(HelperOwner.LIGHTS)
        assertEquals(fi.voima.thor.lights.PlayerStats(0, null, 0), client.lightsStats().getOrThrow())
        assertTrue(client.connected())
        assertTrue(client.lightsPut(LightSettings.KEY_BRIGHTNESS, "0.6").isSuccess)
        assertEquals("0.6", settings.values[LightSettings.KEY_BRIGHTNESS])
        assertTrue(client.lightsPut("screen_brightness", "1").isFailure)
        assertTrue(client.lightsInputs(50, charging = false, brightness = "0.5", sticks = "1,1").isSuccess)
        assertTrue(client.lightsLook(Look(effect = Effect.BATTERY), 1_000L, beat = false).isSuccess)
        assertTrue(client.lightsStop().isSuccess)
        client.stop(HelperOwner.LIGHTS)
        serving.join(5_000)
        assertFalse(serving.isAlive)
    }

    @Test fun disconnectHandsBackTheLightsLedgerAndPower() {
        val serving = connect(HelperOwner.POWER)
        client.start(HelperOwner.LIGHTS)
        assertTrue(client.ledger(HandBackState()).isSuccess)
        assertTrue(client.lightsLedger(ledger).isSuccess)
        links.last().close()
        serving.join(5_000)

        assertEquals("#ff00E6FF,#ff3F6BFF", settings.values[LightSettings.KEY_COLOR])
        assertTrue("power's hand-back still runs", powerHandedBack())
    }

    @Test fun aLightsOnlyConnectionLeavesPowerAlone() {
        val serving = connect(HelperOwner.LIGHTS)
        assertTrue(client.lightsLedger(ledger).isSuccess)
        client.stop(HelperOwner.LIGHTS)
        serving.join(5_000)
        assertEquals("#ff00E6FF,#ff3F6BFF", settings.values[LightSettings.KEY_COLOR])
        assertFalse(powerHandedBack())
        assertTrue(device.log.none { it.startsWith("write") || it.startsWith("chmod") })
    }

    @Test fun powerSendsNothingOnceItLetsGo() {
        val held = mutableListOf<Boolean>()
        helper.onPowerHeld = { held += it }
        val serving = connect(HelperOwner.POWER)
        client.start(HelperOwner.LIGHTS)
        assertTrue(client.ledger(HandBackState()).isSuccess)
        client.stop(HelperOwner.POWER)

        assertTrue(client.fan(null).isFailure)
        assertTrue("lights still reach the helper", client.lightsStop().isSuccess)
        assertTrue(client.ping().isSuccess)
        assertEquals(listOf(true, false), held)

        client.stop(HelperOwner.LIGHTS)
        serving.join(5_000)
    }

    @Test fun anOwnerLettingGoIsHandedBackAloneAndTheHelperStays() {
        val serving = connect(HelperOwner.POWER)
        client.start(HelperOwner.LIGHTS)
        assertEquals(HelperStatus.Up(1), client.status(HelperOwner.LIGHTS).value)
        assertTrue(client.ledger(HandBackState()).isSuccess)
        assertTrue(client.lightsLedger(ledger).isSuccess)

        client.stop(HelperOwner.LIGHTS)
        assertEquals("#ff00E6FF,#ff3F6BFF", settings.values[LightSettings.KEY_COLOR])
        assertFalse(powerHandedBack())
        assertFalse(links.last().closed)
        assertEquals(HelperStatus.Stopped, client.status(HelperOwner.LIGHTS).value)
        assertEquals(HelperStatus.Up(1), client.status(HelperOwner.POWER).value)
        assertTrue(client.ping().isSuccess)

        settings.values.clear()
        client.stop(HelperOwner.POWER)
        serving.join(5_000)
        assertTrue(links.last().closed)
        assertTrue(powerHandedBack())
        assertEquals("lights were handed back already", 1, settings.log.size)
    }
}
