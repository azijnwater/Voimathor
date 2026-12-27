package fi.voima.thor.panel.service

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.DeadObjectException
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.core.str
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.root.PanelWorkerClient
import fi.voima.thor.panel.root.ScreenRecordState
import fi.voima.thor.panel.root.WorkerProtocol
import fi.voima.thor.timeToGoWrong
import fi.voima.thor.waitUntil
import java.io.File
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Making the PNGs takes seconds. The panel and its buttons wait only until the pixels are in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScreenshotSaveTest {
    /** Takes a picture at once and saves it when [mayFinish] opens. */
    private class SlowWorker : Binder() {
        @Volatile var mayFinish = CountDownLatch(1)
        @Volatile var saveWorks = true
        @Volatile var takeWorks = true
        @Volatile var exited = false
        /** What it says about a recording once the picture is saved. */
        @Volatile var recording = WorkerProtocol.RECORDING_NO
        val taken = AtomicInteger()
        /** The numbers of the screenshots whose pixels it still has. */
        val held: MutableSet<Int> = ConcurrentHashMap.newKeySet()

        override fun isBinderAlive() = !exited

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WorkerProtocol.DESCRIPTOR)
            val answer = when (code) {
                WorkerProtocol.TX_PING -> WorkerProtocol.PROTOCOL_VERSION
                WorkerProtocol.TX_CAPTURE_SCREENSHOT -> if (takeWorks) {
                    held += data.readInt()
                    taken.incrementAndGet()
                    1
                } else {
                    0
                }
                WorkerProtocol.TX_SAVE_SCREENSHOT -> {
                    val id = data.readInt()
                    val hasFile = (1..3).any { data.readInt() != 0 }
                    if (hasFile) mayFinish.await(30, TimeUnit.SECONDS)
                    if (exited) throw DeadObjectException()
                    if (held.remove(id) && hasFile && saveWorks) 1 else 0
                }
                else -> 1
            }
            reply?.writeNoException()
            reply?.writeInt(answer)
            if (code == WorkerProtocol.TX_SAVE_SCREENSHOT) reply?.writeInt(recording)
            return true
        }
    }

    class Gallery : ContentProvider() {
        val published = AtomicInteger()
        val deleted = AtomicInteger()
        @Volatile var refuses = false
        private val made = AtomicInteger()

        override fun onCreate() = true
        override fun insert(uri: Uri, values: ContentValues?): Uri? =
            if (refuses) null else ContentUris.withAppendedId(uri, made.incrementAndGet().toLong())
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(
            File(context!!.cacheDir, "shot${uri.lastPathSegment}.png"),
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE,
        )
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?): Int { published.incrementAndGet(); return 1 }
        override fun delete(uri: Uri, where: String?, args: Array<String>?): Int { deleted.incrementAndGet(); return 1 }
        override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?) = null
        override fun getType(uri: Uri): String? = null
    }

    private val runtime = PanelRuntime.get(ApplicationProvider.getApplicationContext<Context>())
    private val worker = SlowWorker()
    private lateinit var gallery: Gallery
    private lateinit var rootBefore: RootTransport
    private lateinit var listening: Job
    private val messages = CopyOnWriteArrayList<String>()
    private var reopened = 0
    private val soundBefore = runtime.screenshotSound
    private val sounds = AtomicInteger()
    @Volatile private var soundsOn = true

    @Before fun openPanel() {
        gallery = Robolectric.setupContentProvider(Gallery::class.java, "media")
        rootBefore = RootClient.shared.transport
        runtime.bridge.worker.shutdown()
        RootClient.shared.transport = RootTransport { PanelWorkerClient.onBinderReceived(worker); null }
        // A worker is started at most every 1.5 s.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        listening = runtime.scope.launch { runtime.toasts.collect { messages += it } }
        runtime.screenshotSound = ScreenshotSound({ soundsOn }, gameOpen = { false }, replayRuns = { false }) { sounds.incrementAndGet() }
        runtime.screenshotTargetMode = ScreenshotTarget.BOTTOM.value
        runtime.onRequestDismissOverlay = { runtime.onOverlayVisibilityChanged(false) }
        runtime.onRequestReshowOverlay = { reopened++; runtime.onOverlayVisibilityChanged(true) }
        runtime.onOverlayVisibilityChanged(true)
    }

    @After fun release() {
        worker.mayFinish.countDown()
        buttonsAnswer()
        listening.cancel()
        runtime.screenshotSound = soundBefore
        runtime.setRecordingStarting(false)
        runtime.updateRecordingState(ScreenRecordState())
        runtime.onOverlayVisibilityChanged(false)
        runtime.onRequestDismissOverlay = null
        runtime.onRequestReshowOverlay = null
        runtime.bridge.worker.shutdown()
        RootClient.shared.transport = rootBefore
    }

    private fun wait(what: String, done: () -> Boolean) =
        waitUntil(what, between = { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS) }, done = done)

    /** Swap Screens, Clear All Tasks and Recent apps go through this queue. */
    private fun buttonsAnswer() {
        val done = CountDownLatch(1)
        runtime.prefs.writeAsync(done::countDown)
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    @Test fun thePanelIsBackBeforeThePictureIsSaved() {
        runtime.takeScreenshot()
        wait("the panel to come back") { reopened == 1 }
        buttonsAnswer()
        assertEquals("nothing is said before it is saved", emptyList<String>(), messages.toList())
        assertEquals(0, gallery.published.get())

        worker.mayFinish.countDown()
        wait("the message") { messages.isNotEmpty() }
        assertEquals(listOf(str(R.string.screenshot_saved)), messages.toList())
        assertEquals(1, gallery.published.get())
    }

    @Test fun aSecondScreenshotDuringASaveIsTakenAtOnce() {
        runtime.takeScreenshot()
        wait("the panel to come back") { reopened == 1 }
        runtime.takeScreenshot()
        wait("the panel to come back again") { reopened == 2 }
        assertEquals(2, worker.taken.get())

        worker.mayFinish.countDown()
        wait("both messages") { messages.size == 2 }
        assertEquals(2, gallery.published.get())
    }

    @Test fun aSaveThatFailsSaysSoAndTheNextOneWorks() {
        worker.saveWorks = false
        worker.mayFinish.countDown()
        runtime.takeScreenshot()
        wait("the message") { messages.isNotEmpty() }
        assertEquals(listOf(str(R.string.screenshot_failed)), messages.toList())
        assertEquals("no half picture stays", 0 to 1, gallery.published.get() to gallery.deleted.get())

        worker.saveWorks = true
        runtime.takeScreenshot()
        wait("the next message") { messages.size == 2 }
        assertEquals(str(R.string.screenshot_saved), messages.last())
    }

    /** The pixels of both screens are 14 MB. */
    @Test fun aThirdIsNotTakenWhileTwoAreHeld() {
        repeat(2) {
            runtime.takeScreenshot()
            wait("the panel to come back") { reopened == it + 1 }
        }
        runtime.takeScreenshot()
        shadowOf(Looper.getMainLooper()).idleFor(PanelRuntime.CAPTURE_HIDE_DELAY_MS + 50, TimeUnit.MILLISECONDS)
        timeToGoWrong(200)
        assertEquals(2, worker.held.size)

        worker.mayFinish.countDown()
        wait("all three messages") { messages.size == 3 }
        assertEquals(3, gallery.published.get())
        assertEquals(emptySet<Int>(), worker.held.toSet())
    }

    /** A worker with a save that hangs for too long exits. */
    @Test fun screenshotsWorkAgainAfterAWorkerWithAHungSaveExited() {
        repeat(2) {
            runtime.takeScreenshot()
            wait("the panel to come back") { reopened == it + 1 }
        }
        worker.exited = true
        worker.mayFinish.countDown()
        wait("both messages") { messages.size == 2 }
        assertEquals(setOf(str(R.string.screenshot_failed)), messages.toSet())
        assertEquals("no half picture stays", 0, gallery.published.get())

        worker.exited = false
        // A worker is started at most every 1.5 s.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        runtime.takeScreenshot()
        wait("the next message") { messages.size == 3 }
        assertEquals(str(R.string.screenshot_saved), messages.last())
    }

    @Test fun aPictureThatCannotGoAnywhereIsLetGo() {
        gallery.refuses = true
        runtime.takeScreenshot()
        wait("the message") { messages.isNotEmpty() }
        assertEquals(listOf(str(R.string.screenshot_failed)), messages.toList())
        assertEquals(1, worker.taken.get())
        assertEquals(emptySet<Int>(), worker.held.toSet())
    }

    @Test fun aScreenThatCannotBeTakenSaysSoAndBringsThePanelBack() {
        worker.takeWorks = false
        repeat(3) {
            runtime.takeScreenshot()
            wait("the panel to come back") { reopened == it + 1 }
        }
        wait("the messages") { messages.size == 3 }
        assertEquals(setOf(str(R.string.screenshot_failed)), messages.toSet())
        assertEquals("no file was made", 0, gallery.deleted.get() + gallery.published.get())
        timeToGoWrong(200)
        assertEquals("no sound for a screenshot that isn't there", 0, sounds.get())
    }

    /** Takes a screenshot that is saved, or not, and says how often the sound played for it. */
    private fun soundsForAScreenshot(): Int {
        val before = sounds.get()
        val said = messages.size
        worker.mayFinish.countDown()
        runtime.takeScreenshot()
        wait("the message") { messages.size == said + 1 }
        timeToGoWrong(200)
        return sounds.get() - before
    }

    @Test fun theSoundPlaysOnceWhenThePictureIsSaved() {
        runtime.takeScreenshot()
        wait("the panel to come back") { reopened == 1 }
        timeToGoWrong(200)
        assertEquals("not before it is saved", 0, sounds.get())

        worker.mayFinish.countDown()
        wait("the sound") { sounds.get() > 0 }
        timeToGoWrong(200)
        assertEquals(1, sounds.get())
        assertEquals(listOf(str(R.string.screenshot_saved)), messages.toList())
    }

    @Test fun aSaveThatFailsHasNoSound() {
        worker.saveWorks = false
        assertEquals(0, soundsForAScreenshot())
        assertEquals(str(R.string.screenshot_failed), messages.last())
        worker.saveWorks = true
        gallery.refuses = true
        assertEquals("no file to save into", 0, soundsForAScreenshot())
    }

    @Test fun withSoundsOffAScreenshotIsSilent() {
        soundsOn = false
        assertEquals(0, soundsForAScreenshot())
        assertEquals(str(R.string.screenshot_saved), messages.last())
    }

    @Test fun aRecordingTheWorkerSeesKeepsItSilent() {
        worker.recording = WorkerProtocol.RECORDING_YES
        assertEquals("another app records", 0, soundsForAScreenshot())
        worker.recording = WorkerProtocol.RECORDING_UNKNOWN
        assertEquals("Android didn't say", 0, soundsForAScreenshot())
        worker.recording = WorkerProtocol.RECORDING_NO
        assertEquals(1, soundsForAScreenshot())
    }

    @Test fun ourOwnRecordingKeepsItSilent() {
        runtime.setRecordingStarting(true)
        assertEquals("a recording is starting", 0, soundsForAScreenshot())
        runtime.updateRecordingState(ScreenRecordState(recording = true))
        runtime.setRecordingStarting(false)
        assertEquals("a recording runs", 0, soundsForAScreenshot())
        runtime.updateRecordingState(ScreenRecordState())
        assertEquals(1, soundsForAScreenshot())
    }
}
