package fi.voima.thor.core.helper

import fi.voima.thor.power.device.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceIoTest {
    private val device = FakeDevice()

    @Test fun aWriteWhoseModeAfterFailsFails() {
        device.chmodFails += "/sys/x"
        assertEquals(listOf(StepOutcome(false)), device.run(listOf(Step.Write("/sys/x", "1", "666", "644"))))
        assertEquals("1", device.fs.read("/sys/x"))
    }

    @Test fun aWriteWithItsModesInPlaceWorks() {
        assertEquals(listOf(StepOutcome(true)), device.run(listOf(Step.Write("/sys/x", "1", "666", "644"))))
        assertEquals("644", device.modes["/sys/x"])
    }
}
