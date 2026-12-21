package fi.voima.thor.lights

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.LightsPanelDelegate
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.ui.MainActivity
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
 * Section 10: the bottom-screen panel's Lights tile, dialog and stick-light slider ([LightsPanelContract]) over
 * [LightsCore]. Everything follows the core's state; nothing here ticks.
 */
class LightsPanel(
    private val core: LightsCore,
    scope: CoroutineScope,
    private val onOpenApp: (() -> Unit)? = null,
    private val now: () -> Long = SystemClock::uptimeMillis,
) : LightsPanelDelegate {
    override val state = core.state.map(::panelOf).stateIn(scope, SharingStarted.Eagerly, panelOf(core.state.value))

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

    override fun setSticks(on: Boolean) = acted { core.setSticks(on) }
    override fun setBrightness(percent: Int) = acted { core.setBrightness(percent) }

    /** Picking a preset turns Manage lights on (section 4); the Custom chip is the look already playing. */
    override fun pick(chipId: String) = acted { if (chipId != CUSTOM_ID) core.pick(chipId) }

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
        private const val TAG = "LightsPanel"

        /** Makes the panel use lights, where the lights are supported. Call before the panel service starts. */
        fun install(context: Context) {
            if (LightsPanelContract.delegate != null) return
            val app = context.applicationContext
            val core = VoimaLights.of(app)
            if (!core.state.value.supported) return
            LightsPanelContract.install(LightsPanel(core, CoroutineScope(SupervisorJob() + Dispatchers.Default)))
        }

        /** "More in Voimathor": the Lights page on the top screen, as the panel's Edit button opens the Bottom screen page. */
        private fun openLightsPage(app: Context) {
            val intent = (app.packageManager.getLaunchIntentForPackage(app.packageName) ?: Intent(app, MainActivity::class.java))
                .putExtra(MainActivity.EXTRA_OPEN_LIGHTS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val top = ActivityOptions.makeBasic().setLaunchDisplayId(TOP_DISPLAY).toBundle()
            runCatching { app.startActivity(intent, top) }.onFailure { e ->
                Log.w(TAG, "Opening the Lights page on the top screen failed; trying root", e)
                val component = intent.component?.flattenToShortString() ?: return
                CoroutineScope(Dispatchers.IO).launch {
                    RootClient.shared.exec("am start --display $TOP_DISPLAY -n $component --ez ${MainActivity.EXTRA_OPEN_LIGHTS} true")
                }
            }
        }

        private const val TOP_DISPLAY = 0

        /** What the tile and the dialog show for [st]. */
        fun panelOf(st: LightsState): LightsPanelState {
            val selected = st.selected
            val (preview, title) = when (val e = st.inEffect) {
                InEffect.SticksOff -> dot(st.look) to "Lights off"
                InEffect.ThorsOwn -> (StickPair.parse(st.hardware.colour)?.let(::dot) ?: dot(Look())) to "Thor's own colours"
                is InEffect.Playing ->
                    if (e.beat) dot(Look(effect = Effect.BATTERY)) to "Charging"
                    else dot(e.look) to (selected?.name ?: "Custom")
            }
            return LightsPanelState(
                sticksOn = st.sticksOn,
                brightness = st.brightness,
                preview = preview,
                title = title,
                chips = chips(st.presets, selected, custom = st.manage && selected == null, st.look),
                // With Manage lights off the Thor's own colours show, so no preset is marked.
                selectedId = if (!st.manage) null else selected?.id ?: CUSTOM_ID,
            )
        }

        /** Custom first when it is the look, then the presets in order, at most [LightsPanelContract.MAX_CHIPS]; the selected preset always shows. */
        private fun chips(presets: List<Preset>, selected: Preset?, custom: Boolean, look: Look): List<LightChip> {
            val room = LightsPanelContract.MAX_CHIPS - if (custom) 1 else 0
            val shown = presets.take(room).let { first ->
                if (selected == null || selected in first) first else first.dropLast(1) + selected
            }
            return buildList {
                if (custom) add(LightChip(CUSTOM_ID, "Custom", dot(look)))
                shown.forEach { add(LightChip(it.id, it.name, dot(it.look))) }
            }
        }

        /** The page's split dot (SplitDot) as the panel draws it: the colours, or the effect's own scale, or a wheel. */
        fun dot(look: Look): LightDot = when (look.effect) {
            Effect.STATIC, Effect.BREATHE -> dot(look.colours)
            Effect.CYCLE -> LightDot(0, 0, rainbow = true)
            Effect.BATTERY -> dot(StickPair(Scales.RED, Scales.GREEN))
            Effect.TEMPERATURE -> dot(StickPair(Scales.BLUE, Scales.DARK_RED))
        }

        private fun dot(pair: StickPair) = LightDot(pair.left.int, pair.right.int)

        private val Rgb.int: Int get() = (r shl 16) or (g shl 8) or b
    }
}
