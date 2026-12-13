# Voimathor UI spec

Short, binding spec for every Voimathor screen. The look follows Cocoon, the launcher the owner runs on both Thor
screens, so Voimathor feels like part of the same device: Cocoon's settings layout (category list on the left, one
card of rows on the right), its light surfaces, blue accent and pill controls. Target: AYN Thor, top panel
1920x1080 landscape at 369 dpi (832x468 dp; about 832x420 dp once the status and navigation bars take their share,
which is the size the screenshot tests render), driven by touch and by the built-in gamepad.

## Principles

1. **Controls, not decoration.** No hero images, gradients, splash screens, illustrations or animated backgrounds.
   The seal mark appears once (header pill) and as the launcher icon.
2. **One row, one setting, no subtext by default.** A row is a bold title and its control on the right. Prefer a
   clearer title over title plus description. Add one short line under a row only when the title alone would be
   misread, or to say something the person must know (a warning, a missing permission, a state that changes what the
   control does). Never repeat the title, the section caption or the page name, and never explain the obvious.
   No jargon the owner has to decode.
3. **Icons only in menu cards.** A card whose rows all open something (a sub-page, the bottom-screen panel) gives each
   row an icon; rows in settings cards (switches, choices, steppers, buttons) carry none, so a card never mixes rows
   with and without icons.
4. **Every interactive element is reachable with the D-pad** and shows the focus mark when focused. Nothing is
   hover- or long-press-only. B/Back always goes up one level (sub-page to its parent; panel: closes it).
5. **One place per setting.** A setting lives on exactly one screen; the bottom-screen panel only offers shortcuts
   to the same store.
6. **State is shown, not implied.** Power mode, sleep state and why something is active are visible on Home.

## Tokens (`ui/theme/Theme.kt`)

| Role | Value | Use |
|---|---|---|
| surface | `#E4E5EA` | page background, metric tiles, hairlines between rows |
| raised | `#F8F9FB` | cards, selected rail item |
| sunken | `#D6D8DE` | pill tracks (segmented, stepper, switch off), secondary buttons |
| text | `#1B1C20` | primary text and icons |
| muted | `#5A5E66` | descriptions, captions |
| accent | `#4A8FF0` | focus mark, selected rail item, switch on, primary button |
| ok / warn / error | `#2E9E63` / `#C48A14` / `#D24C4C` | status dots only |

One light theme, as Cocoon shows on this device. Radius: 24dp cards, 18dp rows and tiles, full pills for controls.

## Type

