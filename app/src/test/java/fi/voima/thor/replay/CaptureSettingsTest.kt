package fi.voima.thor.replay

import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.ShortcutScreen
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.helper.HoldCombo
import org.junit.After
import org.junit.Assert.assertEquals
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
        ControllerShortcut(id, ShortcutPick(action), buttons.toSet(), holdMs = holdMs)

    @Test fun storageRoundTrips() {
        val list = listOf(s(1, ShortcutAction.SAVE_CLIP, 314, 315), s(3, ShortcutAction.SCREENSHOT, 318, holdMs = 1_500))
        assertEquals(list, CaptureShortcuts.decode(CaptureShortcuts.encode(list)))
    }

    @Test fun homeBackAndPressTwiceAreKept() {
        val list = listOf(
            ControllerShortcut(1, ShortcutPick(ShortcutAction.SETTINGS), setOf(102)),
            ControllerShortcut(2, ShortcutPick(ShortcutAction.RECENT_APPS), setOf(158), ButtonPress.TWICE),
            ControllerShortcut(3, ShortcutPick(ShortcutAction.SCREENSHOT), setOf(158)),
            ControllerShortcut(4, ShortcutPick(ShortcutAction.SAVE_CLIP), setOf(194, 310)),
        )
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

    @Test fun aPickTakesThePlaceOfWhatTheButtonsDid() {
        val clip = ShortcutPick(ShortcutAction.SAVE_CLIP)
        val shot = ShortcutPick(ShortcutAction.SCREENSHOT)
        val one = CaptureShortcuts.with(emptyList(), setOf(314, 315), ButtonPress.HOLD, clip, 800)
        assertEquals(listOf(ControllerShortcut(1, clip, setOf(314, 315), holdMs = 800)), one)
        val both = CaptureShortcuts.with(one, setOf(314), ButtonPress.CLICK, shot, 600)
        assertEquals(listOf(1, 2), both.map { it.id })
        val changed = CaptureShortcuts.with(both, setOf(315, 314), ButtonPress.HOLD, shot, 800)
        assertEquals(listOf(shot, shot), changed.map { it.action })
        assertEquals(both.drop(1), CaptureShortcuts.with(both, setOf(314, 315), ButtonPress.HOLD, null, 0))
    }

    @Test fun anAppAndTheOlderFormatAreRead() {
        val app = ControllerShortcut(1, ShortcutPick(ShortcutAction.OPEN_APP, "com.example.music"), setOf(317), ButtonPress.CLICK)
        assertEquals(listOf(app), CaptureShortcuts.decode(CaptureShortcuts.encode(listOf(app))))
        val old = """[{"id":1,"action":"SETTINGS","buttons":[158],"holdMs":600,"twice":true},{"id":2,"action":"SAVE_CLIP","buttons":[158],"holdMs":600,"twice":false}]"""
        assertEquals(listOf(ButtonPress.TWICE, ButtonPress.HOLD), CaptureShortcuts.decode(old).map { it.press })
        assertEquals("an app is needed", emptyList<ControllerShortcut>(), CaptureShortcuts.decode("""[{"id":1,"action":"OPEN_APP","buttons":[158]}]"""))
    }

    /** Builds from before the choice take everything after OPEN_APP for the app. */
    @Test fun theScreenIsStoredBesideTheAction() {
        val list = listOf(
            ControllerShortcut(1, ShortcutPick(ShortcutAction.OPEN_APP, "com.example.music", ShortcutScreen.BOTTOM), setOf(304), ButtonPress.CLICK),
            ControllerShortcut(2, ShortcutPick(ShortcutAction.VOLUME_UP, screen = ShortcutScreen.TOP), setOf(305), ButtonPress.CLICK),
            ControllerShortcut(3, ShortcutPick(ShortcutAction.DIMMER), setOf(307), ButtonPress.CLICK),
        )
        val json = CaptureShortcuts.encode(list)
        assertEquals(list, CaptureShortcuts.decode(json))
        val stored = org.json.JSONArray(json)
        assertEquals(listOf("OPEN_APP com.example.music", "VOLUME_UP", "DIMMER"), List(3) { stored.getJSONObject(it).getString("action") })
        assertEquals(
            "only where it can be picked", ShortcutPick(ShortcutAction.SCREENSHOT),
            CaptureShortcuts.decode("""[{"id":1,"action":"SCREENSHOT","screen":"TOP","buttons":[158]}]""").single().action,
        )
    }

    @Test fun homeTwiceMayBeSlowerWhereTheThorAsksForTwo() {
        val list = listOf(ControllerShortcut(1, ShortcutPick(ShortcutAction.SCREENSHOT), setOf(102), ButtonPress.TWICE))
        assertEquals(CaptureShortcuts.TWICE_MS, CaptureShortcuts.combos(list).single().ms)
        assertEquals(CaptureShortcuts.HOME_TWICE_MS, CaptureShortcuts.combos(list, homeNeedsTwo = true).single().ms)
        val withPress = list + ControllerShortcut(2, ShortcutPick(ShortcutAction.HOME), setOf(102), ButtonPress.CLICK)
        assertEquals("one press waits for it", CaptureShortcuts.TWICE_MS, CaptureShortcuts.combos(withPress, homeNeedsTwo = true).first().ms)
    }

    @Test fun nothingOnTwoPressesDoesNotHoldUpOnePress() {
        val twice = ControllerShortcut(1, ShortcutPick(ShortcutAction.NOTHING), setOf(102), ButtonPress.TWICE)
        val once = ControllerShortcut(2, ShortcutPick(ShortcutAction.HOME), setOf(102), ButtonPress.CLICK)
        assertEquals(listOf(2), CaptureShortcuts.combos(listOf(twice, once), homeNeedsTwo = true).map { it.id })
        assertEquals(listOf(ButtonPress.CLICK), CaptureShortcuts.gated(listOf(twice, once), homeNeedsTwo = true).map { it.press })
        assertEquals("alone it keeps the Thor from going home", listOf(1), CaptureShortcuts.combos(listOf(twice), homeNeedsTwo = true).map { it.id })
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
        assertEquals(listOf(ControllerShortcut(1, ShortcutPick(ShortcutAction.SAVE_CLIP), setOf(314), holdMs = 800)), settings.value.shortcuts)

        settings.update { it.copy(enabled = true) }
        assertEquals(false, prefs.contains("replayHold"))
        assertEquals(false, prefs.contains("clipFolder"))
        ReplaySettings.resetForTest()
        assertEquals(listOf(ControllerShortcut(1, ShortcutPick(ShortcutAction.SAVE_CLIP), setOf(314), holdMs = 800)), ReplaySettings.get(ctx).value.shortcuts)
    }

    @Test fun bothOldHoldsMove() {
        prefs.edit().putInt("replayHold", 317).putInt("shotHold", 318).commit()
        assertEquals(
            listOf(ControllerShortcut(1, ShortcutPick(ShortcutAction.SAVE_CLIP), setOf(317), holdMs = 800), ControllerShortcut(2, ShortcutPick(ShortcutAction.SCREENSHOT), setOf(318), holdMs = 800)),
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

    private fun pick(id: Int, action: ShortcutAction, button: Int, press: ButtonPress) = ControllerShortcut(id, ShortcutPick(action), setOf(button), press)

    @Test fun leaveIsStoredAndAnUnknownActionIsDropped() {
        val list = listOf(pick(1, ShortcutAction.LEAVE, 102, ButtonPress.CLICK), pick(2, ShortcutAction.SCREENSHOT, 102, ButtonPress.HOLD))
        val json = CaptureShortcuts.encode(list)
        assertEquals(list, CaptureShortcuts.decode(json))
        assertEquals("what a build does that doesn't know it", listOf(list[1]), CaptureShortcuts.decode(json.replace("LEAVE", "FROM_LATER")))
    }

    @Test fun leaveCountsOnlyWhereItChangesSomething() {
        fun timed(two: Boolean, vararg list: ControllerShortcut) = CaptureShortcuts.combos(list.toList(), two).map { it.id }
        val shot = ShortcutAction.SCREENSHOT
        val left = ShortcutAction.LEAVE
        for (button in listOf(102, 158, 304)) for (two in listOf(false, true)) {
            assertEquals(emptyList<Int>(), timed(two, pick(1, left, button, ButtonPress.CLICK), pick(2, left, button, ButtonPress.HOLD), pick(3, left, button, ButtonPress.TWICE)))
            assertEquals(listOf(1, 2, 3), timed(two, pick(1, shot, button, ButtonPress.CLICK), pick(2, left, button, ButtonPress.HOLD), pick(3, left, button, ButtonPress.TWICE)))
        }
        assertEquals("without a press the game has it all", listOf(3), timed(false, pick(2, left, 304, ButtonPress.HOLD), pick(3, shot, 304, ButtonPress.TWICE)))
        assertEquals("of Home the hold would be kept", listOf(2), timed(false, pick(2, left, 102, ButtonPress.HOLD)))
    }

    @Test fun twoLeftPressesOfHomeAreTwoSingleOnesWhereTheThorWantsTwo() {
        val twice = listOf(pick(1, ShortcutAction.LEAVE, 102, ButtonPress.TWICE))
        assertEquals(true to false, CaptureShortcuts.homeLeft(twice, homeNeedsTwo = true) to CaptureShortcuts.homeLeft(twice, homeNeedsTwo = false))
    }
}
