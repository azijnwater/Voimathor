package fi.voima.thor

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import fi.voima.thor.core.BuiltFor
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.update.GitHubReleases
import fi.voima.thor.update.InstallResultReceiver
import fi.voima.thor.update.Release
import fi.voima.thor.update.ReleaseApk
import fi.voima.thor.update.TopApp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.update.ReleaseSource
import fi.voima.thor.update.UpdateAction
import fi.voima.thor.update.UpdateChannel
import fi.voima.thor.update.UpdateFailure
import fi.voima.thor.update.UpdateNotice
import fi.voima.thor.update.UpdateProblem
import fi.voima.thor.update.UpdateState
import fi.voima.thor.update.Updater
import fi.voima.thor.update.Version
import fi.voima.thor.update.checkDue
import fi.voima.thor.update.notifyNow
import fi.voima.thor.update.askFor
import fi.voima.thor.update.takesVersion
import fi.voima.thor.update.Snooze
import fi.voima.thor.update.StableRebuild
import fi.voima.thor.update.ApkFacts
import fi.voima.thor.update.UpdaterDevice
import fi.voima.thor.update.newestRelease
import fi.voima.thor.update.offer
import fi.voima.thor.update.parseRelease
import fi.voima.thor.update.releaseNotes
import fi.voima.thor.update.row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The updater's rules: versions, GitHub's release JSON, when to install, and what the Updates row says. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UpdaterTest {
    @get:Rule val builtFor = BuiltFor(ThorModel.THOR)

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

    private fun entry(tag: String, prerelease: Boolean = false, draft: Boolean = false) =
        """{"tag_name":"$tag","prerelease":$prerelease,"draft":$draft,"assets":[{"name":"Voimathor.apk","size":10,""" +
            """"state":"uploaded","digest":null,"url":"https://api.github.com/$tag"}]}"""

    private fun release(v: String, prerelease: Boolean = false) =
        Release(Version.parse(v)!!, ReleaseApk("Voimathor-$v.apk", 10, null, "u"), prerelease)

    @Test fun releaseListGivesTheHighestVersionSkippingDraftsAndOtherTags() {
        // Newest first, as GitHub lists them: a draft, an odd tag, nightlies around a full release.
        val list = "[" + listOf(
            entry("v1.0.5", draft = true), entry("latest-build", prerelease = true), entry("v1.0.3", prerelease = true),
            entry("v1.0.2", prerelease = true), entry("v1.0.0"), entry("v0.9.9", prerelease = true),
        ).joinToString(",") + "]"
        val newest = newestRelease(list)!!
        assertEquals(Version(1, 0, 3), newest.version)
        assertTrue(newest.prerelease)
        // The Thor Lite test published with a full release is not one the updater sees.
        val withLite = "[" + entry("v1.4.0") + "," + entry("lite-1.4.0", prerelease = true) + "," + entry("v1.3.4", prerelease = true) + "]"
        assertEquals("https://api.github.com/v1.4.0", newestRelease(withLite)!!.apk.apiUrl)
        assertNull(newestRelease("[" + entry("lite-1.4.0", prerelease = true) + "]"))
        // A full release published after the last nightly is the newest on Nightly too.
        val withStable = "[" + entry("v1.1.0") + "," + entry("v1.0.3", prerelease = true) + "]"
        assertEquals(Release(Version(1, 1, 0), ReleaseApk("Voimathor.apk", 10, null, "https://api.github.com/v1.1.0")), newestRelease(withStable))
        assertNull(newestRelease("[]"))
        assertNull(newestRelease("[" + entry("v2.0.0", draft = true) + "]"))
    }

    @Test fun stableTakesOnlyFullReleasesNightlyTakesBoth() {
        assertTrue(UpdateChannel.STABLE.takes(release("1.0.0")))
        assertFalse(UpdateChannel.STABLE.takes(release("1.0.1", prerelease = true)))
        assertTrue(UpdateChannel.NIGHTLY.takes(release("1.0.1", prerelease = true)))
        assertTrue(UpdateChannel.NIGHTLY.takes(release("1.0.0")))
        // Stored keys; anything unknown or missing is no choice, and the installed version's own kind decides.
        assertEquals(UpdateChannel.NIGHTLY, UpdateChannel.of("nightly"))
        assertNull(UpdateChannel.of(null))
        assertNull(UpdateChannel.of("beta"))
        assertEquals(UpdateChannel.STABLE, UpdateChannel.default(Version(1, 2, 0)))
        assertEquals(UpdateChannel.NIGHTLY, UpdateChannel.default(Version(1, 3, 5)))
        assertTrue(parseRelease(entry("v1.0.1", prerelease = true)).prerelease)
        assertFalse(parseRelease(entry("v1.0.0")).prerelease)
    }

    @Test fun neverOffersADowngrade() {
        val installed = Version(1, 0, 3)
        // On Stable with nightly 1.0.3 installed and 1.0.0 the newest full release: stay, and say why.
        val ahead = offer(installed, UpdateChannel.STABLE, release("1.0.0"))
        assertEquals(UpdateState.AheadOfStable(installed), ahead)
        assertEquals("On nightly 1.0.3", ahead.row().title)
        assertEquals("Stable updates resume with the next stable release above it.", ahead.row().detail)
        assertEquals(UpdateAction.CHECK, ahead.row().action)
        // The next full release above it is offered.
        assertEquals(UpdateState.Available(release("1.1.0")), offer(installed, UpdateChannel.STABLE, release("1.1.0")))
        assertEquals(UpdateState.UpToDate, offer(installed, UpdateChannel.STABLE, release("1.0.3")))
        // Nightly: the newest nightly if higher, otherwise up to date.
        assertEquals(UpdateState.Available(release("1.0.4", true)), offer(installed, UpdateChannel.NIGHTLY, release("1.0.4", true)))
        assertEquals(UpdateState.UpToDate, offer(installed, UpdateChannel.NIGHTLY, release("1.0.3", true)))
        assertEquals(UpdateState.UpToDate, offer(installed, UpdateChannel.NIGHTLY, release("1.0.0")))
        assertEquals(UpdateState.Failed(UpdateProblem.NO_RELEASE), offer(installed, UpdateChannel.STABLE, null))
    }

    @Test fun switchingChannelChecksAgainAtOnceAndIsStored() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        app.getSharedPreferences("voima_update", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val asked = mutableListOf<UpdateChannel>()
        val source = object : ReleaseSource {
            override fun newest(channel: UpdateChannel): Release {
                synchronized(asked) { asked += channel }
                return if (channel == UpdateChannel.NIGHTLY) release("99.0.1", true) else release("0.0.1")
            }
            override fun release(version: Version): Release? = null
            override fun download(apk: ReleaseApk, to: File, onProgress: (Long) -> Unit) = error("not downloading")
        }
        val updater = Updater(app, source, enabled = true, device = FakeDevice(null), installed = Version(1, 2, 0))
        assertEquals(UpdateChannel.STABLE, updater.channel.value)

        updater.setChannel(UpdateChannel.NIGHTLY)
        assertEquals(UpdateState.Available(release("99.0.1", true)), withTimeout(5_000) { updater.state.first { it is UpdateState.Available } })
        assertEquals(listOf(UpdateChannel.NIGHTLY), synchronized(asked) { asked.toList() })

        updater.setChannel(UpdateChannel.STABLE)
        val back = withTimeout(5_000) { updater.state.first { it !is UpdateState.Available && it != UpdateState.Checking } }
        assertEquals("installed ${updater.installed} is above Stable 0.0.1", UpdateState.AheadOfStable(updater.installed), back)
        assertEquals(listOf(UpdateChannel.NIGHTLY, UpdateChannel.STABLE), synchronized(asked) { asked.toList() })

        // Choosing the current channel again does not check. Checks go one at a time, so it would come before the next.
        updater.setChannel(UpdateChannel.STABLE)
        updater.setChannel(UpdateChannel.NIGHTLY)
        withTimeout(5_000) { updater.state.first { it is UpdateState.Available } }
        assertEquals(listOf(UpdateChannel.NIGHTLY, UpdateChannel.STABLE, UpdateChannel.NIGHTLY), synchronized(asked) { asked.toList() })
        // A new Updater reads the stored channel.
        assertEquals(UpdateChannel.NIGHTLY, Updater(app, source, enabled = false).channel.value)
    }

    @Test fun readyNotificationWaitsUntilNothingIsPlaying() {
        fun auto(screenOn: Boolean = true, window: Boolean = false, top: TopApp = TopApp.None, autoUpdate: Boolean = true) =
            notifyNow(autoUpdate = autoUpdate, screenOn = screenOn, appWindowOpen = window, top = top)
        assertTrue(auto())
        assertFalse("a game on the top screen", auto(top = TopApp.Open("org.dolphinemu.dolphinemu")))
        assertFalse("root not answering: can't tell", auto(top = TopApp.Unknown))
        assertFalse("asleep", auto(screenOn = false))
        assertFalse("Voimathor's window open: it asks there", auto(window = true))
        assertFalse("auto-update off", auto(autoUpdate = false))
    }

    @Test fun equalVersionCodeInstallsWhenTheVersionDiffersLowerNever() {
        // Nightly 1.0.2 (1000002) back to the stable rebuild 1.0.1 with the same code, and on to the nightly again.
        assertTrue(takesVersion(code = 1_000_002, name = "1.0.1", installedCode = 1_000_002, installedName = "1.0.2"))
        assertTrue(takesVersion(code = 1_000_002, name = "1.0.2", installedCode = 1_000_002, installedName = "1.0.1"))
        assertTrue(takesVersion(code = 1_000_003, name = "1.0.3", installedCode = 1_000_002, installedName = "1.0.1"))
        assertFalse("the same build again", takesVersion(code = 1_000_002, name = "1.0.2", installedCode = 1_000_002, installedName = "1.0.2"))
        assertFalse("a lower code", takesVersion(code = 1_000_001, name = "1.0.1", installedCode = 1_000_002, installedName = "1.0.2"))
        assertFalse("a lower code, newer name", takesVersion(code = 1_000_001, name = "1.0.3", installedCode = 1_000_002, installedName = "1.0.2"))
    }

    private fun nightly(v: String, rebuildOf: String?) = release(v, prerelease = true).copy(
        stableRebuild = rebuildOf?.let { StableRebuild(Version.parse(it)!!, ReleaseApk("Voimathor-$it-stable.apk", 10, null, "rebuild")) },
    )

    @Test fun backToStableOnlyWithARebuildOfTheNewestFullRelease() {
        val installed = Version(1, 0, 2)
        val stable = release("1.0.1").copy(notes = "Stable notes.")
        val swap = offer(installed, UpdateChannel.STABLE, stable, own = nightly("1.0.2", rebuildOf = "1.0.1"))
        val offered = (swap as UpdateState.Available).release
        assertTrue(offered.toStable)
        assertEquals(Version(1, 0, 1), offered.version)
        assertEquals("rebuild", offered.apk.apiUrl)
        assertEquals("Stable notes.", offered.notes)
        assertEquals("1.0.1-stable", offered.key)
        assertEquals(UpdateAction.SWITCH, swap.row().action)
        assertEquals("Back to Stable 1.0.1", swap.row().title)
        // No rebuild, a rebuild of another release, or no release for the nightly: stay, as before.
        assertEquals(UpdateState.AheadOfStable(installed), offer(installed, UpdateChannel.STABLE, stable, own = nightly("1.0.2", null)))
        assertEquals(UpdateState.AheadOfStable(installed), offer(installed, UpdateChannel.STABLE, stable, own = nightly("1.0.2", "1.0.0")))
        assertEquals(UpdateState.AheadOfStable(installed), offer(installed, UpdateChannel.STABLE, stable, own = null))
        // Its settings format differs: say when it can switch.
        val later = offer(installed, UpdateChannel.STABLE, stable, own = nightly("1.0.2", "1.0.1"), switchLater = true)
        assertEquals(UpdateState.SwitchLater(installed, Version(1, 0, 1)), later)
        assertEquals("On nightly 1.0.2", later.row().title)
        assertEquals("Stable 1.0.1 can't read this nightly's settings. Switch when the next stable is out.", later.row().detail)
        // Nightly never goes back.
        assertEquals(UpdateState.UpToDate, offer(installed, UpdateChannel.NIGHTLY, stable, own = nightly("1.0.2", "1.0.1")))
    }

    @Test fun asksAboutReadyReleasesAndWaysBackUnlessSnoozed() {
        val ready = UpdateState.Ready(release("1.0.2", true))
        assertEquals(release("1.0.2", true), askFor(ready, UpdateChannel.NIGHTLY, null, nowMs = 100))
        assertNull("a nightly after a switch to Stable", askFor(ready, UpdateChannel.STABLE, null, nowMs = 100))
        assertNull("snoozed", askFor(ready, UpdateChannel.NIGHTLY, Snooze("1.0.2", untilMs = 200), nowMs = 100))
        assertEquals("snooze over", release("1.0.2", true), askFor(ready, UpdateChannel.NIGHTLY, Snooze("1.0.2", untilMs = 200), nowMs = 200))
        assertEquals("snoozed another one", release("1.0.2", true), askFor(ready, UpdateChannel.NIGHTLY, Snooze("1.0.1", untilMs = 200), nowMs = 100))
        assertNull("an update not downloaded yet", askFor(UpdateState.Available(release("1.0.2")), UpdateChannel.STABLE, null, nowMs = 100))
        val back = release("1.0.1").copy(toStable = true)
        assertEquals("a way back, as soon as it is offered", back, askFor(UpdateState.Available(back), UpdateChannel.STABLE, null, nowMs = 100))
        assertNull(askFor(UpdateState.Available(back), UpdateChannel.STABLE, Snooze("1.0.1-stable", 200), nowMs = 100))
    }

    @Test fun aSnoozeFromAClockSetAheadDoesNotHold() {
        val day = Updater.CHECK_INTERVAL_MS
        val ready = UpdateState.Ready(release("1.0.2"))
        val setAhead = askFor(ready, UpdateChannel.STABLE, Snooze("1.0.2", untilMs = 365 * day), nowMs = day)
        assertEquals("the date was a year ahead at Later", release("1.0.2"), setAhead)
        val corrected = askFor(ready, UpdateChannel.STABLE, Snooze("1.0.2", untilMs = 2 * day), nowMs = day - 1000)
        assertNull("the clock went back a second after Later", corrected)
    }

    @Test fun releaseNotesShowWithoutFormattingMarks() {
        assertEquals("New\n- A tile\n\nFixes\n- See the guide", releaseNotes("**New**\r\n- A `tile`\r\n\r\n## Fixes\r\n- See [the guide](https://example.com/x)"))
    }

    @Test fun aFailedCheckSaysWhatToDoFirst() {
        val row = UpdateState.Failed(UpdateProblem.entries.first(), "Unable to resolve host").row()
        assertEquals("${UpdateProblem.entries.first().fix} Unable to resolve host.", row.detail)
        assertTrue(UpdateState.Failed(UpdateProblem.entries.first(), "无法连接。").row().detail!!.endsWith("无法连接。"))
    }

    @Test fun aWarningBoxShowsAsItsText() {
        assertEquals("Please update. The fan\n\nFixes\n- One", releaseNotes("> [!WARNING]\n> **Please update.** The fan\n\n**Fixes**\n- One"))
    }

    @Test fun releaseNotesAndTheStableRebuildParse() {
        val json = """{"tag_name":"v1.0.2","prerelease":true,"body":"- Faster fan\r\n- Calmer updates\r\n\r\n\r\n\r\nThanks","assets":[""" +
            """{"name":"Voimathor-1.0.1-stable.apk","size":20,"state":"uploaded","digest":"sha256:AB","url":"https://api.github.com/r"},""" +
            """{"name":"Voimathor-1.0.2.apk","size":10,"state":"uploaded","digest":null,"url":"https://api.github.com/n"}]}"""
        val r = parseRelease(json)
        assertEquals("the nightly's own APK, whatever the order", "Voimathor-1.0.2.apk", r.apk.name)
        assertEquals("- Faster fan\n- Calmer updates\n\nThanks", r.notes)
        assertEquals(StableRebuild(Version(1, 0, 1), ReleaseApk("Voimathor-1.0.1-stable.apk", 20, "ab", "https://api.github.com/r")), r.stableRebuild)
        assertFalse(r.toStable)
        // No body, or null: no notes. No rebuild: none.
        assertEquals("", parseRelease(entry("v1.0.0")).notes)
        assertNull(parseRelease(entry("v1.0.0")).stableRebuild)
        assertEquals("", parseRelease("""{"tag_name":"v1.0.0","body":null,"assets":[{"name":"a.apk","size":1,"url":"u"}]}""").notes)
        // A release with only a rebuild has no APK of its own.
        val onlyRebuild = """{"tag_name":"v1.0.2","assets":[{"name":"Voimathor-1.0.1-stable.apk","size":1,"url":"u"}]}"""
        assertEquals(UpdateProblem.BAD_RELEASE, assertThrows(UpdateFailure::class.java) { parseRelease(onlyRebuild) }.problem)
        // Very long notes are cut at a line.
        val long = parseRelease("""{"tag_name":"v1.0.0","body":"${"- line\\n".repeat(1000)}","assets":[{"name":"a.apk","size":1,"url":"u"}]}""").notes
        assertTrue(long.length <= 4002 && long.endsWith("- line\n…"))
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
        assertEquals("${UpdateProblem.OFFLINE.fix} GitHub answered 500.", failed.detail)
        assertEquals(UpdateAction.CHECK, failed.action)
        // A system message without a full stop still reads as its own sentence after the fix.
        assertEquals(
            "${UpdateProblem.OFFLINE.fix} No address associated with hostname.",
            UpdateState.Failed(UpdateProblem.OFFLINE, "No address associated with hostname").row().detail,
        )
        // A debug build offers no step at all.
        assertNull(UpdateState.Off.DEBUG.row().action)
    }

    @Test @Config(qualifiers = "zh-rCN") fun aRefusalByGitHubIsToldInTheLanguage() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                server.accept().use { client ->
                    val request = client.getInputStream().bufferedReader()
                    while (!request.readLine().isNullOrEmpty()) Unit
                    client.getOutputStream().write("HTTP/1.1 503 Busy\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
            val github = GitHubReleases("http://127.0.0.1:${server.localPort}", "owner/name", "test")
            val failure = assertThrows(UpdateFailure::class.java) { github.newest(UpdateChannel.STABLE) }
            assertEquals("a bug report stays English", "GitHub answered 503.", failure.detail)
            assertEquals("${failure.problem.fix} GitHub 返回了 503。", UpdateState.Failed(failure.problem, failure.detail).row().detail)
        }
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

    /** A device whose downloaded APK reads as [apk]; it records installs and whether a settings copy existed then. */
    private class FakeDevice(var apk: ApkFacts?, val backups: File? = null) : UpdaterDevice {
        val installs = mutableListOf<String>()
        var copiesAtInstall = -1
        var isScreenOn = true
        var topApp: TopApp = TopApp.None
        val topCalls = java.util.concurrent.atomic.AtomicInteger()
        override fun readApk(file: File) = apk
        override fun commit(file: File) {
            copiesAtInstall = backups?.listFiles()?.size ?: 0
            synchronized(installs) { installs += file.name }
        }
        override fun screenOn() = isScreenOn
        override fun top(): TopApp {
            topCalls.incrementAndGet()
            return topApp
        }
    }

    /** Stable is [stable]; Nightly is [nightly]; [own] is the installed version's release. Downloads write a few bytes. */
    private class FakeSource(val stable: Release?, val nightly: Release? = null, val own: Release? = null) : ReleaseSource {
        val downloads = mutableListOf<String>()
        val checks = java.util.concurrent.atomic.AtomicInteger()
        override fun newest(channel: UpdateChannel): Release? {
            checks.incrementAndGet()
            return if (channel == UpdateChannel.STABLE) stable else nightly
        }
        override fun release(version: Version) = own?.takeIf { it.version == version }
        override fun download(apk: ReleaseApk, to: File, onProgress: (Long) -> Unit) {
            synchronized(downloads) { downloads += apk.name }
            to.parentFile?.mkdirs()
            to.writeBytes(ByteArray(10))
        }
    }

    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    /** The player picked [channel], or nothing yet. */
    private fun freshPrefs(channel: UpdateChannel? = UpdateChannel.STABLE) =
        app.getSharedPreferences("voima_update", android.content.Context.MODE_PRIVATE).edit().clear().putString("channel", channel?.key).commit()

    private fun facts(name: String, code: Long = BuildConfig.VERSION_CODE.toLong(), format: Int? = BuildConfig.SETTINGS_FORMAT) =
        ApkFacts("fi.voima.thor", code, name, format, sameKey = true)

    private fun Updater.awaitState(test: (UpdateState) -> Boolean) = runBlocking { withTimeout(10_000) { state.first(test) } }

    private fun awaitTrue(what: String, test: () -> Boolean) =
        waitUntil(what, between = org.robolectric.shadows.ShadowLooper::idleMainLooper, done = test)

    // This build's version, from gradle.properties, and the one after it. Installed here as a nightly on Stable, with
    // 0.9.0 the newest full release.
    private val here = Version.parse(BuildConfig.VERSION_NAME)!!
    private val next = here.copy(patch = here.patch + 1).toString()
    private val stable090 = release("0.9.0").copy(notes = "Stable 0.9.0.")
    private val ownNightly = nightly("$here", rebuildOf = "0.9.0")

    @Test fun aNightlyInstalledByHandFollowsNightlyAndNeverAsksToGoBack() {
        freshPrefs(null)
        val device = FakeDevice(null)
        val nightly = here.copy(minor = here.minor or 1)
        val source = FakeSource(stable090, nightly = release("$nightly", true), own = nightly("$nightly", rebuildOf = "0.9.0"))
        // The same whether 1.2.0 or nothing was there before: neither saved a choice.
        assertEquals(UpdateChannel.STABLE, Updater(app, source, enabled = false, installed = Version(1, 2, 0)).channel.value)
        val updater = Updater(app, source, enabled = true, device = device, installed = nightly)
        assertEquals(UpdateChannel.NIGHTLY, updater.channel.value)
        updater.checkNow()
        assertEquals(UpdateState.UpToDate, updater.awaitState { it != UpdateState.Idle && it != UpdateState.Checking })
        assertNull(updater.waiting.value)
        assertEquals(emptyList<String>(), source.downloads)

        // Picking Stable offers the way back; Reset forgets that choice again.
        updater.setChannel(UpdateChannel.STABLE)
        updater.awaitState { it is UpdateState.Available }
        assertEquals(UpdateChannel.STABLE, updater.pickedChannel)
        updater.resetToDefaults()
        assertNull(updater.pickedChannel)
        assertEquals(UpdateChannel.NIGHTLY, updater.channel.value)
        updater.awaitState { it == UpdateState.UpToDate }
        awaitTrue("nothing asked") { updater.waiting.value == null }
        assertEquals(UpdateChannel.NIGHTLY, Updater(app, source, enabled = false, installed = nightly).channel.value)
    }

    /** Lets the updater install the full release [version] over [installed], and returns the copy that starts after it. */
    private fun installsFullRelease(version: String, installed: Version, own: Release? = null): Updater {
        val full = release(version)
        val device = FakeDevice(facts(version))
        val updater = Updater(app, FakeSource(stable = full, nightly = full, own = own), enabled = true, device = device, installed = installed)
        updater.checkNow()
        val offered = (updater.awaitState { it is UpdateState.Available } as UpdateState.Available).release
        runBlocking { updater.install(offered.key)!!.join() }
        assertEquals(listOf("${offered.key}.apk"), device.installs)
        return Updater(app, FakeSource(full), enabled = false, installed = full.version)
    }

    @Test fun aCopyOnNightlyStaysOnNightlyWhenItInstallsAFullRelease() {
        freshPrefs(null)
        val updated = installsFullRelease("98.2.0", installed = Version(98, 1, 2))
        assertEquals(UpdateChannel.NIGHTLY, updated.channel.value)

        // Reset goes back to the installed version's own kind.
        updated.resetToDefaults()
        assertNull(updated.pickedChannel)
        assertEquals(UpdateChannel.STABLE, updated.channel.value)
    }

    @Test fun aPlayerWhoPickedStableStaysOnStable() {
        freshPrefs(UpdateChannel.STABLE)
        assertEquals(UpdateChannel.STABLE, installsFullRelease("98.2.0", installed = Version(98, 1, 2)).channel.value)
        // Also over the way back.
        val back = installsFullRelease("0.9.0", installed = here, own = ownNightly)
        assertEquals(UpdateChannel.STABLE, back.channel.value)
    }

    @Test fun aCopyThatStartedOnAFullReleaseStaysOnStable() {
        freshPrefs(null)
        val updated = installsFullRelease("98.4.0", installed = Version(98, 2, 0))
        assertEquals(UpdateChannel.STABLE, updated.channel.value)
        // Nothing is stored, so a nightly installed by hand later still follows Nightly.
        assertNull(updated.pickedChannel)
        assertEquals(UpdateChannel.NIGHTLY, Updater(app, FakeSource(null), enabled = false, installed = Version(98, 5, 0)).channel.value)
    }

    @Test fun backToStableSavesASettingsCopyBeforeItInstalls() {
        freshPrefs()
        val backups = File(app.filesDir, "backups").apply { deleteRecursively() }
        val device = FakeDevice(facts("0.9.0"), backups)
        val updater = Updater(app, FakeSource(stable090, own = ownNightly), enabled = true, device = device)
        updater.checkNow()
        val offered = (updater.awaitState { it is UpdateState.Available } as UpdateState.Available).release
        assertTrue(offered.toStable)
        // A way back is asked about at once, before any download.
        awaitTrue("waiting") { updater.waiting.value == offered }

        updater.install(offered.key)
        awaitTrue("installed") { synchronized(device.installs) { device.installs.isNotEmpty() } }
        assertEquals(listOf("0.9.0-stable.apk"), device.installs)
        assertEquals(1, device.copiesAtInstall)
        assertTrue(backups.listFiles()!!.single().name.matches(Regex("""before-switch-\d{8}-\d{6}\.json""")))
        assertEquals(UpdateState.Installing(offered), updater.state.value)
    }

    @Test fun aDownloadedWayBackToStableOutlivesARestart() {
        val dir = File(app.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val names = listOf("0.9.0-stable.apk", "0.9.0.apk", "$here-stable.apk", "0.8.0-stable.apk.part")
        fun left(channel: UpdateChannel): Set<String> {
            freshPrefs(channel)
            names.forEach { File(dir, it).writeText("x") }
            val updater = Updater(app, FakeSource(null), enabled = true, device = FakeDevice(null))
            updater.start()
            updater.awaitState { it is UpdateState.Failed }
            return dir.list().orEmpty().toSet()
        }
        assertEquals(setOf("0.9.0-stable.apk"), left(UpdateChannel.STABLE))
        assertEquals(emptySet<String>(), left(UpdateChannel.NIGHTLY))
    }

    @Test fun backToStableWithAnotherSettingsFormatWaitsForTheNextStable() {
        freshPrefs()
        val device = FakeDevice(facts("0.9.0", format = BuildConfig.SETTINGS_FORMAT + 1))
        val source = FakeSource(stable090, own = ownNightly)
        val updater = Updater(app, source, enabled = true, device = device)
        updater.checkNow()
        val offered = updater.awaitState { it is UpdateState.Available } as UpdateState.Available
        updater.install(offered.release.key)
        assertEquals(UpdateState.SwitchLater(here, Version(0, 9, 0)), updater.awaitState { it is UpdateState.SwitchLater })
        assertEquals(emptyList<String>(), device.installs)
        awaitTrue("nothing waits") { updater.waiting.value == null }
        // The next check remembers it and downloads nothing.
        val checks = source.checks.get()
        updater.checkNow()
        awaitTrue("the next check") { source.checks.get() > checks }
        assertEquals(UpdateState.SwitchLater(here, Version(0, 9, 0)), updater.awaitState { it !is UpdateState.Checking })
        assertEquals(1, synchronized(source.downloads) { source.downloads.size })
    }

    @Test fun theLiteTestNeverChecksDownloadsOrInstalls() = neverUpdates(ThorModel.LITE, UpdateState.Off.LITE)

    /** A regular release has no profile for the Duo, so it must never come from here. */
    @Test fun theRetroidTestNeverChecksDownloadsOrInstalls() = neverUpdates(ThorModel.DUO, UpdateState.Off.TEST)

    private fun neverUpdates(model: ThorModel, off: UpdateState.Off) {
        freshPrefs()
        Thor.builtFor = model
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val source = object : ReleaseSource by FakeSource(release(next), nightly = release(next, true)) {
            override fun newest(channel: UpdateChannel): Release? = release(next).also { asked.incrementAndGet() }
        }
        val device = FakeDevice(facts(next))
        val updater = Updater(app, source, enabled = true, device = device)
        updater.start()
        updater.checkNow()
        updater.setChannel(UpdateChannel.NIGHTLY)
        updater.install(next)
        assertEquals(off, updater.state.value)
        assertEquals(0, asked.get())
        assertEquals(emptyList<String>(), device.installs)
        assertNull(updater.waiting.value)
    }

    @Test fun aLowerVersionCodeIsRefused() {
        freshPrefs()
        val device = FakeDevice(facts(next, code = BuildConfig.VERSION_CODE - 1L))
        val updater = Updater(app, FakeSource(release(next)), enabled = true, device = device)
        updater.checkNow()
        updater.awaitState { it is UpdateState.Available }
        updater.install(next)
        val failed = updater.awaitState { it is UpdateState.Failed } as UpdateState.Failed
        assertEquals(UpdateProblem.BAD_RELEASE, failed.problem)
        assertEquals(emptyList<String>(), device.installs)
    }

    @Test fun autoUpdatePostsTheReadyNotificationInsteadOfInstalling() {
        freshPrefs()
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(nm)
        nm.cancelAll()
        // From the stable rebuild (this version with the next nightly's code) to that nightly: the same code installs.
        val device = FakeDevice(facts(next))
        val nightlyNext = release(next, true).copy(notes = "Nightly notes.")
        val updater = Updater(app, FakeSource(stable = null, nightly = nightlyNext), enabled = true, device = device)
        updater.setChannel(UpdateChannel.NIGHTLY)
        updater.awaitState { it is UpdateState.Available }
        updater.start()
        updater.awaitState { it is UpdateState.Ready }
        awaitTrue("notified") { shadow.allNotifications.isNotEmpty() }
        val n = shadow.allNotifications.single()
        assertEquals("Voimathor $next is ready", n.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertEquals(listOf("Install", "Later"), n.actions.map { it.title.toString() })
        assertEquals(emptyList<String>(), device.installs)
        assertEquals(nightlyNext, updater.waiting.value)

        // Later: neither asks again today.
        updater.later(nightlyNext.key)
        awaitTrue("snoozed") { updater.waiting.value == null && shadow.allNotifications.isEmpty() }
        assertTrue(updater.state.value is UpdateState.Ready)
        assertEquals(emptyList<String>(), device.installs)

        // Install (the notification's or the window's) installs it.
        updater.install(next)
        awaitTrue("installed") { synchronized(device.installs) { device.installs.isNotEmpty() } }
        assertEquals(listOf("$next.apk"), device.installs)
    }

    @Test fun anOldInstallActionCannotInstallTheReleaseFoundAfterRestart() {
        freshPrefs()
        val newer = here.copy(patch = here.patch + 2).toString()
        val device = FakeDevice(facts(newer))
        val source = FakeSource(release(newer))
        val updater = Updater(app, source, enabled = true, device = device)
        UpdateNotice.post(app, release(next))
        runBlocking { updater.install(next)!!.join() }
        val notifications = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        assertTrue(notifications.allNotifications.isEmpty())
        assertEquals(emptyList<String>(), device.installs)
        assertEquals(emptyList<String>(), source.downloads)
        assertEquals(UpdateState.Available(release(newer)), updater.state.value)
        runBlocking { updater.install(newer)!!.join() }
        assertEquals(listOf("$newer.apk"), device.installs)
    }

    @Test fun aReadyDownloadStillNeedsConfirmationForThatRelease() {
        freshPrefs()
        val device = FakeDevice(facts(next))
        val updater = Updater(app, FakeSource(release(next)), enabled = true, device = device)
        updater.start()
        updater.awaitState { it is UpdateState.Ready }
        runBlocking { updater.install(release(next).copy(toStable = true).key)!!.join() }
        assertTrue(device.installs.isEmpty())
        assertEquals(UpdateState.Ready(release(next)), updater.state.value)
    }

    @Test fun replacingANotificationDoesNotRetargetItsActions() {
        val shadow = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        fun actionsFor(version: String): List<android.app.PendingIntent> {
            UpdateNotice.post(app, release(version))
            val notice = shadow.allNotifications.single()
            return notice.actions.map { it.actionIntent } + notice.deleteIntent
        }
        val original = actionsFor(here.toString())
        val replacement = actionsFor(next)
        original.zip(replacement).forEach { (old, new) ->
            assertFalse(old == new)
            assertEquals(here.toString(), org.robolectric.Shadows.shadowOf(old).savedIntent.identifier)
            assertEquals(next, org.robolectric.Shadows.shadowOf(new).savedIntent.identifier)
        }
    }

    /** Android keeps the notification when it ends the app, so Later can be the first thing a new process hears. */
    @Test fun laterOnANotificationFromAnEarlierProcessIsKept() {
        freshPrefs()
        val shadow = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        val ready = release(next)
        UpdateNotice.post(app, ready)
        val later = shadow.allNotifications.single().actions.single { it.title == "Later" }.actionIntent
        fi.voima.thor.update.UpdateNoticeReceiver().onReceive(app, org.robolectric.Shadows.shadowOf(later).savedIntent)

        val updater = Updater(app, FakeSource(stable = ready), enabled = true, device = FakeDevice(facts(next)))
        updater.start()
        updater.awaitState { it is UpdateState.Ready }
        timeToGoWrong(200)
        assertEquals(null, updater.waiting.value)
        assertTrue(shadow.allNotifications.isEmpty())
    }

    /** Android keeps the notification when it ends the app, so Install can be the first thing a new process hears. */
    @Test fun installWithoutANetworkKeepsTheNotificationFromAnEarlierProcess() {
        freshPrefs()
        val shadow = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        val source = object : ReleaseSource by FakeSource(null) {
            override fun newest(channel: UpdateChannel): Release? = throw UpdateFailure(UpdateProblem.OFFLINE)
        }
        val device = FakeDevice(facts(next))
        val updater = Updater(app, source, enabled = true, device = device)
        UpdateNotice.post(app, release(next))
        runBlocking { updater.install(next)!!.join() }
        assertEquals(UpdateState.Failed(UpdateProblem.OFFLINE), updater.state.value)
        assertEquals(emptyList<String>(), device.installs)
        assertEquals(1, shadow.allNotifications.size)
    }

    /** An update that is ready and notified, on a clock of its own. */
    private inner class Notified {
        private val nm = app.getSystemService(android.app.NotificationManager::class.java).apply { cancelAll() }
        private var clock = System.currentTimeMillis()
        private val updater = Updater(app, FakeSource(stable = release(next)), enabled = true, device = FakeDevice(facts(next)), now = { clock })
        val notifications get() = org.robolectric.Shadows.shadowOf(nm).allNotifications.size
        val waiting get() = updater.waiting.value

        init {
            runBlocking { updater.tick() }
            awaitTrue("notified") { notifications == 1 && waiting != null }
        }

        fun later() {
            updater.later(next)
            awaitTrue("snoozed") { notifications == 0 && waiting == null }
        }

        /** The first tick after Later has run out. The daily check came just before that, so it is not due. */
        fun aDayLater() {
            clock += Updater.CHECK_INTERVAL_MS + 60_000
            app.getSharedPreferences("voima_update", android.content.Context.MODE_PRIVATE).edit().putLong("lastCheck", clock - 120_000).commit()
            runBlocking { updater.tick() }
        }
    }

    @Test fun theWindowAsksAgainWhenLaterRunsOut() {
        freshPrefs()
        val update = Notified()
        update.later()
        update.aDayLater()
        awaitTrue("the window asks") { update.waiting == release(next) }
        assertEquals(1, update.notifications)
    }

    @Test fun theNotificationComesBackAfterEveryLater() {
        freshPrefs()
        val update = Notified()
        repeat(3) {
            update.later()
            update.aDayLater()
            awaitTrue("notified after Later ${it + 1}") { update.notifications == 1 }
        }
    }

    @Test fun readyReleaseEvictedFromCacheReDownloadsBeforeInstalling() {
        freshPrefs()
        val device = FakeDevice(facts(next))
        val source = FakeSource(stable = release(next))
        val updater = Updater(app, source, enabled = true, device = device)
        updater.start()
        updater.awaitState { it is UpdateState.Ready }
        assertEquals(1, synchronized(source.downloads) { source.downloads.size })

        // Simulate Android evicting the cached APK before the user taps Install.
        val cached = File(File(app.cacheDir, "updates"), "$next.apk")
        assertTrue(cached.delete())
        assertFalse(cached.exists())

        updater.install(next)
        awaitTrue("re-downloaded and installed") { synchronized(device.installs) { device.installs.isNotEmpty() } }
        assertEquals(2, synchronized(source.downloads) { source.downloads.size })
        assertEquals(listOf("$next.apk"), device.installs)
    }

    private fun pendingAction() = Intent()
        .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)

    @Test fun missingInstallerConfirmationClearsTheReopenRequestAndAllowsRetry() {
        val prefs = app.getSharedPreferences("voima_update", android.content.Context.MODE_PRIVATE)
        prefs.edit().putLong("reopenAfterInstall", System.currentTimeMillis()).commit()
        val installer = app.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        assertTrue(installer.getSessionInfo(id) != null)
        InstallResultReceiver().onReceive(app, pendingAction().putExtra(PackageInstaller.EXTRA_SESSION_ID, id))
        assertNull(installer.getSessionInfo(id))
        assertEquals(0L, prefs.getLong("reopenAfterInstall", 0L))
        assertEquals(UpdateAction.CHECK, Updater.get(app).state.value.row().action)
    }

    @Test fun unavailableInstallerConfirmationReportsFailureInsteadOfCrashing() {
        val result = pendingAction().putExtra(Intent.EXTRA_INTENT, Intent("confirm"))
        for (error in listOf(ActivityNotFoundException(), SecurityException())) {
            val context = object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) = throw error
            }
            InstallResultReceiver().onReceive(context, result)
            assertEquals(UpdateProblem.INSTALL_FAILED, (Updater.get(app).state.value as UpdateState.Failed).problem)
        }
    }

    @Test fun availableInstallerConfirmationOpensInANewTask() {
        val updater = Updater.get(app)
        val before = updater.state.value
        val result = pendingAction().putExtra(Intent.EXTRA_INTENT, Intent("confirm"))
        var opened: Intent? = null
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { opened = intent }
        }
        InstallResultReceiver().onReceive(context, result)
        assertEquals("confirm", opened?.action)
        assertTrue(opened!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(before, updater.state.value)
    }

    @Test fun installFailedClearsStaleReopenTimestamp() {
        freshPrefs()
        val device = FakeDevice(facts(next))
        val updater = Updater(app, FakeSource(stable = release(next)), enabled = true, device = device)
        updater.windowOpen = true
        updater.checkNow()
        updater.awaitState { it is UpdateState.Available }
        updater.install(next)
        awaitTrue("installed") { synchronized(device.installs) { device.installs.isNotEmpty() } }
        val prefs = app.getSharedPreferences("voima_update", android.content.Context.MODE_PRIVATE)
        assertTrue("reopen timestamp should be recorded on commit", prefs.getLong("reopenAfterInstall", 0L) > 0L)

        updater.installFailed("user cancelled")
        assertEquals(0L, prefs.getLong("reopenAfterInstall", 0L))
        assertTrue(updater.state.value is UpdateState.Failed)
    }

    @Test fun notifyWhenIdleSkipsTopScreenQueryWhenScreenOffOrWindowOpen() = runBlocking {
        freshPrefs()
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(nm)
        nm.cancelAll()

        val ready = release(next)
        val source = FakeSource(stable = ready)
        val device = FakeDevice(facts(next)).apply { isScreenOn = false }
        val updater = Updater(app, source, enabled = true, device = device)

        // 10 ticks with screen off: first tick downloads to Ready, all 10 reach notifyWhenIdle().
        repeat(10) { updater.tick() }
        assertEquals(UpdateState.Ready(ready), updater.state.value)
        assertEquals(1, source.checks.get())
        assertEquals("device.top() calls while screen off", 0, device.topCalls.get())
        assertTrue(shadow.allNotifications.isEmpty())

        // 10 more ticks with screen on but Voimathor's window open.
        device.isScreenOn = true
        updater.windowOpen = true
        repeat(10) { updater.tick() }
        assertEquals("device.top() calls while window open", 0, device.topCalls.get())
        assertTrue(shadow.allNotifications.isEmpty())

        // 10 calls with auto-update off.
        updater.windowOpen = false
        updater.setAutoUpdate(false)
        repeat(10) { updater.notifyWhenIdle() }
        assertEquals("device.top() calls while auto-update off", 0, device.topCalls.get())
        assertTrue(shadow.allNotifications.isEmpty())

        // Once auto-update is on, screen is on, window is closed, and a game is open: queries top() once and holds off.
        updater.setAutoUpdate(true)
        device.topApp = TopApp.Open("org.dolphinemu.dolphinemu")
        updater.tick()
        assertEquals(1, device.topCalls.get())
        assertTrue(shadow.allNotifications.isEmpty())

        // Once only the launcher is on top: queries top() once and posts the notification.
        device.topApp = TopApp.None
        updater.tick()
        assertEquals(2, device.topCalls.get())
        assertEquals(1, shadow.allNotifications.size)

        // Subsequent ticks for the already-posted release do not query top() again.
        updater.tick()
        assertEquals(2, device.topCalls.get())
    }

    @Test fun aDownloadThatKeepsFailingIsTriedLessAndLessOften() = runBlocking {
        freshPrefs()
        val tries = java.util.concurrent.atomic.AtomicInteger()
        var damaged = true
        val good = FakeSource(stable = release(next))
        val source = object : ReleaseSource by good {
            override fun download(apk: ReleaseApk, to: File, onProgress: (Long) -> Unit) {
                tries.incrementAndGet()
                if (damaged) throw UpdateFailure(UpdateProblem.BAD_DOWNLOAD) else good.download(apk, to, onProgress)
            }
        }
        val updater = Updater(app, source, enabled = true, device = FakeDevice(facts(next)))
        suspend fun tickAfterAQuarter() {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(15))
            updater.tick()
        }
        updater.tick()
        assertEquals(1, tries.get())
        tickAfterAQuarter()
        assertEquals("the first retry is quick", 2, tries.get())
        repeat(94) { tickAfterAQuarter() }
        assertEquals("in a day", 7, tries.get())
        // Between the tries the player can still update.
        assertEquals(UpdateState.Available(release(next)), updater.state.value)

        // A check the player asks for starts over, and a download that works ends it.
        damaged = false
        val checks = good.checks.get()
        updater.checkNow()
        awaitTrue("checked") { good.checks.get() > checks && updater.state.value is UpdateState.Available }
        tickAfterAQuarter()
        assertEquals(8, tries.get())
        assertEquals(UpdateState.Ready(release(next)), updater.state.value)
    }

    @Test fun aStartSoonAfterACheckThatFoundNothingDoesNotAskAgain() = runBlocking {
        freshPrefs()
        val prefs = app.getSharedPreferences("voima_update", android.content.Context.MODE_PRIVATE)
        val source = FakeSource(stable = release("$here"), nightly = release("$here"))
        fun started(installed: Version = here) = Updater(app, source, enabled = true, device = FakeDevice(null), installed = installed)
        repeat(12) {
            val updater = started()
            updater.tick()
            assertEquals(UpdateState.UpToDate, updater.state.value)
        }
        assertEquals("12 starts", 1, source.checks.get())

        // The player's own check always asks.
        val updater = started()
        updater.tick()
        updater.checkNow()
        awaitTrue("asked") { source.checks.get() == 2 && updater.state.value == UpdateState.UpToDate }

        // So do another version, another channel and a start a day later.
        started(here.copy(patch = here.patch + 1)).tick()
        assertEquals(3, source.checks.get())
        started().tick()
        assertEquals(4, source.checks.get())
        prefs.edit().putString("channel", "nightly").commit()
        started().tick()
        assertEquals(5, source.checks.get())
        prefs.edit().putLong("lastCheck", System.currentTimeMillis() - Updater.CHECK_INTERVAL_MS).commit()
        started().tick()
        assertEquals(6, source.checks.get())
    }

    @Test fun anOfferedUpdateIsFoundAgainAtEveryStart() = runBlocking {
        freshPrefs()
        Updater(app, FakeSource(stable = release("$here")), enabled = true, device = FakeDevice(null)).tick()
        val source = FakeSource(stable = release(next))
        val first = Updater(app, source, enabled = true, device = FakeDevice(facts(next)))
        first.checkNow()
        first.awaitState { it is UpdateState.Available }
        val second = Updater(app, source, enabled = true, device = FakeDevice(facts(next)))
        second.tick()
        assertEquals(UpdateState.Ready(release(next)), second.state.value)
    }

    @Test fun theDailyCheckLeavesTheNotificationOfAWaitingUpdate() = runBlocking {
        freshPrefs()
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(nm)
        nm.cancelAll()
        var stable: () -> Release = { release(next) }
        val source = object : ReleaseSource by FakeSource(null) {
            override fun newest(channel: UpdateChannel) = stable()
            override fun download(apk: ReleaseApk, to: File, onProgress: (Long) -> Unit) = Unit
        }
        val device = FakeDevice(facts(next))
        val updater = Updater(app, source, enabled = true, device = device)
        val prefs = app.getSharedPreferences("voima_update", android.content.Context.MODE_PRIVATE)
        File(File(app.cacheDir, "updates").apply { mkdirs() }, "$next.apk").writeText("x")
        suspend fun nextDay() {
            prefs.edit().putLong("lastCheck", 0).commit()
            updater.tick()
            timeToGoWrong(200)
        }
        updater.tick()
        awaitTrue("notified") { shadow.allNotifications.size == 1 && updater.waiting.value != null }

        var during = -1
        stable = { timeToGoWrong(200); during = shadow.allNotifications.size; release(next) }
        nextDay()
        assertEquals("while it checks", 1, during)
        assertEquals("not posted again", 1, device.topCalls.get())
        assertEquals(UpdateState.Ready(release(next)), updater.state.value)

        // Offline that day: the update stays, and so does its notification.
        stable = { throw UpdateFailure(UpdateProblem.OFFLINE) }
        nextDay()
        assertEquals(UpdateState.Ready(release(next)), updater.state.value)
        assertEquals(1, shadow.allNotifications.size)
        assertEquals(1, device.topCalls.get())

        // Taken back by its maker: gone.
        stable = { release("$here") }
        nextDay()
        assertEquals(UpdateState.UpToDate, updater.state.value)
        awaitTrue("notification gone") { shadow.allNotifications.isEmpty() }
    }
}
