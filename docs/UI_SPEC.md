# Voimathor UI spec

How every part of Voimathor looks and reads: the top-screen app, the setup wizard with its bottom-screen companion, the
bottom panel and the in-game overlay. It describes the current code, which can be ahead of the latest release. When the
code and this file disagree, one of them is wrong.

The app's look follows Cocoon, the launcher on both Thor screens: a category rail on the left, cards of
rows on the right, light surfaces, one blue accent and pill controls. Target: the AYN Thor top screen, 1920x1080 at
369 dpi (832x468 dp, about 832x420 dp after the system bars, the size the screenshot tests render), and the bottom
screen at about 468 dp wide. Input is touch and the built-in gamepad.

## Glossary

Every surface uses these words, in this order. Name settings with the short, common terms players know from gaming apps
(such as Gyro aiming, Custom, Sensitivity, Invert Y-axis), rather than plain-word descriptions.

| Thing | Words |
|---|---|
| Gyro aiming | Gyro aiming (Off, Always, While held; Activation button, Sensitivity, Invert Y-axis) |
| Test gyro | "Hold R2, release to shoot", "Best 120", "New best!", "Play again" |
| Power modes | Auto, Battery saver, Balanced, Max, Custom |
| Underclocks | "Small underclock", "Medium underclock", "Large underclock"; only Small, Medium, Large in a row titled Underclock |
| Fan modes | Auto, Quiet, Balanced, Performance, Custom, Thor's own |
| Custom fan on the panel | "Custom": one steady speed, set with the slider (0% is Off) |
| Vendor modes on the panel | Shown under the subtitle "Thor's own" while Voimathor does not manage power or fan |
| Off | "Off", never "Turned off" |
| AYN button | "Press" opens or closes the panel and "Hold" turns the bottom screen off unless the player picks something else in Shortcuts, "Press twice" does nothing until they do. Always "AYN button", never "AYN key" |
| Home Lock | "Home Lock" on the panel, as AYN names it; "Press Home twice to go home" in the app |
| Keyboard | "Keyboard" for the bottom screen's own, with "Type", "Game" and "Touchpad"; "Android's keyboard" for the player's |
| Seal | Voima. The app is Voimathor; "Thor" means the console |
| Paths | `Bottom screen > Appearance`, with ">" as the only separator |
| Missing reading | "–" (en dash), in muted text |

## Languages

- App text lives in `app/src/main/res/values/strings.xml`, and in Simplified Chinese in `app/src/main/res/values-zh-rCN/strings.xml`. Code reads
  it with `str(R.string.name)` (`core/Words.kt`). A text without a translation shows in English.
- A text that counts something is a `plurals`, read with `plural(R.plurals.name, count)`: Russian has three forms. A text is
  a whole sentence, never a piece that code sticks to another one, and starts and ends without a space. `listed` joins names.
- `tiles` and `pages` are only used inside `x_on_x`, so a language can give them the case that sentence needs.
- The panel changes capitals in English only (`PanelStyle`). Other languages write each text as it should show.
- A new language needs `values-<language>/strings.xml`, `sleep_log.xml` and `power_problems.xml`, a line in `AppLanguage`,
  one in `res/xml/locales_config.xml` and its folder's name in `localeFilters` in `app/build.gradle.kts`. `LanguagesTest`
  checks its placeholders and plural forms, and `SHOT_LANGUAGE` in the screenshot tests renders it.
- Don't keep text in a `val` that is made once: it would stay in the old language after a switch. Use a getter, or keep
  the string's id. The app's window stays open through a switch (`FollowsLanguage`), so text in a `remember` needs
  `LocalLanguage.current` as a key, and a `semantics` block gets its text from outside it (`LanguageInPlaceTest`). Don't compare shown text in code; compare ids.
- System > Appearance > Language and the first step of setup offer Follow system (the default), English and 简体中文, each
  under its own name (`AppLanguage`, which also has the hello Voima says in it). In System they are a list that opens under
  the row, in two columns on the top screen and one on the bottom screen. A pick closes it.
  Android stores the pick. Backups include it. While another language than English shows, a Translation row opens
  the public issues page, where players report wording. No text calls a language experimental.
- `Words` asks Android for the picked language. The application's own resources don't have it while Voimathor's keyboard is
  the selected input method: Android then gives the process the Thor's language
  and reports no change. So it asks again when the Thor is unlocked and each time the panel or keyboard opens.
- Bug reports, diagnostics and the changelog's notes are English in every language. The sleep activity log is stored in
  English and shown in the player's language, and so is why an update failed (`EnglishLines`).
- Dates and the panel's clock follow the app's language (`Words.locale`), in the order that language has.
- Chinese names for the Thor's and Android's own settings are the ones those use themselves.

| English | 简体中文 |
|---|---|
| Bottom screen, top screen | 下屏、上屏 |
| Panel, tile | 面板、磁贴 |
| Power, Performance | 电源、性能 |
| Power mode, Android's Battery Saver | 电源模式、省电模式 |
| Auto, Battery saver, Balanced, Max, Custom | 自动、省电、均衡、最大、自定义 |
| Small, medium, large underclock | 小幅降频、中幅降频、大幅降频 |
| Equalizer: Bass, Voices, Treble, Soft | 均衡器：低音、人声、高音、柔和 |
| Quiet, Thor's own | 安静、Thor 默认 |
| Capture, Instant replay | 截图录制、即时回放 |
| Sleep, Lights, Stick lights | 睡眠、灯光、摇杆灯 |
| Overlay | 悬浮窗 |
| Stable, Nightly | 稳定版、每夜版 |
| Direct Power Supply, Charge limit | 充电分离、充电限制 |
| Controller Layout, Auto-lock | 手柄风格、触摸切换 |
| Home Lock, Press Home twice to go home | Home 键防误按、按两次 Home 键返回主屏幕 |
| Triggers: Analog, Digital, Both | 扳机：模拟、数字、双模 |
| Gyro aiming | 陀螺仪瞄准 |
| Night Light, Both (screens) | 护眼模式、双屏 |
| Press (a button), tap (a screen) | 短按、点按 |

