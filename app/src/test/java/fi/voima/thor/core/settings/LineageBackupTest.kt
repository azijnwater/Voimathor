package fi.voima.thor.core.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.OnLineage
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.service.PanelRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** A config saved on LineageOS and loaded on AYN's firmware. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LineageBackupTest {
    @get:Rule val onLineage = OnLineage()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(ctx)

    private fun onStock() {
        ShadowBuild.setModel("AYN Thor")
        Thor.lineage = lazyOf(false)
    }

    @Test fun theAynButtonStaysAsItIsHere() {
        val saved = AppConfigBackup.exportJson(ctx)
        onStock()
        for (here in listOf(true, false)) {
            runtime.replaceStockPreferred = here
            assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, saved))
            assertEquals(here, runtime.replaceStockPreferred)
        }
        runtime.replaceStockPreferred = true
    }

    /** LineageOS shows no Fan card, on a panel nobody edited either. */
    @Test fun theFanCardStaysOnThePanel() {
        runtime.layoutStore.reload()
        assertFalse(PanelPart.FAN in runtime.layout.value)
        val saved = AppConfigBackup.exportJson(ctx)
        onStock()
        runtime.layoutStore.reload()
        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, saved))
        assertEquals(PanelLayout(), runtime.layout.value)
        assertTrue(PanelPart.FAN in runtime.layout.value)
    }
}
