package fi.voima.thor.panel.service

import fi.voima.thor.panel.root.ScreenRecordQueryResult
import fi.voima.thor.panel.root.ScreenRecordState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque

class ScreenRecordCoordinatorTest {

    @Test
    fun screenOffBeforeWorkerStartsSkipsStartAndNeverPublishesRecording() {
        val workerQueue = ArrayDeque<() -> Unit>()
        val mainQueue = ArrayDeque<() -> Unit>()
        var workerStarts = 0
        var workerStops = 0
        var publishedActive = false

        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { mainQueue.add(it) },
            startOnWorker = {
                workerStarts++
                true to ScreenRecordState(recording = true, outputPath = "/movies/a.mp4")
            },
            stopOnWorker = {
                workerStops++
                ScreenRecordQueryResult.Ok(ScreenRecordState(recording = false, outputPath = "/movies/a.mp4"))
            },
            currentOutputPath = { null },
            scanOutputFile = {},
            onCancelPoll = {},
            onStarted = { publishedActive = true },
            onStartFailed = {},
            onStopped = { publishedActive = false },
        )

        coordinator.start(ScreenRecordState.RECORD_TARGET_TOP)
        coordinator.stopIfActiveOrPending("screen_off")

        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()

        assertEquals(0, workerStarts)
        assertEquals(0, workerStops)
        assertFalse(publishedActive)
    }

    @Test
    fun screenOffDuringInFlightStartStopsWorkerAndNeverPublishesRecording() {
        val workerQueue = ArrayDeque<() -> Unit>()
        val mainQueue = ArrayDeque<() -> Unit>()
        val stopReasons = mutableListOf<String>()
        val scanned = mutableListOf<String>()
        var publishedActive = false
        lateinit var coordinator: ScreenRecordCoordinator

        coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { mainQueue.add(it) },
            startOnWorker = {
                coordinator.stopIfActiveOrPending("screen_off")
                true to ScreenRecordState(recording = true, outputPath = "/movies/b.mp4")
            },
            stopOnWorker = { reason ->
                stopReasons += reason
                ScreenRecordQueryResult.Ok(ScreenRecordState(recording = false, outputPath = "/movies/b.mp4"))
            },
            currentOutputPath = { null },
            scanOutputFile = { scanned += it },
            onCancelPoll = {},
            onStarted = { publishedActive = true },
            onStartFailed = {},
            onStopped = { publishedActive = false },
        )

        coordinator.start(ScreenRecordState.RECORD_TARGET_BOTH)
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()

        assertEquals(listOf("screen_off"), stopReasons)
        assertEquals(listOf("/movies/b.mp4"), scanned)
        assertFalse(publishedActive)
    }

    @Test
    fun screenOffBeforeMainPublishesStartCancelsPublishAndStopsWorker() {
        val workerQueue = ArrayDeque<() -> Unit>()
        val mainQueue = ArrayDeque<() -> Unit>()
        val stopReasons = mutableListOf<String>()
        var startedCount = 0
        var publishedActive = false

        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { mainQueue.add(it) },
            startOnWorker = {
                true to ScreenRecordState(recording = true, outputPath = "/movies/c.mp4")
            },
            stopOnWorker = { reason ->
                stopReasons += reason
                ScreenRecordQueryResult.Ok(ScreenRecordState(recording = false, outputPath = "/movies/c.mp4"))
            },
            currentOutputPath = { null },
            scanOutputFile = {},
            onCancelPoll = {},
            onStarted = {
                startedCount++
                publishedActive = true
            },
            onStartFailed = {},
            onStopped = { publishedActive = false },
        )

        coordinator.start(ScreenRecordState.RECORD_TARGET_TOP)
        workerQueue.removeFirst().invoke()
        assertEquals(1, mainQueue.size)

        coordinator.stopIfActiveOrPending("screen_off")

        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()

        assertEquals(0, startedCount)
        assertEquals(listOf("screen_off"), stopReasons)
        assertFalse(publishedActive)
    }

    @Test
    fun screenOffWhenIdleDoesNotCallWorkerStop() {
        val workerQueue = ArrayDeque<() -> Unit>()
        var workerStops = 0

        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { it() },
            startOnWorker = { null },
            stopOnWorker = {
                workerStops++
                ScreenRecordQueryResult.WorkerDead
            },
            currentOutputPath = { null },
            scanOutputFile = {},
            onCancelPoll = {},
            onStarted = {},
            onStartFailed = {},
            onStopped = {},
        )

        coordinator.stopIfActiveOrPending("screen_off")
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()

        assertEquals(0, workerStops)
    }

    @Test
    fun normalStartPublishesState() {
        val workerQueue = ArrayDeque<() -> Unit>()
        val mainQueue = ArrayDeque<() -> Unit>()
        var publishedState: ScreenRecordState? = null

        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { mainQueue.add(it) },
            startOnWorker = {
                true to ScreenRecordState(recording = true, outputPath = "/movies/d.mp4")
            },
            stopOnWorker = { ScreenRecordQueryResult.WorkerDead },
            currentOutputPath = { publishedState?.outputPath },
            scanOutputFile = {},
            onCancelPoll = {},
            onStarted = { publishedState = it },
            onStartFailed = {},
            onStopped = { publishedState = ScreenRecordState(recording = false) },
        )

        coordinator.start(ScreenRecordState.RECORD_TARGET_TOP)
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()

        assertTrue(publishedState?.recording == true)
        assertEquals("/movies/d.mp4", publishedState?.outputPath)
    }

    @Test
    fun failedStopOnLiveWorkerKeepsRecordingActiveAndResumesPolling() {
        val workerQueue = ArrayDeque<() -> Unit>()
        val mainQueue = ArrayDeque<() -> Unit>()
        var publishedActive = false
        var stopFailedCount = 0
        var resumePollCount = 0
        val scanned = mutableListOf<String>()
        var stopResult: ScreenRecordQueryResult = ScreenRecordQueryResult.TransactFailed

        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { mainQueue.add(it) },
            startOnWorker = {
                true to ScreenRecordState(recording = true, outputPath = "/movies/e.mp4")
            },
            stopOnWorker = { stopResult },
            currentOutputPath = { "/movies/e.mp4" },
            scanOutputFile = { scanned += it },
            onCancelPoll = {},
            onResumePoll = { resumePollCount++ },
            onStarted = { publishedActive = true },
            onStartFailed = {},
            onStopped = { publishedActive = false },
            onStopFailed = { stopFailedCount++ },
        )

        coordinator.start(ScreenRecordState.RECORD_TARGET_TOP)
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()
        assertTrue(publishedActive)

        // First stop fails on live binder -> recording stays active, file not scanned, poll resumed.
        coordinator.stop("user")
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()

        assertTrue(publishedActive)
        assertEquals(1, stopFailedCount)
        assertEquals(1, resumePollCount)
        assertTrue(scanned.isEmpty())

        // Retry stop succeeds -> clears badge and scans output.
        stopResult = ScreenRecordQueryResult.Ok(ScreenRecordState(recording = false, outputPath = "/movies/e.mp4"))
        coordinator.stop("user")
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()

        assertFalse(publishedActive)
        assertEquals(listOf("/movies/e.mp4"), scanned)
    }

    @Test
    fun stopWhenWorkerIsDeadClearsStateAndNotifiesWorkerLost() {
        val workerQueue = ArrayDeque<() -> Unit>()
        val mainQueue = ArrayDeque<() -> Unit>()
        var publishedActive = true
        var workerLostCount = 0
        val scanned = mutableListOf<String>()

        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { mainQueue.add(it) },
            startOnWorker = { null },
            stopOnWorker = { ScreenRecordQueryResult.WorkerDead },
            currentOutputPath = { "/movies/f.mp4" },
            scanOutputFile = { scanned += it },
            onCancelPoll = {},
            onStarted = { publishedActive = true },
            onStartFailed = {},
            onStopped = { publishedActive = false },
            onWorkerLost = { workerLostCount++ },
        )

        coordinator.stop("user")
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()

        assertFalse(publishedActive)
        assertEquals(1, workerLostCount)
        assertEquals(listOf("/movies/f.mp4"), scanned)
    }

    @Test
    fun startFailurePropagatesLowStorageReason() {
        val workerQueue = ArrayDeque<() -> Unit>()
        var failedState: ScreenRecordState? = null

        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { it() },
            startOnWorker = {
                false to ScreenRecordState(recording = false, lastStopReason = ThorPanelService.STOP_REASON_LOW_STORAGE)
            },
            stopOnWorker = { ScreenRecordQueryResult.WorkerDead },
            currentOutputPath = { null },
            scanOutputFile = {},
            onCancelPoll = {},
            onStarted = {},
            onStartFailed = { failedState = it },
            onStopped = {},
        )

        coordinator.start(ScreenRecordState.RECORD_TARGET_TOP)
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()

        assertEquals(ThorPanelService.STOP_REASON_LOW_STORAGE, failedState?.lastStopReason)
    }

    @Test
    fun reservedStartCancelledBeforeDelayDoesNotStartAndBlocksDuplicates() {
        val workerQueue = ArrayDeque<() -> Unit>()
        var starts = 0
        val startingEvents = mutableListOf<Boolean>()

        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { workerQueue.add(it) },
            postMain = { it() },
            startOnWorker = {
                starts++
                true to ScreenRecordState(recording = true)
            },
            stopOnWorker = { ScreenRecordQueryResult.WorkerDead },
            currentOutputPath = { null },
            scanOutputFile = {},
            onCancelPoll = {},
            onStarted = {},
            onStartFailed = {},
            onStopped = {},
            onStartingChanged = { startingEvents += it },
        )

        val gen = coordinator.reserveStart()
        assertTrue(gen != null)
        // Duplicate reservation while pending must be rejected.
        assertEquals(null, coordinator.reserveStart())
        assertEquals(listOf(true), startingEvents)

        // Screen-off during the hide delay cancels the reserved start.
        coordinator.stopIfActiveOrPending("screen_off")
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()
        coordinator.startReserved(gen!!, ScreenRecordState.RECORD_TARGET_BOTTOM)
        while (workerQueue.isNotEmpty()) workerQueue.removeFirst().invoke()

        assertEquals(0, starts)
        assertEquals(listOf(true, false), startingEvents)
    }

    /** The player taps Stop between the recording's own end and the poll that would have said so. */
    @Test
    fun stoppingARecordingThatAlreadyEndedPassesOnWhy() {
        val reasons = mutableListOf<String?>()
        val coordinator = ScreenRecordCoordinator(
            enqueueWorker = { it() },
            postMain = { it() },
            startOnWorker = { true to ScreenRecordState(recording = true, outputPath = "/movies/a.mp4") },
            stopOnWorker = {
                ScreenRecordQueryResult.Ok(
                    ScreenRecordState(recording = false, outputPath = "/movies/a.mp4", lastStopReason = "low_storage"),
                )
            },
            currentOutputPath = { null },
            scanOutputFile = {},
            onCancelPoll = {},
            onStarted = {},
            onStartFailed = {},
            onStopped = { reasons += it },
        )
        coordinator.start(ScreenRecordState.RECORD_TARGET_TOP)
        coordinator.stop("user")
        assertEquals(listOf<String?>("low_storage"), reasons)
    }
}
