package fi.voima.thor.core

import androidx.annotation.StringRes
import fi.voima.thor.R

/** How a button is pressed to run a shortcut. Several buttons together can be pressed or held. */
enum class ButtonPress(@StringRes private val labelRes: Int) {
    CLICK(R.string.press),
    HOLD(R.string.hold),
    TWICE(R.string.press_twice);

    val label: String get() = str(labelRes)
}

/** The picker's groups, in the order it shows them. */
enum class ShortcutGroup(@StringRes private val labelRes: Int) {
    APPS(R.string.apps_and_home),
    SCREENS(R.string.screens),
    CAPTURE(R.string.capture),
    SOUND(R.string.sound_and_music),
    PLAY(R.string.power_and_lights),
    CONNECTIONS(R.string.connections);

    val label: String get() = str(labelRes)
    /** Without the two the picker shows apart, which run nothing, and without what can't work on this device. */
    val actions: List<ShortcutAction> get() = ShortcutAction.entries.filter { it.group == this && it.runs && it !in Thor.profile.missingActions }
}

/** What a button can do. Stored by name, shown in this order. */
enum class ShortcutAction(@StringRes private val labelRes: Int, val group: ShortcutGroup) {
    HOME(R.string.go_home, ShortcutGroup.APPS),
    /** These three leave the app open in the background, behind the Home app the player picked for that screen. */
    HOME_TOP(R.string.minimize_top_app, ShortcutGroup.APPS),
    HOME_BOTTOM(R.string.minimize_bottom_app, ShortcutGroup.APPS),
    HOME_BOTH(R.string.minimize_both_apps, ShortcutGroup.APPS),
    BACK(R.string.go_back, ShortcutGroup.APPS),
    RECENT_APPS(R.string.recent_apps, ShortcutGroup.APPS),
    /** On the screen used last. */
    CLOSE_APP(R.string.close_active_app, ShortcutGroup.APPS),
    CLOSE_TOP_APP(R.string.close_top_app, ShortcutGroup.APPS),
    CLOSE_BOTTOM_APP(R.string.close_bottom_app, ShortcutGroup.APPS),
    CLEAR_ALL_TASKS(R.string.clear_all_tasks, ShortcutGroup.APPS),
    /** Which app is in [ShortcutPick.app]. */
    OPEN_APP(R.string.open_an_app, ShortcutGroup.APPS),
    SETTINGS(R.string.android_settings, ShortcutGroup.APPS),
    /** Android's status bar quick settings shade (Display 0 / top screen only). */
    QUICK_SETTINGS(R.string.quick_settings, ShortcutGroup.APPS),
    /** So a button stops doing what it does by itself. */
    NOTHING(R.string.nothing, ShortcutGroup.APPS),
    /** So the button does what it would without Voimathor, and any app that listens for it hears it. */
    LEAVE(R.string.leave_to_other_apps, ShortcutGroup.APPS),

    /** Closes it when it is open. */
    PANEL(R.string.open_the_panel, ShortcutGroup.SCREENS),
    SWAP_SCREENS(R.string.swap_the_screens, ShortcutGroup.SCREENS),
    /** Which screen the buttons and sticks go to. */
    SWITCH_CONTROLS(R.string.controls_to_the_other_screen, ShortcutGroup.SCREENS),
    /** Turns it back on when it is off. */
    BOTTOM_SCREEN(R.string.bottom_screen_off, ShortcutGroup.SCREENS),
    KEYBOARD(R.string.keyboard, ShortcutGroup.SCREENS),
    BRIGHTER(R.string.brightness_up, ShortcutGroup.SCREENS),
    DIMMER(R.string.brightness_down, ShortcutGroup.SCREENS),
    ULTRA_BLACK(R.string.ultra_black, ShortcutGroup.SCREENS),
    SCREENS_OFF(R.string.both_screens_off, ShortcutGroup.SCREENS),
    SLEEP(R.string.sleep_now, ShortcutGroup.SCREENS),
    MANAGE_SLEEP(R.string.manage_sleep, ShortcutGroup.SCREENS),

