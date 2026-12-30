package fi.voima.thor.duo

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DuoReportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun asksForNoPermission() {
        val asked = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertEquals(emptyList<String>(), asked.filterNot { it.endsWith("DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") })
    }

    @Test fun everyPartIsThereAndTheFirmwareVersionIsNotMistakenForAnAddress() {
        ReflectionHelpers.setStaticField(Build::class.java, "DISPLAY", "RPDuo_V1.0.0.157_20261114_082914_user")
        val report = DuoReport(context).collect()
        assertTrue(report, "Firmware: RPDuo_V1.0.0.157_20261114_082914_user" in report)
        listOf("Device", "Screens", "Processor", "Battery", "Built-in controls", "Sound", "Root and services, looked at without asking for it", "Video, audio and screen capture", "Android features")
            .forEach { assertTrue(it, "## $it" in report) }
    }

    @Test fun leavesOutWhatIsPersonal() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "a1b2c3d4e5f60718")
        Settings.Global.putString(context.contentResolver, "device_name", "Kim's Duo")
        Settings.System.putString(context.contentResolver, "fan_user_note", "Alice's secret note")
        Settings.System.putString(context.contentResolver, "screen_custom_text", "bob@example.com 192.168.1.42")
        val report = DuoReport(context).collect()
        assertFalse("a1b2c3d4e5f60718" in report)
        assertFalse("Kim" in report)
        assertFalse("Alice" in report)
        assertFalse("bob@example.com" in report)
        assertFalse("192.168.1.42" in report)
    }

    @Test fun sanitizePackageNameOnlyAllowsMakerApps() {
        assertEquals("com.retroidpocket.dualscreen.assistant", DuoModes.sanitizePackageName("com.retroidpocket.dualscreen.assistant"))
        assertEquals("com.rp.settings", DuoModes.sanitizePackageName("com.rp.settings"))
        assertEquals("fi.voima.duo", DuoModes.sanitizePackageName("fi.voima.duo"))
        assertEquals("another app", DuoModes.sanitizePackageName("com.example.secretgame"))
        assertEquals("another app", DuoModes.sanitizePackageName("com.discord"))
        assertEquals("unknown", DuoModes.sanitizePackageName(null))
    }

    @Test fun settingsShowNumbersAndNoTexts() {
        assertEquals("fan_mode = 4", MakerSettings.line("fan_mode", "4"))
        assertEquals("joystick_light_color holds a text (left out)", MakerSettings.line("joystick_light_color", "Kim's blue"))
        assertEquals("screen_brightness_for_x = 0.4,1.0", MakerSettings.line("screen_brightness_for_x", "0.4,1.0"))
        assertNull(MakerSettings.line("ringtone", "4"))
        assertNull(MakerSettings.line("screen_user_name", "4"))
        assertNull(MakerSettings.line("next_alarm_formatted", "7:00"))
        assertEquals("4", MakerSettings.safeValue("fan_mode", "4"))
        assertEquals("(text left out)", MakerSettings.safeValue("fan_curve", "Kim's curve"))
        assertNull(MakerSettings.safeValue("wifi_ssid", "HomeNet"))
    }

    @Test fun onlyKnownFilesAreRead() {
        val root = createTempRoot()
        val sys = SysPaths(root)
        assertEquals("1843200", sys.read("${SysPaths.CPUFREQ}/policy0/cpuinfo_max_freq"))
        assertNull(sys.read("${SysPaths.CPUFREQ}/policy3/cpuinfo_max_freq"))
        for (path in listOf(
            "/sys/class/gpio5_pwm2/speed", "/sys/class/gpio5_pwm2/duty", "/sys/class/gpio5_pwm2/state",
            "/sys/class/gpio5_pwm2/rtc_us_val", "/sys/class/backlight/panel0-backlight/bl_power",
            "${SysPaths.CPUFREQ}/policy0/../../../class/gpio5_pwm2/speed", "/data/boot_start.sh",
        )) assertThrows(path, IllegalArgumentException::class.java) { sys.read(path) }
        assertEquals(listOf(CpuCluster(0, 1843200)), sys.cpuClusters())
    }

    private fun createTempRoot(): File = File(context.cacheDir, "root").also {
        File(it, "${SysPaths.CPUFREQ}/policy0").mkdirs()
        File(it, "${SysPaths.CPUFREQ}/policy0/cpuinfo_max_freq").writeText("1843200\n")
    }

    @Test fun aHangingReadIsLeftBehind() {
        val began = System.nanoTime()
        assertEquals(Attempt.Skipped("took too long"), attempt(100) { Thread.sleep(60_000) })
        assertTrue((System.nanoTime() - began) / 1_000_000 < 5_000)
        assertEquals(Attempt.Skipped("SecurityException"), attempt(1_000) { throw SecurityException("no") })
    }

    @Test fun aLogRowKeepsItsColumnsWhenAReadFails() {
        assertEquals("12,2400,-,41.5,-", PlayLog.row(12_400, listOf({ 2400L }, { null }, { 41.52f }, { error("gone") })))
    }

    @Test fun settingsWatchDiffsHardwareKeysOnly() {
        val before = mapOf("system/fan_mode" to "4", "system/performance_mode" to "2")
        val after = mapOf("system/fan_mode" to "5", "system/performance_mode" to "2", "system/temp_abxy_layout_mode" to "1")
        assertEquals(
            listOf("+12s: system/fan_mode: 4 -> 5", "+12s: system/temp_abxy_layout_mode: (unset) -> 1"),
            SettingsWatch.diff(before, after, 12),
        )
    }

    @Test fun rootProbeStopsWhenNotUidZero() {
        val sent = mutableListOf<String>()
        val result = RootProbe.runFixed({ cmd ->
            sent += cmd
            "uid=10234(u0_a234)"
        })
        assertEquals(listOf("id"), sent)
        assertEquals(false, result.uidZero)
        assertTrue(result.lines.any { "did not return uid=0" in it })
    }

    @Test fun rootProbeRunsOnlyFixedReadOnlyCommandsAndExpandsJoinedLines() {
        val sent = mutableListOf<String>()
        val sep = RootProbe.LINE_SEP
        val result = RootProbe.runFixed({ cmd ->
            sent += cmd
            when {
                cmd == "id" -> "uid=0(root) gid=0(root)"
                cmd == "getenforce" -> "Permissive"
                cmd.contains("--display-id") ->
                    "Display 111 (HWC display 0): port=146${sep}Display 222 (HWC display 2): port=147"
                cmd.contains("ls -l /sys/class/gpio5_pwm2/") ->
                    "-rw-rw-rw- 1 root root 4096 duty${sep}-rw-rw-rw- 1 root root 4096 speed"
                else -> "drwxr-xr-x 2 root root 0 user@example.com 192.168.1.99"
            }
        })
        assertEquals("id", sent.first())
        assertTrue(sent.size >= 1 + RootProbe.FOLLOWUP_SPECS.size)
        RootProbe.FOLLOWUP_SPECS.forEach { spec -> assertTrue(spec.label, sent.any { it.contains(spec.rawCommand) }) }
        assertTrue(RootProbe.FOLLOWUP_SPECS.filter { it.label.startsWith("ls -l ") }.all { it.label.endsWith("/") })
        assertEquals(true, result.uidZero)
        val joined = result.lines.joinToString("\n")
        assertTrue("uid=0(root)" in joined)
        assertTrue("Permissive" in joined)
        assertTrue("Display 111 (HWC display 0): port=146" in joined)
        assertTrue("Display 222 (HWC display 2): port=147" in joined)
        assertTrue("duty" in joined && "speed" in joined)
        assertFalse("user@example.com" in joined)
        assertFalse("192.168.1.99" in joined)
    }

    @Test fun rootProbeFallbacksAndFailureModesAreAlwaysExplained() {
        val cacheFile = File(context.cacheDir, "test_root_fallback.txt")
        val bigCut = "A".repeat(1000)
        val result = RootProbe.runFixed(
            caller = { cmd ->
                when {
                    cmd == "id" -> "uid=0(root)"
                    cmd == "getenforce" -> "Permissive"
                    cmd.contains("--display-id") && cmd.contains("tr ") -> bigCut // looks cut off -> triggers cache-file fallback!
                    cmd.contains("--display-id") && cmd.contains(">${cacheFile.absolutePath}") -> {
                        cacheFile.writeText("Display 111 (HWC display 0): port=146\nDisplay 222 (HWC display 2): port=147\n")
                        "OK"
                    }
                    cmd.contains("dumpsys deviceidle") -> "" // empty reply
                    cmd.contains("dumpsys sensor_privacy") -> { Thread.sleep(250); "late" } // timeout
                    cmd.contains("service list") -> throw IllegalStateException("refused") // refused
                    cmd.contains("dumpsys audio") -> "unrelated noise line\nanother noise line" // all filtered out
                    else -> "total 0"
                }
            },
            timeoutMs = 120,
            cacheFile = cacheFile,
        )
        val text = result.lines.joinToString("\n")
        assertTrue(text, "method=cache-file" in text)
        assertTrue(text, "Display 222 (HWC display 2): port=147" in text)
        assertTrue(text, "empty: 0 bytes" in text)
        assertTrue(text, "took too long" in text)
        assertTrue(text, "IllegalStateException" in text)
        assertTrue(text, "all 2 raw line(s) filtered out" in text)
        assertFalse("cacheFile should be deleted after reading", cacheFile.exists())
    }

    @Test fun newRootFiltersAndErrorLogStripPrivateData() {
        // Real dumpsys input format: headings followed by indented displayId=..., name='...' lines.
        val fakeInput = """
              FocusedDisplayId: 2
              FocusedApplications:
                displayId=2, name='ActivityRecord{9a6 u0 com.retroidpocket.gamelauncher/.Main} t1}', dispatchingTimeout=5000ms
                displayId=0, name='ActivityRecord{6ef u0 com.secret.bank/.SecretWalletActivity} t2}', dispatchingTimeout=5000ms
              FocusedWindows:
                displayId=0, name='66ab237 com.secret.bank/com.secret.bank.SecretWalletActivity'
                displayId=2, name='c93bd0a fi.voima.duo/fi.voima.thor.duo.DuoPanelActivity'
        """.trimIndent()
        val inp = RootFilters.filterDumpsysInput(fakeInput).joinToString("\n")
        assertTrue(inp, "FocusedDisplayId: 2" in inp)
        assertTrue(inp, "FocusedApplication displayId=2 target=com.retroidpocket.gamelauncher" in inp)
        assertTrue(inp, "FocusedApplication displayId=0 target=another app" in inp)
        assertTrue(inp, "FocusedWindow displayId=0 target=another app" in inp)
        assertTrue(inp, "FocusedWindow displayId=2 target=fi.voima.duo" in inp)
        assertFalse("com.secret.bank" in inp)
        assertFalse("SecretWallet" in inp)
        assertFalse("name=" in inp)

        // Real multi-line getevent -p format: continuation KEY lines with mid-line '*', multi-line ABS, and REL boundary.
        val fakeFullGetevent = """
            add device 1: /dev/input/event9
              name:     "Alice's Xbox Controller"
              events:
                KEY (0001): 0066  0072  0130* 0131
                            0133  0134  0135  0136
                ABS (0003): 0000  : value 0, min -32767, max 32767
                            0001  : value 0, min -32767, max 32767
                REL (0002): 0003  0004
              input props:
                <none>
        """.trimIndent()
        val ge = RootFilters.filterGetevent(fakeFullGetevent).joinToString("\n")
        assertTrue(ge, "(other device, left out)" in ge)
        assertTrue(ge, "0133  0134  0135  0136" in ge)
        assertTrue(ge, "0001  : value 0, min -32767, max 32767" in ge)
        assertFalse("REL (0002)" in ge)
        assertFalse("0003  0004" in ge)
        assertFalse("Alice" in ge)

        // Real 25-line Window # block with symbolic fl= and Frames:/isOnScreen= past line 6.
        val fakeRealWindow = """
              Window #4 Window{409 u0 com.retroidpocket.dualscreen.assistant/.Panel}:
                mDisplayId=2 mSession=Session{1}
                mOwnerUid=10090 package=com.retroidpocket.dualscreen.assistant
                mAttrs={(0,0)(1280x960) ty=2021
                  fl=NOT_FOCUSABLE NOT_TOUCH_MODAL LAYOUT_IN_SCREEN
                  bhv=DEFAULT}
                Requested w=1280 h=960
                mIsImWindow=false
                mBaseLayer=201000 mSubLayer=0
                mViewVisibility=0x0 mHaveFrame=true
                line10
                line11
                line12
                line13
                Frames: parent=[0,0][1280,960] frame=[0,0][1280,960]
                isOnScreen=true
                isVisible=true
        """.trimIndent()
        val rw = RootFilters.filterDumpsysWindows(fakeRealWindow).joinToString("\n")
        assertTrue(rw, "mDisplayId=2" in rw)
        assertTrue(rw, "ty=2021" in rw)
        assertTrue(rw, "fl=NOT_FOCUSABLE NOT_TOUCH_MODAL LAYOUT_IN_SCREEN" in rw)
        assertTrue(rw, "mBaseLayer=201000" in rw)
        assertTrue(rw, "frame=[0,0][1280,960]" in rw)
        assertTrue(rw, "isOnScreen=true" in rw)

        val fakeProp = """
            [persist.sys.sf.color_saturation]: [1.2]
            [ro.soc.model]: [CQ7790S]
            [ro.serialno]: [SN99887766]
            [persist.sys.device_name]: [Alice's Duo]
        """.trimIndent()
        val prop = RootFilters.filterGetprop(fakeProp).joinToString("\n")
        assertTrue("persist.sys.sf.color_saturation = 1.2" in prop)
        assertTrue("ro.soc.model = CQ7790S" in prop)
        assertFalse("SN99887766" in prop)
        assertFalse("Alice" in prop)

        val fakePkg = """
            a6a4514 com.retroidpocket.dualscreen.assistant/com.ro.dualscreen.assistant.receivers.BootReceiver filter 1c3b
              Action: "action.tcc.button.key.event"
            Service com.retroidpocket.dualscreen.assistant/.PanelService exported=true
            userId=10123 dataDir=/data/user/0/com.secret.bank
        """.trimIndent()
        val pkg = RootFilters.filterMakerPackage(fakePkg).joinToString("\n")
        assertTrue(pkg, "action=action.tcc.button.key.event" in pkg)
        assertTrue(pkg, "component=com.retroidpocket.dualscreen.assistant/com.ro.dualscreen.assistant.receivers.BootReceiver" in pkg)
        assertTrue(pkg, "component=com.retroidpocket.dualscreen.assistant/.PanelService exported=true" in pkg)
        assertFalse("com.secret.bank" in pkg)

        ErrorLog.install(context)
        ErrorLog.clear(context)
        ErrorLog.record("test", RuntimeException("boom user@example.com"))
        val errText = ErrorLog.read(context)
        assertTrue("RuntimeException" in errText)
        assertFalse("user@example.com" in errText)
        ErrorLog.clear(context)

        assertTrue(ApiProbe.inspect().any { it.startsWith("PowerManager:") })

        // Every root command (both tr and cache-file variants) must stay well under pservice's ~256-byte command limit.
        val sampleCachePath = "/data/user/0/fi.voima.duo/cache/${RootProbe.CACHE_FILE_NAME}"
        for (spec in RootProbe.FOLLOWUP_SPECS) {
            if (!spec.singleLine) {
                val trLen = RootProbe.trCommand(spec).length
                val fileLen = RootProbe.fileCommand(spec, sampleCachePath).length
                assertTrue("${spec.label} tr too long: $trLen", trLen <= 210)
                assertTrue("${spec.label} file too long: $fileLen", fileLen <= 220)
            }
        }
    }

    @Test fun reportArchiveNumbersSequentiallyAndPreservesPlayLogs() {
        val archive = ReportArchive(context)
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse("2026-12-27")!!
        val first = archive.archive("0.4", "## Play log\n0,1843,2400\n", day)
        val second = archive.archive("0.4", "## Play log\n0,900,1200\n", day)
        assertEquals(1, first.number)
        assertEquals(2, second.number)
        assertEquals("voimathor-duo-report-001-v0.4-2026-12-27.txt", first.file.name)
        assertEquals("voimathor-duo-report-002-v0.4-2026-12-27.txt", second.file.name)
        assertTrue(first.file.readText().startsWith("Voimathor Duo test 0.4, device report #001 (2026-12-27)"))
        assertTrue("0,1843,2400" in first.file.readText())
        assertTrue("0,900,1200" in second.file.readText())
        assertEquals(listOf(2, 1), archive.list().map { it.number })
        // A new instance (simulating restart or upgrade) continues at #003 without overwriting.
        val afterRestart = ReportArchive(context)
        assertEquals(3, afterRestart.peekNextNumber())
    }

    @Test fun rootFiltersAllowOnlyKnownHardwareFieldsAndDropFakePersonalData() {
        val fakeGetevent = """
            add device 1: /dev/input/event2
              name:     "fts_ts_sec"
              events:
                KEY (0001): 014a  0066
            add device 2: /dev/input/event9
              name:     "Alice's Keyboard"
              events:
                KEY (0001): 001e  0030
            add device 3: /dev/input/event10
              name:     "Sam's Gamepad"
              events:
                KEY (0001): 0130  0131
            add device 4: /dev/input/event11
              name:     "Sun Power Controller"
              events:
                KEY (0001): 0130
        """.trimIndent()
        val ev = RootFilters.filterGetevent(fakeGetevent).joinToString("\n")
        assertTrue("fts_ts_sec" in ev)
        assertTrue("KEY (0001):" in ev)
        assertTrue("(other device, left out)" in ev)
        assertFalse("Alice" in ev)
        assertFalse("Keyboard" in ev)
        assertFalse("Sam" in ev)
        assertFalse("Gamepad" in ev)
        assertFalse("Sun Power" in ev)

        val fakeWindows = """
            Window #1 Window{abc u0 com.secret.bank/com.secret.bank.LoginActivity}:
              mDisplayId=0 mBaseLayer=21000
              mAttrs={(0,0)(fillxfill) ty=BASE_APPLICATION fl=0x1010100 title=MyBankAccount}
            Window #2 Window{def u0 com.retroidpocket.dualscreen.assistant/com.retroid.Panel: Bob's Secret Title}:
              mDisplayId=2 mBaseLayer=201000
              mAttrs={(0,0)(1280x960) ty=2021 fl=0x1000008 title=PrivateTitle}
              isOnScreen=true isVisible=true
            Window #3 Window{ghi u0 com.android.systemui/NotificationShade: Message from Alice}:
              mDisplayId=0 mBaseLayer=151000
        """.trimIndent()
        val win = RootFilters.filterDumpsysWindows(fakeWindows).joinToString("\n")
        assertTrue("Window #2 com.retroidpocket.dualscreen.assistant/com.retroid.Panel" in win)
        assertTrue("mDisplayId=2" in win)
        assertTrue("ty=2021" in win)
        assertFalse("com.secret.bank" in win)
        assertFalse("MyBankAccount" in win)
        assertFalse("PrivateTitle" in win)
        assertFalse("Bob" in win)
        assertFalse("Alice" in win)

        val fakeDisplay = """
            DisplayDeviceInfo{"Built-in Screen": uniqueId="local:4619827259835644672", 1920 x 1080, renderFrameRate 120.0, density 369, type INTERNAL, state ON, FLAG_SECURE}
            DisplayDeviceInfo{"Living room TV": uniqueId="hdmi:SN99887766", 3840 x 2160, renderFrameRate 60.0, density 320, type EXTERNAL, state ON}
            mBaseDisplayInfo=DisplayInfo{"Living room TV", displayId 3, uniqueId "wifi:AA:BB:CC:DD:EE:FF", ownerPackageName=com.secret.app, account=alice@gmail.com}
        """.trimIndent()
        val disp = RootFilters.filterDumpsysDisplay(fakeDisplay).joinToString("\n")
        assertTrue("display=Built-in Screen" in disp)
        assertTrue("display=(external/other)" in disp)
        assertTrue("size=3840 x 2160" in disp)
        assertTrue("type=EXTERNAL" in disp)
        assertFalse("Living room TV" in disp)
        assertFalse("SN99887766" in disp)
        assertFalse("AA:BB:CC:DD:EE:FF" in disp)
        assertFalse("com.secret.app" in disp)
        assertFalse("alice@gmail.com" in disp)

        val fakeDoze = """
            mDeepEnabled=true
            mState=ACTIVE
            Whitelist user apps:
              com.secret.bank
              com.discord
        """.trimIndent()
        val doze = RootFilters.filterDumpsysDeviceIdle(fakeDoze).joinToString("\n")
        assertTrue("mDeepEnabled=true" in doze)
        assertTrue("mState=ACTIVE" in doze)
        assertFalse("com.secret.bank" in doze)
        assertFalse("com.discord" in doze)

        val fakeAudio = """
            Effect: NXP Equalizer (DynamicsProcessing) uuid 0bed4300-ddd6-11db-8f34-0002a5d5c51b enabled=true on Living room TV
            mMasterMute=false
            client pkg=com.spotify.music uid=10222
            Bluetooth Equalizer device=Alice's Sony WH-1000XM5 address=AA:BB:CC:DD:EE:FF
        """.trimIndent()
        val aud = RootFilters.filterDumpsysAudio(fakeAudio).joinToString("\n")
        assertTrue("effects=DynamicsProcessing+Equalizer+NXP" in aud)
        assertTrue("0bed4300-ddd6-11db-8f34-0002a5d5c51b" in aud)
        assertTrue("mMasterMute=false" in aud)
        assertFalse("Living room TV" in aud)
        assertFalse("spotify" in aud)
        assertFalse("Alice" in aud)
        assertFalse("Sony" in aud)
        assertFalse("AA:BB:CC:DD:EE:FF" in aud)

        val fakeServices = """
            Found 200 services:
            0	PServerBinder: []
            1	SettingsController: [com.ro.settings.IExternalControlManager]
            2	com.secret.user.service: [alice@gmail.com]
            3	SurfaceFlinger: [android.ui.ISurfaceComposer]
        """.trimIndent()
        val svcs = RootFilters.filterServiceList(fakeServices).joinToString("\n")
        assertTrue("PServerBinder" in svcs)
        assertTrue("SettingsController" in svcs)
        assertTrue("SurfaceFlinger" in svcs)
        assertFalse("com.secret.user.service" in svcs)
        assertFalse("alice@gmail.com" in svcs)
    }

    @Test fun panelTrialAccumulatesAcrossReopensAndFormatsChecklist() {
        PanelTrial.state.value = PanelTrial()
        PanelTrial.recordOpen(2, null)
        PanelTrial.recordShown(2, "1280 x 960, system bars top 0, bottom 0, left 0, right 0")
        PanelTrial.recordTouch(200, 300, "finger", "fts_ts_sec")
        PanelTrial.recordTileAction()
        // Reopening must not erase prior touches or answers.
        PanelTrial.recordOpen(2, null)
        PanelTrial.setBrightnessOnlyBottom(true)
        PanelTrial.setGameKeptRunning(true)
        PanelTrial.setGameKeptController(false)
        val cur = PanelTrial.state.value
        assertEquals(2, cur.opens)
        assertEquals(1, cur.taps)
        assertEquals(1, cur.tileActions)
        assertEquals(true, cur.brightnessOnlyBottom)
        assertEquals(true, cur.gameKeptRunning)
        assertEquals(false, cur.gameKeptController)

        val text = reportText(
            "## Device\nModel: Retroid Pocket Duo",
            cur,
            SettingsWatchState(tried = true, durationSec = 45, changes = listOf("+5s: system/fan_mode: 4 -> 5")),
            RootProbeState(tried = true, uidZero = true, lines = listOf("$ id", "  uid=0(root)")),
            "s,screen0 Hz,screen2 Hz\n0,120.0,120.0\n2,120.0,120.0",
        )
        assertTrue(text, "Touches on the panel: 1 (x 200..200, y 300..300), control actions: 1" in text)
        assertTrue(text, "Brightness slider changed only bottom screen: yes" in text)
        assertTrue(text, "Game on top kept running while touching panel: yes" in text)
        assertTrue(text, "Game kept controller after touching panel: no" in text)
        assertTrue(text, "## Checklist" in text)
        assertTrue(text, "uid=0 confirmed" in text)
        assertTrue(text, "2 row(s)" in text)
    }
}
