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
    /** The process ids of each running app. */
    private val runs = mutableMapOf(GAME to "100", OTHER_GAME to "200")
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
            runOf = { runs[it] },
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

        core.setGame(GAME)
        loop.runUntil(now)
        assertEquals(Effect.STATIC, helper.looks.last().first.effect)
        assertFalse(helper.looks.last().third)

        core.setGame(null)
        loop.runUntil(now)
        assertEquals(Effect.BREATHE, helper.looks.last().first.effect)
    }

    private fun paused(effect: Effect) {
        core.setInGame(InGameLights.PAUSE)
        core.setEffect(effect)
        loop.runUntil(now)
    }

    /** The helper drew Temperature's colour for [tempC] on the sticks. */
    private fun drawn(tempC: Double) {
        sys.keys[LightSettings.KEY_COLOR] = StickPair.both(Scales.temperature(tempC)).keyValue
    }

    private fun assertHolds(colour: Rgb) = assertEquals(Look.staticOf(StickPair.both(colour)), helper.looks.last().first)

    @Test
    fun pausedLowBatteryHoldsItsFullRed() {
        paused(Effect.BATTERY)
        core.setBattery(10, plugged = false)
        core.setGame(GAME)
        loop.runUntil(now)
        assertHolds(Scales.battery(10))
    }

    @Test
    fun pausedTemperatureHoldsTheColourFromWhenTheGameStarted() {
        paused(Effect.TEMPERATURE)
        drawn(65.0)
        core.setGame(GAME)
        loop.runUntil(now)
        assertHolds(Scales.temperature(65.0))

        // It is a still picture: nothing during the game changes it, and a flash gives it back.
        val looks = helper.looks.size
        core.setBattery(50, plugged = false)
        core.refresh()
        loop.runUntil(now)
        assertEquals(looks, helper.looks.size)
        core.onReplaySaved()
        loop.runUntil(now)
        sys.keys[LightSettings.KEY_COLOR] = LightsCore.REPLAY_FLASH_LOOK.colours.keyValue
        loop.runUntil(now + LightsCore.REPLAY_FLASH_MS)
        assertHolds(Scales.temperature(65.0))

        core.setGame(null)
        loop.runUntil(now)
        assertEquals(Effect.TEMPERATURE, helper.looks.last().first.effect)
        drawn(45.0)
        core.setGame(OTHER_GAME)
        loop.runUntil(now)
        assertHolds(Scales.temperature(45.0))
    }

    @Test
    fun pausedTemperatureNeverHoldsTheThorsOwnColour() {
        paused(Effect.TEMPERATURE)
        // The helper hasn't drawn yet.
        assertEquals(FakeLightsSystem.OWNER, sys.keys[LightSettings.KEY_COLOR])
        core.setGame(GAME)
        loop.runUntil(now)
        assertHolds(Scales.BLUE)
    }

    @Test
    fun inGameDimLowersBrightnessAndRestoresOnExit() {
        core.setInGame(InGameLights.DIM)
        loop.runUntil(now)
        assertEquals("1.0", sys.keys[LightSettings.KEY_BRIGHTNESS])

        core.setGame(GAME)
        loop.runUntil(now)
        assertEquals(Hardware.brightnessValue(LightsCore.IN_GAME_DIM_PERCENT), sys.keys[LightSettings.KEY_BRIGHTNESS])

        core.setGame(null)
        loop.runUntil(now)
        assertEquals("1.0", sys.keys[LightSettings.KEY_BRIGHTNESS])
    }

    @Test
    fun inGameOffTurnsSticksOffAndRestoresOnExit() {
        core.setInGame(InGameLights.OFF)
        loop.runUntil(now)
        assertEquals(Hardware.STICKS_ON, sys.keys[LightSettings.KEY_ENABLED])

        core.setGame(GAME)
        loop.runUntil(now)
        assertEquals(Hardware.STICKS_OFF, sys.keys[LightSettings.KEY_ENABLED])

        core.setGame(null)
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

        core.setGame(GAME)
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

        core.setGame(GAME)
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
        core.setGame(GAME)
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

    // ---- What the player sets during a game under Dim or Turn off. ----

    private val brightness get() = sys.keys[LightSettings.KEY_BRIGHTNESS]
    private val sticksOn get() = sys.keys[LightSettings.KEY_ENABLED] == Hardware.STICKS_ON

    private fun then(change: () -> Unit) {
        change()
        loop.runUntil(now)
    }

    private fun inGame(rule: InGameLights, normal: String = "0.8") {
        sys.keys[LightSettings.KEY_BRIGHTNESS] = normal
        then { core.setInGame(rule) }
        then { core.setGame(GAME) }
    }

    @Test
    fun brightnessSetInAGameHoldsUntilItLeavesAndTheNormalOneComesBack() {
        inGame(InGameLights.DIM)
        then { core.setBrightness(50, forThisGame = true) }
        then { core.setBrightness(60, forThisGame = true) }
        then { core.refresh() }
        assertEquals("0.6", brightness)

        then { core.setGame(null) }
        assertEquals("0.8", brightness)
    }

    @Test
    fun sticksTurnedOnInAGameStayOnAndOffAgainStaysOff() {
        inGame(InGameLights.OFF)
        assertFalse(sticksOn)
        then { core.setSticks(true, forThisGame = true) }
        then { core.refresh() }
        assertTrue(sticksOn)
        then { core.setSticks(false, forThisGame = true) }
        assertFalse(sticksOn)

        then { core.setGame(null) }
        assertTrue("their normal setting is on", sticksOn)
    }

    @Test
    fun sticksThatAreNormallyOffAreOffAgainAfterTheGame() {
        sys.keys[LightSettings.KEY_ENABLED] = Hardware.STICKS_OFF
        inGame(InGameLights.OFF)
        then { core.setSticks(true, forThisGame = true) }
        assertTrue(sticksOn)
        then { core.setGame(null) }
        assertFalse(sticksOn)
    }

    @Test
    fun oneChangeLeavesTheRuleOnTheOther() {
        inGame(InGameLights.DIM)
        then { core.setSticks(false, forThisGame = true) }
        assertEquals("still dimmed", "0.2", brightness)
        then { core.setGame(null) }
        assertTrue(sticksOn)
        assertEquals("0.8", brightness)
    }

    /** Home and a dark screen both take the game away for a while. */
    @Test
    fun theChangeWaitsForTheSameRunOfTheGame() {
        inGame(InGameLights.DIM)
        then { core.setBrightness(60, forThisGame = true) }
        then { core.setGame(null) }
        then { core.setScreen(false) }
        assertEquals("0.8", brightness)
        then { core.setScreen(true) }
        then { core.setGame(GAME) }
        assertEquals("0.6", brightness)

        then { core.setGame(null) }
        runs[GAME] = "101"
        then { core.setGame(GAME) }
        assertEquals("closed and opened again: the rule", "0.2", brightness)
        then { core.setGame(null) }
        assertEquals("0.8", brightness)
    }

    @Test
    fun anotherGameGetsTheRuleAndEndsTheChange() {
        inGame(InGameLights.DIM)
        then { core.setBrightness(60, forThisGame = true) }
        then { core.setGame(OTHER_GAME) }
        assertEquals("0.2", brightness)
        then { core.setGame(GAME) }
        assertEquals("0.2", brightness)
        then { core.setGame(null) }
        assertEquals("0.8", brightness)
    }

    @Test
    fun aNewHelperLeavesTheChangeAlone() {
        inGame(InGameLights.OFF)
        then { core.setSticks(true, forThisGame = true) }
        then { core.setBrightness(60, forThisGame = true) }
        helper.connected = false
        then { core.helperChanged(HelperStatus.Starting) }
        helper.connected = true
        then { core.helperChanged(HelperStatus.Up(2)) }
        assertTrue(sticksOn)
        assertEquals("0.6", brightness)
        then { core.setGame(null) }
        assertEquals("0.8", brightness)
    }

    /** The Lights page sets the normal value, also while a game is in front on the other screen. */
    @Test
    fun aChangeOnTheSettingsPageIsTheNewNormalValue() {
        inGame(InGameLights.DIM)
        then { core.setBrightness(50) }
        then { core.refresh() }
        assertEquals("not snapped back under the player's finger", "0.5", brightness)
        then { core.setGame(null) }
        assertEquals("0.5", brightness)
        then { core.setGame(GAME) }
        assertEquals("the rule again", "0.2", brightness)
        then { core.setGame(null) }
        assertEquals("0.5", brightness)
    }

    @Test
    fun anotherRuleStartsFromTheNormalValues() {
        inGame(InGameLights.DIM)
        then { core.setBrightness(60, forThisGame = true) }
        then { core.setInGame(InGameLights.OFF) }
        assertEquals("0.8", brightness)
        assertFalse(sticksOn)
    }

    @Test
    fun keepAsIsMakesAChangeInAGameNormal() {
        inGame(InGameLights.KEEP)
        then { core.setBrightness(60, forThisGame = true) }
        then { core.setGame(null) }
        assertEquals("0.6", brightness)
    }

    @Test
    fun aChangeOnAynsOwnControlsStillStays() {
        inGame(InGameLights.DIM)
        then { core.setBrightness(60, forThisGame = true) }
        sys.keys[LightSettings.KEY_BRIGHTNESS] = "0.4"
        then { core.keyChanged(LightSettings.KEY_BRIGHTNESS) }
        assertEquals("0.4", brightness)
        then { core.setGame(null) }
        assertEquals("0.4", brightness)
    }

    @Test
    fun aBrighterValueFromAynsControlsStaysWhenThereWasNothingToDim() {
        inGame(InGameLights.DIM, normal = "0.1")
        assertEquals("0.1", brightness)
        sys.keys[LightSettings.KEY_BRIGHTNESS] = "0.8"
        then { core.keyChanged(LightSettings.KEY_BRIGHTNESS) }
        assertEquals("0.8", brightness)
        then { core.setGame(null) }
        assertEquals("0.8", brightness)

        // It is the normal value now, so the next game dims it and gives it back.
        then { core.setGame(GAME) }
        assertEquals("0.2", brightness)
        then { core.setGame(null) }
        assertEquals("0.8", brightness)
    }

    /** As when the sticks come on only after the game was seen, just after the Thor woke. */
    @Test
    fun theRuleStillCatchesSticksThatComeOnLater() {
        sys.keys[LightSettings.KEY_ENABLED] = Hardware.STICKS_OFF
        inGame(InGameLights.OFF)
        sys.keys[LightSettings.KEY_ENABLED] = Hardware.STICKS_ON
        then { core.keyChanged(LightSettings.KEY_ENABLED) }
        assertFalse(sticksOn)
        then { core.setGame(null) }
        assertTrue(sticksOn)
    }

    /** Without the helper the slider writes four times a second, so its last step can still wait when the game leaves. */
    @Test
    fun aStepThatStillWaitsDoesNotLandAfterTheGame() {
        inGame(InGameLights.DIM)
        helper.connected = false
        then { core.setBrightness(50, forThisGame = true) }
        then { core.setBrightness(60, forThisGame = true) }
        then { core.setGame(null) }
        loop.runUntil(now + 1_000)
        assertEquals("0.8", brightness)
    }

    @Test
    fun theNormalValuesComeBackAfterVoimathorDiedInTheGame() {
        inGame(InGameLights.OFF)
        then { core.setBrightness(60, forThisGame = true) }
        then { core.setSticks(true, forThisGame = true) }
        then { core.setSticks(false, forThisGame = true) }
        val left = LightsStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("lights_ingame_test", Context.MODE_PRIVATE))
        val next = LightsCore(left, device, helper, { k, v -> sys.write("root", k, v); true }, loop, { now }, supported = true, setupDone = { true })
        then { next.start() }
        assertEquals("0.8", brightness)
        assertTrue(sticksOn)
        assertEquals(null, left.ledger.brightnessBeforeDim)
        assertEquals(null, left.ledger.sticksOwed)
    }

    private val sticks get() = sys.keys[LightSettings.KEY_ENABLED]

    @Test
    fun theOneStickThatWasOnIsTheOneThatComesBackAfterTheGame() {
        sys.keys[LightSettings.KEY_ENABLED] = "1,0"
        inGame(InGameLights.OFF)
        assertEquals("0,0", sticks)
        then { core.setGame(null) }
        assertEquals("1,0", sticks)
    }

    @Test
    fun theOneStickThatWasOnComesBackAfterVoimathorDiedInTheGame() {
        sys.keys[LightSettings.KEY_ENABLED] = "0,1"
        inGame(InGameLights.OFF)
        val left = LightsStore(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("lights_ingame_test", Context.MODE_PRIVATE))
        val next = LightsCore(left, device, helper, { k, v -> sys.write("root", k, v); true }, loop, { now }, supported = true, setupDone = { true })
        then { next.start() }
        assertEquals("0,1", sticks)
    }

    /** As a shortcut does, which knows only on and off. */
    @Test
    fun offAndOnAgainLightsTheSameStick() {
        sys.keys[LightSettings.KEY_ENABLED] = "1,0"
        then { core.keyChanged(LightSettings.KEY_ENABLED) }
        then { core.setSticks(false) }
        assertEquals("0,0", sticks)
        then { core.setSticks(true) }
        assertEquals("1,0", sticks)
    }

    @Test
    fun aStickTurnedOnWithAynsControlsInAGameStaysOnAfterIt() {
        inGame(InGameLights.OFF)
        sys.keys[LightSettings.KEY_ENABLED] = "0,1"
        then { core.keyChanged(LightSettings.KEY_ENABLED) }
        assertEquals("0,1", sticks)
        then { core.setGame(null) }
        assertEquals("0,1", sticks)
    }

    private companion object {
        const val GAME = "com.studio.game"
        const val OTHER_GAME = "com.studio.other"
    }
}
