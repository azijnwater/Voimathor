# Voimathor UI spec

The binding spec for every Voimathor surface: the top-screen app, the setup wizard with its Display 4 companion, the
bottom panel, and the in-game overlay. It describes what ships. When the code and this file disagree, one of them is a
bug.

The app's look follows Cocoon, the launcher on both Thor screens: a category rail on the left, cards of
rows on the right, light surfaces, one blue accent and pill controls. Target: the AYN Thor top screen, 1920x1080 at
369 dpi (832x468 dp, about 832x420 dp after the system bars, the size the screenshot tests render), and the bottom
screen at about 468 dp wide. Input is touch and the built-in gamepad.

## Glossary

Every surface uses these words, in this order.

| Thing | Words |
|---|---|
| Power modes | Auto, Max, Balanced, Battery saver, Custom |
| Fan modes | Auto, Performance, Balanced, Quiet, Custom, Thor's own |
| Vendor modes on the panel | Shown under the subtitle "Thor's own" while Voimathor does not manage power or fan |
| Off | "Off", never "Turned off" |
| AYN button | "Tap" opens or closes the panel; "Hold" turns the bottom screen off. Always "AYN button", never "AYN key" |
| Seal | Voima. The app is Voimathor; "Thor" means the console |
| Paths | `Bottom screen > Appearance`, with ">" as the only separator |
| Missing reading | "–" (en dash), in muted text |

## Principles

1. **Controls, not decoration.** No hero images, gradients or animated backgrounds in the app. The one exception is
   Voima, the seal: see "Voima" below for where Voima may appear.
2. **One row, one setting.** A row is a title and its control on the right. Add one short line under a row only when
   the title alone would be misread, or to say something the person must know (a warning, a missing permission, a
   state that changes what the control does). Never repeat the title, the caption or the page name.
3. **Icons only in menu cards.** A card whose rows all open something gives every row an icon. Settings cards
   (switches, choices, steppers, buttons) carry none. A card never mixes rows with and without icons.
4. **Everything in the app is reachable with the D-pad** and shows the focus mark when focused. Nothing is hover- or
   long-press-only. B goes up one level. Rows that only show data are not focus stops. The bottom panel is touch-only:
   its overlay window stays non-focusable (`FLAG_NOT_FOCUSABLE`) so controller input never leaves the running game.
5. **One entry point per setting in the app.** A setting lives on exactly one page of the top-screen app. The bottom
   panel keeps its own shortcuts to the same store, for use while playing.
