# Voimathor ThorOS

Experimental adaptation of [Voimathor](https://github.com/azijnwater/Voimathor) for the ThorOS LineageOS fork that reports model `Thor`, SoC `QCS8550` and bottom display ID 1. **Root access is required**, for example through Magisk.

See [THOROS.md](THOROS.md) for changes and limitations. Upstream documentation follows.

<div align="center">

<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/wordmark-dark.png">
    <img src="docs/images/wordmark.png" width="416" alt="Voimathor">
  </picture>
</h1>

**Makes your AYN Thor feel less like Android, and more like a console. Looked after by one small seal.**

Voimathor is built on [Better Dual Screen Assistant](https://github.com/stormpanda/better-dual-screen-assistant) by stormpanda,
[PULSE](https://github.com/keiretrogaming/pulse) by keiretrogaming, [SleepManager](https://github.com/Baggio94/SleepManager) by Baggio94
and [ClusterTune](https://github.com/AurelioB/ClusterTune) by AurelioB. [Read more](#where-voimathor-comes-from)

[![Latest release](https://img.shields.io/github/v/release/azijnwater/Voimathor?label=release&labelColor=182233&color=2F74D8)](https://github.com/azijnwater/Voimathor/releases/latest)
[![License: GPL-2.0](https://img.shields.io/badge/license-GPL--2.0-2F74D8?labelColor=182233)](LICENSE)
[![Platform: AYN Thor](https://img.shields.io/badge/platform-AYN%20Thor-2F74D8?labelColor=182233)](#questions)
[![Downloads](https://img.shields.io/github/downloads/azijnwater/Voimathor/total?label=downloads&labelColor=182233&color=2F74D8)](https://github.com/azijnwater/Voimathor/releases)
[![Discord](https://img.shields.io/badge/chat-Discord-2F74D8?labelColor=182233)](https://discord.gg/MhmtnArs3f)

<a href="https://github.com/azijnwater/Voimathor/releases/latest"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/button-stable-dark.png"><img src="docs/images/button-stable.png" width="211" height="48" alt="Download Stable"></picture></a>
&nbsp;
<a href="https://github.com/azijnwater/Voimathor/releases"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/button-nightly-dark.png"><img src="docs/images/button-nightly.png" width="219" height="48" alt="Download Nightly"></picture></a>
&nbsp;
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22fi.voima.thor%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fazijnwater%2FVoimathor%22%2C%22author%22%3A%22azijnwater%22%2C%22name%22%3A%22Voimathor%22%7D"><img src="docs/images/badge-obtainium.png" width="161" height="48" alt="Get it on Obtainium"></a>

<img src="docs/images/hero.png" width="760" alt="A white AYN Thor playing Silksong at 60 FPS with Voimathor's panel on the bottom screen, and Voima the seal beside it">

</div>

Voimathor replaces the Thor's stock bottom panel and takes care of everything around it: how hard the Thor works, how
loud the fan gets, what happens while the screen is off, and how the stick lights glow. One app, one setup, and Voima to
walk you through it.

**Tell us what you think on [Discord](https://discord.gg/MhmtnArs3f).** It's the quickest way to get help, and where new
ideas start.

**One app instead of three:** it does the jobs of a bottom-panel app, a power and fan app, and a sleep app, so you can
uninstall those. The apps it started from are under
[Where Voimathor comes from](#where-voimathor-comes-from).

## Why bother

- **Only the power a game needs.** Auto aims for your frame target instead of guessing. In our tests, Breath of the Wild
  at 60 FPS used 11 % less power than on AYN's High Performance.
- **A quieter fan.** Fan curves made for handheld play, with safety guards that step in when the Thor gets hot
  while you play.
- **An FPS counter you can trust.** AYN's counter is known for showing 60 when the game isn't there. Voimathor counts
  the game's own frames.
- **A bottom panel that's yours.** Drag everything where you want it, in your own colors and font, with music controls
  and instant replay on a button hold.
- **A keyboard and touchpad.** The bottom screen becomes both, for typing, strategy games or just getting around.
- **A Thor that sleeps properly.** Radios off, the game paused, lid and dock handled.
- **A battery that lasts longer.** Stop charging at 70 to 90 % when the Thor lives on the dock.

## Stock Thor vs. Voimathor

<p align="center">
  <img src="docs/images/panel-compare.png" width="760" alt="The stock AYN bottom panel on the left, Voimathor's panel on the right">
  <br><sub>The stock panel (left) and Voimathor's panel in AYN Style (right), both in a game.</sub>
</p>

| | Stock Thor | With Voimathor |
|---|---|---|
| **Performance** | You pick Standard, Medium or High | Auto adjusts itself to hit your frame target, or pick Max, Balanced, Battery saver or Custom, per game if you like |
| **Fan** | AYN's fan presets | Quiet to Performance, plus Custom and Off, all with safety guards |
| **FPS counter** | Can show 60 while the game runs slower | Shows the game's real frame rate |
| **Bottom panel** | One fixed look | Two styles, 16 themes or your own colors, five fonts, a wallpaper, music controls and a layout you drag together |
| **Keyboard** | Android's, over the game | On the bottom screen, with a touchpad |
| **Instant replay** | Not available | Save the last 30 seconds, with sound, from the panel or a button hold |
| **Charging** | AYN's 80 % limit, on or off | Stop at 70, 80, 85 or 90 % |
| **Screen off** | Wi-Fi and Bluetooth keep running | Radios off, Battery Saver on and the game paused if you like, until you wake it |
| **Stick lights** | One color and a brightness slider | Effects, presets, and colors that follow the battery or temperature |

## What's inside

### Power and fan

- **Auto** watches the game and gives it what it needs to hit your frame target (120, 60, 40 or 30 FPS), and no
  more.
- Fan modes from Quiet to Performance. Auto picks a calm curve in your hands and a strong one on the dock.
- **Safety first:** if the board, battery or chip gets hot, Voimathor runs the fan until it cools. In every mode, Off
  included, and also with the lid closed.
- Settings per game, an in-game overlay and a quick menu.
- With frame generation on, Voimathor recognises it and shows the game's real frame rate.
- **Charge limit:** at 70, 80, 85 or 90 % the Thor stops charging and runs from the charger. Charging starts again 5 %
  below the limit or when you unplug.

<p align="center"><img src="docs/images/power.png" width="640" alt="The Fan page with live temperatures and the fan curve Auto is running"></p>

### The bottom screen

The AYN button opens Voimathor's panel instead of the stock one. **AYN Style** is the one to try first: it keeps the
Thor's own look, so the panel feels built in. **Voima Style** is softer and rounder, to match the app. Live CPU, GPU,
power and RAM gauges, a temperature that only warms up in color from 75 °C, plus mic mute, Turn off displays and OLED
care. Turn on the media island, a small pill at the top of the panel that shows what's playing: tap it for play, pause,
skip and the audio output.

**Edit panel** is where you make it yours: drag, resize and swap the parts, make your own pages of tiles, or start from
one of four ready-made layouts. Hold a tile to open its settings.

**Keyboard and touchpad:** add the Keyboard tile and type or move a pointer on the bottom screen, while the top screen
stays free. It can also open for every text field.

<p align="center"><img src="docs/images/keyboard.png" width="760" alt="The keyboard and the touchpad on the bottom screen"></p>

**Swap Screens** trades the apps on the top and bottom screens with one tap. If only one screen has an app open, it
moves to the other. Your launcher, or any app you pick, can stay where it is.

**The AYN button** opens the panel with a press. Choose what a double press and a hold do: save a clip, take a
screenshot, swap the screens, turn off the bottom screen, show the overlay, or open recent apps or Android's settings.

<p align="center"><img src="docs/images/panel-styles.png" width="760" alt="The bottom panel in AYN Style and in Voima Style"></p>

### Themes

Sixteen of them, from Voimathor's own light blue to Dark OLED, Sunset, Sakura, Arcade, Phosphor and Paper. Or pick
Custom and choose the background, card, text and accent colors yourself. Every theme works in both styles, with a choice
of fonts and a photo as wallpaper. The app has its own light and dark mode.

<p align="center"><img src="docs/images/panel-themes.png" width="760" alt="The bottom panel in six different themes"></p>

### Instant replay

Did something amazing? Tap **Save 30 s** and the last moments of the top screen become a clip, sound included. Up to a
minute waits in memory, so it doesn't wear your storage. With **Games only** it records while a game you picked is open
and rests everywhere else.

You don't have to open the panel: in Shortcuts, pick what a press, a hold or two presses of a button do, or of several
together. Hold Select + Start to save a replay, press Back twice for recent apps, or let Home close your game.
Clips and screenshots go to any folder you pick, on internal storage or an SD card.

<p align="center"><img src="docs/images/replay.png" width="480" alt="The instant replay dialog on the bottom panel"></p>

### Sleep

Close the lid or let the screen go dark, and Voimathor turns off Wi-Fi and Bluetooth, switches Battery Saver on and
pauses sync apps. It all comes back when you wake the Thor. A closed Thor stays asleep and charges with the lid shut,
and it stays awake on the dock.

- **Pause the game** freezes the game in front and carries on where you were. It is off at first, because some games
  don't resume well. You can pause other apps too.
- **Deep Doze** keeps apps from waking the Thor. Messages and downloads wait until you do.
- **Turn the Thor off** at 3, 5 or 10 %, so a forgotten one doesn't run empty.
- Afterwards you see how long it slept, how much battery it used and what woke it.

<p align="center"><img src="docs/images/sleep.png" width="640" alt="The Sleep page"></p>

### Stick lights

Static, Breathe, Cycle, Battery and Temperature effects, presets and your own colors. The lights can pause, dim or
turn off while you play, and flash when a replay is saved.

<p align="center"><img src="docs/images/lights.png" width="560" alt="Voima framed by two glowing stick-light rings"></p>

### Setup with Voima

Voima walks you through setup on the bottom screen while the top screen shows each step: your language, the AYN button
and music controls, a look for the panel, its layout, the keyboard, power and the fan, the stick lights, replay and
sleep. What you pick shows on the real panel right away, and Skip puts a step back as it was. Backup, restore and a
fresh start are in System. Tuning and diagnostic options stay hidden until you turn on Advanced settings in System.

<p align="center"><img src="docs/images/setup.png" width="420" alt="Voima guiding the setup on the bottom screen"></p>

## How hot is too hot?

The stock Thor makes normal temperatures look scary. AYN's bottom panel already paints its thermometer red at 72 °C,
the stock fan spins up hard long before anything gets hot, and a lot of owners try to stay under 85 °C because of it.
Our tests found the Thor can take a lot more:

| | Where the Thor itself starts slowing down |
|---|---|
| CPU | 108 °C |
| GPU | 95 °C |
| Board | 78 °C |

Under heavy load the chip settles at about 94 °C by itself, in every fan mode. So the 80s and low 90s are normal
gaming temperatures, not a warning. Voimathor uses that headroom for a quieter fan, and its panel only turns warmer
from 75 °C. What it watches closely is the board and the battery, because heat is what wears a battery out: from
70 °C on the board or 40 °C on the battery, the fan steps up until they cool down.

## Brag list

The things we're proud of, all measured on a real Thor:

- 59.3 FPS on average in Silksong at a 60 FPS cap, never below 58, at 6.0 W. AYN's High mode: 59.1, dipping to 56.7,
  at 6.1 W.
- In The Witcher 3 the GPU held its full clock and stayed under the 95 °C where it starts slowing itself down.
- In Ratchet & Clank, Auto ran the fan around 60 %, where AYN's own curve sat at 66-67 %.
- Found that the Thor's own limits sit far above the 85 °C most owners aim for, and used that headroom for a quieter
  fan, with the board and battery guarded.
- A whole night of heavy-load tests in every fan mode, and the board never reached the Thor's 78 °C throttle point.
- AYN's FPS counter showed 60 while the game ran at 56-58. Voimathor's followed our measurements closely.
- Instant replay keeps up to a minute in memory, so it doesn't write to storage while it waits.
- Animated stick lights cost under 1 % of one CPU core.
- One app instead of three. No rooting needed.
- Turn any part off, or uninstall, and the Thor goes back to its own settings.
- Over 2,000 automated tests.

The full reports, with every reading and the scripts that took them, are in [docs/thermal](docs/thermal) and
[docs/battery](docs/battery).

## Install

1. Download the APK on your Thor: [Stable](https://github.com/azijnwater/Voimathor/releases/latest) or
   [Nightly](https://github.com/azijnwater/Voimathor/releases).
2. Open it from Downloads and tap Install. The first time, Android asks you to allow installs from your browser or
   Files app: allow it, then go back and tap Install again.
3. Open Voimathor and let Voima show you around.

**Using Obtainium?** Tap the [Obtainium button](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22fi.voima.thor%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fazijnwater%2FVoimathor%22%2C%22author%22%3A%22azijnwater%22%2C%22name%22%3A%22Voimathor%22%7D)
at the top, or add `https://github.com/azijnwater/Voimathor`. It follows Stable; turn on "Include prereleases" in the
app's Obtainium settings for Nightly.

**Stable or Nightly?** Stable builds are tested on a Thor before they go out. Nightly builds get new features and
fixes first, and may have rough edges. Pick either in System > Updates and switch whenever you like; your settings
come along.

Updates come by themselves: Voimathor checks once a day and, if you let it, installs new versions while you're not
playing. You can also update by hand from System > Updates.

## Questions

**Does it work on the Thor Lite?** Not the regular version: the Lite has a different chip. There is a separate test
version, named "Thor Lite test" on the [releases page](https://github.com/azijnwater/Voimathor/releases). It is very
experimental, so expect things that don't work. Power modes and the fan stay with AYN there.

**Which languages does it speak?** English and Simplified Chinese.

**Do I need to root my Thor?** No. The Thor already comes with the access Voimathor needs.

**I already use another app for power, sleep or the bottom screen.** That's fine. While a known power or sleep app is
installed, that part of Voimathor stays off and says why, so the two never fight over the Thor. To use Voimathor's
version instead, disable or uninstall the other app. Another bottom-screen app can stay too, but let only one of them use
the AYN button: Voimathor's switch is in Bottom screen.

**Does Voimathor use battery itself?** Very little. In a game, all of Voimathor together used about 2.5 % of one CPU
core in our tests, with replay off. With the Thor asleep, about 0.1 %.

**What changed in the latest version?** System > Changelog, offline. After an update, a short What's new shows the
new features once.

**How do I go back to stock?** Turn off the part you don't want, or uninstall Voimathor. The Thor goes back to its own
settings and its own panel.

**Something's wrong.** Try the latest [Nightly](https://github.com/azijnwater/Voimathor/releases) first: it often
already has the fix. Switch to it in System > Updates, and back to Stable whenever you like; your settings come along.
If it still happens, tell us on [Discord](https://discord.gg/MhmtnArs3f) or open an
[issue](https://github.com/azijnwater/Voimathor/issues/new/choose). In Voimathor, System > Copy report for a bug (under
About) gives you everything to paste in.

**I have a question or an idea.** Post it on our [Discord](https://discord.gg/MhmtnArs3f), where you can also vote for
other ideas and show your setup. No Discord? An
[issue](https://github.com/azijnwater/Voimathor/issues/new/choose) works too. See [CONTRIBUTING.md](CONTRIBUTING.md) if
you'd like to help with code.

## Where Voimathor comes from

Voimathor started as a personal app that combined the code of other apps:

- [Better Dual Screen Assistant](https://github.com/stormpanda/better-dual-screen-assistant) by stormpanda: the bottom-screen panel
- [PULSE](https://github.com/keiretrogaming/pulse) by keiretrogaming: power, fan and per-game control
- [ClusterTune](https://github.com/AurelioB/ClusterTune) by AurelioB: the app PULSE was forked from
- [O2P Tweaks](https://github.com/FeralAI/o2ptweaks.app) by FeralAI: the `PServer` root-command approach, via ClusterTune and PULSE (originally from [jdsp4rp5](https://github.com/kokoko3k/jdsp4rp5.app) by kokoko3k)
- [SleepManager](https://github.com/Baggio94/SleepManager) by Baggio94: the origin of sleep in earlier versions up to 1.5.2 (those versions stay under GPL 3.0; sleep has since been rewritten without SleepManager's code)

Much of it has been rewritten since, but the rewrite was based on their code, and parts of Better Dual Screen Assistant and PULSE are still in Voimathor, most
of all in the bottom panel. [stormpanda](https://github.com/stormpanda) has given permission to use the code from Better Dual
Screen Assistant. Earlier versions of this page said Voimathor was written from scratch and contained none of their code.
That was wrong, and we're sorry.

Voimathor is not affiliated with these developers or with AYN.

## License

Voimathor is free software under the GNU General Public License, version 2 ([LICENSE](LICENSE)). Earlier versions up to
1.5.2 stay under the GNU General Public License, version 3. Fonts and AYN's icons keep their own terms; see
[NOTICE.md](NOTICE.md).

The bottom panel uses code from Better Dual Screen Assistant with [stormpanda](https://github.com/stormpanda)'s permission.
It is shared here under the GPL with stormpanda's permission too, so please keep the credit when you reuse it.

<p align="center"><img src="docs/images/voima.svg" width="40" alt=""><br><sub>Made for the Thor, balanced by a seal.</sub></p>
