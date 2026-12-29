package fi.voima.thor.panel.service

import android.os.SystemClock
import android.util.Log
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Reads the ThorOS gpio button without grabbing the device, so native wake remains available. */
internal class ThorOsButtonWatcher(private val onPress: () -> Unit) {
    private var job: Job? = null
    @Volatile private var process: Process? = null
    @Volatile private var lastScreenOn = 0L

    fun screenOn() {
        lastScreenOn = SystemClock.elapsedRealtime()
    }

    fun start(scope: CoroutineScope) {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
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
                    val child = ProcessBuilder("su", "-c", script).start()
                    process = child
                    var held = false
                    child.inputStream.use { input ->
                        InputRecord.readAll(input, keysOnly = true) { record ->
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
                    child.destroy()
                } catch (e: Exception) {
                    if (isActive) Log.w(TAG, "Button reader failed", e)
                } finally {
                    process?.destroy()
                    process = null
                }
                if (isActive) delay(3000)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        process?.destroy()
        process = null
    }

    private companion object { const val TAG = "ThorOsButton" }
}