6. **State is shown, not implied.** The power mode in effect, and why it differs from the pick, shows on Home.
7. **Calm copy.** Sentence case, no all-caps labels, few exclamation marks (the wizard's finish title has the only one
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

System > Appearance > App theme offers Light, Dark and Follow system. Follow system is the default. Backups include the choice. The dark one keeps the accent hue on neutral dark greys that get lighter as a surface rises; text and muted text meet WCAG AA on every surface in both (`VoimaColorsTest`). The notice chip, the quick menu and the setup companion on the bottom screen follow it; the in-game overlay keeps its own dark scrim, and the bottom panel its own themes. Radii: cards 20 dp, rows 18 dp, picker cards 16 dp, controls are full pills.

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
 [seal] Voimathor                                                     (x)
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

- **Header:** the seal mark in a pill, "Voimathor", and a round close button that closes the window only; the
  services keep running. On the compact icon-only rail the header shows the page name instead, because the rail no
  longer names it.
- **Rail:** Home, Bottom screen, Power, Capture, Sleep, Lights, System. The selected item is a raised pill with an
  accent icon and label. D-pad Right enters the content; L1/R1 switch sections anywhere.
- **Content:** a column capped at 900 dp. Sections are a caption over one raised card; rows are separated by hairlines.
- **Sub-pages** open from a NavRow and start with a back pill naming the parent ("‹ Bottom screen"). The back pill's
  arrow (`AutoMirrored.KeyboardArrowLeft`) and the NavRow's arrow (`AutoMirrored.KeyboardArrowRight`) are a pair.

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
  row (no popup, so focus is never trapped).
- **ChoiceChips:** the segmented pill on its own, for one choice out of a set. Wraps when compact.
- **CheckChip:** an on/off chip for picking several items. On is AccentFill with a check, off is a sunken pill.
- **NavRow:** title, current value and the right arrow; opens a sub-page.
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
| Home | **Live stats:** four tiles, CPU temp, Power draw (or Charging), Fan and Battery, one row of four (two by two when compact), then a "Device health" NavRow. **Power mode** chips sit directly under them, above the fold, with one line saying why the mode in effect differs from the pick. **Fan and sleep:** a Fan NavRow ("Auto, 38%") and a Sleep NavRow with its summary, both with icons. The full readings live in Device health. |
| Bottom screen | The panel card: a live preview, "Panel tiles" with "8 tiles on 2 pages", and Edit tiles, Grid & labels, Show panel (Reconnect when the panel is not connected, with the state as a line under the title). Then, on the same page: an Appearance NavRow (style and theme as its value), **Media island**, **Show on the panel** (Network speed, Battery time left, Frame time graph; Bluetooth and Wi-Fi icons with Advanced settings), **AYN button**, **Opening**, **Readouts** (temperature unit). Advanced settings adds Panel buttons, the fps and CPU speed readouts, and the **Mode page** card. **Appearance:** A Style card (the two panel styles as picker cards), Font (five sample cards), Theme (Voimathor / Palettes / Stock). Custom opens its background, card and text swatches directly below the first group. Custom, Dark and Dark OLED share the accent picker there. Then Wallpaper, Transparency and blur, OLED protection (Pixel shift, Dim when idle). **Grid & labels:** Columns, Rows, Tile names (only from 5 columns, see the panel), FPS and refresh rate, Temperature and load; each limit says what to turn off for more room. **Edit tiles** is the full-screen dual-screen editor. |
| Power | Tabs: **Performance** (Manage power, the modes, Auto's frame target and refresh rate; the Custom chip and its clock limits, Priority, Park big cores, Saved profiles, the clock list and the Quick Settings tile need Advanced settings; Charging), **Fan** (profile chips ending in "Thor's own", so one chip is always selected; the live readings; Custom with its curve, and the preset curves, need Advanced settings), **Games** (per-game settings), **Overlay** (in-game overlay, its elements and look; Quick Access). |
| Capture | **Instant replay:** the switch, Record (Always or Games only), Length, Quality, Audio. Games only waits for an app from Your games on the top screen. An empty list shows Open Your games in place of the ready message. **Screenshots:** "Screenshot captures" (Top screen, Bottom screen, Both screens, Ask every time), the default the panel's Screenshot tile uses, and joining both screens into one image. **Controller shortcuts:** the list with Add; each opens the editor dialog. **Save folders.** |
| Sleep | Manage sleep; When to sleep (Sleep after and the conditions); During sleep; Lid; Apps and sync (only once a supported sync app is installed); Sleep history (Battery drain and Activity open as pages). |
| Lights | The live stick preview with Manage lights, Same for both / Each stick, Brightness; presets; the look (effect, colours with the swatch picker, speed, while charging). |
| System | Appearance (App theme with Light, Dark and Follow system); Advanced settings; Updates; This Thor (Permissions and setup, Device health, and Diagnostics with Advanced settings); Backup & reset; About (Changelog, Copy report for a bug, Credits; the version heads Updates). |

### Depth and Advanced settings

Every setting sits on a section's first screen or one page below it; an editor for one item of a list (a game, a saved
profile, a shortcut) may open from that page. Power's tabs switch in place and count as the first screen.

System > Advanced settings (off by default, `advancedSettings` in `voima` prefs and backups) shows the tuning and
diagnostic rows. Off only hides rows: hidden settings keep their values and keep working, and a hidden choice that is
in effect stays visible (the Custom power or fan mode while it runs, a game's own Priority). Pages read it through
`advanced()` in `ui/components`.

## Setup wizard

Full screen and mandatory on first run. One linear walk with one subject per step:

1. Welcome (Light, Dark or Follow system for the app, independent of the panel theme)
2. Access (permissions)
3. Your bottom panel (use Voimathor for the AYN button; music controls on the panel, which asks for notification
   access, beside a picture of the panel's top with the island open on a sample track, "Do It" by underscores, whose
   cover is used with permission; no audio exists)
4. Pick a look (style cards and a scrolling theme strip, with Custom visible if already selected. Fonts, custom
   colours, wallpaper and idle dimming stay in Bottom screen > Appearance.)
5. Your panel tiles (tips for the current layout, including holding a tile for its settings, and the live tile editor)
6. Fan & cooling (Auto with a Recommended badge, Balanced, Quiet, Performance, as picker cards of even height like
   Pick a look's, and a line pointing to Power > Fan)
7. Stick lights (Thor only)
8. Replay & screenshots (Instant replay and the Screenshot tile target, with a pointer to Always and Games only in Capture)
9. Sleep & lid (Manage sleep, Wi-Fi, Bluetooth, location, Battery Saver, Deep Doze and Pause the game).
    On first setup, all except Pause the game are preselected. Reruns show the saved choices.
10. You're all set! (a shortcut sheet)

Steps that do not apply are left out (Cooling while another power app is installed, Stick lights off a Thor).

- **Frame:** progress pills with "N of M", the step centred, and a footer mapping each action to a pad button:
  B Back, Y Skip, A Continue.
- Changes apply as they are made, so the effect shows at once (the bottom panel restyles as a style or theme is
  picked). Sleep previews the choices on the lower screen and saves them together on Continue or Turn on sleep.
  Skip (Y) puts back everything the step changed.
- Top-screen step text is calm and neutral. Voima speaks in the speech bubbles and on Display 4, warmly.
- "Pick a look" says where it all lives afterwards: "All of it is in Bottom screen > Appearance later."
- Every picture of the panel in setup is the panel itself (`ThorPanelScreen` on the live state, on Display 4 or through
  `PanelPreview`), never a drawing of it. Its Performance and Fan tiles show Voimathor's modes while setup runs, as
  they will once setup starts power (`PowerHost.setupPreview`); with Manage power off they show the Thor's own. A
  media island that is switched on shows the sample track.

### Display 4 companion

While setup runs with both screens live, Display 4 shows Voima: waving on Welcome, the real panel on the panel steps
and on Fan & cooling (its Fan tile and card follow the pick), glowing in the stick colours on Lights, a recording dot on Replay, asleep on Sleep, cheering on Finish. The welcome
says "Hi, I'm Voima!" and the "Both screens active" badge; the top screen has no matching pill.

### Voima

Voima is the seal, and there is one drawing: the official logo (`res/drawable/ic_launcher_foreground.xml`, from
commit 94c455c5). The launcher icon, the header mark (`ic_mark.xml`) and the companion (`ui/setup/SetupSeal.kt`, which
parses the logo's own path data) are that drawing at different sizes; the companion adds poses and expressions only.
Voima appears in the header mark, the launcher icon, the wizard, and on Display 4 during setup. Nowhere else.

## Bottom panel (`panel/`, Display 4)

The bottom panel is touch-only: it never accepts controller focus so gamepad input always stays with the game on the top
screen. One layout for everyone: the FPS card, the tile grid with page dots, the temperature and fan cards and four
gauges (or one line of readouts), and the bottom bar (Mode, Tasks / Recent apps, Settings, Edit / Edit tiles). The Mode
page holds the display-mode buttons and the brightness and volume sliders.

### Styles (`panel/theme/PanelStyle.kt`)

The panel has two styles. Both use the same layout and the same full theme list; a style changes only the font, the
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
leaves the style as it is). The first start after install or upgrade seeds it once (`PanelPrefs.seedPanelStyle`):
someone who already finished setup keeps **AYN Style**, so an update never changes their panel; a fresh install starts
in **Voima Style**, which matches the app and is offered next to AYN Style in "Pick a look" anyway.

Bottom screen > Appearance > Font overrides the style's font: Style's own (the default), Roboto, Nunito, Fredoka or
Atkinson Hyperlegible Next (`panel/theme/PanelFont.kt`). Stored as `panel_font` and backed up as `panelFont`. The
bundled fonts are cut to Latin characters and load only while the panel is open.

Bugs fixed in both styles: the fan slider uses the shared panel slider with an absolute percent track, "Off" not "Turned Off", the shared unit formatter,
"Thor's own" for vendor modes, the close tip's buttons ("Cancel" / "Turn off") and "AYN button".

### Themes (`panel/theme/PanelTheme.kt`)

Every theme differs from the others at a glance. All of them are offered in both styles, in the panel's Theme dialog
(with a two-tone chip per theme) and in Bottom screen > Appearance.

| Group | Theme | Look |
|---|---|---|
| Voimathor | Voimathor | the app's light grey and white with the fill blue |
| | Dark | charcoal; custom accent (default Voimathor blue) |
| | Dark OLED | true black cards on true black, outlined; custom accent |
| | Custom | the player's background, card and text swatches; custom accent |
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
accent fills is at least 4.5:1 in every Voimathor theme; `PanelThemeTest.textAndFillsMeetContrast` checks both. Custom keeps the rules itself: text under 4.5:1 on the cards
becomes white or ink, the status bar gets readable text on the background, and Appearance says so under the swatches,
as it does for an accent under 3:1 on the cards. Its colours are stored as `custom_background_argb`,
`custom_card_argb` and `custom_text_argb` and backed up as `customTheme`.

Stored as `app_theme_mode`; ids never change meaning. Retired ids are migrated (`PanelThemeId.migrate`) when read, when
written and when a backup is imported: `2` (legacy dark) becomes Stock dark, `110` (Pure Black OLED) becomes Dark
OLED with its custom accent kept. Unknown ids fall back to Stock dark.

### Readings and buttons

- Cards that show numbers are readings, not buttons: the Fan card and the CPU / GPU / PWR / RAM gauges take no tap and
  show no press feedback. Two stock taps stay: the Temp card switches °C / °F and the FPS card
  switches 60 / 120 Hz. Everything else that acts is a tile, a bottom-bar button or the media island, and each shows
  its press.
- Switching the refresh rate never changes the frame target. The target is a fixed rate (120, 60, 40 or 30 fps); a
  target the screen can't hold runs at the nearest faster one it can and comes back when the rate does.
- Hold a tile with settings to open its picker or settings page. Opening a page on the top screen dismisses the panel.
  Tiles without settings ignore holds. Closing background apps requires confirmation and spares apps with foreground services.
- With Dim when idle on, the panel dims after 60 seconds. The first touch only wakes it. Release before using a control.
- A tile press leaves the panel open and confirms in place (the tile's state or a notice banner on the top screen). The panel closes only for
  what needs the screen: a page or app that opens on the bottom screen, Touch lock, Turn off displays, Sleep, and a
  recording of the bottom screen. A screenshot of the bottom screen hides the panel for the capture only.
- The status bar's extras (network speed, battery time left, Bluetooth and Wi-Fi icons) and the FPS card's frame-time
  graph can be turned off in Bottom screen > Show on the panel. The graph estimates milliseconds per frame from
  sampled FPS. It draws after two readings in an app from Power > Games > Your games. Elsewhere the card keeps its
  FPS number and refresh switch and clears the graph history.

### Tiles

- Icons-only tiles are hard to tell apart, so they are drawn only from 5 columns (`PanelLayout.namesShown`). Below
  that the names show even when Tile names is off, and the Tile names switch is offered only from 5 columns (or while
  it is off, so it can be turned back on).

### Dialogs

- Titles are short ("Performance", "Fan", "Triggers", "Screenshot", "Theme" in Voima Style; AYN's titles in AYN Style).
- **FPS target:** the tile's tap opens this menu: the targets the screen holds (120, 60, 40, 30 FPS at 120 Hz) with
  the one in effect checked, and a line when the target only applies in Auto mode or when a game starts. Holding the
  tile opens Power.
- **Screenshot:** each choice ("Capture top screen", "Capture bottom screen", "Capture both screens") takes the
  screenshot at once; there are no radios and no "Set as default". "Join both screens" stays as a switch. The default
  target the Screenshot tile uses is set in Capture and asked in setup.
- **Record:** the same: each choice starts recording.

## In-game overlay (`power/overlay/`)

A dark scrim (`#101216` at the overlay's opacity) behind light text, so it reads over any game. Warn is amber
`#FFC24D` and hot is red `#FF6B6B` on the scrim. Labels are Nunito; values stay mono for stable widths.
