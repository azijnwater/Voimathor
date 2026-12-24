package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AynButtonMachineTest {
    private var state = AynButtonState()

    private fun down(at: Long, setup: AynButtonSetup = AynButtonSetup(), longPress: Boolean = false) =
        step(AynButtonMachine.onKeyEvent(state, down = true, longPress = longPress, nowMs = at, setup = setup))

    private fun up(at: Long, setup: AynButtonSetup = AynButtonSetup()) =
        step(AynButtonMachine.onKeyEvent(state, down = false, longPress = false, nowMs = at, setup = setup))

    private fun waitOver(at: Long, setup: AynButtonSetup) = step(AynButtonMachine.onWaitOver(state, at, setup))

    private fun step(r: AynButtonResult): AynButtonAction {
        state = r.nextState
        return r.action
    }

    @Test fun aPressTogglesThePanelAtOnceAndAtMostEvery200Ms() {
        assertEquals(AynButtonAction.NO_OP, down(1000))
        assertEquals(AynButtonAction.PRESS, up(1050))
        assertEquals(AynButtonAction.NO_OP, up(1249))
        assertEquals(AynButtonAction.PRESS, up(1250))
    }

    @Test fun aHoldRunsOnceAndItsReleaseIsNoPress() {
        down(2000)
        assertEquals(AynButtonAction.HOLD, down(2500, longPress = true))
        assertEquals(AynButtonAction.NO_OP, down(2550, longPress = true))
        assertEquals(AynButtonAction.NO_OP, up(2600, AynButtonSetup(bottomScreenBlanked = true)))
        assertEquals(AynButtonAction.WAKE_BOTTOM_SCREEN, up(3000, AynButtonSetup(bottomScreenBlanked = true)))
    }

    @Test fun aHoldThatDoesNothingStillIsNoPress() {
        val setup = AynButtonSetup(hold = false)
        assertEquals(AynButtonAction.NO_OP, down(3000, setup, longPress = true))
        assertEquals(AynButtonAction.NO_OP, up(3100, setup))
    }

    @Test fun aPressWakesTheBottomScreenEvenWhenItDoesNotOpenThePanel() {
        assertEquals(AynButtonAction.WAKE_BOTTOM_SCREEN, up(6000, AynButtonSetup(press = false, bottomScreenBlanked = true)))
        assertEquals(AynButtonAction.NO_OP, up(7000, AynButtonSetup(press = false)))
    }

    @Test fun nothingWhileTheStockPanelHasTheButton() {
        assertEquals(AynButtonAction.IGNORE, up(5000, AynButtonSetup(stockHasButton = true)))
        assertEquals(AynButtonState(), state)
    }

    @Test fun twoQuickPressesRunTheDoublePressInsteadOfThePanel() {
        val setup = AynButtonSetup(doublePress = true)
        down(1000, setup)
        assertEquals(AynButtonAction.WAIT, up(1080, setup))
        assertEquals(AynButtonAction.DOUBLE_PRESS, down(1200, setup))
        // The timer of the first press, and the release of the second.
        assertEquals(AynButtonAction.NO_OP, waitOver(1330, setup))
        assertEquals(AynButtonAction.NO_OP, up(1340, setup))
        // The next press starts over.
        down(1500, setup)
        assertEquals(AynButtonAction.WAIT, up(1560, setup))
    }

    @Test fun onePressStillOpensThePanelWithADoublePressSet() {
        val setup = AynButtonSetup(doublePress = true)
        down(1000, setup)
        assertEquals(AynButtonAction.WAIT, up(1080, setup))
        assertEquals("the same release, reported twice", AynButtonAction.NO_OP, up(1085, setup))
        assertEquals(AynButtonAction.PRESS, waitOver(1330, setup))
        assertEquals(AynButtonAction.NO_OP, down(1331, setup))
        assertEquals(AynButtonAction.WAIT, up(1400, setup))
    }

    @Test fun onePressWithADoublePressSetWakesTheBottomScreen() {
        val setup = AynButtonSetup(doublePress = true, bottomScreenBlanked = true)
        up(1000, setup)
        assertEquals(AynButtonAction.WAKE_BOTTOM_SCREEN, waitOver(1250, setup))
    }

    @Test fun aPressAControllerShortcutUsesDoesNothingElse() {
        val setup = AynButtonSetup(doublePress = true)
        down(1000, setup)
        state = AynButtonMachine.claim(state)
        assertEquals(AynButtonAction.NO_OP, up(1700, setup))
        // The shortcut can be known before the press is reported.
        state = AynButtonMachine.claim(state)
        assertEquals(AynButtonAction.NO_OP, down(3000, setup))
        assertEquals(AynButtonAction.NO_OP, up(3080, setup))
        down(4000, setup)
        assertEquals(AynButtonAction.WAIT, up(4080, setup))
    }
}
