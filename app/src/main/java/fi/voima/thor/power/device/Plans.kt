package fi.voima.thor.power.device

import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.controls.ThorSystemControls

enum class PowerMode {
    AUTO, BATTERY_SAVER, BALANCED, MAX, UNDERCLOCK_SMALL, UNDERCLOCK_MEDIUM, UNDERCLOCK_LARGE, CUSTOM;

    companion object {
        /** The modes every player starts with. */
        val PLAIN = setOf(AUTO, BATTERY_SAVER, BALANCED, MAX)

        /** The modes a player can show or hide; Custom comes with Advanced settings. */
        val PICKABLE = entries - CUSTOM

        val UNDERCLOCKS = listOf(UNDERCLOCK_SMALL, UNDERCLOCK_MEDIUM, UNDERCLOCK_LARGE)
    }
}

enum class CustomGovernor { POWER_SAVE, BALANCED, PERFORMANCE }

/** The owner's Custom limits: kHz per policy id, and the GPU in kHz. Missing entries mean the top. */
data class Limits(val cpuKhz: Map<Int, Int> = emptyMap(), val gpuKhz: Int? = null) : java.io.Serializable

/**
 * What a mode writes: a real table frequency per policy id, and a GPU level (null when the GPU can't be read). [gpuHeldAt] is the
 * slowest level the GPU may drop to, where that isn't [GpuTable.floor].
 */
data class Caps(val cpuKhz: Map<Int, Int>, val gpuLevel: Int?, val gpuHeldAt: Int? = null)

/**
 * An underclock: the share of each cluster's top without boost, and of the GPU's top. With every core busy the chip sits at its 95 °C
 * limit from 70 % up, whatever the cap, so the smallest step that cools starts at 60 %: 87 °C for a tenth less work.
 */
data class Underclock(val cpu: Double, val gpu: Double) {
    companion object {
        fun of(mode: PowerMode): Underclock? = when (mode) {
            PowerMode.UNDERCLOCK_SMALL -> Underclock(0.60, 1.0)
            PowerMode.UNDERCLOCK_MEDIUM -> Underclock(0.50, 0.80)
            PowerMode.UNDERCLOCK_LARGE -> Underclock(0.40, 0.60)
            else -> null
        }
    }
}

/** Each mode's caps and governor. */
object ModeCaps {
    const val BALANCED_CPU = 0.80
    const val SAVER_CPU = 0.55
    const val SAVER_GPU = 0.45

    /** Where Max holds the GPU: as AYN's High Performance does. At the top clock a heavy game reaches 93 °C within minutes. */
    const val MAX_GPU_KHZ = 615_000

    fun of(mode: PowerMode, policies: List<CpuPolicy>, gpu: GpuTable?, custom: Limits = Limits(), gpuAtTop: Boolean = false): Caps = when (mode) {
        // Held, because the kernel's governor leaves a bursty game, such as one in an emulator, at a third of the clock. Its own heat limit
        // still goes above this.
        PowerMode.MAX -> gpu?.let { if (gpuAtTop) 0 else it.level(MAX_GPU_KHZ) }.let { Caps(policies.associate { p -> p.id to p.top }, it, gpuHeldAt = it) }
        PowerMode.AUTO -> Caps(policies.associate { it.id to it.top }, gpu?.let { 0 })
        PowerMode.BALANCED -> Caps(policies.associate { it.id to it.nearest(it.nominalTop * BALANCED_CPU) }, gpu?.let { 0 })
        PowerMode.BATTERY_SAVER -> Caps(
            policies.associate { it.id to saverCap(it) },
            gpu?.let { it.level(it.khz(0) * SAVER_GPU) },
        )
        PowerMode.UNDERCLOCK_SMALL, PowerMode.UNDERCLOCK_MEDIUM, PowerMode.UNDERCLOCK_LARGE -> Underclock.of(mode)!!.let { u ->
            Caps(policies.associate { it.id to it.nearest(it.nominalTop * u.cpu) }, gpu?.let { it.level(it.khz(0) * u.gpu) })
        }
        PowerMode.CUSTOM -> Caps(
            policies.associate { p -> p.id to (custom.cpuKhz[p.id]?.let { p.nearest(it) } ?: p.top) },
            gpu?.let { g -> custom.gpuKhz?.let { g.level(it) } ?: 0 },
        )
    }

