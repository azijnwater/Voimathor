package fi.voima.thor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.ui.screens.changeRoute
import fi.voima.thor.update.BuildNotes
import fi.voima.thor.update.Change
import fi.voima.thor.update.ChangeKind
import fi.voima.thor.update.Changelog
import fi.voima.thor.update.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChangelogTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun freshInstallAndRepeatedOrEqualCodeLaunchesAreSilent() {
        assertNull(Changelog.recordOpen(context, false, 1_000_003))
        assertNull(Changelog.recordOpen(context, true, 1_000_003))
        assertEquals(1_000_003, Changelog.recordOpen(context, true, 1_000_007))
        assertNull(Changelog.recordOpen(context, true, 1_000_007))
        assertNull(Changelog.recordOpen(context, true, 1_000_006))
        assertNull(Changelog.recordOpen(context, true, 1_000_007))
    }

    @Test fun combinesSkippedNightliesAndReleasesWithoutRepeatingEntries() {
        val feature = Change(ChangeKind.NEW, "A new feature")
        val setting = Change(ChangeKind.SETTINGS, "A setting")
        val notes = listOf(
            BuildNotes(null, false, listOf(Change(ChangeKind.NEW, "Future"))),
            BuildNotes(Version(1, 0, 4), false, listOf(Change(ChangeKind.NEW, "Later"))),
            BuildNotes(Version(1, 0, 3), false, listOf(setting)),
            BuildNotes(Version(1, 0, 2), true, listOf(feature, Change(ChangeKind.FIXES, "A fix"))),
            BuildNotes(Version(1, 0, 1), false, listOf(feature, Change(ChangeKind.CHANGES, "Bug reports"))),
            BuildNotes(Version(1, 0, 0), false, listOf(Change(ChangeKind.NEW, "Old"))),
        )
        assertEquals(listOf(setting, feature), Changelog.highlights(notes, 1_000_000, 1_000_003))
    }

    @Test fun bundledHistoryHasAllPublishedVersionsAndValidLinks() {
        val notes = Changelog.read(context)
        val versions = notes.mapNotNull { it.code }
        assertTrue(versions.containsAll(listOf(1_000_002, 1_000_001, 1_000_000, 1002, 1001)))
        assertEquals(versions.distinct().sortedDescending(), versions)
        notes.forEach { build ->
            assertTrue(build.entries.isNotEmpty())
            build.entries.forEach {
                assertTrue(it.text.isNotBlank())
                it.open?.let(::changeRoute)
            }
        }
        assertTrue(Changelog.highlights(notes, 1_000_001, 1_000_002).isEmpty())
        assertEquals(2, Changelog.highlights(notes, 1_000_000, 1_000_002).size)
    }
}
