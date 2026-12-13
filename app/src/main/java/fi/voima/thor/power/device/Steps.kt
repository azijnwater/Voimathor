package fi.voima.thor.power.device

/** One thing to do to the device. Plans are lists of these, run in order. */
sealed interface Step {
    /** Write [value] to [path], changing its mode before and after when given (e.g. `666`, `444`). */
    data class Write(val path: String, val value: String, val modeBefore: String? = null, val modeAfter: String? = null) : Step

    data class Shell(val command: String) : Step

    /** Read [path] back; it should hold [value]. */
    data class ExpectFile(val path: String, val value: String) : Step

    /** Run [command]; its first output line should be [value]. */
    data class ExpectOutput(val command: String, val value: String) : Step
}

/** The shell statements for one step; checks have none (they need a reader that compares). */
fun Step.statements(): List<String> = when (this) {
    is Step.Write -> listOfNotNull(
        modeBefore?.let { "chmod $it $path" },
        "echo $value > $path",
        modeAfter?.let { "chmod $it $path" },
    )
    is Step.Shell -> listOf(command)
    is Step.ExpectFile, is Step.ExpectOutput -> emptyList()
}

fun List<Step>.statements(): List<String> = flatMap { it.statements() }

internal fun settingsPut(key: String, value: String) = Step.Shell("settings put system $key $value")
