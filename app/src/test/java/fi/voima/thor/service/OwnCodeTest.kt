package fi.voima.thor.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootException
import fi.voima.thor.core.root.RootExec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OwnCodeTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("code-test", Context.MODE_PRIVATE)
    private val asked = mutableListOf<String>()
    private var answer: Result<String?> = Result.success("Success")
    private var quiet = true

    private fun code(build: String = "1") =
        OwnCode("fi.voima.thor", build, prefs, { quiet }, RootExec { asked += it; answer }, pid = 42)

    @Test fun compilesOncePerInstalledBuild() {
        assertTrue(code().compile())
        assertFalse(code().compile())
        assertEquals(listOf("timeout 5 cmd package compile -m speed -f fi.voima.thor 2>&1"), asked)
        assertTrue("an update", code("2").compile())
    }

    @Test fun aGameOrAClosedLidKeepsTheTryForLater() {
        quiet = false
        assertFalse(code().compile())
        assertTrue(asked.isEmpty())
        assertFalse(code().tried)
        quiet = true
        assertTrue(code().compile())
    }

    @Test fun aFailureIsNotTriedAgainForThisBuild() {
        for ((build, failed) in listOf(
            Result.failure<String?>(RootException("PServerBinder is not running")),
            Result.success("Failure: package fi.voima.thor could not be compiled"),
            Result.success(null),
        ).withIndex()) {
            answer = failed
            asked.clear()
            assertFalse(code("$build").compile())
            assertFalse(code("$build").compile())
            assertEquals(1, asked.size)
        }
    }

    @Test fun aRestartEndsThisProcessAndCallsTheUpdateReceiverAgain() {
        assertTrue(code().restart())
        assertEquals(
            "(kill -9 42; am broadcast -a android.intent.action.MY_PACKAGE_REPLACED -n fi.voima.thor/fi.voima.thor.service.BootReceiver) >/dev/null 2>&1 &",
            asked.single(),
        )
        answer = Result.failure(RootException("gone"))
        assertFalse(code().restart())
    }
}