Nunito throughout (Cocoon's rounded sans); JetBrains Mono only for live numbers.

| Style | Size/weight | Use |
|---|---|---|
| title | 24-30sp / 800 | app name in the header |
| heading | 20sp / 800 | rail items, sub-page titles |
| row title | 18sp / 800 | row labels |
| body | 16sp / 600 | notes, option text |
| muted | 14sp / 700 | the rare row line, notes |
| caption | 15sp / 800 muted | section caption above a card |
| metric | Mono 20sp / 500 | live numbers (FPS, MHz, °C, W) |

Sentence case everywhere. No emoji.

## Layout

```
 [seal] Voimathor                                                    (x)
+----------------------+------------------------------------------------+
| (icon) Home          | Caption                                        |
| ┌──────────────────┐ | ┌────────────────────────────────────────────┐ |
| │(icon) Power      │ | │ Title                           [control] │ |
| └──────────────────┘ | │────────────────────────────────────────────│ |
| (icon) Sleep         | │ Title                           value  >  │ |
| (icon) Lights        | └────────────────────────────────────────────┘ |
| (icon) Bottom screen |                                                |
| (icon) Setup         |                                                |
| (icon) About         |                                                |
+----------------------+------------------------------------------------+
```

- Header: the mark and name on the left; a round close button on the right closes the window (finishAndRemoveTask).
  The services keep running. D-pad Up from the rail or the top of the content reaches it.
- Category rail, 196dp: icon and name; the selected item is a raised card with an accent icon and name (no summary
  line: the page itself shows its state). D-pad Right enters the content; the rail remembers its item. L1/R1 switch categories anywhere.
- Narrow windows (under 600dp, i.e. the app opened on the bottom screen, about 468dp wide): the rail shows icons
  only (68dp), and a row whose control does not fit beside a 120dp title puts the control under the title.
- Content: sections, each a caption over one raised card; children are separated by hairlines.
- Sub-pages open from a chevron row and start with a back pill naming the parent ("‹ Bottom screen"); B goes back.

### Bottom-screen assistant (display 4)

The bottom-screen panel (`panel/`) has its own look, layout and themes, matched to the Thor's stock panel; this spec
does not apply to it. Its settings are edited from the Bottom screen page.

### Setup wizard

Full screen and mandatory on first run (the rail is hidden until it is finished); "Run setup again" on Setup opens it
again. One linear walk, one thing per step, no presets or review grid: Welcome, Access, Power mode, Fan, Lights,
Bottom screen panel, Panel tiles, Instant replay, Sleep, Updates, Done. Steps that do not apply are left out: Power mode
and Fan while another power app is installed, Lights off a Thor, Sleep while another sleep app is installed.

- Frame: one header row (seal, "Voimathor setup", segmented progress, "3 of 10"); the step's title on the left (40%)
  with its live effect under it, its controls on the right (60%, scrolls); a fixed footer with "B Back", "Y Skip" and
  the A button.
- Changes apply as they are made, so the effect shows at once: Power mode shows the limits of the picked mode (target
  fps and power limit for Auto, big-core and GPU limits for the others) and the CPU clock and peak estimate; Fan shows
  temperature and fan speed (you hear the change); Bottom screen panel and Panel tiles show the real panel (the panel's
  own overlay content, drawn at the bottom screen's size and scaled, not focusable) as it changes.
- A takes the step as shown and moves on. Instant replay and Sleep are offers: their A button reads "Turn on instant
  replay" / "Turn on sleep" while they are off. Skip (Y, or the Skip button) puts back what the step changed and moves
  on. Welcome, Access and Done have no Skip. Every step starts focused on its A button, so A alone finishes setup with
  the defaults and the offers taken.
- Access shows the same access card as Setup; its text says Grant all cannot run while root is not answering. A is
  unavailable until every required grant is ready (usage access is optional), and focus starts in the list.
- Bottom screen panel: Size (4 x 2 with the FPS card and readouts, 6 x 3 with readouts on one line, 7 x 4 without
  names), "Use instead of the stock panel", "AYN button opens the panel", "Hold AYN to turn the bottom screen off".
  Panel tiles: a check chip per supported tile. Instant replay: Length, Quality, Audio, with what it keeps and the
  space it takes. Sleep: Wi-Fi and Bluetooth chips (ticked for someone who never set sleep up), "Lower clocks while
  asleep". Updates: the About page's Updates section.
- Done lists each step's result, or "Skipped", and warns when another power, sleep or bottom-screen app is installed.
  "Start using Voimathor" finishes: power, lights, the panel and replay start then.
- B goes back one step (on Welcome it leaves the app). The bottom screen is not used during setup: the panel preview
  on the top screen is the real panel and needs nothing running.

## Components (`ui/components/Components.kt`)

- **Focus mark**: a light accent tint (accent at 16%) behind the element plus a solid 2.5dp accent ring. Rows
  (`SettingRow` and everything built on it) draw it 12dp past their sides and 3dp past top and bottom
  (`RowFocusOutset`), because their text runs to their edges. Accent-filled buttons and checked chips draw it 4dp
  outside their fill (`FilledFocusOutset`) so the ring doesn't vanish on the same colour. Unfilled chips draw it on
  their bounds: chip rows scroll sideways and clip anything outside. Checks: `FocusMarkGeometryTest` fails if a row's
  mark touches its text or leaves its card; `ScreenTourFocusTest` renders every page with every mark drawn at once
  (`*_focus.png`). Render and look at it after any change to focus drawing, rows, buttons or chips.
- **SettingRow**: 46dp+, title left (an icon only in menu cards, a line under it only per principle 2), control
  right; the whole row is the focus target, A activates it.
- **ActionPill**: the look of a small button on a row whose whole surface is the action (Copy, Add, Share, Allow):
  shows that pressing the row does something, without a second focus stop. Plain trailing text is a value, never an
  action.
- **ToggleRow**: SettingRow with a pill switch.
- **ChoiceRow**: up to four short options as a segmented pill on the right; longer lists as a dropdown pill that
  opens the options inline under the row (no popup, so focus never gets trapped).
- **ChoiceChips**: the segmented pill on its own (page sub-tabs, mode pickers); one line, scrolls if too wide. Pick one
  of a set only.
- **CheckChip**: on/off chip for picking several items at once (overlay elements). On is accent-filled with a check
  mark, off is a sunken pill. Never use ChoiceChips' white segment for an on/off item: it reads as "one of".
- **NavRow**: SettingRow with the current value and a chevron; opens a sub-page.
- **Stepper**: `− value +` pill with exact steps; D-pad Left/Right step while the row is focused.
- **Metric**: caption over a mono number on a surface tile; not focusable.
- **StatusDot + text**: ok/warn/error dot with a short word for a state. A state is never the action: when the row
  can fix it, the action is an ActionPill or button.

## Screens

| Screen | Contents |
|---|---|
| Home | Live telemetry tiles (CPU MHz, temps, fan, battery, power draw; "Charging" with the watts going in while it charges), power mode chips with one line saying why the mode in effect differs from the pick (Manage power off, a game's own settings active, games with their own settings), Sleep and panel shortcuts. |
| Power | Power's settings (`power/`), as a segmented pill of five tabs, one subject each and no catch-all: **Performance** (master switch, live readout, the five modes AutoTDP / Max / Balanced / Power Saving / Custom, AutoTDP frame target, bias and aggressive park; for Custom the power target, governor, refresh rate, render scale, per-cluster caps as steppers over the real OPP tables, prime boost limit, GPU lock and floor, CPU floor and saved setups with an inline editor; CPU/GPU clocks against caps; then Shortcuts: Quick Settings tile, tile tap, keep the mode after a restart), **Fan** (Silent / Smart / Sport / Custom, the Thor's own names, with one line for the selected mode; temperature and fan tiles sized as Home's; Custom: hold a temperature or a curve edited point by point with temperature and speed steppers, curve offset, response, auto-calibrate), **Games** (per-game master switch and the banner when settings switch, searchable app list where only games with their own settings carry a line saying what they use, inline editor: profile/tier/AutoTDP/saved setup/Stock, fan, refresh rate, frame target, park, bias, overlay), **Overlay** (in-game overlay and Quick Access) and **Device** (battery, storage, charging, displays, cooling, spec sheet; saved setups import, export and delete all; diagnostics). Lower clocks while asleep is not on Power: it is on the Sleep page. All of it goes through `VoimaPower`. |
| Sleep | Sleep's settings (`sleep/`): master switch, what to turn off, when to sleep (delay, conditions), the lid, apps and sync, "Save power while asleep" (lower CPU and GPU limits while the screen is off), battery statistics, activity log and diagnostics. Detail sits behind chevron sub-pages. |
| Lights | The stick lights (`lights/`): a live preview of both sticks with Manage lights, Sticks and a Brightness slider; preset chips with Save as preset and an Edit presets sub-page; the look (effect, colours, a colour picker per stick with a hue and whiteness field, a Shade bar and quick picks, speed, while charging); diagnostics. Opens from the panel with `EXTRA_OPEN_LIGHTS`. |
| Bottom screen | One menu card: "Panel" with a Show button first, then chevron rows to sub-pages (Toggles, Layout, Instant replay, Behaviour, Look, Plugins, Automation, Diagnostics), each showing its current value where it has one, holding every panel setting. **Instant replay** sits with the panel because the panel's Instant Replay tile is how it is used: four rows (Instant replay switch; Length 30 s / 1 min / 5 min; Quality 1080p60 / 720p60 / 720p30; Audio Off / Game / Game + mic), and above them, only while replay has failed, a red dot with what went wrong and how to fix it. Its store is replay's own (`replay/ReplaySettings.kt`), not the panel's. The other sub-pages read and write the panel's own store (`PanelSettings`, in-process), so the panel reacts at once. **Layout** (value: the grid size, "4 x 2") sets what the panel shows, in three cards: Settings page (Columns and Rows steppers that stop at what fits with the parts that are on, Toggle names, FPS and refresh rate, Temperature and load Full / One line / Off), Mode page (Display modes, Swap screens button while display modes show, Brightness, Stick light slider while brightness shows, Volume) and Panel (Opens on Last page / Mode / Settings, Recent apps button, Edit button). Its store is `PanelLayoutStore` (the nav buttons, swap button, stick slider and last-page switch stay in the panel's own store); the panel redraws as a row changes. **Toggles** is a full-screen editor (also where the panel's Edit button lands): left, the panel as it shows, page by page (the Layout page's columns x rows, minus badge to remove); right, every toggle grouped with its description and a switch (filter All / On the panel / Not on the panel). A switch adds a tile at the end (the preview turns to its page and outlines it) or removes it. Moving: hold and drag a tile, or select it and use the D-pad or Earlier / Later; the other tiles shift live; B or Done drops it. X removes the focused tile and focus moves to the tile that takes its place. Undo steps back through changes; Reset restores the defaults after a confirm. |
| Setup | After onboarding: the access card (shared with the wizard) and "Run setup again". Access card: "N still to allow" with Grant all first while root answers; then one row per grant that keeps its place and stays focusable as the grant changes: an accent Allow button opens its system page, root shows "Not answering" with Check again, a grant only root can give shows "Needs root", an allowed one a green dot and "Allowed". |
| About | Updates, then credits: fonts, AYN's icons, the projects that inspired Voimathor, and the licence. |
