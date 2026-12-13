package fi.voima.thor.core.priv

import android.os.IBinder

/**
 * Entry point run as root through PServer: `CLASSPATH=<apk> app_process /system/bin fi.voima.thor.core.priv.RootMain ...`.
 * Root (uid 0) is exempt from hidden-API checks, so it can call IDisplayManager directly. One-shot by design:
 * no long-lived helper process to supervise; this entry only sets and reads per-display brightness.
 *
 *   brightness <displayId> <0..1 | -1 for off>
 *   get-brightness <displayId>
 */
object RootMain {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            when (args.getOrNull(0)) {
                "brightness" -> {
                    val display = args[1].toInt()
                    val value = args[2].toFloat()
                    call("setBrightness", display, value)
                    println("OK")
                }
                "get-brightness" -> println(call("getBrightness", args[1].toInt()) ?: "null")
                else -> println("ERR usage")
            }
        } catch (t: Throwable) {
            println("ERR ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun displayManager(): Any {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "display") as IBinder
        val stub = Class.forName("android.hardware.display.IDisplayManager\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
    }

    private fun call(name: String, vararg args: Any): Any? {
        val dm = displayManager()
        val method = dm.javaClass.methods.first { it.name == name && it.parameterTypes.size == args.size }
        return method.invoke(dm, *args)
    }
}
