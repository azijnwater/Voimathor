<div align="center">

<img src="docs/images/icon.png" width="128" height="128" alt="Voimathor icon: a white seal balancing a power symbol on its nose">

# Voimathor

**Power, sleep, lights and the bottom screen of your AYN Thor, kept in balance by one small seal.**

[![Latest release](https://img.shields.io/github/v/release/azijnwater/Voimathor?label=nightly&color=4A8FF0)](https://github.com/azijnwater/Voimathor/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-4A8FF0)](LICENSE)
[![Platform: AYN Thor](https://img.shields.io/badge/platform-AYN%20Thor-4A8FF0)](#before-you-install)

### [⬇ Download the nightly](https://github.com/azijnwater/Voimathor/releases/latest)

</div>

"Voima" is Finnish for power, and the seal on the icon is balancing exactly that. Voimathor does the jobs of several
apps on the Thor in one place: it sets how hard the console works, what it does while the screen is off, how the stick
lights glow and what the bottom screen shows. It is one package with one settings store, one background service and
one setup flow.

It looks and moves like Cocoon, the Thor's own launcher. Every control works with the D-pad. L1 and R1 switch
categories, and B goes back.

<p align="center">
  <img src="docs/images/home.png" width="720" alt="Voimathor's home page: CPU, temperatures, fan, battery and power draw, with the power mode picker">
</p>

## What it does

### ⚡ Power

<img src="docs/images/power.png" width="480" align="right" alt="The Power page with Manage power on and live readings">

- Performance modes: Auto, Max, Balanced, Battery saver and Custom.
- Auto aims for a frame target. Custom sets your own CPU and GPU limits, and you can save setups.
- Fan modes and a fan curve.
- Settings per game, an in-game overlay and quick menu, and a Quick Settings tile.

<br clear="right">

### 🌙 Sleep

<img src="docs/images/sleep.png" width="480" align="right" alt="The Sleep page: Manage sleep, lower clocks while asleep, and radios to turn off">

- After a delay with the screen off, it turns Wi-Fi and Bluetooth off and Battery Saver on. Battery, charging and time
  conditions decide when.
- It pauses Syncthing-Fork and BasicSync while the Thor sleeps.
- A closed Thor stays asleep, and it charges with the lid closed.
- Battery statistics and an activity log show what happened overnight.

<br clear="right">

### 💡 Lights

<img src="docs/images/lights.png" width="480" align="right" alt="The Lights page: stick lights, brightness and presets">

- The stick lights, with Static, Breathe, Cycle, Battery and Temperature effects.
- Presets, and your own saved looks.
- A battery colour while the Thor charges.

<br clear="right">

### 🖥 Bottom screen

<img src="docs/images/panel.png" width="320" align="right" alt="The bottom-screen panel: display modes, brightness and volume per screen">

- A panel on the bottom screen that the AYN button opens in place of the stock one.
- Display modes, swap screens, brightness and volume.
- A quick-toggle grid, temperature and fan, and a task list.
- **Instant replay** keeps the last moments of the top screen and saves them as a clip from a panel tile.

<br clear="right">

<p align="center">
  <img src="docs/images/bottom.png" width="480" alt="The Bottom screen page: panel, toggles, layout, instant replay, behaviour and look">
</p>

### 🦭 Setup

A full-screen wizard grants access in one step and walks you through each part. Nothing touches the device until setup
is finished. When another power, sleep or bottom-screen app is installed, Voimathor leaves that part off and tells you
why.

## Before you install

> [!IMPORTANT]
> **Voimathor is for a rooted AYN Thor on stock firmware only.**
>
> - It needs the Thor's stock Android 13 firmware (`kalama`, QCS8550). There are no code paths for other devices.
> - It needs root through the firmware's `PServerBinder` service. Without it, setup stops at the access step.
> - It runs as root and changes system settings: CPU and GPU limits, CPU governors, the fan, refresh rates, Wi-Fi,
>   Bluetooth, Battery Saver, the stick lights and the AYN button.

When a part stops, Voimathor puts back what it changed:

- Turn off **Manage power** or **Manage lights**, and that part hands the Thor back to its own settings. If the app
  stops, its root helper does the same when the connection closes.
- Sleep gives back what it changed when the Thor wakes, when sleep stops, and after a restart.
- Turn off "Use this panel for the AYN button" and the stock panel comes back. It also comes back when Voimathor is
  uninstalled or disabled, or when the panel crashes repeatedly.

## Install and updates

1. Download the APK from the [latest release](https://github.com/azijnwater/Voimathor/releases/latest).
2. Install it on the Thor.
3. Open Voimathor and run setup.

That's it. A release build checks this repository's releases when it starts and once a day after that. With "Install
updates automatically" on, it downloads a new version in the background and checks its SHA-256, package name, version
and signing key. It installs only while the screen is on and nothing but the launcher is open on the top screen. You
can also install updates by hand from About > Updates.

## For developers

<details>
<summary><b>Building</b></summary>

```sh
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # JUnit + Robolectric
./gradlew --stop                 # do not leave daemons running on a shared machine
```

The build needs NDK 28.2.13676358 and CMake 3.22.1 for the panel's native helper. `gradle.properties` caps Gradle at
3 GB and runs Kotlin in-process. `scripts/check-public.sh` checks the tree for names that must not be in it.

Nightlies: `scripts/publish-public.sh` publishes a source snapshot to this repository and a GitHub release with the
signed APK built from it. The flow, the release key and the version rules are in [docs/RELEASING.md](docs/RELEASING.md).

</details>

<details>
<summary><b>Architecture</b></summary>

```
app/src/main/java/fi/voima/thor/
  core/                 runtime hub, settings, root client, onboarding grants, conflict list
    root/RootClient.kt  the PServerBinder client: one lock, 8 s bounded calls, packing
    helper/             the app's root helper process and its wire protocol
  power/                modes, Auto, fan, games, overlay and quick menu; VoimaPower is the facade
  sleep/                radios, Battery Saver, apps and sync, lid, battery statistics and log; VoimaSleep is the facade
  lights/               stick-light effects, presets and the player; VoimaLights is the facade
  panel/                the bottom-screen panel: overlay, controls, root daemon client, foreground service
  replay/               instant replay: capture, segment ring, clip writer
  dual/                 starts the panel and adds Voimathor's own tiles to it
  service/              VoimaService: starts sleep, power and the updater under the panel's foreground service
  update/               the self-updater
  ui/                   theme, components, MainActivity and one package per page
app/src/main/cpp/       the panel's privileged native helper
app/src/debug/          DebugReceiver: drive the app over ADB (debug builds only)
docs/UI_SPEC.md         UI spec
```

Power and sleep meet at "Lower clocks while asleep": `VoimaApp` registers power's `onSleepStarted` and `onRealWake`
hooks on sleep, so power applies Battery saver's limits once a sleep cycle passes its conditions and the current mode
again at a real wake.

The look follows Cocoon, the launcher on both Thor screens: a category list with icons on the left, cards of rows on
the right, light surfaces, a blue accent, pill switches and segmented pills, and a corner-bracket focus mark. Every
control is reachable by D-pad. L1/R1 switch categories, sub-pages open from chevron rows and B goes back. See
[docs/UI_SPEC.md](docs/UI_SPEC.md). `ScreenshotTest` renders each page at the Thor's size to PNGs on the build host
(`VOIMA_SHOTS=/tmp/voima-shots ./gradlew :app:testDebugUnitTest --tests fi.voima.thor.ScreenshotTest`).

</details>

<details>
<summary><b>Debugging on the device</b></summary>

Debug builds include `DebugReceiver`:

```sh
adb shell am broadcast -n fi.voima.thor/.DebugReceiver -a fi.voima.thor.DEBUG --es op state
#   ops: exec <cmd> | state | profile <AUTO|MAX|BALANCED|SAVER|CUSTOM> | power | onboard true|false | panel
#        sleep | tile [<key>] | lights ... | replay ...
```

`panel` toggles the bottom-screen panel; `profile <MODE>` sets power's global mode and `power` prints its state line.
Only inject input on display 4 after a screenshot shows the panel is up.

</details>

## Inspiration

Voimathor does the jobs of three apps in one, and owes its ideas to them:

- [Better Dual Screen Assistant](https://github.com/stormpanda/better-dual-screen-assistant): the bottom-screen panel
- [PULSE](https://github.com/keiretrogaming/pulse): power, fan and per-game control
- [SleepManager](https://github.com/Baggio94/SleepManager): what happens while the screen is off

Voimathor contains none of their code. It was written from scratch, and it is not affiliated with them or with AYN.

## License

Voimathor is free software under the GNU General Public License, version 3 ([LICENSE](LICENSE)). Fonts and AYN's
icons keep their own terms; see [NOTICE.md](NOTICE.md).

<p align="center"><sub>Made for the Thor, balanced by a seal. 🦭</sub></p>
