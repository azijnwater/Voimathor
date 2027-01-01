package fi.voima.thor.ui.search

import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.Thor
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.str
import fi.voima.thor.panel.model.PanelDetail
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.assistant.AssistantTab
import fi.voima.thor.ui.lights.PRESETS
import fi.voima.thor.ui.power.PROFILES
import fi.voima.thor.ui.power.PowerTab
import fi.voima.thor.ui.screens.SystemPage
import fi.voima.thor.ui.setup.accessTitle
import fi.voima.thor.ui.sleep.SubPage

/**
 * Something the search leads to: a page, or a row or section of one by the title it has there. Texts are read when they
 * are needed, so one setting has its name in every language.
 */
internal class Setting(
    val route: AppRoute,
    /** The page it is on, from its section down. */
    val path: () -> List<String>,
    val name: () -> String,
    /** What else players call it, in any language. */
    val words: String = "",
    /** What to show while the row isn't on the page, best first: the switch or the section it needs. Empty for a page. */
    @StringRes val behind: List<Int> = emptyList(),
    val isPage: Boolean = false,
    /** For a row of Advanced settings: whether it shows without them, as a hidden choice that is in effect does. */
    val shownAnyway: ((PowerSettings) -> Boolean)? = null,
    /** The panel part Edit panel has to open for it. */
    val part: PanelPart? = null,
)

private val ADVANCED: (PowerSettings) -> Boolean = { false }
private val CUSTOM_POWER: (PowerSettings) -> Boolean = { it.mode == PowerMode.CUSTOM }
private val CUSTOM_FAN: (PowerSettings) -> Boolean = { it.fanMode == FanMode.CUSTOM }

private class Page(val into: MutableList<Setting>, val route: AppRoute, val path: () -> List<String>, val shownAnyway: ((PowerSettings) -> Boolean)?) {
    /** [section] is named in the path of a row whose title says too little without it, and is shown while the row is missing. */
    fun row(
        @StringRes title: Int,
        words: String = "",
        @StringRes behind: Int? = null,
        @StringRes section: Int? = null,
        advanced: ((PowerSettings) -> Boolean)? = shownAnyway,
        part: PanelPart? = null,
    ) {
        val inside: (() -> String)? = if (section != null) ({ str(section) }) else if (part != null) ({ part.title }) else null
        row({ str(title) }, words, listOfNotNull(behind, section), inside, advanced, part)
    }

    fun row(
        title: () -> String,
        words: String = "",
        behind: List<Int> = emptyList(),
        section: (() -> String)? = null,
        advanced: ((PowerSettings) -> Boolean)? = shownAnyway,
        part: PanelPart? = null,
    ) {
        into += Setting(route, { path() + listOfNotNull(section?.invoke()) }, title, words, behind, shownAnyway = advanced, part = part)
    }
}

private fun MutableList<Setting>.page(
    dest: Dest,
    child: String? = null,
    label: (() -> String)? = null,
    words: String = "",
    advanced: ((PowerSettings) -> Boolean)? = null,
    rows: Page.() -> Unit = {},
) {
    val route = AppRoute(dest, child)
    val name = label ?: { dest.label }
    this += Setting(route, { if (label == null) emptyList() else listOf(dest.label) }, name, words, isPage = true, shownAnyway = advanced)
    Page(this, route, { listOfNotNull(dest.label, label?.invoke()) }, advanced).rows()
}

private fun MutableList<Setting>.page(tab: AssistantTab, words: String = "", rows: Page.() -> Unit = {}) =
    page(Dest.BOTTOM_SCREEN, tab.name, { tab.label }, words, rows = rows)

private fun MutableList<Setting>.page(tab: PowerTab, words: String = "", rows: Page.() -> Unit = {}) =
    page(Dest.POWER, tab.name, { tab.label }, words, rows = rows)

private fun MutableList<Setting>.page(page: SystemPage, words: String = "", advanced: ((PowerSettings) -> Boolean)? = null, rows: Page.() -> Unit = {}) =
    page(Dest.SYSTEM, page.name, { page.label }, words, advanced, rows)

