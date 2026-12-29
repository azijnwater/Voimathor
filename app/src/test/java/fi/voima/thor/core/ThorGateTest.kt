package fi.voima.thor.core

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.BuildConfig
import fi.voima.thor.dual.Assistant
import fi.voima.thor.service.VoimaService
import fi.voima.thor.lights.VoimaLights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThorGateTest {
    @get:Rule val builtFor = BuiltFor(ThorModel.THOR)
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Test fun onlyTheThorsModelAndChipPass() {
        assertEquals(ThorModel.THOR, Thor.modelOf("AYN Thor", "QCS8550"))
        assertEquals(ThorModel.THOR, Thor.modelOf("AYN Thor Max", "QCS8550"))
        // As a Lite's own logs print them.
        assertEquals(ThorModel.LITE, Thor.modelOf("AYN Thor Lite", "SM8250"))
        assertNull(Thor.modelOf("AYN Thor", "SM8250"))
        assertNull(Thor.modelOf("Thor Lite", "SM8250"))
        assertNull(Thor.modelOf("Retroid Pocket 5", "SM8250"))
        assertNull(Thor.modelOf("AYN Thor", "SM8650"))
        assertNull(Thor.modelOf("AYN Odin 3", "QCS8550"))
        assertNull(Thor.modelOf("Pixel 8", "Tensor G3"))
        assertNull(Thor.modelOf(null, null))
    }

    @Test fun theApkSaysWhichThorItIsFor() {
        val meta = ctx.packageManager.getApplicationInfo(ctx.packageName, PackageManager.GET_META_DATA).metaData
        assertEquals(if (BuildConfig.RETROID_DUO) "DUO" else if (BuildConfig.THOR_LITE) "LITE" else "THOR", meta.getString("fi.voima.thor.BUILT_FOR"))
    }

    @Test fun aRegularBuildRunsOnTheBaseProAndMaxAndRefusesALite() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        assertTrue(Thor.supported())
        assertFalse(Thor.isLite())
        assertEquals("QCS8550", Thor.soc())
        ShadowBuild.setModel("AYN Thor Lite")
        ShadowBuild.setSystemOnChipModel("SM8250")
        assertFalse(Thor.supported())
        assertFalse(Thor.isLite())
    }

    @Test fun aLiteBuildRunsOnALiteAndRefusesTheOthers() {
        Thor.builtFor = ThorModel.LITE
        ShadowBuild.setModel("AYN Thor Lite")
        ShadowBuild.setSystemOnChipModel("SM8250")
        assertTrue(Thor.supported())
        assertTrue(Thor.isLite())
        assertEquals("SM8250", Thor.soc())
        ShadowBuild.setSystemOnChipModel("QCS8550")
        for (model in listOf("AYN Thor", "AYN Thor Pro", "AYN Thor Max")) {
            ShadowBuild.setModel(model)
            assertNull(model, Thor.model())
        }
    }

    @Test fun offAThorNothingStarts() = nothingStartsOn("Pixel 8", "Tensor G3")

    @Test fun aRegularBuildStartsNothingOnALite() = nothingStartsOn("AYN Thor Lite", "SM8250")

    @Test fun aRegularBuildStartsNothingOnARetroidDuo() = nothingStartsOn("Retroid Pocket Duo", "CQ7790S")

    @Test fun aLiteBuildStartsNothingOnAnotherThor() {
        Thor.builtFor = ThorModel.LITE
        nothingStartsOn("AYN Thor", "QCS8550")
    }

    private fun nothingStartsOn(model: String, soc: String) {
        ShadowBuild.setModel(model)
        ShadowBuild.setSystemOnChipModel(soc)
        VoimaService.start(ctx)
        Assistant.start(ctx)
        Assistant.startDirectBoot(ctx)
        fi.voima.thor.service.BootReceiver().onReceive(ctx, android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(ctx as android.app.Application).nextStartedService)
        assertFalse(VoimaLights.of(ctx).state.value.supported)
    }
}
