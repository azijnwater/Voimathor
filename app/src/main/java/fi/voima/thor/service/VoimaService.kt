// Voimathor's background work runs under the app's single foreground service and notification,
// ThorPanelService: sleep (fi.voima.thor.sleep), power (fi.voima.thor.power) and lights (fi.voima.thor.lights)
// run in the app process under it (see VoimaApp, sleep/VoimaSleep.kt, power/facade/VoimaPower.kt, lights/VoimaLights.kt).
package fi.voima.thor.service

import fi.voima.thor.core.Feature
import fi.voima.thor.display.ScreenColors
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.WifiDebugLog
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import fi.voima.thor.dual.Assistant
import fi.voima.thor.dual.ReplayPanel
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.sound.VoimaEqualizer
import fi.voima.thor.sound.VoimaSpeakers
import fi.voima.thor.update.Updater
import java.util.concurrent.atomic.AtomicBoolean

object VoimaService {
    private const val OLD_CHANNEL = "voima"
    private var watching: BroadcastReceiver? = null
    private val wifiLogStopper = OneShotRetry()

    /**
     * Starts Voimathor's own background work: sleep, lights, power and the updater, once setup is finished (lights run
     * a pending hand-back before). Allowed while an activity is visible or the app's foreground service is running.
     */
    fun start(context: Context) {
        if (!Thor.supported()) return
        val unlocked = runCatching {
            context.getSystemService(UserManager::class.java)?.isUserUnlocked != false
        }.getOrDefault(true)
        if (!unlocked) return
        // Drop the notification channel older builds created.
        context.getSystemService(NotificationManager::class.java).deleteNotificationChannel(OLD_CHANNEL)
        watchStandaloneApps(context.applicationContext)
        VoimaSleep.start(context)
        VoimaLights.start(context)
        VoimaSpeakers.start(context)
        ScreenColors.start(context)
        VoimaEqualizer.start(context)
        OwnCode.later(context)
        val settings = VoimaCore.get(context).settings.value
        val onboardingDone = settings.onboardingDone
        DirectBootOnboarding.setDone(context, onboardingDone)
        if (onboardingDone) {
            VoimaPower.start(context)
            Updater.get(context).start()
            if (!Thor.isLineageThor && settings.stopWifiDebugLog) {
                wifiLogStopper.run(
                    launch = { body -> Thread(body, "voima-cnss-stop").apply { isDaemon = true }.start() },
                    action = { WifiDebugLog.applyWithRetries({ VoimaCore.get(context).settings.value.stopWifiDebugLog }) },
                )
            }
        }
    }

    /** Sleep and power stop as soon as a conflicting app arrives, and start again once it is gone. */
    @Synchronized private fun watchStandaloneApps(app: Context) {
        if (watching != null) return
        watching = StandaloneWatch.register(app, Conflict.SLEEP.pkgs + Conflict.POWER.pkgs) {
            VoimaSleep.start(app)
            if (VoimaCore.get(app).settings.value.onboardingDone) VoimaPower.start(app)
        }
    }
}

/** Calls [changed] when one of [packages] is installed, removed, enabled or disabled. Runs on the main thread. */
object StandaloneWatch {
    fun register(context: Context, packages: Set<String>, changed: () -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.data?.schemeSpecificPart in packages) changed()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        return receiver
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Thor.supported()) return
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                if (DirectBootOnboarding.isDone(context)) {
                    Assistant.startDirectBoot(context)
                }
            }
            Intent.ACTION_BOOT_COMPLETED -> startUnlocked(context)
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // An update can land before first unlock, and no BOOT_COMPLETED follows it. Start only the
                // Direct-Boot-aware panel now and the rest at unlock, never touching credential storage while locked.
                if (isUnlocked(context)) {
                    val app = context.applicationContext
                    // Null when a test calls onReceive itself.
                    val pending: BroadcastReceiver.PendingResult? = goAsync()
                    Thread({
                        OwnCode.beforeStart(app) {
                            Handler(Looper.getMainLooper()).post {
                                startUnlocked(app)
                                Updater.reopenIfAsked(app)
                                pending?.finish()
                            }
                        }
                    }, "voima-updated").start()
                } else {
                    if (DirectBootOnboarding.isDone(context)) Assistant.startDirectBoot(context)
                    startAtUnlock(context.applicationContext)
                }
            }
        }
    }

    private fun startUnlocked(context: Context) {
        val done = DirectBootOnboarding.isDone(context) || VoimaCore.get(context).settings.value.onboardingDone
        if (done) {
            DirectBootOnboarding.setDone(context, true)
            if (Thor.has(Feature.REPLAY)) ReplayPanel.install(context)
            VoimaService.start(context)
            Assistant.start(context)
        }
    }

    private fun startAtUnlock(app: Context) {
        val ran = AtomicBoolean(false)
        lateinit var receiver: BroadcastReceiver
        fun runOnce() {
            if (!ran.compareAndSet(false, true)) return
            runCatching { app.unregisterReceiver(receiver) }
            startUnlocked(app)
        }
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = runOnce()
        }
        app.registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), Context.RECEIVER_NOT_EXPORTED)
        // Unlocked between the check and the registration: the broadcast is already gone.
        if (isUnlocked(app)) runOnce()
    }

    private fun isUnlocked(context: Context): Boolean = runCatching {
        context.getSystemService(UserManager::class.java)?.isUserUnlocked != false
    }.getOrDefault(false)
}

/** Runs an action until it succeeds once, dropping overlapping calls while an attempt is already in flight. */
internal class OneShotRetry {
    private val running = AtomicBoolean(false)
    @Volatile var done = false
        private set

    fun run(launch: (() -> Unit) -> Unit, action: () -> Boolean) {
        if (done || !running.compareAndSet(false, true)) return
        launch {
            try {
                if (action()) done = true
            } finally {
                running.set(false)
            }
        }
    }
}
