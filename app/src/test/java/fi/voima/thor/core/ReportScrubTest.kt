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

    @Test fun masksOtherAppsWhereAndroidNamesThem() {
        assertEquals("Failure retrieving resources for <app>: Resource ID #0x0", scrub("Failure retrieving resources for com.example.secret: Resource ID #0x0"))
        assertEquals("Failure retrieving text 0x7f1 in package <app>", scrub("Failure retrieving text 0x7f1 in package com.example.secret"))
        assertEquals("Package <app> does not belong to 10127", scrub("Package com.example.secret does not belong to 10127"))
        assertEquals(
            "android.content.pm.PackageManager\$NameNotFoundException: <app>",
            scrub("android.content.pm.PackageManager\$NameNotFoundException: com.example.secret"),
        )
        assertEquals("ComponentInfo{<app>}", scrub("ComponentInfo{com.example.secret/com.example.secret.MainActivity}"))
        assertEquals(
            "Permission Denial: starting Intent { act=android.intent.action.MAIN pkg=<app> cmp=<app> } from ProcessRecord{1a2b 4321:<app>}",
            scrub(
                "Permission Denial: starting Intent { act=android.intent.action.MAIN pkg=com.example.secret cmp=com.example.secret/.Main\$Inner }" +
                    " from ProcessRecord{1a2b 4321:com.example.secret/u0a200}",
            ),
        )
        assertEquals("act=<app> dat=x", scrub("act=com.example.secret.OPEN dat=x"))
    }

    @Test fun masksOtherAppsInTheirOwnFoldersAndUris() {
        assertEquals("add /data/app/~~a1B2==/<app>-c3D4==/base.apk", scrub("add /data/app/~~a1B2==/com.example.secret-c3D4==/base.apk"))
        assertEquals("add /data/app/<app>-1/base.apk", scrub("add /data/app/com.example.secret-1/base.apk"))
        assertEquals("open /data/user/0/<app>/files/a", scrub("open /data/user/0/com.example.secret/files/a"))
        assertEquals("open /data/data/<app>/files/a", scrub("open /data/data/com.example.secret/files/a"))
        assertEquals("art content://<app>/<path>", scrub("art content://com.example.secret.art/album/12"))
        assertEquals("icon android.resource://<app>/<path>", scrub("icon android.resource://com.example.secret/2131"))
    }

    @Test fun keepsVoimathorAndroidAndClassNames() {
        for (line in listOf(
            "Failure retrieving icon 0x7f in package fi.voima.thor",
            "ComponentInfo{fi.voima.thor.debug/fi.voima.thor.MainActivity}",
            "open /data/user/0/fi.voima.thor/files/crashes.txt",
            "cmp=com.android.settings/.Settings",
            "  at com.example.lib.Reader.read(Reader.kt:12)",
            "java.lang.IllegalStateException: no value",
            "https://api.github.com/repos",
        )) assertEquals(line, scrub(line))
        assertEquals("in package <app>", scrub("in package fi.voima.thorough"))
    }

    @Test fun masksAWholeFileNameWithAQuoteOrACommaInIt() {
        assertEquals(
            "java.io.FileNotFoundException: <path>: open failed: ENOENT (No such file or directory)",
            scrub("java.io.FileNotFoundException: /storage/emulated/0/Download/Anna's trip, Bob (2).pdf: open failed: ENOENT (No such file or directory)"),
        )
        assertEquals("open <path>: ENOENT", scrub("open /sdcard/Download/x, Anna.txt: ENOENT"))
        assertEquals("read '<path>' failed", scrub("read '/sdcard/DCIM/Anna's cat.jpg' failed"))
        assertEquals("copy /sdcard/Movies/Voimathor/a.mp4 to <path>: EACCES", scrub("copy /sdcard/Movies/Voimathor/a.mp4 to /sdcard/Download/x, Anna.txt: EACCES"))
        assertEquals("open /sdcard/Movies/Voimathor/a.mp4: ENOENT", scrub("open /sdcard/Movies/Voimathor/a.mp4: ENOENT"))
    }

    @Test fun masksPathsOnEveryKindOfCard() {
        assertEquals("card <path>", scrub("card /storage/01D5ABCD12345678/Roms/zelda.iso"))
        assertEquals("card <path>", scrub("card /storage/0a1b2c3d-1111-2222-3333-444455556666/Roms/zelda.iso"))
        assertEquals("card <path>", scrub("card /mnt/media_rw/1A2B-3C4D/Roms/zelda.iso"))
        assertEquals("card <path>", scrub("card /mnt/user/0/emulated/0/Download/zelda.iso"))
    }

    @Test fun masksNetworkAndAccountNames() {
        assertEquals("SSID: <network>, BSSID: <mac>, RSSI: -50", scrub("SSID: \"Anna's home, 5G\", BSSID: a4:5e:60:c2:11:9f, RSSI: -50"))
        assertEquals("ssid=<network> up", scrub("ssid=AnnasHome up"))
        assertEquals("Account {<account>, type=com.android.x}", scrub("Account {name=Anna Doe, type=com.android.x}"))
    }

    @Test fun leavesOrdinaryLogLinesAlone() {
        val line = "12-18 00:23:56.258 12138 12138 W PanelOverlayHost: Panel overlay: type 2021 refused; falling back to TYPE_APPLICATION_OVERLAY (2038)"
        assertEquals(line, scrub(line))
    }
}
