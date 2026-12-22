package fi.voima.thor.replay

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.helper.HoldCombo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CaptureFoldersTest {
    private val storage = "com.android.externalstorage.documents"

    @Test fun pickedFoldersReadAsPaths() {
        assertEquals("Movies/Clips", CaptureFolders.describe(storage, "primary:Movies/Clips"))
        assertEquals("Internal storage", CaptureFolders.describe(storage, "primary:"))
        assertEquals("SD card/DCIM/Thor", CaptureFolders.describe(storage, "1234-ABCD:DCIM/Thor"))
        assertEquals("SD card", CaptureFolders.describe(storage, "1234-ABCD:"))
        assertNull(CaptureFolders.describe("com.example.cloud", "folder/42"))
    }

    @Test fun externalStorageFoldersHaveARealPathForTheMediaScan() {
        assertEquals("/storage/emulated/0/Movies/Clips", CaptureFolders.realPath(storage, "primary:Movies/Clips"))
        assertEquals("/storage/1234-ABCD/DCIM", CaptureFolders.realPath(storage, "1234-ABCD:DCIM"))
        assertNull(CaptureFolders.realPath("com.example.cloud", "folder/42"))
    }
}

/** Robolectric for org.json. */
@RunWith(RobolectricTestRunner::class)
class CaptureShortcutsTest {
    private fun s(id: Int, action: ShortcutAction, vararg buttons: Int, holdMs: Int = 600) =
        ControllerShortcut(id, action, buttons.toSet(), holdMs)

    @Test fun storageRoundTrips() {
        val list = listOf(s(1, ShortcutAction.SAVE_CLIP, 314, 315), s(3, ShortcutAction.SCREENSHOT, 318, holdMs = 1_500))
        assertEquals(list, CaptureShortcuts.decode(CaptureShortcuts.encode(list)))
    }

    @Test fun unreadableHomeAndDuplicateEntriesAreDropped() {
        val json = """[
            {"id":1,"action":"SAVE_CLIP","buttons":[314,315],"holdMs":600},
            {"id":2,"action":"SCREENSHOT","buttons":[316],"holdMs":600},
            {"id":3,"action":"SCREENSHOT","buttons":[315,314],"holdMs":600},
            {"id":4,"action":"TELEPORT","buttons":[317],"holdMs":600},
            {"id":5,"action":"SCREENSHOT","buttons":[318],"holdMs":99999}
        ]"""
        assertEquals(
            listOf(s(1, ShortcutAction.SAVE_CLIP, 314, 315), s(5, ShortcutAction.SCREENSHOT, 318, holdMs = ControllerShortcut.MAX_HOLD_MS)),
            CaptureShortcuts.decode(json),
        )
        assertEquals(emptyList<ControllerShortcut>(), CaptureShortcuts.decode("not json"))
        assertEquals(emptyList<ControllerShortcut>(), CaptureShortcuts.decode(null))
    }

    @Test fun theHelperTimesEachCombo() {
        assertEquals(
            listOf(HoldCombo(1, setOf(314, 315), 600L)),
            CaptureShortcuts.combos(listOf(s(1, ShortcutAction.SAVE_CLIP, 314, 315))),
        )
    }

    @Test fun aDuplicateComboIsRefusedButEditingItselfIsNot() {
        val list = listOf(s(1, ShortcutAction.SAVE_CLIP, 314, 315))
        assertEquals("Select + Start is already set to save a replay clip.", CaptureShortcuts.problem(list, s(2, ShortcutAction.SCREENSHOT, 315, 314)))
        assertNull(CaptureShortcuts.problem(list, s(1, ShortcutAction.SCREENSHOT, 314, 315)))
        assertNull(CaptureShortcuts.problem(list, s(2, ShortcutAction.SCREENSHOT, 314)))
        assertNotNull(CaptureShortcuts.problem(list, s(2, ShortcutAction.SCREENSHOT)))
    }

