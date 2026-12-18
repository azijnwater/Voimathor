package fi.voima.thor.panel.root

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WindowSessionRelayTest {

    private val addCode = IBinder.FIRST_CALL_TRANSACTION + 1

    /** Stands in for the system IWindowSession: reads the add's Binder and int, replies with a result. */
    private inner class FakeSession : Binder() {
        var receivedWindow: IBinder? = null
        var receivedType = 0

        init {
            attachInterface(null, WindowSessionRelay.SESSION_DESCRIPTOR)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != addCode) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(WindowSessionRelay.SESSION_DESCRIPTOR)
            receivedWindow = data.readStrongBinder()
            receivedType = data.readInt()
            reply?.writeNoException()
            reply?.writeInt(0) // WindowManagerGlobal.ADD_OKAY
            reply?.writeStrongBinder(this)
            return true
        }
    }

    /** Stands in for the root worker, wired to the real worker-side forward. */
    private fun fakeWorker(allowed: Set<Int>) = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != WorkerProtocol.TX_WINDOW_SESSION_TRANSACT) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(WorkerProtocol.DESCRIPTOR)
            val session = data.readStrongBinder()
            val txCode = data.readInt()
            val txFlags = data.readInt()
            WindowSessionRelay.forward(session, txCode, txFlags, data, reply, allowed)
            return true
        }
    }

    private fun addParcel(window: IBinder): Parcel = Parcel.obtain().apply {
        writeInterfaceToken(WindowSessionRelay.SESSION_DESCRIPTOR)
        writeStrongBinder(window)
        writeInt(2021)
    }

    @Test
    fun relaysAnAddCarryingABinderBothWays() {
        // The old relay marshalled the parcel to bytes, which throws for parcels holding Binders: every add failed.
        val session = FakeSession()
        val window = Binder()
        val data = addParcel(window)
        val reply = Parcel.obtain()
        try {
            val result = WindowSessionRelay.send(fakeWorker(setOf(addCode)), session, addCode, data, reply, 0)
            assertEquals(true, result)
            assertSame(window, session.receivedWindow)
            assertEquals(2021, session.receivedType)
            reply.readException()
            assertEquals(0, reply.readInt())
            assertSame(session, reply.readStrongBinder())
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @Test
    fun workerRefusesCodesOutsideTheAddList() {
        val session = FakeSession()
        val data = addParcel(Binder())
        val reply = Parcel.obtain()
        try {
            assertEquals(false, WindowSessionRelay.send(fakeWorker(emptySet()), session, addCode, data, reply, 0))
            assertNull(session.receivedWindow)
            assertEquals(0, reply.dataSize())
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @Test
    fun workerRefusesABinderThatIsNotAWindowSession() {
        val data = addParcel(Binder())
        val reply = Parcel.obtain()
        try {
            assertFalse(WindowSessionRelay.send(fakeWorker(setOf(addCode)), Binder(), addCode, data, reply, 0)!!)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @Test
    fun deadWorkerReportsUnreachable() {
        val deadWorker = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int) = false
        }
        val data = addParcel(Binder())
        try {
            assertNull(WindowSessionRelay.send(deadWorker, FakeSession(), addCode, data, Parcel.obtain(), 0))
        } finally {
            data.recycle()
        }
    }
}
