package fi.voima.thor.dual

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTilesContract
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Close Game ends the game without saving, so only a press that answers the question may do it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CloseGameTileTest {
    private val closed: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val asked = CountDownLatch(1)
    private val answer = CountDownLatch(1)

    @Before fun aGameOnTheTopScreen() {
        RootClient.shared.transport = RootTransport { command ->
            when {
                command.startsWith("cmd activity stack list") -> {
                    asked.countDown()
                    answer.await(5, TimeUnit.SECONDS)
                    ("RootTask id=7 bounds=[0,0][1920,1080] displayId=0 userId=0|" +
                        "taskId=7: com.game/.Main visible=true topActivity=ComponentInfo{com.game/com.game.Main}|").toByteArray()
                }
                command.startsWith("am force-stop") -> { closed += command; null }
                else -> null
            }
        }
        HostTilesContract.delegate = null
        HostPanelTiles.install(ApplicationProvider.getApplicationContext<Context>())
    }

    @After fun reset() {
        answer.countDown()
        HostTilesContract.delegate?.onPanelHidden()
        HostTilesContract.delegate = null
        RootClient.shared.transport = BinderTransport
    }

    private val tile get() = HostTilesContract.delegate!!
    private fun asking() = tile.tiles.value.getValue(HostTileId.CLOSE_GAME).active

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!done()) {
            assertTrue("timed out waiting for $what", System.nanoTime() < end)
            Thread.sleep(10)
        }
    }

    @Test fun aDoubleTapAsksAndDoesNotClose() {
        tile.press(HostTileId.CLOSE_GAME)
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        tile.press(HostTileId.CLOSE_GAME) // Before the tile could ask anything.
        answer.countDown()

        until("the question or a close") { asking() || closed.isNotEmpty() }
        Thread.sleep(300) // Time for the second press to be handled.
        assertEquals(emptyList<String>(), closed.toList())
        assertTrue("the question still stands", asking())
    }

    @Test fun aPressOnTheQuestionCloses() {
        answer.countDown()
        tile.press(HostTileId.CLOSE_GAME)
        until("the question") { asking() }
        tile.press(HostTileId.CLOSE_GAME) // The second half of a slower double tap.
        Thread.sleep(200)
        assertEquals(emptyList<String>(), closed.toList())

        ShadowSystemClock.advanceBy(Duration.ofMillis(HostPanelTiles.DOUBLE_TAP_MS))
        tile.press(HostTileId.CLOSE_GAME)
        until("the close") { closed.isNotEmpty() }
        assertTrue(closed.single().contains("com.game"))
        assertFalse(asking())
    }
}