    /** 55 % of the nominal top; on the big core, one step lower again when that lands on its top two steps. */
    private fun saverCap(p: CpuPolicy): Int {
        val cap = p.nearest(p.nominalTop * SAVER_CPU)
        if (ThorLayout.BIG_CPU !in p.cpus) return cap
        val i = p.freqsKhz.indexOf(cap)
        return if (i >= p.freqsKhz.size - 2) p.freqsKhz[(i - 1).coerceAtLeast(0)] else cap
    }

    /** The Thor's own scaler: walt when the policy offers it, else schedutil. */
    fun scaler(available: List<String>): String = if ("walt" in available) "walt" else "schedutil"

    fun governor(mode: PowerMode, available: List<String>, custom: CustomGovernor = CustomGovernor.BALANCED): String =
        when {
            mode == PowerMode.MAX -> "performance"
            mode == PowerMode.CUSTOM && custom == CustomGovernor.PERFORMANCE -> "performance"
            mode == PowerMode.CUSTOM && custom == CustomGovernor.POWER_SAVE && "powersave" in available -> "powersave"
            else -> scaler(available)
        }
}

/** What power changed and must put back on hand-back (the parts of the ledger the device plan needs). */
data class HandBackState(
    val governors: Map<Int, String> = emptyMap(),
    val framePackages: Set<String> = emptySet(),
    val fanDriven: Boolean = false,
    /** AYN's `fan_mode` before power drove the fan; null when unknown. */
    val fanBefore: Int? = null,
    /** AYN's `performance_mode` before power set it to Standard; null when power hasn't touched it. */
    val perfModeBefore: Int? = null,
    /** The player's own controller layout while an app has another; null when the layout is the player's. */
    val layoutBefore: ControllerStyle? = null,
    /** Another app holds the GPU levels, so a hand-back leaves them alone. */
    val gpuLeft: Boolean = false,
) {
    /** The same without the fan, which then stays as it is. */
    fun withoutFan() = copy(fanDriven = false, fanBefore = null)
}

/** `Settings.System` `peak_refresh_rate` and `min_refresh_rate` as read; null means the key was absent. */
data class RefreshRates(val peak: String?, val min: String?)

/** Write and check plans for CPU, GPU and cores. */
object PowerPlans {
    const val CAP_LOCKED = "444"
    const val WRITABLE = "666"
    const val STOCK_MODE = "644"

    fun governor(policy: CpuPolicy, governor: String) = Step.Write("${policy.dir}/scaling_governor", governor)

    /**
     * Caps [policy] at [khz]. A min above the bottom goes to the bottom first: the kernel won't take a max below the
     * min, and AYN's High Performance pins the min to the top, which would hold the cluster at full clock under any
     * cap.
     */
    fun cpuCap(policy: CpuPolicy, khz: Int, currentMinKhz: Int?): List<Step> = buildList {
        if (currentMinKhz != null && currentMinKhz > policy.bottom) {
            add(Step.Write("${policy.dir}/scaling_min_freq", policy.bottom.toString(), WRITABLE, CAP_LOCKED))
        }
        add(Step.Write("${policy.dir}/scaling_max_freq", khz.toString(), WRITABLE, CAP_LOCKED))
    }

