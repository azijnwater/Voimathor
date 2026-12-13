package fi.voima.thor

import android.app.Application
import android.os.UserManager
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.dual.Assistant
import fi.voima.thor.dual.ReplayPanel
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.ThorPanelService
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.service.VoimaService
import fi.voima.thor.sleep.VoimaSleep

/**
 * One application: Voimathor's bottom-screen panel service, core, sleep, power and lights. Nothing
 * touches the device until setup is finished.
 */
class VoimaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // The RootMain / PanelWorkerMain entry points run in app_process without an Application; nothing here may assume root.
        // "Lower clocks while asleep": power's sleep caps follow sleep's sleep and wake points.
        VoimaSleep.onSleepStarted = { VoimaPower.onSleepStarted(it) }
        VoimaSleep.onRealWake = { VoimaPower.onRealWake(it) }
        // One foreground service for the whole app: once ThorPanelService is up, sleep and power run under it.
        ThorPanelService.onForegroundStarted = { ctx -> VoimaService.start(ctx) }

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
        ReplayPanel.install(this)
        val core = VoimaCore.get(this)
        val onboardingDone = core.settings.value.onboardingDone
        DirectBootOnboarding.setDone(this, onboardingDone)
        // First, so section 11's move-over reads power's old light keys and ledger before power rewrites its ledger.
        // Before setup is finished it runs only a pending hand-back.
        VoimaLights.start(this)
        if (onboardingDone) {
            VoimaPower.start(this)
            Assistant.start(this)
        }
    }
}
