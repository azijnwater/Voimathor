package fi.voima.thor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnLogTest {
    @Test fun keepsOnlyTheAppsOwnUidAndDropsTheUidColumn() {
        val own = "12-18 00:23:56.258 10127 12138 12140 W PanelOverlayHost: type 2021 refused"
        assertEquals("12-18 00:23:56.258 12138 12140 W PanelOverlayHost: type 2021 refused", OwnLog.keep(own, 10127))
        assertEquals(
            "12-18 00:23:56.258 12138 12140 E Updater: failed",
            OwnLog.keep("12-18 00:23:56.258 u0_a127 12138 12140 E Updater: failed", 10127),
        )
        assertNull(OwnLog.keep("12-18 00:23:56.258 10200 900 900 W OtherApp: hello", 10127))
        assertNull(OwnLog.keep("12-18 00:23:56.258  1000 900 900 W system_server: hi", 10127))
        assertNull(OwnLog.keep("--------- beginning of main", 10127))
    }

    @Test fun scrubsWhatItKeeps() {
        val line = "12-18 00:23:56.258 10127 12138 12138 W Wifi: joined 10.0.0.12 as me@example.org"
        assertEquals("12-18 00:23:56.258 12138 12138 W Wifi: joined <ip> as <email>", OwnLog.keep(line, 10127))
    }
}
