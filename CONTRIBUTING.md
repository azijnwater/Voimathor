# Contributing to Voimathor

Thanks for helping. Bug reports and feature ideas are the most useful thing you can send, and you don't need to write
code for either.

## Reporting a bug

First try the latest [Nightly](https://github.com/azijnwater/Voimathor/releases): it often already has the fix.
You can switch to it in **System > Updates** and back to Stable later; your settings are kept.

If it still happens, open an issue with the **Bug report** form. The most helpful thing to include is the report from
the app:

1. Open Voimathor and go to **System**.
2. Under About, choose **Copy report for a bug**. It copies your Voimathor version, the device and the diagnostics of
   each part.
3. Paste it into the form.

The report contains no account names, network names or serial numbers. Read it before you post it all the same.

## Asking for a feature

Open an issue with the **Feature request** form. Say what you'd like to do and when you'd use it, for example in which
game. That helps more than a finished design.

## Changing the code

Voimathor only runs on the AYN Thor, so please test changes on one.

### Build

You need JDK 21, the Android SDK, NDK 28.2.13676358 and CMake 3.22.1 (for the bottom panel's native helper).

```sh
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # JUnit and Robolectric tests
```

A debug build is signed with your own debug key, so it won't install over a release from this repository. Uninstall the
release first, and back up your settings in System > Backup & reset if you want to keep them.

### Before you open a pull request

- Run `./gradlew testDebugUnitTest` and make sure it passes.
- Follow [docs/UI_SPEC.md](docs/UI_SPEC.md): the same words for the same things, sentence case, and every control
  reachable with the D-pad. L1 and R1 switch categories, and B goes back.
- If you change a screen, render it with the screenshot tour and look at it:
  `VOIMA_SHOTS=/tmp/voima-shots ./gradlew testDebugUnitTest --tests 'fi.voima.thor.ScreenTour*'`.
  Check the normal, `_bottom` (the narrow bottom screen) and `_focus` images. `SHOT_LANGUAGE` in `ShotTheme.kt` picks the
  second language it renders.
- Anything that runs in the background has to stay cheap: no polling loops that start processes, and no disk writes
  while a feature is off.
- Anything Voimathor changes on the Thor has to be put back when that part is turned off, the app stops or it is
  uninstalled.
- Keep a pull request to one change, and say in it how you tested it on the Thor.

By sending a pull request you agree that your change is released under the GPL-3.0, like the rest of Voimathor.
