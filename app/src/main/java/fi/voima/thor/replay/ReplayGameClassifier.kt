package fi.voima.thor.replay

/**
 * Decides whether the foreground app on the top screen counts as a game for [ReplayMode.GAMES_ONLY].
 *
 * The player's "Your games" list (Power > Games) is the only game list: Android's own game tag
 * (`CATEGORY_GAME` / `FLAG_IS_GAME`) is set by each developer and most emulators leave it out, so it is not used.
 * Voimathor itself and any installed home/launcher never count, even if listed.
 */
object ReplayGameClassifier {
    fun isGame(
        pkg: String?,
        selfPackage: String,
        homePackages: Set<String>,
        userGames: Set<String>,
    ): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (pkg == selfPackage) return false
        if (pkg in homePackages) return false
        return pkg in userGames
    }
}
