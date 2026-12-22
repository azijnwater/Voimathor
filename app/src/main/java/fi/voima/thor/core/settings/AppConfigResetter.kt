package fi.voima.thor.core.settings

import fi.voima.thor.core.AppLanguage
import android.content.Context
import fi.voima.thor.core.WifiDebugLog
import fi.voima.thor.dual.Assistant
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.Replay
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.update.Updater

/**
 * Single entry point that wipes every Voimathor configuration store (both CE and DE / Direct Boot)
 * back to clean first-run defaults and resets live in-memory state immediately.
 *
 * Intentionally preserves:
 * - User media (saved replays and screenshots)
 * - Android OS permissions / grants
 * - Stock-panel restore safety (does not kill or break the daemon watchdog)
 */
object AppConfigResetter {
    /**
     * Stops active runtime features safely, clears every persisted Voimathor preference store
     * (CE + DE), resets in-memory flows/caches, and marks onboarding as incomplete last so
     * [fi.voima.thor.ui.setup.SetupWizard] launches into a completely clean first-run state.
     */
    fun resetAll(context: Context) {
        val app = context.applicationContext

        // 1. Stop Instant Replay if running and clear voima_replay.
        Replay.reset(app)

        // 1b. Release any Direct Power Supply override owned by the charge limiter before panel prefs
        // are cleared, so the saved charging power limit is restored first.
        fi.voima.thor.power.charge.ChargeLimiter.get(app).releaseForReset()

        // 2. Dismiss any active panel overlay / preview / edit mode and clear CE + DE panel prefs & layout.
        PanelRuntime.reset(app)
        Assistant.clearMigrationFlags(app)

        // 3. Stop active power management / overlays and clear voima_power + voima_power_auto.
        VoimaPower.reset(app)

        // 4. Hand back stick lights if managed and clear voima_lights.
        VoimaLights.reset(app)

        // 5. Stop sleep / lid listeners and clear all voima_sleep* stores.
        VoimaSleep.reset(app)

        // 6. Reset updater preferences (voima_update).
        Updater.reset(app)

        // 7. Clear Direct Boot onboarding flag (DE voima_direct_boot_state).
        DirectBootOnboarding.clear(app)

        // 8. Clear core settings (voima) last so onboardingDone=false triggers SetupWizard only after
        // every other store is already clean (allowing fresh starter tile seeding).
        val stoppedWifiLog = VoimaSettings.get(app).value.stopWifiDebugLog
        VoimaSettings.get(app).reset()
        AppLanguage.pick(app, AppLanguage.SYSTEM)
        if (stoppedWifiLog) WifiDebugLog.applySetting(app)
    }
}
