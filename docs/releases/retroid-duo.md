**Only for the Retroid Pocket Duo.** On an AYN Thor or a Duo Lite / Duo Lite Plus this version does nothing.

Nobody here owns a Retroid Pocket Duo and nothing here has been tested on a real one (only on an Android 16 emulator and unit tests).

**What is in this build**
- Voimathor's non-focusable bottom screen panel on Display 2, themes, fonts, layout editor, live readings, brightness, volume and media controls
- Button open/close and Shortcuts (via Retroid's mapping service), Recent apps, Swap screens, Screenshots, Keyboard
- Better Speakers, Equalizer, Color strength, Gyro aiming and 60/120 Hz Refresh rate
- Opt-in Sleep with the lid (starts off; turn it on in Sleep when ready)

**What is missing or stays with Retroid**
- Power modes, CPU/GPU clocks, fan control, charging writes and screen backlight power stay locked off until measured on a real Duo. Voimathor never reads or writes the fan files.
- Stick lights (the Duo has no stick LEDs).
- Instant Replay (Android 16 removed `SurfaceControl.createDisplay`; planned for a later update).

**Getting back to Retroid's panel**
- Voimathor never stops, freezes or disables Retroid's own panel. Closing Voimathor's panel or uninstalling Voimathor leaves Retroid's panel running as before.

**How to send a problem report**
- Tap **Report** on the bottom panel or **Report a problem** on Home. Pick what failed, optionally write one line on what you expected, and save or copy the report file (or run a 2-minute recording and the device self-check first). Attach it to a [new issue](https://github.com/azijnwater/Voimathor/issues/new/choose). Nothing is sent by itself and no personal data is included.

**Install**
1. Download `Voimathor-...-retroid-duo.apk` below on your Retroid Pocket Duo and install it.
2. Open Voimathor and finish setup. This test build does not update itself; newer tests appear on the [releases page](https://github.com/azijnwater/Voimathor/releases).
