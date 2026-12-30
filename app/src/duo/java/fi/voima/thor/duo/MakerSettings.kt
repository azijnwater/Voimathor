package fi.voima.thor.duo

/** Which rows of Android's system settings go in the report: the maker's switches, never a text a player typed or picked. */
object MakerSettings {
    private val topics = Regex("fan|perform|light|led|screen|display|bright|refresh|charg|trigger|abxy|controller|joystick|focus|dual|volume_level|hall|lid", RegexOption.IGNORE_CASE)
    private val personal = Regex("name|user|account|uri|path|file|ringtone|sound|address|ssid|wallpaper|package|app_?list", RegexOption.IGNORE_CASE)
    private val plainValue = Regex("-?[0-9]{1,8}(\\.[0-9]+)?([,;]-?[0-9]{1,8}(\\.[0-9]+)?){0,7}|true|false")

    /** Returns the safe value for a hardware setting, "(text left out)" for non-numeric text, or null if excluded. */
    fun safeValue(name: String, value: String?): String? {
        if (!topics.containsMatchIn(name) || personal.containsMatchIn(name)) return null
        return when {
            value == null -> null
            plainValue.matches(value) -> value
            else -> "(text left out)"
        }
    }

    /** `name = value`, with a value that isn't a plain number left out; null when the row isn't about the hardware. */
    fun line(name: String, value: String?): String? {
        if (!topics.containsMatchIn(name) || personal.containsMatchIn(name)) return null
        return when {
            value == null -> "$name is not set"
            plainValue.matches(value) -> "$name = $value"
            else -> "$name holds a text (left out)"
        }
    }
}
