package fi.voima.thor.panel.service

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.OnLineage
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootException
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.dual.ShortcutActions
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.PanelIds
import fi.voima.thor.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.rules.ExternalResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** AYN's fan, performance and lighting services as LineageOS has them, behind `service call`. */
internal class FakeHal : ExternalResource(), RootTransport {
    val calls = CopyOnWriteArrayList<String>()
    val fanCalls get() = calls.filter { "IFan" in it }.map { it.substringAfter("default ") }
    @Volatile var fanMode = 0
    @Volatile var fanSpeed = 10
    @Volatile var performance = 1
    @Volatile var lightsOn = 1
    /** Effect, colour and brightness of each stick. */
    val sticks = arrayOf(listOf(1, 0xff0000, 60), listOf(1, 0xff0000, 60))
    @Volatile var broken = false
    @Volatile var hold: CountDownLatch? = null
    private var own: RootTransport? = null

    override fun before() {
        own = RootClient.shared.transport
        RootClient.shared.transport = this
    }

    override fun after() {
        RootClient.shared.transport = own!!
    }

    private fun reply(vararg words: Int) = "Result: Parcel(${(listOf(0) + words.toList()).joinToString(" ") { "%08x".format(it) }}   '........')\n".toByteArray()

    override fun call(command: String): ByteArray {
        hold?.await(5, TimeUnit.SECONDS)
        calls += command
        if (broken) throw RootException("su exited 13")
        val words = command.split(" ")
        val transaction = words[3].toInt()
        val args = words.drop(4).filterIndexed { i, _ -> i % 2 == 1 }.map { it.toInt() }
        return when {
            "IPerformance" in command -> if (transaction == 1) reply(performance) else reply().also { performance = args[0] }
            "IFan" in command -> when (transaction) {
                1 -> reply(fanMode)
                2 -> reply().also { fanMode = args[0] }
                5 -> reply(fanSpeed)
                else -> reply().also { fanSpeed = args[0] }
            }
            else -> when (transaction) {
                2 -> reply(lightsOn)
                3 -> reply().also { lightsOn = args[0] }
                4 -> reply(1, 16, *sticks[args[0]].toIntArray())
                else -> reply().also { sticks[args[0]] = args.drop(3) }
            }
        }
    }
}

