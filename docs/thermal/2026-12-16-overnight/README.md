# Overnight thermal test, 2026-12-15/16

AYN Thor (SM8550), build 048146d7, RACIT (Axiom City) plus synthetic CPU loads and idle, every fan mode, about 7 hours on the charger at 100 %.

- `report.html`: the full report (charts, every run, findings, next steps). `images/report.png` is a screenshot of its top.
- `report_template.html`, `report_summary.html`, `report_body.html`, `gen_report.py`: the report's sources. Rebuild with `python3 -I gen_report.py` from this folder (reads `cur.csv`, `duty.csv`, `dcvs.csv`; copy them up from `data/` first).
- `data/`: 5 s logs. `cur.csv` temperatures, battery and GPU; `duty.csv` real fan PWM duty; `dcvs.csv` LMh clock caps; `run1-5-thermlog.csv` the evening's earlier runs.
- `markers.csv`, `night.log`: when each step and mode switch happened.
- `tools/`: the on-device loggers, stress script and the host scripts that drove the night.
- `images/`: FPS contact sheets from the panel (Performance vs Thor stock, same-scene Thor stock vs Quiet).
- `FINDINGS.md`: running notes from the night; the report wins where they disagree.

Headline numbers: hottest big core 97.8 °C max (kernel trip 108 °C), board 73.4 °C max, battery 32 °C max. Core temperature sits near 95 °C in every mode because Qualcomm's LMh limiter trims the clock; the fan decides how much clock the chip keeps, not how hot the core gets.
