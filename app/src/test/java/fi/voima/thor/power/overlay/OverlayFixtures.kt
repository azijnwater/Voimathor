package fi.voima.thor.power.overlay

import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.facade.Grants
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings

const val GAME = "com.example.game"

fun powerState(
    s: PowerSettings = PowerSettings(),
    game: String? = GAME,
    overlayGrant: Boolean = true,
    helper: HelperStatus = HelperStatus.Up(1),
    auto: AutoStatus? = null,
) = PowerState(
    blocked = null,
    settings = s,
    helper = helper,
    desired = null,
    modeInEffect = GameMode.Of(s.mode),
    source = null,
    game = game,
    screenHz = 120,
    offers = FrameTarget.offered(120),
    frameTarget = FrameTarget.resolve(s.frameShare, 120),
    auto = auto,
    tables = null,
    fanPercent = null,
    grants = Grants(usageAccess = true, overlay = overlayGrant),
    problem = null,
)

fun autoStatus(fps: Int = 60, gpuMhz: Int? = 492, cooling: Boolean = false, notRendering: Boolean = false) = AutoStatus(
    GAME, GAME, FrameTarget.resolve(FrameShare.HALF, 120).copy(fps = fps), 4, gpuMhz,
    parked = false, cooling = cooling, notRendering = notRendering,
)
