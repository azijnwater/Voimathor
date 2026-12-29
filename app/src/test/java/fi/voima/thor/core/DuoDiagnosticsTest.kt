package fi.voima.thor.core

import android.content.Context
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DuoDiagnosticsTest {

    @get:Rule val builtFor = BuiltFor(ThorModel.DUO)
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ShadowBuild.setModel(Thor.DUO_MODEL)
        ShadowBuild.setSystemOnChipModel(ThorModel.DUO.soc)
        DuoDiagnostics.clearForTest()
    }

    /** Every root call and lid move goes through here, so on the Thors players have it must do nothing. */
    @Test
    fun aRegularThorRecordsNothing() {
        Thor.builtFor = ThorModel.THOR
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel(ThorModel.THOR.soc)
        val eventsBefore = PanelEvents.all().size
        assertTrue(RootClient(transport = { "0".toByteArray() }).exec("id -u").isSuccess)
        DuoDiagnostics.recordLidEvent("closed", "hall_switch")
        DuoDiagnostics.recordException("Panel", IllegalStateException("x"))
        assertTrue(DuoDiagnostics.rootCalls().isEmpty())
        assertTrue(DuoDiagnostics.lidEvents().isEmpty())
        assertTrue(DuoDiagnostics.exceptions().isEmpty())
        assertEquals(eventsBefore, PanelEvents.all().size)
    }

    @After
    fun tearDown() {
        DuoDiagnostics.clearForTest()
    }

    @Test
    fun consoleKeyFilterRejectsPrintableTextKeysAndKeepsGamepadKeys() {
        assertFalse(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_A))
        assertFalse(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_Z))
        assertFalse(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_5))
        assertFalse(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_SPACE))
        assertFalse(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_ENTER))

        assertTrue(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_BUTTON_A))
        assertTrue(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_BUTTON_L1))
        assertTrue(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_BACK))
        assertTrue(DuoDiagnostics.isAllowedConsoleKeyCode(KeyEvent.KEYCODE_BUTTON_MODE))
    }

    @Test
    fun rootAuditRecordsRefusedAndRedactsSensitiveCommands() {
        val refusedClient = RootClient(
            transport = { "0".toByteArray() },
            mayRun = { HardwareGate.mayRun(it, HardwareRules.NOTHING) },
        )
        val blocked = refusedClient.exec("echo 1 > /sys/class/gpio5_pwm2/duty")
        assertTrue(blocked.isFailure)

        val sensitiveClient = RootClient(
            transport = { "BSSID=aa:bb:cc:dd:ee:ff SSID=MyHomeWifi".toByteArray() },
            mayRun = { true },
        )
        val ok = sensitiveClient.exec("cat /data/misc/adb/adb_temp_keys.xml")
        assertTrue(ok.isSuccess)

        val calls = DuoDiagnostics.rootCalls()
        assertTrue(calls.any { it.status == "REFUSED" && it.command.contains("gpio5_pwm2") })
        val sens = calls.last()
        assertTrue(sens.command.contains("<redacted>"))
        assertFalse(sens.reply.orEmpty().contains("MyHomeWifi"))
        assertFalse(sens.reply.orEmpty().contains("aa:bb:cc:dd:ee:ff"))
    }

    @Test
    fun problemReportScrubsPersonalDataAndIncludesAllSections() {
        DuoDiagnostics.recordLidEvent("closed", "hall_switch")
        DuoDiagnostics.recordFrameTimeMs(8.2f)
        DuoDiagnostics.recordFrameTimeMs(21.4f)
        DuoDiagnostics.recordException("Panel", IllegalStateException("user@example.com on 192.168.1.42"))

        val report = ProblemReport.build(
            context = ctx,
            area = ProblemArea.BUTTON,
            expected = "Expected panel to open, email alice@example.com ssid=SecretNet",
            selfCheck = listOf(
                CheckItem("Root (PServerBinder)", CheckStatus.WORKS, "uid=0"),
                CheckItem("Maker button service", CheckStatus.MISSING, "com.rp.mapping not found"),
            ),
        )

        assertTrue(report.contains("Problem area: BUTTON"))
        assertTrue(report.contains("[WORKS] Root (PServerBinder): uid=0"))
        assertTrue(report.contains("[MISSING] Maker button service: com.rp.mapping not found"))
        assertTrue(report.contains("-------- Lid events --------"))
        assertTrue(report.contains("closed (hall_switch)"))
        assertTrue(report.contains("-------- Panel frame times --------"))
        assertTrue(report.contains("Samples: 2"))
        assertTrue(report.contains("-------- Non-fatal exceptions --------"))
        assertFalse(report.contains("alice@example.com"))
        assertFalse(report.contains("user@example.com"))
        assertFalse(report.contains("192.168.1.42"))
        assertFalse(report.contains("SecretNet"))
        // Retroid package names must stay visible for Duo triage.
        assertTrue(report.contains("com.rp.mapping"))
    }
}
