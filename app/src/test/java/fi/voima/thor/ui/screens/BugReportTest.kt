package fi.voima.thor.ui.screens

import fi.voima.thor.ui.assistant.PanelStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BugReportTest {
    @Test fun oneTextWithTheAppTheDeviceAndEverySection() {
        val text = BugReport.text(
            about = listOf("App version" to "1.0.0 (100)", "Build type" to "release", "Build fingerprint" to "ayn/thor/kalama:13"),
            panel = BugReport.panelText(PanelStatus(helperConnected = true, rootAvailable = true, stockDisabled = true)),
            power = "Voimathor power diagnostics\nMode: AUTO\n",
            sleep = "Voimathor sleep diagnostics\n",
            lights = "Voimathor lights diagnostics\n",
        )
        assertTrue(text.startsWith("Voimathor bug report\nApp version: 1.0.0 (100)\nBuild type: release\nBuild fingerprint: ayn/thor/kalama:13\n"))
        val titles = Regex("-------- (.+) --------").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(listOf("Panel connection", "Power", "Sleep", "Lights"), titles)
        assertTrue("Panel helper: connected\nRoot access: available\nStock assistant: replaced\n" in text)
        listOf("Voimathor power diagnostics\nMode: AUTO\n", "Voimathor sleep diagnostics", "Voimathor lights diagnostics").forEach { assertTrue(it in text) }
    }

    @Test fun theStockAssistantIsUnknownWhileTheHelperIsDown() {
        val panel = BugReport.panelText(PanelStatus(helperConnected = false, rootAvailable = false, stockDisabled = true))
        assertEquals("Panel helper: disconnected\nRoot access: unavailable\nStock assistant: unknown\n", panel)
    }
}
