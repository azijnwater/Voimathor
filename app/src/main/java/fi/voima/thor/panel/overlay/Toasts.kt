package fi.voima.thor.panel.overlay

import android.content.Context
import fi.voima.thor.power.overlay.Notices

/** Short notices from the app's pages, shown in the shared [Notices] banner like every other Voimathor message. */
object Toasts {
    fun show(context: Context, text: String) = Notices.show(context, text)
}
