package fi.voima.thor.update

/** Where the updater is. One value at a time; the Updates row shows it. */
sealed interface UpdateState {
    /** A debug build: it never checks, downloads or installs, so a build installed over ADB stays. */
    data object Off : UpdateState
    /** Not checked since Voimathor started. */
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val bytes: Long) : UpdateState
    /** Downloaded and verified; installs when [installNow] allows. */
    data class Ready(val release: Release) : UpdateState
    data class Installing(val release: Release) : UpdateState
    data class Failed(val problem: UpdateProblem, val detail: String? = null) : UpdateState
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
 * Whether to install now. Pressing Install always does. The schedule only installs with auto-update on, the screen
 * on, Voimathor's window closed and nothing but the launcher on the top screen, so a game is never interrupted
 * (installing restarts Voimathor, which restarts the panel, power limits and the replay buffer).
 */
fun installNow(byUser: Boolean, autoUpdate: Boolean, screenOn: Boolean, appWindowOpen: Boolean, top: TopApp): Boolean =
    byUser || (autoUpdate && screenOn && !appWindowOpen && top == TopApp.None)

/** A check is due once a day after the last one that reached GitHub. */
fun checkDue(nowMs: Long, lastCheckMs: Long, intervalMs: Long = Updater.CHECK_INTERVAL_MS): Boolean =
    nowMs - lastCheckMs >= intervalMs || nowMs < lastCheckMs

enum class UpdateAction(val label: String) { CHECK("Check now"), UPDATE("Update"), INSTALL("Install") }

/** The Updates row: its title, the fix line shown only for a problem, and the action its button runs. */
data class UpdateRow(val title: String, val detail: String?, val action: UpdateAction?, val progress: String? = null)

fun UpdateState.row(): UpdateRow = when (this) {
    UpdateState.Off -> UpdateRow("Off in debug builds", "Install a release build to get nightly updates.", null)
    UpdateState.Idle -> UpdateRow("Not checked yet", null, UpdateAction.CHECK)
    UpdateState.Checking -> UpdateRow("Checking", null, null)
    UpdateState.UpToDate -> UpdateRow("Up to date", null, UpdateAction.CHECK)
    is UpdateState.Available -> UpdateRow("Version ${release.version} available", null, UpdateAction.UPDATE)
    is UpdateState.Downloading -> UpdateRow(
        "Downloading ${release.version}", null, null,
        progress = "${(bytes * 100 / release.apk.size.coerceAtLeast(1)).coerceIn(0, 100)}%",
    )
    is UpdateState.Ready -> UpdateRow("Version ${release.version} ready", null, UpdateAction.INSTALL)
    is UpdateState.Installing -> UpdateRow("Installing ${release.version}", null, null)
    is UpdateState.Failed -> UpdateRow(problem.title, listOfNotNull(detail, problem.fix).joinToString(" "), UpdateAction.CHECK)
}
