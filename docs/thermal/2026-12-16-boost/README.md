# CPU boost clocks in Auto, RACIT (2026-12-16 evening)

Commit `4c1dc508` lets Auto, Max and Custom use each cluster's boost step (cpu7 3187.2 MHz, mid 2803.2 MHz). On the
Thor these steps are listed only in `scaling_boost_frequencies` (boost on), which is why earlier builds stopped at
2956.8 / 2707.2 MHz.

**Method.** RACIT (Ratchet & Clank recomp), handheld on battery, Auto power with the Auto fan unless noted, the owner
playing. Rounds of 8 min: A1 boost build, B the previous build (no boost), A2 boost build again (A/B/A to offset heat
soak and scene changes), then P: boost build with the fan on Performance for 5 min. `tools/ablog.sh` logs sysfs every
5 s with no process spawns; `tools/fps.sh` reads FPS from SurfaceFlinger every 20 s; `tools/ab.py` skips each
round's first minute. "Actual" clocks are min(scaling_cur_freq, dcvsh_freq_limit): what LMh lets the core run.

| Round | Build, fan | Power | FPS avg | Big core | Board | Fan | Big actual | Mid actual |
|---|---|---|---|---|---|---|---|---|
| A1 | boost, Auto | 8.96 W | 50.2 | 94.4 °C | 68.9 °C | 60 % | 2487 MHz | 2138 MHz |
| B | no boost, Auto | 8.82 W | 43.6 | 94.4 °C | 71.9 °C | 61 % | 2207 MHz | 1791 MHz |
| A2 | boost, Auto | 8.65 W | 41.9 | 94.3 °C | 71.9 °C | 61 % | 2216 MHz | 1784 MHz |
| P | boost, Performance | 9.25 W | 40.3 | 94.0 °C | 70.5 °C | 77 % | 2190 MHz | 1825 MHz |

**Findings**
- Once warm, boost makes no difference: in B and A2 LMh held both clusters at the same clocks, well under even the
  old 2956.8 cap. Power and temperatures matched. It helps only while the chip is cool (A1, bursts, light games).
- LMh holds the big cores at about 94 °C. The ceiling it sets tightened as the board warmed (69 -> 72 °C), cutting the
  mid cluster about 16 %. That, not the cap Voimathor writes, sets sustained RACIT performance.
- A louder fan didn't buy clocks: Performance (77 %) cooled the board 1.4 °C, left the cores at 94 °C and the clocks
  unchanged, and cost 0.4 W. The limit is the heat path from the die, not the fan.
- RACIT is CPU-bound across a chain of threads (PPU main about 67 % of a core, rsx frame/backend 55/52 %, six SPU
  workers 23-52 %); none sits at 100 % because they wait on each other. The GPU was 70-76 % busy at 401-475 of
  680 MHz, so it wasn't the limit.

**Caveats.** One game, the owner moving through different scenes (FPS differences between rounds are mostly scene,
see the matching clocks). Not on a charger. Room temperature not logged.

## GPU-heavy check: The Witcher 3 (Switch version, Peanuts native), 22:10

Same build (`4c1dc508`), Auto power and Auto fan, handheld on battery, 8 min. A one-minute probe first showed the GPU at
99 % busy at its top clock (680 MHz) while the CPU ran at full boost with no LMh limit, so this game is GPU-bound.

| Power | FPS avg (min) | GPU | GPU clock | Big core | Board | Battery | Fan |
|---|---|---|---|---|---|---|---|
| 9.96 W | 56.2 (39.7) | 85.6 °C avg, 90.0 max | 680 MHz all but one sample | 87.6 avg, 95.8 max | 68.6 avg, 70.5 max | 36 -> 37 °C | 47 % avg, 34-57 % |

- The GPU never reached its 95 °C slow-down trip (0 of 96 samples) and held 680 MHz, so Auto's cooling is enough for
  a GPU-bound game. The CPU stayed unlimited (LMh at the boost step the whole run).
- The fan moved smoothly between 34 and 57 % with the load; no jumps between floors.
- The battery is the reading to watch in long GPU-heavy sessions on battery: 37 °C after 8 min, with the battery guard
  starting at 40 °C.
