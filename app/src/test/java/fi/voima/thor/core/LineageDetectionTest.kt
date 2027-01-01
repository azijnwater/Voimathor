package fi.voima.thor.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LineageDetectionTest {
    @Test fun requiresMatchingDeviceAndLineageFlavor() {
        assertTrue(Thor.isLineageDevice("Thor", "QCS8550", "odin2thor", "lineage_odin2thor-userdebug"))
        assertFalse(Thor.isLineageDevice("Thor", "QCS8550", "odin2thor", "stock-user"))
        assertFalse(Thor.isLineageDevice("Thor", "QCS8550", "odin2thor", null))
        assertFalse(Thor.isLineageDevice("Thor", "QCS8550", "odin2thor", "  "))
        assertFalse(Thor.isLineageDevice("AYN Thor", "QCS8550", "odin2thor", "24.0"))
        assertFalse(Thor.isLineageDevice("Thor", "SM8250", "odin2thor", "24.0"))
        assertFalse(Thor.isLineageDevice("Thor", "QCS8550", "other", "24.0"))
    }
}