/** The panel's fan, performance and lights on LineageOS. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThorOsControlsTest {
    @get:Rule(order = 0) val onLineage = OnLineage()
    @get:Rule(order = 1) internal val hal = FakeHal()
    @get:Rule(order = 2) val scopes = object : ExternalResource() {
        override fun after() = scope.cancel()
    }
    private val scope = CoroutineScope(SupervisorJob())
    private val errors = CopyOnWriteArrayList<String>()
    private val power = ThorOsPowerControls(scope, errors::add)
    private val lights = ThorOsLights(scope)

    @Test fun aFixedFanNeverGoesBelowAynsLowest() {
        power.setFanMode(6)
        waitUntil("the fixed speed") { power.fanMode.value == 6 }
        val fan = hal.fanCalls
        assertTrue("the speed left there is lifted before it counts: $fan", fan.indexOf("6 i32 35") in 0 until fan.indexOf("2 i32 5"))
        power.setCustomFanSpeed(0, false)
        waitUntil("the lowest speed") { hal.fanCalls.count { it == "6 i32 35" } == 2 }
        assertEquals(35, hal.fanSpeed)
        assertTrue("no Off", power.fanOptions.none { it.id == 0 } && power.fanOptions.all { it.thorsOwn })
    }

    @Test fun aDragOnlySendsTheNewestStep() {
        val gate = CountDownLatch(1)
        hal.hold = gate
        for (percent in 41..80) power.setCustomFanSpeed(percent, true)
        for (percent in 41..80) lights.setBrightness(percent)
        assertEquals(80, power.fanSpeed.value)
        assertEquals(80, lights.state.value.brightness)
        gate.countDown()
        waitUntil("the last step") { hal.fanSpeed == 80 && hal.sticks.all { it[2] == 80 } }
        assertTrue(hal.fanCalls.count { it.startsWith("6 ") } <= 2)
        assertTrue(hal.calls.count { "ILighting" in it && "default 5 " in it } <= 4)
    }

    /** A stock Thor's backup, with Auto (4) and Performance (5) unticked under "In the panel's Fan menu". */
    @Test fun theFanMenuOfAStockThorTakesNoModesAway() {
        val runtime = PanelRuntime.get(ApplicationProvider.getApplicationContext<Application>())
        runtime.fanMenu = setOf(1, 6, 7, 8)
        PowerPanelContract.install(power)
        try {
            waitUntil("the modes of LineageOS", between = { shadowOf(Looper.getMainLooper()).idle() }) { runtime.uiState.value.fanOptions.map { it.id } == listOf(7, 1, 4, 5, 6) }
        } finally {
            PowerPanelContract.uninstall(power)
            runtime.prefs.remove(PanelPrefs.KEY_FAN_MENU)
        }
    }

    @Test fun eachModeIsReadBack() {
        for (mode in listOf(1, 4, 5, 7)) {
            power.setFanMode(mode)
            waitUntil("fan $mode") { power.fanMode.value == mode }
        }
        power.setPerformanceMode(2)
        waitUntil("performance") { power.performanceMode.value == 2 }
        assertEquals(emptyList<String>(), errors.toList())
    }

    /** The ROM's service has three modes of its own, whatever number it is sent. */
    @Test fun noneOfVoimathorsOwnModesReachesTheRom() {
        assertEquals(listOf(0, 1, 2), power.performanceOptions.map { it.id })
        PowerMode.entries.map(PanelIds::modeId).filter { it > 2 }.forEach(power::setPerformanceMode)
        power.setPerformanceMode(2)
        waitUntil("the ROM's own") { power.performanceMode.value == 2 }
        assertEquals(listOf("2 i32 2"), hal.calls.filter { "IPerformance" in it && " i32 " in it }.map { it.substringAfter("default ") })
    }

    @Test fun aRefusedChangeSaysSoAndIsNotShown() {
        hal.broken = true
        val said = CopyOnWriteArrayList<String>()
        scope.launch(Dispatchers.Unconfined) { lights.messages.collect { said += it } }
        power.setFanMode(5)
        lights.setSticks(true)
        waitUntil("both messages") { errors.size == 1 && said.size == 1 }
        assertEquals("Couldn't change fan mode", errors.single())
        assertEquals(-1, power.fanMode.value)
        assertEquals(Sticks.OFF, lights.state.value.sticks)
    }

    @Test fun aRefusedDragGoesBackToTheLastReading() {
        hal.fanSpeed = 45
        for (stick in 0..1) hal.sticks[stick] = listOf(1, 0xff0000, 40)
        power.refreshPanel()
        lights.refresh()
        waitUntil("the readings") { power.fanSpeed.value == 45 && lights.state.value.brightness == 40 }
        hal.broken = true
        val said = CopyOnWriteArrayList<String>()
        scope.launch(Dispatchers.Unconfined) { lights.messages.collect { said += it } }
        power.setCustomFanSpeed(90, false)
        lights.setBrightness(90)
        waitUntil("both messages") { errors.size == 1 && said.size == 1 }
        assertEquals(45, power.fanSpeed.value)
        assertEquals(40, lights.state.value.brightness)
    }

    @Test fun twoRefusedPressesShowWhatWasSetBeforeBoth() {
        lights.refresh()
        waitUntil("the reading") { lights.state.value.sticks == Sticks.BOTH }
        hal.broken = true
        val said = CopyOnWriteArrayList<String>()
        scope.launch(Dispatchers.Unconfined) { lights.messages.collect { said += it } }
        val gate = CountDownLatch(1)
        hal.hold = gate
        lights.setSticks(false)
        lights.pick(0x00ff00.toString())
        gate.countDown()
        waitUntil("both messages") { said.size == 2 }
        assertEquals(Sticks.BOTH, lights.state.value.sticks)
        assertEquals(0xff0000.toString(), lights.state.value.selectedId)
    }

    /** Mode 4 runs a curve of points another app left there; 8 was once its number in the panel. */
    @Test fun aFanCurveFromElsewhereStaysUntilAModeIsPicked() {
        hal.fanMode = 4
        power.setFanMode(8)
        power.refreshPanel()
        waitUntil("the reading") { "5" in hal.fanCalls }
        assertTrue("nothing is written: ${hal.fanCalls}", hal.fanCalls.none { "i32" in it })
        assertEquals(-1, power.fanMode.value)
        val said = CopyOnWriteArrayList<String>()
        power.readAndStep(ofFan = true) { said += it }
        waitUntil("the next mode") { said.isNotEmpty() }
        assertEquals("Auto", said.single())
        assertEquals(0, hal.fanMode)
    }

    @Test fun aColourAndTheSwitchReachBothSticks() {
        lights.refresh()
        waitUntil("the first reading") { lights.state.value.selectedId == 0xff0000.toString() }
        lights.pick(0x00ff00.toString())
        waitUntil("green") { hal.sticks.all { it == listOf(1, 0x00ff00, 60) } }
        lights.setSticks(false)
        waitUntil("off") { hal.lightsOn == 0 }
    }

    /** The panel was never opened, or the ROM's own app changed something since. */
    @Test fun aShortcutStartsFromWhatIsSetAndNotFromTheLastReading() {
        PowerPanelContract.install(power)
        LightsPanelContract.install(lights)
        try {
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            val said = CopyOnWriteArrayList<String>()
            scope.launch(Dispatchers.Unconfined) { PanelRuntime.get(ctx).toasts.collect { said += it } }
            fun press(action: ShortcutAction, says: String) {
                said.clear()
                ShortcutActions.run(ctx, ShortcutPick(action))
                waitUntil("$action: $says") { said.lastOrNull() == says }
            }
            hal.fanMode = 3
            hal.performance = 0
            press(ShortcutAction.LIGHTS, "Stick Lights: off")
            press(ShortcutAction.FAN, "Custom")
            press(ShortcutAction.POWER_MODE, "Balanced")
            assertEquals(listOf(0, 5, 1), listOf(hal.lightsOn, hal.fanMode, hal.performance))
            assertEquals("no other mode on the way", listOf("2 i32 5"), hal.fanCalls.filter { it.startsWith("2 ") })

            hal.lightsOn = 1
            hal.fanMode = 1
            press(ShortcutAction.LIGHTS, "Stick Lights: off")
            press(ShortcutAction.FAN, "Balanced")
            press(ShortcutAction.POWER_MODE, "Performance")
            assertEquals(listOf(0, 2, 2), listOf(hal.lightsOn, hal.fanMode, hal.performance))
            assertEquals(emptyList<String>(), errors.toList())
        } finally {
            PowerPanelContract.uninstall(power)
            LightsPanelContract.uninstall(lights)
        }
    }

    @Test fun twoQuickShortcutsAreTwoSteps() {
        val said = CopyOnWriteArrayList<Any>()
        repeat(2) { lights.toggleSticks { said += it } }
        repeat(2) { power.readAndStep(ofFan = true) { said += it } }
        waitUntil("all four") { said.size == 4 }
        assertEquals(listOf(false, true), said.filterIsInstance<Boolean>())
        assertEquals(listOf("Quiet Mode", "Balanced"), said.filterIsInstance<String>())
    }

    @Test fun aShortcutWithoutRootChangesNothingAndSaysSo() {
        hal.broken = true
        val said = CopyOnWriteArrayList<String>()
        scope.launch(Dispatchers.Unconfined) { lights.messages.collect { said += it } }
        power.readAndStep(ofFan = true) { said += it }
        lights.toggleSticks { said += "$it" }
        waitUntil("both messages") { errors.size == 1 && said.size == 1 }
        assertEquals("Couldn't change fan mode", errors.single())
        assertTrue(hal.calls.none { "default 2 i32" in it || "default 3 i32" in it })
    }

    /** Never created as LineageOS here: that would ask this computer's own su. */
    @Test fun aStockThorHasNoneOfThem() {
        ShadowBuild.setModel("AYN Thor")
        val service = Robolectric.buildService(ThorPanelService::class.java).create()
        try {
            for (name in listOf("thorOsButton", "thorOsPower", "thorOsLights")) {
                val field = ThorPanelService::class.java.getDeclaredField(name).apply { isAccessible = true }
                assertNull(name, field.get(service.get()))
            }
            assertFalse(PowerPanelContract.delegate is ThorOsPowerControls)
            assertFalse(LightsPanelContract.delegate is ThorOsLights)
        } finally {
            service.destroy()
        }
    }
}
