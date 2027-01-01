package fi.voima.thor.core

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.ProbedTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootException
import fi.voima.thor.core.root.SuTransport
import fi.voima.thor.panel.controls.MappingServiceBinder
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.root.DaemonProtocol
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.service.LongPressAction
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.service.resolveLongPressAction
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.screens.ownAction
import fi.voima.thor.update.UpdateState
import fi.voima.thor.update.Updater
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import java.io.File

/** What a Thor with LineageOS gets, and that nothing of it reaches a Thor with AYN's firmware. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LineageThorTest {
    @get:Rule val onLineage = OnLineage()
    private val ctx = ApplicationProvider.getApplicationContext<Application>()

    private fun onStock(name: String = "AYN Thor") {
        ShadowBuild.setModel(name)
        Thor.lineage = lazy { throw AssertionError("the build's name was read on a stock Thor") }
    }

    @Test fun aStockThorIsNeverTakenForOne() {
        for (name in listOf("AYN Thor", "AYN Thor Pro", "AYN Thor Max")) {
            onStock(name)
            assertFalse(name, Thor.isLineageThor)
            assertEquals(ThorModel.THOR, Thor.model())
            assertSame(DeviceProfile.THOR, Thor.profile)
            assertEquals("voima_panel_helper_v1", DaemonProtocol.SOCKET_NAME)
            assertSame(BinderTransport, RootClient.transportHere())
        }
    }

    @Test fun aStockThorKeepsEveryTileShortcutAndPage() {
        onStock()
        val firmware = VendorFirmware(ThorModel.THOR, { true }) { null }
        assertEquals(PanelTile.entries.toList(), PanelTile.entries.filter(firmware::offers))
        assertTrue(VendorFirmware.KEYS.all(firmware::has) && firmware.hasTouchSwitch() && firmware.hasLights())
        assertEquals(ShortcutAction.entries.filter { it.runs }.toSet(), ShortcutGroup.entries.flatMap { it.actions }.toSet())
        assertEquals(Dest.entries.toList(), Dest.shown)
        for (tile in PanelTile.entries) (resolveLongPressAction(tile) as? LongPressAction.OpenAppExtra)?.let { assertTrue(tile.key, it.offered) }
    }

    @Test fun theBuildsNameIsReadOnce() {
        var reads = 0
        Thor.lineage = lazy { reads++; true }
        repeat(5) { assertTrue(Thor.isLineageThor && Thor.supported()) }
        assertEquals(1, reads)
    }

    @Test fun anotherBuildOrRomIsNotOne() {
        Thor.lineage = lazyOf(false)
        assertFalse(Thor.supported())
        assertSame(DeviceProfile.UNKNOWN, Thor.profile)
        Thor.lineage = lazyOf(true)
        Thor.builtFor = ThorModel.LITE
        assertFalse(Thor.isLineageThor || Thor.supported())
    }

    @Test fun itsBottomScreenSocketAndRootAreItsOwn() {
        assertEquals(1, Thor.BOTTOM_DISPLAY)
        assertEquals("thor_os_voima_helper_v1", DaemonProtocol.SOCKET_NAME)
        assertTrue("root has to prove itself first", RootClient.transportHere() is ProbedTransport)
    }

    @Test fun noDriverFileAndNoneOfAynsKeysIsWritten() {
        for (path in listOf("/sys/class/kgsl/kgsl-3d0/max_pwrlevel", FanNodes.DUTY, "/sys/class/qcom-battery/input", "/sys/class/leds/red/brightness")) {
            assertFalse(path, HardwareGate.mayWrite(path))
            assertFalse(path, HardwareGate.mayRun("echo 1 > $path"))
        }
        assertFalse(HardwareGate.mayRun("settings put system is_charging_separation 1"))
        val firmware = VendorFirmware(ThorModel.THOR, { true }) { "1" }
        assertEquals(emptyList<String>(), VendorFirmware.KEYS.filter(firmware::has))
        assertFalse(firmware.hasChargingSwitch() || firmware.hasLights())
        assertFalse(PanelPrivilegedBridge(ctx).putSetting(SettingsNamespace.SYSTEM, FanPlans.KEY_MODE, "5"))
        for (command in listOf("service call vendor.ayn.hardware.handheld.IFan/default 1", "service call vendor.ayn.hardware.handheld.ILighting/default 2")) {
            assertTrue(command, HardwareGate.mayRun(command))
        }
    }

    @Test fun itsTilesAreTheOnesThatWork() {
        val firmware = VendorFirmware(ThorModel.THOR, { true }) { "1" }
        assertEquals(
            setOf(
                PanelTile.FOCUS_LOCK, PanelTile.TOUCH_LOCK, PanelTile.CONTROLLER_STYLE, PanelTile.CHARGING_SEPARATION, PanelTile.CHARGE_LIMIT_80,
                PanelTile.FORCE_LANDSCAPE, PanelTile.TRIGGER_MODE, PanelTile.GAMEPAD_MOUSE_MODE, PanelTile.KEY_MAPPER, PanelTile.KEEP_SCREEN_ON,
                PanelTile.PREVENT_ACCIDENTAL_HOME, PanelTile.MANAGE_SLEEP, PanelTile.ULTRA_BLACK,
            ),
            PanelTile.entries.filterNot(firmware::offers).toSet(),
        )
    }

    @Test fun shortcutsThatCantWorkAreNotOffered() {
        val offered = ShortcutGroup.entries.flatMap { it.actions }
        val missing = setOf(
            ShortcutAction.SWITCH_CONTROLS, ShortcutAction.ULTRA_BLACK, ShortcutAction.MANAGE_SLEEP,
            ShortcutAction.SAVE_CLIP, ShortcutAction.QUICK_MENU, ShortcutAction.OVERLAY,
        )
        assertEquals(missing, ShortcutAction.entries.filter { it.runs && it !in offered }.toSet())
        assertTrue(offered.containsAll(listOf(ShortcutAction.PANEL, ShortcutAction.FAN, ShortcutAction.LIGHTS, ShortcutAction.POWER_MODE, ShortcutAction.VOLUME_UP)))
    }

    @Test fun holdingATileLeadsToNoPageItDoesntHave() {
        assertEquals(listOf(Dest.HOME, Dest.BOTTOM_SCREEN, Dest.SHORTCUTS, Dest.CAPTURE, Dest.SYSTEM), Dest.shown)
        for (tile in listOf(PanelTile.AMBIENT_LIGHT, PanelTile.FAN_CONTROL, PanelTile.PERFORMANCE_MODE, PanelTile.REFRESH_RATE, PanelTile.SLEEP)) {
            assertFalse(tile.key, (resolveLongPressAction(tile) as LongPressAction.OpenAppExtra).offered)
        }
        assertTrue((resolveLongPressAction(PanelTile.THEME_MODE) as LongPressAction.OpenAppExtra).offered)
    }

    @Test fun powerNeverRuns() {
        assertFalse(VoimaPower.start(ctx))
        assertFalse("nor for setup", VoimaPower.startForSetup(ctx))
        assertEquals(Blocked.LITE, VoimaPower.state(ctx).value.blocked)
        assertNull(VoimaPower.state(ctx).value.desired)
    }

    @Test fun aBackupCantStartSleep() {
        VoimaSleep.settings(ctx)
        val before = shadowOf(ctx).registeredReceivers.size
        VoimaSleep.replaceSettings(ctx, SleepSettings(enabled = true))
        assertEquals(before, shadowOf(ctx).registeredReceivers.size)
        VoimaSleep.replaceSettings(ctx, SleepSettings(enabled = false))
    }

    @Test fun onePressOfHomeGoesHome() {
        fun needsTwo() = runBlocking { PanelRuntime(ctx).homeNeedsTwo.first() }
        assertFalse(needsTwo())
        assertEquals(ShortcutAction.HOME, ownAction(setOf(CaptureShortcuts.KEY_HOME), ButtonPress.CLICK, needsTwo())?.action)
        onStock()
        assertTrue("AYN's own setting starts on", needsTwo())
    }

    /** Each look starts root, or asks for it. */
    @Test fun nothingLooksForAynsButtonService() {
        shadowOf(ctx).declareActionUnbindable(MappingServiceBinder.ACTION_MAPPING_SERVICE)
        var looks = 0
        fun open() = MappingServiceBinder(ctx, fromRoot = { looks++; null }, later = { _, block -> block() }) { _, _ -> true }.let {
            it.connect()
            it.listen(setOf("HOME", "SELECT"))
        }
        open()
        assertEquals(0, looks)
        onStock()
        open()
        assertTrue("$looks", looks > 0)
    }

    @Test fun updatesStayOn() {
        assertEquals(UpdateState.Idle, Updater(ctx, enabled = true).state.value)
    }

    @Test fun suGivesTheOutputWithoutTheErrors() {
        assumeTrue(File("/bin/sh").canExecute())
        val su = SuTransport("sh")
        assertEquals("0\n", su.call("echo warning >&2; echo 0")!!.toString(Charsets.UTF_8))
        assertEquals("", su.call("true")!!.toString(Charsets.UTF_8))
        assertThrows(RootException::class.java) { su.call("echo no; exit 13") }
        assertThrows(RootException::class.java) { SuTransport("no-such-su").call("id -u") }
    }
}
