package fi.voima.thor.panel.media

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

data class MediaOutput(val id: Int, val name: String, val kind: Kind, val active: Boolean, val battery: Int? = null) {
    enum class Kind { SPEAKER, BLUETOOTH, WIRED, USB }

    /** The name to show. The root worker lists the devices and has no app text, so a device without a name of its own gets one here. */
    val label: String
        get() = name.ifBlank {
            when (kind) {
                Kind.SPEAKER -> str(R.string.thor_speakers)
                Kind.WIRED -> str(R.string.wired_headphones)
                Kind.USB -> str(R.string.usb_audio)
                Kind.BLUETOOTH -> str(R.string.bluetooth_audio)
            }
        }
}

/** Where a remote player can move its sound, by route id. The Thor's speakers have an empty name, as in [MediaOutput.label]. */
data class RemoteRoutes(val name: String? = null, val targets: Map<String, String> = emptyMap())

data class MediaOutputs(
    val devices: List<MediaOutput>,
    val manual: Boolean = false,
    val available: Boolean = true,
) {
    companion object {
        const val AUTOMATIC = -1
    }
}

private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()

/** The ids of the outputs that media plays on now. */
internal fun AudioManager.outputsInUse(): Set<Int> = getAudioDevicesForAttributes(media).mapTo(mutableSetOf()) { it.id }

private fun AudioDeviceInfo.kind() = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> MediaOutput.Kind.SPEAKER
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> MediaOutput.Kind.BLUETOOTH
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_LINE_ANALOG -> MediaOutput.Kind.WIRED
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> MediaOutput.Kind.USB
    else -> null
}

private fun Context.battery(address: String): Int? = runCatching {
    val device = getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(address)
    (BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(device) as Int).takeIf { it in 0..100 }
}.getOrNull()

/** Calls [changed] on the main thread when an output comes or goes, until the returned function is called. */
internal fun Context.onOutputsChanged(changed: () -> Unit): () -> Unit {
    val audio = getSystemService(AudioManager::class.java)
    fun ids() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toSet()
    // Android first reports every device there already is.
    var known = ids()
    val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) = check()
        override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) = check()
        private fun check() {
            val now = ids()
            if (now == known) return
            known = now
            changed()
        }
    }
    audio.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    return { audio.unregisterAudioDeviceCallback(callback) }
}

// Only the root worker may change the strategy. Resolve the port again on every request in case it was unplugged.
internal fun Context.mediaOutputs(select: Int? = null, privileged: Boolean = false): MediaOutputs {
    val audio = getSystemService(AudioManager::class.java)
    val ports = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.kind() != null }
    var manual = false
    val available = privileged && runCatching {
        val strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy")
        val strategies = strategyClass.getMethod("getAudioProductStrategies").invoke(null) as List<*>
        val supports = strategyClass.getMethod("supportsAudioAttributes", AudioAttributes::class.java)
        val strategy = strategies.first { supports.invoke(it, media) == true }
        val manager = AudioManager::class.java
        val accepted = when (select) {
            null -> true
            MediaOutputs.AUTOMATIC -> manager.getMethod("removePreferredDeviceForStrategy", strategyClass)
                .invoke(audio, strategy) == true
            else -> {
                val port = ports.first { it.id == select }
                val attributes = Class.forName("android.media.AudioDeviceAttributes")
                val device = attributes.getConstructor(AudioDeviceInfo::class.java).newInstance(port)
                manager.getMethod("setPreferredDeviceForStrategy", strategyClass, attributes)
                    .invoke(audio, strategy, device) == true
            }
        }
        manual = manager.getMethod("getPreferredDeviceForStrategy", strategyClass).invoke(audio, strategy) != null
        accepted
    }.getOrDefault(false)
    val active = audio.outputsInUse()
    val devices = ports.map { port ->
        val kind = requireNotNull(port.kind())
        val name = when (kind) {
            MediaOutput.Kind.SPEAKER, MediaOutput.Kind.WIRED -> ""
            MediaOutput.Kind.USB, MediaOutput.Kind.BLUETOOTH -> port.productName.toString()
        }
        val level = if (privileged && kind == MediaOutput.Kind.BLUETOOTH) battery(port.address) else null
        MediaOutput(port.id, name, kind, port.id in active, level)
    }
    return MediaOutputs(devices.sortedBy { it.kind }, manual, available)
}
