package fi.voima.thor.power.gyro

import fi.voima.thor.power.device.InputRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.math.PI
import kotlin.math.hypot

class GyroTest {
    private fun rad(degrees: Int) = (degrees * PI / 180).toFloat()

    @Test fun turningRightAndTiltingBackMoveTheStickRightAndUp() {
        val s = GyroStick(5)
        // Upright, then the same movements in both ways the Thor can lie: the sensor's axes stay with the Thor.
        s.of(0f, rad(-60), 0f, 0).let { assertTrue("$it", it.x > 0.2f && it.y == 0f) }
        s.of(rad(60), 0f, 0f, 0).let { assertTrue("$it", it.y < -0.2f && it.x == 0f) }
        s.of(rad(-60), 0f, 0f, 1).let { assertTrue("$it", it.x > 0.2f && it.y == 0f) }
        s.of(rad(60), 0f, 0f, 3).let { assertTrue("$it", it.x > 0.2f && it.y == 0f) }
        assertEquals(-s.of(rad(60), 0f, 0f, 0).y, GyroStick(5, flip = true).of(rad(60), 0f, 0f, 0).y)
    }

    @Test fun heldStillIsNothingAndTheSlowestAimIsPastADeadZone() {
        val s = GyroStick(5)
        assertEquals(Deflection.NONE, s.of(rad(1), rad(1), rad(1), 0))
        assertEquals(Deflection.NONE, s.of(Float.NaN, 0f, 0f, 0))
        assertTrue(s.of(0f, rad(3), 0f, 0).x in -0.2f..-GyroStick.DEAD)
        for (speed in 1..10) s.let { GyroStick(speed).of(rad(900), rad(900), 0f, 0) }.let { assertTrue(hypot(it.x, it.y) <= 1.0001f) }
        assertTrue("faster is further", GyroStick(10).of(0f, rad(-40), 0f, 0).x > 2 * GyroStick(1).of(0f, rad(-40), 0f, 0).x)
    }

    @Test fun playerSpaceYawWorksWhenClamshellBaseIsFlatOrTilted() {
        val s = GyroStick(5)
        // Thor clamshell base lying flat (gravity along +Z) in landscape rotation=1:
        // turning right horizontally rotates around -Z.
        val flatRight = s.of(0f, 0f, rad(-60), gravX = 0f, gravY = 0f, gravZ = 9.8f, rotation = 1)
        assertTrue("flat base turning right must move stick right: $flatRight", flatRight.x > 0.3f && kotlin.math.abs(flatRight.y) < 0.01f)

        // Base tilted 30° toward player in rotation=1: gravity has +X (screen-up) and +Z (out) components.
        // Turning right around vertical world-up splits omega across -X and -Z in the same ratio.
        val sin30 = 0.5f
        val cos30 = 0.8660254f
        val tiltedRates = GyroStick.rates(
            x = rad(-60) * sin30, y = 0f, z = rad(-60) * cos30,
            gravX = 9.8f * sin30, gravY = 0f, gravZ = 9.8f * cos30,
            rotation = 1,
        )
        assertEquals(60f, tiltedRates.right, 0.5f)
        assertEquals(0f, tiltedRates.down, 0.5f)

        // Wrist roll around screen-out while held vertically (gravity along screen-up +X) produces zero yaw.
        val verticalRoll = GyroStick.rates(
            x = 0f, y = 0f, z = rad(90),
            gravX = 9.8f, gravY = 0f, gravZ = 0f,
            rotation = 1,
        )
        assertEquals(0f, verticalRoll.right, 0.01f)
    }

    @Test fun biasTrackerCancelsSteadyRestDriftWithoutEatingRealTurns() {
        val bias = GyroBiasTracker()
        // Simulate sh5001 resting bias (~0.01, -0.01, -0.03 rad/s) for 80 samples.
        var last = floatArrayOf(0f, 0f, 0f)
        repeat(80) { last = bias.correct(0.01f, -0.01f, -0.03f) }
        assertTrue("rest bias should converge near zero: ${last.toList()}", hypot(last[0], last[2]) < 0.005f)
        // A real 60 deg/s turn is preserved accurately.
        val turn = bias.correct(0.01f, -0.01f, -0.03f + rad(-60))
        assertEquals(rad(-60), turn[2], 0.01f)
    }

    @Test fun previewScaleGrowsMonotonicallyWithSensitivity() {
        assertTrue(GyroStick.previewScale(1) < GyroStick.previewScale(5))
        assertTrue(GyroStick.previewScale(5) < GyroStick.previewScale(10))
    }

