package fi.voima.thor.power.device

/**
 * Which Windows game an app such as DroidDeck or Winlator is running, from the command lines of all processes: the Steam
 * app id when a `SteamLaunch AppId=<n>` line is present, else the first `.exe` that isn't Wine, Proton or Steam plumbing.
 */
object GameIdentity {
    private val STEAM = Regex("SteamLaunch\\s+AppId=(\\d+)")
    private val EXE = Regex("\\.exe(?=$|[\\s\"'])", RegexOption.IGNORE_CASE)
    private val PLUMBING = setOf(
        "wineboot.exe", "explorer.exe", "services.exe", "steam.exe", "steamwebhelper.exe", "winedevice.exe",
        "plugplay.exe", "svchost.exe", "rpcss.exe", "conhost.exe", "start.exe", "cmd.exe", "rundll32.exe",
        "steamservice.exe", "gameoverlayui.exe", "winhandler.exe", "wineserver.exe", "tabtip.exe", "winemenubuilder.exe",
    )
    private val PLUMBING_WORDS = listOf("crash", "reporter")

    /** `steam:<appid>`, or the `.exe` file name as it appears; null when neither is found. */
    fun parse(commandLines: List<String>): String? {
        commandLines.firstNotNullOfOrNull { STEAM.find(it) }?.let { return "steam:${it.groupValues[1]}" }
        for (line in commandLines) {
            for (match in EXE.findAll(line)) {
                val name = exeName(line, match.range.last + 1)
                val lower = name.lowercase()
                if (lower == ".exe" || lower in PLUMBING || PLUMBING_WORDS.any { it in lower }) continue
                return name
            }
        }
        return null
    }

    /**
     * The file name ending at [end]: back to the last path separator or quote. Only a name after a Windows `\`
     * may hold spaces (`C:\Program Files\My Game\My Game.exe`); otherwise a space also ends it.
     */
    private fun exeName(line: String, end: Int): String {
        val head = line.substring(0, end)
        val sep = head.indexOfLast { it == '\\' || it == '/' || it == '"' || it == '\'' || it == '=' }
        var name = head.substring(sep + 1)
        if (sep < 0 || head[sep] != '\\') name = name.substringAfterLast(' ').substringAfterLast('\t')
        return name.trim()
    }
}
