package fi.voima.thor.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a choice sets off in the places of setup. */
class DoingsTest {
    @Test fun aChoiceCallsTheVisitor() {
        val sea = Doings(SetupScene.SUNSET)
        sea.pick(6f)
        assertEquals(6f, sea.came)
    }

    @Test fun aSecondChoiceLeavesTheJumpAlone() {
        val sea = Doings(SetupScene.SUNSET)
        sea.pick(6f)
        sea.pick(7f)
        assertEquals(6f, sea.came)
        sea.pick(9.5f)
        assertEquals(9.5f, sea.came)
    }

    @Test fun fishKeepTheWayTheyDarted() {
        val deep = Doings(SetupScene.UNDERWATER)
        deep.pick(5f)
        deep.pick(6f)
        assertEquals(1, deep.times)
        deep.pick(9f)
        assertEquals(2, deep.times)
    }
}
