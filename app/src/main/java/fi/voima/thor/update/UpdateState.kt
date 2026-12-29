package fi.voima.thor.update

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.ui.EnglishLines

/** Where the updater is. One value at a time; the Updates row shows it. */
sealed interface UpdateState {
    /** A build that never checks, downloads or installs, and what its Updates row says. */
    enum class Off(@StringRes private val titleRes: Int, @StringRes private val detailRes: Int) : UpdateState {
        /** A build installed over ADB stays. */
        DEBUG(R.string.off_in_debug_builds, R.string.install_a_release_build_to_get_updates),
        /** Regular releases don't run on a Thor Lite. */
        LITE(R.string.this_test_version_doesnt_update_itself, R.string.look_for_a_newer_thor_lite_test_on),
        /** A test build for another device, handed out by hand. */
        TEST(R.string.this_test_version_doesnt_update_itself, R.string.look_for_a_newer_test_on_discord);

        val title: String get() = str(titleRes)
        val detail: String get() = str(detailRes)
    }
    /** Not checked since Voimathor started. */
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    /** On Stable with a nightly above the newest full release installed. Nothing is offered until a full release passes it. */
    data class AheadOfStable(val installed: Version) : UpdateState
    /** Like [AheadOfStable], but [stable] has a rebuild to go back to whose settings format differs from the installed one. */
    data class SwitchLater(val installed: Version, val stable: Version) : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val bytes: Long) : UpdateState
    /** Downloaded and verified; waits for the user's Install. */
    data class Ready(val release: Release) : UpdateState
    data class Installing(val release: Release) : UpdateState
    data class Failed(val problem: UpdateProblem, val detail: String? = null) : UpdateState
}

/** The release an Update, Install or Switch acts on. */
internal fun UpdateState.offered(): Release? = when (this) {
    is UpdateState.Available -> release
    is UpdateState.Ready -> release
    else -> null
}

/** What is on the top screen when the updater wants to install. */
sealed interface TopApp {
    /** Root did not answer, so nothing is known. */
    data object Unknown : TopApp
    /** Only the launcher (or Voimathor, or the system UI). */
    data object None : TopApp
    data class Open(val packageName: String) : TopApp
}

/**
 * Whether to post the "ready" notification now: only with auto-update on, the screen on, Voimathor's window closed (it
 * asks in the window instead) and nothing but the launcher on the top screen, so it never pops up in a game.
 */
fun notifyNow(autoUpdate: Boolean, screenOn: Boolean, appWindowOpen: Boolean, top: TopApp): Boolean =
    autoUpdate && screenOn && !appWindowOpen && top == TopApp.None

/** A "Later" on [key] ([Release.key]): neither the notification nor the window asks about it before [untilMs]. */
data class Snooze(val key: String, val untilMs: Long) {
    /**
     * Not when it ends further ahead than a Later can reach: the clock was set back since. A small correction right after
     * Later doesn't end it.
     */
    fun holds(nowMs: Long): Boolean = untilMs - nowMs in 1..2 * Updater.CHECK_INTERVAL_MS
}

/**
 * The release to ask the user about, or null: a downloaded one ([UpdateState.Ready]) that [channel] takes, or a way
 * back to Stable as soon as it is offered. Not while [snooze] holds for it.
 */
fun askFor(state: UpdateState, channel: UpdateChannel, snooze: Snooze?, nowMs: Long): Release? {
    val release = when (state) {
        is UpdateState.Ready -> state.release.takeIf { channel.takes(it) }
        is UpdateState.Available -> state.release.takeIf { it.toStable }
        else -> null
    } ?: return null
    return release.takeUnless { snooze != null && snooze.key == release.key && snooze.holds(nowMs) }
}

/**
 * Whether Android installs an APK with [code] and [name] over the installed [installedCode] and [installedName]. A
 * lower code never installs. An equal code installs as an update, so it is taken when the version differs: a nightly's
 * stable rebuild and the nightly carry the same code.
 */
fun takesVersion(code: Long, name: String, installedCode: Long, installedName: String): Boolean =
    code > installedCode || (code == installedCode && name != installedName)

/** A check is due once a day after the last one that reached GitHub. */
fun checkDue(nowMs: Long, lastCheckMs: Long, intervalMs: Long = Updater.CHECK_INTERVAL_MS): Boolean =
    nowMs - lastCheckMs >= intervalMs || nowMs < lastCheckMs

enum class UpdateAction(@StringRes private val labelRes: Int) {
    CHECK(R.string.check_now), UPDATE(R.string.update), INSTALL(R.string.install), SWITCH(R.string.t_switch);

    val label: String get() = str(labelRes)
}

/** The Updates row: its title, the fix line shown only for a problem, and the action its button runs. */
data class UpdateRow(val title: String, val detail: String?, val action: UpdateAction?, val progress: String? = null)

fun UpdateState.row(): UpdateRow = when (this) {
    is UpdateState.Off -> UpdateRow(title, detail, null)
    UpdateState.Idle -> UpdateRow(str(R.string.not_checked_yet), null, UpdateAction.CHECK)
    UpdateState.Checking -> UpdateRow(str(R.string.checking_2), null, null)
    UpdateState.UpToDate -> UpdateRow(str(R.string.up_to_date), null, UpdateAction.CHECK)
    is UpdateState.AheadOfStable -> UpdateRow(
        str(R.string.on_nightly_x, installed), str(R.string.stable_updates_resume_with_the_next_stable), UpdateAction.CHECK,
    )
    is UpdateState.SwitchLater -> UpdateRow(
        str(R.string.on_nightly_x, installed), str(R.string.stable_x_cant_read_this_nightlys_settings, stable), UpdateAction.CHECK,
    )
    is UpdateState.Available ->
        if (release.toStable) UpdateRow(str(R.string.back_to_stable_x, release.version), null, UpdateAction.SWITCH)
        else UpdateRow(str(R.string.version_x_available, release.version), null, UpdateAction.UPDATE)
    is UpdateState.Downloading -> UpdateRow(
        str(R.string.downloading_x, release.label), null, null,
        progress = "${(bytes * 100 / release.apk.size.coerceAtLeast(1)).coerceIn(0, 100)}%",
    )
    is UpdateState.Ready ->
        if (release.toStable) UpdateRow(str(R.string.stable_x_ready, release.version), null, UpdateAction.SWITCH)
        else UpdateRow(str(R.string.version_x_ready, release.version), null, UpdateAction.INSTALL)
    is UpdateState.Installing -> UpdateRow(if (release.toStable) str(R.string.switching_to_stable_x, release.version) else str(R.string.installing_x, release.version), null, null)
    is UpdateState.Failed -> UpdateRow(
        // What to do comes first: the row cuts off a long text at its end.
        problem.title, listOfNotNull(problem.fix, detail?.takeIf { it.isNotBlank() }?.let { EnglishLines(R.array.update_problems).of(it).sentence() }).joinToString(" "), UpdateAction.CHECK,
    )
}

/** How the row names [this]: its version, or "Stable X.Y.Z" for a way back to Stable. */
private val Release.label: String get() = if (toStable) str(R.string.stable_x, version) else "$version"

/** [this] trimmed and ending in a full stop (or another sentence end), so it reads as a sentence of its own. */
private fun String.sentence(): String = trim().let { if (it.last() in ".!?。！？") it else "$it." }