    /** The gamepad as the kernel has it: who writes a value it already has changes nothing, and every reader gets the rest. */
    private class Kernel : PadNode {
        val values = mutableMapOf(2 to 0, 5 to 0)
        val seenByGame = mutableListOf<Pair<Int, Int>>()
        private val toReader = PipedOutputStream()
        override val input = PipedInputStream(toReader, 1 shl 16)
        var broken = false
        override val output = object : OutputStream() {
            override fun write(b: Int) = error("whole records only")
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (broken) throw java.io.IOException("no such device")
                for (at in off until off + len step InputRecord.SIZE) event(InputRecord.parse(b, at))
            }
        }
        override fun range(axis: Int) = when (axis) {
            GyroPad.ABS_BRAKE, GyroPad.ABS_GAS -> 0..32767
            else -> -32767..32767
        }

        fun event(r: InputRecord) = synchronized(this) {
            if (r.type == InputRecord.EV_ABS) {
                if (values.put(r.code, r.value) == r.value) return
                seenByGame += r.code to r.value
            }
            toReader.write(r.bytes())
            toReader.flush()
        }
        fun thumb(axis: Int, value: Int) = event(InputRecord(InputRecord.EV_ABS, axis, value))
        override fun close() = toReader.close()
    }

    private val kernel = Kernel()
    private val pad = GyroPad({ "I: Bus=0003 Vendor=2020 Product=0112 Version=0001\nN: Name=\"Xbox Wireless Controller\"\nH: Handlers=event7 js0\nB: KEY=7fff000000000000 0 40000000 0 0" }) { kernel }

    private fun settle(done: () -> Boolean) {
        val end = System.nanoTime() + 2_000_000_000
        while (!done() && System.nanoTime() < end) Thread.sleep(2)
        assertTrue("${kernel.values}", done())
    }

    @Test fun theGyroscopeAddsToTheThumbAndLetsGoOfTheStick() {
        assertTrue(pad.start(null))
        kernel.thumb(2, 10_000)
        settle { kernel.values[2] == 10_000 }
        assertTrue(pad.turn(Deflection(0.25f, 0f)))
        settle { kernel.values[2] in 18_100..18_300 }
        // The thumb moves on, and the service writes only the thumb.
        kernel.thumb(2, 12_000)
        settle { kernel.values[2] in 20_100..20_300 }
        pad.turn(Deflection.NONE)
        settle { kernel.values[2] == 12_000 }
        pad.turn(Deflection(1f, -1f))
        settle { kernel.values[2] == 32_767 && kernel.values[5]!! <= -32_760 }
        pad.stop()
        assertEquals(12_000 to 0, kernel.values[2] to kernel.values[5])
    }

    /** Nothing of the player's own is held back or changed while the Thor is held still. */
    @Test fun withoutTurningTheGameGetsWhatTheServiceWrites() {
        pad.start(null)
        val moves = (1..200).map { it * 150 }
        for (v in moves) {
            kernel.thumb(2, v)
            pad.turn(Deflection.NONE)
        }
        Thread.sleep(50)
        assertEquals(moves.map { 2 to it }, kernel.seenByGame)
    }

    /** Its own writes come back to it. Taken for the thumb, the stick would run away. */
    @Test fun itNeverFollowsItself() {
        pad.start(null)
        repeat(300) { i -> pad.turn(Deflection(0.3f + 0.1f * (i % 2), 0f)) }
        Thread.sleep(80)
        pad.turn(Deflection.NONE)
        settle { kernel.values[2] == 0 }
    }

    @Test fun withAButtonToHoldItCountsOnlyWhileThatIsDown() {
        pad.start(312)
        pad.turn(Deflection(0.5f, 0f))
        assertEquals(0, kernel.values[2])
        kernel.event(InputRecord.key(312, true))
        settle { pad.turn(Deflection(0.5f, 0f)); kernel.values[2]!! > 16_000 }
        kernel.event(InputRecord.key(312, false))
        settle { kernel.values[2] == 0 }
    }

    @Test fun analogTriggersActivateWhileHeldL2AndR2() {
        // L2 (312) also responds to analog ABS_BRAKE (10) with hysteresis.
        assertTrue(pad.start(GyroPad.BTN_TL2))
        kernel.event(InputRecord(InputRecord.EV_ABS, GyroPad.ABS_BRAKE, 1000))
        pad.turn(Deflection(0.5f, 0f))
        assertEquals("below 20% threshold stays inactive", 0, kernel.values[2])
        kernel.event(InputRecord(InputRecord.EV_ABS, GyroPad.ABS_BRAKE, 12_000))
        settle { pad.turn(Deflection(0.5f, 0f)); kernel.values[2]!! > 16_000 }
        kernel.event(InputRecord(InputRecord.EV_ABS, GyroPad.ABS_BRAKE, 500))
        settle { kernel.values[2] == 0 }

        // Switching to R2 (313) while already running reconfigures to ABS_GAS (9).
        assertTrue(pad.start(GyroPad.BTN_TR2))
        kernel.event(InputRecord(InputRecord.EV_ABS, GyroPad.ABS_GAS, 20_000))
        settle { pad.turn(Deflection(0.5f, 0f)); kernel.values[2]!! > 16_000 }
        kernel.event(InputRecord(InputRecord.EV_ABS, GyroPad.ABS_GAS, 0))
        settle { kernel.values[2] == 0 }
    }

    @Test fun reattachesAutomaticallyWhenGamepadIsRecreatedForLayoutSwitch() {
        val first = Kernel()
        val second = Kernel()
        var current = first
        var deviceText = "I: Bus=0003 Vendor=2020 Product=0112 Version=0001\nN: Name=\"Xbox Wireless Controller\"\nH: Handlers=event9\nB: KEY=7fff000000000000 0 40000000 0 0"
        val reattaching = GyroPad(devices = { deviceText }, reopenDelayMs = 15L) { current }
        try {
            assertTrue(reattaching.start(GyroPad.BTN_TL2))
            // Simulate AYN destroying the Xbox gamepad and creating the Odin Controller node.
            current = second
            deviceText = "I: Bus=0003 Vendor=2020 Product=0111 Version=0000\nN: Name=\"Odin Controller\"\nH: Handlers=event9\nB: KEY=7fff000000000000 0 40000000 0 0"
            first.close()
            // Wait for reader loop to reattach to the new Odin Controller node.
            val end = System.nanoTime() + 2_000_000_000
            while ((!reattaching.running || second.values[2] == 0) && System.nanoTime() < end) {
                second.event(InputRecord(InputRecord.EV_ABS, GyroPad.ABS_BRAKE, 20_000))
                reattaching.turn(Deflection(0.5f, 0f))
                Thread.sleep(10)
            }
            assertTrue("reattached to new Odin Controller and moved right stick: ${second.values}", second.values[2]!! > 16_000)
        } finally {
            reattaching.stop()
        }
    }

    @Test fun aGamepadThatGoesAwayEndsIt() {
        pad.start(null)
        kernel.broken = true
        assertFalse(pad.turn(Deflection(0.5f, 0f)))
        assertFalse(pad.running)
        pad.stop()
        assertFalse("no gamepad of AYN's, no gyroscope", GyroPad({ "" }) { kernel }.start(null))
    }

    @Test fun lifecycleRetriesWhenGamepadIsBrieflyAbsentDuringLayoutSwitch() {
        var attempts = 0
        var scheduled: (() -> Unit)? = null
        val lc = GyroLifecycle(
            startHelper = {},
            stopHelper = {},
            startFeed = {
                attempts++
                if (attempts < 2) "no gamepad to add the gyroscope to" else null
            },
            stopFeed = {},
            scheduleRetry = { scheduled = it },
        )
        val cfg = GyroConfig(GyroMode.WHILE_HELD, GyroHoldButton.L2)
        lc.onSettings(fi.voima.thor.power.store.PowerSettings(
            perGame = true,
            games = mapOf("com.example.fps" to fi.voima.thor.power.store.GameSettings("com.example.fps", gyro = cfg)),
        ))
        lc.onForegroundApp("com.example.fps")
        lc.onHelperStatus(fi.voima.thor.core.helper.HelperStatus.Up(1))
        assertEquals(1, attempts)
        assertTrue("retry should be scheduled after transient start failure", scheduled != null)
        scheduled!!.invoke()
        assertEquals(2, attempts)
    }

    @Test fun lifecycleStartsOnlyForConfiguredGameAndStopsOnLeaveOrScreenOff() {
        var helperHeld = 0
        var started = mutableListOf<GyroConfig>()
        var stopped = 0
        val lc = GyroLifecycle(
            startHelper = { helperHeld++ },
            stopHelper = { helperHeld-- },
            startFeed = { started += it; null },
            stopFeed = { stopped++ },
        )
        val cfg = GyroConfig(GyroMode.WHILE_HELD, GyroHoldButton.L2, sensitivity = 6, invertY = true)
        lc.onSettings(fi.voima.thor.power.store.PowerSettings(
            perGame = true,
            games = mapOf("com.example.fps" to fi.voima.thor.power.store.GameSettings("com.example.fps", gyro = cfg)),
        ))

        // Another app in front: nothing starts.
        lc.onForegroundApp("com.example.other")
        assertEquals(0, helperHeld)
        assertTrue(started.isEmpty())

        // Configured game enters foreground: requests helper, starts feed when helper is Up.
        lc.onForegroundApp("com.example.fps")
        assertEquals(1, helperHeld)
        assertTrue(started.isEmpty())
        lc.onHelperStatus(fi.voima.thor.core.helper.HelperStatus.Up(1))
        assertEquals(listOf(cfg), started)

        // Screen off stops feed and releases helper.
        lc.onScreen(false)
        assertEquals(1, stopped)
        assertEquals(0, helperHeld)

        // Screen back on restarts cleanly.
        lc.onScreen(true)
        assertEquals(1, helperHeld)
        assertEquals(2, started.size)

        // Leaving game stops feed and releases helper.
        lc.onForegroundApp(null)
        assertEquals(2, stopped)
        assertEquals(0, helperHeld)
    }
}
