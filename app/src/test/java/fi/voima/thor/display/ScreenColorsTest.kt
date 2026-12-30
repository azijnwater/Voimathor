package fi.voima.thor.display

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenColorsTest {
    @Test fun nothingIsSentUntilThePlayerChangesItAndGoingBackIs() = runTest {
        val wanted = MutableStateFlow(100)
        val sent = mutableListOf<Int>()
        backgroundScope.launch { ScreenColors.follow(wanted) { sent += it; true } }
        runCurrent()
        assertTrue(sent.isEmpty())
        wanted.value = 85
        runCurrent()
        wanted.value = 100
        runCurrent()
        assertEquals(listOf(85, 100), sent)
    }

    @Test fun afterARestartItIsSetAgainAlsoWhenRootComesLate() = runTest {
        val sent = mutableListOf<Int>()
        var root = false
        backgroundScope.launch { ScreenColors.follow(MutableStateFlow(85)) { sent += it; root } }
        runCurrent()
        root = true
        advanceTimeBy(2_001)
        advanceTimeBy(600_000)
        assertEquals(listOf(85, 85), sent)
    }

    @Test fun theCommandNeverMakesTheScreenGrey() {
        assertEquals("service call SurfaceFlinger 1022 f 0.85", ScreenColors.command(85))
        assertEquals("service call SurfaceFlinger 1022 f 0.50", ScreenColors.command(0))
        assertEquals("service call SurfaceFlinger 1022 f 1.00", ScreenColors.command(140))
    }

    @Test fun binderErrorInServiceCallCountsAsFailure() {
        assertTrue(ScreenColors.succeeded(Result.success("Result: Parcel(NULL)")))
        assertTrue(!ScreenColors.succeeded(Result.success("Result: Parcel(Error: 0xffffffffffffffff \"Operation not permitted\")")))
        assertTrue(!ScreenColors.succeeded(Result.failure(RuntimeException("no root"))))
    }
}
