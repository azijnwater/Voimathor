package fi.voima.thor.power.engine

/** How another app controls the GPU. */
enum class GpuTaker {
    /** It writes the GPU levels itself. */
    LIMITS,

    /** It asks the driver for the top clock, which only works while the levels allow it. It writes no levels. */
    PIN,
}

/**
 * Whether DroidDeck controls the GPU now. AYN's own services write the same files, as root, with values another app could
 * write too, so neither the files nor what is in them can tell who it was. DroidDeck itself does:
 *
 * - Before its first write it leaves a marker with its process id, and beside it the script that puts everything back. The
 *   script names `max_pwrlevel` only while DroidDeck holds the GPU: it drops those lines when it gives the limits up.
 * - While it forces the top clock, a file in its own folder says so. It removes one an ended process left when it starts.
 *
 * A marker counts only while its process runs, since both can outlive a crash or a restart. AYN makes neither, and no
 * other sign counts. Where DroidDeck isn't installed nothing is asked.
 */
internal class OtherGpuApp(private val port: PowerPort, private val installed: () -> Boolean) {
    private var here = false

    sealed interface Answer {
        data class By(val taker: GpuTaker) : Answer
        data object Nobody : Answer

        /** The helper didn't answer. */
        data object Unknown : Answer
    }

    /** A new helper connection: DroidDeck may have been installed since. */
    fun connected() {
        here = installed()
    }

    fun mayAct(): Boolean = here

    fun look(): Answer = when (port.shell(LOOK).getOrNull()?.trim()) {
        "limits" -> Answer.By(GpuTaker.LIMITS)
        "pin" -> Answer.By(GpuTaker.PIN)
        "none" -> Answer.Nobody
        else -> Answer.Unknown
    }

    companion object {
        const val PACKAGE = "com.droiddeck.launcher"

        fun isIts(pkg: String?): Boolean = pkg == PACKAGE || pkg?.startsWith("$PACKAGE.") == true

        /** One line: `limits`, `pin` or `none`. Older versions leave the process id out of the marker's name. */
        fun command(tmp: String = "/data/local/tmp", data: String = "/data/data", proc: String = "/proc"): String =
            """for m in $tmp/ddpw.m $tmp/ddpw.m.*; do [ -e "${'$'}m" ] || continue; n="${'$'}{m#$tmp/ddpw.m}"; p="${'$'}{n#.}"; p="${'$'}{p%%.*}"; """ +
                """[ -n "${'$'}p" ] || { set -- ${'$'}(pidof $PACKAGE); p="${'$'}{1:-none}"; }; """ +
                """grep -qa '^$PACKAGE' "$proc/${'$'}p/cmdline" 2>/dev/null && grep -q max_pwrlevel "$tmp/ddpw.sh${'$'}n" 2>/dev/null && { echo limits; exit 0; }; done; """ +
                """for f in $data/$PACKAGE*/files/gpu-clock-pinned; do [ -e "${'$'}f" ] || continue; k="${'$'}{f#$data/}"; pidof "${'$'}{k%%/*}" >/dev/null && { echo pin; exit 0; }; done; echo none"""

        val LOOK = command()
    }
}
