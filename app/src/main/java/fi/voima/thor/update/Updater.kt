package fi.voima.thor.update

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.core.TopScreen
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.settings.AppConfigBackup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File

/**
 * Keeps Voimathor at the newest GitHub release of its [channel]. Every [TICK_MS] under the app's foreground service it
 * checks (when the app has just started, after a failure, and once a day; a start within a day after an answer of
 * "nothing newer" skips it). With auto-update on it downloads a newer release, less and less often while that fails,
 * and verifies it (size, SHA-256, package, version, signing key). It never installs on its own: a downloaded
 * release is [waiting] for the user's [install], asked in Voimathor's window or, when that is closed, by a
 * notification. Installing replaces the running app; Android then sends MY_PACKAGE_REPLACED and BootReceiver starts the
 * services again.
 *
 * On Stable with a nightly installed above the newest full release, a nightly that carries that release rebuilt with
 * its own version code offers it as a way back ([Release.toStable]), when the settings format is the same.
 *
 * Debug builds never check, download or install (enabled is false): they are installed over ADB for testing, and a
 * nightly must not replace them. Neither does the Thor Lite test build: the releases don't run on a Lite.
 */
class Updater internal constructor(
    private val app: Context,
    private val github: ReleaseSource = GitHubReleases(BuildConfig.UPDATE_API, BuildConfig.UPDATE_REPO, "Voimathor/${BuildConfig.VERSION_NAME}"),
    enabled: Boolean = !BuildConfig.DEBUG && !fi.voima.thor.core.Thor.isLineageThor,
    private val device: UpdaterDevice = AndroidUpdaterDevice(app),
    val installed: Version = Version.parse(BuildConfig.VERSION_NAME) ?: Version(0, 0, 0),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val dir = File(app.cacheDir, "updates")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = Mutex()
    private var loop: Job? = null

    /** Why this build never updates, or null when it does. */
    private val off: UpdateState.Off? = when {
        Thor.builtFor == ThorModel.LITE -> UpdateState.Off.LITE
        // The releases are for the Thor. Installed on another device they would do nothing, or the wrong thing.
        Thor.builtFor != ThorModel.THOR -> UpdateState.Off.TEST
        !enabled -> UpdateState.Off.DEBUG
        else -> null
    }

    private val _state = MutableStateFlow<UpdateState>(off ?: UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    init {
        scope.launch { _state.collect { Log.i(TAG, "state ${it::class.simpleName}") } }
    }

    private val _autoUpdate = MutableStateFlow(prefs.getBoolean(KEY_AUTO, true))
    val autoUpdate: StateFlow<Boolean> = _autoUpdate.asStateFlow()

    private val _channel = MutableStateFlow(pickedChannel ?: UpdateChannel.default(installed))
    val channel: StateFlow<UpdateChannel> = _channel.asStateFlow()

    /**
     * The channel the player picked, or null while [channel] only follows the installed version. Also Nightly once a copy
     * that followed it installed a full release.
     */
    val pickedChannel: UpdateChannel? get() = UpdateChannel.of(prefs.getString(KEY_CHANNEL, null))

    private val _snooze = MutableStateFlow(prefs.getString(KEY_SNOOZE, null)?.let { Snooze(it, prefs.getLong(KEY_SNOOZE_UNTIL, 0)) })

    /**
     * The release waiting for the user's Install, or null. The window asks about it; so does the notification. Kept
     * during a check, which most often finds the same one.
     */
    val waiting: StateFlow<Release?> = combine(_state.filter { it != UpdateState.Checking }, _channel, _snooze) { s, c, z -> askFor(s, c, z, now()) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** The [Release.key] the notification is posted for. */
    @Volatile private var posted: String? = null

    init {
        // Once nothing waits (installed, snoozed, replaced by a check), the notification goes too.
        scope.launch {
            waiting.collect { w ->
                if (w?.key != posted) {
                    posted = null
                    UpdateNotice.cancel(app)
                }
            }
        }
    }

    /** The APK that didn't download, how many times in a row, and when the schedule may try it again. Used under [busy]. */
    private var failedApk: ReleaseApk? = null
    private var failures = 0
    private var retryAtMs = 0L

    /** True while Voimathor's window is resumed; the notification is not posted then. */
    @Volatile var windowOpen = false

    /** Starts the schedule once. */
    fun start() = synchronized(this) {
        if (off != null || loop?.isActive == true) return@synchronized
        loop = scope.launch {
            removeOldDownloads()
            while (isActive) {
                exclusive { tick() }
                delay(TICK_MS)
            }
        }
    }

    fun setAutoUpdate(on: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO, on).apply()
        _autoUpdate.value = on
    }

    /** Switches the channel and checks it right away, after any download or install that is running. */
    fun setChannel(channel: UpdateChannel) {
        prefs.edit().putString(KEY_CHANNEL, channel.key).apply()
        follow(channel)
    }

    private fun follow(channel: UpdateChannel) {
        if (_channel.value == channel) return
        _channel.value = channel
        if (off == null) scope.launch { exclusive(wait = true) { check() } }
    }

    /** Clears persisted updater preferences and restores the defaults (auto-update on, the installed version's channel). */
    fun resetToDefaults() {
        prefs.edit().clear().commit()
        _autoUpdate.value = true
        _snooze.value = null
        follow(UpdateChannel.default(installed))
    }

    /** The Updates row's Check now. Skipped while a check, download or install runs. */
    fun checkNow() {
        if (off != null) return
        scope.launch {
            exclusive {
                failedApk = null
                check()
            }
        }
    }

    /**
     * Install only the release confirmed in the window or notification. Wait for any download in progress.
     */
    fun install(confirmedKey: String): Job? {
        if (off != null) return null
        return scope.launch {
            exclusive(wait = true) {
                // The notification can outlive the process: a fresh one has not checked yet.
                if (_state.value.let { it is UpdateState.Idle || it is UpdateState.Failed }) check()
                // Nothing is known, without a network for one: the notification stays, to try again.
                if (_state.value is UpdateState.Failed) return@exclusive
                dismissNotice(confirmedKey)
                // A check may have replaced the offer while the dialog or notification was on screen.
                val state = _state.value
                val release = state.offered() ?: return@exclusive
                if (release.key != confirmedKey) return@exclusive
                val cached = state is UpdateState.Ready && fileFor(release).isFile
                if (cached || fetch(release, confirmed = true)) install(release)
            }
        }
    }

    private fun dismissNotice(key: String) {
        // A fresh process has no record of a notification left by the last one.
        if (posted == null || posted == key) UpdateNotice.cancel(app)
    }

    /** Snooze the release shown, even if its notification outlived the process that checked for it. */
    fun later(key: String) {
        dismissNotice(key)
        val snooze = Snooze(key, now() + CHECK_INTERVAL_MS)
        prefs.edit().putString(KEY_SNOOZE, snooze.key).putLong(KEY_SNOOZE_UNTIL, snooze.untilMs).apply()
        _snooze.value = snooze
        // The notification is gone, so it may come back when the snooze ends.
        if (posted == key) posted = null
    }

    /** Runs [block] alone. Without [wait] it is skipped while something else runs. */
    private suspend fun exclusive(wait: Boolean = false, block: suspend () -> Unit) {
        if (wait) busy.lock() else if (!busy.tryLock()) {
            Log.i(TAG, "busy, skipped")
            return
        }
        try {
            block()
        } catch (t: Throwable) {
            Log.w(TAG, "failed", t)
            _state.value = UpdateState.Failed(UpdateProblem.INSTALL_FAILED, t.message)
        } finally {
            busy.unlock()
        }
    }

    internal suspend fun tick() {
        // [waiting] doesn't see time pass: it is worked out again when the snooze goes.
        if (_snooze.value?.holds(now()) == false) _snooze.value = null
        // Check when the app has just started, after a failure, and once a day.
        val s = _state.value
        val due = checkDue(now(), prefs.getLong(KEY_LAST_CHECK, 0))
        if (s is UpdateState.Idle && !due && prefs.getString(KEY_UP_TO_DATE, null) == upToDateKey(_channel.value)) {
            _state.value = UpdateState.UpToDate
        } else if (s is UpdateState.Idle || s is UpdateState.Failed || due) {
            if (s !is UpdateState.Installing) check(keepOffer = true)
        }
        if (!_autoUpdate.value) return
        val available = (_state.value as? UpdateState.Available)?.release
        if (available != null && available.key != prefs.getString(KEY_REJECTED, null)) {
            if (available.apk == failedApk && SystemClock.elapsedRealtime() < retryAtMs) return
            fetch(available, confirmed = false)
        }
        notifyWhenIdle()
    }

    /** Posts the notification for what is waiting, once, at a moment that interrupts nothing. */
    internal fun notifyWhenIdle() {
        val ask = askFor(_state.value, _channel.value, _snooze.value, now()) ?: return
        if (ask.key == posted) return
        // Check cheap conditions before device.top(), which queries the top screen through root.
        if (!_autoUpdate.value || windowOpen || !device.screenOn()) return
        if (!notifyNow(autoUpdate = true, screenOn = true, appWindowOpen = false, top = device.top())) return
        Log.i(TAG, "notify ${ask.key}")
        UpdateNotice.post(app, ask)
        posted = ask.key
    }

    /** Asks GitHub. With [keepOffer] a check that fails leaves the release that was offered before it. */
    private fun check(keepOffer: Boolean = false) {
        val before = _state.value
        _state.value = UpdateState.Checking
        val found = try {
            val channel = _channel.value
            val newest = github.newest(channel)
            // The installed nightly's own release may carry a way back to Stable.
            val own = if (channel == UpdateChannel.STABLE && newest != null && newest.version < installed) ownRelease() else null
            val answer = offer(installed, channel, newest, own, switchLater = prefs.getString(KEY_SWITCH_LATER, null) == installed.toString())
            prefs.edit().putLong(KEY_LAST_CHECK, now())
                .putString(KEY_UP_TO_DATE, if (answer == UpdateState.UpToDate) upToDateKey(channel) else null).apply()
            answer
        } catch (f: UpdateFailure) {
            UpdateState.Failed(f.problem, f.detail)
        } catch (e: org.json.JSONException) {
            UpdateState.Failed(UpdateProblem.BAD_RELEASE, e.message)
        }
        _state.value = when {
            keepOffer && found is UpdateState.Failed && before.offered() != null -> before
            // Downloaded and verified already.
            found is UpdateState.Available && before is UpdateState.Ready && found.release.key == before.release.key &&
                found.release.apk == before.release.apk && fileFor(found.release).isFile -> UpdateState.Ready(found.release)
            else -> found
        }
    }

    private fun upToDateKey(channel: UpdateChannel) = "$installed ${channel.key}"

    /** The installed version's release, or null when it is missing or unreadable (then there is no way back). */
    private fun ownRelease(): Release? = try {
        github.release(installed)
    } catch (f: UpdateFailure) {
        if (f.problem == UpdateProblem.BAD_RELEASE) null else throw f
    } catch (_: org.json.JSONException) {
        null
    }

    private fun fileFor(release: Release) = File(dir, "${release.key}.apk")

    /**
     * Downloads and verifies [release]. True when it can install. Unless the user already [confirmed] it, it is then
     * Ready and waits for them.
     */
    private fun fetch(release: Release, confirmed: Boolean): Boolean {
        val file = fileFor(release)
        _state.value = UpdateState.Downloading(release, 0)
        var shownPercent = -1L
        return try {
            github.download(release.apk, file) { bytes ->
                val percent = bytes * 100 / release.apk.size.coerceAtLeast(1)
                if (percent != shownPercent) {
                    shownPercent = percent
                    _state.value = UpdateState.Downloading(release, bytes)
                }
            }
            verify(file, release)
            failedApk = null
            if (!confirmed) _state.value = UpdateState.Ready(release)
            true
        } catch (f: UpdateFailure) {
            if (f.problem == UpdateProblem.WRONG_KEY || f.problem == UpdateProblem.BAD_RELEASE) {
                file.delete()
                // Don't download a release that can never install again on every tick.
                prefs.edit().putString(KEY_REJECTED, release.key).apply()
            }
            // 15 minutes, 30, an hour and so on, up to a day.
            failures = if (release.apk == failedApk) failures + 1 else 1
            failedApk = release.apk
            retryAtMs = SystemClock.elapsedRealtime() + (TICK_MS shl (failures - 1).coerceAtMost(7)).coerceAtMost(CHECK_INTERVAL_MS)
            _state.value = UpdateState.Failed(f.problem, f.detail)
            false
        } catch (_: SettingsFormatDiffers) {
            file.delete()
            prefs.edit().putString(KEY_SWITCH_LATER, installed.toString()).apply()
            _state.value = UpdateState.SwitchLater(installed, release.version)
            false
        }
    }

    /**
     * The APK must be this app at [release]'s version, one Android installs over this one ([takesVersion]), signed with
     * the installed app's key. A way back to Stable must also store its settings in the installed build's format.
     */
    private fun verify(file: File, release: Release) {
        val apk = device.readApk(file) ?: run { file.delete(); throw UpdateFailure(UpdateProblem.BAD_DOWNLOAD, "The file is not an APK.") }
        if (apk.packageName != app.packageName) throw UpdateFailure(UpdateProblem.BAD_RELEASE, "The APK is ${apk.packageName}.")
        if (Version.parse(apk.versionName) != release.version) {
            throw UpdateFailure(UpdateProblem.BAD_RELEASE, "The APK is version ${apk.versionName}, not ${release.version}.")
        }
        val code = BuildConfig.VERSION_CODE.toLong()
        if (!takesVersion(apk.versionCode, apk.versionName, code, BuildConfig.VERSION_NAME)) {
            throw UpdateFailure(UpdateProblem.BAD_RELEASE, "Its version code ${apk.versionCode} is not above $code.")
        }
        if (!apk.sameKey) throw UpdateFailure(UpdateProblem.WRONG_KEY)
        if (release.toStable && apk.settingsFormat != BuildConfig.SETTINGS_FORMAT) throw SettingsFormatDiffers()
    }

    private fun install(release: Release) {
        Log.i(TAG, "install ${release.key}")
        _state.value = UpdateState.Installing(release)
        // Going back to Stable keeps the settings; a copy is saved first all the same.
        if (release.toStable) AppConfigBackup.saveCopy(app, "before-switch")
        // A full release would otherwise move a copy that only follows Nightly to Stable. Never the other way round: a
        // nightly installed by hand later has to follow Nightly.
        if (pickedChannel == null && _channel.value == UpdateChannel.NIGHTLY && !release.version.isNightly) {
            prefs.edit().putString(KEY_CHANNEL, UpdateChannel.NIGHTLY.key).commit()
        }
        // The window closes with the old app; MY_PACKAGE_REPLACED opens it again when it was open (reopenIfAsked).
        prefs.edit().putLong(KEY_REOPEN, if (windowOpen) System.currentTimeMillis() else 0L).commit()
        try {
            device.commit(fileFor(release))
        } catch (t: Throwable) {
            prefs.edit().remove(KEY_REOPEN).commit()
            throw t
        }
    }

    internal fun installFailed(message: String?) {
        prefs.edit().remove(KEY_REOPEN).apply()
        _state.value = UpdateState.Failed(UpdateProblem.INSTALL_FAILED, message)
    }

    private fun removeOldDownloads() {
        dir.listFiles()?.forEach { f ->
            val name = f.name.removeSuffix(".part").removeSuffix(".apk")
            val v = Version.parse(name.removeSuffix(STABLE_SUFFIX))
            // The way back to Stable is below the installed nightly, and is wanted as long as Stable is picked.
            val wayBack = name.endsWith(STABLE_SUFFIX) && v != null && v < installed && _channel.value == UpdateChannel.STABLE
            if (f.name.endsWith(".part") || v == null || v <= installed && !wayBack) f.delete()
        }
    }

    companion object {
        const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        private const val TICK_MS = 15 * 60 * 1000L
        private const val TAG = "VoimaUpdate"
        private const val PREFS = "voima_update"
        private const val KEY_AUTO = "autoUpdate"
        private const val KEY_LAST_CHECK = "lastCheck"
        /** The installed version and channel for which the last check found nothing newer. */
        private const val KEY_UP_TO_DATE = "upToDate"
        private const val KEY_REJECTED = "rejectedVersion"
        private const val KEY_CHANNEL = "channel"
        private const val KEY_SNOOZE = "snoozed"
        private const val KEY_SNOOZE_UNTIL = "snoozedUntil"
        /** The installed version whose way back to Stable has another settings format. */
        private const val KEY_SWITCH_LATER = "switchLater"

        /** The APK meta-data holding [BuildConfig.SETTINGS_FORMAT] (AndroidManifest.xml). */
        const val SETTINGS_FORMAT_META = "fi.voima.thor.SETTINGS_FORMAT"

        @Volatile private var instance: Updater? = null
        @Volatile private var instanceApp: Context? = null
        fun get(context: Context): Updater {
            val app = context.applicationContext
            instance?.takeIf { instanceApp === app }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { instanceApp === app } ?: Updater(app).also {
                    instance = it
                    instanceApp = app
                }
            }
        }

        /** Resets live updater preferences if initialized, or clears `voima_update` directly. */
        fun reset(context: Context) {
            val app = context.applicationContext
            val live = instance?.takeIf { instanceApp === app }
            if (live != null) {
                live.resetToDefaults()
                return
            }
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        }

        private const val KEY_REOPEN = "reopenAfterInstall"

        /** How long after an install started an update still reopens the window. */
        private const val REOPEN_WITHIN_MS = 5 * 60_000L

        /**
         * After an update installed while Voimathor's window was open, opens it again (the install closed it), once.
         * Called on MY_PACKAGE_REPLACED; Voimathor may start an activity from there since it can draw over other apps.
         */
        fun reopenIfAsked(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val at = prefs.getLong(KEY_REOPEN, 0L)
            if (at == 0L) return
            prefs.edit().remove(KEY_REOPEN).apply()
            if (System.currentTimeMillis() - at !in 0..REOPEN_WITHIN_MS) return
            Log.i(TAG, "reopening after the update")
            runCatching {
                context.startActivity(
                    Intent(context, fi.voima.thor.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { Log.w(TAG, "could not reopen", it) }
        }

        /** Every signer of the installed app is a signer of the candidate, now or in its rotation history. */
        internal fun signedBySameKey(installed: List<Signature>, candidate: List<Signature>): Boolean =
            installed.isNotEmpty() && installed.all { it in candidate }
    }
}

/** A way back to Stable whose settings format is not the installed one's. */
private class SettingsFormatDiffers : Exception()

/** What the updater reads from a downloaded APK. [sameKey]: signed with the installed app's key. */
internal data class ApkFacts(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val settingsFormat: Int?,
    val sameKey: Boolean,
)

/** The device side of updating: reading an APK, installing it, and whether now is a quiet moment. */
internal interface UpdaterDevice {
    fun readApk(file: File): ApkFacts?
    fun commit(file: File)
    fun screenOn(): Boolean
    fun top(): TopApp
}

internal class AndroidUpdaterDevice(private val app: Context) : UpdaterDevice {
    override fun readApk(file: File): ApkFacts? {
        val pm = app.packageManager
        val signing = PackageManager.GET_SIGNING_CERTIFICATES.toLong()
        val apk = pm.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(signing or PackageManager.GET_META_DATA.toLong()))
            ?: return null
        val mine = pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(signing))
        val theirs = apk.signingInfo?.let { it.apkContentsSigners.orEmpty().toList() + it.signingCertificateHistory.orEmpty() }.orEmpty()
        val ours = mine.signingInfo?.apkContentsSigners.orEmpty().toList()
        val meta = apk.applicationInfo?.metaData
        return ApkFacts(
            packageName = apk.packageName,
            versionCode = apk.longVersionCode,
            versionName = apk.versionName.orEmpty(),
            settingsFormat = meta?.takeIf { it.containsKey(Updater.SETTINGS_FORMAT_META) }?.getInt(Updater.SETTINGS_FORMAT_META),
            sameKey = Updater.signedBySameKey(ours, theirs),
        )
    }

    override fun commit(file: File) {
        // With root the install needs no prompt: allow "install unknown apps" for Voimathor, and the session below
        // updates the app itself without user action. Without root Android shows its installer prompt.
        if (!app.packageManager.canRequestPackageInstalls()) RootClient.shared.run("appops set ${app.packageName} REQUEST_INSTALL_PACKAGES allow")
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 256 * 1024) }
                    session.fsync(out)
                }
                val result = PendingIntent.getBroadcast(
                    app, id, Intent(app, InstallResultReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(result.intentSender)
            }
        } catch (t: Throwable) {
            runCatching { installer.abandonSession(id) }
            throw t
        }
    }

    override fun screenOn(): Boolean = app.getSystemService(PowerManager::class.java).isInteractive

    override fun top(): TopApp = TopScreen.app(app).fold(
        onSuccess = { pkg -> if (pkg == null) TopApp.None else TopApp.Open(pkg) },
        onFailure = { TopApp.Unknown },
    )
}

/** The result of an install session. On success the app has already been replaced and restarted. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val prompt = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (prompt != null && openPrompt(context, prompt)) return

                // Without a confirmation screen this session can never finish on its own.
                val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (id >= 0) runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                Updater.get(context).installFailed("Could not open Android's installer.")
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Updater.get(context).installFailed(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }

    private fun openPrompt(context: Context, prompt: Intent): Boolean = try {
        context.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
