package fi.voima.thor.sleep

import android.content.Context
import android.os.Process
import fi.voima.thor.core.root.RootExec

enum class WakeCause { POWER_BUTTON, LID, CHARGER, BUTTON, APP, TURNED_OFF }

/** What ended a sleep. [pkg] is the app that turned the screen on, for [WakeCause.APP] only. */
data class WokenBy(val cause: WakeCause, val pkg: String? = null) {
    override fun toString() = listOfNotNull(cause.name, pkg).joinToString(":")

    companion object {
        fun of(text: String?): WokenBy? {
            val cause = WakeCause.entries.firstOrNull { it.name == text?.substringBefore(':') } ?: return null
            val pkg = text!!.substringAfter(':', "").ifEmpty { null }
            return if ((cause == WakeCause.APP) == (pkg != null)) WokenBy(cause, pkg) else null
        }
    }
}

/** Android says why it turned the screen on only in its own log: the newest such line is the wake that just happened. */
class WakeReader(context: Context, private val shell: RootExec, private val front: () -> String?) {
    private val app = context.applicationContext

    /** [WakeCause.APP] when Android turned the screen on for an app's window, such as an alarm clock's: then it is in front. */
    fun read(): WokenBy? = parse(shell.exec(COMMAND).getOrNull().orEmpty()) { uid ->
        val pkg = if (uid == Process.SYSTEM_UID) front() else app.packageManager.getPackagesForUid(uid)?.firstOrNull()
        pkg?.takeIf { it != app.packageName }
    }

    companion object {
        internal const val COMMAND = "logcat -d -b system -s PowerGroup:I PowerManagerService:I | grep 'Waking up' | tail -n 1"
        private val LINE = Regex("Waking up .*uid=(\\d+), reason=(\\w+), details=(\\S*)")

        /** Null for a cause a player can't do anything with, such as Android itself. */
        internal fun parse(line: String, packageOf: (uid: Int) -> String?): WokenBy? {
            val (uid, reason, details) = LINE.find(line)?.destructured ?: return null
            return when (reason) {
                "WAKE_REASON_POWER_BUTTON" -> WokenBy(WakeCause.POWER_BUTTON)
                "WAKE_REASON_LID" -> WokenBy(WakeCause.LID)
                "WAKE_REASON_PLUGGED_IN" -> WokenBy(WakeCause.CHARGER)
                "WAKE_REASON_WAKE_KEY" -> WokenBy(WakeCause.BUTTON)
                "WAKE_REASON_APPLICATION" -> uid.toInt()
                    .takeIf { it >= Process.FIRST_APPLICATION_UID || it == Process.SYSTEM_UID && ":TURN_ON:" in details }
                    ?.let(packageOf)?.let { WokenBy(WakeCause.APP, it) }
                else -> null
            }
        }
    }
}
