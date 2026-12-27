package fi.voima.thor.panel.root

import android.os.Parcel
import android.util.Log
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowLog

/** The worker's own black windows over a screen that is off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WorkerCoverTest {
    private val worker = PanelWorkerMain.WorkerBinder()

    private fun ask(screen: Int, blank: Boolean): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        ShadowBinder.setCallingUid(0)
        try {
            data.writeInterfaceToken(WorkerProtocol.DESCRIPTOR)
            data.writeInt(if (blank) 1 else 0)
            data.writeInt(if (blank) 1 else 0)
            assertTrue(worker.transact(screen, data, reply, 0))
            reply.readException()
            return reply.readInt()
        } finally {
            ShadowBinder.reset()
            data.recycle()
            reply.recycle()
        }
    }

    @After fun uncover() {
        ask(WorkerProtocol.TX_SET_TOP_SCREEN_BLANKED, blank = false)
        ask(WorkerProtocol.TX_SET_BOTTOM_SCREEN_BLANKED, blank = false)
    }

    @Test fun aCoverThatIsShownIsReported() {
        assertEquals(1, ask(WorkerProtocol.TX_SET_TOP_SCREEN_BLANKED, blank = true))
        assertEquals("it is there already", 1, ask(WorkerProtocol.TX_SET_TOP_SCREEN_BLANKED, blank = true))
        assertEquals(1, ask(WorkerProtocol.TX_SET_TOP_SCREEN_BLANKED, blank = false))
    }

    /** The bottom screen doesn't exist here. */
    @Test fun aCoverThatCouldNotBeShownIsNotReportedAsShown() {
        ShadowLog.clear()
        assertEquals(0, ask(WorkerProtocol.TX_SET_BOTTOM_SCREEN_BLANKED, blank = true))
        assertTrue(ShadowLog.getLogs().any { it.type == Log.WARN && it.tag == "PanelWorkerMain" && "bottom" in it.msg })
        assertEquals("nothing to take away", 1, ask(WorkerProtocol.TX_SET_BOTTOM_SCREEN_BLANKED, blank = false))
    }
}