    /**
     * min_pwrlevel to the slowest level first, since the kernel refuses a cap below it, then max_pwrlevel to the cap,
     * then min_pwrlevel up to [heldAt] unless the cap itself is slower. All left read-only.
     */
    fun gpuCap(gpu: GpuTable, level: Int, heldAt: Int = gpu.floor): List<Step> = buildList {
        val cap = level.coerceIn(0, gpu.slowest)
        val min = maxOf(cap, heldAt)
        add(Step.Write("${gpu.dir}/min_pwrlevel", gpu.slowest.toString(), WRITABLE, CAP_LOCKED))
        add(Step.Write("${gpu.dir}/max_pwrlevel", cap.toString(), WRITABLE, CAP_LOCKED))
        if (min != gpu.slowest) add(Step.Write("${gpu.dir}/min_pwrlevel", min.toString(), WRITABLE, CAP_LOCKED))
    }

    /** Only cpu7 is ever taken offline; cpu0 is never touched. */
    fun coreOnline(cpu: Int, online: Boolean): Step {
        require(cpu != 0) { "cpu0 is never touched" }
        require(online || cpu == ThorLayout.BIG_CPU) { "only cpu${ThorLayout.BIG_CPU} is taken offline" }
        return Step.Write(ThorLayout.online(cpu), if (online) "1" else "0")
    }

    /** Governor, CPU caps per cluster, GPU, then cores to take offline. */
    fun apply(
        policies: List<CpuPolicy>,
        gpu: GpuTable?,
        caps: Caps,
        governors: Map<Int, String>,
        currentMinKhz: Map<Int, Int> = emptyMap(),
        offline: Set<Int> = emptySet(),
    ): List<Step> = buildList {
        policies.forEach { p -> governors[p.id]?.let { add(governor(p, it)) } }
        policies.forEach { p -> caps.cpuKhz[p.id]?.let { addAll(cpuCap(p, it, currentMinKhz[p.id])) } }
        if (gpu != null && caps.gpuLevel != null) addAll(gpuCap(gpu, caps.gpuLevel, caps.gpuHeldAt ?: gpu.floor))
        offline.sorted().forEach { add(coreOnline(it, false)) }
    }

    /** Governors per policy for [mode]. */
    fun governors(mode: PowerMode, policies: List<CpuPolicy>, custom: CustomGovernor = CustomGovernor.BALANCED) =
        policies.associate { it.id to ModeCaps.governor(mode, it.governors, custom) }

    /** What [apply] should leave behind, to read back after applying and on every tick. */
    fun readBack(policies: List<CpuPolicy>, gpu: GpuTable?, caps: Caps, governors: Map<Int, String>): List<Step.ExpectFile> =
        buildList {
            policies.forEach { p ->
                governors[p.id]?.let { add(Step.ExpectFile("${p.dir}/scaling_governor", it)) }
                caps.cpuKhz[p.id]?.let { add(Step.ExpectFile("${p.dir}/scaling_max_freq", it.toString())) }
            }
            if (gpu != null && caps.gpuLevel != null) {
                add(Step.ExpectFile("${gpu.dir}/max_pwrlevel", caps.gpuLevel.toString()))
                caps.gpuHeldAt?.let { add(Step.ExpectFile("${gpu.dir}/min_pwrlevel", it.toString())) }
            }
        }

    /** The GPU's whole range, writable as the firmware leaves it. */
    fun gpuOpen(gpu: GpuTable): List<Step> = listOf(
        Step.Write("${gpu.dir}/max_pwrlevel", "0", WRITABLE, STOCK_MODE),
        Step.Write("${gpu.dir}/min_pwrlevel", gpu.slowest.toString(), WRITABLE, STOCK_MODE),
    )

    /** Puts the Thor back the way it runs with nothing managing it. */
    fun handBack(policies: List<CpuPolicy>, gpu: GpuTable?, possibleCpus: List<Int>, state: HandBackState): List<Step> = buildList {
        policies.forEach { p ->
            add(Step.Write("${p.dir}/scaling_max_freq", p.top.toString(), WRITABLE, STOCK_MODE))
            add(Step.Write("${p.dir}/scaling_min_freq", p.bottom.toString(), WRITABLE, STOCK_MODE))
            add(governor(p, state.governors[p.id] ?: ModeCaps.scaler(p.governors)))
        }
        if (gpu != null && !state.gpuLeft) addAll(gpuOpen(gpu))
        possibleCpus.filter { it != 0 }.forEach { add(coreOnline(it, true)) }
        state.framePackages.sorted().forEach { addAll(FrameCap.clear(it)) }
        if (state.fanDriven) addAll(FanPlans.handBack(state.fanBefore))
        state.perfModeBefore?.let { add(perfMode(it)) }
        state.layoutBefore?.let { addAll(layout(it)) }
    }

