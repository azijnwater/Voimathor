package fi.voima.thor.dual

import fi.voima.thor.core.Thor
import fi.voima.thor.panel.root.OpenTask
import fi.voima.thor.panel.root.RecentTasks
import fi.voima.thor.recents.RootAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShortcutActionsCloseTest {
    @Test fun closePackageRemovesMatchingRecentsTasksAndForceStops() {
        val removed = mutableListOf<Int>()
        val stopped = mutableListOf<String>()
        val tasks = listOf(
            OpenTask(id = 11, app = "com.example.game", display = 0, running = true, visible = true),
            OpenTask(id = 12, app = "com.other.app", display = 4, running = true, visible = true),
            OpenTask(id = 13, app = "com.example.game", display = -1, running = false, visible = false),
        )

        val ok = ShortcutActions.closePackage(
            pkg = "com.example.game",
            listTasks = { tasks },
            removeTask = { removed += it; RootAnswer(RecentTasks.DONE, -1) },
            forceStop = { stopped += it; true },
        )

        assertTrue(ok)
        assertEquals(listOf(11, 13), removed)
        assertEquals(listOf("com.example.game"), stopped)
    }

    @Test fun closePackageStillForceStopsWhenTaskListUnavailable() {
        val stopped = mutableListOf<String>()
        val ok = ShortcutActions.closePackage(
            pkg = "com.example.game",
            listTasks = { null },
            removeTask = { null },
            forceStop = { stopped += it; true },
        )
        assertTrue(ok)
        assertEquals(listOf("com.example.game"), stopped)
    }

    @Test fun closePackageReportsFailureOnlyWhenBothRemovalAndForceStopFail() {
        val ok = ShortcutActions.closePackage(
            pkg = "com.example.game",
            listTasks = { listOf(OpenTask(id = 5, app = "com.example.game", display = 0, running = true, visible = true)) },
            removeTask = { RootAnswer(RecentTasks.FAILED, -1) },
            forceStop = { false },
        )
        assertFalse(ok)
    }

    /** Also when the buttons still have to go to the home screen. */
    @Test fun aScreenThatTheClosedAppLeftBareIsHandedOn() {
        val bare = mutableListOf<Int>()
        val emptied = mapOf(5 to RootAnswer(RecentTasks.DONE, -1), 6 to RootAnswer(RecentTasks.NEEDS_HOME, -1, emptied = Thor.TOP_DISPLAY), 7 to null)
        ShortcutActions.closePackage(
            pkg = "com.example.game",
            listTasks = { emptied.keys.map { OpenTask(id = it, app = "com.example.game", display = 0, running = true, visible = true) } },
            removeTask = { emptied[it] },
            homeIfBare = { if (it >= 0) bare += it },
            forceStop = { true },
        )
        assertEquals(listOf(Thor.TOP_DISPLAY), bare)
    }

    @Test fun clearAllTasksShortcutRoundTripsAndBelongsToAppsGroup() {
        val pick = fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.CLEAR_ALL_TASKS)
        assertEquals(pick, fi.voima.thor.core.ShortcutPick.decode(pick.encode()))
        assertTrue(fi.voima.thor.core.ShortcutAction.CLEAR_ALL_TASKS in fi.voima.thor.core.ShortcutGroup.APPS.actions)
    }

    @Test fun quickSettingsShortcutRoundTripsAndCallsStatusBarExpand() {
        val pick = fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.QUICK_SETTINGS)
        assertEquals(pick, fi.voima.thor.core.ShortcutPick.decode(pick.encode()))
        assertTrue(fi.voima.thor.core.ShortcutAction.QUICK_SETTINGS in fi.voima.thor.core.ShortcutGroup.APPS.actions)
        val cmds = mutableListOf<String>()
        assertTrue(ShortcutActions.openQuickSettingsShade { cmds += it; true })
        assertEquals(listOf("cmd statusbar expand-settings"), cmds)
    }
}
