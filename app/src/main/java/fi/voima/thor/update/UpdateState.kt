package fi.voima.thor.update

/** Where the updater is. One value at a time; the Updates row shows it. */
sealed interface UpdateState {
    /** A debug build: it never checks, downloads or installs, so a build installed over ADB stays. */
    data object Off : UpdateState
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
data class Snooze(val key: String, val untilMs: Long)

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
    return release.takeUnless { snooze != null && snooze.key == release.key && nowMs in 0 until snooze.untilMs }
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

enum class UpdateAction(val label: String) { CHECK("Check now"), UPDATE("Update"), INSTALL("Install"), SWITCH("Switch") }

/** The Updates row: its title, the fix line shown only for a problem, and the action its button runs. */
data class UpdateRow(val title: String, val detail: String?, val action: UpdateAction?, val progress: String? = null)

fun UpdateState.row(): UpdateRow = when (this) {
    UpdateState.Off -> UpdateRow("Off in debug builds", "Install a release build to get updates.", null)
    UpdateState.Idle -> UpdateRow("Not checked yet", null, UpdateAction.CHECK)
    UpdateState.Checking -> UpdateRow("Checking", null, null)
    UpdateState.UpToDate -> UpdateRow("Up to date", null, UpdateAction.CHECK)
    is UpdateState.AheadOfStable -> UpdateRow(
        "On nightly $installed", "Stable updates resume with the next stable release above it.", UpdateAction.CHECK,
    )
    is UpdateState.SwitchLater -> UpdateRow(
        "On nightly $installed", "Stable $stable can't read this nightly's settings. Switch when the next stable is out.", UpdateAction.CHECK,
    )
    is UpdateState.Available ->
        if (release.toStable) UpdateRow("Back to Stable ${release.version}", null, UpdateAction.SWITCH)
        else UpdateRow("Version ${release.version} available", null, UpdateAction.UPDATE)
    is UpdateState.Downloading -> UpdateRow(
        "Downloading ${release.label}", null, null,
        progress = "${(bytes * 100 / release.apk.size.coerceAtLeast(1)).coerceIn(0, 100)}%",
    )
    is UpdateState.Ready ->
        if (release.toStable) UpdateRow("Stable ${release.version} ready", null, UpdateAction.SWITCH)
        else UpdateRow("Version ${release.version} ready", null, UpdateAction.INSTALL)
    is UpdateState.Installing -> UpdateRow(if (release.toStable) "Switching to Stable ${release.version}" else "Installing ${release.version}", null, null)
    is UpdateState.Failed -> UpdateRow(problem.title, listOfNotNull(detail?.takeIf { it.isNotBlank() }?.sentence(), problem.fix).joinToString(" "), UpdateAction.CHECK)
}

/** How the row names [this]: its version, or "Stable X.Y.Z" for a way back to Stable. */
private val Release.label: String get() = if (toStable) "Stable $version" else "$version"

/** [this] trimmed and ending in a full stop (or another sentence end), so the fix after it reads as its own sentence. */
private fun String.sentence(): String = trim().let { if (it.endsWith('.') || it.endsWith('!') || it.endsWith('?')) it else "$it." }
