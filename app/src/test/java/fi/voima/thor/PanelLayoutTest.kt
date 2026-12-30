package fi.voima.thor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelLayoutStore
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.dual.HostPanelTiles
import fi.voima.thor.ui.assistant.OpensOn
import fi.voima.thor.ui.assistant.opensOn
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The panel's Layout store and localized host-tile labels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelLayoutTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @After fun reset() {
        PanelLayoutStore.create(ctx).apply {
            set(PanelLayout())
            close()
        }
    }

    @Test fun storeKeepsTheLayout() {
        val custom = PanelLayout(columns = 5, rows = 3, toggleNames = false, fpsCard = false, readouts = Readouts.LINE, volume = false, startPage = StartPage.SETTINGS)
        val store1 = PanelLayoutStore.create(ctx)
        store1.set(custom)
        store1.close()
        val store2 = PanelLayoutStore.create(ctx)
        assertEquals(custom, store2.layout.value)
        store2.close()
    }

    @Test fun storeImportsTheOldCredentialStorageLayoutOnce() {
        val custom = PanelLayout(columns = 3, rows = 1, toggleNames = false, startPage = StartPage.SETTINGS)
        val legacy = ctx.getSharedPreferences("layout_import_test_legacy", Context.MODE_PRIVATE)
        PanelLayoutStore.writeTo(legacy, custom)
        val store = PanelLayoutStore(ctx.getSharedPreferences("layout_import_test_de", Context.MODE_PRIVATE))

        store.importLegacy(legacy)
        assertEquals(custom, store.layout.value)

        // Later edits win over the old copy: the import never runs twice.
        val edited = custom.copy(rows = 2)
        store.set(edited)
        store.importLegacy(legacy)
        assertEquals(edited, store.layout.value)
        store.close()
    }

    @Test fun storeWithNothingToImportKeepsDefaults() {
        val empty = ctx.getSharedPreferences("layout_import_test_empty", Context.MODE_PRIVATE)
        val store = PanelLayoutStore(ctx.getSharedPreferences("layout_import_test_de2", Context.MODE_PRIVATE))
        store.importLegacy(empty)
        assertEquals(PanelLayout(), store.layout.value)
        store.close()
    }

    @Test fun fpsMenuSaysWhenTheTargetApplies() {
        assertEquals("This game", HostPanelTiles.fpsNote(auto = true, gameInFront = true))
        assertEquals(null, HostPanelTiles.fpsNote(auto = true, gameInFront = true, gameScoped = false))
        assertEquals("Applies when a game starts", HostPanelTiles.fpsNote(auto = true, gameInFront = false))
        assertEquals("Applies in Auto mode", HostPanelTiles.fpsNote(auto = false, gameInFront = true))
    }

    @Test fun closeGameLabelAsksWhileArmed() {
        assertEquals("Close Game", HostPanelTiles.closeGameLabel("Close Game", null))
        assertEquals("Close Dolphin?", HostPanelTiles.closeGameLabel("Close Game", "Dolphin"))
    }
}

class HostPanelTilesLogicTest {
    @Test fun opensOnFollowsBothStores() {
        assertEquals(OpensOn.LAST, opensOn(true, PanelLayout()))
        assertEquals(OpensOn.SETTINGS, opensOn(false, PanelLayout()))
        assertEquals(OpensOn.MODE, opensOn(false, PanelLayout(startPage = StartPage.MODE)))
        assertEquals(OpensOn.SETTINGS, opensOn(true, PanelLayout(displayModes = false, brightness = false, volume = false)))
        // With no Mode page the panel can only open on Settings.
        assertEquals(OpensOn.SETTINGS, opensOn(false, PanelLayout(displayModes = false, brightness = false, volume = false, startPage = StartPage.MODE)))
    }

    @Test fun fpsLabelFormatsActiveTarget() {
        assertEquals("60 FPS", HostPanelTiles.fpsLabel(60))
    }

