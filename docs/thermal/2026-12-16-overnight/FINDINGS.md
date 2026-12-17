# Overnight thermal findings (running notes, 2026-12-15/16)

> Running notes taken during the night. Superseded where they disagree by report.html: the "clocks never throttled" line below is wrong (the LMh limiter cut clocks while scaling_cur_freq still read full speed).
>
> Later caveat (2026-12-16 evening): every `adb exec-out screencap -p` set off a whole-filesystem media scan (about 1.2 cores, 30+ min), so the panel shots, every 60 s from 03:00, added background load and heat. See the report's caveats.

Setup: RACIT Axiom City heavy gameplay, on charger at 100% (batt_mA 0, panel PWR 0 W), build 048146d7.
Logs: thermlog.csv (5 s, temps), dutylog.csv (5 s, real PWM duty %, /sys/class/gpio5_pwm2/duty is shell-readable),
markers.csv (step epochs), shots/ (fan switches), panel/ (bottom panel every 5 min: FPS/fan/temp).
Summaries: `python3 -I seg.py cur.csv duty.csv <start> <end> <label>`.

## RACIT per mode (11-18 min each, after 1 min settle)
| Mode | big med/max | board med/max | batt | fan % |
|---|---|---|---|---|
| Quiet (guard 70) 23:40-23:55 | 94.3/97.8 | 72.3/72.9 | 31 | 59 (43-63) |
| Balanced 23:57-00:08 | 94.7/96.2 | 72.9/73.3 | 31-32 | 64 |
| Performance 00:10-00:21 | 94.7/96.2 | 72.0/72.5 | 32 | 77 flat |
| Auto 00:22-00:33 | 94.7/97.4 | 71.7/72.8 | 31-32 | 61 |
| Thor stock (AYN Smart) 00:35-00:54 | 94.7/97.4 | 72.2/72.5 | 30-31 | 73 (71-74) |
| Off (vendor fan_mode 0) 00:54:10 | 95 | 72.5 -> 76.4 in ~50 s | 31 | 0, aborted |

- Core temps independent of fan 59-77 %; die-to-heatsink resistance dominates; clocks never throttled (2.96 GHz, GPU cap 680 none).
- Board: 59 % and 77 % give the same ~72 C. Fan OFF: board +5.5 C/min. Cooling vs fan is very nonlinear (most gain at low speed).
- Quiet/Balanced/Auto all end up guard-driven (board ~72 -> guard ~60 %). Own curves would be 37/52 %.
- Off mode has NO Voimathor safety floors (vendor fan_mode 0). Under gaming the board would hit its 78 C trip in ~1.5 min.
  After Off -> Quiet, guard went 93 % and board fell 76.4 -> 73.4 in ~95 s.
- Drift fix verified on device 23:55: retake in ~0.3 s; 3 flips/60 s -> 10 s backoff -> retake. Log label bug ("driving w") fixed locally in FanDriver.kt (uncommitted).
- FPS fell 47 -> 26 over the session in every mode, incl. Performance; GPU at 348-401 MHz of 680 allowed, thermal_pwrlevel 0: game scene/CPU-bound, not thermal.
- Panel "PWR 0 W" on a full battery on charger: Auto's draw signal is 0, so Auto picks tiers by temp/GPU only here.

## CORRECTION 01:27: the CPU does throttle, invisibly (LMh / DCVSH)
- /sys/devices/system/cpu/cpu{0,3,7}/dcvsh_freq_limit = hardware limiter cap. Under RACIT + 5-core stress at ~95 C:
  mid cores capped 1.79-1.92 GHz (max 2.71), prime 2.23-2.34 GHz (max 2.96). scaling_cur_freq and the panel's CPU MHz
  still show 2957 MHz: they report the request, not the real clock.
- So the ~95 C plateau on big cores in EVERY mode (even fan off) is LMh holding temperature by cutting the clock. The fan
  should buy clock speed, not lower temps. dcvslog.csv (from 01:27) logs the caps; earlier RACIT segments lack it.
- Earlier "never throttled" claim was wrong.
- App idea: panel/overlay CPU MHz should show min(scaling_cur, dcvsh_freq_limit).

## Other notes
- RACIT + 5-core stress (Quiet): game starved to ~3 FPS, GPU 36 % busy at ~190 MHz; board fell to 70.2, fan 42 %.
- Board drifts up through the night on the same mode: Quiet 72.3 (23:45) -> 73.3 (01:05), guard 59 -> 68 %. Room or scene.
- Panel "dim when idle" broke the first mode-switch pixel check; fixed (pstate dialog/dimmed/normal).
- APP BUG 02:11: after `adb install -r` (in-place update) the ThorPanelService restarts but the bottom-panel overlay
  stays hidden; the bottom screen shows the launcher (CocoonShell) until the AYN key or SHOW_OVERLAY. Night script taps then
  hit the launcher and opened its "Switch games" (quit RACIT, launch Zelda) prompt; dismissed with its back button, RACIT
  untouched. Script now checks `isOnScreen` of VoimathorPanelOverlay before any tap.
  Fix idea: on MY_PACKAGE_REPLACED, restore the overlay if it was showing before the update.

## LMh caps vs fan (02:40)
| Load / mode | fan % | board | mid cap med (min) GHz | prime cap med (min) GHz |
|---|---|---|---|---|
| RACIT+5-core, Quiet prod 01:57-02:11 | 42 | 70.2 | 1.72 (1.40) | 2.16 (1.84) |
| RACIT+5-core, Stock 01:42-01:56 | 65 | 67.2 | 1.92 (1.65) | 2.23 (2.09) |
| RACIT+5-core, Performance 01:27-01:40 | 76 | 66.7 | 1.92 (1.54) | 2.23 (1.98) |
| RACIT, Quiet guard74 build 02:15-02:38 | 48 | 74.4 | 1.40 (0.94) | 1.84 (1.36) |
- guard74: board 74.4 med (never 76), batt 31-32; fan 47-56 vs prod ~65-68 in the same scene.
| RACIT, Quiet prod 02:41-02:59 | 62 | 72.7 | 1.65 (0.94) | 2.09 (1.36) |
| RACIT, Performance 03:01-03:19 | 77 | 71.4 | 1.79 (1.29) | 2.23 (1.59) |
| RACIT, Thor stock 03:21-03:33 | 72 | 71.9 | 1.65 (1.17) | 2.09 (1.59) |
- FPS (5-min panel shots): guard74 23-24; prod Quiet 24-40 (scene-noisy). panelshots every 60 s from 03:00.

## Idle (home, 03:35-03:50, Quiet)
- Not idle: RACIT :game keeps ~41 % CPU in background, CocoonShell launcher ~38 % CPU, surfaceflinger 27 %, media.hwcodec 17 %
  (replay buffer "Save 30 s" on). GPU 52 % busy at 124 MHz constantly.
- Cooldown from RACIT: board 69.0 -> 62.4 in 6 min -> 60.3 at 15 min; big cores settle ~70-72 (not lower: background load).
- Quiet idle fan 25-26 % (zero-RPM never engages because big cores > 58 C). LMh caps fully released at idle (2.80 / 3.19 GHz).
- HOME key hides the Voimathor panel overlay (launcher takes the bottom screen); script re-shows it.
- 05:32 the script's `monkey` launch opened RACIT's front menu (LauncherActivity, task 981), not the running game (task 982,
  not exported, `am stack move-task` no effect). Resumed with APP_SWITCH + tapping the game card at 05:34:40. Game state intact.
