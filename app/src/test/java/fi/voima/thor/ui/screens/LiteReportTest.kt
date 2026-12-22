package fi.voima.thor.ui.screens

import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.sleep.InputDevices
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LiteReportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val none = object : SysFs {
        override fun read(path: String): String? = null
        override fun list(dir: String): List<String> = emptyList()
    }

    private fun report(root: RootExec): String = LiteReport.text(
        LiteReport.read(ApplicationProvider.getApplicationContext(), root, none, InputDevices(File(tmp.root, "input"))),
    )

    @Test fun carriesTheHardwareAndLeavesOutAPairedControllersName() {
        val sent = mutableListOf<String>()
        val text = report { cmd ->
            sent += cmd
            Result.success(
                when {
                    "thermal_zone" in cmd -> "cpu-0-0-step 45000|xo-therm-usr 38000|"
                    "event*/device/name" in cmd -> "gpio_keys|qpnp_pon|Sam's Controller|"
                    "service check PServerBinder" in cmd -> "Service PServerBinder: found"
                    "service check" in cmd -> "Service SettingsController: not found"
                    else -> null
                },
            )
        }
        assertTrue(text, "Thermal zones: cpu-0-0-step 45000; xo-therm-usr 38000\n" in text)
        assertTrue(text, "Built-in inputs: gpio_keys; qpnp_pon\nOther inputs: 1\n" in text)
        assertTrue(text, "PServerBinder: running\nSettingsController: not found\n" in text)
        assertTrue(text, "fan_mode: not set\n" in text)
        assertFalse(text, "Sam" in text)
        assertTrue("every command fits the root service", sent.all { it.length < 256 })
        assertTrue("reads only", sent.none { cmd -> cmd.replace("2>/dev/null", "").contains('>') })
    }

    @Test fun stillReportsWithoutRoot() {
        val text = report { Result.failure(IllegalStateException("no root")) }
        assertTrue(text, "Thermal zones: unreadable\n" in text)
        assertTrue(text, "PServerBinder: unreadable\n" in text)
        assertTrue(text, "Lid sensor: not found\n" in text)
    }

    @Test fun thePortIsTheLowByteOfThePhysicalId() {
        assertEquals(129, LiteReport.port("local:4630947115964872321"))
        assertEquals(130, LiteReport.port("local:4630946482288158082"))
        assertNull(LiteReport.port("overlay:1"))
        assertNull(LiteReport.port(null))
    }
}
