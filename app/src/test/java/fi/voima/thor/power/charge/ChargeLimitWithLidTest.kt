package fi.voima.thor.power.charge

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.sleep.CycleRecord
import fi.voima.thor.sleep.FakeClock
import fi.voima.thor.sleep.Item
import fi.voima.thor.sleep.LidGuard
import fi.voima.thor.sleep.MemoryStore
import fi.voima.thor.sleep.SleepKey
import fi.voima.thor.sleep.SleepLog
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.Switch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

/**
 * The real charge limit and the real lid guard on one Direct Power Supply, in random order. Every write is done before
 * the next event, except that the charger can go out while the lid is turning Direct Power Supply off.
 */
@RunWith(RobolectricTestRunner::class)
class ChargeLimitWithLidTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private inner class Rig {
        var directPower = false
        private var plugged = false
        private var level = 60
        private var closed = false
        private var duringLidWrite: (() -> Unit)? = null
        private val queue = ArrayDeque<() -> Unit>()
        private val store = MemoryStore()
        private val separation = object : Switch {
            override fun read() = directPower
            override fun set(on: Boolean): Boolean {
                val meanwhile = duringLidWrite
                duringLidWrite = null
                meanwhile?.invoke()
                directPower = on
                return true
            }
        }
        private lateinit var limiter: ChargeLimiter
        private lateinit var guard: LidGuard

        init {
            context.getSharedPreferences(ChargeLimiter.FILE, Context.MODE_PRIVATE).edit().clear().commit()
            startProcess()
        }

        private fun startProcess() {
            val record = CycleRecord(store)
            limiter = ChargeLimiter(
                app = context,
                enqueueWrite = { queue.addLast(it) },
                writeSeparation = { directPower = it },
                showCap = {},
                readVendor80 = { false },
                writeVendor80 = {},
                readDirectPower = { directPower },
                isSeparationOn = { directPower },
                readBatterySticky = { battery() },
                lidHoldsOff = { Item.CHARGING_SEPARATION in record.state.changes },
                interrupted = { false },
                replacedPowerLevel = { 0 },
                tellHelper = { _, _ -> true },
                supported = true,
            )
            guard = LidGuard(
                { SleepSettings(enabled = true, lidCharge = true) }, record, separation, SleepKey { true }, FakeClock(),
                SleepLog { _, _ -> }, {}, onSeparationRestored = { limiter.onLidSeparationRestored() },
                limitHoldsSeparation = { limiter.holdsDirectPower },
            )
            limiter.start()
            guard.start(closed, docked = false, awake = false)
        }

        private fun battery() = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_LEVEL, level)
            putExtra(BatteryManager.EXTRA_PLUGGED, if (plugged) BatteryManager.BATTERY_PLUGGED_AC else 0)
        }

        private fun drain() {
            while (queue.isNotEmpty()) queue.removeFirst().invoke()
        }

        /** With the limit off nothing listens to the battery. */
        private fun reading() {
            if (limiter.cap.value != ChargeCap.OFF) limiter.onBattery(battery())
            drain()
        }

        private fun lid(close: Boolean) {
            closed = close
            guard.lidChanged(close)
            drain()
        }

        private fun charger(on: Boolean) {
            plugged = on
            reading()
        }

        /** Does one random thing and says what. */
        fun step(random: Random, levels: List<Int>): String = when (random.nextInt(7)) {
            0 -> { lid(!closed); "closed $closed" }
            1 -> { charger(!plugged); "charger $plugged" }
            2 -> { level = levels.random(random); reading(); "level $level" }
            3 -> {
                val cap = ChargeCap.entries.random(random)
                limiter.setCap(cap)
                drain()
                "limit $cap"
            }
            4 -> { startProcess(); drain(); "restart" }
            5 -> if (!directPower) "nothing" else {
                directPower = false
                reading()
                directPower = true
                "off and on by hand"
            }
            else -> if (closed || !plugged) "nothing" else {
                duringLidWrite = { charger(false) }
                lid(true)
                duringLidWrite = null
                "closed and unplugged at once"
            }
        }

        /** Plugged in and charged from 60 % to 80 % with a limit of 80 %. */
        fun chargeToTheLimit() {
            limiter.setCap(ChargeCap.P80)
            charger(true)
            level = 80
            reading()
        }

        fun close() = lid(true)

        fun openAndUnplug() {
            lid(false)
            charger(false)
        }
    }

    /** The orders after which Direct Power Supply isn't [expected], with the lid open and the charger out. */
    private fun wrongOrders(seed: Int, turnedOnByHand: Boolean, levels: List<Int>, expected: Boolean): List<String> {
        val random = Random(seed)
        return (1..500).mapNotNull {
            val rig = Rig()
            rig.directPower = turnedOnByHand
            val order = List(12) { rig.step(random, levels) }
            rig.openAndUnplug()
            order.joinToString().takeIf { rig.directPower != expected }
        }
    }

    @Test fun closingTheLidAtTheLimitDoesNotChargePastIt() {
        val rig = Rig()
        rig.chargeToTheLimit()
        rig.close()
        assertEquals(true, rig.directPower)
        rig.openAndUnplug()
        assertEquals(false, rig.directPower)
    }

    @Test fun whatTheLimitTurnedOnNeverStaysOn() {
        assertEquals(emptyList<String>(), wrongOrders(1, turnedOnByHand = false, listOf(60, 70, 75, 80, 85, 90), expected = false))
    }

    @Test fun whatThePlayerTurnedOnStaysOnAtAnyLevel() {
        assertEquals(emptyList<String>(), wrongOrders(2, turnedOnByHand = true, listOf(20, 60, 70, 75, 80, 85, 90), expected = true))
    }

    /** Reached asleep, the limit only stands in for what the lid paused. */
    @Test fun unpluggingAfterTheLidOpenedAtTheLimitKeepsWhatThePlayerTurnedOn() {
        val rig = Rig()
        rig.directPower = true
        rig.close()
        assertEquals("paused below the limit", false, rig.directPower)
        rig.chargeToTheLimit()
        assertEquals("the limit wins over the lid", true, rig.directPower)
        rig.openAndUnplug()
        assertEquals(true, rig.directPower)
    }
}
