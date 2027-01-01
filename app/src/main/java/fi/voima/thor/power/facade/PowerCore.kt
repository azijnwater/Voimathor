package fi.voima.thor.power.facade

import fi.voima.thor.R
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ProblemLog
import fi.voima.thor.core.Problem
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.power.auto.AutoLog
import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.auto.FrameGen
import fi.voima.thor.power.auto.FrameTarget
import kotlin.math.roundToInt
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.GpuTaker
import fi.voima.thor.power.engine.AutoTier
import fi.voima.thor.power.engine.Desired
import fi.voima.thor.power.engine.PowerEngine
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.OverlayLayout
import fi.voima.thor.power.store.OverlayPosition
import fi.voima.thor.power.store.PowerStore
import fi.voima.thor.power.store.Priority
import fi.voima.thor.power.store.SavedSetup
import fi.voima.thor.power.store.SetupFile
import fi.voima.thor.power.store.SetupFileRead
import fi.voima.thor.power.store.snappedTo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The engine as the facade drives it. */
interface EngineControl {
    val desired: StateFlow<Desired?>
    val problem: StateFlow<String?>
    val problemDetail: StateFlow<String?> get() = NO_DETAIL
    val autoFan: StateFlow<AutoTier?> get() = NO_AUTO_FAN
    val gpuTaker: StateFlow<GpuTaker?> get() = NO_TAKER
    fun start(run: Boolean, screenOn: Boolean)
    fun setRun(run: Boolean)
    fun settingsChanged()
    fun onSleepStarted()
    fun onRealWake()
    fun previewFan(percent: Int?) {}
    fun lab(fan: fi.voima.thor.power.engine.FanWant?, limits: fi.voima.thor.power.device.Limits?, seconds: Int, governor: fi.voima.thor.power.device.CustomGovernor?) {}
    val labOn: Boolean get() = false

    /** The player's own controller layout while the app in front has another, else null. */
    val ownButtons: StateFlow<ControllerStyle?> get() = NO_BUTTONS
}

private val NO_AUTO_FAN: StateFlow<AutoTier?> = MutableStateFlow(null)
private val NO_BUTTONS: StateFlow<ControllerStyle?> = MutableStateFlow(null)
private val NO_TAKER: StateFlow<GpuTaker?> = MutableStateFlow(null)
private val NO_DETAIL: StateFlow<String?> = MutableStateFlow(null)

class EngineControlOf(private val engine: PowerEngine) : EngineControl {
    override val desired get() = engine.desired
    override val problem get() = engine.problem
    override val problemDetail get() = engine.problemDetail
    override val autoFan get() = engine.autoFan
    override val gpuTaker get() = engine.gpuTaker
    override val ownButtons get() = engine.ownButtons
    override fun start(run: Boolean, screenOn: Boolean) {
        engine.start(run, screenOn)
    }
    override fun setRun(run: Boolean) {
        engine.setRun(run)
    }
    override fun settingsChanged() {
        engine.settingsChanged()
    }
    override fun onSleepStarted() {
        engine.onSleepStarted()
    }
    override fun onRealWake() {
        engine.onRealWake()
    }
    override fun previewFan(percent: Int?) {
        engine.previewFan(percent)
    }
    override fun lab(fan: fi.voima.thor.power.engine.FanWant?, limits: fi.voima.thor.power.device.Limits?, seconds: Int, governor: fi.voima.thor.power.device.CustomGovernor?) {
        engine.lab(fan, limits, seconds, governor)
    }
    override val labOn: Boolean get() = engine.labOn
}

/** What the facade asks Android. */
interface PowerEnv {
    fun blocked(): Blocked?
    fun grants(): Grants
    fun screenHz(): Int?
    fun screenOn(): Boolean
}

/** Saved setups import's outcome: "Imported N setups", or why nothing was. */
sealed interface ImportResult {
    data class Imported(val count: Int) : ImportResult {
        val text: String get() = plural(R.plurals.profiles_imported, count)
    }
    data class Failed(val reason: String) : ImportResult

