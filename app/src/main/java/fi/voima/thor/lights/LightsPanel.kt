package fi.voima.thor.lights

import kotlinx.coroutines.flow.combine
import fi.voima.thor.core.Words
import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.Context
import android.os.SystemClock
import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelDelegate
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.StickColours
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The bottom-screen panel's Lights tile, dialog and stick-light slider ([LightsPanelContract]) over
 * [LightsCore]. Everything follows the core's state; nothing here ticks.
 */
class LightsPanel(
    private val core: LightsCore,
    scope: CoroutineScope,
    private val onOpenApp: (() -> Unit)? = null,
    private val now: () -> Long = SystemClock::uptimeMillis,
) : LightsPanelDelegate {
    override val state = combine(core.state, Words.language) { st, _ -> panelOf(st) }.stateIn(scope, SharingStarted.Eagerly, panelOf(core.state.value))

    override val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** When the panel last asked for a change; a problem soon after is its answer, and is toasted. */
    @Volatile private var actedAt = Long.MIN_VALUE / 2

    init {
        scope.launch {
            core.state.map { it.problem }.distinctUntilChanged().drop(1).collect { p ->
                if (p != null && now() - actedAt < ANSWER_MS) messages.tryEmit(p)
            }
        }
    }

    override fun setSticks(sticks: Sticks) = acted { core.setSticks(sticks, forThisGame = true) }
    override fun setSticks(on: Boolean) = acted { core.setSticks(on, forThisGame = true) }
    override fun setBrightness(percent: Int) = acted { core.setBrightness(percent, forThisGame = true) }

    /** Picking a preset turns Manage lights on; the Custom chip is the look already playing. */
    override fun pick(chipId: String) = acted { if (chipId != CUSTOM_ID) core.pick(chipId) }
    override fun setSameColour(same: Boolean) = acted { core.setColours(same) }
    override fun pickColour(right: Boolean, colour: Rgb) = acted { core.pickColour(right, colour) }

    override fun openApp(): Boolean {
        val cb = onOpenApp ?: return false
        cb()
        return true
    }
    override fun refresh() = core.refresh()

    private inline fun acted(change: () -> Unit) {
        actedAt = now()
        change()
    }

    companion object {
        const val CUSTOM_ID = "custom"
        private const val ANSWER_MS = 3_000L

        /** Makes the panel use lights, where the lights are supported. Call before the panel service starts. */
        fun install(context: Context) {
            if (LightsPanelContract.delegate != null) return
            val app = context.applicationContext
            val core = VoimaLights.of(app)
            if (!core.state.value.supported) return
            LightsPanelContract.install(LightsPanel(core, CoroutineScope(SupervisorJob() + Dispatchers.Default)))
        }

        /** What the tile and the dialog show for [st]. */
        fun panelOf(st: LightsState): LightsPanelState {
            val selected = st.selected
            val (preview, title) = when (val e = st.inEffect) {
                InEffect.SticksOff -> dot(st.look) to str(R.string.lights_off)
                InEffect.ThorsOwn -> (StickPair.parse(st.hardware.colour)?.let(::dot) ?: dot(Look())) to str(R.string.thors_own_colours)
                is InEffect.Playing ->
                    if (e.beat) dot(Look(effect = Effect.BATTERY)) to str(R.string.charging)
                    else dot(e.look) to (selected?.name ?: str(R.string.custom))
            }
            return LightsPanelState(
                sticks = st.sticks,
                brightness = st.brightness,
                preview = preview,
                title = title,
                chips = chips(st.presets, selected, custom = st.manage && selected == null, st.look),
                // With Manage lights off the Thor's own colours show, so no preset is marked.
                selectedId = if (!st.manage) null else selected?.id ?: CUSTOM_ID,
                colours = StickColours(st.look.same, st.look.left, st.look.right),
            )
        }

        /** Custom first when it is the look, then the presets in order, at most [LightsPanelContract.MAX_CHIPS]; the selected preset always shows. */
        private fun chips(presets: List<Preset>, selected: Preset?, custom: Boolean, look: Look): List<LightChip> {
            val room = LightsPanelContract.MAX_CHIPS - if (custom) 1 else 0
            val shown = presets.take(room).let { first ->
                if (selected == null || selected in first) first else first.dropLast(1) + selected
            }
            return buildList {
                if (custom) add(LightChip(CUSTOM_ID, str(R.string.custom), dot(look)))
                shown.forEach { add(LightChip(it.id, it.name, dot(it.look))) }
            }
        }

        /** The page's split dot (SplitDot) as the panel draws it: the colours, or the effect's own scale, or a wheel. */
        fun dot(look: Look): LightDot = when (look.effect) {
            Effect.STATIC, Effect.BREATHE -> dot(look.colours)
            Effect.CYCLE -> LightDot(0, 0, rainbow = true)
            Effect.BATTERY -> dot(StickPair(Scales.RED, Scales.GREEN))
            Effect.TEMPERATURE -> dot(StickPair(Scales.BLUE, Scales.DARK_RED))
            Effect.SCREEN -> dot(Effects.frame(look, Inputs(100, false, Heat.steady(0.0)), 0))
        }

        private fun dot(pair: StickPair) = LightDot(pair.left.int, pair.right.int)

        private val Rgb.int: Int get() = (r shl 16) or (g shl 8) or b
    }
}
