package fi.voima.thor.ui.sleep

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SleepLogTextTest {
    @Test @Config(qualifiers = "zh-rCN") fun aPlayerReadsTheLogInTheirLanguage() {
        val text = SleepLogText()
        assertEquals("已跳过睡眠", text.of("Sleep skipped"))
        assertEquals("Wi-Fi已关闭", text.of("Wi-Fi turned off"))
        assertEquals("无法开启省电模式", text.of("Battery Saver could not be turned on"))
        assertEquals("未恢复：蓝牙、Wi-Fi", text.of("Not given back: Bluetooth, Wi-Fi"))
        assertEquals("Tailscale 已断开连接", text.of("Tailscale disconnected"))
        assertEquals("已暂停游戏（com.example.game）", text.of("Game paused (com.example.game)"))
        assertEquals("a line it doesn't know stays", "Something new", text.of("Something new"))
    }

    @Test fun englishStaysAsItIs() {
        assertEquals("Wi-Fi turned off", SleepLogText().of("Wi-Fi turned off"))
    }
}
