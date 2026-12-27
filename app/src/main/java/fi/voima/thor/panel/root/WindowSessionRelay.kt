package fi.voima.thor.panel.root

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * Both ends of [WorkerProtocol.TX_WINDOW_SESSION_TRANSACT], which lets the app add a type 2021 window: the app
 * hands an IWindowSession transaction to a UID 0 process, the root helper ([HelperWindowRelay]) or the worker, which
 * sends it to the session as root.
 *
 * The parcels are copied live with [Parcel.appendFrom]: an add carries the IWindow Binder and its reply an
 * InputChannel fd, and [Parcel.marshall] refuses parcels holding either.
 *
 * Wire format after the interface token: session Binder, code, flags, then the session parcel as is. The reply
 * is an ok flag followed by the session's reply as is.
 */
internal object WindowSessionRelay {
    private const val TAG = "WindowSessionRelay"
    const val SESSION_DESCRIPTOR = "android.view.IWindowSession"

    /** The transactions that add a window, the only ones relayed. Readable in a root process only, and empty elsewhere. */
    val addCodes: Set<Int> by lazy {
        val codes = mutableSetOf<Int>()
        runCatching {
            for (field in Class.forName("android.view.IWindowSession\$Stub").declaredFields) {
                if (field.name.startsWith("TRANSACTION_addToDisplay")) {
                    field.isAccessible = true
                    codes += field.getInt(null)
                }
            }
        }
        codes
    }

    /**
     * App side. True when the worker delivered the transaction and [reply] holds the session's reply, false
     * when the worker refused it, null when the worker could not be reached.
     */
    fun send(worker: IBinder, session: IBinder, code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean? {
        val workerData = Parcel.obtain()
        val workerReply = Parcel.obtain()
        return try {
            workerData.writeInterfaceToken(WorkerProtocol.DESCRIPTOR)
            workerData.writeStrongBinder(session)
            workerData.writeInt(code)
            workerData.writeInt(flags)
            workerData.appendFrom(data, 0, data.dataSize())
            if (!worker.transact(WorkerProtocol.TX_WINDOW_SESSION_TRANSACT, workerData, workerReply, 0)) {
                return null
            }
            workerReply.readException()
            if (workerReply.readInt() == 0) return false
            val rest = workerReply.dataAvail()
            if (reply != null && rest > 0) {
                val start = reply.dataPosition()
                reply.appendFrom(workerReply, workerReply.dataPosition(), rest)
                reply.setDataPosition(start)
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Relay of window session transaction $code failed", t)
            null
        } finally {
            workerData.recycle()
            workerReply.recycle()
        }
    }

    /** Worker side: [data] is positioned after the interface token. Always writes a reply. */
    fun forward(session: IBinder?, code: Int, flags: Int, data: Parcel, reply: Parcel?, allowedCodes: Set<Int>) {
        val allowed = session != null &&
            code in allowedCodes &&
            runCatching { session.interfaceDescriptor }.getOrNull() == SESSION_DESCRIPTOR
        if (!allowed) {
            Log.w(TAG, "Refused window session transaction $code")
            reply?.writeNoException()
            reply?.writeInt(0)
            return
        }
        val fwdData = Parcel.obtain()
        val fwdReply = Parcel.obtain()
        val token = Binder.clearCallingIdentity()
        try {
            fwdData.appendFrom(data, data.dataPosition(), data.dataAvail())
            fwdData.setDataPosition(0)
            fwdData.enforceInterface(SESSION_DESCRIPTOR)
            fwdData.setDataPosition(0)
            val ok = session!!.transact(code, fwdData, fwdReply, flags)
            reply?.writeNoException()
            reply?.writeInt(if (ok) 1 else 0)
            if (ok && reply != null && fwdReply.dataSize() > 0) reply.appendFrom(fwdReply, 0, fwdReply.dataSize())
        } catch (t: Throwable) {
            Log.w(TAG, "Window session transaction $code failed", t)
            reply?.writeNoException()
            reply?.writeInt(0)
        } finally {
            Binder.restoreCallingIdentity(token)
            fwdData.recycle()
            fwdReply.recycle()
        }
    }
}
