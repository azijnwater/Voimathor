package fi.voima.thor.dual

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.controls.OverviewProxyBinder
import fi.voima.thor.panel.model.DisplayMode

/** What the Home button and the Home shortcuts open on each screen. Android's own home app setting stays as it is. */
internal object HomeApps {
    /** The start of [picked] on [display], or null when nothing is picked or the app isn't there any more. */
    fun startOf(context: Context, picked: String?, display: Int): Intent? {
        if (picked == null) return null
        val pm = context.packageManager
        fun own(category: String) = home(category).setPackage(picked).takeIf { pm.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY) != null }
        return (if (display == Thor.BOTTOM_DISPLAY) own(Intent.CATEGORY_SECONDARY_HOME) else null)
            ?: pm.getLaunchIntentForPackage(picked)
            // Some launchers have no icon of their own.
            ?: own(Intent.CATEGORY_HOME)
    }

    /** Android's own home on [display]. The bottom screen has one apart: the top one's usually runs only once. */
    fun androidsOwn(context: Context, display: Int): Intent {
        if (display != Thor.BOTTOM_DISPLAY) return home(Intent.CATEGORY_HOME)
        val launcher = OverviewProxyBinder.resolveHomePackage(context)
        val forBottom = context.packageManager.queryIntentActivities(home(Intent.CATEGORY_SECONDARY_HOME), PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo }
        val own = forBottom.firstOrNull { it.packageName == launcher }
            ?: forBottom.firstOrNull { it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
            ?: return home(Intent.CATEGORY_HOME)
        return home(Intent.CATEGORY_SECONDARY_HOME).setPackage(own.packageName)
    }

    /** Whether [app] has a home screen of its own, and isn't just an app that was picked for Home. */
    fun hasHomeScreen(context: Context, app: String): Boolean = listOf(Intent.CATEGORY_HOME, Intent.CATEGORY_SECONDARY_HOME).any {
        context.packageManager.queryIntentActivities(home(it).setPackage(app), 0).isNotEmpty()
    }

    /** The screens of [wanted] that are on. The top one comes last: the buttons go to the screen something opened on last. */
    fun screensOn(wanted: Set<Int>, displayMode: Int): List<Int> = listOf(Thor.BOTTOM_DISPLAY, Thor.TOP_DISPLAY).filter {
        it in wanted && displayMode != if (it == Thor.TOP_DISPLAY) DisplayMode.BOTTOM_ONLY else DisplayMode.TOP_ONLY
    }

    private fun home(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)
}