    @Test fun topAppIsTheFirstVisibleTaskOnTheTopScreen() {
        // `cmd activity stack list` as the Thor printed it on 2026-12-11, with a game added on top.
        val listing = """
            RootTask id=700 bounds=[0,0][1920,1080] displayId=0 userId=0
              taskId=700: org.dolphinemu.dolphinemu/.ui.main.MainActivity bounds=[0,0][1920,1080] userId=0 visible=true topActivity=ComponentInfo{org.dolphinemu.dolphinemu/org.dolphinemu.dolphinemu.activities.EmulationActivity}
            RootTask id=679 bounds=[0,0][1920,1080] displayId=0 userId=0
              taskId=679: com.android.settings/com.android.settings.homepage.SettingsHomepageActivity bounds=[0,0][1920,1080] userId=0 visible=false topActivity=ComponentInfo{com.android.settings/com.android.settings.SubSettings}
            RootTask id=669 bounds=[0,0][1240,1080] displayId=4 userId=0
              taskId=670: rip.moth.cocoonshell/rip.moth.cocoonshell.ExternalDisplayActivity bounds=[0,0][1240,1080] userId=0 visible=true topActivity=ComponentInfo{rip.moth.cocoonshell/rip.moth.cocoonshell.ExternalDisplayActivity}
        """.trimIndent().lines()
        assertEquals("org.dolphinemu.dolphinemu", fi.voima.thor.core.TopScreen.topAppOnDisplay(listing, 0, emptySet()))
        // The bottom screen's app is never picked for the top screen.
        assertNull(fi.voima.thor.core.TopScreen.topAppOnDisplay(listing, 0, setOf("org.dolphinemu.dolphinemu")))
        assertEquals("rip.moth.cocoonshell", fi.voima.thor.core.TopScreen.topAppOnDisplay(listing, 4, emptySet()))
    }

    @Test fun theActiveAppIsOnTheScreenWithTheFocus() {
        assertEquals(4, fi.voima.thor.core.TopScreen.focusedDisplay(listOf("  FocusedDisplayId: 4", "RootTask id=700 displayId=0")))
        assertEquals(0, fi.voima.thor.core.TopScreen.focusedDisplay(listOf("RootTask id=669 displayId=4")))
    }

    @Test fun aFloatingVideoIsNotTheAppInFront() {
        val listing = """
            RootTask id=31 bounds=[1400,700][1880,970] displayId=0 userId=0
             configuration={1.0 ?mcc?mnc winConfig={ mBounds=Rect(1400, 700 - 1880, 970) mWindowingMode=pinned mActivityType=standard}}
              taskId=31: com.video/com.video.Player bounds=[1400,700][1880,970] userId=0 visible=true topActivity=ComponentInfo{com.video/com.video.Player}
            RootTask id=30 bounds=[0,0][1920,1080] displayId=0 userId=0
             configuration={1.0 ?mcc?mnc winConfig={ mBounds=Rect(0, 0 - 1920, 1080) mWindowingMode=fullscreen mActivityType=standard}}
              taskId=30: com.game.a/com.game.a.Main bounds=[0,0][1920,1080] userId=0 visible=true topActivity=ComponentInfo{com.game.a/com.game.a.Main}
        """.trimIndent().lines()
        assertEquals("com.game.a", fi.voima.thor.core.TopScreen.topAppOnDisplay(listing, 0, emptySet()))
    }

    @Test fun launcherOnTopMeansNothingToClose() {
        val listing = listOf(
            "RootTask id=2 bounds=[0,0][1920,1080] displayId=0 userId=0",
            "  taskId=672: rip.moth.cocoonshell/.MainActivity bounds=[0,0][1920,1080] userId=0 visible=true topActivity=ComponentInfo{rip.moth.cocoonshell/rip.moth.cocoonshell.MainActivity}",
        )
        assertNull(fi.voima.thor.core.TopScreen.topAppOnDisplay(listing, 0, setOf("rip.moth.cocoonshell")))
    }
}
