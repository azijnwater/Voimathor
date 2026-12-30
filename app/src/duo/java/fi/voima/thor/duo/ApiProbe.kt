package fi.voima.thor.duo

/**
 * Passively inspects whether Android internal classes and methods that Voimathor relies on exist on this Android
 * version, and lists their parameter types. Nothing is ever invoked or instantiated.
 */
object ApiProbe {
    private data class Target(val className: String, val methods: List<String>)

    private val TARGETS = listOf(
        Target(
            "android.view.SurfaceControl",
            listOf("createDisplay", "destroyDisplay", "getPhysicalDisplayIds", "getPhysicalDisplayToken", "captureDisplay", "mirrorDisplay", "setDisplayPowerMode", "setDisplaySurface"),
        ),
        Target(
            "android.hardware.display.IDisplayManager",
            listOf("setTemporaryBrightness", "setBrightness", "getDisplayInfo", "getDisplayIds"),
        ),
        Target(
            "android.view.IWindowManager",
            listOf("getInitialDisplaySize", "getBaseDisplaySize", "freezeDisplayRotation", "setDisplayImePolicy"),
        ),
        Target(
            "android.app.IActivityTaskManager",
            listOf("getTasks", "getRecentTasks", "moveRootTaskToDisplay", "removeTask", "setFocusedRootTask"),
        ),
        Target(
            "android.app.IActivityManager",
            listOf("forceStopPackage", "getRunningAppProcesses"),
        ),
        Target(
            "android.media.IAudioService",
            listOf("setStreamVolume", "setMasterMute"),
        ),
        Target(
            "android.media.projection.IMediaProjectionManager",
            listOf("createProjection"),
        ),
        Target(
            "android.os.PowerManager",
            listOf("goToSleep", "wakeUp"),
        ),
        Target(
            "android.view.IWindowSession",
            listOf("addToDisplayAsUser", "relayout"),
        ),
    )

    fun inspect(): List<String> = TARGETS.map { target ->
        try {
            val cls = Class.forName(target.className)
            val all = (cls.declaredMethods.toList() + cls.methods.toList()).distinctBy {
                it.name + it.parameterTypes.joinToString(",") { p -> p.simpleName }
            }
            val found = target.methods.mapNotNull { name ->
                val matches = all.filter { it.name == name }
                if (matches.isEmpty()) null
                else matches.joinToString(" | ") { m ->
                    "${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }})"
                }
            }
            val missing = target.methods.filter { name -> all.none { it.name == name } }
            val shortName = target.className.substringAfterLast('.')
            buildString {
                append("$shortName: ")
                if (found.isNotEmpty()) append("found=[${found.joinToString("; ")}]") else append("found=[]")
                if (missing.isNotEmpty()) append(" missing=[${missing.joinToString(",")}]")
            }
        } catch (t: Throwable) {
            "${target.className.substringAfterLast('.')}: class unavailable (${t.javaClass.simpleName})"
        }
    }
}
