package fi.voima.thor.core

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.lights.LightSettings
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.controls.AndroidThorPlatformGateway
import fi.voima.thor.panel.controls.SettingsNamespace
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.charge.ChargeCap
import fi.voima.thor.power.charge.ChargeLimiter
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.VoimaPower
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** A Thor Lite as far as it is known: the strings its logs print, and a firmware that may or may not have AYN's switches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThorLiteTest {
    @get:Rule val builtFor = BuiltFor(ThorModel.LITE)
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Before fun aLite() {
        ShadowBuild.setModel("AYN Thor Lite")
        ShadowBuild.setSystemOnChipModel("SM8250")
    }

    private fun system(key: String, value: String) = Settings.System.putString(ctx.contentResolver, key, value)
    private fun system(key: String): String? = Settings.System.getString(ctx.contentResolver, key)
    private fun tiles() = PanelRuntime.get(ctx).computeSupportedTileKeys()

    @Test fun powerAndFanStayWithTheFirmwareEvenWhenSwitchedOn() {
        VoimaSettings.get(ctx).update { it.copy(onboardingDone = true) }
        val power = VoimaPower.of(ctx)
        power.setManage(true)
        assertFalse(VoimaPower.start(ctx))
        assertEquals(Blocked.LITE, power.state.value.blocked)
        assertFalse(power.state.value.managing)
        assertNull(power.state.value.desired)
        assertFalse(VoimaPower.offered(ctx))
    }

    @Test fun thePowerAndFanSwitchesAreNeverWrittenEvenWhenTheFirmwareHasThem() {
        val gateway = AndroidThorPlatformGateway(ctx)
        val bridge = PanelPrivilegedBridge(ctx)
        for (key in VendorFirmware.LEFT_TO_STOCK) {
            system(key, "4")
            assertFalse(key, gateway.putIntSettingDirect(SettingsNamespace.SYSTEM, key, 0))
            assertFalse(key, bridge.putSetting(SettingsNamespace.SYSTEM, key, "0"))
            assertEquals(key, "4", system(key))
        }
    }

    @Test fun aSwitchTheFirmwareDoesNotHaveIsNotCreated() {
        val gateway = AndroidThorPlatformGateway(ctx)
        for (key in VendorFirmware.KEYS) {
            assertFalse(key, gateway.putIntSettingDirect(SettingsNamespace.SYSTEM, key, 1))
            assertNull(key, system(key))
        }
        assertFalse(PanelPrivilegedBridge(ctx).setSystemProperty(ThorSystemControls.PROP_TEMP_DISABLED_TOUCH, "1,1"))
        // Android's own settings are not AYN's to have or not.
        assertTrue(gateway.putIntSettingDirect(SettingsNamespace.SYSTEM, "screen_brightness_mode", 0))
    }

    @Test fun aSwitchTheFirmwareHasCanBeUsed() {
        system(ThorSystemControls.KEY_FORCE_LANDSCAPE, "1")
        assertTrue(AndroidThorPlatformGateway(ctx).putIntSettingDirect(SettingsNamespace.SYSTEM, ThorSystemControls.KEY_FORCE_LANDSCAPE, 0))
        assertEquals(0, Settings.System.getInt(ctx.contentResolver, ThorSystemControls.KEY_FORCE_LANDSCAPE))
    }

    @Test fun thePanelOffersOnlyTilesThatCanWork() {
        val bare = tiles()
        for (tile in listOf(PanelTile.PERFORMANCE_MODE, PanelTile.FAN_CONTROL, PanelTile.CHARGE_LIMIT_80, PanelTile.AMBIENT_LIGHT)) {
            assertFalse(tile.key, tile.key in bare)
        }
        for (tile in listOf(PanelTile.WIFI, PanelTile.REFRESH_RATE, PanelTile.SCREENSHOT, PanelTile.DISPLAYS_OFF)) {
            assertTrue(tile.key, tile.key in bare)
        }
    }

    @Test fun ultraBlackNeedsTheDriversFile() {
        for (model in listOf(ThorModel.THOR, ThorModel.LITE)) {
            assertTrue(VendorFirmware(model, exists = { it == ThorSystemControls.NODE_ULTRA_BLACK }) { null }.offers(PanelTile.ULTRA_BLACK))
            assertFalse(VendorFirmware(model, exists = { false }) { null }.offers(PanelTile.ULTRA_BLACK))
        }
    }

    @Test fun lightsWaitForAllThreeSwitchesInTheKnownForm() {
        val firmware = VendorFirmware.of(ctx)
        system(LightSettings.KEY_ENABLED, "1,1")
        system(LightSettings.KEY_COLOR, "#ff00FF00,#ff00FF00")
        assertFalse(firmware.hasLights())
        system(LightSettings.KEY_BRIGHTNESS, "80")
        assertFalse("a percentage is not the fraction a Thor stores", firmware.hasLights())
        system(LightSettings.KEY_BRIGHTNESS, "0.8")
        assertTrue(firmware.hasLights())
        assertTrue(VoimaLights.of(ctx).state.value.supported)
    }

    @Test fun noChargeLimitWithoutTheChargingSwitch() {
        val limiter = ChargeLimiter.get(ctx)
        assertFalse(limiter.supported)
        limiter.setCap(ChargeCap.P80)
        assertEquals(ChargeCap.OFF, limiter.cap.value)
    }

    @Test fun theOtherThorsKeepEverySwitch() {
        for (model in listOf(ThorModel.THOR, null)) {
            val firmware = VendorFirmware(model, exists = { true }) { error("not read") }
            assertTrue(VendorFirmware.KEYS.all(firmware::has))
            assertTrue(PanelTile.entries.all(firmware::offers))
            assertTrue(firmware.hasTouchSwitch() && firmware.hasLights() && firmware.hasChargingSwitch())
        }
    }
}
