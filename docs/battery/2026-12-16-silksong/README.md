# Silksong power and FPS: Voimathor Auto vs AYN stock (2026-12-16)

Hollow Knight: Silksong (Steam via DroidDeck, 1280x720, 60 FPS cap), handheld on battery, same area of the game.
Build f27dc4b1 + panel fixes. Fan: Voimathor Auto vs AYN Smart.

| Run | Minutes | Average power | Average FPS | Lowest FPS | Samples under 58 FPS |
|---|---|---|---|---|---|
| Voimathor Auto | 14.5 | 6.02 W | 59.3 | 58.0 | 0 of 30 |
| AYN High Performance | 14.5 | 6.10 W | 59.1 | 56.7 | 5 of 30 |
| AYN Medium Performance | 4.9 | 5.70 W | 57.3 | 55.5 | 8 of 12 |
| AYN Standard Performance | 4.9 | 5.79 W | 57.1 | 53.9 | 7 of 12 |

What it shows:

- Voimathor held the steadiest frame rate of all four, at the same power as AYN High Performance (1 % less, within
  noise). On stock, only High Performance holds 60 FPS; Medium and Standard save about 5 % power but drop frames.
- No battery-life gain in this game: Silksong at 60 FPS is a light load, so AYN pinning the CPU at its boost clock
  costs little.
- AYN High Performance pins every core at its boost clock (2.80 / 3.19 GHz) and the GPU near its top. Voimathor Auto
  ran the CPU at 2.71 / 2.96 GHz and let the GPU scale (it sat at 220 MHz, about 47 % busy).
- A later dip to 44-56 FPS turned out to be a heavier area: a back-to-back check in the same spot gave 59-60 FPS on
  both stock and Voimathor.

Method:

- Power: battery `current_now` x `voltage_now` every 5 s on the device (`tools/powerlog.sh`, no process spawns), first
  minute of each run dropped (`tools/pw.py`).
- FPS: the game layer's frame timestamps (`dumpsys SurfaceFlinger --latency droiddeck_wayland_game`) every 30 s, each
  sample about 2 s of frames (`tools/fps.sh`).
- Stock: Voimathor disabled (`pm disable-user`), so its helper handed everything back and AYN's panel, fan (Smart) and
  performance service ran alone. AYN's mode switched on its own panel.
- Caveats: one game, one session, runs in sequence (battery 82 % -> 66 %, the board warmed over time), Medium and
  Standard only 5 minutes. Voimathor's replay buffer (Save 30 s) was on during its runs and costs some power.

Screenshots of the game and the bottom panel for each run are in `shots/`.
