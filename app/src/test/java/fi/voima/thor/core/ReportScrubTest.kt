package fi.voima.thor.core

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReportScrubTest {
    private fun scrub(s: String) = ReportScrub.scrub(s)

    @Test fun diagnosticsKeepCountersAndOmitTheExceptionMessage() {
        assertEquals("elapsed 123456789", ReportScrub.diagnostics { "elapsed 123456789" })
        assertEquals("Diagnostics failed: IllegalStateException", ReportScrub.diagnostics { error("account me@example.org") })
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun cancelledDiagnosticsDoNotProduceClipboardText() {
        ReportScrub.diagnostics { throw java.util.concurrent.CancellationException() }
    }

    @Test fun masksWhatAContentUriPointsAtButKeepsItsProvider() {
        assertEquals(
            "Permission Denial: writing content://com.android.externalstorage.documents/<path> requires grant",
            scrub("Permission Denial: writing content://com.android.externalstorage.documents/tree/primary%3AJane%20Doe/document/primary%3AJane%20Doe requires grant"),
        )
        assertEquals("open 'content://media/<path>' failed", scrub("open 'content://media/external/video/media/1234' failed"))
    }

    @Test fun masksEmailAddresses() {
        assertEquals("signed in as <email> today", scrub("signed in as jane.doe+thor@example.co.uk today"))
    }

    @Test fun masksIpv4ButNotVersionsOrClockTimes() {
        assertEquals("connect to <ip>:5555 failed", scrub("connect to 192.168.1.23:5555 failed"))
        assertEquals("firmware 1.0.0.377 at 12:03:44.120", scrub("firmware 1.0.0.377 at 12:03:44.120"))
    }

    @Test fun masksIpv6() {
        assertEquals("route <ip> up", scrub("route fe80::1c2b:3aff:fe4d:5e6f up"))
        assertEquals("peer <ip>", scrub("peer 2001:0db8:85a3:0000:0000:8a2e:0370:7334"))
        assertEquals("addr <ip>", scrub("addr ::1"))
        assertEquals("Foo::bar and Bad::face stay", scrub("Foo::bar and Bad::face stay"))
    }

    @Test fun masksMacAddresses() {
        assertEquals("bssid <mac> and <mac>", scrub("bssid a4:5e:60:c2:11:9f and A4-5E-60-C2-11-9F"))
    }

    @Test fun masksLongDigitRunsOnly() {
        assertEquals("call <number>, serial <number>, pid 12138", scrub("call 0612345678, serial 9876543210123, pid 12138"))
        assertEquals("code 12345678", scrub("code 12345678"))
    }

    @Test fun masksSharedStoragePathsExceptVoimathorsOwnFolders() {
        assertEquals("open <path>: ENOENT", scrub("open /storage/emulated/0/Download/My Holiday.pdf: ENOENT"))
        assertEquals("read '<path>' failed", scrub("read '/sdcard/DCIM/IMG_0001.jpg' failed"))
        assertEquals("card (<path>)", scrub("card (/storage/1A2B-3C4D/Roms/zelda.iso)"))
        assertEquals(
            "saved /storage/emulated/0/Movies/Voimathor/clip_1.mp4 and /sdcard/Pictures/Screenshots/shot.png",
            scrub("saved /storage/emulated/0/Movies/Voimathor/clip_1.mp4 and /sdcard/Pictures/Screenshots/shot.png"),
        )
        assertEquals("not ours <path>", scrub("not ours /sdcard/Movies/VoimathorX/a.mp4"))
        assertEquals("copy /sdcard/Movies/Voimathor/a.mp4 to <path>", scrub("copy /sdcard/Movies/Voimathor/a.mp4 to /sdcard/Download/x y.txt"))
    }

    @Test fun leavesOrdinaryLogLinesAlone() {
        val line = "12-18 00:23:56.258 12138 12138 W PanelOverlayHost: Panel overlay: type 2021 refused; falling back to TYPE_APPLICATION_OVERLAY (2038)"
        assertEquals(line, scrub(line))
    }
}
