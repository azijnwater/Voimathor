package fi.voima.thor

import android.content.Context
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Conflict
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The setup wizard walked the way a controller user walks it: D-pad, A, B and Y only. */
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
        PanelRuntime.get(ctx).setLayout(PanelLayout())
        PanelRuntime.get(ctx).resetTileOrder()
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = false) }
    }

    /** The wizard writes process-wide singletons that outlive the test; leave them as other tests expect. */
    @After fun tearDown() {
        ReplaySettings.get(ctx).update { fi.voima.thor.replay.ReplayPrefs() }
        ReplaySettings.resetForTest()
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = false) }
        PanelRuntime.get(ctx).setLayout(PanelLayout())
        PanelRuntime.get(ctx).resetTileOrder()
    }

    private fun show(granted: Boolean = true) {
        // Pages poll the device for as long as they show and never idle, so the clock is stepped by hand.
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                SetupWizard(
                    VoimaCore.get(LocalContext.current),
                    readAccess = { Grant.entries.associateWith { granted } },
                    start = { started = true },
                ) { finished = true }
            }
        }
        settle()
    }

    private fun settle() {
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(200)
    }

    private fun key(k: Key) {
        rule.onNode(isFocused()).performKeyInput { pressKey(k) }
        settle()
    }

    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun assertStep(title: String) = assertTrue("expected the $title step", shows(title))

    private val order = listOf(
        "Welcome to Voimathor", "Give Voimathor access", "Power mode", "Fan", "Bottom screen panel", "Panel tiles",
        "Instant replay", "Sleep", "Updates", "You are set",
    )

    @Test fun aAloneWalksThroughAndTurnsTheOffersOn() {
        show()
        order.forEach { title ->
            assertStep(title)
            key(Key.DirectionCenter)
        }
        assertTrue(finished)
        assertTrue(started)
        assertTrue(VoimaCore.get(ctx).settings.value.onboardingDone)
        // A on an offer takes it.
        assertTrue(ReplaySettings.get(ctx).value.enabled)
        val sleep = VoimaSleep.settings(ctx).value
        assertTrue(sleep.enabled)
        assertTrue(sleep.wifiOff && sleep.bluetoothOff)
    }

    @Test fun skippingWithTheDpadLeavesEverythingAsItWas() {
        show()
        key(Key.DirectionCenter) // Get started
        key(Key.DirectionCenter) // Access
        // From A, Left reaches Skip; A on it skips. Every step from Power to Updates.
        order.subList(2, order.size - 1).forEach { title ->
            assertStep(title)
            key(Key.DirectionLeft)
            rule.onAllNodesWithText("Skip").onFirst().assertIsFocused()
            key(Key.DirectionCenter)
        }
        assertStep("You are set")
        assertEquals(order.size - 3, rule.onAllNodesWithText("Skipped").fetchSemanticsNodes().size)
        assertFalse(ReplaySettings.get(ctx).value.enabled)
        // Sleep ticked the radios for the offer; skipping put them back.
        val sleep = VoimaSleep.settings(ctx).value
        assertFalse(sleep.enabled)
        assertFalse(sleep.wifiOff || sleep.bluetoothOff)
        key(Key.DirectionCenter)
        assertTrue(finished)
    }

    @Test fun yAlsoSkipsAndBGoesBack() {
        show()
        key(Key.DirectionCenter)
        key(Key.DirectionCenter)
        assertStep("Power mode")
        key(Key.ButtonY)
        assertStep("Fan")
        key(Key.ButtonB)
        assertStep("Power mode")
        key(Key.ButtonB)
        assertStep("Give Voimathor access")
        key(Key.ButtonB)
        assertStep("Welcome to Voimathor")
        // Each step starts on its A button.
        rule.onAllNodesWithText("Get started").onFirst().assertIsFocused()
    }

    @Test fun skipUndoesWhatTheStepChanged() {
        show()
        repeat(4) { key(Key.DirectionCenter) } // Welcome, Access, Power, Fan
        assertStep("Bottom screen panel")
        // Up from the footer into the step's controls, to the panel size, then a bigger grid.
        repeat(8) { if (!focusedText("6 x 3") && !focusedText("4 x 2")) key(Key.DirectionUp) }
        repeat(3) { if (!focusedText("6 x 3")) key(Key.DirectionRight) }
        assertTrue("panel size chip reached by D-pad", focusedText("6 x 3"))
        key(Key.DirectionCenter)
        assertEquals(6, PanelRuntime.get(ctx).layout.value.shownColumns)
        key(Key.ButtonY)
        assertStep("Panel tiles")
        assertEquals(PanelLayout(), PanelRuntime.get(ctx).layout.value)
    }

    @Test fun accessHoldsTheWayUntilGranted() {
        show(granted = false)
        key(Key.DirectionCenter)
        assertStep("Give Voimathor access")
        assertTrue(shows("Grant the required access to continue"))
        // A is unavailable, so focus starts in the access list; pressing A there does not leave the step.
        key(Key.DirectionCenter)
        assertStep("Give Voimathor access")
    }

    @Test fun anotherPowerAppLeavesPowerAndFanOut() {
        // Power and Fan stay out while another power app would fight them.
        val pkg = android.content.pm.PackageInfo().apply {
            packageName = Conflict.POWER.pkg
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = Conflict.POWER.pkg; enabled = true }
        }
        org.robolectric.Shadows.shadowOf(ctx.packageManager).installPackage(pkg)
        show()
        key(Key.DirectionCenter)
        key(Key.DirectionCenter)
        assertStep("Bottom screen panel")
        assertFalse(shows("Power mode"))
    }

    @Test fun lightsAreLeftOutWhereTheyAreNotSupported() {
        // Off a Thor (Robolectric's device) the lights report unsupported: Fan leads straight to the panel.
        assertFalse(fi.voima.thor.lights.VoimaLights.of(ctx).state.value.supported)
        show()
        repeat(3) { key(Key.DirectionCenter) } // Welcome, Access, Power
        assertStep("Fan")
        key(Key.DirectionCenter)
        assertStep("Bottom screen panel")
        assertFalse(shows("Lights"))
    }

    @Test fun onAThorLightsFollowFan() {
        fi.voima.thor.lights.LightsUiFakes.install(ctx, started = false, manage = false, setupDone = false)
        try {
            show()
            repeat(4) { key(Key.DirectionCenter) } // Welcome, Access, Power, Fan
            assertStep("Lights")
            key(Key.DirectionCenter)
            assertStep("Bottom screen panel")
        } finally {
            fi.voima.thor.lights.LightsUiFakes.uninstall()
        }
    }

    private fun focusedText(text: String) =
        rule.onAllNodes(isFocused()).fetchSemanticsNodes().any { n ->
            n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.any { it.text == text } ||
                n.children.any { c -> c.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.any { it.text == text } }
        }
}
