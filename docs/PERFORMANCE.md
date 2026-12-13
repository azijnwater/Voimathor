# Performance log

Everything measured about Voimathor's cost on the Thor, the budgets each spec set, and what is still open. It exists so a full performance review can start from one file. Add to it whenever something is measured.

## How to measure

- **CPU:** sum field 1 of `/proc/<pid>/task/*/schedstat` (exact nanoseconds on CPU), sampled at the start and end of a window. Don't use `utime`/`stime` from `/proc/<pid>/stat`: they are tick-sampled and overcharge vsync-aligned threads (SurfaceFlinger read 12 % by ticks and 0.8 % by schedstat).
- **Per thread:** the same file per task, and `/proc/<pid>/task/<tid>/comm` for its name.
- **Don't spawn processes in the sampler.** A sampler that ran `cat` over about 100 thermal zones each second pushed SurfaceFlinger from 0.8 % to 19.6 % of a core. Read the files once per window, or with the shell's `read` builtin.
- **Compare back to back.** Static-screen costs swing with how often the top screen redraws (for example a network-speed ticker), so compare only runs taken one after the other.
- **Root reads from a PC:** the debug receiver's `exec` op runs a command as root: `adb shell am broadcast -a fi.voima.thor.DEBUG -p fi.voima.thor --es op exec --es arg '<command>'`.
- **Percent of a core** = CPU nanoseconds ÷ wall nanoseconds × 100.

## Device facts that affect cost

- The background cpuset is cores 0-2 (little cores).
- The vendor video codec runs in `media.hwcodec`, AAC in `media.swcodec`.
- `debug.sf.enable_hwc_vds=0`, so virtual-display mirrors (instant replay) are GPU-composited.
- Starting a process per read or write is too expensive on this device. The root helper does file I/O and in-process binder calls instead.
- `app_process` leaves CloseGuard on, which records a stack trace for every file opened. The helper turns it off.

## Measurements

| Date | What | Scene | Result | Budget | Commit |
|---|---|---|---|---|---|
| 2026-12-13 | Power helper process, whole | Ratchet & Clank launcher, Auto, overlay on, 120 Hz, 30 s | 5.8 % of a core (1728 ms / 30 s) | under 1 % (power.md D10) | before 79064ef |
| 2026-12-13 | Power helper process, whole | same, but at 60 Hz | 0.9 % (261-284 ms / 30 s) | under 1 % | 79064ef |
| 2026-12-13 | Root helper `lights` thread | home screen, Cycle (Rainbow) at 30 frames a second, 10 s | 0.7 % of a core (75 ms / 10.5 s); 30 writes a second confirmed by the player's stats | was 0.3 % (lights.md section 6); the owner chose to keep 30 fps | c5d1d63 |
| 2026-12-13 | Root helper other threads during the same window | as above, power also holding the helper | `main` about 0.5 % (includes serving requests), `helper-tick` about 0.05 % | none set | c5d1d63 |
| 2026-12-13 | `system_server` + `com.android.systemui` | 20 s windows back to back: Cycle, Static, Cycle | no measurable difference: system_server 60, 99, 57 ms and systemui 41, 44, 35 ms per 20 s | under 1.5 % above Static | c5d1d63 |
| 2026-12-13 | Data partition writes (f2fs `lifetime_write_kbytes` on dm-14), L8 | home screen, screen on, 30 min Cycle then 30 min Static (White), stick brightness 11 %; instant replay was ON (720p60, 7 Mbit/s, game audio) the whole time | Cycle 1245 MB/h, Static 1022 MB/h; difference about 220 MB/h, so the lights share is not separable from the background writes | lights: under 20 MB/h | 622a092 (build 0582d33 on device) |

What dominated the power helper's 5.8 %: a regex parser that parsed every layer of the SurfaceFlinger `--timestats` dump once a second, plus CloseGuard stack traces on each file open. The 0.9 % figure was taken at 60 Hz while the baseline was at 120 Hz, so the fix's real gain at 120 Hz is still unmeasured.

The `lights` thread's cost is about 0.25 ms per frame: an in-process binder call to the settings provider through reflection, plus a few small allocations per frame (the effect's colours, the colour string, the call's Bundle). A binder call per frame sets the floor, so 0.3 % at 30 fps is not reachable without writing less often.

## Open items for the performance review

1. **Power helper at 120 Hz in gameplay.** Re-measure D10 at 120 Hz in an actual game, not the launcher, with the overlay on and off, including SurfaceFlinger's cost against overlay-off.
2. **Lights per-frame cost.** Can the per-frame reflection, Bundle and string work shrink? Is skipping equal frames effective on Breathe? Lights budget in lights.md section 6 should be updated to the agreed figure.
3. **Lights flash wear (L8).** Inconclusive on 2026-12-13 because instant replay was on (see the table). Re-run with replay off, Cycle and Static back to back. Budget: under 20 MB an hour.
10. **Unexplained data-partition writes.** With the screen on at the home screen, `/data` took about 1 GB an hour of writes (f2fs `lifetime_write_kbytes`, 2026-12-13). Instant replay's on-disk ring explains only part of it: a still screen encodes at roughly 0.4 Mbit/s (a 7 s clip was 380 KB), about 200 MB an hour, plus f2fs overhead. Find the rest (per-process `/proc/<pid>/io` `write_bytes` for Voimathor, the helper, the capture process and the rest of the system) and measure replay's ring on its own and in a game, where the bitrate approaches the 7 Mbit/s cap (about 3 GB an hour). Consider keeping the ring in memory.
11. **Capture process warning.** `CaptureMain.systemContext` logs `NoSuchMethodException: ThreadedRenderer.disable(boolean)` on Android 13; harmless, but the call should be dropped or looked up correctly.
