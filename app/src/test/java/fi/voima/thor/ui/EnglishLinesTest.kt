package fi.voima.thor.ui

import fi.voima.thor.R
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.power.engine.FanDriver
import fi.voima.thor.sleep.BasicSyncMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EnglishLinesTest {
    @Test @Config(qualifiers = "zh-rCN") fun aPlayerReadsTheLogInTheirLanguage() {
        val text = EnglishLines(R.array.sleep_log)
        assertEquals("已跳过睡眠", text.of("Sleep skipped"))
        assertEquals("Wi-Fi已关闭", text.of("Wi-Fi turned off"))
        assertEquals("无法开启省电模式", text.of("Battery Saver could not be turned on"))
        assertEquals("未恢复：蓝牙、Wi-Fi", text.of("Not given back: Bluetooth, Wi-Fi"))
        assertEquals("Tailscale 已断开连接", text.of("Tailscale disconnected"))
        assertEquals("已暂停游戏（com.example.game）", text.of("Game paused (com.example.game)"))
        assertEquals("a line it doesn't know stays", "Something new", text.of("Something new"))
    }

    @Test @Config(qualifiers = "zh-rCN") fun noSleepLineIsHalfTranslated() {
        val text = EnglishLines(R.array.sleep_log)
        assertEquals("已拔下电源", text.of("Unplugged"))
        assertEquals("睡眠指令发送时间：23:50:12.345", text.of("Sleep key at 23:50:12.345"))
        assertEquals("睡眠指令发送失败", text.of("Sleep key failed"))
        assertEquals("BasicSync 已恢复为自动", text.of("BasicSync back to ${BasicSyncMode.AUTO.said}"))
        assertEquals("BasicSync 已处于自动状态", text.of("BasicSync already ${BasicSyncMode.AUTO.said}"))
        assertEquals("BasicSync 已恢复为手动启动", text.of("BasicSync back to ${BasicSyncMode.STARTED.said}"))
        assertEquals("BasicSync 未确认手动启动", text.of("BasicSync did not confirm ${BasicSyncMode.STARTED.said}"))
    }

    @Test @Config(qualifiers = "zh-rCN") fun whySleepWasSkippedShowsInTheLanguage() {
        val text = EnglishLines(R.array.sleep_log)
        assertEquals("正在充电", text.of("Charging"))
        assertEquals("电量为 64%（需低于 30%）", text.of("Battery is 64% (needs below 30%)"))
        assertEquals("电量未知（需低于 30%）", text.of("Battery level unknown (needs below 30%)"))
        assertEquals("不在 23:00 至 07:00 之间", text.of("Outside 23:00 to 07:00"))
    }

    @Test fun englishStaysAsItIs() {
        assertEquals("Wi-Fi turned off", EnglishLines(R.array.sleep_log).of("Wi-Fi turned off"))
    }

    @Test @Config(qualifiers = "zh-rCN") fun whyAnUpdateFailedToo() {
        val text = EnglishLines(R.array.update_problems)
        assertEquals("GitHub 返回了 503。", text.of("GitHub answered 503."))
        assertEquals("下载服务器返回了 404。", text.of("Download answered 404."))
        assertEquals("无法保存下载的文件。", text.of("Could not store the download."))
        assertEquals("无法打开 Android 的安装程序。", text.of("Could not open Android's installer."))
    }

    @Test @Config(qualifiers = "zh-rCN") fun powerProblemsTooWithTheCoresByName() {
        val text = EnglishLines(R.array.power_problems)
        assertEquals("无法设置上限：中核、大核", text.of("Could not set the limits: middle cores, big cores"))
        assertEquals("无法设置上限：GPU", text.of("Could not set the limits: GPU"))
        assertEquals("Thor 一直在收回风扇控制（fan_mode 4）", text.of("The Thor keeps taking the fan back (fan_mode 4)"))
        // The engine's own words, so a change there is noticed here.
        for (line in listOf(FanDriver.PROBLEM, HelperClient.NOT_RUNNING)) assertNotEquals(line, text.of(line))
    }
}