## Principles

1. **Controls, not decoration.** No hero images, gradients or animated backgrounds on the pages. The one place with a
   picture is the app bar, where each section has its own scene with Voima in it (see "Shell"). Rows and cards stay plain.
2. **One row, one setting.** A row is a title and its control on the right. Add one short line under a row only when
   the title alone would be misread, or to say something the person must know (a warning, a missing permission, a
   state that changes what the control does). Never repeat the title, the caption or the page name.
3. **Every row has an icon.** One plain symbol for what the row is about, on its left, in rows that open something and
   rows with a control alike. A card never mixes rows with and without icons. Rows for an app have the app's own icon.
   Edit panel's own controls, setup and plain readings go without.
4. **One order everywhere.** In a set of choices, the one that decides by itself comes first (Follow system, Auto, Default,
   Ask every time), then the rest from low to high, with Off or Never as the lowest. What stands outside the scale comes last
   (Custom, Thor's own, the fan's Off). Sliders grow to the right. A switch stands at the right of its row. In a pair of buttons the
   main one is on the right and Cancel or Back to its left, at the right edge of a dialog or editor. The panel, setup and the
   quick menu follow the same order.
5. **Everything in the app is reachable with the D-pad and stick** and shows the focus mark when focused. Nothing is hover- or
   long-press-only. B goes up one level, L1/R1 switch sections and Y opens the search. Rows that only show data are not focus stops. Navigation is
   divided into areas (`ui/components/FocusAreas.kt`: header, side menu, tabs, sub-page header, content, editor panes, dialogs and
   setup's header, step and footer):
   - Left and right stay inside the current row or choice group and stop at both ends while the stick or D-pad is held; sliders and
     steppers keep left and right for their value.
   - Holding a direction keeps moving through a list until its end and stops at the area's edge.
   - Leaving an area takes a new push at its edge and always lands in the same neighbour: Left goes to the side menu, Up from tab
     content goes to the tabs, Up from a sub-page goes to its back pill, and Up from the top of the rail goes to the search, with Close to its right.
   - Coming back to an area or choice row returns to the item that was focused there.
   After a touch no control has the focus: the page or dialog itself holds it then (`holdsFocus`), so A or the D-pad brings the mark
   back, and in a dialog Y does nothing. A direction that is held on moves on from there. The bottom panel is touch-only: its overlay window stays
   non-focusable (`FLAG_NOT_FOCUSABLE`) so controller input never leaves the running game, and nothing on it takes the focus or shows a mark.
6. **One entry point per setting in the app.** A setting lives on exactly one page of the top-screen app. The bottom
   panel keeps its own shortcuts to the same store, for use while playing.
7. **State is shown, not implied.** The power mode in effect, and why it differs from the pick, shows on Home.
8. **Calm copy.** Sentence case, no all-caps labels, few exclamation marks (the wizard's finish title has the only one
   on the top screen). Voima is the exception: where Voima speaks (the Display 4 companion and the speech bubbles) the
   voice is warm and chatty.

## Tokens (`ui/theme/Theme.kt`)

| Role | Light | Dark | Use |
|---|---|---|---|
| Surface | `#E4E5EA` | `#181818` | page background, metric tiles, hairlines |
| Raised | `#F8F9FB` | `#232323` | cards, the selected rail item |
| Sunken | `#D6D8DE` | `#303030` | pill tracks, secondary buttons |
| Lift | `#FFFFFF` | `#484848` | the selected chip, a stepper's value |
| Border | `#C6C9D0` | `#505050` | unpicked card outlines |
| Text | `#1B1C20` | `#EDEDED` | primary text and icons |
| Muted | `#5A5E66` | `#B8B8B8` | detail lines, captions |
| Accent | `#4A8FF0` | `#6EA8FF` | focus ring, icons, switch on, picked-card border |
| AccentFill | `#2F74D8` | `#2F74D8` | fills behind white text: primary buttons, selected chips (white on it is 4.6:1) |
| Ok / Warn / Error | `#2E9E63` / `#C48A14` / `#D24C4C` | `#5BCB93` / `#E8B04A` / `#FF8585` | status dots; light Warn is never text on a light surface |
| ErrorFill | `#C24141` | `#C24141` | danger buttons behind white text |

System > Appearance > App theme offers Follow system, Light and Dark. Follow system is the default. Backups include the choice. The dark one keeps the accent hue on neutral dark greys that get lighter as a surface rises; text and muted text meet WCAG AA on every surface in both (`VoimaColorsTest`). The notice chip, the quick menu and the setup companion on the bottom screen follow it; the in-game overlay keeps its own dark scrim, and the bottom panel its own themes. Radii: cards 20 dp, rows 18 dp, picker cards 16 dp, controls are full pills.

## Movement (`ui/Motion.kt`)

- **The first frame answers.** A press shows under the finger at once, also in a list that can scroll. A switch, slider or choice
  shows the pick before Android has it (`PanelAnswer.kt`), and goes back when Android hasn't followed after 1.5 s.
- **Everything turns around from where it is.** A second press during a movement counts and never restarts the first.
- **One family.** `answer` 150 ms for what follows a finger, `enter` 200 ms, `exit` 130 ms, and the springs `follow`, `slide`,
  `travel` and `lift`. Don't add a duration or spring of your own. Setup's scenery and Voima have their own clocks.
- **Read a moving value in layout or drawing**, never in composition, and stop when nobody sees it.

## Type

Nunito everywhere in the app, with tabular figures for numbers.

| Style | Size / weight | Use |
|---|---|---|
| Title | 26 sp / 800 | page and step titles (the header uses it at 20 sp) |
| Heading | 18 sp / 800 | card headings, sub-page titles |
| RowTitle | 16 sp / 800 | row titles |
| Body | 15 sp / 600 | option text, notes (BodyStrong: 800) |
| Caption | 14 sp / 800, muted | section caption above a card |
| Muted | 13 sp / 700 | the line under a row |
| Label | 13 sp / 800 | chip and badge text |
| Metric | 18 sp / 800 | live numbers on metric tiles |

Units come from one formatter, `ui/Format.kt`, shared with the panel: no space before % and °C ("38%", "77°C"), a
space before every other unit ("8.6 W", "2457 MHz", "3.1 GB"). CPU and GPU clocks are always MHz. Durations are in
minutes ("5 min", not "300 s"). Charging shows as "Charging 2.6 W", never as a negative number.

## Shell

```
 Voimathor        ~ the section's own scene ~              [Voima]    (x)
+----------------------+-------------------------------------------------+
| (icon) Home          | Caption                                         |
| ┌──────────────────┐ | ┌─────────────────────────────────────────────┐ |
| │(icon) Bottom scr.│ | │ Title                            [control] │ |
| └──────────────────┘ | │─────────────────────────────────────────────│ |
| (icon) Power         | │ Title                           value   >  │ |
| (icon) Capture       | └─────────────────────────────────────────────┘ |
| (icon) Sleep         |                                                 |
| (icon) Lights        |                                                 |
| (icon) System        |                                                 |
+----------------------+-------------------------------------------------+
```

- **App bar:** 44 dp: "Voimathor", Voima, a magnifier that opens the search (see "Search"), and a plain X that closes the window only; the services keep
  running. Neither has a disc behind it, which would hang over the edge of the ground. On the compact icon-only rail it shows the page name instead, because the rail no longer names it. Behind it is
  the place the section is in, from setup's step about the same thing (`ui/AppPlaces.kt`): the coast (Home), a rainbow
  (Bottom screen), windmills (Power), ice floes (Shortcuts), sunset (Capture), night (Sleep), two glows (Lights, with Voima lit in the stick
  colors) and snowy peaks (System). The page color rises into it as the ground Voima stands on. The dark theme dims the
  scenes, and Android's status bar takes the color of the sky. The left of the bar stays empty behind the name.
- **Light on the page:** the scene's own pale color lies over the page under the bar and is gone at 62 % of its height. On
  Lights it is the colors the sticks have, from the left and the right. It stays behind the rail and the cards, and pale
  enough in the light theme that the grey headings keep 4.5:1. After a switch a few specks of the place blow through behind
  the cards (spray, petals, gusts, bubbles, embers, stars, snow) and are gone after 2.2 s.
- **Switching sections:** the next place arrives in setup's way for it, Voima goes along (rolls, tumbles, dives or floats down)
  and the page comes in from the same side, while the rail's mark glides to the new item. The page answers from the first
  moment, and everything is still after 2.2 s, so an open page draws nothing.
- **Rail:** Home, Bottom screen, Power, Shortcuts, Capture, Sleep, Lights, System. The selected item is a raised pill with an
  accent icon and label. D-pad Right enters the content; L1/R1 switch sections anywhere.
- **Content:** a column capped at 900 dp. Sections are a caption over one raised card; rows are separated by hairlines.
- **Sub-pages** open from a NavRow and start with a back pill naming the parent ("‹ Bottom screen"). The back pill's
  arrow (`AutoMirrored.KeyboardArrowLeft`) and the NavRow's arrow (`AutoMirrored.KeyboardArrowRight`) are a pair.

### Search

- The magnifier and Y open it over any page but Edit panel, which has the whole screen. The page stays as it is under it. B, or a touch beside it, closes it.
- One field with the results under it while typing, twenty at most: the section's icon, the setting's name and the page it is on.
  Nothing found is one line. Search on the keyboard opens the first result. The card ends above the keyboard, and the results scroll in what is left.
- `allSettings()` (`ui/search/SettingsList.kt`) has every row and section with the words players use for it. A new row needs a line there;
  `SettingsSearchTest` names the one that has none. Names count in every language, whichever is on, and one typing mistake in a word is forgiven.
  A page or main switch comes before a detail, and while Advanced settings are off their rows come after those that work at once.
- A result opens its page and what the row is folded into, scrolls to it, gives it the focus and lights it up for a moment. A row that isn't there
  leads to the switch or section it needs, and one of Advanced settings, while they are off, to that switch. B returns to the page the search was opened from.
- What is typed is not stored, logged or sent, and the field asks keyboards to learn nothing from it. The list is made when the search opens.

### Compact width (the bottom screen)

Below 600 dp of screen width (`compactWidth()` in `Components.kt`; the app on the 468 dp bottom screen):

- the rail shows icons only (68 dp);
- side-by-side layouts stack: the Bottom screen panel card and Appearance put their preview above the controls. A panel preview (`PanelPreview`) is a picture that holds no focus targets, so the D-pad passes over it to the next control;
- chip groups (`ChoiceChips`) wrap onto more lines instead of scrolling, so no chip sits off screen;
- Home's four stat tiles go two by two;
- the wizard's shortcut sheet is one column, its picker cards stack, and badges replace parenthesised text
  ("Recommended" is a badge, not "(Recommended)");
- a row whose control does not fit beside its title puts the control under the title.

## Components (`ui/components/Components.kt`)

- **Focus mark:** a 16% accent tint behind the element and a 2.5 dp accent ring. Rows draw it 12 dp past their sides
  and 3 dp past top and bottom (`RowFocusOutset`). Accent-filled buttons and selected chips draw it 4 dp outside their
  fill (`FilledFocusOutset`). Selection is never shown with the focus tint: picked cards get a 2 dp accent border and a
  radio or check, so a picked card and a focused one cannot be confused. After any change to focus drawing, rows,
  buttons, chips or layout, render `ScreenTourFocusTest`, `FocusMarkGeometryTest` and `ScreenTourBottomTest` and look at
  the PNGs.
- **SettingRow:** 46 dp minimum, title left, control right; the whole row is the focus target.
- **ToggleRow:** a SettingRow with a pill switch.
- **ChoiceRow:** up to four short options as a segmented pill; longer lists as a dropdown that opens inline under the
  row (no popup, so focus is never trapped). Language is always such a list, in two columns when there is room.
- **ChoiceChips:** the segmented pill on its own, for one choice out of a set. Wraps when compact.
- **CheckChip:** an on/off chip for picking several items. On is AccentFill with a check, off is a sunken pill.
- **NavRow:** title, current value and the right arrow; opens a sub-page.
- **A row for an app** has that app's own icon at 32 dp on its left (`AppIcon`), in Games and Swap Screens. A chosen app that was uninstalled
  stays in its list as "Not installed", so it can be taken out.
- **ActionPill:** the look of a small button on a row whose whole surface is the action (Copy, Add, Allow).
- **Stepper:** `− value +` pill; D-pad Left/Right step while the row is focused.
- **Metric:** muted label over a bold number on a surface tile. Not focusable.
- **StatusDot:** an ok/warn/error dot with a short word. When the row can fix the state, the fix is an ActionPill or a
  button, never the dot.
- **Disabled:** 0.6 alpha on the text; switches stay visible with a muted track.
- **Picker cards** (`ui/assistant/PanelLookPickers.kt`): the panel style cards and the theme swatch grid, shared by
  Bottom screen > Appearance and the wizard's "Pick a look" step.

## Screens

| Screen | Contents |
|---|---|
| Home | **Live stats:** four tiles, CPU temp, Power draw (or Charging), Fan and Battery, one row of four (two by two when compact), then a "Device health" NavRow. **Power mode** chips sit directly under them, above the fold, with one line saying why the mode in effect differs from the pick. **Fan and sleep:** a Fan NavRow ("Auto, 38%") and a Sleep NavRow with its summary. Below that sits an **Archery** NavRow (showing the best score when set) that opens the archery game directly with default gyro settings. The full readings live in Device health. |
| Bottom screen | The panel card: a live preview, "Your panel" with "8 tiles on 2 pages", and Edit panel (Reconnect when the panel is not connected, with the state as a line under the title). Then, on the same page: an Appearance NavRow (style and theme as its value), a Swap Screens NavRow while its tile or the Swap button of the screen modes is on the panel (the apps that stay where they are), a NavRow for the Home app on the top and one on the bottom screen (the app the Home button and the Home shortcuts open there; Android's own first and by default, then Search and the apps; the other screen's app isn't offered; a pick saves and closes), **Media island**, **Show on the panel** (Network speed, Battery time left; Bluetooth and Wi-Fi icons with Advanced settings), **AYN button** (whether this panel has it; the switch says so when another bottom-screen app is installed), **Opening**, **Readouts** (temperature unit). Advanced settings adds Panel buttons and the fps and CPU speed readouts. **Appearance:** A Style card (the two panel styles as picker cards), Font (five sample cards), Theme (Voimathor / Palettes / Stock). Custom has a row for Background, Cards and Text directly below the first group; Custom, Dark and Dark OLED have one for Accent, and One color has only Color. Each opens the color picker under it: a hue bar, and saturation and brightness in one field. No line explains the result: the panel shows it. Then Wallpaper (six of Voimathor's own as small pictures, or a photo), Transparency and blur, OLED protection (Pixel shift, Dim when idle, and Bottom screen off when idle while this panel has the AYN button). **Edit panel** takes the whole screen, without the rail and app bar, and never scrolls as a whole (see "Edit panel" under Bottom panel). |
| Power | Tabs: **Performance** (Manage power, the modes, with the underclocks in a row of their own once one is shown, Auto's frame target and refresh rate; Modes on the bottom panel, two rows of chips that say which modes the panel, the quick menu and the picker offer; the Custom chip and its clock limits, Auto favours, Rest the fastest core, Power limit (a slider from 4 to 15 W with Off at its right end; while a limit is set, a line says that it doesn't work while charging and that some games can still use more), Saved profiles, the clock list and the Quick Settings tile need Advanced settings; Charging: Charge limit, and Direct Power Supply where the Thor has it, the same switch as the tile, with a line on what it does, or with a limit set that the limit turns it on too, and one more when the closed lid pauses it, with a limit only below that), **Fan** (profile chips ending in "Thor's own", so one chip is always selected; the live readings; Custom with its curve, and the preset curves, need Advanced settings), **Games** (per-game settings), **Overlay** (in-game overlay, its elements and look; Quick Access). |
| Shortcuts | **Buttons:** a row for the AYN button, Home, Back and every other button with a shortcut, each with what Press, Hold and Press twice do: in accent when the player picked it, in plain text when it is the Thor's own, "Not set" when it is nothing, "Other apps" when other apps get it (the picker says "Leave to other apps"). On the top screen each has its action's icon. A press on one opens the picker: the Thor's own first, then the actions in groups. A pick saves and closes. Volume, Brightness, Controls to the other screen and Open an app stay open for the screen, chosen in place under their group: As on the panel (for the controls Other screen), Top screen or Bottom screen, and for an app Top screen or Bottom screen. That pick closes. The shortcut then says "Volume up, bottom" or "Controls to the bottom screen". **Combinations:** the list, and Add, which asks to press the buttons. **Controller:** Buttons look like (Nintendo, Xbox, PlayStation: what is on the player's Thor), Buttons work like (Nintendo, Xbox: the panel's Controller layout), Vibrate when a shortcut works, and three of the Thor's own settings that are tiles on the panel too: Press Home twice to go home (Home Lock), Triggers (Analog, Digital, Both) and System vibration. This is the only place with shortcuts. With Home Lock on and a shortcut on holding Home or on Home with another button, the first press of Home says "Press Home again" in the notice banner. |
| Capture | **Instant replay:** the switch, Record (Always or Games only), Length, Quality, Audio. Games only waits for an app from Your games on the top screen. An empty list shows Open Your games in place of the ready message. **Screenshots:** "Screenshot captures" (Ask every time, Top screen, Bottom screen, Both screens), the default the panel's Screenshot tile uses, and joining both screens into one image. **Save folders.** |
| Sleep | Manage sleep; When to sleep (Wait after the screen goes off and the conditions); During sleep (switches, then Pause other apps, whose list with Search opens under the row, and Turn the Thor off at); Lid; Apps and sync (only once a supported sync app is installed); Sleep history (Last sleep with its length, battery use and what woke the Thor; Battery drain and Activity open as pages). |
| Lights | The live stick preview with Manage lights, Sticks (Both, Left, Right, Off), Same for both / Each stick, Brightness; presets; the look (effect, colors with the swatch picker, speed, while charging, while gaming). While gaming needs power to notice a game: without Manage power or usage access, or with another power app installed, one line under it names what is missing, and the row leads to Power or to Android's page. The choice is kept. A Thor Lite doesn't have the row. |
| System | Appearance (App theme with Follow system, Light and Dark; Language, see "Languages"; Sounds, on by default: a press, a switch, going back and moving with the stick or D-pad anywhere in the app, a saved screenshot, and setup's music and sounds); Advanced settings; Updates (Channel follows the installed version until the player picks one; a copy on Nightly stays on Nightly when it installs a full release); Screens (Ultra Black, the Thor's own setting that is a tile on the panel too; only on a Thor whose display driver has it; Color strength, a slider from 50 to 100 % for both screens, in steps of 5); This Thor (Better speakers, off by default, with a line only while another sound app is installed or has the effect, or when it stopped working; plugged into it, on a cable from the row's icon, a small sunken tag under the title: play or pause, "Do It" by underscores as short bars, and Voima on them, asleep while paused and hopping on the beat while it plays, with higher bars and hops while Better speakers works. A finger on the bars moves the song; with the controller the tag is one stop, where A plays or pauses and left and right skip four beats. While another output plays there is no player and the switch says "Only for the Thor's speakers". Under it on the same cable a second tag, Equalizer: Off, Bass, Voices, Treble, Soft and Custom, and with Custom ten sliders below them. Each slider is a stop, where A takes hold and lets go. When it can't work, a few words say why in place of the choices; Permissions, Device health, and Diagnostics with Advanced settings); Backup & reset (Save config, Load config, Run setup again, Reset & start fresh); About (buttons to Discord, the website and GitHub; Copy report for a bug, Changelog, Credits; the version heads Updates). |

### Depth and Advanced settings

Every setting sits on a section's first screen or one page below it; an editor for one item of a list (a game, a saved
profile, a shortcut) may open from that page. Power's tabs switch in place and count as the first screen.

System > Advanced settings (off by default, `advancedSettings` in `voima` prefs and backups) shows the tuning and
diagnostic rows. Off only hides rows: hidden settings keep their values and keep working, and a hidden choice that is
in effect stays visible (the Custom power or fan mode while it runs, a power limit, a game's own Auto favours). Pages read it through
`advanced()` in `ui/components`.

## Setup wizard

Full screen and mandatory on first run. One linear walk with one subject per step:

1. Language (picker cards with each language's own name, and under Follow system the language it gives on this Thor. A pick
   applies at once, in the open window: the scene, the focus and a held direction go on. No flags. The
   cards stand three in a row, four once there are more than six, which holds about ten languages.)
2. Welcome (Follow system, Light or Dark for the app, independent of the panel theme)
3. Access (permissions)
4. Your bottom panel (use Voimathor for the AYN button; music controls on the panel, which asks for notification
   access: root first lifts Android's block on apps from a downloaded APK, so its switch isn't greyed out; without
   root a line says where that block is; beside a picture of the panel's top with the island open on a sample track, "Do It" by underscores, whose
   cover is used with permission; no audio exists)
5. Pick a look (style cards and a scrolling theme strip, with Custom and One color visible if already selected. Fonts, custom
   colors, wallpaper and idle dimming stay in Bottom screen > Appearance.)
6. Your panel (the four ready-made layouts as Edit panel's small pictures, the one in use outlined; Edit panel; and that
   holding a tile opens its settings. A customised panel matches none of the four and only changes with a pick. With both
   screens live, the panel's own Edit button lights up and opens the same editor.)
7. Use both screens (the Keyboard tile, the keyboard for every text field and, while Swap is on the panel, which app stays
   in place, meant for the game launcher; beside a picture of the keyboard, drawn by its own view without starting it).
   The keyboard is off until the player turns it on. Its tile goes behind the others, and the panel turns to its page.
   Setup doesn't offer what the panel already has, such as Swap on the Mode page.
8. Power and fan. With both screens live, the player picks both on the panel: its Performance and Fan tiles light up, and
   the top screen shows what is picked. The controls stand on the top screen instead with one screen, with Manage power off,
   or when the two tiles aren't together on one Settings page. (The power mode, with Auto picked and a line on a first run that it is on; the fan as Auto with a
   Recommended badge, Quiet, Balanced and Performance, as picker cards of even height like Pick a look's. The power mode is
   left out while Manage power is off. Custom shows only when it is in use.)
9. Stick lights (Thor only; the colors, none picked while Manage lights is off)
10. Replay & screenshots (Instant replay and the Screenshot tile target, with a pointer to Always and Games only in Capture)
11. While your Thor sleeps (Manage sleep, Wi-Fi, Bluetooth, location, Battery Saver, Keep apps from waking it and Pause the game).
    On first setup, all except Pause the game are preselected. Reruns show the saved choices.
12. You're all set! (a shortcut sheet, with the keyboard only when it was turned on, and pressing AYN twice only when it
   does something)

Steps that do not apply are left out (Cooling while another power app is installed, Stick lights off a Thor).

- **Scenes:** each step stands in its own place, drawn in the website's style and slowly moving (`ui/setup/SetupScenery.kt`):
  clouds, the coast, snowy peaks, snowfall with an igloo, a rainbow, ice floes, under water, windmills, two glows in the
  dark, sunset, night, and a sunrise with confetti. Display 4 has the same scene behind Voima. With the app's dark theme the
  scenes dim. Lights and Sleep are always night, and their step uses the dark colors in either theme. The footer has no bar
  of its own.
- **Moves:** the next place arrives in its own way in 0.86 s and the step comes in from the same side
  (`ui/setup/SetupMotion.kt`). Voima goes along on a clock of its own and takes a calmer 1.6 s to cross: rolling behind
  clouds or fresh snow, leaping out of a rising sea, tumbling in the wind, asleep on the moon as night comes down, or
  jumping up inside a ring of light. Going back mirrors the sideways ones. The new step answers from the first moment,
  also to several presses in a row.
- **One Voima:** the seal on Display 4 is the one that travels (`SealFlight`). It jumps up off the bottom screen, crosses the
  top one and lands in its place again, as large to the eye on both, and never shows on both at once. What it says pops up
  when it has landed. Going to a step with the live panel it only leaves. The tiny one in a speech bubble is the exception.
- **Sound:** a tune of 36 s goes round under setup at the media volume, without a break (`ui/setup/GaplessLoop.kt`). One sound answers every
  press, and others going back and moving with the stick or D-pad on the top screen (`ui/setup/SetupSound.kt`). A switch that turned
  answers with On or Off instead; one that didn't turn, as on the way to a permission, with the press. A change by the app itself is silent.
  Each place has its own sounds: sea, wind, birds, underwater or crickets. Voima swishes or splashes along, and lands with a plop and a
  call. It fades out over 3 s when setup closes, and in half a second when setup goes behind another app or the screen turns off. The
  speaker button in the header turns it off, and System > Sounds with it. It starts off when something else is already playing.
  Every call that can wait for Android's sound service runs on `SoundThread`, so a press never does. A sound more than 0.4 s late is dropped.
- **Opening:** only on a first run, and once. Voima rolls in, waves under the app's name and jumps off the top screen onto
  Display 4 for the first hello, in 3.6 s. Any button or touch ends it, and does nothing else.
- **Frame:** progress pills with "N of M", the step centred, and a footer mapping each action to a pad button:
  B Back, Y Skip, Start Continue. A step starts with the focus on its first choice, where A picks, and Start goes on from
  anywhere. Down from a step's last row goes to Continue, never to Skip.
  B, Y and Start do the same right after a touch, and A continues, when no control has the focus: setup itself holds it then.
- **Run setup again** (System > Backup & reset) keeps every setting: walking through it without a pick leaves a backup
  exactly as it was. The starter tiles and the suggested power, fan, replay and sleep picks belong to a first run only.
- Changes apply as they are made, so the effect shows at once (the bottom panel restyles as a style or theme is
  picked). "Use Voimathor for the AYN button" is saved at once too. On a first run the stock panel still keeps the button until
  setup is finished. Sleep previews the choices on the lower screen and saves them together on Continue or Turn on sleep.
  Skip (Y) puts back everything the step changed, also after a new text size rebuilt the page. It can't after
  Android ended the app.
  Instant replay and Sleep wait for Continue; those picks stay when a new text size rebuilds the page.
- Top-screen step text is calm and neutral. Voima speaks in the speech bubbles and on Display 4, warmly.
- "Pick a look" says where it all lives afterwards: "All of it is in Bottom screen > Appearance later."
- Every picture of the panel in setup is the panel itself (`ThorPanelScreen` on the live state, on Display 4 or through
  `PanelPreview`), never a drawing of it. Its Performance and Fan tiles show Voimathor's modes while setup runs, as
  they will once setup starts power (`PowerHost.setupPreview`); with Manage power off they show the Thor's own. A
  media island that is switched on shows the sample track.

### Display 4 companion

While setup runs with both screens live, Display 4 shows Voima: balancing a globe on Language and saying hello in the
language in effect, with the other languages' hellos small below it, waving on Welcome, waiting on Access, the real panel on the panel steps
and on Power and fan (a slow pulsing ring marks what to tap), glowing in the stick colors on Lights, a recording dot on Replay, asleep on Sleep, cheering on Finish. The welcome
says "Hi, I'm Voima!" and the "Choose above, preview below" badge; the top screen has no matching pill. Display 4 belongs
to Voima or the panel on every step, so an app that was there never shows through. When setup ends, the panel stays open. Leaving
Voimathor halfway, also with Home, clears Display 4, and coming back shows the step with the choices made on it. It stays up while Android
rebuilds the window for a new text size. With one screen, Voima stands on the step itself.

### Voima

Voima is the seal, and there is one drawing: the official logo (`res/drawable/ic_launcher_foreground.xml`). The launcher icon, the small mark (`ic_mark.xml`) and the companion (`ui/setup/SetupSeal.kt`, which
parses the logo's own path data) are that drawing at different sizes; the companion adds poses and expressions only.
Voima appears in the app bar, the launcher icon, the wizard, and on Display 4 during setup. Nowhere else.

## Recent apps (`recents/`, Display 0)

A window over the top screen, used with the controller or by touch. A row of large pictures of the open apps stands over a dark,
blurred picture of the app in front. The selected app is in the middle at 1040 px wide with the focus mark around it, its
neighbours at 66%. On the left of the open apps is the Home card, with the icon and name of the player's home app and no small screens. Under each picture are the app's icon and name, and on the right two small screens of which the filled one is
the app's. One line of hints: Open, Move down or Move up, Close, hold for all, and Back,
each with what is printed on the player's button for it (`FaceButtons`). An app without a picture shows its icon.
The Home card has only Open, Close all
while there are apps, and Back. Without apps it is the only card. It looks the same in both app themes. What it does is in
the recent apps spec.

## Bottom panel (`panel/`, Display 4)

The bottom panel is touch-only: it never accepts controller focus so gamepad input always stays with the game on the top
screen. It has two pages, Mode and Settings, and the bottom bar (Mode, Tasks / Recent apps, Settings, Edit / Edit panel). Each page
is made of parts the player can place: the FPS card, the tiles, temperature, fan, the CPU, GPU, power and RAM gauges,
readings in one line, screen modes, brightness and volume. To start with they stand as on AYN's panel: screen modes and
sliders on Mode, the rest on Settings. The media island is not a part: it stays the pill at the top.

### Edit panel

Bottom screen > Edit panel, the panel's Edit button, or a hold on a card that does nothing else when held.

- **The bottom screen is the panel itself.** Drag a part anywhere and the others make room while it moves. Tap one for its
  handles: pulling a side makes its neighbour give way. While a part is held, the bar has two spots: the other page and
  Remove. Holding it at the side of the page turns to the other page too.
- **The top screen has what there is to pick:** layouts to start from, parts to add, and what the tapped part shows.
- **Tiles** open with a tap on their box. They sort by dragging, and a neighbour moves once the tile is well over its place.
  The page numbers and "+" under them are places to tap and to drop: a tile held on one turns to that page, and one let go
  there goes to its end. On a full page the last tile takes the free place. Holding a tile at the side of the box for 0.6 s
  turns the page too.
- **One tile** is chosen with a tap, on either screen. It gets an outline, and the top screen has its Remove and the page
  numbers to move it to.
- Every step is saved at once. Undo on either screen takes it back, up to 30 steps. Done, B or closing the panel ends it.
- While editing, nothing on the panel acts, and the controller only reaches the top screen.
- With one screen on, or the app on the bottom screen, the panel to arrange is on the page itself.

### Styles (`panel/theme/PanelStyle.kt`)

The panel has two styles. Both use the same parts and the same full theme list; a style changes only the font, the
letter case and small details.

| | AYN Style | Voima Style |
|---|---|---|
| Font | system font (Roboto) | Nunito with tabular figures |
| Case | Title Case, AYN's ALL CAPS captions ("60 HZ MODE", "TEMP") | sentence case ("60 Hz", "Temp") |
| Words | AYN's ("Dual Screen", "Performance Mode") | short ones ("Both", "Performance") |
| FPS card | "CURRENT FPS" caption | no caption; a larger number with a muted "FPS" |
| Small radio dialogs | leading icons | no icons |

Labels are written once in AYN's Title Case; `PanelStyle.label()` turns them into sentence case for Voima Style,
keeping proper nouns (Thor, AYN, Voima, Nintendo, Xbox) and acronyms. Where the words differ, `PanelStyle.pick()`
gives both.

Stored as `panel_style` (0 AYN, 1 Voima) in the panel prefs and in config backups (`panelStyle`; a backup without it
leaves the style as it is). Without a stored style the panel is in **AYN Style**, which players know; "Pick a look" in
setup offers both.

Bottom screen > Appearance > Font overrides the style's font: Style's own (the default), Roboto, Nunito, Fredoka,
Atkinson Hyperlegible Next or the pixel font Pixelify Sans (`panel/theme/PanelFont.kt`). Stored as `panel_font` and backed up as
`panelFont`. The keyboard has the same font. The bundled fonts load only while the panel or keyboard is open; Nunito, Fredoka and
Atkinson are cut to Latin characters. A sign a font lacks comes from Android's own, and so does Chinese. Nunito is drawn heavier and
Fredoka lighter than asked, so each looks as bold as Roboto does. Pixelify Sans has no figures, as its own are hard to tell apart:
numbers show in Android's font. The panel's text is a tenth smaller with it, so that a label fits where it fits in Roboto.

In both styles: the fan slider is the shared panel slider with an absolute percent track, the close tip's buttons are
"Cancel" and "Turn off", and the words follow the glossary.

### Themes (`panel/theme/PanelTheme.kt`)

Every theme differs from the others at a glance. All of them are offered in both styles, in the panel's Theme dialog
(with a two-tone chip per theme) and in Bottom screen > Appearance.

| Group | Theme | Look |
|---|---|---|
| Voimathor | Voimathor | the app's light grey and white with the fill blue |
| | Dark | charcoal; custom accent (default Voimathor blue) |
| | Dark OLED | true black cards on true black, outlined; custom accent |
| | One color | everything from one color the player picks |
| | Custom | the player's own background, card and text colors; custom accent |
| Palettes | Forest | deep green with mint |
| | Steel | mid slate grey with ice blue |
| | Sunset | plum with coral |
| | Aurora | midnight navy with aurora green |
| | Phosphor | terminal black-green with lime, neutral grey labels |
| | Gold | dark bronze with gold |
| | Dusk | blue-grey night with lilac |
| | Arcade | deep purple with hot pink |
| | Sakura | light: blush pink with raspberry |
| | Paper | light: off-white with ink black |
| | Sand | light: cream with terracotta |
| Stock | Follow system, Stock light, Stock dark | AYN's own palettes |

Rules: text on cards is at least 4.5:1 in every theme (the stock light muted ink was darkened for this), and text on
accent fills is at least 4.5:1 in every Voimathor theme; `PanelThemeTest.textAndFillsMeetContrast` checks both. Custom uses the
colors exactly as picked, readable or not. Only the status bar, which has no color of its own to pick, gets text that
reads on the background. Its colors are stored as `custom_background_argb`,
`custom_card_argb` and `custom_text_argb` and backed up as `customTheme`.

One color makes background, cards, text and accent from a single color. A pale color (HSL lightness above 70 %) gives a light
panel, any other a dark one, and near black it turns into neutral dark grey on black. Only the hue and strength come from the
color; the lightness of every part is fixed, so all text is at least 4.5:1 and the accent at least 3:1 on the cards for any color
(`PanelThemeTest.oneColourReadsWhateverTheColour` walks the whole range). On a dark panel the accent is the picked color itself
unless it is too dark to see there. Stored as `custom_tint_argb`, backed up as `tint` in `customTheme`. An older version shows
Stock dark in its place.

Stored as `app_theme_mode`; ids never change meaning. Retired ids are migrated (`PanelThemeId.migrate`) when read, when
written and when a backup is imported: `2` (legacy dark) becomes Stock dark, `110` (Pure Black OLED) becomes Dark
OLED with its custom accent kept. Unknown ids fall back to Stock dark.

### Readings and buttons

- Cards that show numbers are readings, not buttons: the Fan card and the CPU / GPU / PWR / RAM gauges take no tap and
  show no press feedback. Two stock taps stay: the Temp card switches °C / °F and the FPS card
  switches 60 / 120 Hz. Everything else that acts is a tile, a bottom-bar button or the media island, and each shows
  its press.
- The speaker on a volume slider is a button: a tap mutes that slider, the next one gives the volume back.
  On an upright slider too short for a button next to the rest of the track, a tap there sets the volume.
- The brightness sliders end at Android's minimum. The Extra Dim tile makes both screens darker than that, one fixed step, and turning
  either screen up ends it.
- Switching the refresh rate never changes the frame target. The target is a fixed rate (120, 60, 40 or 30 fps); a
  target the screen can't hold runs at the nearest faster one it can and comes back when the rate does.
- Hold a tile with settings to open its picker or settings page. Opening a page on the top screen dismisses the panel.
  Tiles without settings ignore holds. Closing background apps requires confirmation and spares apps with foreground services.
- With Dim when idle on, the panel dims after 60 seconds. The first touch only wakes it. Release before using a control.
- With Bottom screen off when idle on (off by default), the bottom screen goes off after two minutes without a touch on the open panel. The AYN button,
  a touch or waking the Thor turns it on again and opens the panel on the page set under Opens on. The Keyboard shortcut turns
  it on too and opens the keyboard instead, and a shortcut for an app or Home on the bottom screen opens that. The screen stays on
  while the panel is closed, the keyboard or touchpad is open, or an app is open under the panel.
- A tile press leaves the panel open and confirms in place (the tile's state or a notice banner on the top screen). The panel closes only for
  what needs the screen: a page or app that opens on the bottom screen, minimizing the bottom app, Touch lock, Turn off displays, Sleep, and a
  recording of the bottom screen. A screenshot of the bottom screen hides the panel for the capture only.
- The status bar's extras (network speed, battery time left, Bluetooth and Wi-Fi icons) and the FPS card's frame-time
  graph can be turned off in Bottom screen > Show on the panel. A new install starts without the network speed. The graph estimates milliseconds per frame from
  sampled FPS and draws in every app once there are two samples.

### Tiles

- Icons-only tiles are hard to tell apart, so they are drawn only from 5 columns (`PanelLayout.namesShown`). Below
  that the names show even when Tile names is off, and the Tile names switch is offered only from 5 columns (or while
  it is off, so it can be turned back on).
- **Sleep Now** puts the Thor to sleep and never lights. **Manage sleep** is the switch on the Sleep page and is lit while that is on.
  Shortcuts use the same two names.
- The dots under the tiles show every page while they all fit. In a narrower box, six at most move along with the page, at
  their full size, and the lit one always shows. Edit panel does the same.

### Keyboard (`panel/keyboard/`)

- Along the lower edge, at the same place in every mode: an arrow that closes it, small signs for the shown modes from Type, Game
  and Touchpad, and emoji where a field takes it. With only one mode shown, there is nothing to switch and its sign goes away.
- The letters lie free on one raised surface, without boxes or lines. A key shows only under a finger, while it is on, or under a
  controller's highlight. Keys that aren't letters have a soft tint of the accent; only Enter has its full color.
- Theme, accent and font are the panel's until the player picks a theme or accent for the keyboard. The background is solid, also with
  a wallpaper.
- The pressed letter shows above the thumb, with the sign a hold gives small beside it. Enter says what it does.
- A slim bar over the letters has Paste or Copy, Select, the arrows and PC, which turns it into Esc, Tab, Ctrl, Alt, Fn and the arrows.
  Without a text field, and on the symbol and number pages, it always has those.
- Game shows every key at once, all letters alike. A modifier that is down is the accent; one that stays down also has a line
  under its name, like caps lock in Type.
- Bottom screen > Keyboard has **Shown** chips (Type, Game, Touchpad; at least one), and while Type is shown: **Use this
  keyboard in every app**, **Layout** (Follow system, QWERTY, QWERTZ, AZERTY, Русский), **Position** (Middle, Bottom, Whole
  screen), **Swipe typing** (on by default), **Vibrate on key press** and **Type with the controller** (both off by default).
  While Touchpad is shown it has **Touchpad** (Mouse, Touch) and **Number of touchpads** (One, Two).
  Always **Theme** (Follow panel, or one of the panel's themes) and **Accent** (Theme's own or one of the panel's accents),
  each as pictures in place.
- Typing with the controller is the one time it reaches the bottom panel. The highlight and the buttons' names show only after the
  controller is used and go at a touch.
- Touchpad has only its touchpads and a mouse button under each thumb. Two touchpads both move the arrow. The strip beside
  a single one, which scrolls with one finger, has a quiet up and down sign.
- With Russian among the Thor's languages or chosen in Layout, Type has an EN/RU key at the left end of Space. Nobody else sees it.

### Dialogs

- Titles are short ("Performance", "Fan", "Triggers", "Screenshot", "Theme" in Voima Style; AYN's titles in AYN Style).
- **FPS target:** the tile's tap opens this menu: the targets the screen holds (120, 60, 40, 30 FPS at 120 Hz) with
  the one in effect checked, and a line when the target only applies in Auto mode or when a game starts. Holding the
  tile opens Power.
- **Screenshot:** each choice ("Capture top screen", "Capture bottom screen", "Capture both screens") takes the
  screenshot at once; there are no radios and no "Set as default". "Join both screens" stays as a switch. The default
  target the Screenshot tile uses is set in Capture and asked in setup.
- **Record:** the same: each choice starts recording.
- **Minimize:** Top screen, Bottom screen or Both screens, with the one in use checked. A choice is only stored. The tile's name says it
  ("Minimize: Top") and its tap does it.

## In-game overlay (`power/overlay/`)

A dark scrim (`#101216` at the overlay's opacity) behind light text, so it reads over any game. Warn is amber
`#FFC24D` and hot is red `#FF6B6B` on the scrim. Labels are Nunito; values stay mono for stable widths.
