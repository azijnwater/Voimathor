package fi.voima.thor.power.charge

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.PrivilegedControlBackend
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.ThorPlatformGateway
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.sleep.CycleRecord
import fi.voima.thor.sleep.DeviceControls
import fi.voima.thor.sleep.FakeClock
import fi.voima.thor.sleep.Item
import fi.voima.thor.sleep.LidGuard
import fi.voima.thor.sleep.MemoryStore
import fi.voima.thor.sleep.SleepKey
import fi.voima.thor.sleep.SleepLog
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.Switch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import java.lang.reflect.Proxy
import kotlin.random.Random

/**
 * The charge limit, the lid guard and the panel's controls on a Thor whose firmware does what was measured on 492: 1 s after
 * the screen goes off AYN lets the battery charge again and leaves the setting, and only a change of the setting is acted on.
 */
@RunWith(RobolectricTestRunner::class)
class DirectPowerWithTheScreenOffTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("unexpected ${m.name}") } as T

    private class Task(val atMs: Long, val run: () -> Unit)

    private inner class Rig(private val lidCharge: Boolean = false) {
        private var nowMs = 0L
        private var uptimeMs = 0L
        private var limitLockMs = 0L
        private var lookLockMs = 0L
        private val vendorTasks = mutableListOf<Task>()
        private var laterTasks = mutableListOf<Task>()
        private var writes = ArrayDeque<() -> Unit>()
        private var closed = false
        var screenOn = true
        var plugged = true
        var level = 60
        var rootGone = false
        /** The panel's writer waits, as for root while Sleep has much to do. */
        var writerWaits = false
        /** AYN's app doesn't act on the setting any more. */
        var vendorDeaf = false
        /** Charging is allowed, but nothing flows: a weak charger or a hot battery. */
        var noCurrent = false

        val settings = mutableMapOf(ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT to 1)
        val directPower: Boolean get() = settings[ThorSystemControls.KEY_IS_CHARGING_SEPARATION] == 1
        val powerLevel: Int? get() = settings[ThorSystemControls.KEY_CHARGING_LIMIT_POWER_LIMIT]
        var switchedOff = 0
        private var usbChargeNow = true
        private var chargedMs = 0L
        val charges: Boolean get() = plugged && usbChargeNow && !noCurrent && level < 100
        val awake: Boolean get() = screenOn || nowMs < maxOf(limitLockMs, lookLockMs)
        val looks: Boolean get() = nowMs < lookLockMs

        private val prefs = context.getSharedPreferences("panel_test", Context.MODE_PRIVATE).let { store ->
            store.edit().clear().commit()
            PanelPrefs(ceProvider = { store }, deProvider = { store }, isUserUnlocked = { true })
        }
        val interrupted: Boolean get() = prefs.chargingSeparationInterrupted
        lateinit var controls: ThorSystemControls
        lateinit var limiter: ChargeLimiter
        private lateinit var guard: LidGuard
        private val lidStore = MemoryStore()

        /** Happens once, while the panel's writer is writing the setting. */
        var duringWrite: (() -> Unit)? = null
        private var draining = false

        private fun put(key: String, value: Int): Boolean {
            if (draining && key == ThorSystemControls.KEY_IS_CHARGING_SEPARATION) duringWrite?.also { duringWrite = null }?.invoke()
            if (rootGone) return false
            if (settings.put(key, value) == value || key != ThorSystemControls.KEY_IS_CHARGING_SEPARATION) return true
            if (value == 0) switchedOff++
            if (!vendorDeaf) usbChargeNow = value == 0
            return true
        }

        private val platform = object : ThorPlatformGateway by unused() {
            override fun getIntSetting(namespace: SettingsNamespace, key: String, defaultValue: Int) = settings[key] ?: defaultValue
            override fun putIntSettingDirect(namespace: SettingsNamespace, key: String, value: Int) = put(key, value)
            override fun getSystemPropertyReflection(key: String): String? = null
        }
        private val backend = object : PrivilegedControlBackend by unused() {
            override fun putSetting(namespace: SettingsNamespace, key: String, value: String) = false
        }

        init {
            context.getSharedPreferences(ChargeLimiter.FILE, Context.MODE_PRIVATE).edit().clear().commit()
            startProcess()
        }

        private fun startProcess() {
            writes = ArrayDeque()
            laterTasks = mutableListOf()
            limitLockMs = 0L
            lookLockMs = 0L
            val queue = writes
            val tasks = laterTasks
            val record = CycleRecord(lidStore)
            controls = ThorSystemControls(platform, backend, prefs, clockMs = { nowMs })
            controls.refreshThorSettings()
            val effective = { directPower || prefs.chargingSeparationInterrupted }
            limiter = ChargeLimiter(
                app = context,
                enqueueWrite = { queue.addLast(it) },
                writeSeparation = { controls.setChargingSeparation(it) },
                showCap = {},
                readVendor80 = { false },
                writeVendor80 = {},
                readDirectPower = effective,
                isSeparationOn = effective,
                readBatterySticky = { battery() },
                lidHoldsOff = { Item.CHARGING_SEPARATION in record.state.changes },
                screenOn = { screenOn },
                stayAwake = { limitLockMs = nowMs + it },
                stayAwakeToLook = { lookLockMs = nowMs + it },
                later = { ms, step -> tasks += Task(uptimeMs + ms, step) },
                batteryCharges = { charges },
                interrupted = { prefs.chargingSeparationInterrupted },
                interrupt = { controls.interruptChargingSeparation() },
                resume = { controls.resumeChargingSeparation(it) },
                clockMs = { nowMs },
                replacedPowerLevel = { 0 },
                tellHelper = { _, _ -> true },
                supported = true,
            )
            val separation = object : Switch {
                override fun read() = effective()
                override fun set(on: Boolean) = put(ThorSystemControls.KEY_IS_CHARGING_SEPARATION, if (on) 1 else 0)
            }
            guard = LidGuard(
                { SleepSettings(enabled = true, lidCharge = lidCharge) }, record, separation, SleepKey { true }, FakeClock(),
                SleepLog { _, _ -> }, {}, onSeparationRestored = { limiter.onLidSeparationRestored() },
                limitHoldsSeparation = { limiter.holdsDirectPower },
            )
            limiter.start()
            guard.start(closed, docked = false, awake = screenOn)
            drain()
        }

        fun restart() = startProcess()

        private fun battery() = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_LEVEL, level)
            putExtra(BatteryManager.EXTRA_PLUGGED, if (plugged) BatteryManager.BATTERY_PLUGGED_AC else 0)
        }

        private fun drain() {
            if (draining) return
            draining = true
            while (!writerWaits && writes.isNotEmpty()) writes.removeFirst().invoke()
            draining = false
        }

        fun reading() {
            if (limiter.cap.value != ChargeCap.OFF) limiter.onBattery(battery())
            drain()
        }

        fun limit(cap: ChargeCap) {
            limiter.setCap(cap)
            drain()
        }

        fun tile(on: Boolean) = assertTrue(controls.setChargingSeparation(on))

        /** Needs no root of Voimathor's. */
        fun quickSettings(on: Boolean) {
            settings[ThorSystemControls.KEY_IS_CHARGING_SEPARATION] = if (on) 1 else 0
            usbChargeNow = !on
            limiter.onSeparationChanged()
            drain()
        }

        /** Half a second at a time. Asleep the time of [ChargeLimiter]'s own steps stands still, and no reading comes. */
        fun pass(ms: Long) = repeat((ms / 500).toInt()) {
            nowMs += 500
            vendorTasks.filter { it.atMs <= nowMs }.forEach { vendorTasks -= it; it.run() }
            if (awake) {
                uptimeMs += 500
                val due = laterTasks.filter { it.atMs <= uptimeMs }
                laterTasks.removeAll(due)
                due.forEach { it.run() }
                drain()
            }
            if (charges) chargedMs += 500
            if (chargedMs >= 90_000L) {
                chargedMs = 0L
                level++
                if (awake) reading()
            }
            controls.refreshThorSettings()
        }

        fun screen(on: Boolean) {
            screenOn = on
            vendorTasks.clear()
            if (on) usbChargeNow = !directPower else vendorTasks += Task(nowMs + 1_000L) { usbChargeNow = true }
            limiter.holdWithTheScreenOff()
            drain()
        }

        fun charger(plugIn: Boolean) {
            plugged = plugIn
            if (plugIn) limiter.holdWithTheScreenOff(pluggedIn = true)
            reading()
        }

        fun lid(close: Boolean) {
            closed = close
            guard.lidChanged(close)
            drain()
        }

        /** Until the setting is off in between. */
        fun waitForOff() {
            repeat(40) { if (!interrupted) pass(500) }
            assertTrue("never off in between", interrupted && !directPower)
        }

        fun chargeTo(cap: ChargeCap) {
            limit(cap)
            level = cap.percent!!
            reading()
            assertTrue(directPower)
            assertFalse(charges)
            pass(2_000)
            reading()
        }
    }

    private fun Rig.assertHeld(level: Int) {
        assertEquals("the level", level, this.level)
        assertFalse("charges", charges)
        assertTrue("the setting", directPower)
        assertFalse(interrupted)
        assertFalse("the processor may sleep", awake)
    }

    @Test fun everyLimitReachedWithTheScreenOnHoldsAfterItGoesOff() {
        for (lidCharge in listOf(false, true)) for (cap in ChargeCap.entries - ChargeCap.OFF) {
            val rig = Rig(lidCharge)
            rig.chargeTo(cap)
            if (lidCharge) rig.lid(close = true)
            rig.screen(on = false)
            rig.pass(3_600_000)
            rig.assertHeld(cap.percent!!)
            assertEquals(1, rig.switchedOff)
        }
    }

    @Test fun whatThePlayerTurnedOnHoldsWithoutALimitToo() {
        val rig = Rig()
        rig.tile(on = true)
        rig.screen(on = false)
        rig.pass(3_600_000)
        rig.assertHeld(60)
        rig.screen(on = true)
        rig.charger(plugIn = false)
        rig.pass(10_000)
        assertTrue("it is the player's", rig.directPower)
    }

    /** The release 5 % below the limit failed, and the screen goes off before a reading makes up for it. */
    @Test fun aReleaseThatFailedLetsTheBatteryChargeAsleepUpToTheLimit() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P80)
        rig.level = 75
        rig.rootGone = true
        rig.reading()
        rig.rootGone = false
        assertTrue(rig.directPower)
        rig.level = 40
        rig.screen(on = false)
        rig.pass(1_800_000)
        assertTrue("half an hour asleep on the charger: ${rig.level} %", rig.level > 55)
        assertEquals("the player's level is back", 1, rig.powerLevel)
        rig.pass(3 * 3_600_000L)
        rig.assertHeld(80)
    }

    @Test fun aReleaseThatFailedWithTheLimitOffIsMadeUpForWhenTheScreenGoesOff() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P80)
        rig.rootGone = true
        rig.limit(ChargeCap.OFF)
        assertTrue(rig.directPower)
        rig.rootGone = false
        rig.screen(on = false)
        assertFalse(rig.directPower)
        rig.pass(3_600_000)
        assertEquals(100, rig.level)
        assertFalse(rig.awake)
    }

    /** Root is gone when the screen goes off at the limit, and the limit is turned off after that. */
    private fun turnedOffAndOnByThePlayer(rootIsBackFirst: Boolean) {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P70)
        rig.rootGone = true
        rig.screen(on = false)
        rig.pass(20_000)
        rig.screen(on = true)
        rig.limit(ChargeCap.OFF)
        rig.quickSettings(on = false)
        rig.pass(5_000)
        if (rootIsBackFirst) rig.rootGone = false
        rig.quickSettings(on = true)
        rig.pass(5_000)
        rig.rootGone = false
        rig.screen(on = false)
        rig.pass(60_000)
        rig.screen(on = true)
        assertTrue("the player's own", rig.directPower)
    }

    @Test fun thePlayersOwnStaysOnWhenRootComesBackAfterIt() = turnedOffAndOnByThePlayer(rootIsBackFirst = false)

    @Test fun thePlayersOwnStaysOnWhenRootCameBackBeforeIt() = turnedOffAndOnByThePlayer(rootIsBackFirst = true)

    /** A root call that hangs counts as failed after 8 s, as does each one after it, but it can still go through. */
    @Test fun turningItOffInBetweenThatLandsLateIsMadeUpFor() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P70)
        rig.rootGone = true
        rig.screen(on = false)
        rig.pass(20_000)
        rig.screen(on = true)
        // The late write looks the same to the limit.
        rig.quickSettings(on = false)
        rig.rootGone = false
        rig.reading()
        assertTrue(rig.directPower)
        assertFalse(rig.interrupted)
        assertFalse(rig.charges)
    }

    @Test fun whatTheClosedLidPausesCharges() {
        val rig = Rig(lidCharge = true)
        rig.tile(on = true)
        rig.lid(close = true)
        rig.screen(on = false)
        assertFalse(rig.looks)
        rig.pass(900_000)
        assertEquals(70, rig.level)
        assertFalse(rig.directPower)
    }

    @Test fun nothingHappensWithoutAChargerOrWithDirectPowerOff() {
        val off = Rig()
        off.screen(on = false)
        assertFalse(off.looks)
        val onBattery = Rig()
        onBattery.tile(on = true)
        onBattery.charger(plugIn = false)
        onBattery.screen(on = false)
        assertFalse(onBattery.looks)
        onBattery.pass(60_000)
        assertEquals(0, onBattery.switchedOff)
    }

    @Test fun currentThatOnlyFlowsLaterDoesNotChargePastTheLimit() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P70)
        rig.noCurrent = true
        rig.screen(on = false)
        rig.pass(60_000)
        assertFalse(rig.awake)
        rig.noCurrent = false
        rig.pass(3_600_000)
        rig.assertHeld(70)
        assertEquals(1, rig.switchedOff)
    }

    @Test fun aLimitReachedAsleepHolds() {
        val rig = Rig()
        rig.limit(ChargeCap.P70)
        rig.screen(on = false)
        rig.pass(3_600_000)
        rig.assertHeld(70)
        assertEquals(1, rig.switchedOff)
    }

    @Test fun aLimitReachedJustAfterTheScreenWentOffHolds() {
        val rig = Rig()
        rig.limit(ChargeCap.P70)
        rig.level = 70
        rig.screen(on = false)
        rig.pass(500)
        rig.reading()
        rig.pass(3_600_000)
        rig.assertHeld(70)
    }

    @Test fun aChargerThatGoesInAsleepDoesNotChargeWhatThePlayerTurnedOn() {
        val rig = Rig()
        rig.tile(on = true)
        rig.charger(plugIn = false)
        rig.screen(on = false)
        rig.pass(60_000)
        rig.charger(plugIn = true)
        rig.pass(3_600_000)
        rig.assertHeld(60)
    }

    @Test fun theMomentItIsOffIsNoChoiceOfThePlayer() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P70)
        assertEquals(0, rig.powerLevel)
        rig.screen(on = false)
        rig.waitForOff()
        rig.controls.refreshThorSettings()
        assertTrue("the tile", rig.controls.state.value.chargingSeparation)
        assertEquals("9 V stay", 0, rig.powerLevel)
        rig.reading()
        assertTrue(rig.limiter.holdsDirectPower)
        rig.pass(60_000)
        rig.assertHeld(70)
        rig.screen(on = true)
        rig.charger(plugIn = false)
        assertFalse(rig.directPower)
        assertEquals("the player's level comes back", 1, rig.powerLevel)
    }

    @Test fun theScreenGoingOnInBetweenTurnsItOnAtOnce() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P70)
        rig.screen(on = false)
        rig.waitForOff()
        rig.screen(on = true)
        assertTrue(rig.directPower)
        assertFalse(rig.interrupted)
        rig.pass(60_000)
        assertFalse(rig.charges)
        assertEquals(1, rig.switchedOff)
    }

    @Test fun thePlayersPressInBetweenCounts() {
        val rig = Rig()
        rig.tile(on = true)
        rig.screen(on = false)
        rig.waitForOff()
        rig.tile(on = false)
        rig.pass(60_000)
        assertFalse(rig.directPower)
        assertFalse(rig.interrupted)
        assertEquals(1, rig.powerLevel)
    }

    @Test fun unpluggedInBetweenIsReleasedOnlyWhenTheLimitTurnedItOn() {
        for (limited in listOf(true, false)) {
            val rig = Rig()
            if (limited) rig.chargeTo(ChargeCap.P70) else rig.tile(on = true)
            rig.screen(on = false)
            rig.waitForOff()
            rig.charger(plugIn = false)
            rig.pass(60_000)
            assertEquals(!limited, rig.directPower)
            assertFalse(rig.interrupted)
            assertEquals(if (limited) 1 else 0, rig.powerLevel)
        }
    }

    @Test fun aLimitThatEndsOrGoesUpInBetweenLetsTheBatteryCharge() {
        for (next in listOf(ChargeCap.OFF, ChargeCap.P90)) {
            val rig = Rig()
            rig.chargeTo(ChargeCap.P70)
            rig.screen(on = false)
            rig.waitForOff()
            rig.limit(next)
            rig.pass(60_000)
            assertFalse(rig.directPower)
            assertTrue(rig.charges)
            assertFalse(rig.interrupted)
        }
    }

    @Test fun theLidClosingInBetweenPausesIt() {
        val rig = Rig(lidCharge = true)
        rig.tile(on = true)
        rig.screen(on = false)
        rig.waitForOff()
        rig.lid(close = true)
        rig.pass(60_000)
        assertFalse(rig.directPower)
        assertTrue(rig.charges)
        rig.lid(close = false)
        assertTrue(rig.directPower)
    }

    @Test fun twoScreenOffsInARowAreHandledOnce() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P70)
        rig.screen(on = false)
        rig.pass(2_000)
        rig.screen(on = true)
        rig.pass(500)
        rig.screen(on = false)
        rig.pass(3_600_000)
        rig.assertHeld(70)
        assertEquals(1, rig.switchedOff)
    }

    @Test fun aRestartWithTheScreenOffHoldsAgain() {
        for (inBetween in listOf(true, false)) for (limited in listOf(true, false)) {
            val rig = Rig()
            if (limited) rig.chargeTo(ChargeCap.P70) else rig.tile(on = true)
            rig.screen(on = false)
            if (inBetween) rig.waitForOff() else rig.pass(2_000)
            rig.restart()
            rig.pass(3_600_000)
            rig.assertHeld(if (limited) 70 else 60)
        }
    }

    @Test fun unpluggedWhileVoimathorWasGoneInBetweenIsReleased() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P70)
        rig.screen(on = false)
        rig.waitForOff()
        rig.plugged = false
        rig.restart()
        rig.pass(60_000)
        assertFalse(rig.directPower)
        assertFalse(rig.interrupted)
    }

    @Test fun rootThatIsGoneInBetweenIsMadeUpFor() {
        val limited = Rig()
        limited.chargeTo(ChargeCap.P70)
        limited.screen(on = false)
        limited.waitForOff()
        limited.rootGone = true
        limited.pass(200_000)
        assertFalse(limited.directPower)
        assertTrue("awake for the next reading", limited.awake)
        limited.rootGone = false
        limited.pass(200_000)
        assertTrue(limited.directPower)
        assertFalse(limited.interrupted)
        assertFalse(limited.charges)

        val players = Rig()
        players.tile(on = true)
        players.screen(on = false)
        players.waitForOff()
        players.rootGone = true
        players.pass(200_000)
        assertFalse("no limit, so nothing keeps it awake", players.awake)
        players.rootGone = false
        players.screen(on = true)
        assertTrue(players.directPower)
        assertFalse(players.interrupted)
    }

    @Test fun aWriterThatWaitsLongInBetweenLeavesNothingOff() {
        val rig = Rig()
        rig.tile(on = true)
        rig.screen(on = false)
        rig.waitForOff()
        rig.writerWaits = true
        rig.pass(60_000)
        rig.writerWaits = false
        rig.pass(3_600_000)
        rig.assertHeld(60)
    }

    @Test fun aWriterThatWaitsLongBeforeItDoesNotLetTheBatteryCharge() {
        val rig = Rig()
        rig.tile(on = true)
        rig.screen(on = false)
        rig.writerWaits = true
        rig.pass(60_000)
        rig.writerWaits = false
        rig.pass(3_600_000)
        rig.assertHeld(60)
    }

    /** Without current nothing seems wrong, but once it flows the battery would charge past the limit. */
    @Test fun turningItOnAgainThatFailsWithoutCurrentIsMadeUpFor() {
        val rig = Rig()
        rig.chargeTo(ChargeCap.P70)
        rig.noCurrent = true
        rig.screen(on = false)
        rig.waitForOff()
        rig.rootGone = true
        rig.pass(3_000)
        rig.rootGone = false
        rig.pass(60_000)
        rig.noCurrent = false
        rig.pass(3_600_000)
        rig.assertHeld(70)
    }

    @Test fun afterAFewTriesItStopsAndSaysSo() {
        val rig = Rig()
        rig.tile(on = true)
        rig.vendorDeaf = true
        rig.screen(on = false)
        rig.pass(600_000)
        assertEquals(ChargeLimiter.MAX_TRIES, rig.switchedOff)
        assertTrue(rig.directPower)
        assertFalse(rig.interrupted)
        assertFalse(rig.awake)
        assertEquals(1, ShadowLog.getLogsForTag("VoimaCharge").size)
    }

    @Test fun inAnyOrderNothingStaysTurnedOffOrOn() {
        for (limited in listOf(true, false)) {
            val random = Random(303)
            val wrong = (1..400).mapNotNull {
                val rig = Rig(lidCharge = random.nextBoolean())
                if (limited) rig.chargeTo(ChargeCap.P70) else rig.tile(on = true)
                var lidClosed = false
                val order = List(14) {
                    val what = when (random.nextInt(6)) {
                        0, 1 -> { rig.screen(!rig.screenOn); "screen ${rig.screenOn}" }
                        2 -> { rig.charger(!rig.plugged); "charger ${rig.plugged}" }
                        3 -> { lidClosed = !lidClosed; rig.lid(lidClosed); "closed $lidClosed" }
                        4 -> if (random.nextInt(3) == 0) { rig.restart(); "restart" } else "nothing"
                        else -> "nothing"
                    }
                    val ms = random.nextInt(1, 16) * 500L
                    rig.pass(ms)
                    "$what, $ms ms"
                }.joinToString()
                rig.lid(close = false)
                rig.charger(plugIn = true)
                rig.screen(on = false)
                rig.pass(60_000)
                val held = rig.directPower && !rig.charges && !rig.interrupted
                rig.screen(on = true)
                rig.charger(plugIn = false)
                order.takeIf { !held || rig.interrupted || rig.directPower == limited }
            }
            assertEquals(emptyList<String>(), wrong)
        }
    }

    @Test fun theLidClosingWhileTheLimitTurnsItOffLeavesNothingOn() {
        for (letGo in listOf<(Rig) -> Unit>({ it.charger(plugIn = false) }, { it.limit(ChargeCap.OFF) })) {
            val rig = Rig(lidCharge = true)
            rig.chargeTo(ChargeCap.P70)
            rig.duringWrite = { rig.lid(close = true) }
            letGo(rig)
            rig.lid(close = false)
            rig.level = 40
            rig.charger(plugIn = true)
            assertFalse("the battery has to charge at 40 %", rig.directPower)
        }
    }

    @Test fun unpluggedWhileTheLimitTurnsItOnWhatTheLidPausedStaysThePlayers() {
        val rig = Rig(lidCharge = true)
        rig.tile(on = true)
        rig.lid(close = true)
        rig.level = 90
        rig.duringWrite = { rig.charger(plugIn = false) }
        rig.limit(ChargeCap.P80)
        assertFalse(rig.directPower)
        rig.lid(close = false)
        assertTrue("it is the player's", rig.directPower)
    }

    @Test fun theLidReadsItAsOnInBetween() {
        val separation = DeviceControls(context).chargingSeparationSwitch()
        Settings.System.putInt(context.contentResolver, "is_charging_separation", 0)
        assertEquals(false, separation.read())
        PanelRuntime.get(context).prefs.chargingSeparationInterrupted = true
        assertEquals(true, separation.read())
        PanelRuntime.get(context).prefs.chargingSeparationInterrupted = false
    }
}