    companion object {
        val NOT_SETUPS: String get() = str(R.string.not_a_setups_file)
        val NOTHING: String get() = str(R.string.nothing_to_import)
        fun otherSoc(soc: String) = str(R.string.these_setups_are_for_another_chip_x, soc)
    }
}

/**
 * Power's start, state, setters and hooks over the parts. Setters store; while power runs they also nudge the
 * engine, which applies within a tick. Before setup is finished (or while blocked) setters only store.
 */
class PowerCore(
    val store: PowerStore,
    private val engine: EngineControl,
    private val env: PowerEnv,
    helper: StateFlow<HelperStatus>,
    auto: StateFlow<AutoStatus?>,
    game: StateFlow<String?>,
    tables: StateFlow<Tables?>,
    live: StateFlow<PowerSample>,
    scope: CoroutineScope,
    private val onFirstStart: () -> Unit = {},
    private val reads: DiagnosticsReads? = null,
    private val autoLog: AutoLog? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val problems = ProblemLog()

    init {
        scope.launch { engine.problem.collect { text -> text?.let { problems.add(Problem(clock(), it, engine.problemDetail.value)) } } }
    }

    private val blocked = MutableStateFlow(env.blocked())
    private val grants = MutableStateFlow(env.grants())
    private val screenChanges = MutableStateFlow(0)
    private var started = false
    private var pending: Grant? = null
    private var pendingSetting: PendingSetting? = null

    private enum class PendingSetting { OVERLAY, PER_GAME }

    // The controls show whole frames per second. Auto still uses the precise rates.
    private val parts: List<Flow<Any?>> = listOf(
        store.state, engine.desired, engine.problem, engine.autoFan, engine.gpuTaker, helper,
        auto.distinctUntilChanged(::sameAutoForState), game, tables,
        live.map { it.fanPercent }.distinctUntilChanged(), blocked, grants, screenChanges,
    )

    private fun sameAutoForState(a: AutoStatus?, b: AutoStatus?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.pkg == b.pkg &&
            a.key == b.key &&
            a.target == b.target &&
            a.gpuLevel == b.gpuLevel &&
            a.gpuMhz == b.gpuMhz &&
            a.parked == b.parked &&
            a.cooling == b.cooling &&
            a.notRendering == b.notRendering &&
            a.capLifted == b.capLifted &&
            a.capHalves == b.capHalves &&
            a.powerLimited == b.powerLimited &&
            sameFrameGenForState(a.frameGen, b.frameGen)
    }

    private fun sameFrameGenForState(a: FrameGen?, b: FrameGen?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.multiplier == b.multiplier &&
            a.source == b.source &&
            a.overlay == b.overlay &&
            a.droppedPercent == b.droppedPercent &&
            roundFps(a.realFps) == roundFps(b.realFps) &&
            roundFps(a.realFpsShown) == roundFps(b.realFpsShown) &&
            roundFps(a.outputFps) == roundFps(b.outputFps)
    }

    private fun roundFps(v: Double): Int = if (v.isFinite()) v.roundToInt() else Int.MIN_VALUE

    private val compose = {
        val s = store.value
        val g = game.value
        val own = g?.takeIf { s.perGame }?.let { s.games[it] }
        val hz = env.screenHz()
        val a = auto.value
        PowerState(
            blocked = blocked.value,
            settings = s,
            helper = helper.value,
            desired = engine.desired.value,
            modeInEffect = own?.mode ?: GameMode.Of(s.mode),
            source = engine.desired.value?.source,
            game = g,
            screenHz = hz,
            offers = hz?.let { FrameTarget.offered(it) }.orEmpty(),
            frameTarget = a?.target ?: FrameTarget.resolve(own?.share ?: s.frameShare, hz),
            auto = a,
            tables = tables.value,
            fanPercent = live.value.fanPercent,
            grants = grants.value,
            problem = engine.problem.value,
            autoFan = engine.autoFan.value,
            gpuTaker = engine.gpuTaker.value,
        )
    }

    val state: StateFlow<PowerState> =
        combine(parts) { compose() }.stateIn(scope, SharingStarted.Eagerly, compose())

    private val tablesNow: () -> Tables? = { tables.value }

    // ---- Start ----------------------------------------------------------------------------------------------------

    /** Safe to call repeatedly. Returns false while power can't run (setup, another power app, not a Thor). */
    @Synchronized fun start(): Boolean {
        val b = env.blocked()
        blocked.value = b
        grants.value = env.grants()
        // Also while blocked: the pages still save targets then, and those must not be moved later.
        if (!started) store.migrateFrameTargets(env.screenHz())
        if (b != null) {
            if (started) {
                engine.setRun(false)
            } else if (leftBehind && (b == Blocked.STANDALONE || b == Blocked.SETUP)) {
                // The last process ended before it could give this back.
                engine.start(run = false, env.screenOn())
            }
            return false
        }
        if (!started) {
            started = true
            engine.start(store.value.manage, env.screenOn())
            onFirstStart()
        } else {
            engine.setRun(store.value.manage)
        }
        return true
    }

    /** Only power can give these back: AYN's fan, and the player's controller layout. */
    private val leftBehind: Boolean get() = store.ledger.fanDriven || store.ledger.layout != null

    /** The player's own controller layout while the app in front has another, else null. */
    val ownButtons: StateFlow<ControllerStyle?> get() = engine.ownButtons

    private val running: Boolean get() = started && blocked.value == null

    private fun changed() {
        if (running) engine.settingsChanged()
    }

    /**
     * MainActivity's resume: finishes a switch waiting for a grant. Returns the next grant to ask for, or null.
     * Coming back without the grant drops the request.
     */
    @Synchronized fun onResume(): Grant? {
        retryHelper()
        grants.value = env.grants()
        val p = pendingSetting ?: return null
        val missing = missing(p)
        if (missing == null) {
            clearPending()
            when (p) {
                PendingSetting.OVERLAY -> store.setOverlay(true)
                PendingSetting.PER_GAME -> store.setPerGame(true)
            }
            changed()
            return null
        }
        if (missing != pending) {
            pending = missing
            return missing
        }
        clearPending()
        return null
    }

    /** Asks for the root helper again after it gave up. Does nothing while it runs or is still being started. */
    fun retryHelper() {
        if (state.value.helper is HelperStatus.NotRunning) changed()
    }

    private fun missing(p: PendingSetting): Grant? {
        val g = grants.value
        val needed = when (p) {
            PendingSetting.OVERLAY -> listOf(Grant.USAGE_ACCESS, Grant.OVERLAY)
            PendingSetting.PER_GAME -> listOf(Grant.USAGE_ACCESS)
        }
        return needed.firstOrNull { !g.has(it) }
    }

    private fun clearPending() {
        pending = null
        pendingSetting = null
    }

    @Synchronized private fun turnOnWithGrants(p: PendingSetting, on: Boolean, set: (Boolean) -> Unit): Grant? {
        if (!on) {
            if (pendingSetting == p) clearPending()
            set(false)
            changed()
            return null
        }
        grants.value = env.grants()
        val missing = missing(p)
        if (missing == null) {
            set(true)
            changed()
            return null
        }
        pendingSetting = p
        pending = missing
        return missing
    }

    // ---- Setters --------------------------------------------------------------------------------------------------

    fun setManage(on: Boolean) {
        store.setManage(on)
        if (running) engine.setRun(on)
    }

    /** Replaces all power settings at once (e.g. config import) and nudges the engine if running. */
    @Synchronized fun replaceSettings(next: fi.voima.thor.power.store.PowerSettings) {
        clearPending()
        store.update { next }
        if (running) {
            engine.setRun(store.value.manage)
            engine.settingsChanged()
        }
    }

    /** Resets power settings to clean defaults and stops active engine management. */
    @Synchronized fun reset() {
        clearPending()
        store.reset(clearLedger = !started && !leftBehind)
        blocked.value = env.blocked()
        if (started) {
            engine.previewFan(null)
            engine.setRun(false)
        }
    }

    fun setMode(mode: PowerMode) = store.setMode(mode).also { changed() }
    fun setMaxGpuTop(on: Boolean) = store.setMaxGpuTop(on).also { changed() }
    fun setModesShown(modes: Set<PowerMode>) = store.setModesShown(modes)
    fun setFrameShare(share: FrameShare) = store.setFrameShare(share).also { changed() }
    fun setPriority(priority: Priority) = store.setPriority(priority).also { changed() }
    fun setPark(on: Boolean) = store.setPark(on).also { changed() }
    fun setWattLimit(watts: Int) = store.setWattLimit(watts).also { changed() }

    /** Stores one cluster's limit, moved to the nearest real frequency. */
    fun setCustomCpu(policy: Int, khz: Int) {
        val snapped = tablesNow()?.policies?.firstOrNull { it.id == policy }?.nearest(khz) ?: khz
        store.setCustomCpu(policy, snapped)
        changed()
    }

    /** Stores the GPU limit, moved to the nearest real level's clock. */
    fun setCustomGpu(khz: Int) {
        val gpu = tablesNow()?.gpu
        store.setCustomGpu(gpu?.let { it.khz(it.level(khz)) } ?: khz)
        changed()
    }

    /** "Apply limits": Custom with the Custom limits (no saved setup selected). */
    fun applyLimits() {
        store.selectSetup(null)
        store.setMode(PowerMode.CUSTOM)
        changed()
    }

    fun setCustomGovernor(governor: CustomGovernor) = store.setCustomGovernor(governor).also { changed() }
    fun setLowerClocksAsleep(on: Boolean) = store.setLowerClocksAsleep(on).also { changed() }

    /** Null hands the fan back to the vendor's own control (not managed). */
    fun setFanMode(mode: FanMode?) = store.setFanMode(mode).also { changed() }
    fun setFanStyle(style: FanStyle) = store.setFanStyle(style).also { changed() }
    fun setFanCurve(points: List<FanPoint>) = store.setFanCurve(points).also { changed() }
    fun setFanShift(percent: Int) = store.setFanShift(percent).also { changed() }
    fun setHoldTemp(tempC: Int) = store.setHoldTemp(tempC).also { changed() }
    fun setFanBatteryGuard(on: Boolean) = store.setFanBatteryGuard(on).also { changed() }
    fun previewFan(percent: Int?) = engine.previewFan(percent)

    fun lab(fan: fi.voima.thor.power.engine.FanWant?, limits: fi.voima.thor.power.device.Limits?, seconds: Int, governor: fi.voima.thor.power.device.CustomGovernor? = null) =
        engine.lab(fan, limits, seconds, governor)

    val labOn: Boolean get() = engine.labOn
    val screenOn: Boolean get() = env.screenOn()

    /** The panel's slider: Custom with a flat curve at [percent]. The fan follows a drag's steps too, which don't [save]. */
    fun setFanSlider(percent: Int, save: Boolean = true) = store.setFanSlider(percent, save).also { changed() }
    fun setShowThorsOwnFan(on: Boolean) = store.setShowThorsOwnFan(on).also { changed() }

    /** Returns the grant to ask for first, or null when it was set. */
    fun setPerGame(on: Boolean): Grant? = turnOnWithGrants(PendingSetting.PER_GAME, on, store::setPerGame)
    fun setBanner(on: Boolean) = store.setBanner(on).also { changed() }

    /** Returns the grant to ask for first, or null when it was set. */
    fun setOverlay(on: Boolean): Grant? = turnOnWithGrants(PendingSetting.OVERLAY, on, store::setOverlay)
    fun setOverlayElements(elements: Set<OverlayElement>) = store.setOverlayElements(elements).also { changed() }
    fun setOverlayLayout(layout: OverlayLayout) = store.setOverlayLayout(layout).also { changed() }
    fun setOverlaySize(percent: Int) = store.setOverlaySize(percent).also { changed() }
    fun setOverlayOpacity(percent: Int) = store.setOverlayOpacity(percent).also { changed() }
    fun setOverlayPosition(position: OverlayPosition?) = store.setOverlayPosition(position).also { changed() }
    fun setQuickMenu(on: Boolean) = store.setQuickMenu(on).also { changed() }
    fun setShortcut(codes: List<Int>) = store.setShortcut(codes).also { changed() }

    // ---- Per-game -------------------------------------------------------------------------------------------------

    /** An entry with every field at Default is removed. */
    fun saveGame(game: GameSettings, save: Boolean = true) = store.saveGame(game, save).also { changed() }
    fun removeGame(pkg: String) = store.removeGame(pkg).also { changed() }

    // ---- Saved setups ---------------------------------------------------------------------------------------------

    fun createSetup(name: String, limits: Limits): SavedSetup = store.createSetup(name.trim(), snapped(limits)).also { changed() }
    fun updateSetup(setup: SavedSetup) {
        val l = snapped(setup.limits)
        store.updateSetup(setup.copy(name = setup.name.trim(), cpuKhz = l.cpuKhz, gpuKhz = l.gpuKhz))
        changed()
    }
    fun deleteSetup(id: String) = store.deleteSetup(id).also { changed() }
    fun deleteAllSetups() = store.deleteAllSetups().also { changed() }

    /** Null selects none. */
    fun selectSetup(id: String?) = store.selectSetup(id).also { changed() }

    /** Custom with this setup's limits. */
    fun applySetup(id: String) {
        if (store.value.setups.none { it.id == id }) return
        store.selectSetup(id)
        store.setMode(PowerMode.CUSTOM)
        changed()
    }

    /** The `voimathor-power-setups` JSON of every saved setup; null when there are none. */
    fun exportSetups(): String? = store.value.setups.takeIf { it.isNotEmpty() }?.let { SetupFile.export(Thor.soc(), it) }

    /**
     * Reads both export formats. Adds every setup, " (2)", " (3)"... on a name clash, each value moved to the
     * nearest real table entry (kept as read while the tables aren't read yet; the mode caps snap them when applied).
     */
    fun importSetups(json: String): ImportResult = when (val read = SetupFile.read(json, Thor.soc())) {
        SetupFileRead.NotSetups -> ImportResult.Failed(ImportResult.NOT_SETUPS)
        is SetupFileRead.OtherSoc -> ImportResult.Failed(ImportResult.otherSoc(read.soc))
        is SetupFileRead.Setups -> if (read.setups.isEmpty()) ImportResult.Failed(ImportResult.NOTHING) else {
            val names = store.value.setups.map { it.name }.toMutableSet()
            read.setups.forEach { s ->
                val name = SetupFile.uniqueName(s.name, names)
                names += name
                store.createSetup(name, snapped(s.limits))
            }
            changed()
            ImportResult.Imported(read.setups.size)
        }
    }

    private fun snapped(limits: Limits): Limits = tablesNow()?.let { limits.snappedTo(it.policies, it.gpu) } ?: limits

    // ---- Hooks ----------------------------------------------------------------------------------------------------

    /** The top screen may run at another rate now. [PowerEnv.screenHz] must already give the new one. */
    fun onScreenChanged() = screenChanges.update { it + 1 }

    fun onSleepStarted() {
        if (running) engine.onSleepStarted()
    }

    fun onRealWake() {
        // Also while blocked, or the lower clocks of the sleep would stay once power is back.
        if (started) engine.onRealWake()
    }

    /** The power diagnostics text. Reads the device; call it off the main thread. */
    fun diagnosticsText(nameOnlySavedGames: Boolean = false): String {
        val st = state.value
        return PowerDiagnostics.text(
            DiagnosticsData(
                about = reads?.about(),
                state = st,
                rootUp = reads?.rootUp(),
                ledger = store.ledger,
                now = reads?.now(st.tables),
                problems = problems.all(),
                problemDetail = engine.problemDetail.value,
                nameOnlySavedGames = nameOnlySavedGames,
                autoLog = autoLog,
            ),
        )
    }
}
