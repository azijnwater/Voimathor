package fi.voima.thor.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.dual.Assistant
import fi.voima.thor.service.VoimaService
import fi.voima.thor.lights.VoimaLights
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThorGateTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Test fun onlyTheThorsModelAndChipPass() {
        assertTrue(Thor.isThor("AYN Thor", "QCS8550"))
        assertTrue(Thor.isThor("AYN Thor Max", "QCS8550"))
        // The Thor Lite also names itself "AYN Thor" but runs another chip.
        assertFalse(Thor.isThor("AYN Thor Lite", "SM8250"))
        assertFalse(Thor.isThor("AYN Thor", "SM8650"))
        assertFalse(Thor.isThor("AYN Odin 3", "QCS8550"))
        assertFalse(Thor.isThor("Pixel 8", "Tensor G3"))
        assertFalse(Thor.isThor(null, null))
    }

    @Test fun thisDeviceIsReadFromBuild() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        assertTrue(Thor.supported())
        ShadowBuild.setModel("AYN Thor Lite")
        ShadowBuild.setSystemOnChipModel("SM8250")
        assertFalse(Thor.supported())
    }

    @Test fun offAThorNothingStarts() {
        ShadowBuild.setModel("Pixel 8")
        ShadowBuild.setSystemOnChipModel("Tensor G3")
        VoimaService.start(ctx)
        Assistant.start(ctx)
        Assistant.startDirectBoot(ctx)
        fi.voima.thor.service.BootReceiver().onReceive(ctx, android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(ctx as android.app.Application).nextStartedService)
        assertFalse(VoimaLights.of(ctx).state.value.supported)
    }
}
