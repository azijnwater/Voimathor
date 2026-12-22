package fi.voima.thor.panel.keyboard

/** One installed input method, as far as choosing one to fall back on needs. */
data class InputMethodEntry(val id: String, val system: Boolean, val enabled: Boolean)

/**
 * Which input method Android should use, and how its two settings are written. The player's own must always be the
 * selected one, except while ours is of use.
 */
object KeyboardSelection {
    /** `enabled_input_methods` is `id;subtype;subtype:id`. */
    fun ids(enabled: String?): List<String> =
        enabled.orEmpty().split(':').map { it.substringBefore(';') }.filter { it.isNotBlank() && it != "null" }

    fun withEnabled(enabled: String?, id: String): String =
        if (id in ids(enabled)) enabled.orEmpty() else (entries(enabled) + id).joinToString(":")

    fun withoutEnabled(enabled: String?, id: String): String =
        entries(enabled).filter { it.substringBefore(';') != id }.joinToString(":")

    private fun entries(enabled: String?) = enabled.orEmpty().split(':').filter { it.isNotBlank() && it != "null" }

    /**
     * The input method to give back: [remembered] while it is still installed, otherwise one that is switched on,
     * otherwise one that came with the Thor. Null only when nothing but [ours] is installed.
     */
    fun playersOwn(remembered: String?, installed: List<InputMethodEntry>, ours: String): String? {
        val others = installed.filter { it.id != ours }
        return (others.firstOrNull { it.id == remembered }
            ?: others.firstOrNull { it.enabled && it.system }
            ?: others.firstOrNull { it.enabled }
            ?: others.firstOrNull { it.system }
            ?: others.firstOrNull())?.id
    }

    /** Whether ours can take a text field now. Any "no" leaves the player's own input method selected. */
    data class Conditions(
        val setupDone: Boolean,
        val panelInUse: Boolean,
        val helperConnected: Boolean,
        val unlocked: Boolean,
        val screenOn: Boolean,
        val bothScreens: Boolean,
        val displaysOff: Boolean,
    ) {
        val ready: Boolean
            get() = setupDone && panelInUse && helperConnected && unlocked && screenOn && bothScreens && !displaysOff
    }

    /** Whether ours should be selected: while the keyboard is open, or for every text field when the player chose that. */
    fun wantsOurs(open: Boolean, forTextFields: Boolean, conditions: Conditions, handedOver: Boolean): Boolean =
        open || (forTextFields && conditions.ready && !handedOver)
}
