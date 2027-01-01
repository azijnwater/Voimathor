package fi.voima.thor.panel.service

import android.os.SystemClock
import android.util.Log
import fi.voima.thor.core.root.SuTransport
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Reads the ThorOS gpio button without grabbing the device, so native wake remains available. */
internal class ThorOsButtonWatcher(
    private val open: (ProcessBuilder) -> Process = ProcessBuilder::start,
    private val onPress: () -> Unit,
) {
    private var job: Job? = null
    private val rootAnswered = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var process: Process? = null
    @Volatile private var lastScreenOn = 0L

    fun screenOn() {
        lastScreenOn = SystemClock.elapsedRealtime()
    }

    fun start(scope: CoroutineScope) {
        if (job != null) return
        SuTransport.onRoot = { rootAnswered.trySend(Unit) }
        job = scope.launch(Dispatchers.IO) {
            var failures = 0
            while (isActive) {
                // Only an answer from here on says that a try refused now is worth another.
                rootAnswered.tryReceive()
                try {
                    // Input event numbers can change after reboot. Match the kernel device name.
                    val script = """
                        for d in /sys/class/input/event*; do
                            [ -r "${'$'}d/device/name" ] || continue
                            read -r name < "${'$'}d/device/name"
                            if [ "${'$'}name" = gpio-keys ]; then
                                exec /system/bin/cat "/dev/input/${'$'}{d##*/}"
                            fi
                        done
                        exit 1
                    """.trimIndent()
                    val child = open(ProcessBuilder("su", "-c", script))
                    process = child
                    // A stop that came while su started found nothing to end.
                    ensureActive()
                    var held = false
                    var worked = false
                    child.inputStream.use { input ->
                        InputRecord.readAll(input, keysOnly = true) { record ->
                            failures = 0
                            worked = true
                            if (record.isKey && record.code == InputDeviceList.KEY_F24) {
                                when (record.value) {
                                    0 -> held = false
                                    1 -> if (!held) {
                                        held = true
                                        // A press that wakes the device must not also open the panel.
                                        if (SystemClock.elapsedRealtime() - lastScreenOn > 900) onPress()
                                    }
                                }
                            }
                        }
                    }
                    val exit = child.waitFor()
                    child.destroy()
                    // Some su could refuse without an error, so an end without a single key counts too.
                    if (exit != 0 || !worked) failures++
                } catch (e: Exception) {
                    if (isActive) Log.w(TAG, "Button reader failed", e)
                    failures++
                } finally {
                    process?.destroy()
                    process = null
                }
                // A denied su must not generate a new prompt every few seconds.
                if (failures >= 3) {
                    Log.w(TAG, "Button reader waits for root after repeated failures")
                    rootAnswered.receive()
                    failures = 0
                } else if (failures > 0) {
                    withTimeoutOrNull(30_000) { rootAnswered.receive() }
                } else {
                    delay(3000)
                }
            }
        }
    }

    fun stop() {
        SuTransport.onRoot = null
        job?.cancel()
        job = null
        process?.destroy()
        process = null
    }

    private companion object { const val TAG = "ThorOsButton" }
}