    SAVE_CLIP(R.string.save_a_replay_clip, ShortcutGroup.CAPTURE),
    SCREENSHOT(R.string.take_a_screenshot, ShortcutGroup.CAPTURE),
    RECORD(R.string.start_or_stop_recording, ShortcutGroup.CAPTURE),

    VOLUME_UP(R.string.volume_up, ShortcutGroup.SOUND),
    VOLUME_DOWN(R.string.volume_down, ShortcutGroup.SOUND),
    MUTE(R.string.mute, ShortcutGroup.SOUND),
    MIC_MUTE(R.string.mute_the_mic, ShortcutGroup.SOUND),
    PLAY_PAUSE(R.string.play_or_pause, ShortcutGroup.SOUND),
    NEXT_TRACK(R.string.next_track, ShortcutGroup.SOUND),
    PREVIOUS_TRACK(R.string.previous_track, ShortcutGroup.SOUND),

    QUICK_MENU(R.string.in_game_quick_menu, ShortcutGroup.PLAY),
    OVERLAY(R.string.overlay, ShortcutGroup.PLAY),
    POWER_MODE(R.string.next_power_mode, ShortcutGroup.PLAY),
    FAN(R.string.next_fan_mode, ShortcutGroup.PLAY),
    REFRESH_RATE(R.string.switch_60_120_hz, ShortcutGroup.PLAY),
    LIGHTS(R.string.stick_lights, ShortcutGroup.PLAY),
    CLEAN_MEMORY(R.string.clean_memory, ShortcutGroup.PLAY),

    WIFI(R.string.wi_fi, ShortcutGroup.CONNECTIONS),
    BLUETOOTH(R.string.bluetooth, ShortcutGroup.CONNECTIONS),
    DO_NOT_DISTURB(R.string.do_not_disturb, ShortcutGroup.CONNECTIONS),
    TAILSCALE(R.string.tailscale, ShortcutGroup.CONNECTIONS);

    val label: String get() = str(labelRes)
    val runs: Boolean get() = this != NOTHING && this != LEAVE

    /** The screens to choose from. Null is none in particular: what the panel changes, for the controls the other screen, or for an app the top one. */
    val screens: List<ShortcutScreen?> get() = when (this) {
        VOLUME_UP, VOLUME_DOWN, BRIGHTER, DIMMER, SWITCH_CONTROLS -> listOf(null, ShortcutScreen.TOP, ShortcutScreen.BOTTOM)
        OPEN_APP -> listOf(null, ShortcutScreen.BOTTOM)
        else -> emptyList()
    }

    companion object {
        fun of(name: String?): ShortcutAction? = entries.firstOrNull { it.name == name }
    }
}

/** The one screen a shortcut is for. Stored by name. */
enum class ShortcutScreen(@StringRes private val labelRes: Int) {
    TOP(R.string.top_screen),
    BOTTOM(R.string.bottom_screen);

    val label: String get() = str(labelRes)
    val display: Int get() = if (this == TOP) Thor.TOP_DISPLAY else Thor.BOTTOM_DISPLAY

    companion object {
        fun of(name: String?): ShortcutScreen? = entries.firstOrNull { it.name == name }
    }
}

/** An action, with the package it opens when that is an app, and its [screen] when one of [ShortcutAction.screens] was picked. */
data class ShortcutPick(val action: ShortcutAction, val app: String? = null, val screen: ShortcutScreen? = null) {
    /** For the settings: `SCREENSHOT`, or `OPEN_APP com.example.app`. Without the screen, which older builds would take for a part of the app's name. */
    fun encode(): String = if (app == null) action.name else "${action.name} $app"

    companion object {
        /** [screen]: the name of one, stored beside [text]. */
        fun decode(text: String?, screen: String? = null): ShortcutPick? {
            val action = ShortcutAction.of(text?.substringBefore(' ')) ?: return null
            val app = text!!.substringAfter(' ', "").takeIf { it.isNotBlank() }
            val on = ShortcutScreen.of(screen).takeIf { it in action.screens }
            return ShortcutPick(action, app.takeIf { action == ShortcutAction.OPEN_APP }, on).takeIf { action != ShortcutAction.OPEN_APP || app != null }
        }
    }
}