/**
 * Every setting of the app. The pages can't be asked for their rows without running them, and then the rows behind a
 * switch would be missing. `SettingsSearchTest` reads the pages' code instead and names each row that isn't here.
 * The order decides between two that fit a search equally well.
 */
internal fun allSettings(): List<Setting> = buildList {
    page(Dest.HOME, words = "start stats 主页") {
        row(R.string.archery, "game minigame bow gyro test 游戏 射箭 陀螺仪")
    }
    // Its name is on no tab.
    page(Dest.POWER)
    page(PowerTab.TUNE, "power cpu gpu clocks speed 性能 电源") {
        row(R.string.manage_power, "power management 电源管理")
        row({ str(R.string.power_mode) }, "performance mode profile battery saver balanced max auto custom boost 性能模式 省电 均衡", listOf(R.string.mode))
        row(R.string.refresh_rate_2, "hz 60hz 120hz smooth 高刷")
        row(R.string.target_fps, "fps frame rate limit cap 30 40 60 frames 帧数 锁帧 限帧", R.string.mode)
        row(R.string.power_limit, "tdp watt watts wattage power draw 功耗 瓦 瓦数 功耗墙", R.string.mode, advanced = { it.wattLimit != 0 })
        row(R.string.priority, "auto favors efficient smooth 流畅 优先", R.string.mode, advanced = ADVANCED)
        row(R.string.park_big_cores, "park cores cpu big core 大核 超大核", R.string.mode, advanced = ADVANCED)
        row(R.string.clock_limits, "cpu gpu mhz frequency underclock overclock clock speed 频率 降频 超频", R.string.mode, advanced = CUSTOM_POWER)
        row({ str(R.string.small_cores) }, "cpu mhz frequency clock 小核 频率", listOf(R.string.clock_limits, R.string.mode), { str(R.string.clock_limits) }, CUSTOM_POWER)
        row({ str(R.string.mid_cores) }, "cpu mhz frequency clock 中核 频率", listOf(R.string.clock_limits, R.string.mode), { str(R.string.clock_limits) }, CUSTOM_POWER)
        row({ str(R.string.big_cores) }, "cpu mhz frequency clock 大核 频率", listOf(R.string.clock_limits, R.string.mode), { str(R.string.clock_limits) }, CUSTOM_POWER)
        row({ "GPU" }, "graphics mhz frequency clock 显卡 图形 频率", listOf(R.string.clock_limits, R.string.mode), { str(R.string.clock_limits) }, CUSTOM_POWER)
        row({ str(R.string.cpu_governor) }, "governor scheduler 调度", listOf(R.string.clock_limits, R.string.mode), advanced = CUSTOM_POWER)
        row(R.string.gpu_at_680_mhz, "max graphics clock overclock boost 最大 显卡 频率 超频", R.string.mode, R.string.max)
        row(R.string.modes_on_the_bottom_panel, "power tile quick menu show hide 显示 隐藏 磁贴")
        row(R.string.underclock, "small medium large undervolt lower clocks cooler cpu gpu 降温 频率", section = R.string.modes_on_the_bottom_panel)
        row(R.string.cpu_and_gpu, "clocks mhz frequency 频率", advanced = ADVANCED)
        row(R.string.charge_limit_2, "battery limit 80 percent stop charging battery care 电池 充电上限 停止充电", R.string.charging_2)
        row(R.string.direct_power_supply, "bypass charging passthrough separation 旁路供电 直供", R.string.charging_2)
        row(R.string.quick_settings_tile, "notification shade android tile 快捷设置 下拉", advanced = ADVANCED)
    }
    page(Dest.POWER, PROFILES, { str(R.string.saved_profiles) }, "custom presets clock profiles 配置", ADVANCED) {
        row(R.string.new_profile, "add custom profile 新建")
        row(R.string.back_up_or_restore, "import export profiles 导入 导出")
        row(R.string.delete_all_saved_profiles, "remove profiles 清除")
    }
    page(PowerTab.FAN, "cooling noise loud rpm 散热 噪音 风扇") {
        row({ str(R.string.profile) }, "fan mode fan speed quiet balanced performance cooling noise 风扇模式 转速 静音", section = { str(R.string.fan) })
        row(R.string.control_style, "fan curve hold temperature 温控", R.string.profile, advanced = CUSTOM_FAN)
        row(R.string.target_temperature, "fan hold temp 目标温度", R.string.control_style, R.string.profile, CUSTOM_FAN)
        row(R.string.fan_curve, "custom fan speed rpm graph 自定义风扇 转速", R.string.profile, advanced = CUSTOM_FAN)
        row(R.string.protect_the_battery, "fan battery heat temperature 电池温度", R.string.profile, advanced = CUSTOM_FAN)
        row(R.string.curve_options, "fan", R.string.profile, advanced = CUSTOM_FAN)
        row(R.string.shift_curve, "fan offset 风扇", R.string.curve_options, R.string.profile, CUSTOM_FAN)
        row(R.string.in_the_panels_fan_menu, "fan tile modes 风扇")
        row(R.string.show_thors_own, "stock fan default fan 默认风扇")
    }
    page(PowerTab.GAMES, "per game profile app profile 单独设置") {
        row(R.string.per_game_settings, "game profiles app settings each game 单独设置 每个游戏")
        row(R.string.banner_when_settings_switch, "notification popup message 提示 横幅")
        row(R.string.your_games, "game list my games 游戏列表")
        row(R.string.add_game, "new game library 添加")
        row(R.string.gyro_aiming, "gyroscope motion controls tilt aim 体感 陀螺仪", R.string.your_games, R.string.games)
        row(R.string.activation_button, "gyro hold 陀螺仪", R.string.your_games, R.string.gyro_aiming)
        row(R.string.sensitivity, "gyro aim speed deadzone 陀螺仪 死区", R.string.your_games, R.string.gyro_aiming)
        row(R.string.invert_y_axis, "gyro inverted flip 反转 陀螺仪", R.string.your_games, R.string.gyro_aiming)
        row(R.string.test_gyro, "gyroscope try motion 陀螺仪", R.string.your_games, R.string.gyro_aiming)
    }
    page(PowerTab.OVERLAY, "hud osd monitoring 悬浮窗") {
        row(R.string.in_game_overlay, "fps counter fps display show fps hud osd cpu gpu temperature monitor 帧率显示 帧数 监控")
        row(R.string.position, "overlay move place corner 位置", section = R.string.in_game_overlay)
        row(R.string.layout, "overlay one line block", section = R.string.in_game_overlay)
        row(R.string.size, "overlay bigger smaller scale text 大小", section = R.string.in_game_overlay)
        row(R.string.opacity, "overlay transparency transparent 透明", section = R.string.in_game_overlay)
        row(R.string.quick_menu, "quick access in game menu 快捷菜单")
        row(R.string.in_game_quick_menu, "quick access menu 快捷菜单")
        row(R.string.shown, "overlay fps cpu gpu ram temperature battery timer 帧率 温度 内存", section = R.string.in_game_overlay)
    }
    page(Dest.BOTTOM_SCREEN, words = "panel second screen lower screen assistant 面板 副屏") {
        row({ str(R.string.replace_androids_recent_apps) }, "recents multitasking task switcher app switcher 最近任务 多任务 后台", listOf(R.string.media_island))
        row(R.string.media_island, "music spotify now playing 音乐")
        row(R.string.show_playback_controls, "music spotify media player now playing song 音乐 播放")
        row(R.string.notification_access, "music media 音乐 通知", R.string.show_playback_controls)
        row(R.string.show_on_the_panel, "panel readings 面板")
        row(R.string.network_speed, "wifi internet download speed 网速")
        row(R.string.battery_time_left, "battery remaining estimate 续航 剩余")
        row(R.string.bluetooth_and_wi_fi_icons, "status icons connection 图标", R.string.show_on_the_panel, advanced = ADVANCED)
        row({ str(R.string.ayn_button) }, "ayn key panel button 按键", listOf(R.string.opening))
        row(R.string.use_this_panel_for_the_ayn_button, "replace stock panel ayn key 原版面板", R.string.opening)
        row(R.string.keyboard, "typing type game touchpad 打字 输入法", R.string.opening)
        row(R.string.use_it_for_every_text_field, "keyboard default input typing 输入法", R.string.keyboard)
        row(R.string.layout, "keyboard qwerty azerty qwertz russian language letters 键盘布局", section = R.string.keyboard)
        row(R.string.position, "keyboard place middle bottom full screen 键盘位置", section = R.string.keyboard)
        row(R.string.swipe_typing, "keyboard glide gesture slide 滑行 输入法", R.string.keyboard)
        row(R.string.theme, "keyboard colors dark light 键盘主题 键盘颜色", section = R.string.keyboard)
        row(R.string.accent, "keyboard color 键盘 强调色", section = R.string.keyboard)
        row(R.string.vibrate_on_key_press, "keyboard vibration haptic haptics rumble 震动 按键振动", R.string.keyboard)
        row(R.string.type_with_the_controller, "keyboard gamepad buttons typing input 手柄 打字 输入", R.string.keyboard)
        row(R.string.keyboard_touchpad, "mouse trackpad cursor touch 鼠标", R.string.keyboard)
        row(R.string.number_of_touchpads, "touchpad trackpad two one mouse steam deck 触控板 鼠标", R.string.keyboard)
        row(R.string.opening, "panel start page")
        row(R.string.opens_on, "panel start page first page 起始页", R.string.opens_on_settings, R.string.opening)
        row(R.string.reopen_on_the_last_tile_page, "panel tiles page remember 记住")
        row(R.string.panel_buttons, "panel tasks edit", advanced = ADVANCED)
        row(R.string.recent_apps_button, "panel recents tasks 最近任务", R.string.panel_buttons, advanced = ADVANCED)
        row(R.string.edit_button, "panel edit", advanced = ADVANCED)
        row(R.string.readouts, "panel readings 读数")
        row(R.string.measure_the_games_own_fps, "fps counter accurate real fps frame rate 帧数", advanced = ADVANCED)
        row(R.string.cpu_speed_readout, "cpu mhz clock 频率", advanced = ADVANCED)
        row(R.string.temperature_unit, "celsius fahrenheit degrees 摄氏 华氏 温度")
    }
    page(AssistantTab.APPEARANCE, "look theme skin design 主题 美化") {
        row(R.string.style, "ayn look panel design 样式")
        row(R.string.font, "letters typeface text pixel retro 字体 像素")
        row(R.string.theme, "colors dark light palette skin 颜色 深色 浅色 配色")
        row(R.string.background, "theme custom color 主题颜色", section = R.string.theme)
        row(R.string.cards, "theme custom color 主题颜色", section = R.string.theme)
        row(R.string.text, "theme custom color 主题颜色", section = R.string.theme)
        row(R.string.colour, "theme one color 主题颜色", section = R.string.theme)
        row(R.string.accent, "theme accent color highlight 主题颜色 强调色", section = R.string.theme)
        row(R.string.wallpaper, "background picture image 背景 图片")
        row(R.string.panel_photo, "wallpaper background picture image 背景 图片", R.string.wallpaper)
        row(R.string.dim_and_blur, "wallpaper darken 壁纸", R.string.wallpaper)
        row(R.string.remove_wallpaper, "delete background 背景", R.string.wallpaper)
        row(R.string.transparency_and_blur, "opacity glass see through 透明 模糊")
        row(R.string.background_transparency, "panel opacity see through 透明")
        row(R.string.background_blur, "panel glass 模糊")
        row(R.string.card_transparency, "panel opacity 透明")
        row(R.string.oled_protection, "burn in burn-in 烧屏")
        row(R.string.pixel_shift, "burn in oled 烧屏")
        row(R.string.dim_when_idle, "burn in oled darken brightness 烧屏 变暗")
        row(R.string.bottom_screen_off_when_idle, "turn off bottom screen timeout oled 息屏 熄屏", R.string.oled_protection)
    }
    page(AssistantTab.EDIT_PANEL, "tiles rearrange customize move add tile layout widgets 磁贴 自定义 布局") {
        row(R.string.tile_names, "labels icons 名称", part = PanelPart.TILES)
        row(R.string.columns, "tiles grid", part = PanelPart.TILES)
        row(R.string.rows, "tiles grid", part = PanelPart.TILES)
        row(R.string.frame_time_graph, "fps chart frametime 帧时间", part = PanelPart.FPS)
        row(R.string.stick_lights_2, "brightness slider led rgb", part = PanelPart.BRIGHTNESS)
        row(R.string.swap_screens, "button switch screens", part = PanelPart.SCREENS)
        row(R.string.confirm_before_switching_to_top_only, "bottom screen off ask", part = PanelPart.SCREENS)
        PanelDetail.entries.forEach { d -> row({ d.title }, section = { d.part.title }, part = d.part) }
    }
    page(AssistantTab.SWAP_SCREENS, "switch screens flip displays 切换屏幕") {
        row(R.string.apps_that_stay_where_they_are, "swap screens keep pin 固定")
    }
    page(AssistantTab.HOME_TOP, "launcher default home frontend 启动器 桌面")
    page(AssistantTab.HOME_BOTTOM, "launcher default home frontend 启动器 桌面")
    page(Dest.SHORTCUTS, words = "hotkeys buttons remap mapping 快捷键 按键映射") {
        row(R.string.buttons, "remap mapping home back ayn l1 r1 l2 r2 select start hotkey 按键 映射")
        row(R.string.button_combinations, "combo hotkey 组合键")
        row(R.string.a_button_or_a_combination, "add shortcut combo hotkey screenshot button 组合键 添加")
        row(R.string.controller, "gamepad joystick deadzone 手柄 死区")
        row(R.string.buttons_look_like, "nintendo xbox playstation glyphs abxy 图标")
        row(R.string.buttons_work_like, "controller layout nintendo xbox swap ab abxy 手柄布局 交换")
        row(R.string.vibrate, "vibration haptic haptics rumble 震动", R.string.controller)
        row(R.string.press_home_twice_to_go_home, "home lock accidental home 防误触", R.string.controller)
        row(R.string.triggers, "analog digital l2 r2 trigger mode deadzone 线性 扳机键 死区", R.string.controller)
        row(R.string.system_vibration_2, "vibration haptic haptics rumble motor 震动 马达")
    }
    page(Dest.CAPTURE, words = "recording video clip gallery 录屏 截屏") {
        row(R.string.instant_replay_2, "record clip video capture screen recorder 录屏 录像 回放", R.string.screenshots)
        row(R.string.record, "replay always games only 录屏", R.string.instant_replay_2)
        row(R.string.length, "replay clip duration minutes seconds 时长", section = R.string.instant_replay_2)
        row(R.string.quality, "replay video resolution bitrate 画质", section = R.string.instant_replay_2)
        row(R.string.audio, "replay sound microphone mic 声音 麦克风", section = R.string.instant_replay_2)
        row(R.string.screenshots, "capture 截屏")
        row(R.string.screenshot_captures, "screenshot top bottom both screens 截屏")
        row(R.string.join_both_screens_2, "screenshot combine stitch merge 截屏 拼接")
        row(R.string.save_folders, "directory location sd card path 目录 存储")
        row(R.string.clips, "save folder video directory 目录", section = R.string.save_folders)
    }
    page(Dest.SLEEP, words = "standby suspend 休眠 待机") {
        row(R.string.manage_sleep, "standby drain 休眠 待机")
        row(R.string.when_to_sleep, "timeout delay")
        row(R.string.sleep_after, "timeout delay screen off minutes 延迟 息屏")
        row(R.string.only_below_a_battery_level, "sleep battery percent 电量")
        row(R.string.battery_below, "sleep battery level percent 电量", R.string.only_below_a_battery_level, R.string.when_to_sleep)
        row(R.string.only_when_not_charging, "sleep charger plugged 充电")
        row(R.string.only_at_certain_times, "sleep schedule night hours 定时")
        row(R.string.from, "sleep schedule start time 开始", R.string.only_at_certain_times, R.string.when_to_sleep)
        row(R.string.until, "sleep schedule end time 结束", R.string.only_at_certain_times, R.string.when_to_sleep)
        row(R.string.during_sleep, "standby")
        row(R.string.turn_off_wi_fi, "wifi wlan sleep 无线 网络")
        row(R.string.tailscale, "vpn sleep", R.string.turn_off_wi_fi, R.string.during_sleep)
        row(R.string.turn_off_bluetooth, "bt sleep")
        row(R.string.turn_off_location, "gps sleep 定位")
        row(R.string.enable_battery_saver, "low power mode sleep 省电", R.string.during_sleep)
        row(R.string.keep_apps_from_waking_it, "doze wake notifications sleep 唤醒")
        row(R.string.pause_the_game, "freeze suspend game sleep 冻结")
        row(R.string.pause_other_apps, "freeze apps background sleep 冻结 后台")
        row(R.string.slow_down_the_processor, "cpu clocks sleep 降频", R.string.during_sleep)
        row(R.string.turn_the_thor_off_at, "shutdown shut down power off battery 关机")
        row(R.string.lid, "close hinge hall sensor 合盖", R.string.during_sleep)
        row(R.string.stay_asleep_with_the_lid_closed, "lid close wake 合盖", R.string.lid, R.string.during_sleep)
        row(R.string.charge_with_the_lid_closed, "lid close charging 合盖 充电", R.string.lid, R.string.during_sleep)
        row(R.string.sleep_history, "log drain")
        row(R.string.last_sleep, "log woke wake drain", R.string.sleep_history)
    }
    page(Dest.SLEEP, SubPage.BATTERY.name, { SubPage.BATTERY.title }, "standby drain usage 掉电 耗电 待机")
    page(Dest.SLEEP, SubPage.ACTIVITY.name, { SubPage.ACTIVITY.title }, "sleep log history wake 记录 日志") {
        row(R.string.copy_diagnostics, "sleep logs debug report 日志", advanced = ADVANCED)
    }
    page(Dest.LIGHTS, words = "rgb led leds joystick light stick lights 灯效 彩灯") {
        row(R.string.manage_lights, "rgb led turn off lights 灯效 关灯")
        row(R.string.sticks, "rgb left right joystick led off 左 右")
        row(R.string.brightness, "rgb led lights stick dim 灯光亮度")
        row(R.string.effect, "rgb led rainbow breathing pulsing static dynamic 灯效 彩虹 呼吸")
        row(R.string.colours, "rgb led same each stick 颜色 灯色", R.string.effect)
        row(R.string.screen_area, "ambilight dynamic screen colors", R.string.effect)
        row(R.string.look, "rgb led lights 灯效")
        row(R.string.colour, "rgb led hex pick color 颜色 灯色", section = R.string.look)
        row(R.string.left_2, "rgb left stick color 左摇杆", section = R.string.look)
        row(R.string.right, "rgb right stick color 右摇杆", section = R.string.look)
        row(R.string.speed, "rgb effect animation fast slow", section = R.string.look)
        row(R.string.while_charging, "rgb lights charge battery level 充电灯", R.string.look)
        row(R.string.while_gaming, "rgb lights in game off 游戏时", R.string.look)
        row(R.string.flash_on_replay_save, "rgb lights replay blink 闪烁", R.string.look)
        row(R.string.presets, "rgb lights saved looks 预设")
        row(R.string.save_as_new, "rgb preset keep 保存", R.string.presets)
    }
    page(Dest.LIGHTS, PRESETS, { str(R.string.all_presets) }, "rgb lights saved looks rename delete 预设") {
        row(R.string.built_in, "rgb preset")
    }
    page(Dest.SYSTEM, words = "general settings about 通用 关于") {
        row(R.string.appearance, "app look")
        row(R.string.app_theme, "dark mode night light black white 深色模式 夜间 浅色")
        row(R.string.language, "english chinese 中文 英文 translate")
        row(R.string.translation, "wording report wrong", R.string.language)
        row(R.string.sounds, "app sound effects mute clicks 音效 声音")
        row(R.string.advanced_settings, "expert developer pro tuning 高级 专家")
        row(R.string.updates, "upgrade check new version 升级 检查更新")
        row(R.string.version, "update build 版本")
        row(R.string.channel, "beta nightly stable update 测试版", R.string.updates)
        row(R.string.download_updates_automatically, "auto update upgrade 自动更新", R.string.updates)
        row(R.string.screens, "display panel oled 显示")
        row(R.string.ultra_black, "oled black display dark contrast 黑色", R.string.screens)
        row(R.string.color_strength, "saturation vivid display colour 色彩 鲜艳 饱和度")
        row({ str(R.string.better_speakers) }, "sound audio bass louder dolby volume 音质 扬声器 音响", listOf(R.string.volume_buttons_change_both_screens))
        row(R.string.equalizer, "eq sound bass treble voices audio 音效 低音", R.string.better_speakers)
        row(R.string.volume_buttons_change_both_screens, "link volume sound audio 音量 同步")
        row(R.string.backup_reset, "import export 备份")
        row(R.string.save_config, "backup export settings 备份 导出")
        row(R.string.load_config, "restore import backup settings 恢复 导入")
        row(R.string.run_setup_again, "wizard onboarding tutorial 向导")
        row(R.string.reset_start_fresh, "factory default wipe clear restore defaults 重置 恢复默认")
        row(R.string.about, "discord website github links credits 官网")
        row(R.string.copy_report_for_a_bug, "bug problem issue feedback log 反馈 错误")
    }
    page(SystemPage.ACCESS, "access grant allow root overlay usage 授权") {
        Grant.entries.forEach { g -> row({ accessTitle(g) }, "permission access allow 权限 授权") }
    }
    page(SystemPage.HEALTH, "temperature storage hardware specs info 硬件 温度") {
        row(R.string.battery_health, "battery wear capacity degradation 电池 损耗")
        row(R.string.design_capacity, "battery mah 电池容量")
        row(R.string.charge_cycles, "battery wear cycle count 循环")
        row(R.string.temperature, "battery heat hot 电池", section = R.string.battery_health)
        row(R.string.storage, "ssd flash wear disk space 存储")
        row(R.string.written_since_setup, "ssd flash wear storage tbw 写入")
        row(R.string.stop_wi_fi_debug_logging, "wifi log flash writes 日志", R.string.storage)
        row(R.string.charging_2, "charger watt usb 充电器")
        row(R.string.port, "usb charger power delivery 接口", section = R.string.charging_2)
        row(R.string.displays, "screen resolution hz 屏幕 分辨率")
        row(R.string.cooling_2, "fan temperature heat 散热")
        row(R.string.fan, "rpm speed 转速", section = R.string.cooling_2)
        row(R.string.temperatures, "cpu gpu heat hot 温度")
        row(R.string.board_2, "temperature heat 主板", section = R.string.cooling_2)
        row(R.string.spec_sheet, "ram cpu gpu android model 配置 内存")
        row(R.string.chip, "soc snapdragon processor 处理器 骁龙")
    }
    page(SystemPage.DIAGNOSTICS, "logs debug report 日志 调试", ADVANCED) {
        row(R.string.reports, "logs debug 日志")
        row(R.string.copy_power_diagnostics, "logs debug report 日志")
        row(R.string.copy_lights_diagnostics, "logs debug report rgb 日志", R.string.reports)
        row(R.string.bottom_screen_panel, "helper status reconnect")
        row(R.string.panel_helper, "daemon service status reconnect 重新连接")
        row(R.string.root_access, "root status pserver")
        row(R.string.stock_assistant, "ayn panel status")
        row(R.string.displays_ayn_thor, "resolution id")
        row(R.string.app_version, "build number package")
    }
    if (Thor.underTest()) page(SystemPage.PROBLEM_REPORT, "bug issue feedback log 反馈 错误") {
        row(R.string.record_this_problem, "bug log 记录")
        row(R.string.what_failed, "bug broken 故障")
        row(R.string.check_this_device, "test 检查")
        row(R.string.run_self_check, "test 检查")
    }
    page(SystemPage.CHANGELOG, "what's new release notes history news 新功能")
    page(SystemPage.CREDITS, "license licence open source fonts gpl 许可")
}
