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

    /** Firmware that may not report a hold, so the service asks when one is due. */
    private val counts = AynButtonSetup(countsHolds = true)

    private fun holdDue(since: Long, stillDown: Boolean = true, setup: AynButtonSetup = counts) =
        step(AynButtonMachine.onHoldDue(state, since, stillDown, setup))

    @Test fun aButtonThatStaysDownIsAHoldWithoutAReport() {
        down(1000, counts)
        assertEquals(1000L, state.downSinceMs)
        assertEquals(AynButtonAction.HOLD, holdDue(1000))
        assertEquals(null, state.downSinceMs)
        assertEquals(AynButtonAction.NO_OP, up(2000, counts))
        down(3000, counts)
        assertEquals("the next press is a press again", AynButtonAction.PRESS, up(3080, counts))
    }

    @Test fun aReportedHoldAndACountedOneActOnce() {
        down(1000, counts)
        assertEquals(AynButtonAction.HOLD, down(1400, counts, longPress = true))
        assertEquals(AynButtonAction.NO_OP, holdDue(1000))
        assertEquals(AynButtonAction.NO_OP, up(1600, counts))

        down(3000, counts)
        assertEquals(AynButtonAction.HOLD, holdDue(3000))
        assertEquals("the report comes late", AynButtonAction.NO_OP, down(3600, counts, longPress = true))
        assertEquals(AynButtonAction.NO_OP, up(3700, counts))
    }

    @Test fun aReleaseThatIsReportedLateIsStillAPress() {
        down(1000, counts)
        assertEquals(AynButtonAction.NO_OP, holdDue(1000, stillDown = false))
        assertEquals(AynButtonAction.PRESS, up(4000, counts))
    }

    @Test fun anAnswerAboutAnEarlierPressIsNoHold() {
        down(1000, counts)
        up(1080, counts)
        assertEquals(AynButtonAction.NO_OP, holdDue(1000))
        down(1500, counts)
        assertEquals(AynButtonAction.NO_OP, holdDue(1000))
        assertEquals("the press that is down still counts", AynButtonAction.HOLD, holdDue(1500))
    }

    @Test fun repeatedReportsOfOnePressKeepItsStart() {
        down(1000, counts)
        down(1450, counts)
        assertEquals(1000L, state.downSinceMs)
    }

    @Test fun aCountedHoldLeavesPressTwiceAndShortcutsAlone() {
        val setup = counts.copy(doublePress = true)
        down(1000, setup)
        assertEquals(AynButtonAction.WAIT, up(1080, setup))
        assertEquals(AynButtonAction.DOUBLE_PRESS, down(1200, setup))
        assertEquals("the second press already acted", null, state.downSinceMs)
        up(2500, setup)

        down(3000, setup)
        state = AynButtonMachine.claim(state)
        assertEquals(AynButtonAction.NO_OP, holdDue(3000, setup = setup))
        assertEquals(AynButtonAction.NO_OP, up(4000, setup))
    }

    @Test fun aCountedHoldThatDoesNothingStillIsNoPress() {
        val setup = counts.copy(hold = false)
        down(1000, setup)
        assertEquals(AynButtonAction.NO_OP, holdDue(1000, setup = setup))
        assertEquals(AynButtonAction.NO_OP, up(2000, setup))
    }

    @Test fun holdsAreCountedOnlyOnFirmwareOlderThanTheOnesThatReportThem() {
        down(1000)
        assertEquals(null, state.downSinceMs)
        assertEquals(true, AynButtonMachine.countsHolds("Thor_V1.0.0.293_20251121_000958_user"))
        assertEquals(false, AynButtonMachine.countsHolds("Thor_V1.0.0.377_20260206_165408_user"))
        assertEquals(false, AynButtonMachine.countsHolds("Thor_V1.0.0.492_20261211_194829_user"))
        assertEquals(false, AynButtonMachine.countsHolds("TKQ1.231222.001"))
    }
}