    @Test fun overlapsWithTheQuickMenuShortcutWarn() {
        val menu = listOf(314, 315)
        assertNotNull(CaptureShortcuts.quickMenuClash(setOf(314, 315), menu))
        assertNotNull(CaptureShortcuts.quickMenuClash(setOf(314, 315, 304), menu))
        assertNotNull(CaptureShortcuts.quickMenuClash(setOf(314), menu))
        assertNull(CaptureShortcuts.quickMenuClash(setOf(317, 318), menu))
        assertNull(CaptureShortcuts.quickMenuClash(setOf(314), emptyList()))
    }

    @Test fun holdTimesSnapToTenthsWithinTheRange() {
        assertEquals(300, CaptureShortcuts.clampHold(100))
        assertEquals(700, CaptureShortcuts.clampHold(660))
        assertEquals(2_000, CaptureShortcuts.clampHold(2_400))
        assertEquals("0.6 s", CaptureShortcuts.holdLabel(600))
    }

    @Test fun labelsFollowChipOrder() {
        assertEquals("Select + Start", CaptureShortcuts.label(setOf(315, 314)))
        assertEquals("A + L1 + R1", CaptureShortcuts.label(setOf(311, 310, 304)))
    }

    @Test fun newShortcutsTakeTheNextUnusedAction() {
        assertEquals(ShortcutAction.SAVE_CLIP, newShortcut(emptyList()).action)
        val next = newShortcut(listOf(s(4, ShortcutAction.SAVE_CLIP, 314)))
        assertEquals(ShortcutAction.SCREENSHOT, next.action)
        assertEquals(5, next.id)
    }
}

/** The first version's single-button holds move into the list, and the old keys go on the next write. */
@RunWith(RobolectricTestRunner::class)
class ShortcutMigrationTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = ctx.getSharedPreferences("voima_replay", Context.MODE_PRIVATE)

    @Before fun fresh() {
        prefs.edit().clear().commit()
        ReplaySettings.resetForTest()
    }

    @After fun clean() = fresh()

    @Test fun oldHoldsBecomeShortcutsAndHomeIsDropped() {
        prefs.edit().putInt("replayHold", 314).putInt("shotHold", 316).putString("clipFolder", "Mine").commit()
        val settings = ReplaySettings.get(ctx)
        assertEquals(listOf(ControllerShortcut(1, ShortcutAction.SAVE_CLIP, setOf(314), 800)), settings.value.shortcuts)

        settings.update { it.copy(enabled = true) }
        assertEquals(false, prefs.contains("replayHold"))
        assertEquals(false, prefs.contains("clipFolder"))
        ReplaySettings.resetForTest()
        assertEquals(listOf(ControllerShortcut(1, ShortcutAction.SAVE_CLIP, setOf(314), 800)), ReplaySettings.get(ctx).value.shortcuts)
    }

    @Test fun bothOldHoldsMove() {
        prefs.edit().putInt("replayHold", 317).putInt("shotHold", 318).commit()
        assertEquals(
            listOf(ControllerShortcut(1, ShortcutAction.SAVE_CLIP, setOf(317), 800), ControllerShortcut(2, ShortcutAction.SCREENSHOT, setOf(318), 800)),
            ReplaySettings.get(ctx).value.shortcuts,
        )
    }

    @Test fun anEmptyListStaysEmpty() {
        val settings = ReplaySettings.get(ctx)
        settings.update { it.copy(shortcuts = emptyList(), enabled = true) }
        prefs.edit().putInt("replayHold", 314).commit()
        ReplaySettings.resetForTest()
        assertEquals(emptyList<ControllerShortcut>(), ReplaySettings.get(ctx).value.shortcuts)
    }

    @Test fun clampHoldDoesNotOverflowOnExtremeValues() {
        assertEquals(ControllerShortcut.MAX_HOLD_MS, CaptureShortcuts.clampHold(Int.MAX_VALUE))
        assertEquals(ControllerShortcut.MIN_HOLD_MS, CaptureShortcuts.clampHold(Int.MIN_VALUE))
    }
}
