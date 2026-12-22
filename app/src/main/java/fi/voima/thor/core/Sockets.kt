package fi.voima.thor.core

import android.net.LocalSocket

/**
 * Ends the connection, also while another thread reads from it. Closing alone leaves that read waiting, which keeps the
 * socket open: the process on the other side never sees the end and stays running.
 */
internal fun LocalSocket.hangUp() {
    runCatching { shutdownInput() }
    runCatching { shutdownOutput() }
    close()
}
