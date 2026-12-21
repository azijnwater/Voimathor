package fi.voima.thor

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.DirectBootOnboarding
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.setup.AccessStep
import fi.voima.thor.ui.setup.SetupWizard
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The setup wizard walked the way a controller user walks it: D-pad, A, B and Y, plus dual-screen companion lifecycle. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class SetupWizardUiTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private var started = false
    private var finished = false

    @Before fun setUp() {
        ctx.getSharedPreferences(VoimaSettings.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        VoimaSettings.resetForTest()
        ReplaySettings.resetForTest()
        DirectBootOnboarding.setDone(ctx, false)
        val runtime = PanelRuntime.get(ctx)
        runtime.setTileEditMode(false)
        runtime.setSetupCompanion(SetupCompanionState(active = false))
        runtime.onRequestShowForSetupPreview = null
        runtime.onRequestHideAfterSetupPreview = null
        runtime.setLayout(PanelLayout())
        runtime.themeId = PanelThemeId.DEFAULT
        runtime.panelStyle = PanelStyle.AYN
        runtime.screenshotTargetMode = ScreenshotTarget.ASK.value
        runtime.oledPixelShift = true
        runtime.oledIdleAutoDim = false
        runtime.resetTileOrder()
        VoimaPower.of(ctx).setFanMode(null)
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = false) }
    }

    /** The wizard writes process-wide singletons that outlive the test; leave them as other tests expect. */
    @After fun tearDown() {
        ReplaySettings.get(ctx).update { fi.voima.thor.replay.ReplayPrefs() }
        ReplaySettings.resetForTest()
        DirectBootOnboarding.setDone(ctx, false)
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = false) }
        VoimaPower.of(ctx).setFanMode(null)
        val runtime = PanelRuntime.get(ctx)
        runtime.setTileEditMode(false)
        runtime.setSetupCompanion(SetupCompanionState(active = false))
        runtime.onRequestShowForSetupPreview = null
        runtime.onRequestHideAfterSetupPreview = null
        runtime.setLayout(PanelLayout())
        runtime.themeId = PanelThemeId.DEFAULT
        runtime.panelStyle = PanelStyle.AYN
        runtime.screenshotTargetMode = ScreenshotTarget.ASK.value
        runtime.oledPixelShift = true
        runtime.oledIdleAutoDim = false
        runtime.resetTileOrder()
    }

    private fun show(
        granted: Boolean = true,
        exit: (() -> Unit)? = null,
        dualScreenOverride: Boolean? = false,
    ) {
        // Pages poll or animate continuously, so the clock is stepped by hand.
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                SetupWizard(
                    VoimaCore.get(LocalContext.current),
                    readAccess = { Grant.entries.associateWith { granted } },
                    start = { started = true },
                    exit = exit,
                    dualScreenOverride = dualScreenOverride,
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

    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun assertStep(title: String) = assertTrue("expected the $title step", shows(title))

    private val order = listOf(
        "Welcome to Voimathor",
        "Permissions",
        "Your bottom panel",
        "Pick a look",
        "Your panel tiles",
        "Fan & cooling",
        "Replay & screenshots",
        "Sleep & lid",
        "You're all set!",
    )

    @Test fun aFirstRunCannotBeLeft() {
        show()
        assertFalse(shows("Exit setup"))
    }

    @Test fun aRerunIsLeftWithExitSetupOrBOnItsFirstStep() {
        var exits = 0
        show(exit = { exits++ })
        key(Key.DirectionCenter) // Welcome -> Access
        rule.onAllNodesWithText("Exit setup").onFirst().performClick()
        settle()
        assertEquals(1, exits)
        assertFalse(finished)
        assertFalse(started)
        // B goes back a step, then, on the first step, leaves.
        key(Key.ButtonB)
        assertStep("Welcome to Voimathor")
        key(Key.ButtonB)
        assertEquals(2, exits)
    }

    @Test fun aAloneWalksThroughAndTurnsTheOffersOn() {
        show()
        order.forEachIndexed { i, title ->
            assertStep(title)
            assertTrue("expected progress ${i + 1} of ${order.size}", shows("${i + 1} of ${order.size}"))
            key(Key.DirectionCenter)
        }
        assertTrue(finished)
        assertTrue(started)
        assertTrue(VoimaCore.get(ctx).settings.value.onboardingDone)
        assertTrue(DirectBootOnboarding.isDone(ctx))
        // Default Auto fan profile is selected on Cooling & quiet.
        assertEquals(FanMode.AUTO, VoimaPower.of(ctx).state.value.settings.fanMode)
        // A on an offer takes it.
        assertTrue(ReplaySettings.get(ctx).value.enabled)
        val sleep = VoimaSleep.settings(ctx).value
        assertTrue(sleep.enabled)
        assertTrue(sleep.wifiOff && sleep.bluetoothOff && sleep.locationOff)
        assertTrue(sleep.batterySaverOn && sleep.deepDoze)
        assertFalse(sleep.pauseGame)
    }

    @Test fun controllerCanChooseDarkAndContinueFromWelcome() {
        show()
        key(Key.DirectionUp)
        rule.onAllNodesWithText("Follow system").onFirst().assertIsFocused()
        key(Key.DirectionLeft)
        key(Key.DirectionCenter)
        assertEquals(AppTheme.DARK, VoimaCore.get(ctx).settings.value.appTheme)
        key(Key.DirectionDown)
        key(Key.DirectionCenter)
        assertStep("Permissions")
        assertEquals(AppTheme.DARK, VoimaCore.get(ctx).settings.value.appTheme)
    }

    @Test fun welcomeThemeIsIndependentOfThePanelAndExitRestoresIt() {
        val settings = VoimaCore.get(ctx).settings
        val panel = PanelRuntime.get(ctx).themeId
        show(exit = {})
        for (theme in listOf(AppTheme.LIGHT, AppTheme.SYSTEM, AppTheme.DARK)) {
            rule.onAllNodesWithText(theme.label).onFirst().performClick()
            settle()
            assertEquals(theme, settings.value.appTheme)
            assertEquals(panel, PanelRuntime.get(ctx).themeId)
        }
        key(Key.ButtonB)
        assertEquals(AppTheme.SYSTEM, settings.value.appTheme)
    }

    @Test fun sleepChoicesAreSavedOnContinueAndSkipLeavesThemAlone() {
        show()
        repeat(order.indexOf("Sleep & lid")) { key(Key.DirectionCenter) }
        fun tap(label: String) {
            rule.onAllNodesWithText(label).onFirst().performClick()
            settle()
        }
        tap("Deep Doze")
        tap("Pause the game")
        tap("Turn off Bluetooth")
        tap("Turn on sleep")
        val saved = VoimaSleep.settings(ctx).value
        assertTrue(saved.enabled && saved.pauseGame && saved.batterySaverOn)
        assertFalse(saved.deepDoze || saved.bluetoothOff)
        key(Key.ButtonB)
        tap("Deep Doze")
        key(Key.ButtonY)
        assertEquals(saved, VoimaSleep.settings(ctx).value)
    }

    @Test fun controllerCanOptOutOfDeepDozeAndOptIntoPausing() {
        show()
        repeat(order.indexOf("Sleep & lid")) { key(Key.DirectionCenter) }
        key(Key.DirectionUp)
        rule.onAllNodesWithText("Pause the game").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        key(Key.DirectionUp)
        rule.onAllNodesWithText("Deep Doze").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        key(Key.DirectionDown)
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
        show()
        repeat(order.indexOf("Sleep & lid") + 1) { key(Key.DirectionCenter) }
        assertStep("You're all set!")
        assertEquals(saved, VoimaSleep.settings(ctx).value)
    }

    @Test fun skippingWithTheDpadLeavesEverythingAsItWas() {
        show()
        key(Key.DirectionCenter) // Welcome -> Access
        key(Key.DirectionCenter) // Access -> Meet your bottom panel
        // Meet your panel (skippable)
        assertStep("Your bottom panel")
        key(Key.DirectionLeft)
        rule.onAllNodesWithText("Skip").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        // Pick a look (skippable)
        assertStep("Pick a look")
        key(Key.DirectionLeft)
        rule.onAllNodesWithText("Skip").onFirst().assertIsFocused()
        key(Key.DirectionCenter)
        listOf("Your panel tiles", "Fan & cooling", "Replay & screenshots", "Sleep & lid").forEach { title ->
            assertStep(title)
            key(Key.DirectionLeft)
            rule.onAllNodesWithText("Skip").onFirst().assertIsFocused()
            key(Key.DirectionCenter)
        }
        assertStep("You're all set!")
        assertFalse(ReplaySettings.get(ctx).value.enabled)
        // Skip leaves the suggested sleep settings unsaved.
        val sleep = VoimaSleep.settings(ctx).value
        assertFalse(sleep.enabled)
        assertFalse(sleep.wifiOff || sleep.bluetoothOff || sleep.deepDoze || sleep.batterySaverOn)
        key(Key.DirectionCenter)
        assertTrue(finished)
    }

    @Test fun yAlsoSkipsAndBGoesBack() {
        show()
        key(Key.DirectionCenter) // -> Access
        key(Key.DirectionCenter) // -> Meet your bottom panel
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
    }

    @Test fun skipUndoesPanelThemeChanges() {
        val runtime = PanelRuntime.get(ctx)
        show()
        key(Key.DirectionCenter) // Welcome -> Access
        key(Key.DirectionCenter) // Access -> Meet your panel
        key(Key.DirectionCenter) // Meet your panel -> Pick a look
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
        assertStep("Your panel tiles")
        assertEquals(PanelThemeId.DEFAULT, runtime.themeId)
        assertEquals(styleBefore, runtime.panelStyle)
    }

    @Test fun pickLookLeavesWallpaperAndDimmingInAppearanceAndExitRestoresTheme() {
        val runtime = PanelRuntime.get(ctx)
        runtime.oledIdleAutoDim = true
        var exits = 0
        show(exit = { exits++ })
        repeat(order.indexOf("Pick a look")) { key(Key.DirectionCenter) }
        assertFalse(shows("Dim when idle"))
        assertFalse(shows("Panel photo"))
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
        show()
        repeat(order.indexOf("Replay & screenshots")) { key(Key.DirectionCenter) }
        assertStep("Replay & screenshots")
        rule.onAllNodesWithText("Screenshot captures").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        rule.onAllNodesWithText("Both screens").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(ScreenshotTarget.BOTH.value, runtime.screenshotTargetMode)
        key(Key.ButtonY)
        assertStep("Sleep & lid")
        assertEquals(ScreenshotTarget.ASK.value, runtime.screenshotTargetMode)
    }

    @Test fun decliningReplayKeepsTheScreenshotChoiceAndStaysOffWhenGoingBack() {
        show(dualScreenOverride = true)
        repeat(order.indexOf("Replay & screenshots")) { key(Key.DirectionCenter) }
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
        assertStep("Sleep & lid")
        assertFalse(ReplaySettings.get(ctx).value.enabled)
        assertEquals(ScreenshotTarget.BOTH.value, runtime.screenshotTargetMode)
        key(Key.ButtonB)
        assertStep("Replay & screenshots")
        assertFalse(runtime.setupCompanion.value.replayEnabled)
    }

    @Test fun replayStepExplainsAskShortcutAndTemporaryStorageAndSkipRestoresBoth() {
        show(dualScreenOverride = true)
        repeat(order.indexOf("Replay & screenshots")) { key(Key.DirectionCenter) }
        val runtime = PanelRuntime.get(ctx)
        val beforeTarget = runtime.screenshotTargetMode
        assertTrue(rule.onAllNodesWithText("temporary storage", substring = true).fetchSemanticsNodes().isNotEmpty())

        rule.onAllNodesWithText("Screenshot captures").onFirst().performClick()
        settle()
        rule.onAllNodesWithText("Ask every time").onFirst().performClick()
        settle()
        assertTrue(shows("The controller shortcut captures the top screen."))

        key(Key.ButtonY)
        assertStep("Sleep & lid")
        assertEquals(beforeTarget, runtime.screenshotTargetMode)
        assertFalse(ReplaySettings.get(ctx).value.enabled)
    }

    @Test fun finishReflectsTheStockPanelAndHiddenFpsCard() {
        show()
        repeat(order.indexOf("Your bottom panel")) { key(Key.DirectionCenter) }
        rule.onAllNodesWithText("Use Voimathor for the AYN button").onFirst().performClick()
        settle()
        PanelRuntime.get(ctx).setLayout(PanelLayout(fpsCard = false))
        repeat(order.lastIndex - order.indexOf("Your bottom panel")) { key(Key.DirectionCenter) }
        assertStep("You're all set!")
        assertTrue(shows("Open the stock panel"))
        assertFalse(shows("Hold AYN"))
        assertFalse(shows("Tap FPS card"))
    }

    @Test fun voimaReactsAsRequiredPermissionsAreGranted() {
        val grants = mutableStateOf(mapOf(Grant.PSERVER to true))
        rule.setContent { VoimaTheme { AccessStep(grants.value) {} } }
        assertTrue(shows("Need a hand? Grant all includes usage access and nearby devices."))
        grants.value = grants.value + (Grant.OVERLAY to true)
        assertTrue(shows("Thanks! Grant all includes usage access and nearby devices."))
        grants.value = Grant.entries.associateWith { it != Grant.OVERLAY }
        assertTrue(shows("Almost there! Grant all includes usage access and nearby devices."))
        grants.value = Grant.entries.associateWith { true }
        assertTrue(shows("All good! Ready when you are."))
    }

    @Test fun accessHoldsTheWayUntilGranted() {
        show(granted = false)
        assertStep("Welcome to Voimathor")
        key(Key.DirectionCenter) // -> Access
        assertStep("Permissions")
        assertTrue(shows("Allow the required permissions to continue"))
        // A is unavailable, so focus starts in the access list; pressing A there does not leave the step.
        key(Key.DirectionCenter)
        assertStep("Permissions")
    }

    @Test fun controllerReachesBothPermissionColumnsAndTheTileEditor() {
        show(dualScreenOverride = true)
        key(Key.DirectionCenter)
        key(Key.DirectionUp)
        rule.onAllNodesWithText("Modify system settings").onFirst().assertIsFocused()
        repeat(3) { key(Key.DirectionUp) }
        rule.onAllNodesWithText("Notifications").onFirst().assertIsFocused()
        key(Key.DirectionLeft)
        rule.onAllNodesWithText("Root access").onFirst().assertIsFocused()
        key(Key.DirectionDown)
        rule.onAllNodesWithText("Display over other apps").onFirst().assertIsFocused()
        key(Key.ButtonB)
        repeat(order.indexOf("Your panel tiles")) { key(Key.DirectionCenter) }
        key(Key.DirectionUp)
        rule.onAllNodesWithText("Add or remove tiles").onFirst().assertIsFocused()
    }

    @Test fun anotherPowerAppLeavesCoolingOut() {
        val pkg = android.content.pm.PackageInfo().apply {
            packageName = Conflict.POWER.pkg
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = Conflict.POWER.pkg; enabled = true }
        }
        org.robolectric.Shadows.shadowOf(ctx.packageManager).installPackage(pkg)
        show()
        repeat(order.indexOf("Fan & cooling")) { key(Key.DirectionCenter) }
        assertStep("Instant replay")
        assertFalse(shows("Fan & cooling"))
    }

    @Test fun lightsAreLeftOutWhereTheyAreNotSupported() {
        assertFalse(fi.voima.thor.lights.VoimaLights.of(ctx).state.value.supported)
        show()
        repeat(order.indexOf("Fan & cooling")) { key(Key.DirectionCenter) }
        assertStep("Fan & cooling")
        key(Key.DirectionCenter) // -> Instant replay (no Lights)
        assertStep("Instant replay")
        assertFalse(shows("Stick lights"))
    }

    @Test fun onAThorLightsFollowCooling() {
        fi.voima.thor.lights.LightsUiFakes.install(ctx, started = false, manage = false, setupDone = false)
        try {
            show()
            assertTrue(shows("1 of 10"))
            repeat(order.indexOf("Fan & cooling")) { key(Key.DirectionCenter) }
            assertStep("Fan & cooling")
            key(Key.DirectionCenter) // -> Stick lights
            assertStep("Stick lights")
            key(Key.DirectionCenter) // -> Instant replay
            assertStep("Instant replay")
        } finally {
            fi.voima.thor.lights.LightsUiFakes.uninstall()
        }
    }

    @Test fun dualScreenCompanionDrivesDisplay4AcrossStepsAndClearsOnAccessAndExit() {
        val runtime = PanelRuntime.get(ctx)
        var showCalls = 0
        var hideCalls = 0
        runtime.onRequestShowForSetupPreview = {
            showCalls++
            true
        }
        runtime.onRequestHideAfterSetupPreview = { hideCalls++ }
        var exits = 0

        show(exit = { exits++ }, dualScreenOverride = true)
        // Step 1 (Welcome): Display 4 opens with WELCOME seal companion.
        assertTrue(runtime.setupPreviewActive.value)
        assertEquals(SetupCompanionKind.WELCOME, runtime.setupCompanion.value.kind)
        assertEquals(1, showCalls)

        // Step 2 (Access): Display 4 clears so Android permission dialogs are unobstructed.
        key(Key.DirectionCenter)
        assertStep("Permissions")
        assertFalse(runtime.setupPreviewActive.value)
        assertFalse(runtime.setupCompanion.value.active)
        assertEquals(1, hideCalls)

        // Step 3 (Meet your panel): Display 4 opens live 1:1 panel.
        key(Key.DirectionCenter)
        assertStep("Your bottom panel")
        assertTrue(runtime.setupPreviewActive.value)
        assertEquals(SetupCompanionKind.LIVE_PANEL, runtime.setupCompanion.value.kind)
        assertEquals(2, showCalls)

        // Step 4 (Pick a look): stays LIVE_PANEL and theme pick updates runtime immediately.
        key(Key.DirectionCenter)
        assertStep("Pick a look")
        assertTrue(shows("Which one suits me?"))
        assertEquals(SetupCompanionKind.LIVE_PANEL, runtime.setupCompanion.value.kind)
        rule.onAllNodesWithText("Voimathor").onLast().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(PanelThemeId.VOIMATHOR, runtime.themeId)
        assertTrue(shows("Voimathor! How do I look?"))

        key(Key.DirectionCenter)
        assertStep("Your panel tiles")
        assertEquals(SetupCompanionKind.LIVE_PANEL, runtime.setupCompanion.value.kind)

        key(Key.DirectionCenter)
        assertStep("Fan & cooling")
        assertEquals(SetupCompanionKind.LIVE_PANEL, runtime.setupCompanion.value.kind)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(fi.voima.thor.panel.host.PowerPanelContract.delegate != null)

        // Exit setup cleanly tears down Display 4 companion.
        rule.onAllNodesWithText("Exit setup").onFirst().performClick()
        settle()
        assertEquals(1, exits)
        assertFalse(runtime.setupPreviewActive.value)
        assertFalse(runtime.setupCompanion.value.active)
        assertEquals(2, hideCalls)
    }

    @Test fun freshFirstRunSeedsStarterTilesWhileRerunPreservesCustomLayout() {
        val runtime = PanelRuntime.get(ctx)
        val core = VoimaCore.get(ctx)
        runtime.prefs.remove(TileOrder.KEY_ORDER)
        runtime.prefs.remove(TileOrder.KEY_DISABLED)
        assertTrue(fi.voima.thor.ui.setup.seedStarterTilesIfFresh(core, runtime))
        val seeded = runtime.getTileOrderState()
        assertEquals(fi.voima.thor.ui.setup.STARTER_TILE_KEYS, seeded.enabledKeys())

        // Rerun with onboardingDone = true must leave user's customized layout untouched.
        core.settings.update { it.copy(onboardingDone = true) }
        val first = seeded.order.first()
        runtime.placeTile(first, 3)
        val custom = runtime.getTileOrderState()
        assertFalse(fi.voima.thor.ui.setup.seedStarterTilesIfFresh(core, runtime))
        assertEquals(custom, runtime.getTileOrderState())
    }

    @Test fun customizeTilesStepOpensLiveEditorAndSkipRestoresEdits() {
        val runtime = PanelRuntime.get(ctx)
        val tiles = runtime.getTileOrderState()
        val layout = runtime.layout.value
        show()
        repeat(order.indexOf("Your panel tiles")) { key(Key.DirectionCenter) }
        assertStep("Your panel tiles")
        rule.onAllNodesWithText("Add or remove tiles").onFirst().performSemanticsAction(SemanticsActions.OnClick)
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
        assertStep("Fan & cooling")
        assertEquals(tiles, runtime.getTileOrderState())
        assertEquals(layout, runtime.layout.value)
    }

    @Test fun customizeTilesDualScreenReplacesFullScreenWithoutPeekingFooter() {
        show(dualScreenOverride = true)
        repeat(order.indexOf("Your panel tiles")) { key(Key.DirectionCenter) }
        assertStep("Your panel tiles")
        rule.onAllNodesWithText("Add or remove tiles").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertTrue(shows("Tiles"))
        assertTrue(shows("Grid"))
        assertTrue(shows("Done"))
        assertFalse(shows("Back"))
        assertFalse(shows("Skip"))
        assertFalse(shows("Continue"))
        rule.onAllNodesWithText("Done").onFirst().performClick()
        settle()
        assertStep("Your panel tiles")
        assertTrue(shows("Skip"))
    }

    @Test fun runtimeSetupPreviewOnlyHidesOverlayIfSetupOpenedIt() {
        val runtime = PanelRuntime.get(ctx)
        var hideCalls = 0
        var wasAlreadyOpen = true
        runtime.onRequestShowForSetupPreview = { !wasAlreadyOpen }
        runtime.onRequestHideAfterSetupPreview = { hideCalls++ }

        // Already open -> exiting setup preview leaves panel open.
        runtime.setSetupPreviewMode(true)
        assertTrue(runtime.setupPreviewActive.value)
        runtime.setSetupPreviewMode(false)
        assertFalse(runtime.setupPreviewActive.value)
        assertEquals(0, hideCalls)

        // Was hidden -> exiting setup preview hides panel.
        wasAlreadyOpen = false
        runtime.setSetupPreviewMode(true)
        assertTrue(runtime.setupPreviewActive.value)
        runtime.setSetupPreviewMode(false)
        assertFalse(runtime.setupPreviewActive.value)
        assertEquals(1, hideCalls)
    }
}