    /**
     * AYN's own `performance_mode`. Anything above Standard makes the vendor service pin every cluster's min at its
     * top again within seconds, so power holds Standard while it manages the clocks and puts the old value back.
     */
    const val PERF_MODE = "performance_mode"
    const val PERF_STANDARD = 0

    fun perfMode(value: Int): Step = settingsPut(PERF_MODE, value.toString())

    /** AYN's controller layout, in the order the panel's own tile writes it. */
    fun layout(style: ControllerStyle): List<Step> = listOf(
        settingsPut(ThorSystemControls.KEY_TEMP_ABXY_LAYOUT_MODE, style.modeValue.toString()),
        settingsPut(ThorSystemControls.KEY_FLIP_BUTTON_LAYOUT, style.flipButtonLayout.toString()),
        settingsPut(ThorSystemControls.KEY_NO_CREATE_GAMEPAD_BUTTON_LAYOUT, style.noCreateGamepadLayout.toString()),
    )

    /**
     * The part of [state] that running [plan] (its [handBack]) put back, from each step's [ok]: a governor when its
     * write worked, a package when every clear step worked, the fan when the whole mode change did, AYN's performance
     * mode when its write did, and the controller layout when all of it did.
     */
    fun restored(state: HandBackState, policies: List<CpuPolicy>, plan: List<Step>, ok: List<Boolean>): HandBackState {
        fun worked(steps: List<Step>) = steps.all { s -> plan.indexOf(s).let { i -> i >= 0 && ok.getOrElse(i) { false } } }
        return HandBackState(
            governors = state.governors.filter { (id, g) -> policies.firstOrNull { it.id == id }?.let { worked(listOf(governor(it, g))) } == true },
            framePackages = state.framePackages.filter { worked(FrameCap.clear(it)) }.toSet(),
            fanDriven = state.fanDriven && worked(FanPlans.handBack(state.fanBefore)),
            perfModeBefore = state.perfModeBefore?.takeIf { worked(listOf(perfMode(it))) },
            layoutBefore = state.layoutBefore?.takeIf { worked(layout(it)) },
        )
    }

    const val REFRESH_PEAK = "peak_refresh_rate"
    const val REFRESH_MIN = "min_refresh_rate"

    /** Puts a `Settings.System` key back; null means it was absent and is deleted. */
    internal fun restore(key: String, value: String?): Step =
        if (value == null) Step.Shell("settings delete system $key") else settingsPut(key, settingValue(value))

    /** Values with characters the shell would read go in single quotes. */
    internal fun settingValue(value: String): String =
        if (value.isNotEmpty() && value.all { it.isLetterOrDigit() || it in "._-," }) value
        else "'" + value.replace("'", "'\\''") + "'"
}

/** The Android 13 per-app frame cap. */
object FrameCap {
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    fun set(pkg: String, fps: Int): List<Step> {
        check(pkg)
        require(fps > 0) { "fps must be positive" }
        return listOf(
            Step.Shell("device_config put game_overlay $pkg 'mode=2,fps=$fps'"),
            Step.Shell("cmd game mode performance $pkg"),
            Step.Shell("cmd game set --mode 2 --fps $fps $pkg"),
        )
    }

    fun clear(pkg: String): List<Step> {
        check(pkg)
        return listOf(
            Step.Shell("cmd game reset $pkg"),
            Step.Shell("cmd game mode standard $pkg"),
            Step.Shell("device_config delete game_overlay $pkg"),
        )
    }

    private fun check(pkg: String) = require(PACKAGE.matches(pkg)) { "not a package name: $pkg" }
}
