# Fan speed, noise and work done, one night on an AYN Thor (29 to 30 December 2026)

![Noise, board temperature, work done and the curves](chart.png)

99 blocks of 4 to 8 minutes between 22:05 and 09:11, all finished, none stopped by a limit. Five of them don't count (last section). The Thor ran on
direct power with the battery at rest (28 to 32 °C) and power mode Max unless noted. A block counts its last 150 s, a shader build its whole 5 minutes.
Loads: *heavy* is five busy cores, *shader* compiles programs never seen before in five processes, *big* is a self-made game of about 9 W that has to
hold 60 fps. `blocks.csv` has every block, `noise.csv` the noise.

## Noise

Measured with the Thor's own microphone in a quiet room, four recordings per speed. The dB are relative to 20 % fan.

| Fan | 20 | 30 | 40 | 45 | 50 | 60 | 75 | 80 | 90 | 100 |
|---|---|---|---|---|---|---|---|---|---|---|
| Louder by, dB | 0 | 1.6 | 4.2 | 6.3 | 9.7 | 10.5 | 11.3 | 13.1 | 15.6 | 16.0 |

- The largest step is from 45 to 50 %: 3.4 dB. From 50 to 75 % it rises only 1.6 dB more, and above that it climbs again.
- The clearest tone follows the fan, from about 2.0 kHz at 50 % to 3.1 kHz at 100 %. It stands out most from 50 to 65 % and least at 75 %.

## What more fan buys

- **Heavy and shader load:** the chip stays at 95 °C at every speed. More fan gives work instead: about 11 % from 40 to 85 %, and nothing measurable from
  85 to 100 %. Runs at the same speed differ by up to 8 %, so steps of a few percent are not proven one by one.
- **Big game:** 60 fps at every speed, with 0.03 to 0.11 % late frames. More fan only cools the board: 72.3 °C at 58 %, 68.9 at 75, 67.4 at 100.
- **Light game (3.5 W):** no difference between 23 and 55 %.

## The curves

Fan in % and work per second. Runs are separated by a slash.

| Curve | Heavy: fan | Heavy: work, thousands | Shader build: fan | Shader build: programs/s | Big: fan | Big: board, °C |
|---|---|---|---|---|---|---|
| Quiet | 39 | 46.9 / 48.1 | 39 | 60.9 | 63 / 59 | 72.8 / 72.4 |
| Balanced | 57 | 50.6 / 50.7 / 50.5 | 57 | 65.1 / 65.3 | 60 / 58 | 72.5 / 72.3 |
| **Balanced, proposed** | 44 | 48.3 / 50.1 | 44 | 62.3 | 57 | 72.2 |
| Auto | 57 | 52.0 / 52.6 | 58 | 63.6 | 58 / 54 | 72.3 / 71.8 |
| Performance | 74 | 55.2 / 50.9 | 74 | 65.0 / 65.2 | 63 / 63 | 70.3 / 69.8 |
| Steep (4709e05d9) | 98 | 52.6 | 97 | 66.7 | 87 | 70.1 |
| AYN Smart | 71 | 50.7 / 53.0 | 66 | 65.0 | 62 / 61 | 72.2 / 71.5 |
| AYN Sport | 50 | 49.1 | 50 | 65.0 | 50 | 74.2 |

- **Performance is where it should be.** It ends at 74 %, the top of the flat part of the noise. The steep curve is about 4.7 dB louder, for 2 % more in one
  shader build and nothing clear under heavy load.
- **Balanced could be quieter.** Held at 44 instead of 57 % it is about 4.5 dB quieter (read between the measured speeds), for about 3 % less work under
  heavy load and 4 % less in one shader build. In the big game it changes nothing.
- **In a long game the board guard sets the fan, not the curve.** Quiet, Balanced and Auto all end at 54 to 63 %.
- **Hunting:** under a steady load the present curves make 0.4 turns a minute at most. AYN Smart made 2.0 and 3.6
  in the big game, the steep curve 2.0. With a load that comes and goes every 45 s, the proposed Balanced moved 26 % a minute, the present one 42, Performance 58.

Proposed Balanced: `52:20, 68:28, 80:36, 88:41, 96:45, 98:72, 102:92`. Present: `52:20, 68:28, 80:36, 88:44, 94:52, 98:72, 102:92`.

## Power modes, in the big game with the Balanced fan

| Mode | Fan | Chip, °C | Late frames | Runs |
|---|---|---|---|---|
| Max | 49 / 58 | 88.8 / 89.2 | 0.08 / 0.12 % | 2 |
| Max, CPU capped at about 70 % | 43 | 83.7 | 0.07 % | 1 |
| Max, CPU capped at about 90 % | 56 | 88.8 | 0.11 % | 1 |
| Balanced | 42 / 40 | 79.3 / 78.2 | 2.08 / 1.95 % | 2 |
| Battery Saver | 29 | 66.0 | misses 60 fps | 1 |

The cap at 70 % looks like the best trade, but it was measured once. Balanced without its cap did the same as Balanced, so its cooler chip comes from how it
steers the clocks. Under the shader load these limits made no difference: the chip limits itself below them.

## 120 fps, Minecraft's title screen

- GPU minimum 220 or 401 MHz: 119.5 fps, no late frames and 5.4 to 6.1 W either way, one run each. A title screen is too light to decide it.
- Instant Replay: 6.0 W off, 6.8 W at 720p30, 6.9 W at 1080p60, with the fan going from 35 to 38 and 39 %. No late frames; the 1 % low went from 119.5 to
  118.5 and 118.8 fps. One run each.

## What this doesn't show

- No real game was played: the big game is self-made. Curves in real games are not tested.
- One Thor, one room of unknown temperature, lying still and not held. Most of the second round was given up for the candidate curves, so many rows have one run.
- What Auto does with the clocks was not compared, only its fan.
- Left out as spoiled: `replay-off-1` (something else on the Thor ran for a minute and a half) and the first four runs with a clock cap (the cap never reached
  the app). They are in `blocks.csv` with `used` = no.
