package fi.voima.thor

import fi.voima.thor.core.str
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onRoot
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.settings.AppConfigBackup
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPreset
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.setup.SealStage
import fi.voima.thor.ui.setup.AccessStep
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.setup.Step
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.theme.PanelStyle
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The setup wizard walked the way a controller user walks it: D-pad, A, B and Y, plus dual-screen companion lifecycle. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class SetupWizardUiTest {
    private val composeRule = createComposeRule()
    @get:Rule val chain: RuleChain = RuleChain
        .outerRule(object : TestWatcher() {
            override fun finished(description: Description) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
        })
        .around(composeRule)
    private val rule get() = composeRule
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private var started = false
    private var finished = false
    private var startedWith: Boolean? = null
    private val stockApplied = mutableListOf<Boolean>()

    @Before fun setUp() {
        ctx.getSharedPreferences(VoimaSettings.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        VoimaSettings.resetForTest()
        ReplaySettings.resetForTest()
        DirectBootOnboarding.setDone(ctx, false)
        val runtime = PanelRuntime.get(ctx)
        runtime.setEditing(false)
        runtime.setSetupCompanion(SetupCompanionState(active = false))
        runtime.onRequestShowForApp = null
        runtime.setLayout(PanelLayout())
        runtime.themeId = PanelThemeId.DEFAULT
        runtime.panelStyle = PanelStyle.AYN
        runtime.screenshotTargetMode = ScreenshotTarget.ASK.value
        runtime.oledPixelShift = true
        runtime.oledIdleAutoDim = false
        runtime.keyboardForTextFields = false
        runtime.swapStayApps = emptySet()
        runtime.resetTileOrder()
        runtime.replaceStockPreferred = true
        VoimaPower.of(ctx).setFanMode(null)
        VoimaPower.of(ctx).setMode(PowerMode.AUTO)
        VoimaPower.of(ctx).setManage(true)
        AppLanguage.pick(ctx, AppLanguage.SYSTEM)
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = false) }
    }

    /** The wizard writes process-wide singletons that outlive the test; leave them as other tests expect. */
    @After fun tearDown() {
        ReplaySettings.get(ctx).update { fi.voima.thor.replay.ReplayPrefs() }
        ReplaySettings.resetForTest()
        DirectBootOnboarding.setDone(ctx, false)
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = false) }
        VoimaPower.of(ctx).setFanMode(null)
        VoimaPower.of(ctx).setMode(PowerMode.AUTO)
        VoimaPower.of(ctx).setManage(true)
        AppLanguage.pick(ctx, AppLanguage.SYSTEM)
        val runtime = PanelRuntime.get(ctx)
        runtime.setEditing(false)
        runtime.setSetupCompanion(SetupCompanionState(active = false))
        runtime.onRequestShowForApp = null
        runtime.setLayout(PanelLayout())
        runtime.themeId = PanelThemeId.DEFAULT
        runtime.panelStyle = PanelStyle.AYN
        runtime.screenshotTargetMode = ScreenshotTarget.ASK.value
        runtime.oledPixelShift = true
        runtime.oledIdleAutoDim = false
        runtime.keyboardForTextFields = false
        runtime.swapStayApps = emptySet()
        runtime.resetTileOrder()
        runtime.replaceStockPreferred = true
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun show(
        granted: Boolean = true,
        rooted: Boolean = granted,
        exit: (() -> Unit)? = null,
        dualScreenOverride: Boolean? = false,
        intro: Boolean = false,
        initialStep: Step = Step.LANGUAGE,
        setContent: (@androidx.compose.runtime.Composable () -> Unit) -> Unit = rule::setContent,
    ) {
        // Pages poll or animate continuously, so the clock is stepped by hand.
        rule.mainClock.autoAdvance = false
        setContent {
            VoimaTheme {
                SetupWizard(
                    VoimaCore.get(LocalContext.current),
                    readAccess = { Grant.entries.associateWith { if (it == Grant.PSERVER) rooted else granted } },
                    start = { startedWith = it; started = true },
                    exit = exit,
                    dualScreenOverride = dualScreenOverride,
                    intro = intro,
                    applyReplaceStock = { stockApplied += it },
                    initialStep = initialStep,
                ) { finished = true }
            }
        }
        settle()
    }

    private fun settle() {
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(400)
    }

    private fun key(k: Key) {
        rule.onNode(isFocused()).performKeyInput { pressKey(k) }
        settle()
    }

    private fun goTo(title: String) = repeat(order.indexOf(title)) { key(Key.ButtonStart) }

    /** Down from where a step starts until [text] has the focus. */
    private fun downTo(vararg text: String) {
        fun there() = text.any { t -> rule.onAllNodes(isFocused() and hasText(t)).fetchSemanticsNodes().isNotEmpty() }
        repeat(12) { if (!there()) key(Key.DirectionDown) }
        assertTrue("${text.toList()} within reach", there())
    }

    private fun downToTheFooter() = downTo("Continue", "Turn on replay", "Turn on sleep")

    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun assertStep(title: String) = assertTrue("expected the $title step", shows(title))

    private val order = listOf(
        "Language",
        "Welcome to Voimathor",
        "Permissions",
        "Your bottom panel",
        "Pick a look",
        "Your panel",
        "Use both screens",
        "Power and fan",
        "Replay & screenshots",
        "While your Thor sleeps",
        "You're all set!",
    )

    @Test fun aButtonEndsTheOpeningAndOnlyThat() {
        show(intro = true)
        key(Key.DirectionCenter)
        assertStep("Language")
        key(Key.ButtonStart)
        assertStep("Welcome to Voimathor")
    }

    @Test fun voimaComesDownToTheBottomScreenWhenTheOpeningEnds() {
        show(dualScreenOverride = true, intro = true)
        assertEquals(1f, SealStage.flight!!.height!!, 0.01f)
        rule.mainClock.advanceTimeBy(5000)
        rule.waitForIdle()
        assertEquals(0f, SealStage.flight!!.height!!, 0.01f)
        key(Key.ButtonStart)
        assertStep("Welcome to Voimathor")
    }

    /** One Voima for both screens: never on both, and back on the bottom one at the end, however fast the player goes. */
    @Test fun voimaIsNeverOnBothScreens() {
        show(dualScreenOverride = true)
        fun walk(ms: Int): Boolean {
            var crossed = false
            repeat(ms / 16) {
                rule.mainClock.advanceTimeByFrame()
                val flight = SealStage.flight!!
                assertFalse("on both screens", flight.crossing && flight.height != null)
                crossed = crossed || flight.crossing
            }
            return crossed
        }
        fun press(key: Key) = rule.onNode(isFocused()).performKeyInput { pressKey(key) }
        press(Key.ButtonStart)
        assertTrue(walk(3200))
        assertEquals(0f, SealStage.flight!!.height!!, 0.01f)
        press(Key.ButtonB)
        walk(480)
        press(Key.ButtonStart)
        walk(80)
        press(Key.ButtonB)
        walk(3200)
        assertEquals(0f, SealStage.flight!!.height!!, 0.01f)
    }

    @Test fun aStepAnswersWhileItIsStillArriving() {
        show()
        repeat(3) {
            rule.onNode(isFocused()).performKeyInput { pressKey(Key.ButtonStart) }
            rule.mainClock.advanceTimeBy(120)
            rule.waitForIdle()
        }
        settle()
        assertStep(order[3])
    }

    /** Android repeats the press of a button that is held, twenty times a second after the first half second. */
    @Test fun holdingBOrYMovesOneStep() {
        var exits = 0
        show(exit = { exits++ })
        fun hold(k: Key) {
            rule.onNode(isFocused()).performKeyInput { keyDown(k); advanceEventTime(1_200); keyUp(k) }
            settle()
        }
        goTo("Your bottom panel")
        hold(Key.ButtonY)
        assertStep("Pick a look")
        hold(Key.ButtonB)
        assertStep("Your bottom panel")
        assertEquals(0, exits)
    }

    @Test fun aFirstRunCannotBeLeft() {
        show()
        assertFalse(shows("Exit setup"))
    }

    @Test fun aRerunIsLeftWithExitSetupOrBOnItsFirstStep() {
        var exits = 0
        show(exit = { exits++ })
        key(Key.ButtonStart) // Language -> Welcome
        rule.onAllNodesWithText("Exit setup").onFirst().performClick()
        settle()
        assertEquals(1, exits)
        assertFalse(finished)
        assertFalse(started)
        // B goes back a step, then, on the first step, leaves.
        key(Key.ButtonB)
        assertStep("Language")
        key(Key.ButtonB)
        assertEquals(2, exits)
    }

    @Test fun startAloneWalksThroughAndTurnsTheOffersOn() {
        show()
        order.forEachIndexed { i, title ->
            assertStep(title)
            assertTrue("expected progress ${i + 1} of ${order.size}", shows("${i + 1} of ${order.size}"))
            key(Key.ButtonStart)
        }
        assertTrue(finished)
        assertTrue(started)
        assertTrue(VoimaCore.get(ctx).settings.value.onboardingDone)
        assertTrue(DirectBootOnboarding.isDone(ctx))
        // Default Auto fan profile is selected on Cooling & quiet.
        assertEquals(FanMode.AUTO, VoimaPower.of(ctx).state.value.settings.fanMode)
        // Start on an offer takes it.
        assertTrue(ReplaySettings.get(ctx).value.enabled)
        val sleep = VoimaSleep.settings(ctx).value
        assertTrue(sleep.enabled)
        assertTrue(sleep.wifiOff && sleep.bluetoothOff && sleep.locationOff)
        assertTrue(sleep.batterySaverOn && sleep.deepDoze)
        assertFalse(sleep.pauseGame)
    }

    @Test fun controllerCanChooseDarkAndContinueFromWelcome() {
        show()
        key(Key.ButtonStart) // Language -> Welcome
        rule.onAllNodesWithText("Let's go").onFirst().assertIsFocused()
        key(Key.DirectionUp)
        // Entering the App theme choices lands on the picked option; Right walks to Dark.
        rule.onAllNodesWithText("Follow system").onFirst().assertIsFocused()
        key(Key.DirectionRight)
        key(Key.DirectionRight)
        rule.onAllNodesWithText("Dark").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        assertEquals(AppTheme.DARK, VoimaCore.get(ctx).settings.value.appTheme)
        key(Key.ButtonStart)
        assertStep("Permissions")
        assertEquals(AppTheme.DARK, VoimaCore.get(ctx).settings.value.appTheme)
    }

    @Test fun welcomeThemeIsIndependentOfThePanelAndExitRestoresIt() {
        val settings = VoimaCore.get(ctx).settings
        val panel = PanelRuntime.get(ctx).themeId
        show(exit = {})
        key(Key.ButtonStart) // Language -> Welcome
        for (theme in listOf(AppTheme.LIGHT, AppTheme.SYSTEM, AppTheme.DARK)) {
            rule.onAllNodesWithText(theme.label).onFirst().performClick()
            settle()
            assertEquals(theme, settings.value.appTheme)
            assertEquals(panel, PanelRuntime.get(ctx).themeId)
        }
        rule.onAllNodesWithText("Exit setup").onFirst().performClick()
        settle()
        assertEquals(AppTheme.SYSTEM, settings.value.appTheme)
    }

    @Test fun sleepChoicesAreSavedOnContinueAndSkipLeavesThemAlone() {
        show(initialStep = Step.SLEEP)
        fun tap(label: String) {
            rule.onAllNodesWithText(label).onFirst().performClick()
            settle()
        }
        tap("Keep apps from waking it")
        tap("Pause the game")
        tap("Turn off Bluetooth")
        tap("Turn on sleep")
        val saved = VoimaSleep.settings(ctx).value
        assertTrue(saved.enabled && saved.pauseGame && saved.batterySaverOn)
        assertFalse(saved.deepDoze || saved.bluetoothOff)
        key(Key.ButtonB)
        tap("Keep apps from waking it")
        key(Key.ButtonY)
        assertEquals(saved, VoimaSleep.settings(ctx).value)
    }

    @Test fun controllerCanOptOutOfDeepDozeAndOptIntoPausing() {
        show(initialStep = Step.SLEEP)
        downToTheFooter()
        // Coming back up from the footer returns to the left column where focus left; Right enters the right column.
        key(Key.DirectionUp)
        rule.onAllNodesWithText("Turn off location").onFirst().assertIsFocused()
        key(Key.DirectionRight)
        downTo("Keep apps from waking it")
        key(Key.DirectionCenter)
        key(Key.DirectionDown)
        rule.onAllNodesWithText("Pause the game").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        key(Key.DirectionDown)
        rule.onAllNodesWithText("Turn on sleep").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        assertStep("You're all set!")
        val sleep = VoimaSleep.settings(ctx).value
        assertTrue(sleep.pauseGame)
        assertFalse(sleep.deepDoze)
    }

    @Test fun savedSleepChoicesSurviveSetupEvenWithBothRadiosLeftOn() {
        VoimaSleep.setDelay(ctx, 5_000)
        val saved = VoimaSleep.settings(ctx).value
        show(initialStep = Step.SLEEP)
        key(Key.ButtonStart)
        assertStep("You're all set!")
        assertEquals(saved, VoimaSleep.settings(ctx).value)
    }

    @Test fun skippingWithTheDpadLeavesEverythingAsItWas() {
        show(initialStep = Step.MEET_PANEL)
        // Meet your panel (skippable)
        assertStep("Your bottom panel")
        downToTheFooter()
        key(Key.DirectionLeft)
        rule.onAllNodesWithText("Skip").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        // Pick a look (skippable)
        assertStep("Pick a look")
        downToTheFooter()
        key(Key.DirectionLeft)
        rule.onAllNodesWithText("Skip").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        listOf("Your panel", "Use both screens", "Power and fan", "Replay & screenshots", "While your Thor sleeps").forEach { title ->
            assertStep(title)
            downToTheFooter()
            key(Key.DirectionLeft)
            rule.onAllNodesWithText("Skip").onFirst().assertIsFocused()
            key(Key.DirectionCenter)
        }
        assertStep("You're all set!")
        assertFalse(ReplaySettings.get(ctx).value.enabled)
        // Skip leaves the suggested sleep settings unsaved.
        val sleep = VoimaSleep.settings(ctx).value
        assertFalse(sleep.enabled)
        assertFalse(VoimaSleep.hasSavedSettings(ctx))
        key(Key.DirectionCenter)
        assertTrue(finished)
    }

    @Test fun yAlsoSkipsAndBGoesBack() {
        show(initialStep = Step.MEET_PANEL)
        assertStep("Your bottom panel")
        key(Key.ButtonY)
        assertStep("Pick a look")
        key(Key.ButtonB)
        assertStep("Your bottom panel")
        key(Key.ButtonB)
        assertStep("Permissions")
        key(Key.ButtonB)
        assertStep("Welcome to Voimathor")
        rule.onAllNodesWithText("Let's go").onFirst().assertIsFocused()
        key(Key.ButtonB)
        assertStep("Language")
        key(Key.ButtonB)
        assertStep("Language")
    }

    @Test fun skipUndoesPanelThemeChanges() {
        val runtime = PanelRuntime.get(ctx)
        show(initialStep = Step.PICK_LOOK)
        assertStep("Pick a look")
        rule.onAllNodesWithText("Dark OLED").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(PanelThemeId.DARK_OLED, runtime.themeId)
        val styleBefore = runtime.panelStyle
        val otherStyle = PanelStyle.entries.first { it != styleBefore }
        rule.onAllNodesWithText(otherStyle.title).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(otherStyle, runtime.panelStyle)
        // Y skips and restores theme and style.
        key(Key.ButtonY)
        assertStep("Your panel")
        assertEquals(PanelThemeId.DEFAULT, runtime.themeId)
        assertEquals(styleBefore, runtime.panelStyle)
    }

    // StateRestorationTester never disposes the page on a clock that is stepped by hand.
    private var saved by mutableStateOf<SaveableStateRegistry?>(SaveableStateRegistry(null) { true })

    /** What Android does for a new text size or language: the page goes, and comes back from what it saved. */
    private fun rebuild() {
        val values = rule.runOnIdle { saved!!.performSave() }
        saved = null
        settle()
        assertFalse("the old window is gone", shows(str(R.string.skip)))
        saved = SaveableStateRegistry(values) { true }
        settle()
    }

    private fun showRebuildable(exit: (() -> Unit)? = null, dualScreen: Boolean = false, intro: Boolean = false) =
        show(exit = exit, dualScreenOverride = dualScreen, intro = intro, setContent = { content ->
            rule.setContent { saved?.let { CompositionLocalProvider(LocalSaveableStateRegistry provides it, content = content) } }
        })

    private fun tap(text: String) {
        rule.onAllNodesWithText(text).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    @Test fun languagesCarryTheirOwnNamesAndAPickSurvivesTheRebuildWithTheFocusOnIt() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.picked(ctx))
        showRebuildable()
        assertTrue(shows("Follow system") && shows("English") && shows("简体中文"))
        rule.onAllNodesWithText("Follow system").onFirst().assertIsFocused()
        assertTrue("one screen: Voima says hello in the step", shows("Hello!"))
        tap("简体中文")
        assertEquals("it applies at once", AppLanguage.CHINESE, AppLanguage.picked(ctx))
        rebuild()
        assertEquals("the text is Chinese too", "语言", str(R.string.language))
        assertStep(str(R.string.language))
        rule.onAllNodesWithText("简体中文").onFirst().assertIsFocused().assertIsSelected()
        key(Key.ButtonStart)
        assertStep(str(R.string.welcome_to_voimathor))
        assertEquals("Continue keeps it", AppLanguage.CHINESE, AppLanguage.picked(ctx))
        key(Key.ButtonB)
        rule.onAllNodesWithText("简体中文").onFirst().assertIsFocused().assertIsSelected()
    }

    @Test fun theOpeningDoesNotPlayAgainAfterARebuild() {
        showRebuildable(intro = true)
        key(Key.DirectionCenter)
        rebuild()
        key(Key.ButtonStart)
        assertStep(str(R.string.welcome_to_voimathor))
    }

    @Test fun theControllerPicksALanguageAndSkipPutsTheOldOneBackAfterTheRebuild() {
        AppLanguage.pick(ctx, AppLanguage.ENGLISH)
        showRebuildable()
        // "Follow system" names English too.
        rule.onAllNodesWithText("English").onLast().assertIsFocused()
        key(Key.DirectionRight)
        rule.onAllNodesWithText("简体中文").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        assertEquals(AppLanguage.CHINESE, AppLanguage.picked(ctx))
        rebuild()
        key(Key.ButtonY)
        assertStep("Welcome to Voimathor")
        assertEquals(AppLanguage.ENGLISH, AppLanguage.picked(ctx))
    }

    /** After a touch the first push puts the cursor on the pick. Held on, it goes to the end of the row and stays there. */
    @Test fun aHeldDirectionGoesOnAfterATouch() {
        val input = TouchOrKeys(switches = true)
        show { content -> rule.setContent { CompositionLocalProvider(LocalInputModeManager provides input) { content() } } }
        rule.onAllNodes(isFocused()).assertCountEquals(0)
        // As Android repeats it, with a picture in between.
        repeat(6) {
            val held = android.view.KeyEvent(0, 0, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, it)
            rule.onRoot().performKeyPress(androidx.compose.ui.input.key.KeyEvent(held))
            settle()
        }
        rule.onAllNodesWithText("简体中文").onFirst().assertIsFocused()
    }

    /** A touch takes the focus off everything; Android would then turn A and Y into a press on the first button, Exit. */
    @Test fun buttonsAnswerAfterATouchWithoutLeavingSetup() {
        var exits = 0
        val input = TouchOrKeys()
        show(exit = { exits++ }) { content -> rule.setContent { CompositionLocalProvider(LocalInputModeManager provides input) { content() } } }
        rule.onAllNodes(isFocused()).assertCountEquals(0)
        fun press(k: Key) { rule.onRoot().performKeyInput { pressKey(k) }; settle() }
        press(Key.ButtonA)
        assertStep("Welcome to Voimathor")
        press(Key.ButtonA)
        press(Key.ButtonA)
        assertStep("Your bottom panel")
        press(Key.ButtonY)
        assertStep("Pick a look")
        press(Key.ButtonB)
        assertStep("Your bottom panel")
        input.inputMode = InputMode.Keyboard
        press(Key.DirectionDown)
        rule.onNode(isFocused() and hasText("Exit setup")).assertDoesNotExist()
        rule.onNode(isFocused()).assertExists()
        assertEquals(0, exits)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private class TouchOrKeys(private val switches: Boolean = false) : InputModeManager {
        override var inputMode by mutableStateOf(InputMode.Touch)
        override fun requestInputMode(inputMode: InputMode): Boolean {
            if (switches) this.inputMode = inputMode
            return switches
        }
    }

    @Test fun leavingARerunOnTheLanguageStepPutsTheLanguageBack() {
        var exits = 0
        showRebuildable(exit = { exits++ })
        tap("简体中文")
        rebuild()
        key(Key.ButtonB)
        assertEquals(1, exits)
        assertEquals(AppLanguage.SYSTEM, AppLanguage.picked(ctx))
    }

    /** Android rebuilds the window for a new text size or language, also halfway a step. */
    @Test fun skipStillUndoesTheStepAfterTheWindowIsRebuilt() {
        val runtime = PanelRuntime.get(ctx)
        showRebuildable()
        repeat(order.indexOf("Your bottom panel")) { key(Key.ButtonStart) }
        tap("Use Voimathor for the AYN button")
        rebuild()
        assertTrue("the pick itself stays", shows("The AYN button opens the stock panel."))
        tap("Skip")

        assertStep("Pick a look")
        tap("Dark OLED")
        rebuild()
        assertEquals(PanelThemeId.DARK_OLED, runtime.themeId)
        tap("Skip")
        assertStep("Your panel")
        assertEquals(PanelThemeId.DEFAULT, runtime.themeId)

        while (!shows("You're all set!")) tap("Skip")
        key(Key.DirectionCenter)
        assertEquals("skipping put the AYN button back too", true, startedWith)
    }

    @Test fun theAynButtonsPanelIsSavedAtItsStepAndStaysWhenSetupIsLeftLater() {
        val runtime = PanelRuntime.get(ctx)
        show(exit = {}, initialStep = Step.MEET_PANEL)
        tap("Use Voimathor for the AYN button")
        assertFalse("applied as it is picked", runtime.replaceStockPreferred)
        key(Key.ButtonStart)
        assertStep("Pick a look")
        rule.onAllNodesWithText("Exit setup").onFirst().performClick()
        settle()
        assertFalse(runtime.replaceStockPreferred)
        assertEquals(listOf(false), stockApplied)
        assertFalse("never finished", started)
    }

    @Test fun skipAndExitPutTheAynButtonsPanelBackAndBackKeepsIt() {
        val runtime = PanelRuntime.get(ctx)
        show(exit = {}, initialStep = Step.MEET_PANEL)
        tap("Use Voimathor for the AYN button")
        key(Key.ButtonB)
        assertFalse("Back keeps what was picked, as on the other steps", runtime.replaceStockPreferred)

        key(Key.ButtonStart)
        assertStep("Your bottom panel")
        tap("Use Voimathor for the AYN button")
        assertTrue(runtime.replaceStockPreferred)
        key(Key.ButtonY)
        assertStep("Pick a look")
        assertFalse("Skip puts back what the step found", runtime.replaceStockPreferred)

        key(Key.ButtonB)
        tap("Use Voimathor for the AYN button")
        rule.onAllNodesWithText("Exit setup").onFirst().performClick()
        settle()
        assertFalse(runtime.replaceStockPreferred)
        assertEquals(listOf(false, true, false, true, false), stockApplied)
    }

    @Test fun pickLookLeavesWallpaperAndDimmingInAppearanceAndExitRestoresTheme() {
        val runtime = PanelRuntime.get(ctx)
        runtime.oledIdleAutoDim = true
        var exits = 0
        show(exit = { exits++ }, initialStep = Step.PICK_LOOK)
        rule.onAllNodesWithText("Voimathor").onLast().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(PanelThemeId.VOIMATHOR, runtime.themeId)
        rule.onAllNodesWithText("Exit setup").onFirst().performClick()
        settle()
        assertEquals(1, exits)
        assertEquals(PanelThemeId.DEFAULT, runtime.themeId)
        assertTrue(runtime.oledIdleAutoDim)
    }

    @Test fun replayStepAsksTheScreenshotDefaultAndSkipPutsItBack() {
        val runtime = PanelRuntime.get(ctx)
        runtime.screenshotTargetMode = ScreenshotTarget.ASK.value
        show(initialStep = Step.REPLAY)
        assertStep("Replay & screenshots")
        rule.onAllNodesWithText("Screenshot captures").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        rule.onAllNodesWithText("Both screens").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(ScreenshotTarget.BOTH.value, runtime.screenshotTargetMode)
        key(Key.ButtonY)
        assertStep("While your Thor sleeps")
        assertEquals(ScreenshotTarget.ASK.value, runtime.screenshotTargetMode)
    }

    @Test fun decliningReplayKeepsTheScreenshotChoiceAndStaysOffWhenGoingBack() {
        show(dualScreenOverride = true, initialStep = Step.REPLAY)
        val runtime = PanelRuntime.get(ctx)
        assertTrue(runtime.setupCompanion.value.replayEnabled)
        assertFalse(ReplaySettings.get(ctx).value.enabled)
        rule.onAllNodesWithText("Instant replay").onFirst().performClick()
        settle()
        assertFalse(runtime.setupCompanion.value.replayEnabled)
        rule.onAllNodesWithText("Screenshot captures").onFirst().performClick()
        settle()
        rule.onAllNodesWithText("Both screens").onFirst().performClick()
        settle()
        rule.onAllNodesWithText("Continue").onFirst().performClick()
        settle()
        assertStep("While your Thor sleeps")
        assertFalse(ReplaySettings.get(ctx).value.enabled)
        assertEquals(ScreenshotTarget.BOTH.value, runtime.screenshotTargetMode)
        key(Key.ButtonB)
        assertStep("Replay & screenshots")
        assertFalse(runtime.setupCompanion.value.replayEnabled)
    }

    @Test fun finishReflectsTheStockPanelAndHiddenFpsCard() {
        show(initialStep = Step.MEET_PANEL)
        rule.onAllNodesWithText("Use Voimathor for the AYN button").onFirst().performClick()
        settle()
        PanelRuntime.get(ctx).setLayout(PanelLayout(fpsCard = false))
        repeat(order.lastIndex - order.indexOf("Your bottom panel")) { key(Key.ButtonStart) }
        assertStep("You're all set!")
        assertTrue(shows("Open the stock panel"))
        assertFalse(shows("Hold AYN"))
        assertFalse(shows("Tap FPS card"))
    }

    @Test fun finishListsADoublePressOnceItDoesSomething() {
        val runtime = PanelRuntime.get(ctx)
        runtime.hwDoublePressAction = fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.SAVE_CLIP)
        try {
            show(initialStep = Step.FINISH)
            assertTrue(shows("Press AYN twice"))
            assertTrue(shows(fi.voima.thor.core.ShortcutAction.SAVE_CLIP.label))
        } finally {
            runtime.hwDoublePressAction = null
        }
    }

    @Test fun voimaReactsAsRequiredPermissionsAreGranted() {
        val grants = mutableStateOf(mapOf(Grant.PSERVER to true))
        rule.setContent { VoimaTheme { AccessStep(grants.value, dualScreenLive = false) {} } }
        assertTrue(shows("Need a hand? Grant all includes usage access and nearby devices."))
        grants.value = grants.value + (Grant.OVERLAY to true)
        assertTrue(shows("Thanks! Grant all includes usage access and nearby devices."))
        grants.value = Grant.entries.associateWith { it != Grant.OVERLAY }
        assertTrue(shows("Almost there! Grant all includes usage access and nearby devices."))
        grants.value = Grant.entries.associateWith { true }
        assertTrue(shows("All good! Ready when you are."))
    }

    @Test fun accessHoldsTheWayUntilGranted() {
        show(granted = false, initialStep = Step.ACCESS)
        assertStep("Permissions")
        assertTrue(shows("Allow the required permissions to continue"))
        // A is unavailable, so focus starts in the access list; pressing A there does not leave the step.
        key(Key.DirectionCenter)
        assertStep("Permissions")
    }

    /** After a touch A still walks on, and Android only lets a control take the focus once touch mode is left. */
    @Test fun aAloneReachesGrantAllOnPermissions() {
        val input = TouchOrKeys(switches = true)
        show(granted = false, rooted = true) { content -> rule.setContent { CompositionLocalProvider(LocalInputModeManager provides input) { content() } } }
        // A control doesn't know A itself: Android sends it again as this key.
        repeat(order.indexOf("Permissions")) { rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }; settle() }
        assertStep("Permissions")
        rule.onNode(isFocused() and hasText("Grant all", substring = true)).assertExists()
    }

    @Test fun controllerReachesBothPermissionColumnsAndTheTileEditor() {
        show(dualScreenOverride = true, initialStep = Step.ACCESS)
        key(Key.DirectionUp)
        rule.onAllNodesWithText("Root access").onFirst().assertIsFocused()
        key(Key.DirectionDown)
        rule.onAllNodesWithText("Display over other apps").onFirst().assertIsFocused()
        key(Key.DirectionRight)
        rule.onAllNodesWithText("Notifications").onFirst().assertIsFocused()
        downTo("Modify system settings")
        key(Key.DirectionLeft)
        // Returning to the left column restores the row that was focused there.
        rule.onAllNodesWithText("Display over other apps").onFirst().assertIsFocused()
        key(Key.ButtonB)
        repeat(order.indexOf("Your panel") - order.indexOf("Welcome to Voimathor")) { key(Key.ButtonStart) }
        downTo("Edit panel")
    }

    @Test fun anotherPowerAppLeavesCoolingOut() {
        val pkg = android.content.pm.PackageInfo().apply {
            packageName = Conflict.POWER.pkg
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = Conflict.POWER.pkg; enabled = true }
        }
        org.robolectric.Shadows.shadowOf(ctx.packageManager).installPackage(pkg)
        show(initialStep = Step.BOTH_SCREENS)
        key(Key.ButtonStart)
        assertStep("Instant replay")
        assertFalse(shows("Power and fan"))
    }

    @Test fun lightsAreLeftOutWhereTheyAreNotSupported() {
        assertFalse(fi.voima.thor.lights.VoimaLights.of(ctx).state.value.supported)
        show(initialStep = Step.COOLING)
        assertStep("Power and fan")
        key(Key.ButtonStart) // -> Instant replay (no Lights)
        assertStep("Instant replay")
        assertFalse(shows("Stick lights"))
    }

    @Test fun onAThorLightsFollowCooling() {
        fi.voima.thor.lights.LightsUiFakes.install(ctx, started = false, manage = false, setupDone = false)
        try {
            show()
            assertTrue(shows("1 of ${order.size + 1}"))
            repeat(order.indexOf("Power and fan")) { key(Key.ButtonStart) }
            assertStep("Power and fan")
            key(Key.ButtonStart) // -> Stick lights
            assertStep("Stick lights")
            key(Key.ButtonStart) // -> Instant replay
            assertStep("Instant replay")
        } finally {
            fi.voima.thor.lights.LightsUiFakes.uninstall()
        }
    }

    /** Voima or the panel is on the bottom screen on every step. */
    @Test fun setupHasTheBottomScreenOnEveryStep() {
        val runtime = PanelRuntime.get(ctx)
        var shown = 0
        runtime.onRequestShowForApp = { shown++ }
        var exits = 0

        show(exit = { exits++ }, dualScreenOverride = true)
        assertEquals(1, shown)
        val live = SetupCompanionKind.LIVE_PANEL
        val below = listOf(SetupCompanionKind.LANGUAGE, SetupCompanionKind.WELCOME, SetupCompanionKind.ACCESS, live, live, live, live, live)
        below.forEachIndexed { i, kind ->
            assertStep(order[i])
            assertTrue(order[i], runtime.setupPreviewActive.value)
            assertEquals(order[i], kind, runtime.setupCompanion.value.kind)
            if (order[i] == "Pick a look") {
                assertTrue(shows("Which one suits me?"))
                rule.onAllNodesWithText("Voimathor").onLast().performSemanticsAction(SemanticsActions.OnClick)
                settle()
                assertEquals(PanelThemeId.VOIMATHOR, runtime.themeId)
                assertTrue(shows("Voimathor! How do I look?"))
            }
            if (i < below.lastIndex) key(Key.ButtonStart)
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(fi.voima.thor.panel.host.PowerPanelContract.delegate != null)

        rule.onAllNodesWithText("Exit setup").onFirst().performClick()
        settle()
        assertEquals(1, exits)
        assertFalse(runtime.setupPreviewActive.value)
        assertFalse(runtime.setupCompanion.value.active)
    }

    /** Whatever closed the panel, setup needs its bottom screen. */
    @Test fun theBottomScreenComesBackWhenSomethingClosesIt() {
        val runtime = PanelRuntime.get(ctx)
        show(dualScreenOverride = true)
        for (title in order.take(4)) {
            assertStep(title)
            val before = runtime.setupCompanion.value
            assertTrue(title, before.active)
            runtime.onOverlayVisibilityChanged(true)
            runtime.onOverlayVisibilityChanged(false)
            assertFalse(title, runtime.setupCompanion.value.active)
            settle()
            assertEquals(title, before, runtime.setupCompanion.value)
            key(Key.ButtonStart)
        }
    }

    @Test fun theBottomScreenWaitsForTheKeyboardAndDarkScreens() {
        val runtime = PanelRuntime.get(ctx)
        show(dualScreenOverride = true)
        try {
            runtime.onOverlayVisibilityChanged(true)
            runtime.keyboardOpen.value = true
            runtime.onOverlayVisibilityChanged(false)
            settle()
            assertFalse("the keyboard keeps it", runtime.setupPreviewActive.value)
            runtime.onDisplaysOffChanged(true)
            runtime.keyboardOpen.value = false
            settle()
            assertFalse("the screens are off", runtime.setupPreviewActive.value)
            runtime.onDisplaysOffChanged(false)
            settle()
            assertTrue(runtime.setupCompanion.value.active)
        } finally {
            runtime.keyboardOpen.value = false
            runtime.onDisplaysOffChanged(false)
        }
    }

    /** The player's panel stays open while setup goes on, and closing it shows the step setup is on by then. */
    @Test fun thePanelStaysOpenOnTheNextStep() {
        val runtime = PanelRuntime.get(ctx)
        show(dualScreenOverride = true)
        for ((i, title) in order.withIndex().toList().dropLast(1)) {
            assertStep(title)
            runtime.showPanelOverSetup(true)
            key(Key.ButtonStart)
            assertStep(order[i + 1])
            settle()
            assertTrue("$title: still open", runtime.uiState.value.panelOverSetup)
            val next = runtime.setupCompanion.value
            runtime.showPanelOverSetup(false)
            settle()
            assertFalse(title, runtime.uiState.value.panelOverSetup)
            assertTrue(title, next.active)
            assertEquals(title, next, runtime.uiState.value.setupCompanion)
            assertEquals(title, i + 1, next.stepIndex)
        }
    }

    @Test fun voimaAnswersTheAynButtonAtItsStep() {
        show(dualScreenOverride = true)
        goTo("Your bottom panel")
        assertFalse(shows("That's the one!"))
        PanelRuntime.get(ctx).aynPressesInSetup.value++
        settle()
        assertTrue(shows("That's the one!"))
    }

    /** Leaving setup clears the bottom screen; coming back shows the step as the player left it. */
    @Test fun theCompanionComesBackWithTheStepsOwnChoices() {
        val runtime = PanelRuntime.get(ctx)
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle = androidx.lifecycle.LifecycleRegistry(this)
        }
        fun move(to: androidx.lifecycle.Lifecycle.State) {
            rule.runOnUiThread { owner.lifecycle.currentState = to }
            settle()
        }
        rule.runOnUiThread { owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        show(dualScreenOverride = true) { content ->
            rule.setContent {
                CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) { content() }
            }
        }
        for (title in listOf("Replay & screenshots", "While your Thor sleeps", "You're all set!")) {
            while (!shows(title)) key(Key.ButtonStart)
            val before = runtime.setupCompanion.value
            assertTrue(before.active)
            move(androidx.lifecycle.Lifecycle.State.CREATED)
            assertFalse(runtime.setupCompanion.value.active)
            move(androidx.lifecycle.Lifecycle.State.RESUMED)
            assertEquals(title, before, runtime.setupCompanion.value)
        }
    }

    /** On Access, Voima stays below while an Android page covers setup; Home has to work as anywhere else then. */
    @Test fun setupIsInFrontOnlyWhileItShows() {
        val runtime = PanelRuntime.get(ctx)
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle = androidx.lifecycle.LifecycleRegistry(this)
        }
        fun move(to: androidx.lifecycle.Lifecycle.State) {
            rule.runOnUiThread { owner.lifecycle.currentState = to }
            settle()
        }
        rule.runOnUiThread { owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        var open by mutableStateOf(true)
        show(dualScreenOverride = true, initialStep = Step.ACCESS) { content ->
            rule.setContent {
                CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) { if (open) content() }
            }
        }
        assertTrue(runtime.setupInFront)
        move(androidx.lifecycle.Lifecycle.State.CREATED)
        assertTrue("Voima waits below", runtime.setupPreviewActive.value)
        assertFalse(runtime.setupInFront)
        move(androidx.lifecycle.Lifecycle.State.RESUMED)
        assertTrue(runtime.setupInFront)
        open = false
        settle()
        assertFalse("after setup", runtime.setupInFront)
    }

    /** A step that draws itself again without end keeps the processor busy for as long as setup is open. */
    @Test fun everyStepComesToRestAfterAnAccessChange() {
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle = androidx.lifecycle.LifecycleRegistry(this)
        }
        fun move(to: androidx.lifecycle.Lifecycle.State) = rule.runOnUiThread { owner.lifecycle.currentState = to }
        move(androidx.lifecycle.Lifecycle.State.RESUMED)
        var usage = false
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) {
                VoimaTheme {
                    SetupWizard(
                        VoimaCore.get(LocalContext.current),
                        readAccess = { Grant.entries.associateWith { g -> g != Grant.USAGE || usage } },
                        start = {}, dualScreenOverride = false,
                    ) {}
                }
            }
        }
        settle()
        fun changes() = androidx.compose.runtime.Recomposer.runningRecomposers.value.sumOf { it.changeCount }
        val busy = mutableMapOf<String, Long>()
        for (title in order) {
            assertStep(title)
            move(androidx.lifecycle.Lifecycle.State.STARTED)
            usage = !usage
            move(androidx.lifecycle.Lifecycle.State.RESUMED)
            settle()
            val before = changes()
            repeat(60) { rule.mainClock.advanceTimeByFrame() }
            val composed = changes() - before
            if (composed > 5) busy[title] = composed
            if (title != order.last()) key(Key.ButtonStart)
        }
        assertEquals("changes in 60 frames", emptyMap<String, Long>(), busy)
    }

    @Test fun customizeTilesStepOpensLiveEditorAndSkipRestoresEdits() {
        val runtime = PanelRuntime.get(ctx)
        val tiles = runtime.getTileOrderState()
        val layout = runtime.layout.value
        show(initialStep = Step.CUSTOMIZE_TILES)
        assertStep("Your panel")
        rule.onAllNodesWithText("Edit panel").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertTrue(shows("Undo"))
        val first = runtime.getTileOrderState().order.first()
        runtime.placeTile(first, 3)
        runtime.setLayout(runtime.layout.value.copy(columns = 5, toggleNames = true))
        settle()
        rule.onAllNodesWithText("Done").onLast().performClick()
        settle()
        assertFalse(shows("Undo"))
        assertTrue(tiles != runtime.getTileOrderState() || layout != runtime.layout.value)
        rule.onAllNodesWithText("Skip").onFirst().performClick()
        settle()
        assertStep("Use both screens")
        assertEquals(tiles, runtime.getTileOrderState())
        assertEquals(layout, runtime.layout.value)
    }

    /** A layout with other page sizes breaks the tile pages differently, so Skip has both to put back. */
    @Test fun aLayoutPickShowsAtOnceAndSkipPutsTheOldPanelBackWithItsTiles() {
        val runtime = PanelRuntime.get(ctx)
        val custom = PanelLayout(columns = 5, startPage = StartPage.MODE, toggleNames = false)
        runtime.setLayout(custom)
        val tiles = runtime.getTileOrderState()
        show(dualScreenOverride = true, initialStep = Step.CUSTOMIZE_TILES)
        for (title in listOf("Original", "Gaming", "Sliders", "Minimal")) rule.onAllNodesWithText(title).onFirst().assertIsNotSelected()
        tap("Gaming")
        rule.onAllNodesWithText("Gaming").onFirst().assertIsSelected()
        assertEquals(PanelPreset.GAMING.layout.parts, runtime.layout.value.parts)
        assertEquals("the start page is the player's own choice", StartPage.MODE, runtime.layout.value.startPage)
        assertTrue(shows("Gaming! How do I look?"))
        tap("Minimal")
        runtime.placeTile(tiles.order.first(), 3)
        key(Key.ButtonY)
        assertEquals(custom, runtime.layout.value)
        assertEquals(tiles, runtime.getTileOrderState())
    }

    @Test fun bothScreensAddsTheKeyboardBehindTheOtherTilesAndSkipPutsEverythingBack() {
        val runtime = PanelRuntime.get(ctx)
        val tiles = runtime.getTileOrderState()
        show(initialStep = Step.BOTH_SCREENS)
        assertFalse("everything starts as it was", runtime.keyboardForTextFields)
        tap("Keyboard tile")
        assertEquals(tiles.enabledKeys() + "keyboard", runtime.getTileOrderState().enabledKeys())
        tap("Use this keyboard in every app")
        assertTrue(runtime.keyboardForTextFields)
        key(Key.ButtonY)
        assertStep("Power and fan")
        assertEquals(tiles, runtime.getTileOrderState())
        assertFalse(runtime.keyboardForTextFields)
    }

    @Test fun aKeyboardTileThatWasOnThePanelKeepsItsPlaceWhenItIsSwitchedOffAndOn() {
        val runtime = PanelRuntime.get(ctx)
        runtime.placeTile("keyboard", 1)
        val tiles = runtime.getTileOrderState()
        show(initialStep = Step.BOTH_SCREENS)
        repeat(2) { tap("Keyboard tile") }
        assertEquals(tiles.enabledKeys(), runtime.getTileOrderState().enabledKeys())
    }

    @Test fun theLauncherRowNeedsSwapOnThePanel() {
        val runtime = PanelRuntime.get(ctx)
        show(initialStep = Step.BOTH_SCREENS)
        assertTrue("Swap is on the Mode page to start with", shows("Keep your game launcher in place"))
        runtime.setLayout(PanelLayout(displayModes = false))
        settle()
        assertFalse(shows("Keep your game launcher in place"))
        runtime.placeTile("swap_screens", 0)
        settle()
        assertTrue(shows("Keep your game launcher in place"))
    }

    @Test fun theLauncherIsPickedOverSetupAndSkipPutsThePickBack() {
        val runtime = PanelRuntime.get(ctx)
        val launcher = "some.launcher"
        org.robolectric.Shadows.shadowOf(ctx.packageManager).apply {
            val name = android.content.ComponentName(launcher, "$launcher.Main")
            addActivityIfNotPresent(name)
            addIntentFilterForActivity(name, android.content.IntentFilter(android.content.Intent.ACTION_MAIN).apply { addCategory(android.content.Intent.CATEGORY_LAUNCHER) })
        }
        show(initialStep = Step.BOTH_SCREENS)
        tap("Keep your game launcher in place")
        assertFalse(shows("Continue"))
        rule.waitUntil(5_000) { rule.mainClock.advanceTimeByFrame(); shows(launcher) || shows("$launcher.Main") }
        rule.onAllNodesWithText(launcher, substring = true).onFirst().performClick()
        settle()
        assertEquals(setOf(launcher), runtime.swapStayApps)
        rule.onAllNodesWithText("Use both screens").onFirst().performClick()
        settle()
        assertTrue(shows("1 app stays"))
        key(Key.ButtonY)
        assertStep("Power and fan")
        assertEquals(emptySet<String>(), runtime.swapStayApps)
    }

    @Test fun textFieldsNeedThisPanelOnTheAynButton() {
        val runtime = PanelRuntime.get(ctx)
        show(initialStep = Step.MEET_PANEL)
        tap("Use Voimathor for the AYN button")
        repeat(3) { key(Key.ButtonStart) }
        assertStep("Use both screens")
        rule.onAllNodesWithText("Use this keyboard in every app").onFirst().performClick()
        settle()
        assertFalse(runtime.keyboardForTextFields)
        assertTrue(shows("Use this panel for the AYN button first."))
    }

    @Test fun powerStartsOnAutoAndSkipPutsTheModeAndTheFanBack() {
        val power = VoimaPower.of(ctx)
        show(initialStep = Step.COOLING)
        assertTrue(shows("Auto is on unless you pick another."))
        assertEquals(PowerMode.AUTO, power.state.value.settings.mode)
        assertFalse("Custom needs its own page", shows("Custom"))
        tap("Battery saver")
        tap("Quiet")
        // The power core publishes its settings from a thread of its own.
        rule.waitUntil(5_000) { power.state.value.settings.let { it.mode == PowerMode.BATTERY_SAVER && it.fanMode == FanMode.QUIET } }
        key(Key.ButtonY)
        assertStep("Replay & screenshots")
        rule.waitUntil(5_000) { power.state.value.settings.let { it.mode == PowerMode.AUTO && it.fanMode == null } }
    }

    @Test fun withBothScreensPowerAndFanArePickedOnThePanelAndSkipPutsThemBack() {
        val runtime = PanelRuntime.get(ctx)
        val power = VoimaPower.of(ctx)
        runtime.onRequestShowForApp = {}
        val slider = power.state.value.settings.fanSlider
        show(dualScreenOverride = true, initialStep = Step.COOLING)
        assertTrue(shows("Your turn! Tap the two lit tiles below."))
        assertFalse("the choices are on the panel", shows("Battery saver"))
        assertEquals(fi.voima.thor.ui.setup.POWER_TILE_KEYS, runtime.setupCompanion.value.pointAt)
        // What the panel's menus do.
        power.setMode(PowerMode.MAX)
        power.setFanSlider(65)
        rule.waitUntil(5_000) { settle(); shows("Max") && shows("Custom") }
        key(Key.ButtonY)
        rule.waitUntil(5_000) { power.state.value.settings.let { it.mode == PowerMode.AUTO && it.fanMode == null && it.fanSlider == slider } }
        assertEquals(emptySet<String>(), runtime.setupCompanion.value.pointAt)
    }

    @Test fun withoutTheirTilesPowerAndFanStayOnTheTopScreen() {
        val runtime = PanelRuntime.get(ctx)
        runtime.onRequestShowForApp = {}
        show(dualScreenOverride = true)
        runtime.setTileEnabled(fi.voima.thor.panel.model.PanelTile.FAN_CONTROL.key, false)
        goTo("Power and fan")
        assertTrue(shows("Battery saver"))
    }

    @Test fun thePanelsEditButtonOpensSetupsEditor() {
        val runtime = PanelRuntime.get(ctx)
        runtime.onRequestShowForApp = {}
        show(dualScreenOverride = true, initialStep = Step.CUSTOMIZE_TILES)
        assertEquals(setOf(fi.voima.thor.panel.ui.SETUP_POINTS_AT_EDIT), runtime.setupCompanion.value.pointAt)
        rule.runOnUiThread { checkNotNull(runtime.onEditInSetup)() }
        settle()
        assertTrue(runtime.uiState.value.edit.active || shows("Layouts"))
    }

    @Test fun aRerunKeepsThePlayersPowerModeAndHidesItWhilePowerIsNotManaged() {
        val power = VoimaPower.of(ctx)
        power.setMode(PowerMode.MAX)
        show(exit = {}, initialStep = Step.COOLING)
        assertTrue(shows("Power mode"))
        assertFalse(shows("Auto is on unless you pick another."))
        power.setManage(false)
        // The page follows the power state, which is put together on a thread of its own.
        rule.waitUntil(5_000) { settle(); !shows("Power mode") }
        while (!finished) key(Key.ButtonStart)
        assertEquals(PowerMode.MAX, power.state.value.settings.mode)
    }

    @Test fun finishNamesTheKeyboardOnlyWhenItWasTurnedOn() {
        val runtime = PanelRuntime.get(ctx)
        show(initialStep = Step.FINISH)
        assertFalse(shows("Keyboard tile") || shows("Tap a text field"))
        repeat(order.lastIndex - order.indexOf("Use both screens")) { key(Key.ButtonB) }
        tap("Use this keyboard in every app")
        repeat(order.lastIndex - order.indexOf("Use both screens")) { key(Key.ButtonStart) }
        assertTrue(shows("Tap a text field"))
        repeat(order.lastIndex - order.indexOf("Use both screens")) { key(Key.ButtonB) }
        tap("Keyboard tile")
        repeat(order.lastIndex - order.indexOf("Use both screens")) { key(Key.ButtonStart) }
        assertTrue(shows("Keyboard and touchpad"))
        assertFalse(shows("Tap a text field"))
        assertFalse(runtime.swapStayApps.isNotEmpty())
    }

    @Test fun everyLayoutHoldsTheStarterTilesAndSkipBringsTheFreshPanelBack() {
        val runtime = PanelRuntime.get(ctx)
        listOf(TileOrder.KEY_ORDER, TileOrder.KEY_DISABLED).forEach(runtime.prefs::remove)
        show(initialStep = Step.CUSTOMIZE_TILES)
        val fresh = runtime.getTileOrderState()
        val starter = fi.voima.thor.ui.setup.STARTER_TILE_KEYS
        assertEquals(starter, fresh.enabledKeys())
        for (preset in PanelPreset.entries) {
            tap(preset.title)
            assertEquals(starter, TileOrder.pages(runtime.getTileOrderState(), starter, runtime.layout.value.perPage).flatten())
        }
        key(Key.ButtonY)
        assertEquals(PanelLayout(), runtime.layout.value)
        assertEquals(fresh, runtime.getTileOrderState())
    }

    @Test fun walkingARerunChangesNothingOnACustomisedPanel() {
        val runtime = PanelRuntime.get(ctx)
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = true) }
        val custom = PanelLayout(columns = 5, toggleNames = false)
        runtime.setLayout(custom)
        runtime.placeTile(runtime.getTileOrderState().order.first(), 3)
        val tiles = runtime.getTileOrderState()
        fun config() = AppConfigBackup.exportJson(ctx)
        val before = config()
        show(exit = {})
        order.forEach { key(Key.ButtonStart) }
        assertTrue(finished)
        assertEquals("a backup is the same as before", before, config())
        assertEquals(custom, runtime.layout.value)
        assertEquals(tiles, runtime.getTileOrderState())
    }

    @Test fun customizeTilesDualScreenReplacesFullScreenWithoutPeekingFooter() {
        show(dualScreenOverride = true, initialStep = Step.CUSTOMIZE_TILES)
        assertStep("Your panel")
        rule.onAllNodesWithText("Edit panel").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertTrue(shows("Layouts"))
        assertTrue(shows("Add to the panel"))
        assertTrue(shows("Done"))
        assertFalse(shows("Back"))
        assertFalse(shows("Skip"))
        assertFalse(shows("Continue"))
        rule.onAllNodesWithText("Done").onFirst().performClick()
        settle()
        assertStep("Your panel")
        assertTrue(shows("Skip"))
    }
}
