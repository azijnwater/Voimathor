package fi.voima.thor.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.PowerManager
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.TopScreen
import fi.voima.thor.core.root.RootClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File

/**
 * Keeps Voimathor at the latest GitHub release. Every [TICK_MS] under the app's foreground service it checks (when the
 * app has just started, after a failure, and once a day), downloads a newer release, verifies it (size, SHA-256, package, version code, signing key) and installs it
 * when [installNow] allows. Installing replaces the running app; Android then sends MY_PACKAGE_REPLACED and
 * BootReceiver starts the services again.
 *
 * Debug builds never check, download or install: they are installed over ADB for testing, and a nightly must not
 * replace them.
 */
class Updater private constructor(private val app: Context) {
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val github = GitHubReleases(BuildConfig.UPDATE_REPO, "Voimathor/${BuildConfig.VERSION_NAME}")
    private val dir = File(app.cacheDir, "updates")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = Mutex()
    private var loop: Job? = null

    val installed: Version = Version.parse(BuildConfig.VERSION_NAME) ?: Version(0, 0, 0)

    private val _state = MutableStateFlow<UpdateState>(if (BuildConfig.DEBUG) UpdateState.Off else UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _autoUpdate = MutableStateFlow(prefs.getBoolean(KEY_AUTO, true))
    val autoUpdate: StateFlow<Boolean> = _autoUpdate.asStateFlow()

    /** True while Voimathor's window is resumed; the schedule does not install then. */
    @Volatile var windowOpen = false

    /** Starts the schedule once. */
    fun start() = synchronized(this) {
        if (BuildConfig.DEBUG || loop?.isActive == true) return@synchronized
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

    /** Clears persisted updater preferences and restores default auto-update state. */
    fun resetToDefaults() {
        prefs.edit().clear().commit()
        _autoUpdate.value = true
    }

    /** The Updates row's button. Update and Install run now, whatever is open. */
    fun act(action: UpdateAction) {
        if (BuildConfig.DEBUG) return
        scope.launch {
            exclusive {
                when (action) {
                    UpdateAction.CHECK -> check()
                    UpdateAction.UPDATE, UpdateAction.INSTALL -> when (val s = _state.value) {
                        is UpdateState.Available -> if (fetch(s.release)) install(s.release, byUser = true)
                        is UpdateState.Ready -> install(s.release, byUser = true)
                        else -> Unit
                    }
                }
            }
        }
    }

    private suspend fun exclusive(block: suspend () -> Unit) {
        if (!busy.tryLock()) return
        try {
            block()
        } catch (t: Throwable) {
            _state.value = UpdateState.Failed(UpdateProblem.INSTALL_FAILED, t.message)
        } finally {
            busy.unlock()
        }
    }

    private suspend fun tick() {
        // Check when the app has just started, after a failure, and once a day.
        val s = _state.value
        if (s is UpdateState.Idle || s is UpdateState.Failed || checkDue(System.currentTimeMillis(), prefs.getLong(KEY_LAST_CHECK, 0))) {
            if (s !is UpdateState.Installing) check()
        }
        if (!_autoUpdate.value) return
        val available = _state.value as? UpdateState.Available
        if (available != null && available.release.version.toString() != prefs.getString(KEY_REJECTED, null)) fetch(available.release)
        (_state.value as? UpdateState.Ready)?.let { install(it.release, byUser = false) }
    }

    private fun check() {
        _state.value = UpdateState.Checking
        _state.value = try {
            val release = github.latest()
            prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
            if (release.version > installed) UpdateState.Available(release) else UpdateState.UpToDate
        } catch (f: UpdateFailure) {
            UpdateState.Failed(f.problem, f.detail)
        } catch (e: org.json.JSONException) {
            UpdateState.Failed(UpdateProblem.BAD_RELEASE, e.message)
        }
    }

    /** Downloads and verifies [release]. True when it is Ready. */
    private fun fetch(release: Release): Boolean {
        val file = File(dir, "${release.version}.apk")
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
            verify(file)
            _state.value = UpdateState.Ready(release)
            true
        } catch (f: UpdateFailure) {
            if (f.problem == UpdateProblem.WRONG_KEY || f.problem == UpdateProblem.BAD_RELEASE) {
                file.delete()
                // Don't download a release that can never install again on every tick.
                prefs.edit().putString(KEY_REJECTED, release.version.toString()).apply()
            }
            _state.value = UpdateState.Failed(f.problem, f.detail)
            false
        }
    }

    /** The APK must be this app, newer, and signed with the installed app's key (Android refuses it otherwise). */
    private fun verify(file: File) {
        val pm = app.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val apk = pm.getPackageArchiveInfo(file.path, flags)
            ?: run { file.delete(); throw UpdateFailure(UpdateProblem.BAD_DOWNLOAD, "The file is not an APK.") }
        if (apk.packageName != app.packageName) throw UpdateFailure(UpdateProblem.BAD_RELEASE, "The APK is ${apk.packageName}.")
        val mine = pm.getPackageInfo(app.packageName, flags)
        if (apk.longVersionCode <= mine.longVersionCode) {
            throw UpdateFailure(UpdateProblem.BAD_RELEASE, "Its version code ${apk.longVersionCode} is not above ${mine.longVersionCode}.")
        }
        val theirs = apk.signingInfo?.let { it.apkContentsSigners.orEmpty().toList() + it.signingCertificateHistory.orEmpty() }.orEmpty()
        val ours = mine.signingInfo?.apkContentsSigners.orEmpty().toList()
        if (!signedBySameKey(ours, theirs)) throw UpdateFailure(UpdateProblem.WRONG_KEY)
    }

    private fun install(release: Release, byUser: Boolean) {
        val allowed = byUser || installNow(
            byUser = false,
            autoUpdate = _autoUpdate.value,
            screenOn = app.getSystemService(PowerManager::class.java).isInteractive,
            appWindowOpen = windowOpen,
            top = topApp(),
        )
        if (!allowed) return
        _state.value = UpdateState.Installing(release)
        // With root the install needs no prompt: allow "install unknown apps" for Voimathor, and the session below
        // updates the app itself without user action. Without root Android shows its installer prompt.
        if (!app.packageManager.canRequestPackageInstalls()) RootClient.shared.run("appops set ${app.packageName} REQUEST_INSTALL_PACKAGES allow")
        commit(File(dir, "${release.version}.apk"))
    }

    private fun topApp(): TopApp = TopScreen.app(app).fold(
        onSuccess = { pkg -> if (pkg == null) TopApp.None else TopApp.Open(pkg) },
        onFailure = { TopApp.Unknown },
    )

    private fun commit(file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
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
    }

    internal fun installFailed(message: String?) {
        _state.value = UpdateState.Failed(UpdateProblem.INSTALL_FAILED, message)
    }

    private fun removeOldDownloads() {
        dir.listFiles()?.forEach { f ->
            val v = Version.parse(f.name.removeSuffix(".part").removeSuffix(".apk"))
            if (f.name.endsWith(".part") || v == null || v <= installed) f.delete()
        }
    }

    companion object {
        const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        private const val TICK_MS = 15 * 60 * 1000L
        private const val PREFS = "voima_update"
        private const val KEY_AUTO = "autoUpdate"
        private const val KEY_LAST_CHECK = "lastCheck"
        private const val KEY_REJECTED = "rejectedVersion"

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

        /** Every signer of the installed app is a signer of the candidate, now or in its rotation history. */
        internal fun signedBySameKey(installed: List<Signature>, candidate: List<Signature>): Boolean =
            installed.isNotEmpty() && installed.all { it in candidate }
    }
}

/** The result of an install session. On success the app has already been replaced and restarted. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Updater.get(context).installFailed(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
