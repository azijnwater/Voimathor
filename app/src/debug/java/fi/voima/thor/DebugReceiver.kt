package fi.voima.thor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.dual.Assistant
import fi.voima.thor.power.facade.VoimaPower

/**
 * adb shell am broadcast -a fi.voima.thor.DEBUG --es op <op> [--es arg <value>]
 * ops: exec <cmd> | state | profile <AUTO|MAX|BALANCED|SAVER|CUSTOM> | power | panel | onboard <true|false>
 *      | sleep (sleep's status)
 *      | bugreport (writes the "Copy report for a bug" text to the app's cache as bugreport.txt; answers its size)
 *      | tile [<key>] (presses a host panel tile, e.g. fps_target; prints every host tile's state)
 *      | lights [preset --es value <name> | effect --es value <STATIC|BREATHE|CYCLE|BATTERY|TEMPERATURE>]
 *        (prints the lights state line; the lights only act once VoimaLights is started)
 */
class DebugReceiver : BroadcastReceiver() {
    private companion object {
        var gyro: fi.voima.thor.power.gyro.GyroFeed? = null
    }

    override fun onReceive(context: Context, intent: Intent) {
        val core = VoimaCore.get(context)
        val arg = intent.getStringExtra("arg")
        val pending = goAsync()
        Thread {
            val out = runCatching {
                when (intent.getStringExtra("op")) {
                    "exec" -> RootClient.shared.exec(arg.orEmpty()).toString()
                    "state" -> "sleep=${fi.voima.thor.sleep.VoimaSleep.summary(context)} sample=${VoimaPower.sample(context).value}"
                    // Power's global mode, and the state line (mode, manage, helper, game, target, GPU level, park, fan, duty).
                    // `gyro <1..10> [code of a button to hold]`, or `gyro off`. Needs a controller shortcut, which keeps the helper for input.
                    "gyro" -> {
                        val words = arg.orEmpty().split(' ', ',')
                        val feed = gyro ?: fi.voima.thor.power.gyro.GyroFeed(context.applicationContext, fi.voima.thor.core.helper.HelperClient.of(context)).also { gyro = it }
                        words[0].toIntOrNull()?.let { feed.start(it, false, words.getOrNull(1)?.toIntOrNull()) ?: "gyro on" } ?: "gyro off".also { feed.stop() }
                    }
                    // Turns the view of the open Test gyro popup as the gyroscope would: `archery <x> <y> <z in rad/s> <ms>`. Always answers with the round.
                    // `best <points>` puts the player's best score back after a round for testing.
                    "archery" -> if (arg == "best") {
                        core.settings.update { it.copy(archeryRecord = intent.getStringExtra("value")!!.toInt()) }; "ok"
                    } else {
                        val feed = fi.voima.thor.ui.power.GyroTestFeed
                        val words = arg.orEmpty().split(' ', ',').mapNotNull { it.toFloatOrNull() }
                        val turn = feed.turn
                        if (turn != null && words.size == 4) try {
                            feed.feeding = true
                            repeat((words[3] / 10).toInt()) { turn(words[0], words[1], words[2], System.nanoTime()); Thread.sleep(10) }
                        } finally {
                            feed.feeding = false
                        }
                        feed.state?.invoke() ?: "Test gyro is closed"
                    }
                    "profile", "power", "fan", "lab" -> VoimaPower.debug(context, intent.getStringExtra("op")!!, arg) ?: "unknown op"
                    // Instant replay: on, off, press (as the panel tile), save <S30|M1|M5>, quality <P1080_60|P720_60|P720_30>,
                    // audio <OFF|GAME|GAME_AND_MIC>, length <...>, mode <ALWAYS|GAMES_ONLY>; always answers with the status and buffer.
                    "replay" -> {
                        val r = fi.voima.thor.replay.Replay.get(context)
                        val v = intent.getStringExtra("value")
                        when (arg) {
                            "on" -> r.setEnabled(true)
                            "off" -> r.setEnabled(false)
                            "press" -> r.press()
                            "save" -> r.save(fi.voima.thor.replay.ClipLength.valueOf(v!!))
                            "quality" -> r.settings.update { it.copy(quality = fi.voima.thor.replay.ReplayQuality.valueOf(v!!)) }
                            "audio" -> r.settings.update { it.copy(audio = fi.voima.thor.replay.ReplayAudio.valueOf(v!!)) }
                            "length" -> r.settings.update { it.copy(length = fi.voima.thor.replay.ClipLength.valueOf(v!!)) }
                            "mode" -> r.settings.update { it.copy(mode = fi.voima.thor.replay.ReplayMode.valueOf(v!!)) }
                        }
                        "${r.status.value} ${r.bufferSummary()} ${r.settings.value}"
                    }
                    "replace_recents" -> {
                        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(context)
                        if (arg == "on" || arg == "off") {
                            runtime.replaceAndroidsRecents = (arg == "on")
                        }
                        "replace_androids_recents=${runtime.replaceAndroidsRecents}"
                    }
                    "shortcut" -> {
                        fi.voima.thor.dual.ControllerShortcuts.get(context).run(fi.voima.thor.core.ShortcutPick.decode(arg)!!)
                        "ran $arg"
                    }
                    // Feeds ThorPanelService.onButton through the real ButtonGate.
                    // arg: "BACK:150" (single press held 150ms) or "BACK:120,100,120" (double press: hold1, gap, hold2).
                    "button" -> {
                        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(context)
                        val fn = runtime.debugButton ?: error("service not running")
                        val parts = (arg ?: "BACK:150").split(':')
                        val name = parts[0]
                        val times = parts.getOrElse(1) { "150" }.split(',').map { it.toLong() }
                        if (times.size == 1) {
                            val kDown = fn(name, true)
                            Thread.sleep(times[0])
                            val upAt = android.os.SystemClock.elapsedRealtime()
                            val kUp = fn(name, false)
                            Log.i("VoimaRecents", "debug button $name up at $upAt (held ${times[0]} ms)")
                            "single $name down=$kDown up=$kUp upAt=$upAt"
                        } else {
                            val k1d = fn(name, true)
                            Thread.sleep(times[0])
                            val k1u = fn(name, false)
                            Thread.sleep(times[1])
                            val d2At = android.os.SystemClock.elapsedRealtime()
                            val k2d = fn(name, true)
                            Thread.sleep(times.getOrElse(2) { times[0] })
                            val k2u = fn(name, false)
                            Log.i("VoimaRecents", "debug button $name double d2At=$d2At")
                            "double $name k1=$k1d/$k1u k2=$k2d/$k2u d2At=$d2At"
                        }
                    }
                    "toast" -> { fi.voima.thor.panel.overlay.Toasts.show(context, arg ?: "Test"); "ok" }
                    "lights" -> fi.voima.thor.lights.VoimaLights.debug(context, arg, intent.getStringExtra("value"))
                    "onboard" -> { core.settings.update { it.copy(onboardingDone = arg == "true") }; "ok" }
                    "panel" -> { Assistant.toggle(context); "ok" }
                    // The bottom screen's keyboard: toggle, or fields on|off for "Use it for every text field".
                    "keyboard" -> {
                        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(context)
                        when (arg) {
                            "toggle" -> android.os.Handler(android.os.Looper.getMainLooper()).post { runtime.onRequestKeyboard?.invoke() }
                            "fields" -> runtime.keyboardForTextFields = intent.getStringExtra("value") == "on"
                        }
                        Thread.sleep(300)
                        "open=${fi.voima.thor.panel.keyboard.KeyboardHost.current?.isOpen} fields=${runtime.keyboardForTextFields} " +
                            fi.voima.thor.core.PanelEvents.all().filter { it.kind == "Keyboard" }.takeLast(4).joinToString(" | ") { it.detail }
                    }
                    // The panel's look: --es arg theme --ei id 111 (or style, font); without a value it only answers.
                    "look" -> {
                        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(context)
                        val id = intent.getIntExtra("id", -1)
                        if (id >= 0) when (arg) {
                            "theme" -> runtime.themeId = id
                            "style" -> runtime.panelStyle = fi.voima.thor.panel.theme.PanelStyle.fromId(id)
                            "font" -> runtime.panelFont = fi.voima.thor.panel.theme.PanelFont.fromId(id)
                        }
                        "theme=${runtime.themeId} style=${runtime.panelStyle.id} font=${runtime.panelFont.id}"
                    }
                    "tile" -> {
                        val host = fi.voima.thor.panel.host.HostTilesContract.delegate ?: error("no host tiles")
                        arg?.let { k -> host.press(fi.voima.thor.panel.host.HostTileId.fromKey(k) ?: error("no tile $k")) }
                        Thread.sleep(1500)
                        host.tiles.value.entries.joinToString(" | ") { (id, t) -> "${id.key}=${t.label}${if (t.active) "*" else ""}" }
                    }
                    "sleep" -> fi.voima.thor.sleep.VoimaSleep.status(context).let {
                        val sw = fi.voima.thor.sleep.VoimaSleep.switchStates(context)
                        "summary=${fi.voima.thor.sleep.VoimaSleep.summary(context)} wifi=${sw.wifi} bt=${sw.bluetooth} " +
                            "saver=${sw.batterySaver} lid=${it.capabilities.lidFound} saverControl=${it.capabilities.batterySaverControl} " +
                            "restore=${it.pendingRestore} last=${it.log.firstOrNull()?.let { g -> "${g.kind} ${g.steps}" }}"
                    }
                    // Picks a preset by name, "off", or "custom" with ten values, and tells what the engine then had.
                    "equalizer" -> {
                        if (arg != null) core.settings.update {
                            it.copy(
                                equalizer = fi.voima.thor.sound.EqualizerPreset.parse(arg.uppercase()),
                                equalizerCustom = fi.voima.thor.sound.parseCurve(intent.getStringExtra("value")) ?: it.equalizerCustom,
                            )
                        }
                        Thread.sleep(3_000)
                        val equalizer = fi.voima.thor.sound.VoimaEqualizer
                        "${core.settings.value.equalizer} ${core.settings.value.equalizerCustom} ${equalizer.state.value}\n${equalizer.report()}"
                    }
                    "bugreport" -> fi.voima.thor.ui.screens.BugReport.read(context).let { text ->
                        java.io.File(context.cacheDir, "bugreport.txt").writeText(text)
                        "bugreport ${text.length} chars in cache/bugreport.txt"
                    }
                    "recents" -> {
                        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(context)
                        val root = runtime.recentsRoot
                        if (arg == "on" || arg == "off") runtime.replaceAndroidsRecents = arg == "on"
                        val ov = root.overview()
                        "ready=${root.ready} replace=${runtime.replaceAndroidsRecents} displayMode=${runtime.controls.state.value.displayMode} overview=$ov"
                    }
                    else -> "unknown op"
                }
            }.getOrElse { "error: $it" }
            Log.i("VoimaDebug", out)
            pending.resultData = out
            pending.finish()
        }.start()
    }
}
