# Voimathor

One app for the AYN Thor's power, sleep, lights and bottom screen ("voima" is Finnish for power). It is one package
with one settings store, one background service and one setup flow.

- **Power**: performance modes (Auto, Max, Balanced, Battery saver, Custom), Auto's frame target, custom CPU and GPU
  limits and saved setups, fan modes and curve, per-game settings, an in-game overlay and quick menu, and a Quick
  Settings tile.
- **Sleep**: what happens while the screen is off. It turns Wi-Fi and Bluetooth off and Battery Saver on after a
  delay, under battery, charging and time conditions; pauses Syncthing-Fork and BasicSync; keeps a closed Thor asleep
  and charges it with the lid closed; and keeps battery statistics and an activity log.
- **Lights**: the stick lights, with Static, Breathe, Cycle, Battery and Temperature effects, presets, and the battery
  colour while charging.
- **Bottom screen**: a panel on the bottom screen, opened with the AYN button in place of the stock one. It has display
  modes, swap screens, brightness, volume, a quick-toggle grid, temperature and fan, and a task list.
- **Instant replay**: keeps the last moments of the top screen and saves them as a clip from a panel tile.
- **Setup**: a full-screen wizard that grants access in one step and walks through each part. Nothing touches the
  device until setup is finished.

When another power, sleep or bottom-screen app is installed, Voimathor leaves that part off and says why.

## Requirements

- An AYN Thor on its stock Android 13 firmware (`kalama`, QCS8550). Code paths for other devices were dropped.
- Root through the firmware's `PServerBinder` service. Setup stops at the access step without it.

## Install

Download the APK from the nightly release on this repository's GitHub Releases page and install it. Voimathor updates
itself from there (About > Updates).

## Build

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

## Architecture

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

### UI

The look follows Cocoon, the launcher on both Thor screens: a category list with icons on the left, cards of rows on
the right, light surfaces, a blue accent, pill switches and segmented pills, and a corner-bracket focus mark. Every
control is reachable by D-pad. L1/R1 switch categories, sub-pages open from chevron rows and B goes back. See
[docs/UI_SPEC.md](docs/UI_SPEC.md). `ScreenshotTest` renders each page at the Thor's size to PNGs on the build host
(`VOIMA_SHOTS=/tmp/voima-shots ./gradlew :app:testDebugUnitTest --tests fi.voima.thor.ScreenshotTest`).

## Debugging on the device

Debug builds include `DebugReceiver`:

```sh
adb shell am broadcast -n fi.voima.thor/.DebugReceiver -a fi.voima.thor.DEBUG --es op state
#   ops: exec <cmd> | state | profile <AUTO|MAX|BALANCED|SAVER|CUSTOM> | power | onboard true|false | panel
#        sleep | tile [<key>] | lights ... | replay ...
```

`panel` toggles the bottom-screen panel; `profile <MODE>` sets power's global mode and `power` prints its state line.
Only inject input on display 4 after a screenshot shows the panel is up.

## Inspiration

Voimathor does the jobs of three apps in one, and owes its ideas to them:

- [Better Dual Screen Assistant](https://github.com/stormpanda/better-dual-screen-assistant): the bottom-screen panel
- [PULSE](https://github.com/keiretrogaming/pulse): power, fan and per-game control
- [SleepManager](https://github.com/Baggio94/SleepManager): what happens while the screen is off

Voimathor contains none of their code. It was written from scratch, and it is not affiliated with them or with AYN.

## License

Voimathor is free software under the GNU General Public License, version 3 ([LICENSE](LICENSE)). Fonts and AYN's
icons keep their own terms; see [NOTICE.md](NOTICE.md).
