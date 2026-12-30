package fi.voima.thor.dual

import fi.voima.thor.panel.root.OpenTask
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
            removeTask = { removed += it; true },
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
            removeTask = { false },
            forceStop = { stopped += it; true },
        )
        assertTrue(ok)
        assertEquals(listOf("com.example.game"), stopped)
    }

    @Test fun closePackageReportsFailureOnlyWhenBothRemovalAndForceStopFail() {
        val ok = ShortcutActions.closePackage(
            pkg = "com.example.game",
            listTasks = { listOf(OpenTask(id = 5, app = "com.example.game", display = 0, running = true, visible = true)) },
            removeTask = { false },
            forceStop = { false },
        )
        assertFalse(ok)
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
