package fi.voima.thor.lights

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LightsInGameAndFlashTest {
    private var now = 1_000L
    private lateinit var sys: FakeLightsSystem
    private lateinit var device: FakeLightsDevice
    private lateinit var helper: FakeLightsHelper
    private lateinit var loop: FakeLightsLoop
    private lateinit var store: LightsStore
    private lateinit var core: LightsCore

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("lights_ingame_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = LightsStore(prefs)
        sys = FakeLightsSystem()
        device = FakeLightsDevice(sys)
        helper = FakeLightsHelper(sys)
        loop = FakeLightsLoop({ now }, { now = it })
        core = LightsCore(
            store = store,
            device = device,
            helper = helper,
            root = { k, v -> sys.write("root", k, v); true },
            loop = loop,
            now = { now },
            supported = true,
            setupDone = { true },
        )
        helper.connected = true
        core.start()
        core.setManage(true)
        core.helperChanged(HelperStatus.Up(1))
        loop.runUntil(now)
    }

    @Test
    fun inGamePauseFreezesAnimatedLookAndResumesOnExit() {
        core.setEffect(Effect.BREATHE)
        core.setInGame(InGameLights.PAUSE)
        loop.runUntil(now)
        assertEquals(Effect.BREATHE, helper.looks.last().first.effect)

        core.setInGame(true)
        loop.runUntil(now)
        assertEquals(Effect.STATIC, helper.looks.last().first.effect)
        assertFalse(helper.looks.last().third)

        core.setInGame(false)
        loop.runUntil(now)
        assertEquals(Effect.BREATHE, helper.looks.last().first.effect)
    }

    @Test
    fun inGameDimLowersBrightnessAndRestoresOnExit() {
        core.setInGame(InGameLights.DIM)
        loop.runUntil(now)
        assertEquals("1.0", sys.keys[LightSettings.KEY_BRIGHTNESS])

        core.setInGame(true)
        loop.runUntil(now)
        assertEquals(Hardware.brightnessValue(LightsCore.IN_GAME_DIM_PERCENT), sys.keys[LightSettings.KEY_BRIGHTNESS])

        core.setInGame(false)
        loop.runUntil(now)
        assertEquals("1.0", sys.keys[LightSettings.KEY_BRIGHTNESS])
    }

    @Test
    fun inGameOffTurnsSticksOffAndRestoresOnExit() {
        core.setInGame(InGameLights.OFF)
        loop.runUntil(now)
        assertEquals(Hardware.STICKS_ON, sys.keys[LightSettings.KEY_ENABLED])

        core.setInGame(true)
        loop.runUntil(now)
        assertEquals(Hardware.STICKS_OFF, sys.keys[LightSettings.KEY_ENABLED])

        core.setInGame(false)
        loop.runUntil(now)
        assertEquals(Hardware.STICKS_ON, sys.keys[LightSettings.KEY_ENABLED])
    }

    @Test
    fun replaySaveFlashesGreenAndRestoresActiveLookAfter400Ms() {
        core.setEffect(Effect.CYCLE)
        loop.runUntil(now)
        assertEquals(Effect.CYCLE, helper.looks.last().first.effect)

        core.onReplaySaved()
        loop.runUntil(now)
        assertEquals(LightsCore.REPLAY_FLASH_LOOK, helper.looks.last().first)

        loop.runUntil(now + LightsCore.REPLAY_FLASH_MS)
        assertEquals(Effect.CYCLE, helper.looks.last().first.effect)
    }

    @Test
    fun replaySaveDoesNothingWhenDisabled() {
        core.setFlashOnReplaySave(false)
        loop.runUntil(now)
        val countBefore = helper.looks.size

        core.onReplaySaved()
        loop.runUntil(now + LightsCore.REPLAY_FLASH_MS)
        assertEquals(countBefore, helper.looks.size)
    }

    @Test
    fun replaySaveSkipsFlashWhenHelperIsDownSoColorNeverSticksGreen() {
        val originalColor = sys.keys[LightSettings.KEY_COLOR]
        core.helperChanged(fi.voima.thor.core.helper.HelperStatus.NotRunning("down"))
        loop.runUntil(now)

        core.onReplaySaved()
        loop.runUntil(now + LightsCore.REPLAY_FLASH_MS)
        assertEquals(originalColor, sys.keys[LightSettings.KEY_COLOR])
    }

    @Test
    fun settingsPersistInStore() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("lights_ingame_test", Context.MODE_PRIVATE)
        core.setInGame(InGameLights.DIM)
        core.setFlashOnReplaySave(false)
        val reloaded = LightsStore(prefs).value
        assertEquals(InGameLights.DIM, reloaded.inGame)
        assertFalse(reloaded.flashOnReplaySave)
        assertTrue(LightsSettings().flashOnReplaySave)
    }

    @Test
    fun inGameDimSurvivesProcessDeathAndRestoresOriginalBrightness() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("lights_ingame_test", Context.MODE_PRIVATE)
        sys.keys[LightSettings.KEY_BRIGHTNESS] = "0.8"
        core.setInGame(InGameLights.DIM)
        loop.runUntil(now)

        core.setInGame(true)
        loop.runUntil(now)
        assertEquals(Hardware.brightnessValue(LightsCore.IN_GAME_DIM_PERCENT), sys.keys[LightSettings.KEY_BRIGHTNESS])

        val restartedStore = LightsStore(prefs)
        assertEquals("0.8", restartedStore.ledger.brightnessBeforeDim)
        val restarted = LightsCore(restartedStore, device, helper, { k, v -> if (v == null) sys.keys.remove(k) else sys.keys[k] = v; true }, loop, { now }, supported = true, setupDone = { true })
        restarted.start()
        loop.runUntil(now)

        assertEquals("0.8", sys.keys[LightSettings.KEY_BRIGHTNESS])
        assertEquals(null, restartedStore.ledger.brightnessBeforeDim)
    }

    @Test
    fun inGameOffSurvivesProcessDeathAndRestoresSticksOn() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("lights_ingame_test", Context.MODE_PRIVATE)
        core.setInGame(InGameLights.OFF)
        loop.runUntil(now)

        core.setInGame(true)
        loop.runUntil(now)
        assertEquals(Hardware.STICKS_OFF, sys.keys[LightSettings.KEY_ENABLED])

        val restartedStore = LightsStore(prefs)
        assertTrue(restartedStore.ledger.sticksOffInGame)
        val restarted = LightsCore(restartedStore, device, helper, { k, v -> if (v == null) sys.keys.remove(k) else sys.keys[k] = v; true }, loop, { now }, supported = true, setupDone = { true })
        restarted.start()
        loop.runUntil(now)

        assertEquals(Hardware.STICKS_ON, sys.keys[LightSettings.KEY_ENABLED])
        assertFalse(restartedStore.ledger.sticksOffInGame)
    }

    @Test
    fun inGameDimAfterProcessDeathRespectsManualBrightnessChange() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("lights_ingame_test", Context.MODE_PRIVATE)
        sys.keys[LightSettings.KEY_BRIGHTNESS] = "0.8"
        core.setInGame(InGameLights.DIM)
        loop.runUntil(now)
        core.setInGame(true)
        loop.runUntil(now)

        // User manually changed brightness while the app process was dead.
        sys.keys[LightSettings.KEY_BRIGHTNESS] = "0.7"

        val restartedStore = LightsStore(prefs)
        val restarted = LightsCore(restartedStore, device, helper, { k, v -> if (v == null) sys.keys.remove(k) else sys.keys[k] = v; true }, loop, { now }, supported = true, setupDone = { true })
        restarted.start()
        loop.runUntil(now)

        assertEquals("0.7", sys.keys[LightSettings.KEY_BRIGHTNESS])
        assertEquals(null, restartedStore.ledger.brightnessBeforeDim)
    }

    @Test
    fun replaySaveSkipsFlashWhileScreenIsOffAndScreenOffCancelsInFlightFlash() {
        val originalLook = helper.looks.last().first

        // Screen off before save finishes: no flash look is sent and no 400 ms timer fires.
        core.setScreen(false)
        loop.runUntil(now)
        val readsBefore = device.reads
        val looksBefore = helper.looks.size
        core.onReplaySaved()
        loop.runUntil(now + LightsCore.REPLAY_FLASH_MS + 100)
        assertEquals(readsBefore, device.reads)
        assertEquals(looksBefore, helper.looks.size)

        // Screen turns on, flash starts, then screen turns off mid-flash: timer is cancelled and normal look restored.
        core.setScreen(true)
        loop.runUntil(now)
        core.onReplaySaved()
        loop.runUntil(now)
        assertEquals(LightsCore.REPLAY_FLASH_LOOK, helper.looks.last().first)

        core.setScreen(false)
        loop.runUntil(now)
        assertEquals(originalLook, helper.looks.last().first)
        val readsAfterScreenOff = device.reads
        loop.runUntil(now + LightsCore.REPLAY_FLASH_MS + 100)
        assertEquals("cancelled flash timer must not wake lights loop while screen is off", readsAfterScreenOff, device.reads)
    }
}
