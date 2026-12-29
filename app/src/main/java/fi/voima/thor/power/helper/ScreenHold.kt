package fi.voima.thor.power.helper

import android.os.IBinder
import android.os.Parcel
import kotlin.math.abs

data class ScreenMode(val id: Int, val hz: Float)

data class ModeSpecs(val mode: Int, val allowGroup: Boolean, val min: Float, val max: Float)

/** SurfaceFlinger's modes and backdoor override on the built-in top screen. */
interface ScreenModes {
    fun modes(): List<ScreenMode>
    fun specs(): ModeSpecs?
    fun setSpecs(specs: ModeSpecs): Boolean
    /** The refresh rate SurfaceFlinger is actively running at right now, or null if unreadable. */
    fun activeHz(): Float? = specs()?.let { s -> modes().firstOrNull { it.id == s.mode }?.hz }

    /** Ends SurfaceFlinger's forced mode override when called with a non-existent mode id (-1). */
    fun force(id: Int): Boolean
}

/**
 * One-shot cleanup for a refresh-rate hold left behind by an earlier build that was killed or updated while holding.
 * Clears SurfaceFlinger's override (`force(-1)`), restores specs matching the player's general setting, and verifies
 * by reading back both desired specs and active refresh rate.
 */
class ScreenHold(private val screen: ScreenModes, private val general: () -> Pair<Float?, Float?>) {

    @Synchronized fun release(): Boolean {
        val now = general()
        val modes = screen.modes()
        val base = screen.specs() ?: return false
        val target = from(base, now, modes)
        val expectedHz = modes.firstOrNull { it.id == target.mode }?.hz
        repeat(RELEASE_TRIES) {
            screen.force(NO_MODE)
            if (screen.setSpecs(target) && verified(target, expectedHz)) return true
        }
        return false
    }

    private fun verified(target: ModeSpecs, expectedHz: Float?): Boolean {
        val current = screen.specs() ?: return false
        if (current.mode != target.mode || abs(current.max - target.max) > 1f) return false
        val active = screen.activeHz()
        if (active != null && expectedHz != null && abs(active - expectedHz) > 1f) return false
        return true
    }

    private fun from(specs: ModeSpecs, general: Pair<Float?, Float?>, modes: List<ScreenMode>): ModeSpecs {
        val fastest = modes.maxOfOrNull { it.hz } ?: return specs
        val max = general.second?.takeIf { it > 0 } ?: fastest
        val min = (general.first ?: 0f).coerceAtMost(max)
        val pick = modes.filter { it.hz <= max + 1f }.maxByOrNull { it.hz } ?: modes.minByOrNull { it.hz }
        return ModeSpecs(pick?.id ?: specs.mode, specs.allowGroup, min, max)
    }

    private companion object {
        const val NO_MODE = -1
        const val RELEASE_TRIES = 2
    }
}

/** Real SurfaceFlinger calls from the root helper. */
class SurfaceFlingerModes(private val binder: () -> IBinder?) : ScreenModes {
    private val control by lazy { Class.forName("android.view.SurfaceControl") }
    private val specsType by lazy { Class.forName("android.view.SurfaceControl\$DesiredDisplayModeSpecs") }
    private val token by lazy {
        val ids = control.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
        control.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType).invoke(null, ids[0]) as IBinder
    }

    override fun modes(): List<ScreenMode> = runCatching {
        val info = control.getMethod("getDynamicDisplayInfo", IBinder::class.java).invoke(null, token)!!
        val all = info.javaClass.getField("supportedDisplayModes").get(info) as Array<*>
        all.filterNotNull()
            .map { ScreenMode(int(it, "id"), it.javaClass.getField("refreshRate").getFloat(it)) }
    }.getOrDefault(emptyList())

    override fun activeHz(): Float? = runCatching {
        val info = control.getMethod("getDynamicDisplayInfo", IBinder::class.java).invoke(null, token)!!
        val active = info.javaClass.getField("activeDisplayModeId").getInt(info)
        val all = (info.javaClass.getField("supportedDisplayModes").get(info) as Array<*>).filterNotNull()
        all.firstOrNull { it.javaClass.getField("id").getInt(it) == active }
            ?.let { it.javaClass.getField("refreshRate").getFloat(it) }
    }.getOrNull()

    override fun specs(): ModeSpecs? = runCatching {
        val s = control.getMethod("getDesiredDisplayModeSpecs", IBinder::class.java).invoke(null, token)!!
        fun float(name: String) = specsType.getField(name).getFloat(s)
        ModeSpecs(
            mode = int(s, "defaultMode"),
            allowGroup = specsType.getField("allowGroupSwitching").getBoolean(s),
            min = float("primaryRefreshRateMin"),
            max = float("primaryRefreshRateMax"),
        )
    }.getOrNull()

    override fun setSpecs(specs: ModeSpecs): Boolean = runCatching {
        val ctor = specsType.getConstructor(
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
        )
        val obj = ctor.newInstance(specs.mode, specs.allowGroup, specs.min, specs.max, specs.min, specs.max)
        control.getMethod("setDesiredDisplayModeSpecs", IBinder::class.java, specsType).invoke(null, token, obj)
    }.isSuccess

    override fun force(id: Int): Boolean {
        val sf = binder() ?: return false
        val data = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SF_INTERFACE)
            data.writeInt(id)
            sf.transact(SET_DEBUG_MODE, data, null, 0)
        } catch (_: Throwable) {
            false
        } finally {
            data.recycle()
        }
    }

    private fun int(obj: Any, field: String) = obj.javaClass.getField(field).getInt(obj)

    private companion object {
        const val SF_INTERFACE = "android.ui.ISurfaceComposer"
        /** SurfaceFlinger::onTransact's debug mode override; -1 ends it. */
        const val SET_DEBUG_MODE = 1035
    }
}
