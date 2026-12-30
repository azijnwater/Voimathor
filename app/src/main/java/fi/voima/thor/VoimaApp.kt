package fi.voima.thor

import fi.voima.thor.core.Feature
import fi.voima.thor.core.Words
import android.app.Application
import android.os.UserManager
import fi.voima.thor.core.CrashStore
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.dual.Assistant
import fi.voima.thor.dual.ReplayPanel
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.keyboard.InputMethodSwitch
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.ThorPanelService
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.Replay
import fi.voima.thor.service.VoimaService
import fi.voima.thor.sleep.VoimaSleep

/**
 * One application: Voimathor's bottom-screen panel service, core, sleep, power and lights. Nothing
 * touches the device until setup is finished, and nothing at all off a Thor.
 */
class VoimaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // First, so a crash anywhere below is kept for the bug report.
        CrashStore.install(this)
        InputMethodSwitch.restoreOnCrash(this)
        Words.install(this)
        // The RootMain / PanelWorkerMain entry points run in app_process without an Application; nothing here may assume root.
        // "Lower clocks while asleep": power's sleep caps follow sleep's sleep and wake points.
        VoimaSleep.onSleepStarted = { VoimaPower.onSleepStarted(it) }
        VoimaSleep.onRealWake = { VoimaPower.onRealWake(it) }
        // Smart stick lights and Games-only Instant Replay: follow foreground app state and clip saves.
        VoimaPower.onForegroundGameChanged = { ctx, game ->
            VoimaLights.setGame(ctx, game)
            fi.voima.thor.panel.service.PanelRuntime.onForegroundGameChanged(ctx, game != null)
        }
        VoimaPower.onForegroundAppChanged = { ctx, pkg ->
            Replay.onForegroundAppChanged(ctx, pkg)
            fi.voima.thor.panel.service.PanelRuntime.onForegroundAppChanged(ctx, pkg)
            fi.voima.thor.power.gyro.GyroController.onForegroundAppChanged(ctx, pkg)
        }
        Replay.onClipSaved = { ctx -> VoimaLights.onReplaySaved(ctx) }
        // One foreground service for the whole app: once ThorPanelService is up, sleep and power run under it.
        ThorPanelService.onForegroundStarted = { ctx -> VoimaService.start(ctx) }
        // Off a Thor nothing starts; setup says so and stops there.
        if (!Thor.supported()) return

        val unlocked = runCatching {
            getSystemService(UserManager::class.java)?.isUserUnlocked != false
        }.getOrDefault(true)

        if (!unlocked) {
            if (DirectBootOnboarding.isDone(this)) {
                Assistant.startDirectBoot(this)
            }
            return
        }

        // The panel's Instant Replay tile needs the recorder before the panel first draws.
        if (Thor.has(Feature.REPLAY)) ReplayPanel.install(this)
        val core = VoimaCore.get(this)
        val onboardingDone = core.settings.value.onboardingDone
        DirectBootOnboarding.setDone(this, onboardingDone)
        // First, so the move-over reads power's old light keys and ledger before power rewrites its ledger.
        // Before setup is finished it runs only a pending hand-back.
        VoimaLights.start(this)
        if (onboardingDone) {
            VoimaPower.start(this)
            Assistant.start(this)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Replay.onTrimMemory(this, level)
    }
}
