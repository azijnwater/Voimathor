# Voimathor for LineageOS (root required)

This experimental adaptation targets the AYN Thor running the ThorOS LineageOS fork. **Root access through a root manager such as Magisk is required.** It is based on [Voimathor](https://github.com/azijnwater/Voimathor), with upstream license and notices retained.

## Changes

- Recognises model Thor, device odin2thor, SoC QCS8550 and bottom display ID 1.
- Keeps the standard Voimathor application ID, name and updater on stock Thor. The LineageOS profile uses a separate daemon socket and disables upstream APK updates on that ROM.
- Fan and lighting state is read when the panel opens or a control changes. The button listener holds one input stream open while the service runs.
- Uses su for privileged operations and observes the gpio-keys F24 button without grabbing it. Native wake is left to the ROM.
- Connects panel fan, performance and stick lighting controls to the AYN HAL services.
- Uses the ROM's secure setting for dual, top-only and bottom-only screen modes.

## Setup and limitations

Grant the app root access in your root manager. Use only one bottom-panel button handler at a time. If the stock panel still opens, check the ROM's panel settings. This adaptation does not uninstall stock apps.

The upstream power-tuning and sleep features are not enabled for this profile. Some stock-only controls are hidden. HAL availability and behavior may vary by ROM version. Keep the ROM's thermal safeguards enabled.

## Build and verification

Build with JDK 21 and the Android SDK using `./gradlew :app:assembleDebug`. The default NDK and CMake versions are defined in `app/build.gradle.kts`. Installed versions can be selected with `-Pthor.ndkVersion=29.0.14206865 -Pthor.cmakeVersion=4.4.5`.

The debug build was installed on a rooted Thor running LineageOS. The panel and button toggle worked in hands-on use, and the tester reported the fan, performance, lighting and screen controls working. Other ROM versions remain unverified.
