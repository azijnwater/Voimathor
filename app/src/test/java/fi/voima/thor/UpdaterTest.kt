package fi.voima.thor

import android.content.pm.Signature
import fi.voima.thor.update.Release
import fi.voima.thor.update.ReleaseApk
import fi.voima.thor.update.TopApp
import fi.voima.thor.update.UpdateAction
import fi.voima.thor.update.UpdateFailure
import fi.voima.thor.update.UpdateProblem
import fi.voima.thor.update.UpdateState
import fi.voima.thor.update.Updater
import fi.voima.thor.update.Version
import fi.voima.thor.update.checkDue
import fi.voima.thor.update.installNow
import fi.voima.thor.update.parseRelease
import fi.voima.thor.update.row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The updater's rules: versions, GitHub's release JSON, when to install, and what the Updates row says. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UpdaterTest {
    @Test fun versionsParseFromTagsAndCompareNumerically() {
        assertEquals(Version(1, 2, 3), Version.parse("v1.2.3"))
        assertEquals(Version(0, 10, 0), Version.parse("0.10.0"))
        assertTrue(Version.parse("v0.10.0")!! > Version.parse("v0.9.9")!!)
        assertTrue(Version.parse("v1.0.0")!! > Version.parse("v0.99.99")!!)
        assertEquals(0, Version(1, 2, 3).compareTo(Version.parse("v1.2.3")!!))
        listOf("", "v1.2", "1.2.3-beta", "latest", "v1.2.3.4", "v1000.0.0").forEach { assertNull(it, Version.parse(it)) }
    }

    @Test fun versionCodeOfThisBuildFollowsItsVersion() {
        val v = Version.parse(BuildConfig.VERSION_NAME)!!
        assertEquals(v.major * 1_000_000 + v.minor * 1_000 + v.patch, BuildConfig.VERSION_CODE)
    }

    @Test fun realReleaseJsonPicksTheApkAndItsDigest() {
        // GitHub's /releases/latest for a public Android app (2026-11), trimmed. An .idsig comes before the APK.
        val json = javaClass.classLoader!!.getResource("github-release-latest.json").readText()
        val r = parseRelease(json)
        assertEquals(Version(1, 7, 5), r.version)
        assertEquals("app-arm64-v8a-fdroid-release.apk", r.apk.name)
        assertEquals(34089646L, r.apk.size)
        assertEquals("908750298d14ad3a3c5b026f6a6c058ad96b28cf597b29adc983cf1e08d397f9", r.apk.sha256)
        assertTrue(r.apk.apiUrl.startsWith("https://api.github.com/repos/") && "/releases/assets/" in r.apk.apiUrl)
    }

    @Test fun releaseWithoutDigestOrApkOrVersionTag() {
        fun json(tag: String, assets: String) = """{"tag_name":"$tag","assets":[$assets]}"""
        val apk = """{"name":"Voimathor-0.2.0.apk","size":10,"state":"uploaded","digest":null,"url":"https://api.github.com/x"}"""
        assertNull(parseRelease(json("v0.2.0", apk)).apk.sha256)
        assertEquals(UpdateProblem.BAD_RELEASE, assertThrows(UpdateFailure::class.java) { parseRelease(json("v0.2.0", "")) }.problem)
        assertEquals(UpdateProblem.BAD_RELEASE, assertThrows(UpdateFailure::class.java) { parseRelease(json("nightly", apk)) }.problem)
        // An upload still in progress is not used.
        val partial = apk.replace("\"uploaded\"", "\"open\"")
        assertEquals(UpdateProblem.BAD_RELEASE, assertThrows(UpdateFailure::class.java) { parseRelease(json("v0.2.0", partial)) }.problem)
    }

    @Test fun scheduleInstallsOnlyWhenNothingIsPlaying() {
        fun auto(screenOn: Boolean = true, window: Boolean = false, top: TopApp = TopApp.None, autoUpdate: Boolean = true) =
            installNow(byUser = false, autoUpdate = autoUpdate, screenOn = screenOn, appWindowOpen = window, top = top)
        assertTrue(auto())
        assertFalse("a game on the top screen", auto(top = TopApp.Open("org.dolphinemu.dolphinemu")))
        assertFalse("root not answering: can't tell", auto(top = TopApp.Unknown))
        assertFalse("asleep", auto(screenOn = false))
        assertFalse("Voimathor's window open", auto(window = true))
        assertFalse("auto-update off", auto(autoUpdate = false))
        // Pressing Install always installs.
        assertTrue(installNow(byUser = true, autoUpdate = false, screenOn = false, appWindowOpen = true, top = TopApp.Open("x")))
    }

    @Test fun checkIsDueDailyAndAfterAClockJump() {
        val day = Updater.CHECK_INTERVAL_MS
        assertTrue(checkDue(nowMs = 5 * day, lastCheckMs = 0))
        assertFalse(checkDue(nowMs = 5 * day, lastCheckMs = 5 * day - 1000))
        assertTrue(checkDue(nowMs = 5 * day, lastCheckMs = 4 * day))
        assertTrue("clock moved back", checkDue(nowMs = day, lastCheckMs = 3 * day))
    }

    @Test fun rowSaysWhatIsHappeningAndOffersTheNextStep() {
        val r = Release(Version(0, 2, 0), ReleaseApk("Voimathor-0.2.0.apk", 200, null, "u"))
        assertEquals("Up to date" to UpdateAction.CHECK, UpdateState.UpToDate.row().let { it.title to it.action })
        assertEquals("Version 0.2.0 available" to UpdateAction.UPDATE, UpdateState.Available(r).row().let { it.title to it.action })
        assertEquals("50%", UpdateState.Downloading(r, 100).row().progress)
        assertNull(UpdateState.Downloading(r, 100).row().action)
        assertEquals("Version 0.2.0 ready" to UpdateAction.INSTALL, UpdateState.Ready(r).row().let { it.title to it.action })
        assertNull(UpdateState.UpToDate.row().detail)
        val failed = UpdateState.Failed(UpdateProblem.OFFLINE, "GitHub answered 500.").row()
        assertEquals("Can't reach GitHub", failed.title)
        assertEquals("GitHub answered 500. ${UpdateProblem.OFFLINE.fix}", failed.detail)
        assertEquals(UpdateAction.CHECK, failed.action)
        // A debug build offers no step at all.
        assertNull(UpdateState.Off.row().action)
    }

    @Test fun sameKeyIncludesRotationHistory() {
        val old = Signature(byteArrayOf(1, 2, 3))
        val new = Signature(byteArrayOf(4, 5, 6))
        assertTrue(Updater.signedBySameKey(listOf(old), listOf(old)))
        assertFalse(Updater.signedBySameKey(listOf(old), listOf(new)))
        // A release signed with a rotated key carries the old one in its history.
        assertTrue(Updater.signedBySameKey(listOf(old), listOf(new, old)))
        assertFalse(Updater.signedBySameKey(emptyList(), listOf(old)))
    }
}
