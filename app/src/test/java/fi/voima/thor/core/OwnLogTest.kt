package fi.voima.thor.core

import org.junit.Assert.assertEquals
import org.junit.Test

class OwnLogTest {
    @Test fun keepsOnlyTheAppsOwnUidAndDropsTheUidColumn() {
        val lines = OwnLog.Recent(10127)
        lines.add("12-18 00:23:56.258 10127 12138 12140 W PanelOverlayHost: type 2021 refused")
        lines.add("12-18 00:23:56.258 u0_a127 12138 12140 E Updater: failed")
        lines.add("12-18 00:23:56.258 10200 900 900 W OtherApp: hello")
        lines.add("12-18 00:23:56.258  1000 900 900 W system_server: hi")
        lines.add("--------- beginning of main")
        assertEquals(
            listOf(
                "12-18 00:23:56.258 12138 12140 W PanelOverlayHost: type 2021 refused",
                "12-18 00:23:56.258 12138 12140 E Updater: failed",
            ),
            lines.scrubbed(),
        )
    }

    @Test fun scrubsOnlyTheRecentWindowOfMatchingLinesInOrder() {
        val lines = OwnLog.Recent(10127)
        repeat(OwnLog.MAX_LINES + 7) { i ->
            lines.add("12-18 00:23:56.258 10127 12138 12138 W Wifi: $i joined 10.0.0.12 as me@example.org")
            lines.add("12-18 00:23:56.258 10200 900 900 W OtherApp: hello")
        }
        assertEquals(
            List(OwnLog.MAX_LINES) { "12-18 00:23:56.258 12138 12138 W Wifi: ${it + 7} joined <ip> as <email>" },
            lines.scrubbed(),
        )
    }

    @Test fun anAppWhoseIconCannotBeReadIsNotNamed() {
        val lines = OwnLog.Recent(10127)
        lines.add("12-18 00:23:56.258 10127 1 1 W PackageManager: Failure retrieving icon 0x7f010001 in package com.example.secret")
        assertEquals("12-18 00:23:56.258 1 1 W PackageManager: Failure retrieving icon 0x7f010001 in package <app>", lines.scrubbed().single())
    }

    @Test fun anAddressAcrossTheLineLimitDoesNotLeakItsFirstHalf() {
        val lines = OwnLog.Recent(10127)
        val prefix = "12-18 00:23:56.258 12138 12138 W Mail: "
        val padding = "x".repeat(294 - prefix.length)
        lines.add("12-18 00:23:56.258 10127 12138 12138 W Mail: $padding private@example.org")
        assertEquals("$prefix$padding", lines.scrubbed().single())
    }
}
